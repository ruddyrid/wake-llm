package com.tealsunltd.wakellm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.Inet4Address

/**
 * Background auto-wake. Runs as a foreground service (Android requires a
 * persistent notification for that) and watches the default network:
 * when the phone joins the home Wi-Fi, or the WireGuard VPN comes up, it
 * checks whether the PC answers on its WebUI port and sends a magic
 * packet if not. No user interaction.
 *
 * Home detection deliberately avoids SSID checks (those need location
 * permission): home Wi-Fi is recognised by the phone holding a
 * 192.168.0.x address, and the VPN by the TRANSPORT_VPN capability.
 */
class WakeService : Service() {

    companion object {
        const val CHANNEL_ID = "wake_llm_background"
        const val NOTIF_ID = 1
        private const val WAKE_COOLDOWN_MS = 2 * 60 * 1000L
        private const val TAG = "WakeService"

        fun start(context: Context) {
            val intent = Intent(context, WakeService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val wakeMutex = Mutex()
    private lateinit var connectivityManager: ConnectivityManager
    private var lastWakeSentAt = 0L

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            scope.launch { checkAndMaybeWake() }
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            scope.launch { checkAndMaybeWake() }
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            scope.launch { checkAndMaybeWake() }
        }
    }

    override fun onCreate() {
        super.onCreate()
        connectivityManager = getSystemService(ConnectivityManager::class.java)
        createChannel()
        startForeground(NOTIF_ID, buildNotification(getString(R.string.notif_text_idle)))
        connectivityManager.registerDefaultNetworkCallback(networkCallback)
        scope.launch { checkAndMaybeWake() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onDestroy() {
        try {
            connectivityManager.unregisterNetworkCallback(networkCallback)
        } catch (e: Exception) {
            // Already unregistered; ignore.
        }
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun isHomeNetwork(): Boolean {
        val settings = Settings.load(this)
        if (!settings.autoWakeEnabled) return false
        val network = connectivityManager.activeNetwork ?: return false
        val caps = connectivityManager.getNetworkCapabilities(network) ?: return false
        // WireGuard (or any VPN) carrying LAN traffic counts as home.
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            val link = connectivityManager.getLinkProperties(network) ?: return false
            return link.linkAddresses.any { addr ->
                val ip = addr.address
                ip is Inet4Address && (ip.hostAddress ?: "").startsWith("192.168.0.")
            }
        }
        return false
    }

    private suspend fun checkAndMaybeWake() = wakeMutex.withLock {
        try {
            if (!isHomeNetwork()) return@withLock
            val now = SystemClock.elapsedRealtime()
            if (lastWakeSentAt != 0L && now - lastWakeSentAt < WAKE_COOLDOWN_MS) {
                return@withLock
            }
            val settings = Settings.load(this)
            if (PcStatus.isAwake(settings.webUiUrl)) {
                // The PC is up: the notice goes back to its idle text
                // instead of saying "Wake packet sent" forever.
                updateNotification(getString(R.string.notif_text_idle))
                return@withLock
            }
            WakeOnLan.send(
                settings.broadcastIp,
                settings.wolPort,
                settings.macAddress,
                settings.pcIp
            )
            lastWakeSentAt = now
            updateNotification(getString(R.string.notif_text_woke))
            Log.i(TAG, "Wake packet sent")
        } catch (e: Exception) {
            Log.w(TAG, "Auto-wake check failed", e)
        }
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_desc)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(text)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }
}
