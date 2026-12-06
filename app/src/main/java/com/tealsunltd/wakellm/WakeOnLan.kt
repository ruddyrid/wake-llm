package com.tealsunltd.wakellm

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

object WakeOnLan {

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
     * Sends the magic packet to the subnet broadcast address, and also as a
     * directed packet to the PC itself. The directed copy helps when the
     * phone is on the WireGuard VPN, where broadcast traffic may not be
     * forwarded through the tunnel.
     */
    fun send(broadcastIp: String, port: Int, mac: String, directHost: String? = null) {
        val packet = buildMagicPacket(parseMac(mac))
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.send(
                DatagramPacket(packet, packet.size, InetAddress.getByName(broadcastIp), port)
            )
            if (!directHost.isNullOrBlank()) {
                socket.send(
                    DatagramPacket(packet, packet.size, InetAddress.getByName(directHost), port)
                )
            }
        }
    }
}
