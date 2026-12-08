package com.tealsunltd.wakellm

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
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

    companion object {
        private const val STATE_CONTROLS_EXPANDED = "controls_expanded"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        scope.launch(Dispatchers.IO) {
            val pub = SshKeyManager.getPublicKeyOpenSsh(this@MainActivity)
            withContext(Dispatchers.Main) {
                if (pub.isNotBlank()) publicKeyText.text = pub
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
        // Pause the 10s status poller while waking so it can't flip the
        // status back to "Asleep" mid-wait; resume it when we are done.
        statusJob?.cancel()
        wakeJob = scope.launch(Dispatchers.IO) {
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
                    settings.broadcastIp,
                    settings.wolPort,
                    settings.macAddress,
                    settings.pcIp
                )
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.wake_failed, e.message ?: ""),
                        Toast.LENGTH_LONG
                    ).show()
                    setStatus(PcState.UNKNOWN)
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(this@MainActivity, R.string.wake_sent, Toast.LENGTH_SHORT).show()
            }
            // Poll until the WebUI answers, then load it.
            val deadline = System.currentTimeMillis() + 120_000
            while (System.currentTimeMillis() < deadline) {
                if (PcStatus.isAwake(settings.webUiUrl)) {
                    withContext(Dispatchers.Main) {
                        setStatus(PcState.AWAKE)
                        loadWebUi()
                    }
                    return@launch
                }
                delay(2000)
            }
            withContext(Dispatchers.Main) {
                setStatus(PcState.ASLEEP)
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
