package com.tealsunltd.wakellm

import java.net.HttpURLConnection
import java.net.URL

object PcStatus {

    /** Any HTTP response from the WebUI means the PC is up. */
    fun isAwake(webUiUrl: String, timeoutMs: Int = 2500): Boolean {
        return try {
            val conn = URL(webUiUrl).openConnection() as HttpURLConnection
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.requestMethod = "GET"
            conn.instanceFollowRedirects = true
            val code = conn.responseCode
            conn.disconnect()
            code in 100..599
        } catch (e: Exception) {
            false
        }
    }
}
