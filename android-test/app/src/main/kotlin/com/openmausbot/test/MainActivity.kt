package com.openmausbot.test

import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.BufferedInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import android.util.Log
import android.view.ViewGroup
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MainActivity : Activity() {

    private var webView: WebView? = null
    private var accessibilityPrompt: Runnable? = null
    private var webBridge: Any? = null
    private var webChrome: WebChromeClient? = null
    private var chooserCallback: ValueCallback<Array<Uri>>? = null
    private var scope: CoroutineScope? = null
    private var statusJob: Job? = null

    private lateinit var bootScreen: LinearLayout
    private lateinit var bootStatus: TextView
    private lateinit var bootLog: TextView
    private lateinit var retryButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        instance = this
        if (intent?.action == Intent.ACTION_VIEW) pendingDeepLink = intent.dataString
        setContentView(R.layout.activity_main)
        bootScreen = findViewById(R.id.boot_screen)
        bootStatus = findViewById(R.id.boot_status_text)
        bootLog = findViewById(R.id.boot_log_text)
        retryButton = findViewById(R.id.boot_retry_button)
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        val phonePermissions = arrayOf(
            android.Manifest.permission.READ_CALL_LOG,
            android.Manifest.permission.READ_SMS,
            android.Manifest.permission.READ_CONTACTS,
            android.Manifest.permission.READ_CALENDAR,
        ).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (phonePermissions.isNotEmpty()) requestPermissions(phonePermissions.toTypedArray(), REQUEST_PHONE_DATA)
        styleSystemBars()
        applyInsets()
        retryButton.setOnClickListener {
            bootLog.visibility = View.GONE
            startHostService()
        }
        updateReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
                if (id != updateDownloadId) return
                val downloaded = getSystemService(DownloadManager::class.java).getUriForDownloadedFile(id) ?: return
                if (signaturesDiffer(downloaded, id)) return
                val install = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                    setDataAndType(downloaded, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                }
                updateInstalling = true
                runCatching { startActivity(install) }
            }
        }
        registerReceiver(updateReceiver, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE))
        cleanupUpdateApks()
        val prompt = Runnable {
            if (!isFinishing && !isDestroyed) FloatingBubbles.instance?.ensureAccessibility(this)
        }
        accessibilityPrompt = prompt
        Handler(Looper.getMainLooper()).postDelayed(prompt, 800)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        statusJob = scope?.launch {
            NodeState.status.collect { status -> render(status) }
        }
        startHostService()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        startHostService()
        intent.dataString?.let { dispatchDeepLink(it) }
    }

    private var pendingDeepLink: String? = null
    private var pageReady = false

    /** Turns an openmausbot:// link into the DOM event the page already listens for
     * the Electron shell's equivalents of (chat links, Settings sections, installs).
     * The window queue is the page's own contract for links that arrive before its
     * listeners mount (src/lib/deep-link-events.ts). */
    private fun dispatchDeepLink(url: String) {
        val view = webView
        if (view == null || !pageReady) {
            pendingDeepLink = url
            return
        }
        val host = url.substringAfter("://", "").substringBefore("/").substringBefore("?")
        val delivery = when (host) {
            "thread", "bot" -> "omb:chat-link" to url
            "cloud" -> "omb:open-settings" to "cloud"
            "organization" -> "omb:open-settings" to "organization"
            "install" -> {
                val target = Uri.parse(url).getQueryParameter("url")
                if (target.isNullOrBlank()) return
                "omb:package-install" to target
            }
            else -> return
        }
        val event = org.json.JSONObject.quote(delivery.first)
        val detail = org.json.JSONObject.quote(delivery.second)
        val script = "window.ombDeepLinkQueue = (window.ombDeepLinkQueue || []).concat([[$event, $detail]]);" +
            "window.dispatchEvent(new CustomEvent($event, { detail: $detail }))"
        view.evaluateJavascript(script, null)
    }

    private fun startHostService() {
        val service = Intent(this, NodeHostService::class.java)
        startForegroundService(service)
    }

    private var sawPaired = false
    private var updateDownloadId = -1L
    private var updateInstalling = false
    private var mismatchCheckedFor = -1L
    private var mismatchResult = false
    private var updateReceiver: BroadcastReceiver? = null

    private fun render(status: NodeState.Status) {
        if (status.phase == NodeState.Phase.Ready) {
            // Attach before pairing, not after: CookieManager drops cookies set while no WebView exists
            // yet, so a session minted during boot was never kept. The page may open on the pairing
            // screen; once the session is stored, it is reloaded in place.
            attachWebView()
            if (status.paired && !sawPaired && webView != null) {
                sawPaired = true
                webView?.reload()
            }
            return
        }
        when (status.phase) {
            NodeState.Phase.Failed,
            NodeState.Phase.BundleMissing,
            NodeState.Phase.RuntimeMissing,
            -> showBoot(describe(status), status.logTail, failure = true)
            else -> showBoot(describe(status), status.logTail)
        }
    }

    private fun describe(status: NodeState.Status): String {
        val detail = status.detail.takeIf { it.isNotEmpty() }
        return when (status.phase) {
            NodeState.Phase.Idle -> getString(R.string.boot_idle)
            NodeState.Phase.Extracting -> getString(R.string.status_extracting)
            NodeState.Phase.BundleMissing -> getString(R.string.status_bundle_missing)
            NodeState.Phase.RuntimeMissing -> getString(R.string.status_runtime_missing)
            NodeState.Phase.Starting -> getString(R.string.status_starting) + detail?.let { " — $it" }.orEmpty()
            NodeState.Phase.Running -> getString(R.string.status_running)
            NodeState.Phase.Ready -> if (status.paired) getString(R.string.status_ready) else getString(R.string.status_pairing)
            NodeState.Phase.Failed -> getString(R.string.status_failed) + detail?.let { "\n$it" }.orEmpty()
            NodeState.Phase.Stopped -> getString(R.string.status_stopped) + detail?.let { " — $it" }.orEmpty()
        }
    }

    private fun showBoot(text: String, logTail: String = "", failure: Boolean = false) {
        if (webView != null) {
            if (failure) detachWebView() else return
        }
        bootScreen.visibility = View.VISIBLE
        bootStatus.text = text
        retryButton.visibility = if (failure) View.VISIBLE else View.GONE
        if (logTail.isNotBlank() && failure) {
            bootLog.text = logTail
            bootLog.visibility = View.VISIBLE
        } else {
            bootLog.visibility = View.GONE
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun attachWebView() {
        if (webView != null) return
        if (Build.VERSION.SDK_INT >= 19) WebView.setWebContentsDebuggingEnabled(true)
        val root = findViewById<ViewGroup>(R.id.root)
        val view = WebView(this)
        view.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        view.setBackgroundColor(WINDOW_COLOR)
        view.isVerticalScrollBarEnabled = false
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        cookies.setAcceptThirdPartyCookies(view, false)
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            // The local server marks index.html no-cache and content-hashed /assets/* immutable, so a new
            // bundle is picked up from the page while its chunks stay cached between launches.
            cacheMode = WebSettings.LOAD_DEFAULT
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            useWideViewPort = false
            loadWithOverviewMode = false
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            userAgentString = "$userAgentString SpokyBot/1.0"
        }
        // The web UI's notifications ride the web Notification API, which a plain
        // WebView never grants; the bridge stands in for it.
        val bridge = object {
                @android.webkit.JavascriptInterface
                fun capabilitiesJson(): String = CAPABILITIES_JSON

                /** Native dictation: Android's recognizer speaks the same protocol the desktop's helper does. */
                @android.webkit.JavascriptInterface
                fun speechStart(): Boolean {
                    runOnUiThread { startSpeech() }
                    return true
                }

                @android.webkit.JavascriptInterface
                fun speechStop() {
                    runOnUiThread { stopSpeech() }
                }

                @android.webkit.JavascriptInterface
                fun buildVersion(): String = runCatching {
                    File(filesDir, "omb-installed/VERSION").readText().trim()
                }.getOrDefault("unknown")

                @android.webkit.JavascriptInterface
                fun notify(title: String, body: String, silent: Boolean) {
                    postBotNotification(title, body, silent)
                }

                @android.webkit.JavascriptInterface
                fun notifyWithBot(title: String, body: String, silent: Boolean, botId: String, threadId: String, avatarUrl: String) {
                    val bubbles = FloatingBubbles.instance
                    if (bubbles?.isAccessibilityEnabled() == true) {
                        if (botId.isNotBlank() && bubbles.showForNotification(botId, threadId, avatarUrl, title, body)) return
                    } else {
                        runOnUiThread { bubbles?.ensureAccessibility(this@MainActivity) }
                    }
                    postBotNotification(title, body, silent)
                }

                @android.webkit.JavascriptInterface
                fun openFullApp(botId: String, threadId: String) {
                    FloatingBubbles.instance?.openFullApp(botId, threadId)
                }

                @android.webkit.JavascriptInterface
                fun setBotAvatars(json: String) {
                    runCatching {
                        val obj = org.json.JSONObject(json)
                        val map = HashMap<String, String>()
                        for (key in obj.keys()) obj.optString(key).takeIf { it.isNotBlank() }?.let { map[key] = it }
                        FloatingBubbles.instance?.setBotFaces(map)
                    }
                }

                @android.webkit.JavascriptInterface
                fun setSkin(skin: String) {
                    if (skin.isNotBlank()) {
                        getSharedPreferences("floating-bubbles", Context.MODE_PRIVATE)
                            .edit().putString("skin", skin).apply()
                    }
                }

                @android.webkit.JavascriptInterface
                fun openExternal(url: String) {
                    if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) return
                    runOnUiThread { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
                }

                @android.webkit.JavascriptInterface
                fun saveBackup(url: String, filename: String) {
                    if (filename.isBlank()) return
                    val parsed = loopbackHttpUrl(url) ?: return
                    if (!parsed.path.startsWith("/api/workspace-backup/download/")) return
                    beginSave(PendingWrite(filename, "application/json", parsed.toString(), null))
                }

                /** A server-served file (attachment, activity export): streamed with the WebView's session cookie. */
                @android.webkit.JavascriptInterface
                fun download(url: String, filename: String, mimeType: String) {
                    if (filename.isBlank()) return
                    val parsed = loopbackHttpUrl(url) ?: return
                    beginSave(PendingWrite(filename, mimeType.orOctetStream(), parsed.toString(), null))
                }

                /** A page-side Blob (blob:/data: URLs are unfetchable from here, so the UI ships the bytes). */
                @android.webkit.JavascriptInterface
                fun downloadBase64(filename: String, mimeType: String, base64: String) {
                    if (filename.isBlank() || base64.isBlank()) return
                    val bytes = runCatching {
                        android.util.Base64.decode(base64, android.util.Base64.DEFAULT)
                    }.getOrNull() ?: return
                    beginSave(PendingWrite(filename, mimeType.orOctetStream(), null, bytes))
                }

                /** Fetch our latest release APK and hand it to the installer when the download finishes. */
                @android.webkit.JavascriptInterface
                fun installUpdate(url: String, filename: String) {
                    if (url.isBlank() || filename.isBlank()) return
                    runOnUiThread {
                        if (!packageManager.canRequestPackageInstalls()) {
                            runCatching {
                                startActivity(Intent(
                                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:$packageName"),
                                ))
                            }
                            return@runOnUiThread
                        }
                        if (!updateInstalling) cleanupUpdateApks()
                        val manager = getSystemService(DownloadManager::class.java)
                        val request = DownloadManager.Request(Uri.parse(url))
                            .setTitle("SpokyBot update")
                            .setDescription(filename)
                            .setDestinationInExternalFilesDir(this@MainActivity, Environment.DIRECTORY_DOWNLOADS, filename)
                            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                            .setAllowedOverMetered(true)
                        val id = manager.enqueue(request)
                        updateDownloadId = id
                        getSharedPreferences("omb_updates", Context.MODE_PRIVATE)
                            .edit().putStringSet("downloads", setOf(id.toString())).apply()
                    }
                }

                @android.webkit.JavascriptInterface
                fun downloadStatusJson(): String = try {
                    downloadStatus()
                } catch (e: Exception) {
                    org.json.JSONObject().put("state", "failed").put("error", e.toString()).toString()
                }

                private fun downloadStatus(): String {
                    if (updateInstalling) return org.json.JSONObject().put("state", "installing").toString()
                    if (updateDownloadId < 0L) return org.json.JSONObject().put("state", "idle").toString()
                    val cursor = getSystemService(DownloadManager::class.java)
                        .query(DownloadManager.Query().setFilterById(updateDownloadId)) ?: return org.json.JSONObject().put("state", "idle").toString()
                    cursor.use {
                        if (!it.moveToNext()) return org.json.JSONObject().put("state", "idle").toString()
                        val status = it.getInt(it.getColumnIndex(DownloadManager.COLUMN_STATUS))
                        val total = it.getLong(it.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)).coerceAtLeast(1L)
                        val done = it.getLong(it.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                        val state = when (status) {
                            DownloadManager.STATUS_SUCCESSFUL -> "downloaded"
                            DownloadManager.STATUS_FAILED -> "failed"
                            DownloadManager.STATUS_PAUSED -> "paused"
                            else -> "downloading"
                        }
                        val result = org.json.JSONObject()
                            .put("state", state)
                            .put("percent", (done * 100 / total).toInt().coerceIn(0, 100))
                            .put("bytes", done)
                            .put("total", total)
                        if (state == "downloaded") {
                            val uri = getSystemService(DownloadManager::class.java).getUriForDownloadedFile(updateDownloadId)
                            if (uri != null) result.put("mismatch", signaturesDiffer(uri, updateDownloadId))
                        }
                        return result.toString()
                    }
                }

                @android.webkit.JavascriptInterface
                fun backgroundShellJson(): String = try {
                    BackgroundDisplay(this@MainActivity).start()
                } catch (e: Exception) {
                    val detail = generateSequence<Throwable>(e) { it.cause }.map { it.toString() }.take(5).joinToString(" <- ")
                    org.json.JSONObject().put("error", detail).toString()
                }

                @android.webkit.JavascriptInterface
                fun backgroundShellSizedJson(width: Int, height: Int, dpi: Int): String = try {
                    backgroundStopJson()
                    BackgroundDisplay(this@MainActivity).start(width, height, dpi)
                } catch (e: Exception) {
                    org.json.JSONObject().put("error", e.toString()).toString()
                }

                @android.webkit.JavascriptInterface
                fun backgroundStopJson(): String = try {
                    val state = File("/data/local/tmp/omb-agent.json")
                    val pid = runCatching {
                        Regex("\"pid\":(\\d+)").find(state.readText())?.groupValues?.get(1)?.toIntOrNull()
                    }.getOrNull()
                    val adb = AdbClient(this@MainActivity)
                    if (pid != null) adb.shell("127.0.0.1", 5555, "kill $pid", 8_000, false)
                    adb.shell("127.0.0.1", 5555, "rm -f /data/local/tmp/omb-agent.json", 8_000, false)
                    "{\"ok\":true}"
                } catch (e: Exception) {
                    org.json.JSONObject().put("error", e.toString()).toString()
                }

                @android.webkit.JavascriptInterface
                fun pairStatusJson(): String {
                    val wifiOn = android.provider.Settings.Global.getInt(
                        this@MainActivity.contentResolver, "adb_wifi_enabled", 0,
                    ) == 1
                    val paired = wifiOn && this@MainActivity
                        .getSharedPreferences("omb_pairing", android.content.Context.MODE_PRIVATE)
                        .getBoolean("paired", false)
                    return org.json.JSONObject().put("paired", paired).toString()
                }

                @android.webkit.JavascriptInterface
                fun pairDeviceJson(code: String): String = try {
                    val result = AdbPairing(this@MainActivity).pair(code)
                    if (result.contains("\"ok\":true")) {
                        this@MainActivity.getSharedPreferences("omb_pairing", android.content.Context.MODE_PRIVATE)
                            .edit().putBoolean("paired", true).apply()
                    }
                    result
                } catch (e: Exception) {
                    org.json.JSONObject().put("error", e.toString()).toString()
                }

                @android.webkit.JavascriptInterface
                fun backgroundDisplayIdJson(): String {
                    val id = runCatching {
                        Regex("\"displayId\":(\\d+)").find(File("/data/local/tmp/omb-agent.json").readText())?.groupValues?.get(1)?.toIntOrNull()
                    }.getOrNull()
                    return org.json.JSONObject().put("displayId", id ?: -1).toString()
                }

                @android.webkit.JavascriptInterface
                fun backgroundInputJson(json: String): String {
                    return try {
                        val fields = org.json.JSONObject(json)
                        val display = org.json.JSONObject(backgroundDisplayIdJson()).optInt("displayId", -1)
                        if (display <= 0) return "{\"error\":\"No agent display\"}"
                        val action = fields.optString("action")
                        val command = when (action) {
                            "tap" -> "input -d $display tap ${fields.optInt("x")} ${fields.optInt("y")}"
                            "swipe" -> "input -d $display swipe ${fields.optInt("x")} ${fields.optInt("y")} ${fields.optInt("x2")} ${fields.optInt("y2")} 300"
                            "key" -> {
                                val key = fields.optString("key")
                                if (!key.matches(Regex("[A-Za-z_0-9]+"))) return "{\"error\":\"Invalid key\"}"
                                "input -d $display keyevent $key"
                            }
                            else -> return "{\"error\":\"Unknown input action\"}"
                        }
                        AdbClient(this@MainActivity).shell("127.0.0.1", 5555, command, 8_000, false)
                        "{\"ok\":true}"
                    } catch (e: Exception) {
                        org.json.JSONObject().put("error", e.toString()).toString()
                    }
                }

                @android.webkit.JavascriptInterface
                fun backgroundWake(): String = try {
                    AdbClient(this@MainActivity).shell("127.0.0.1", 5555, "input keyevent 224", 8_000, false)
                    "{\"ok\":true}"
                } catch (e: Exception) {
                    org.json.JSONObject().put("error", e.toString()).toString()
                }

                @android.webkit.JavascriptInterface
                fun backgroundLaunchJson(packageName: String): String = try {
                    BackgroundDisplay(this@MainActivity).launch(packageName)
                } catch (e: Exception) {
                    org.json.JSONObject().put("error", e.toString()).toString()
                }

                @android.webkit.JavascriptInterface
                fun installedAppsJson(): String {
                    val pm = packageManager
                    val out = org.json.JSONArray()
                    val apps = pm.getInstalledPackages(0).sortedBy { it.applicationInfo?.loadLabel(pm)?.toString().orEmpty() }
                    for (info in apps) {
                        val label = info.applicationInfo?.loadLabel(pm)?.toString().orEmpty()
                        val pkg = info.packageName.orEmpty()
                        if (label.isBlank() || pkg.isBlank()) continue
                        if (info.applicationInfo?.flags?.and(android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0) continue
                        out.put(org.json.JSONObject().put("name", label).put("package", pkg))
                        if (out.length() >= 250) break
                    }
                    return out.toString()
                }

                @android.webkit.JavascriptInterface
                fun openApp(packageName: String) {
                    if (!packageName.matches(Regex("[A-Za-z0-9_.]+"))) return
                    runOnUiThread {
                        runCatching {
                            val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return@runOnUiThread
                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            startActivity(intent)
                        }
                    }
                }

                @android.webkit.JavascriptInterface
                fun uninstallApp() {
                    runOnUiThread {
                        runCatching {
                            startActivity(Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.parse("package:$packageName")))
                        }
                    }
                }

                @android.webkit.JavascriptInterface
                fun backupData() {
                    runOnUiThread {
                        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "application/zip"
                            putExtra(Intent.EXTRA_TITLE, "spokybot-backup.zip")
                        }
                        runCatching { startActivityForResult(intent, REQUEST_BACKUP) }
                    }
                }

                @android.webkit.JavascriptInterface
                fun restoreData() {
                    runOnUiThread {
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "application/zip"
                        }
                        runCatching { startActivityForResult(intent, REQUEST_RESTORE) }
                    }
                }

                @android.webkit.JavascriptInterface
                fun phoneDataJson(): String = try {
                    phoneDataSnapshot()
                } catch (e: Exception) {
                    org.json.JSONObject().put("error", e.toString()).toString()
                }

                private fun phoneDataSnapshot(): String {
                    val root = org.json.JSONObject()
                    val granted = org.json.JSONArray()
                    val wanted = listOf(
                        "calls" to android.Manifest.permission.READ_CALL_LOG,
                        "sms" to android.Manifest.permission.READ_SMS,
                        "contacts" to android.Manifest.permission.READ_CONTACTS,
                        "calendar" to android.Manifest.permission.READ_CALENDAR,
                    )
                    val allowed = mutableSetOf<String>()
                    for ((name, permission) in wanted) {
                        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
                            granted.put(name)
                            allowed.add(name)
                        }
                    }
                    if (android.provider.Settings.Secure.getString(contentResolver, "enabled_notification_listeners")?.contains(packageName) == true) granted.put("notifications")
                    root.put("granted", granted)
                    if ("calls" in allowed) root.put("calls", readCalls())
                    if ("sms" in allowed) root.put("sms", readSms())
                    if ("contacts" in allowed) root.put("contacts", readContacts())
                    if ("calendar" in allowed) root.put("events", readEvents())
                    if (granted.toString().contains("notifications")) root.put("notifications", org.json.JSONArray(PhoneNotificationsService.recent(this@MainActivity)))
                    return root.toString()
                }

                @android.webkit.JavascriptInterface
                fun requestPhonePermissions() {
                    val permissions = arrayOf(
                        android.Manifest.permission.READ_CALL_LOG,
                        android.Manifest.permission.READ_SMS,
                        android.Manifest.permission.READ_CONTACTS,
                        android.Manifest.permission.READ_CALENDAR,
                    ).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
                    if (permissions.isNotEmpty()) requestPermissions(permissions.toTypedArray(), REQUEST_PHONE_DATA)
                }

                @android.webkit.JavascriptInterface
                fun openNotificationSettings() {
                    runCatching { startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                }
        }
        webBridge = bridge
        view.addJavascriptInterface(bridge, "ombAndroidCaps")
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.scheme == "http" && (url.host == "127.0.0.1" || url.host == "localhost")) return false
                // The UI's own docs/help links leave the app's loopback origin:
                // open them with the system's browser, never inside the paired WebView.
                if (url.scheme == "http" || url.scheme == "https") {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, url)) }
                }
                return true
            }

            override fun onPageFinished(view: WebView, url: String) {
                pageReady = true
                pendingDeepLink?.let { link ->
                    pendingDeepLink = null
                    dispatchDeepLink(link)
                }
                // The bundle is served to a page with no session too, so the page itself cannot tell
                // it was never paired. Asking from here is what recovers a reinstall, which clears the
                // WebView's cookies while the data folder keeps the server's sessions registry.
                view.evaluateJavascript(
                    "fetch('/api/auth/session',{credentials:'include'}).then(r=>r.ok?'ok':('no-'+r.status)).catch(()=>'no-net')",
                ) { result ->
                    // "ok" means this WebView holds a session; anything else means it needs one, and
                    // the server's own pages cannot tell. Asking from here recovers a reinstall,
                    // which clears the WebView's cookies while the data folder keeps the registry.
                    val fine = result?.contains("\"ok\"") == true
                    if (!fine && NodeState.status.value.phase == NodeState.Phase.Ready) NodeHostService.requestPairing()
                }
                view.evaluateJavascript(
                    "(window.ombAndroidCaps ? 'bridge:' + ombAndroidCaps.capabilitiesJson().slice(0, 60) + ' notify:' + typeof ombAndroidCaps.notify : 'bridge:MISSING')",
                ) { result -> android.util.Log.d("OMBTest", "caps $result") }
            }
        }
        view.setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            // Anchors with `download` reach here; a loopback file needs the session
            // cookie, which an external browser opened via ACTION_VIEW would not have.
            val loopback = loopbackHttpUrl(url)
            if (loopback != null) {
                beginSave(
                    PendingWrite(
                        filename = downloadFilename(contentDisposition, url),
                        mimeType = mimeType.orOctetStream(),
                        url = loopback.toString(),
                        bytes = null,
                    ),
                )
            } else {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            }
        }
        val chrome = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                val origin = request.origin
                val fromApp = origin?.host == "127.0.0.1" || origin?.host == "localhost"
                val audio = request.resources.filter { it == PermissionRequest.RESOURCE_AUDIO_CAPTURE }
                if (!fromApp || audio.isEmpty()) {
                    request.deny()
                    return
                }
                if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    runOnUiThread { request.grant(audio.toTypedArray()) }
                } else {
                    pendingMicRequest = request to audio.toTypedArray()
                    requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
                }
            }

            override fun onShowFileChooser(
                view: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams,
            ): Boolean {
                chooserCallback?.onReceiveValue(null)
                chooserCallback = callback
                pendingCaptureUri = null
                val picker = params.createIntent().addCategory(Intent.CATEGORY_OPENABLE)
                val capture = cameraCaptureIntent(params)
                val intent = if (capture == null) picker else Intent(Intent.ACTION_CHOOSER).apply {
                    putExtra(Intent.EXTRA_INTENT, picker)
                    putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(capture))
                    // The system chooser forwards grants carried on itself, not on the
                    // initial intents, so the capture uri rides as clip data too.
                    pendingCaptureUri?.let { clipData = android.content.ClipData.newUri(contentResolver, "photo", it) }
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
                return try {
                    startActivityForResult(intent, REQUEST_FILE)
                    true
                } catch (e: android.content.ActivityNotFoundException) {
                    chooserCallback = null
                    pendingCaptureUri = null
                    callback.onReceiveValue(null)
                    false
                }
            }
        }
        webChrome = chrome
        view.webChromeClient = chrome
        root.addView(view)
        // Android only raises its soft keyboard for a view that can hold focus, and the WebView
        // starts unfocused; without this a tap in the desktop focuses its canvas and no keyboard
        // ever appears, because the canvas is not an editable field.
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        bootScreen.visibility = View.GONE
        webView = view
        pageReady = false
        view.loadUrl(NodeHostService.BASE_URL + "/")
    }

    private fun detachWebView() {
        val view = webView ?: return
        webView = null
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
        Log.w(TAG, "WebView detached for failure recovery")
    }

    private class PendingWrite(
        val filename: String,
        val mimeType: String,
        val url: String?,
        val bytes: ByteArray?,
    )

    @Volatile
    private var pendingSave: PendingWrite? = null

    private var pendingMicRequest: Pair<PermissionRequest, Array<String>>? = null

    /**
     * Android's own speech recognizer, standing in for the desktop app's dictation helper. The web
     * layer speaks one small protocol to either: start, stop, and two events carrying partial and
     * final text. Recognition is streamed, so a long sentence arrives as it is spoken rather than
     * after silence.
     */
    private var recognizer: SpeechRecognizer? = null
    private val recognizerThread = Handler(Looper.getMainLooper())
    private var speechWanted = false

    private fun startSpeech() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            // Ask and wait: the answer arrives in onRequestPermissionsResult, which starts the
            // recognizer. Reporting a failure here would show an error over the system dialog the
            // person is about to accept.
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQUEST_SPEECH_MIC)
            return
        }
        beginRecognition()
    }

    private fun beginRecognition() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            emitSpeechEnd(2, "no-recognizer")
            return
        }
        recognizerThread.post {
            stopSpeechRecognizer()
            speechWanted = true
            val engine = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer = engine
            engine.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(eventType: Int, params: Bundle?) {}

                override fun onPartialResults(partialResults: Bundle?) {
                    val text = bestText(partialResults, SpeechRecognizer.RESULTS_RECOGNITION)
                    if (text.isNotEmpty()) emitSpeechTranscript(text, partial = true)
                }

                override fun onResults(results: Bundle?) {
                    val text = bestText(results, SpeechRecognizer.RESULTS_RECOGNITION)
                    if (text.isNotEmpty()) emitSpeechTranscript(text, partial = false)
                    // The engine stops itself after one utterance; the person may still be talking.
                    if (speechWanted) restartAfterPause()
                }

                override fun onError(error: Int) {
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                            // Said nothing yet: silence is not a failure while the microphone is on.
                            if (speechWanted) restartAfterPause() else emitSpeechEnd(0, null)
                        }
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> emitSpeechEnd(1, "speech-not-authorized")
                        SpeechRecognizer.ERROR_CLIENT -> Unit
                        else -> emitSpeechEnd(1, "recognizer-$error")
                    }
                }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                // The person's own language, so a Spanish sentence is not heard as English.
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, java.util.Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            }
            runCatching { engine.startListening(intent) }
                .onFailure { emitSpeechEnd(1, "recognizer-start") }
        }
    }

    /** One utterance ends by itself; a short pause keeps the microphone in the same session. */
    private fun restartAfterPause() {
        recognizerThread.postDelayed({
            if (!speechWanted) return@postDelayed
            val engine = recognizer ?: return@postDelayed
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, java.util.Locale.getDefault().toLanguageTag())
            }
            runCatching { engine.startListening(intent) }.onFailure { emitSpeechEnd(1, "recognizer-start") }
        }, 120)
    }

    private fun stopSpeech() {
        speechWanted = false
        recognizerThread.post { stopSpeechRecognizer() }
        emitSpeechEnd(0, null)
    }

    private fun stopSpeechRecognizer() {
        recognizer?.let { engine ->
            runCatching { engine.stopListening() }
            runCatching { engine.cancel() }
            runCatching { engine.destroy() }
        }
        recognizer = null
    }

    private fun bestText(bundle: Bundle?, key: String): String =
        bundle?.getStringArrayList(key)?.firstOrNull()?.trim().orEmpty()

    private fun emitSpeechTranscript(text: String, partial: Boolean) {
        val escaped = text.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ")
        runOnUiThread {
            webView?.evaluateJavascript(
                "window.ombSpeech&&window.ombSpeech(${if (partial) "true" else "false"},'$escaped')", null,
            )
        }
    }

    private fun emitSpeechEnd(code: Int, reason: String?) {
        runOnUiThread {
            val quoted = reason?.let { "'${it.replace("'", "")}'" } ?: "null"
            webView?.evaluateJavascript("window.ombSpeechEnd&&window.ombSpeechEnd($code,$quoted)", null)
        }
    }

    private var pendingCaptureUri: Uri? = null

    /** Offers the camera beside the picker, for a file the app serves itself from its cache
     * directory (see [CaptureProvider]): a MediaStore output would need WRITE_EXTERNAL_STORAGE
     * at this targetSdk, and there is no androidx FileProvider in this app. */
    private fun cameraCaptureIntent(params: WebChromeClient.FileChooserParams): Intent? {
        val wantsImage = params.acceptTypes.isEmpty() || params.acceptTypes.any { it.startsWith("image") }
        if (!wantsImage) return null
        val dir = File(cacheDir, CAPTURE_DIR).apply { mkdirs() }
        val name = "IMG-${System.currentTimeMillis()}.jpg"
        if (!runCatching { File(dir, name).createNewFile() }.isSuccess) return null
        val uri = Uri.parse("content://$packageName.capture/$name")
        pendingCaptureUri = uri
        return Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    }

    /** True when the camera app filled the output file its process wrote through [CaptureProvider]. */
    private fun captureLanded(uri: Uri): Boolean =
        runCatching { File(File(cacheDir, CAPTURE_DIR), uri.lastPathSegment ?: return false).length() > 0 }.getOrDefault(false)

    private fun loopbackHttpUrl(raw: String): java.net.URL? {
        val absolute = if (raw.startsWith("http")) raw else NodeHostService.BASE_URL + raw
        val parsed = runCatching { java.net.URL(absolute) }.getOrNull() ?: return null
        if (parsed.protocol != "http") return null
        if (parsed.host != "127.0.0.1" && parsed.host != "localhost") return null
        if (parsed.port != -1 && parsed.port != 8799) return null
        return parsed
    }

    private fun beginSave(request: PendingWrite) {
        pendingSave = request
        runOnUiThread {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = request.mimeType
                putExtra(Intent.EXTRA_TITLE, request.filename)
            }
            runCatching { startActivityForResult(intent, REQUEST_SAVE) }
        }
    }

    private fun String?.orOctetStream(): String = if (this != null && contains("/")) this else "application/octet-stream"

    private fun downloadFilename(contentDisposition: String?, url: String): String {
        val disposition = contentDisposition.orEmpty()
        val encoded = Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(disposition)?.groupValues?.get(1)
        val plain = Regex("filename=\"?([^\";]+)\"?").find(disposition)?.groupValues?.get(1)
        return encoded?.trim()?.takeIf { it.isNotEmpty() }
            ?: plain?.trim()?.takeIf { it.isNotEmpty() }
            ?: Uri.decode(url.substringBefore('?').substringAfterLast('/')).takeIf { it.isNotBlank() }
            ?: "download"
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQUEST_FILE) {
            val callback = chooserCallback
            chooserCallback = null
            val captured = pendingCaptureUri
            pendingCaptureUri = null
            val picked = WebChromeClient.FileChooserParams.parseResult(resultCode, data)
            // A camera app that wrote to EXTRA_OUTPUT returns RESULT_OK with no data uri of its own.
            val uris = picked ?: if (resultCode == Activity.RESULT_OK && captured != null && captureLanded(captured)) arrayOf(captured) else null
            if (captured != null && uris?.any { it == captured } != true) {
                runCatching { File(File(cacheDir, CAPTURE_DIR), captured.lastPathSegment ?: "").delete() }
            }
            callback?.onReceiveValue(uris)
            return
        }
        if (requestCode == REQUEST_SAVE) {
            val uri = data?.data
            val pending = pendingSave
            pendingSave = null
            if (resultCode == Activity.RESULT_OK && uri != null && pending != null) {
                Thread { writePendingSave(pending, uri) }.start()
            }
            return
        }
        if (requestCode == REQUEST_BACKUP) {
            if (resultCode == Activity.RESULT_OK) data?.data?.let { uri -> Thread { writeBackup(uri) }.start() }
            return
        }
        if (requestCode == REQUEST_RESTORE) {
            if (resultCode == Activity.RESULT_OK) data?.data?.let { uri -> Thread { restoreBackup(uri) }.start() }
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val allowed = grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (requestCode == REQUEST_SPEECH_MIC) {
            // Answering the dialog is what starts dictation, so a grant resumes the session the
            // person began instead of making them tap the microphone again.
            if (allowed) runOnUiThread { beginRecognition() } else emitSpeechEnd(1, "speech-not-authorized")
            return
        }
        if (requestCode != REQUEST_MIC) return
        val (request, resources) = pendingMicRequest ?: return
        pendingMicRequest = null
        runOnUiThread { if (allowed) request.grant(resources) else request.deny() }
    }

    private fun writePendingSave(request: PendingWrite, uri: android.net.Uri) {
        runCatching {
            val stream = contentResolver.openOutputStream(uri, "w")
                ?: throw java.io.IOException("could not open the chosen file")
            stream.use { output ->
                val bytes = request.bytes
                if (bytes != null) {
                    output.write(bytes)
                } else {
                    val connection = java.net.URL(request.url).openConnection() as java.net.HttpURLConnection
                    connection.connectTimeout = 15_000
                    connection.readTimeout = 120_000
                    connection.useCaches = false
                    CookieManager.getInstance().getCookie(request.url)?.takeIf { it.isNotBlank() }?.let {
                        connection.setRequestProperty("Cookie", it)
                    }
                    try {
                        val status = connection.responseCode
                        if (status !in 200..299) {
                            val detail = connection.errorStream?.bufferedReader()?.use { it.readText().take(500) }.orEmpty()
                            throw java.io.IOException("server returned HTTP $status${if (detail.isBlank()) "" else ": $detail"}")
                        }
                        connection.inputStream.use { it.copyTo(output) }
                    } finally {
                        connection.disconnect()
                    }
                }
            }
            runOnUiThread { android.widget.Toast.makeText(this, "Saved ${request.filename}", android.widget.Toast.LENGTH_SHORT).show() }
        }.onFailure { cause ->
            runOnUiThread {
                android.widget.Toast.makeText(this, "Save failed: ${cause.message}", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val view = webView
        if (view == null) {
            super.onBackPressed()
            return
        }
        // The page answers a press itself by stepping back inside the app: while a panel or the bot list is
        // open, the renderer keeps one history entry per layer. Back with nothing open leaves.
        if (view.canGoBack()) view.goBack() else finish()
    }

    internal fun shellBridge(): Any? = webBridge
    internal fun shellChrome(): WebChromeClient? = webChrome

    override fun onResume() {
        super.onResume()
        webView?.onResume()
        FloatingBubbles.instance?.setAppForeground(true)
        startHostService()
    }

    override fun onPause() {
        FloatingBubbles.instance?.setAppForeground(false)
        webView?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        accessibilityPrompt?.let { Handler(Looper.getMainLooper()).removeCallbacks(it) }
        accessibilityPrompt = null
        if (instance === this) instance = null
        webBridge = null
        webChrome = null
        updateReceiver?.let { runCatching { unregisterReceiver(it) } }
        updateReceiver = null
        statusJob?.cancel()
        scope?.cancel()
        pendingMicRequest?.let { (request, _) -> runCatching { request.deny() } }
        pendingMicRequest = null
        val view = webView
        webView = null
        if (view != null) {
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
        }
        super.onDestroy()
    }

    @SuppressLint("MissingPermission")
    private fun readCalls(): org.json.JSONArray {
        val out = org.json.JSONArray()
        val projection = arrayOf(
            android.provider.CallLog.Calls.NUMBER,
            android.provider.CallLog.Calls.CACHED_NAME,
            android.provider.CallLog.Calls.TYPE,
            android.provider.CallLog.Calls.DURATION,
            android.provider.CallLog.Calls.DATE,
        )
        val cursor = contentResolver.query(
            android.provider.CallLog.Calls.CONTENT_URI, projection, null, null,
            "${android.provider.CallLog.Calls.DATE} DESC",
        ) ?: return out
        cursor.use {
            val number = it.getColumnIndex(projection[0]); val name = it.getColumnIndex(projection[1])
            val type = it.getColumnIndex(projection[2]); val duration = it.getColumnIndex(projection[3]); val date = it.getColumnIndex(projection[4])
            while (it.moveToNext() && out.length() < 200) {
                val kind = when (if (type >= 0) it.getInt(type) else -1) {
                    android.provider.CallLog.Calls.INCOMING_TYPE -> "incoming"
                    android.provider.CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                    android.provider.CallLog.Calls.MISSED_TYPE -> "missed"
                    else -> "other"
                }
                out.put(org.json.JSONObject()
                    .put("number", if (number >= 0) it.getString(number) else "")
                    .put("name", if (name >= 0) it.getString(name) else "")
                    .put("type", kind)
                    .put("duration", if (duration >= 0) it.getInt(duration) else 0)
                    .put("at", if (date >= 0) it.getLong(date) else 0L))
            }
        }
        return out
    }

    @SuppressLint("MissingPermission")
    private fun readSms(): org.json.JSONArray {
        val out = org.json.JSONArray()
        val uri = Uri.parse("content://sms/inbox")
        val projection = arrayOf("address", "body", "date")
        val cursor = contentResolver.query(uri, projection, null, null, "date DESC") ?: return out
        cursor.use {
            while (it.moveToNext() && out.length() < 30) {
                out.put(org.json.JSONObject()
                    .put("address", it.getString(it.getColumnIndex("address")).orEmpty())
                    .put("body", it.getString(it.getColumnIndex("body")).orEmpty())
                    .put("at", it.getLong(it.getColumnIndex("date"))))
            }
        }
        return out
    }

    @SuppressLint("MissingPermission")
    private fun readContacts(): org.json.JSONArray {
        val out = org.json.JSONArray()
        val projection = arrayOf(
            android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER,
        )
        val cursor = contentResolver.query(
            android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI, projection, null, null,
            "${projection[0]} ASC",
        ) ?: return out
        cursor.use {
            while (it.moveToNext() && out.length() < 300) {
                out.put(org.json.JSONObject()
                    .put("name", it.getString(it.getColumnIndex(projection[0])).orEmpty())
                    .put("number", it.getString(it.getColumnIndex(projection[1])).orEmpty()))
            }
        }
        return out
    }

    @SuppressLint("MissingPermission")
    private fun readEvents(): org.json.JSONArray {
        val out = org.json.JSONArray()
        val now = System.currentTimeMillis()
        val end = now + 2 * 24 * 60 * 60 * 1000L
        val uri = android.provider.CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(now.toString()).appendPath(end.toString()).build()
        val projection = arrayOf(
            android.provider.CalendarContract.Instances.TITLE,
            android.provider.CalendarContract.Instances.BEGIN,
            android.provider.CalendarContract.Instances.END,
            android.provider.CalendarContract.Instances.ALL_DAY,
        )
        val cursor = contentResolver.query(uri, projection, null, null, "${projection[1]} ASC") ?: return out
        cursor.use {
            while (it.moveToNext()) {
                out.put(org.json.JSONObject()
                    .put("title", it.getString(it.getColumnIndex(projection[0])).orEmpty())
                    .put("start", it.getLong(it.getColumnIndex(projection[1])))
                    .put("end", it.getLong(it.getColumnIndex(projection[2])))
                    .put("allDay", it.getInt(it.getColumnIndex(projection[3])) != 0))
            }
        }
        return out
    }

    /** DownloadManager keeps update APKs in files/Download until the app removes them. */
    private fun cleanupUpdateApks() {
        val prefs = getSharedPreferences("omb_updates", Context.MODE_PRIVATE)
        val manager = getSystemService(DownloadManager::class.java)
        prefs.getStringSet("downloads", emptySet())?.forEach { raw ->
            raw.toLongOrNull()?.let { id -> runCatching { manager.remove(id) } }
        }
        prefs.edit().remove("downloads").apply()
        listOfNotNull(
            getExternalFilesDir(null),
            getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
        ).forEach { dir ->
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file.name.endsWith(".apk", ignoreCase = true)) {
                    runCatching { file.delete() }
                }
            }
        }
        updateDownloadId = -1L
        updateInstalling = false
        mismatchCheckedFor = -1L
    }

    /** An APK signed by another key can never replace this install; Android rejects it before the UI sees a reason. */
    private fun signaturesDiffer(apkUri: Uri, id: Long): Boolean {
        if (mismatchCheckedFor == id) return mismatchResult
        mismatchCheckedFor = id
        mismatchResult = try {
            val staged = File(cacheDir, "update-signature.apk")
            contentResolver.openInputStream(apkUri)?.use { input ->
                FileOutputStream(staged).use { input.copyTo(it) }
            } ?: return false
            try {
                val downloaded = packageManager.getPackageArchiveInfo(staged.absolutePath, PackageManager.GET_SIGNATURES)
                val installed = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
                val a = downloaded?.signatures?.firstOrNull()?.toByteArray()
                val b = installed.signatures?.firstOrNull()?.toByteArray()
                a != null && b != null && !a.contentEquals(b)
            } finally {
                staged.delete()
            }
        } catch (e: Exception) {
            false
        }
        return mismatchResult
    }

    private fun backupRoots(): List<File> = listOf(
        File(filesDir, "data"), File(filesDir, "user-data"),
        File(filesDir, "home/.config/opencode"), File(filesDir, "home/.local/share/opencode"),
    )

    private fun zipDirectory(dir: File, prefix: String, out: ZipOutputStream) {
        for (child in dir.listFiles() ?: return) {
            val name = "$prefix/${child.name}"
            if (child.isDirectory) zipDirectory(child, name, out)
            else if (child.isFile && child.length() < 64L * 1024 * 1024) {
                out.putNextEntry(ZipEntry(name))
                FileInputStream(child).use { it.copyTo(out) }
                out.closeEntry()
            }
        }
    }

    private fun writeBackup(uri: Uri) {
        contentResolver.openOutputStream(uri)?.use { stream ->
            ZipOutputStream(stream).use { out ->
                for (root in backupRoots()) if (root.exists()) zipDirectory(root, root.name, out)
            }
        }
    }

    private fun restoreBackup(uri: Uri) {
        contentResolver.openInputStream(uri)?.use { stream ->
            ZipInputStream(BufferedInputStream(stream)).use { input ->
                var entry = input.nextEntry
                while (entry != null) {
                    val name = entry.name
                    if (!entry.isDirectory && !name.contains("..")) {
                        val target = File(filesDir, name)
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { input.copyTo(it) }
                    }
                    input.closeEntry()
                    entry = input.nextEntry
                }
            }
        }
    }

    private fun styleSystemBars() {
        window.statusBarColor = WINDOW_COLOR
        window.navigationBarColor = WINDOW_COLOR
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.setSystemBarsAppearance(0, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)
        }
        window.setDecorFitsSystemWindows(false)
    }

    private fun applyInsets() {
        val root = findViewById<View>(R.id.root)
        root.setOnApplyWindowInsetsListener { target, insets ->
            val padding = insets.getInsets(
                WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars() or
                    WindowInsets.Type.displayCutout() or WindowInsets.Type.ime(),
            )
            target.setPadding(padding.left, padding.top, padding.right, padding.bottom)
            insets
        }
    }

    /** System notification for a bot message the person is not looking at,
     * posted by the web UI through the ombAndroidCaps WebView bridge. */
    private fun postBotNotification(title: String, body: String, silent: Boolean) {
        runCatching {
            val manager = getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager
            val channelId = if (silent) MESSAGES_SILENT_CHANNEL else MESSAGES_CHANNEL
            manager.createNotificationChannel(
                android.app.NotificationChannel(
                    channelId,
                    if (silent) "Bot messages (silent)" else "Bot messages",
                    if (silent) {
                        android.app.NotificationManager.IMPORTANCE_LOW
                    } else {
                        android.app.NotificationManager.IMPORTANCE_DEFAULT
                    },
                ),
            )
            val intent = android.app.PendingIntent.getActivity(
                this, 0, intent, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val notification = android.app.Notification.Builder(this, channelId)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(android.app.Notification.BigTextStyle().bigText(body))
                .setContentIntent(intent)
                .setAutoCancel(true)
                .build()
            manager.notify(body.hashCode(), notification)
        }
    }

    companion object {
        /** The live activity, so the overlay service can reuse its WebView bridge and chrome client. */
        internal var instance: MainActivity? = null

        private const val TAG = "OmbLocalTest"
        private const val REQUEST_FILE = 7
        private const val REQUEST_SAVE = 8
        private const val REQUEST_MIC = 9

    /** Dictation's own request, kept apart from the WebView's so granting one starts the right thing. */
    private const val REQUEST_SPEECH_MIC = 11
    private const val REQUEST_PHONE_DATA = 77
    private const val REQUEST_BACKUP = 21
    private const val REQUEST_RESTORE = 22
        internal const val CAPTURE_DIR = "camera-captures"
        private const val MESSAGES_CHANNEL = "omb-messages"
        private const val MESSAGES_SILENT_CHANNEL = "omb-messages-silent"
        private val WINDOW_COLOR = 0xFF070707.toInt()

        /** What src/lib/desktop.ts reads through the `ombAndroidCaps` WebView bridge:
         * the phone shell reports the local computer (its own Linux environment) as
         * ready, everything desktop-only (screen preview, dictation) as absent.
         * Screen capture needs getDisplayMedia, which a WebView never has, so the
         * Screen panel shows the proot desktop directly instead. */
        private const val CAPABILITIES_JSON =
            "{\"host\":{\"platform\":\"android\",\"label\":\"Android\",\"session\":\"headless\",\"packaged\":true}," +
                "\"windowChrome\":\"native\"," +
                "\"screenPreview\":{\"available\":false,\"interaction\":\"none\",\"reasonCode\":\"headless-environment\"}," +
                "\"dictation\":{\"available\":true,\"engine\":\"android-speech\",\"onDevice\":false,\"reasonCode\":null}," +
                "\"localComputer\":{\"available\":true,\"support\":\"supported\",\"enabled\":true,\"status\":\"ready\"}}"
    }
}