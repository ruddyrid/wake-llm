package com.tealsunltd.wakellm

import android.content.Context

/** All user-editable settings. Defaults match Rodolfo's actual setup. */
data class AppSettings(
    val macAddress: String = Defaults.MAC,
    val broadcastIp: String = Defaults.BROADCAST,
    val wolPort: Int = Defaults.WOL_PORT,
    val pcIp: String = Defaults.PC_IP,
    val webUiUrl: String = Defaults.WEBUI_URL,
    val sshUser: String = Defaults.SSH_USER,
    val sshPort: Int = Defaults.SSH_PORT,
    val autoWakeEnabled: Boolean = true
)

object Defaults {
    const val MAC = "AA:BB:CC:DD:EE:FF"
    const val BROADCAST = "192.168.1.255"
    const val WOL_PORT = 9
    const val PC_IP = "192.168.1.100"
    const val WEBUI_URL = "http://192.168.1.100:8080"
    const val SSH_USER = "user"
    const val SSH_PORT = 22
}

object Settings {
    private const val PREFS = "wake_llm_settings"

    fun load(context: Context): AppSettings {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return AppSettings(
            macAddress = p.getString("mac", Defaults.MAC) ?: Defaults.MAC,
            broadcastIp = p.getString("broadcast", Defaults.BROADCAST) ?: Defaults.BROADCAST,
            wolPort = p.getInt("wol_port", Defaults.WOL_PORT),
            pcIp = p.getString("pc_ip", Defaults.PC_IP) ?: Defaults.PC_IP,
            webUiUrl = p.getString("webui_url", Defaults.WEBUI_URL) ?: Defaults.WEBUI_URL,
            sshUser = p.getString("ssh_user", Defaults.SSH_USER) ?: Defaults.SSH_USER,
            sshPort = p.getInt("ssh_port", Defaults.SSH_PORT),
            autoWakeEnabled = p.getBoolean("auto_wake", true)
        )
    }

    fun save(context: Context, s: AppSettings) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("mac", s.macAddress)
            .putString("broadcast", s.broadcastIp)
            .putInt("wol_port", s.wolPort)
            .putString("pc_ip", s.pcIp)
            .putString("webui_url", s.webUiUrl)
            .putString("ssh_user", s.sshUser)
            .putInt("ssh_port", s.sshPort)
            .putBoolean("auto_wake", s.autoWakeEnabled)
            .apply()
    }

    fun defaults() = AppSettings()
}
