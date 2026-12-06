package com.tealsunltd.wakellm

import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class SettingsActivity : AppCompatActivity() {

    private lateinit var macEdit: EditText
    private lateinit var broadcastEdit: EditText
    private lateinit var wolPortEdit: EditText
    private lateinit var pcIpEdit: EditText
    private lateinit var webUiEdit: EditText
    private lateinit var sshUserEdit: EditText
    private lateinit var sshPortEdit: EditText
    private lateinit var autoWakeCheck: CheckBox

    private var parseErrorRes: Int = R.string.settings_invalid

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        macEdit = findViewById(R.id.macEdit)
        broadcastEdit = findViewById(R.id.broadcastEdit)
        wolPortEdit = findViewById(R.id.wolPortEdit)
        pcIpEdit = findViewById(R.id.pcIpEdit)
        webUiEdit = findViewById(R.id.webUiEdit)
        sshUserEdit = findViewById(R.id.sshUserEdit)
        sshPortEdit = findViewById(R.id.sshPortEdit)
        autoWakeCheck = findViewById(R.id.autoWakeCheck)

        fillFields(Settings.load(this))

        findViewById<Button>(R.id.saveButton).setOnClickListener {
            val parsed = parseFields()
            if (parsed == null) {
                Toast.makeText(this, parseErrorRes, Toast.LENGTH_LONG).show()
            } else {
                Settings.save(this, parsed)
                Toast.makeText(this, R.string.settings_saved, Toast.LENGTH_SHORT).show()
                finish()
            }
        }
        findViewById<Button>(R.id.resetButton).setOnClickListener {
            Settings.save(this, Settings.defaults())
            fillFields(Settings.defaults())
            Toast.makeText(this, R.string.settings_saved, Toast.LENGTH_SHORT).show()
        }
    }

    private fun fillFields(s: AppSettings) {
        macEdit.setText(s.macAddress)
        broadcastEdit.setText(s.broadcastIp)
        wolPortEdit.setText(s.wolPort.toString())
        pcIpEdit.setText(s.pcIp)
        webUiEdit.setText(s.webUiUrl)
        sshUserEdit.setText(s.sshUser)
        sshPortEdit.setText(s.sshPort.toString())
        autoWakeCheck.isChecked = s.autoWakeEnabled
    }

    private fun parseFields(): AppSettings? {
        val mac = macEdit.text.toString().trim()
        val broadcast = broadcastEdit.text.toString().trim()
        val wolPort = wolPortEdit.text.toString().trim().toIntOrNull()
        val pcIp = pcIpEdit.text.toString().trim()
        val webUi = webUiEdit.text.toString().trim()
        val sshUser = sshUserEdit.text.toString().trim()
        val sshPort = sshPortEdit.text.toString().trim().toIntOrNull()
        if (mac.isBlank() || broadcast.isBlank() || pcIp.isBlank() ||
            webUi.isBlank() || sshUser.isBlank()
        ) {
            parseErrorRes = R.string.settings_invalid
            return null
        }
        if (!isValidMac(mac)) {
            parseErrorRes = R.string.settings_invalid_mac
            return null
        }
        if (!isValidIpv4(broadcast) || !isValidIpv4(pcIp)) {
            parseErrorRes = R.string.settings_invalid_ip
            return null
        }
        if (wolPort == null || sshPort == null ||
            wolPort !in 1..65535 || sshPort !in 1..65535
        ) {
            parseErrorRes = R.string.settings_invalid
            return null
        }
        if (!webUi.startsWith("http://") && !webUi.startsWith("https://")) {
            parseErrorRes = R.string.settings_invalid
            return null
        }
        return AppSettings(
            macAddress = mac,
            broadcastIp = broadcast,
            wolPort = wolPort,
            pcIp = pcIp,
            webUiUrl = webUi,
            sshUser = sshUser,
            sshPort = sshPort,
            autoWakeEnabled = autoWakeCheck.isChecked
        )
    }

    /** 12 hex digits, with optional : or - separators. */
    private fun isValidMac(mac: String): Boolean {
        val clean = mac.replace(":", "").replace("-", "")
        return clean.length == 12 &&
            clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    }

    private fun isValidIpv4(ip: String): Boolean {
        val parts = ip.split(".")
        if (parts.size != 4) return false
        return parts.all { p ->
            p.toIntOrNull()?.let { it in 0..255 } == true
        }
    }
}
