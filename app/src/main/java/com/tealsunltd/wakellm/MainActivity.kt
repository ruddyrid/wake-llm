package com.tealsunltd.wakellm

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.ImageButton
import android.util.Log
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlin.collections.joinToString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class PcState {
    UNKNOWN, CHECKING, WAKING, AWAKE, ASLEEP
}

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var webView: WebView
    private lateinit var webNavigationBar: View
    private lateinit var webBackButton: Button
    private lateinit var webForwardButton: Button
    private lateinit var publicKeyText: TextView
    private lateinit var controlsPanel: View
    private lateinit var toggleControlsButton: ImageButton
    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private var statusJob: Job? = null
    private var wakeJob: Job? = null
    private var loadedUrl: String? = null
    private var controlsExpanded = true
    /** Last wake targets logged/shown (targets:ports, interface = Wi-Fi). */
    private var lastWakeTargets: String = ""
    /** Last wake error message, if any. */
    private var lastWakeError: String? = null

    companion object {
        private const val STATE_CONTROLS_EXPANDED = "controls_expanded"
        private const val TAG = "WakeLLM"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Capture uncaught exceptions to logcat so a launch crash is visible
        // instead of a silent autoclose.
        Thread.setDefaultUncaughtExceptionHandler { _, t ->
            Log.e(TAG, "Uncaught exception", t)
        }
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        webView = findViewById(R.id.webView)
        webNavigationBar = findViewById(R.id.webNavigationBar)
        webBackButton = findViewById(R.id.webBackButton)
        webForwardButton = findViewById(R.id.webForwardButton)
        publicKeyText = findViewById(R.id.publicKeyText)
        controlsPanel = findViewById(R.id.controlsPanel)
        toggleControlsButton = findViewById(R.id.toggleControlsButton)

        controlsExpanded = savedInstanceState?.getBoolean(STATE_CONTROLS_EXPANDED) ?: true
        updateControlsPanel()
        toggleControlsButton.setOnClickListener {
            controlsExpanded = !controlsExpanded
            updateControlsPanel()
        }

        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.cacheMode = WebSettings.LOAD_DEFAULT
        webView.settings.setSupportMultipleWindows(false)
        webView.webViewClient = WakeWebViewClient()
        updateWebNavigation()
        setStatus(PcState.CHECKING)

        webBackButton.setOnClickListener {
            if (webView.canGoBack()) webView.goBack()
        }
        webForwardButton.setOnClickListener {
            if (webView.canGoForward()) webView.goForward()
        }
        findViewById<Button>(R.id.webHomeButton).setOnClickListener { loadWebUi() }
        findViewById<Button>(R.id.wakeButton).setOnClickListener { onWakeClicked() }
        findViewById<Button>(R.id.browserButton).setOnClickListener { onOpenBrowserClicked() }
        findViewById<Button>(R.id.powerOffButton).setOnClickListener { onPowerOffClicked() }
        findViewById<Button>(R.id.sleepButton).setOnClickListener { onSleepClicked() }
        findViewById<Button>(R.id.settingsButton).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<Button>(R.id.copyKeyButton).setOnClickListener { copyPublicKey() }

        // SSH key is generated on first launch; show the public half.
        // Never let keystore/crypto issues crash the app on launch — the key
        // is only needed for Power Off/Sleep, not for Wake.
        scope.launch(Dispatchers.IO) {
            val pub = try {
                SshKeyManager.getPublicKeyOpenSsh(this@MainActivity)
            } catch (e: Exception) {
                Log.e(TAG, "SSH key init failed (non-fatal)", e)
                ""
            }
            withContext(Dispatchers.Main) {
                if (pub.isNotBlank()) publicKeyText.text = pub
                else publicKeyText.text = getString(R.string.ssh_key_not_ready)
            }
        }

        loadWebUiIfAwake()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_CONTROLS_EXPANDED, controlsExpanded)
        super.onSaveInstanceState(outState)
    }

    private fun updateControlsPanel() {
        controlsPanel.visibility = if (controlsExpanded) View.VISIBLE else View.GONE
        toggleControlsButton.contentDescription = getString(
            if (controlsExpanded) R.string.collapse_controls else R.string.expand_controls
        )
    }

    override fun onResume() {
        super.onResume()
        startStatusPolling()
    }

    override fun onPause() {
        statusJob?.cancel()
        super.onPause()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun startStatusPolling() {
        statusJob?.cancel()
        statusJob = scope.launch {
            while (isActive) {
                val awake = withContext(Dispatchers.IO) {
                    PcStatus.isAwake(Settings.load(this@MainActivity).webUiUrl)
                }
                setStatus(if (awake) PcState.AWAKE else PcState.ASLEEP)
                if (awake) {
                    // Reload when the WebUI URL changed in Settings; the
                    // old code only loaded once, so a new URL never showed
                    // until the app was restarted.
                    val url = Settings.load(this@MainActivity).webUiUrl
                    if (loadedUrl != url) loadWebUi()
                }
                delay(10_000)
            }
        }
    }

    private fun setStatus(state: PcState) {
        val (label, colorRes) = when (state) {
            PcState.AWAKE -> getString(R.string.status_awake) to R.color.status_awake
            PcState.ASLEEP -> getString(R.string.status_asleep) to R.color.status_asleep
            PcState.WAKING -> getString(R.string.status_waking) to R.color.status_unknown
            PcState.CHECKING -> getString(R.string.status_checking) to R.color.status_unknown
            PcState.UNKNOWN -> getString(R.string.status_unknown) to R.color.status_unknown
        }
        statusText.text = label
        statusText.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    private fun onWakeClicked() {
        // Ignore double-taps while a wake attempt is already running.
        if (wakeJob?.isActive == true) return
        val settings = Settings.load(this)
        setStatus(PcState.WAKING)
        runOnUiThread {
            statusText.text = getString(R.string.wake_sending)
        }
        // Pause the 10s status poller while waking so it can't flip the
        // status back to "Asleep" mid-wait; resume it when we are done.
        statusJob?.cancel()
        lastWakeError = null
        wakeJob = scope.launch(Dispatchers.IO) {
            // Human-readable mirror of the targets WakeOnLan.send will hit.
            val ports = listOf(settings.wolPort, 7)
            val targets = mutableListOf<String>()
            targets.add("${settings.broadcastIp}:${settings.wolPort}")
            targets.add("255.255.255.255:${settings.wolPort}")
            targets.add("${settings.broadcastIp}:7")
            targets.add("255.255.255.255:7")
            if (settings.pcIp.isNotBlank()) {
                targets.add("${settings.pcIp}:${settings.wolPort}")
                targets.add("${settings.pcIp}:7")
            }
            lastWakeTargets = targets.joinToString(", ")
            withContext(Dispatchers.Main) {
                Log.d(TAG, "Wake targets: $lastWakeTargets, interface=Wi-Fi")
            }

            try {
                // Don't send a packet at a PC that is already up.
                if (PcStatus.isAwake(settings.webUiUrl)) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            this@MainActivity,
                            R.string.wake_already_awake,
                            Toast.LENGTH_SHORT
                        ).show()
                        setStatus(PcState.AWAKE)
                        loadWebUi()
                    }
                    return@launch
                }
                WakeOnLan.send(
                    this@MainActivity,
                    settings.broadcastIp,
                    settings.wolPort,
                    settings.macAddress,
                    settings.pcIp
                )
            } catch (e: Exception) {
                lastWakeError = e.message ?: e.javaClass.simpleName
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.wake_failed, lastWakeError),
                        Toast.LENGTH_LONG
                    ).show()
                    setStatus(PcState.UNKNOWN)
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(this@MainActivity, R.string.wake_sent, Toast.LENGTH_SHORT).show()
            }
            // Poll until the WebUI answers, up to 120s. Auto re-send once at 30s
            // if there is still no answer. Show elapsed seconds + state.
            val start = System.currentTimeMillis()
            var resent = false
            var pcUp = false
            while (System.currentTimeMillis() - start < 120_000) {
                val elapsed = ((System.currentTimeMillis() - start) / 1000).toInt()
                if (!resent && elapsed >= 30) {
                    resent = true
                    withContext(Dispatchers.Main) {
                        statusText.text = getString(R.string.wake_resending)
                        Log.d(TAG, "Auto re-sending wake burst at 30s (no answer yet)")
                    }
                    try {
                        WakeOnLan.send(
                            this@MainActivity,
                            settings.broadcastIp,
                            settings.wolPort,
                            settings.macAddress,
                            settings.pcIp
                        )
                        withContext(Dispatchers.Main) {
                            Toast.makeText(
                                this@MainActivity,
                                R.string.wake_re_sent,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    } catch (e: Exception) {
                        lastWakeError = e.message ?: e.javaClass.simpleName
                        withContext(Dispatchers.Main) {
                            Log.e(TAG, "Auto re-send failed", e)
                            Toast.makeText(
                                this@MainActivity,
                                getString(R.string.wake_failed, lastWakeError),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
                if (PcStatus.isAwake(settings.webUiUrl)) {
                    pcUp = true
                    withContext(Dispatchers.Main) {
                        setStatus(PcState.AWAKE)
                        statusText.text = getString(R.string.wake_pc_up, elapsed)
                        loadWebUi()
                    }
                    break
                }
                withContext(Dispatchers.Main) {
                    statusText.text = getString(R.string.wake_waiting, elapsed)
                }
                delay(2000)
            }
            if (!pcUp) {
                lastWakeError = lastWakeError ?: "PC did not answer within 120s"
                withContext(Dispatchers.Main) {
                    setStatus(PcState.ASLEEP)
                    statusText.text = getString(R.string.wake_no_answer)
                    showWakeTimeoutDialog(settings, lastWakeTargets)
                }
            }
        }
        wakeJob?.invokeOnCompletion {
            // Resume the regular status polling once the wake attempt ends,
            // but only if the activity is still in the foreground — the
            // poller is onResume's job, not a background one.
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                startStatusPolling()
            }
        }
    }

    /** Plain-English timeout screen: targets/ports/interface + checklist + Copy diagnostics. */
    private fun showWakeTimeoutDialog(settings: AppSettings, targets: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        AlertDialog.Builder(this)
            .setTitle(R.string.wake_dialog_title)
            .setMessage(getString(R.string.wake_dialog_body, targets))
            .setPositiveButton(R.string.wake_btn_ok) { _, _ -> }
            .setNeutralButton(R.string.wake_btn_copy) { _, _ ->
                clipboard.setPrimaryClip(
                    ClipData.newPlainText("Wake LLM diagnostics", buildDiagnostics(settings))
                )
                Toast.makeText(this, R.string.diagnostics_copied, Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    /** Clipboard-only diagnostics: version, settings, last send log, last error, Android version. */
    private fun buildDiagnostics(settings: AppSettings): String {
        return listOf(
            "Wake LLM v1.0.7 (versionCode 8)",
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            "Package com.tealsunltd.wakellm",
            "",
            "Settings:",
            "  MAC: ${settings.macAddress}",
            "  Broadcast: ${settings.broadcastIp}",
            "  PC IP: ${settings.pcIp}",
            "  WoL port: ${settings.wolPort}",
            "",
            "Last send log:",
            "  Targets: $lastWakeTargets",
            "  Interface: Wi-Fi",
            "",
            "Last error: ${lastWakeError ?: "(none)"}"
        ).joinToString("\n")
    }

    private fun onOpenBrowserClicked() {
        val url = Settings.load(this).webUiUrl
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    private fun onPowerOffClicked() {
        AlertDialog.Builder(this)
            .setTitle(R.string.confirm_power_off_title)
            .setMessage(R.string.confirm_power_off_msg)
            .setPositiveButton(R.string.btn_power_off) { _, _ -> runPowerOff() }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun onSleepClicked() {
        AlertDialog.Builder(this)
            .setTitle(R.string.confirm_sleep_title)
            .setMessage(R.string.confirm_sleep_msg)
            .setPositiveButton(R.string.btn_sleep) { _, _ -> runSleep() }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun runPowerOff() {
        runPowerCommand(
            R.string.power_off_sent,
            R.string.power_off_failed,
            action = { settings -> SshPowerOff.powerOff(this@MainActivity, settings) },
            retry = { runPowerOff() }
        )
    }

    private fun runSleep() {
        runPowerCommand(
            R.string.sleep_sent,
            R.string.sleep_failed,
            action = { settings -> SshPowerOff.sleep(this@MainActivity, settings) },
            retry = { runSleep() }
        )
    }

    private fun runPowerCommand(
        successMessage: Int,
        failureMessage: Int,
        action: (AppSettings) -> SshPowerOff.Result,
        retry: () -> Unit
    ) {
        val settings = Settings.load(this)
        scope.launch(Dispatchers.IO) {
            val result = action(settings)
            withContext(Dispatchers.Main) {
                when (result) {
                    is SshPowerOff.Result.Success ->
                        Toast.makeText(
                            this@MainActivity,
                            successMessage,
                            Toast.LENGTH_LONG
                        ).show()

                    is SshPowerOff.Result.HostKeyUnknown ->
                        showHostKeyDialog(result.fingerprint, settings, retry)

                    is SshPowerOff.Result.Failure ->
                        Toast.makeText(
                            this@MainActivity,
                            getString(failureMessage, result.message),
                            Toast.LENGTH_LONG
                        ).show()
                }
            }
        }
    }

    private fun showHostKeyDialog(
        fingerprint: String,
        settings: AppSettings,
        onAccepted: () -> Unit
    ) {
        AlertDialog.Builder(this)
            .setTitle(R.string.hostkey_title)
            .setMessage(getString(R.string.hostkey_msg, fingerprint))
            .setPositiveButton(R.string.btn_accept) { _, _ ->
                SshPowerOff.acceptHostKey(this, settings.pcIp, settings.sshPort, fingerprint)
                onAccepted()
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun copyPublicKey() {
        val text = publicKeyText.text.toString()
        if (text.isBlank() || text == getString(R.string.ssh_key_not_ready)) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Wake LLM SSH public key", text))
        Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
    }

    private fun loadWebUiIfAwake() {
        scope.launch(Dispatchers.IO) {
            val settings = Settings.load(this@MainActivity)
            val awake = PcStatus.isAwake(settings.webUiUrl)
            withContext(Dispatchers.Main) {
                if (awake) {
                    loadWebUi()
                } else {
                    webView.loadData(
                        "<html><body><p>" + getString(R.string.webui_placeholder) +
                            "</p></body></html>",
                        "text/html",
                        "UTF-8"
                    )
                    updateWebNavigation()
                }
            }
        }
    }

    private fun loadWebUi() {
        val url = Settings.load(this).webUiUrl
        loadedUrl = url
        webView.loadUrl(url)
    }

    private fun updateWebNavigation(currentUrl: String? = webView.url) {
        val defaultUrl = Settings.load(this).webUiUrl
        val onDefaultPage = currentUrl.isNullOrBlank() || isSamePage(currentUrl, defaultUrl)
        webNavigationBar.visibility = if (onDefaultPage && !webView.canGoForward()) {
            View.GONE
        } else {
            View.VISIBLE
        }
        webBackButton.isEnabled = webView.canGoBack()
        webForwardButton.isEnabled = webView.canGoForward()
    }

    private fun isSamePage(firstUrl: String, secondUrl: String): Boolean {
        val first = Uri.parse(firstUrl)
        val second = Uri.parse(secondUrl)
        return first.scheme.equals(second.scheme, ignoreCase = true) &&
            first.host.equals(second.host, ignoreCase = true) &&
            effectivePort(first) == effectivePort(second) &&
            normalizedPath(first) == normalizedPath(second) &&
            first.query == second.query
    }

    private fun effectivePort(uri: Uri): Int = when {
        uri.port >= 0 -> uri.port
        uri.scheme.equals("https", ignoreCase = true) -> 443
        uri.scheme.equals("http", ignoreCase = true) -> 80
        else -> -1
    }

    private fun normalizedPath(uri: Uri): String =
        (uri.path ?: "/").trimEnd('/').ifEmpty { "/" }

    private fun isSameOrigin(first: Uri, second: Uri): Boolean =
        first.scheme.equals(second.scheme, ignoreCase = true) &&
            first.host.equals(second.host, ignoreCase = true) &&
            effectivePort(first) == effectivePort(second)

    private fun handleWebNavigation(url: Uri, hasGesture: Boolean): Boolean {
        if (!hasGesture || isSameOrigin(url, Uri.parse(Settings.load(this).webUiUrl))) {
            return false
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.external_link_title)
            .setMessage(getString(R.string.external_link_message, url.toString()))
            .setPositiveButton(R.string.btn_open_browser) { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, url))
                } catch (e: ActivityNotFoundException) {
                    Toast.makeText(this, R.string.external_link_failed, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
        return true
    }

    /** Friendly offline page instead of the browser's stock error page. */
    private inner class WakeWebViewClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(
            view: WebView,
            request: WebResourceRequest
        ): Boolean = handleWebNavigation(request.url, request.hasGesture())

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            super.onPageStarted(view, url, favicon)
            updateWebNavigation(url)
        }

        override fun onPageFinished(view: WebView, url: String) {
            super.onPageFinished(view, url)
            updateWebNavigation(url)
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: WebResourceError
        ) {
            if (request.isForMainFrame) showWebUiError()
        }
    }

    private fun showWebUiError() {
        loadedUrl = null
        webView.loadData(
            "<html><body><p>" + getString(R.string.webui_error) +
                "</p></body></html>",
            "text/html",
            "UTF-8"
        )
        updateWebNavigation()
    }
}
