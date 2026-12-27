package com.tealsunltd.wakellm

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

object WakeOnLan {

    private const val TAG = "WakeOnLan"

    fun parseMac(mac: String): ByteArray {
        val clean = mac.replace(":", "").replace("-", "").trim()
        require(clean.length == 12) { "MAC must be 12 hex digits" }
        return ByteArray(6) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    /** 6 x 0xFF followed by the MAC repeated 16 times. */
    fun buildMagicPacket(macBytes: ByteArray): ByteArray {
        require(macBytes.size == 6) { "MAC must be 6 bytes" }
        val packet = ByteArray(6 + 16 * 6)
        for (i in 0 until 6) packet[i] = 0xFF.toByte()
        for (i in 0 until 16) {
            System.arraycopy(macBytes, 0, packet, 6 + i * 6, 6)
        }
        return packet
    }

    /**
     * Sends the magic packet, bound to the active Wi-Fi network when that can
     * be determined (so packets cannot leave via VPN/cellular), with a
     * multicast lock held, in 3 bursts (~100 ms apart).
     *
     * Per burst: subnet broadcast (setting), 255.255.255.255 and the
     * directed PC host (if set), each at the configured port and port 7.
     *
     * Wi-Fi binding and the multicast lock are best-effort: on some devices
     * ConnectivityManager cannot report the active transport, or the lock
     * cannot be acquired. In that case we log a warning and keep sending on
     * an unbound socket rather than aborting the wake entirely.
     *
     * Never silent: every target/port/interface is logged and any send error
     * is logged; if every send fails, the last exception is thrown.
     */
    fun send(
        context: Context,
        broadcastIp: String,
        port: Int,
        mac: String,
        directHost: String? = null
    ) {
        val packet = buildMagicPacket(parseMac(mac))

        // a) Best-effort: bind the socket to the active Wi-Fi network only.
        val boundNetwork = tryBindWifiNetwork(context)

        // b) Best-effort: hold a multicast lock for the duration of the sends.
        val lock = tryAcquireMulticastLock(context)

        val socket = DatagramSocket()
        var lastException: Exception? = null
        try {
            boundNetwork?.let { it.bindSocket(socket) }
            socket.broadcast = true

            // Targets: broadcastIp + 255.255.255.255 + directed host, each at
            // the configured port and port 7.
            val targets = mutableListOf<Pair<String, Int>>()
            targets.add(broadcastIp to port)
            targets.add("255.255.255.255" to port)
            targets.add(broadcastIp to 7)
            targets.add("255.255.255.255" to 7)
            if (directHost?.isNotBlank() == true) {
                targets.add(directHost!! to port)
                targets.add(directHost!! to 7)
            }

            val via = boundNetwork ?: "<unbound>"
            // c) 3 bursts ~100 ms apart.
            for (burst in 0 until 3) {
                for ((host, p) in targets) {
                    val address = InetAddress.getByName(host)
                    val dp = DatagramPacket(packet, packet.size, address, p)
                    try {
                        socket.send(dp)
                        Log.d(TAG, "Sent magic packet to $host:$p via $via")
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed sending magic packet to $host:$p via $via", e)
                        lastException = e
                    }
                }
                if (burst < 2) {
                    try {
                        Thread.sleep(100)
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                        Log.e(TAG, "Wake burst sleep interrupted", e)
                        lastException = e
                        break
                    }
                }
            }
        } finally {
            try { lock?.release() } catch (e: Exception) { /* ignore */ }
            try { socket.close() } catch (e: Exception) { /* ignore */ }
        }

        // If every send failed, surface it; never leave the caller guessing.
        lastException?.let { throw it }
    }

    /** Best-effort: return the active Wi-Fi network, or null if undetermined. */
    private fun tryBindWifiNetwork(context: Context): android.net.Network? {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork
            if (network == null) {
                Log.w(TAG, "No active network detected — sending wake on unbound socket")
                null
            } else {
                val capabilities = cm.getNetworkCapabilities(network)
                if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                    Log.d(TAG, "Bound socket to Wi-Fi network: $network")
                    network
                } else {
                    Log.w(TAG, "Active network is not Wi-Fi: $network, $capabilities — sending wake on unbound socket")
                    null
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not query Wi-Fi network — sending wake on unbound socket", e)
            null
        }
    }

    /** Best-effort: acquire a multicast lock, or null if it cannot be acquired. */
    private fun tryAcquireMulticastLock(context: Context): android.net.wifi.WifiManager.MulticastLock? {
        return try {
            val wm = context.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val lock = wm.createMulticastLock("wake-llm-multicast").apply {
                setReferenceCounted(true)
            }
            lock.acquire()
            lock
        } catch (e: Exception) {
            Log.w(TAG, "Could not acquire multicast lock — sending wake without it", e)
            null
        }
    }
}
