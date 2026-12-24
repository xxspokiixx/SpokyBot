package com.openmausbot.test

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL

/** Messenger-style floating bot hub, vertical dock and single-bot chat window.
 * Owned by the foreground service so it survives MainActivity going away. */
class FloatingBubbles(
    private val appContext: Context,
    internal val windowType: Int = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
) {

    private data class BotState(val id: String, var name: String, var avatarUrl: String?, var threadId: String)

    // TYPE_ACCESSIBILITY_OVERLAY needs the AccessibilityService's own window token, not the
    // application context's; application context is fine for TYPE_APPLICATION_OVERLAY.
    private val context = if (windowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
        appContext
    } else {
        appContext.applicationContext
    }
    private val manager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = context.getSharedPreferences("floating-bubbles", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val bg = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bots = LinkedHashMap<String, BotState>()
    private val unread = LinkedHashSet<String>()
    private val notificationRows = LinkedHashMap<String, JSONObject>()
    private val avatars = HashMap<String, Bitmap?>()
    private val botFaces = HashMap<String, Bitmap>()

    private var hub: FrameLayout? = null
    private var trash: View? = null
    private var overTrash = false
    private var dock: View? = null
    private var chat: View? = null
    private var chatWebView: WebView? = null
    private var dockOpen = false
    private var hidden = false
    private var hubX = -1
    private var hubY = -1
    @Volatile private var appForeground = true
    @Volatile private var lastPollAt = 0L

    init {
        hubX = prefs.getInt("x", -1)
        hubY = prefs.getInt("y", -1)
    }

    private fun dip(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()
    // On the P610, displayMetrics and WindowMetrics report the sensor-rotation size (2000x1200)
    // even while the app lays out in portrait (1200x2000); configuration dp matches the app's
    // coordinate space, which is also where overlay touches are dispatched.
    private val screenWidth: Int
        get() = (context.resources.configuration.screenWidthDp * context.resources.displayMetrics.density).toInt()
    private val screenHeight: Int
        get() = (context.resources.configuration.screenHeightDp * context.resources.displayMetrics.density).toInt()
    private val canOverlay: Boolean
        get() = windowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY && isAccessibilityEnabled()

    fun isAccessibilityEnabled(): Boolean {
        val enabled = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        }.getOrDefault("")
        val shortName = "${context.packageName}/.${DeviceAppsService::class.java.simpleName}"
        val fullName = "${context.packageName}/${DeviceAppsService::class.java.name}"
        return enabled.split(':').any { it.equals(shortName, ignoreCase = true) || it.equals(fullName, ignoreCase = true) }
    }

    /** Bubbles need the accessibility overlay to keep taps aligned when the display rotation is overridden. */
    fun ensureAccessibility(activity: MainActivity) {
        if (isAccessibilityEnabled() || activity.isFinishing || activity.isDestroyed) return
        runCatching {
            android.app.AlertDialog.Builder(activity)
                .setTitle("Enable SpokyBot accessibility")
                .setMessage("Floating bubbles need SpokyBot's accessibility service active so taps stay aligned with the screen when the tablet rotates.")
                .setPositiveButton("Open settings") { _, _ ->
                    runCatching { activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                }
                .setNegativeButton("Not now", null)
                .show()
        }
    }

    /** Exact bot faces rendered by the web UI (same SVG / custom avatar as the chats). */
    fun setBotFaces(encoded: Map<String, String>) {
        handler.post {
            for ((botId, base64) in encoded) {
                val bitmap = runCatching {
                    val bytes = android.util.Base64.decode(base64.substringAfter(','), android.util.Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }.getOrNull()
                if (bitmap != null) botFaces[botId] = bitmap
            }
            if (hub != null) renderHub(bots.values.lastOrNull())
            if (dockOpen) showDock()
        }
    }

    private fun faceFor(botId: String, url: String?): Bitmap? = botFaces[botId] ?: avatars[url]

    /** Called from the WebView bridge when a bot message notification fires while the app is visible. */
    fun showForNotification(botId: String, threadId: String, avatarUrl: String, title: String, body: String): Boolean {
        if (!canOverlay) return false
        handler.post {
            val row = JSONObject()
                .put("id", "live:$botId:$threadId:${System.currentTimeMillis()}")
                .put("botId", botId)
                .put("botName", title)
                .put("threadId", threadId)
                .put("avatarUrl", avatarUrl)
                .put("body", body)
                .put("read", false)
            syncUnread(JSONArray().put(row))
        }
        return true
    }

    fun setAppForeground(foreground: Boolean) {
        appForeground = foreground
    }

    /** The WebView can auto-read a reply as it settles, so the poll also raises the hub for new read rows. */
    fun pollNotifications(items: JSONArray, validBotIds: Set<String>?, avatarUrls: Map<String, String>) {
        var newestAt = lastPollAt
        for (i in 0 until items.length()) {
            newestAt = maxOf(newestAt, items.optJSONObject(i)?.optLong("at") ?: 0L)
        }
        val forced = HashSet<String>()
        if (lastPollAt > 0L && !appForeground && canOverlay) {
            for (i in 0 until items.length()) {
                val row = items.optJSONObject(i) ?: continue
                if (row.optLong("at") <= lastPollAt) continue
                val id = row.optString("id")
                if (id.isNotBlank() && row.optString("botId").isNotBlank()) forced.add(id)
            }
        }
        lastPollAt = newestAt
        syncUnread(items, validBotIds, avatarUrls, forced)
    }

    fun syncUnread(items: JSONArray, validBotIds: Set<String>? = null, avatarUrls: Map<String, String> = emptyMap(), forceUnreadIds: Set<String> = emptySet()) {
        handler.post {
            val nextUnread = LinkedHashSet<String>()
            val seenIds = HashSet<String>()
            var newest: BotState? = null
            if (validBotIds != null) {
                val stale = bots.keys.filter { it !in validBotIds }
                for (id in stale) { bots.remove(id); unread.remove(id) }
            }
            for (i in 0 until items.length()) {
                val row = items.optJSONObject(i) ?: continue
                if (row.optBoolean("read") && row.optString("id") !in forceUnreadIds) continue
                val id = row.optString("id")
                val botId = row.optString("botId")
                if (botId.isBlank() || (validBotIds != null && botId !in validBotIds)) continue
                if (id.isNotBlank()) {
                    seenIds.add(id)
                    notificationRows[id] = row
                }
                val state = bots.getOrPut(botId) { BotState(botId, "", null, "") }
                state.name = row.optString("botName").ifBlank { state.name.ifBlank { botId } }
                state.avatarUrl = avatarUrls[botId] ?: row.optString("avatarUrl").ifBlank { null } ?: state.avatarUrl
                state.threadId = row.optString("threadId").ifBlank { state.threadId }
                bots[botId] = state
                newAvatar(botId, state.avatarUrl)
                nextUnread.add(botId)
                newest = state
            }
            notificationRows.keys.removeAll { it !in seenIds }
            val hadUnread = unread.isNotEmpty()
            unread.clear()
            unread.addAll(nextUnread)
            if (unread.isNotEmpty()) {
                hidden = false
                if (hub == null) showHub() else renderHub(newest)
                if (dockOpen) showDock()
            } else if (hadUnread) {
                renderHub(bots.values.lastOrNull())
            }
        }
    }

    private fun newAvatar(botId: String, url: String?) {
        if (url.isNullOrBlank() || avatars.containsKey(url)) return
        avatars[url] = null
        bg.launch {
            val bitmap = loadAvatar(url)
            handler.post {
                avatars[url] = bitmap
                if (hub != null) renderHub(bots[botId])
                if (dockOpen) showDock()
            }
        }
    }

    private fun loadAvatar(url: String): Bitmap? = runCatching {
        val absolute = if (url.startsWith("http")) url else NodeHostService.BASE_URL + url
        val conn = URL(absolute).openConnection() as java.net.HttpURLConnection
        conn.connectTimeout = 2000
        conn.readTimeout = 2000
        val cookie = CookieManager.getInstance().getCookie(NodeHostService.BASE_URL)
        if (!cookie.isNullOrBlank()) conn.setRequestProperty("Cookie", cookie)
        val bytes = conn.inputStream.use { it.readBytes() }
        if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(bytes)) { decoder, _, _ ->
                // Hardware bitmaps cannot be used by BitmapShader on a software Canvas (Android 16).
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
    }.getOrNull()

    private fun roundBitmap(source: Bitmap?, size: Int, label: String): Bitmap {
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val radius = size / 2f
        val painted = source != null && runCatching {
            val scaled = Bitmap.createScaledBitmap(source, size, size, true)
            paint.shader = BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            canvas.drawCircle(radius, radius, radius, paint)
        }.isSuccess
        if (!painted) {
            val colors = intArrayOf(
                Color.parseColor("#6c4bd8"), Color.parseColor("#2f7d8f"),
                Color.parseColor("#b3543c"), Color.parseColor("#4a7c4b"),
                Color.parseColor("#8b4a86"), Color.parseColor("#b8862f"),
            )
            paint.shader = null
            paint.color = colors[label.fold(0) { acc, c -> acc * 31 + c.code }.and(0x7fffffff) % colors.size]
            canvas.drawCircle(radius, radius, radius, paint)
            paint.color = Color.WHITE
            paint.textSize = size * 0.45f
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText(label.take(1).uppercase(), radius, size * 0.68f, paint)
        }
        return out
    }

    private fun avatarView(bitmap: Bitmap?, sizeDp: Int, label: String, badge: Boolean): FrameLayout {
        val box = FrameLayout(context)
        val size = dip(sizeDp)
        val circle = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(size, size)
            setImageBitmap(roundBitmap(bitmap, size, label))
        }
        box.addView(circle)
        if (badge) {
            val dotSize = dip(if (sizeDp >= 70) 22 else 17)
            val dot = View(context).apply {
                layoutParams = FrameLayout.LayoutParams(dotSize, dotSize).apply {
                    gravity = Gravity.TOP or Gravity.RIGHT
                    rightMargin = -dip(2); topMargin = -dip(2)
                }
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(Color.parseColor("#ff3f55"))
                    setStroke(dip(3), Color.parseColor("#15151e"))
                }
            }
            box.addView(dot)
        }
        return box
    }

    private fun overlayParams(w: Int, h: Int, x: Int, y: Int, focusable: Boolean): WindowManager.LayoutParams {
        val flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or when {
            focusable -> WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            windowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY -> 0
            else -> WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        return WindowManager.LayoutParams(w, h, windowType,
            flags, android.graphics.PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
    }

    private fun hubPosition(): Pair<Int, Int> {
        val x = if (hubX < 0) screenWidth - dip(150) - dip(16) else hubX.coerceIn(0, (screenWidth - dip(150)).coerceAtLeast(0))
        val y = if (hubY < 0) screenHeight / 2 - dip(120) else hubY.coerceIn(0, (screenHeight - dip(130)).coerceAtLeast(0))
        return x to y
    }

    private fun trashBounds(): Rect {
        val size = dip(112)
        return Rect((screenWidth - size) / 2, screenHeight - dip(190), (screenWidth + size) / 2, screenHeight - dip(190) + size)
    }

    private fun masterBallBitmap(size: Int): Bitmap {
        val image = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val radius = size / 2f
        val inset = RectF(2f, 2f, size - 2f, size - 2f)
        paint.color = Color.parseColor("#14101c")
        canvas.drawCircle(radius, radius, radius - 2, paint)
        paint.color = Color.parseColor("#7042c4")
        canvas.drawArc(inset, 180f, 180f, true, paint)
        paint.color = Color.parseColor("#f5f1f8")
        canvas.drawArc(inset, 0f, 180f, true, paint)
        paint.color = Color.parseColor("#16121e")
        canvas.drawRect(2f, radius - size * 0.075f, size - 2f, radius + size * 0.075f, paint)
        paint.color = Color.WHITE
        canvas.drawCircle(radius, radius, size * 0.17f, paint)
        paint.color = Color.parseColor("#e24559")
        canvas.drawCircle(radius, radius, size * 0.105f, paint)
        return image
    }

    private fun showTrash() {
        if (trash != null) return
        val bounds = trashBounds()
        val box = FrameLayout(context).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Color.parseColor("#cc23232e"))
                setStroke(dip(2), Color.parseColor("#66ffffff"))
            }
            addView(ImageView(context).apply {
                setImageBitmap(masterBallBitmap(dip(76)))
            }, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        trash = box
        runCatching {
            manager.addView(box, overlayParams(bounds.width(), bounds.height(), bounds.left, bounds.top, focusable = false))
        }
    }

    private fun removeTrash() {
        trash?.let { runCatching { manager.removeView(it) } }
        trash = null
        overTrash = false
    }

    private fun showHub() {
        if (hub != null) return
        val container = FrameLayout(context)
        val (x, y) = hubPosition()
        hubX = x; hubY = y
        renderHub(bots.values.lastOrNull())
        val params = overlayParams(dip(150), dip(130), x, y, focusable = false)
        var downX = 0f; var downY = 0f; var startX = x; var startY = y; var moved = false
        container.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = hubX; startY = hubY; moved = false
                    overTrash = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (kotlin.math.abs(dx) + kotlin.math.abs(dy) > dip(6)) moved = true
                    hubX = (startX + dx).coerceIn(0, (screenWidth - dip(150)).coerceAtLeast(0))
                    hubY = (startY + dy).coerceIn(0, (screenHeight - dip(130)).coerceAtLeast(0))
                    runCatching { manager.updateViewLayout(container, params.apply { this.x = hubX; this.y = hubY }) }
                    if (moved) {
                        if (trash == null) showTrash()
                        val center = Rect(hubX + dip(8), hubY + dip(36),
                            hubX + dip(8) + dip(86), hubY + dip(36) + dip(86))
                        val pad = dip(24)
                        val zone = trashBounds().apply { inset(-pad, -pad, -pad, -pad) }
                        val hit = Rect.intersects(center, zone)
                        if (hit != overTrash) {
                            overTrash = hit
                            trash?.background = android.graphics.drawable.GradientDrawable().apply {
                                shape = android.graphics.drawable.GradientDrawable.OVAL
                                setColor(Color.parseColor(if (hit) "#e84b3f" else "#cc23232e"))
                                setStroke(dip(2), Color.parseColor("#ffffff"))
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved && overTrash) {
                        removeTrash()
                        hideAll()
                        Toast.makeText(context, "Bubbles hidden", Toast.LENGTH_SHORT).show()
                    } else {
                        removeTrash()
                        if (moved) {
                            prefs.edit().putInt("x", hubX).putInt("y", hubY).apply()
                            if (dockOpen) showDock()
                        } else {
                            closeChat()
                            dockOpen = !dockOpen
                            if (dockOpen) showDock() else removeDock()
                        }
                    }
                    true
                }
                else -> false
            }
        }
        container.setOnLongClickListener {
            hideAll()
            Toast.makeText(context, "Floating bubbles hidden", Toast.LENGTH_SHORT).show()
            true
        }
        hub = container
        runCatching { manager.addView(container, params) }
    }

    private fun renderHub(newest: BotState?) {
        val container = hub ?: return
        container.removeAllViews()
        val fan = bots.values.filter { it.id != newest?.id }.takeLast(3).asReversed()
        fan.forEachIndexed { index, state ->
            val view = avatarView(faceFor(state.id, state.avatarUrl), 48, state.name, false)
            val offset = 3 - index
            view.layoutParams = FrameLayout.LayoutParams(dip(48), dip(48)).apply {
                leftMargin = dip(10 + offset * 22)
                topMargin = dip(6 + offset * 12)
            }
            container.addView(view)
        }
        val main = avatarView(newest?.let { faceFor(it.id, it.avatarUrl) }, 86, newest?.name ?: "S", unread.isNotEmpty())
        main.layoutParams = FrameLayout.LayoutParams(dip(86), dip(86)).apply {
            leftMargin = dip(8); topMargin = dip(36)
        }
        container.addView(main)
    }

    private fun removeHub() {
        hub?.let { view -> runCatching { manager.removeView(view) } }
        hub = null
    }

    private fun showDock() {
        removeDock()
        if (bots.isEmpty()) return
        dockOpen = true
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundDrawable(android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dip(45).toFloat()
                setColor(Color.parseColor("#e614141d"))
                setStroke(dip(1), Color.parseColor("#33ffffff"))
            })
            setPadding(dip(12), dip(14), dip(12), dip(14))
        }
        val rows = bots.values.take(5)
        for (state in rows) {
            val row = avatarView(faceFor(state.id, state.avatarUrl), 58, state.name, state.id in unread).apply {
                setOnClickListener { openChat(state.id, state.threadId) }
            }
            pill.addView(row, LinearLayout.LayoutParams(dip(62), dip(68)))
        }
        val more = TextView(context).apply {
            text = "⋯"
            textSize = 22f
            setTextColor(Color.parseColor("#d7d7e4"))
            gravity = Gravity.CENTER
            setOnClickListener { openFullApp(null, "") }
        }
        pill.addView(more, LinearLayout.LayoutParams(dip(62), dip(48)))

        val width = dip(96)
        val height = dip(36 + rows.size * 70 + 48)
        val (hx, hy) = hubPosition()
        val onRight = hx + dip(150) > screenWidth / 2
        val x = if (onRight) (hx - width - dip(8)).coerceAtLeast(0) else (hx + dip(150) + dip(8))
        val y = (hy + dip(20)).coerceIn(0, (screenHeight - height).coerceAtLeast(0))
        dock = pill
        runCatching { manager.addView(pill, overlayParams(width, height, x, y, focusable = false)) }
    }

    private fun removeDock() {
        dock?.let { runCatching { manager.removeView(it) } }
        dock = null
        dockOpen = false
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildChatWebView(botId: String, threadId: String): WebView {
        val view = WebView(context)
        view.setBackgroundColor(Color.parseColor("#0b0b0f"))
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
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
        MainActivity.instance?.shellBridge()?.let { view.addJavascriptInterface(it, "ombAndroidCaps") }
        MainActivity.instance?.shellChrome()?.let { view.webChromeClient = it }
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        val skin = prefs.getString("skin", "midnight").orEmpty().ifBlank { "midnight" }
        val url = NodeHostService.BASE_URL + "/?ombFloat=1&skin=" + Uri.encode(skin) +
            "&bot=" + Uri.encode(botId) +
            (if (threadId.isBlank()) "" else "&thread=" + Uri.encode(threadId))
        view.loadUrl(url)
        return view
    }

    fun openChat(botId: String, threadId: String) {
        handler.post {
            val state = bots[botId]
            val resolvedThread = threadId.ifBlank { state?.threadId.orEmpty() }
            removeDock()
            closeChat()
            val view = buildChatWebView(botId, resolvedThread)
            val width = (screenWidth - dip(150)).coerceAtMost(dip(820)).coerceAtLeast(dip(320))
            val height = (screenHeight - dip(180)).coerceAtMost(dip(1320)).coerceAtLeast(dip(400))
            val (hx, hy) = hubPosition()
            val x = (hx + dip(75) - width / 2).coerceIn(dip(8), (screenWidth - width - dip(8)).coerceAtLeast(0))
            val y = (hy + dip(86) - height / 2).coerceIn(dip(12), (screenHeight - height - dip(12)).coerceAtLeast(0))
            val params = overlayParams(width, height, x, y, focusable = true)
            var dragging = false
            var downX = 0f
            var downY = 0f
            var startX = x
            var startY = y
            val shell = object : FrameLayout(context) {
                override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                    if (event.action == MotionEvent.ACTION_OUTSIDE) {
                        closeChat()
                        return true
                    }
                    if (event.action == MotionEvent.ACTION_DOWN && event.y <= dip(56) && event.x <= width - dip(130)) {
                        dragging = true
                        downX = event.rawX; downY = event.rawY
                        startX = params.x; startY = params.y
                        return true
                    }
                    if (dragging) {
                        if (event.action == MotionEvent.ACTION_MOVE) {
                            val nx = (startX + (event.rawX - downX).toInt()).coerceIn(0, (screenWidth - width).coerceAtLeast(0))
                            val ny = (startY + (event.rawY - downY).toInt()).coerceIn(0, (screenHeight - height).coerceAtLeast(0))
                            runCatching { manager.updateViewLayout(this, params.apply { this.x = nx; this.y = ny }) }
                            return true
                        }
                        if (event.action == MotionEvent.ACTION_UP) {
                            dragging = false
                            return true
                        }
                    }
                    return super.dispatchTouchEvent(event)
                }
            }.apply {
                addView(view, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
            chatWebView = view
            chat = shell
            runCatching { manager.addView(shell, params) }
            markThreadRead(resolvedThread, botId)
        }
    }

    private fun closeChat() {
        chat?.let { runCatching { manager.removeView(it) } }
        chatWebView?.destroy()
        chat = null
        chatWebView = null
    }

    fun openFullApp(botId: String?, threadId: String) {
        handler.post {
            closeChat()
            removeDock()
            val activity = MainActivity.instance
            val intent = if (activity != null) Intent(activity, MainActivity::class.java) else Intent(context, MainActivity::class.java)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (!botId.isNullOrBlank()) {
                intent.action = Intent.ACTION_VIEW
                intent.data = Uri.parse("openmausbot://bot/" + Uri.encode(botId))
            }
            runCatching { context.startActivity(intent) }
        }
    }

    fun hideAll() {
        handler.post {
            hidden = true
            removeTrash()
            closeChat()
            removeDock()
            removeHub()
        }
    }

    private fun markThreadRead(threadId: String, botId: String) {
        if (threadId.isBlank()) return
        val ids = notificationRows.values.filter { it.optString("threadId") == threadId && !it.optBoolean("read") }
            .mapNotNull { it.optString("id").takeIf { s -> s.isNotBlank() } }
        bg.launch {
            val service = NodeHostService.instance ?: return@launch
            val cookie = service.currentCookie() ?: return@launch
            for (id in ids) {
                runCatching {
                    service.http("POST", URL("${NodeHostService.BASE_URL}/api/notifications/$id/read"),
                        body = "{}", headers = mapOf("Cookie" to cookie), timeoutMs = 3000)
                }
            }
        }
        handler.post {
            unread.remove(botId)
            bots[botId]?.let { renderHub(it) }
            if (dockOpen) showDock()
        }
    }

    fun destroy() {
        handler.post {
            closeChat()
            removeDock()
            removeHub()
        }
    }

    companion object {
        var instance: FloatingBubbles? = null
    }
}
