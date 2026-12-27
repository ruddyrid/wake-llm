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
     * Sends the magic packet over Wi-Fi only, bound to the active Wi-Fi
     * network, with a multicast lock held, in 3 bursts (~100 ms apart).
     *
     * Per burst: subnet broadcast (setting), 255.255.255.255 and the
     * directed PC host (if set), each at the configured port and port 7.
     *
     * Never silent: every target/port/interface is logged and any exception
     * is logged and rethrown.
     */
    fun send(
        context: Context,
        broadcastIp: String,
        port: Int,
        mac: String,
        directHost: String? = null
    ) {
        val packet = buildMagicPacket(parseMac(mac))

        // a) Bind the socket to the active Wi-Fi network only.
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork
        if (network == null) {
            val msg = "Wake requires Wi-Fi: no active network"
            Log.e(TAG, msg)
            throw IllegalStateException(msg)
        }
        val capabilities = cm.getNetworkCapabilities(network)
        val isWifi = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        if (!isWifi) {
            val msg = "Wake requires Wi-Fi: active network is not Wi-Fi ($network, $capabilities)"
            Log.e(TAG, msg)
            throw IllegalStateException(msg)
        }
        Log.d(TAG, "Bound socket to Wi-Fi network: $network")

        // b) Multicast lock held for the duration of the sends.
        val wm = context.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wm.createMulticastLock("wake-llm-multicast").apply {
            setReferenceCounted(true)
        }
        lock.acquire()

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

        val socket = DatagramSocket()
        try {
            network.bindSocket(socket)
            socket.broadcast = true

            // c) 3 bursts ~100 ms apart.
            for (burst in 0 until 3) {
                for ((host, p) in targets) {
                    val address = InetAddress.getByName(host)
                    val dp = DatagramPacket(packet, packet.size, address, p)
                    try {
                        socket.send(dp)
                        Log.d(TAG, "Sent magic packet to $host:$p via $network")
                    } catch (e: Exception) {
                        // d) Log and rethrow — never silent.
                        Log.e(TAG, "Failed sending magic packet to $host:$p via $network", e)
                        throw e
                    }
                }
                if (burst < 2) {
                    try {
                        Thread.sleep(100)
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                        Log.e(TAG, "Wake burst sleep interrupted", e)
                        throw e
                    }
                }
            }
        } finally {
            lock.release()
            socket.close()
        }
    }
}
