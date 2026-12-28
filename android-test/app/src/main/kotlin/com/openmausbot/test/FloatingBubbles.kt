package com.openmausbot.test

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.VelocityTracker
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import kotlin.math.abs

/** Messenger-style floating bot bubbles with spring snapping, an expandable horizontal row
 * and a focused single-bot chat window. Owned by the foreground service so it survives MainActivity. */
class FloatingBubbles(
    private val appContext: Context,
    internal val windowType: Int = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
) {

    private data class BotState(val id: String, var name: String, var avatarUrl: String?, var threadId: String)

    private class Head(
        val botId: String,
        val view: FrameLayout,
        val params: WindowManager.LayoutParams,
        val springX: BubbleMotion.Spring,
        val springY: BubbleMotion.Spring,
        var viewKey: String = "",
    )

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
    private val avatarDrawables = HashMap<String, Drawable?>()
    private val botFaces = HashMap<String, Bitmap>()
    private var botFacesVersion = 0
    private val heads = LinkedHashMap<String, Head>()
    private val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> onScreenLock()
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> onScreenUnlock()
            }
        }
    }
    private var screenLocked = false
    private var restoreAfterUnlock = false

    private var trash: View? = null
    private var overTrash = false
    private var chat: View? = null
    private var chatWebView: WebView? = null
    private var chatParams: WindowManager.LayoutParams? = null
    private var rowOpen = false
    private var hidden = false
    private var hubX = -1
    private var hubY = -1
    private var onRight = true
    private var animating = false
    private var lastFrameNs = 0L
    private var lastScreenW = 0
    private var lastScreenH = 0
    private var draggingBotId: String? = null
    private var flungBotId: String? = null
    @Volatile private var appForeground = true
    @Volatile private var lastPollAt = 0L

    private val headSize get() = dip(64)
    private val rowPadding get() = dip(5)
    private val stackPeek get() = dip(17)
    private val snapOffset get() = BubbleMotion.snapOffsetPx(-8f, context.resources.displayMetrics.density)

    private val frameCallback: Choreographer.FrameCallback = Choreographer.FrameCallback { now ->
        val dt = if (lastFrameNs == 0L) 1.0 / 60.0 else (now - lastFrameNs) / 1_000_000_000.0
        lastFrameNs = now
        checkReflow()
        val top = topBotId()?.let { heads[it] }
        val topX = top?.springX?.position ?: 0.0
        if (!rowOpen && draggingBotId != null) {
            val trailing = visibleBots().dropLast(1)
            trailing.forEachIndexed { index, state ->
                heads[state.id]?.let { head ->
                    head.springX.endValue = BubbleMotion.stackedX(topX, trailing.size - index, stackPeek, onRight)
                    head.springY.endValue = top?.springY?.endValue ?: head.springY.endValue
                }
            }
        }
        var moving = false
        for (head in heads.values) {
            if (head.botId == draggingBotId) continue
            head.springX.step(dt)
            head.springY.step(dt)
            head.springX.position = head.springX.position.coerceIn(
                (-snapOffset - dip(30)).toDouble(),
                (screenWidth - headSize + snapOffset + dip(30)).coerceAtLeast(0).toDouble())
            head.springY.position = head.springY.position.coerceIn(0.0, (screenHeight - headSize).coerceAtLeast(0).toDouble())
            layoutHead(head, head.springX.position, head.springY.position)
            moving = moving || !head.springX.isAtRest || !head.springY.isAtRest
        }
        if (moving) Choreographer.getInstance().postFrameCallback(frameCallback)
        else {
            animating = false
            lastFrameNs = 0L
            val flung = flungBotId?.let { heads[it] }
            if (flung != null && draggingBotId == null) {
                val (snapX, side) = BubbleMotion.resolveSnap(flung.springX.position, headSize, screenWidth, snapOffset)
                onRight = side
                flungBotId = null
                flung.springX.config = BubbleMotion.NOT_DRAGGING
                flung.springX.endValue = snapX
                flung.springY.config = BubbleMotion.NOT_DRAGGING
                flung.springY.endValue = flung.springY.position.coerceIn(0.0, (screenHeight - headSize).coerceAtLeast(0).toDouble())
                startMotion()
                return@FrameCallback
            }
            flungBotId = null
            if (draggingBotId == null) top?.let {
                hubX = it.springX.position.toInt()
                hubY = it.springY.position.toInt()
                prefs.edit().putInt("x", hubX).putInt("y", hubY).putBoolean("right", onRight).apply()
            }
        }
    }

    init {
        hubX = prefs.getInt("x", -1)
        hubY = prefs.getInt("y", -1)
        onRight = prefs.getBoolean("right", true)
        runCatching {
            context.registerReceiver(screenReceiver, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            })
        }
        if (keyguard?.isKeyguardLocked == true) {
            screenLocked = true
            removeHeads()
            closeChat()
        }
    }

    private fun isLocked(): Boolean = screenLocked || keyguard?.isKeyguardLocked == true

    private fun onScreenLock() {
        handler.post {
            restoreAfterUnlock = restoreAfterUnlock || heads.isNotEmpty() || chat != null
            screenLocked = true
            rowOpen = false
            hideAll()
        }
    }

    private fun onScreenUnlock() {
        handler.post {
            if (keyguard?.isKeyguardLocked == true) return@post
            val restore = restoreAfterUnlock || unread.isNotEmpty()
            screenLocked = false
            restoreAfterUnlock = false
            hidden = false
            if (restore) renderHeads()
        }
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
            botFacesVersion++
            renderHeads()
        }
    }

    private fun faceFor(botId: String, url: String?): Drawable? {
        val fromUrl = url?.let { avatarDrawables[it] }
        if (fromUrl is Animatable) return fromUrl
        val face = botFaces[botId]
        if (face != null) return BitmapDrawable(context.resources, face)
        return fromUrl
    }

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
        if (foreground) onScreenUnlock()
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
            checkReflow()
            val nextUnread = LinkedHashSet<String>()
            val seenIds = HashSet<String>()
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
                val state = bots.remove(botId) ?: BotState(botId, "", null, "")
                state.name = row.optString("botName").ifBlank { state.name.ifBlank { botId } }
                state.avatarUrl = avatarUrls[botId] ?: row.optString("avatarUrl").ifBlank { null } ?: state.avatarUrl
                state.threadId = row.optString("threadId").ifBlank { state.threadId }
                bots[botId] = state
                newAvatar(botId, state.avatarUrl)
                nextUnread.add(botId)
            }
            notificationRows.keys.removeAll { it !in seenIds }
            val hadUnread = unread.isNotEmpty()
            unread.clear()
            unread.addAll(nextUnread)
            if (unread.isNotEmpty()) {
                hidden = false
                renderHeads()
            } else if (hadUnread || heads.isNotEmpty()) {
                renderHeads()
            }
        }
    }

    private fun unreadCount(botId: String): Int {
        val rows = notificationRows.values.count { !it.optBoolean("read") && it.optString("botId") == botId }
        return if (rows > 0) rows else if (botId in unread) 1 else 0
    }

    private fun topBotId(): String? = visibleBots().lastOrNull()?.id

    private fun visibleBots(): List<BotState> = bots.values.toList().takeLast(6)

    private fun newAvatar(botId: String, url: String?) {
        if (url.isNullOrBlank() || avatarDrawables.containsKey(url)) return
        avatarDrawables[url] = null
        bg.launch {
            val drawable = loadAvatar(url)
            handler.post {
                avatarDrawables[url] = drawable
                renderHeads()
            }
        }
    }

    private fun loadAvatar(url: String): Drawable? = runCatching {
        val absolute = if (url.startsWith("http")) url else NodeHostService.BASE_URL + url
        val conn = URL(absolute).openConnection() as java.net.HttpURLConnection
        conn.connectTimeout = 2000
        conn.readTimeout = 2000
        val cookie = CookieManager.getInstance().getCookie(NodeHostService.BASE_URL)
        if (!cookie.isNullOrBlank()) conn.setRequestProperty("Cookie", cookie)
        val bytes = conn.inputStream.use { it.readBytes() }
        if (Build.VERSION.SDK_INT >= 28) {
            // decodeDrawable keeps GIF/WebP animation; decodeBitmap only ever gave the first frame.
            ImageDecoder.decodeDrawable(ImageDecoder.createSource(bytes)) { decoder, _, _ ->
                // Hardware bitmaps cannot be used by BitmapShader on a software Canvas (Android 16).
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { BitmapDrawable(context.resources, it) }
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

    private fun avatarContent(state: BotState?): String {
        val count = state?.let { unreadCount(it.id) } ?: 0
        val name = state?.name ?: "Chat"
        return if (count > 0) "$name, $count unread messages" else "$name chathead"
    }

    private fun avatarView(face: Drawable?, sizeDp: Int, label: String, count: Int): FrameLayout {
        val box = FrameLayout(context)
        val size = dip(sizeDp)
        val animated = face as? Animatable
        val circle = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(size, size)
            if (animated != null) {
                setImageDrawable(face)
                clipToOutline = true
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setOval(0, 0, view.width, view.height)
                    }
                }
                animated.start()
            } else {
                val bitmap = (face as? BitmapDrawable)?.bitmap
                setImageBitmap(roundBitmap(bitmap, size, label))
            }
        }
        box.addView(circle)
        if (count > 0) {
            val dot = dip(if (sizeDp >= 70) 26 else 15)
            val text = TextView(context).apply {
                layoutParams = FrameLayout.LayoutParams(dot, dot).apply {
                    gravity = Gravity.TOP or Gravity.RIGHT
                    rightMargin = -dip(2); topMargin = -dip(2)
                }
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(Color.parseColor("#ff3f55"))
                    setStroke(dip(2), Color.parseColor("#15151e"))
                }
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                textSize = 10f
                this.text = if (count > 99) "99+" else count.toString()
            }
            box.addView(text)
        }
        return box
    }

    private fun overlayParams(w: Int, h: Int, x: Int, y: Int, focusable: Boolean): WindowManager.LayoutParams {
        val flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or when {
                focusable -> 0
                else -> WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            }
        return WindowManager.LayoutParams(w, h, windowType,
            flags, android.graphics.PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
    }

    private fun hubPosition(): Pair<Int, Int> {
        val x = if (hubX < 0) BubbleMotion.sideX(onRight, headSize, screenWidth, snapOffset).toInt()
        else hubX.coerceIn(-snapOffset, (screenWidth - headSize + snapOffset).coerceAtLeast(0))
        val y = if (hubY < 0) screenHeight / 2 - headSize / 2
        else hubY.coerceIn(0, (screenHeight - headSize).coerceAtLeast(0))
        return x to y
    }

    private fun trashBounds(): Rect {
        val size = dip(84)
        val top = screenHeight - dip(165)
        return Rect((screenWidth - size) / 2, top, (screenWidth + size) / 2, top + size)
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
            contentDescription = "Drop here to close chat bubbles"
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Color.parseColor("#cc23232e"))
                setStroke(dip(2), Color.parseColor("#66ffffff"))
            }
            addView(ImageView(context).apply {
                setImageBitmap(masterBallBitmap(dip(57)))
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

    private fun setTrashHighlight(hit: Boolean) {
        if (hit == overTrash) return
        overTrash = hit
        trash?.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(Color.parseColor(if (hit) "#e84b3f" else "#cc23232e"))
            setStroke(dip(2), Color.parseColor(if (hit) "#ffffff" else "#66ffffff"))
        }
        if (hit) trash?.announceForAccessibility("Release to close chat bubbles")
    }

    private fun layoutHead(head: Head, x: Double, y: Double) {
        head.params.x = x.toInt()
        head.params.y = y.toInt()
        runCatching { manager.updateViewLayout(head.view, head.params) }
    }

    private fun stopHeadAvatar(head: Head) {
        (head.view.getChildAt(0) as? ImageView)?.drawable?.let { (it as? Animatable)?.stop() }
    }

    private fun renderHeads() {
        if (isLocked()) {
            removeHeads()
            closeChat()
            return
        }
        checkReflow()
        val visible = visibleBots()
        if (visible.isEmpty()) {
            removeHeads()
            return
        }
        val alive = visible.map { it.id }.toSet()
        for (id in heads.keys - alive) removeHead(id)
        val (defaultX, defaultY) = hubPosition()
        val snapX = BubbleMotion.sideX(onRight, headSize, screenWidth, snapOffset)
        val rowY = defaultY.coerceIn(0, (screenHeight - headSize).coerceAtLeast(0))
        visible.forEachIndexed { index, state ->
            val isTop = index == visible.lastIndex
            val x = if (rowOpen) {
                BubbleMotion.expandedRowX(index, visible.size, headSize, rowPadding, screenWidth, onRight)
            } else if (isTop) {
                snapX
            } else {
                BubbleMotion.stackedX(snapX, visible.lastIndex - index, stackPeek, onRight)
            }
            val head = heads[state.id] ?: createHead(state, defaultX, defaultY)
            val count = unreadCount(state.id)
            val key = "${botFacesVersion}|${state.name}|$count|${state.avatarUrl}|${avatarDrawables[state.avatarUrl] != null}"
            if (head.viewKey != key) {
                stopHeadAvatar(head)
                head.view.removeAllViews()
                head.view.addView(avatarView(faceFor(state.id, state.avatarUrl), 64, state.name, count),
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
                head.viewKey = key
            }
            head.view.contentDescription = avatarContent(state)
            if (!animating) {
                head.springX.position = x; head.springX.endValue = x; head.springX.velocity = 0.0
                head.springY.position = rowY.toDouble(); head.springY.endValue = rowY.toDouble(); head.springY.velocity = 0.0
                layoutHead(head, x, rowY.toDouble())
            } else {
                head.springX.endValue = x
                head.springY.endValue = rowY.toDouble()
                startMotion()
            }
        }
    }

    private fun createHead(state: BotState, x: Int, y: Int): Head {
        val params = overlayParams(headSize, headSize, x, y, focusable = false)
        val view = FrameLayout(context).apply {
            isClickable = true
            setOnTouchListener { _, event -> onHeadTouch(state.id, event) }
        }
        val head = Head(state.id, view, params,
            BubbleMotion.Spring(x.toDouble()), BubbleMotion.Spring(y.toDouble()))
        heads[state.id] = head
        runCatching { manager.addView(view, params) }
        return head
    }

    private fun removeHead(id: String) {
        heads.remove(id)?.let { head ->
            stopHeadAvatar(head)
            runCatching { manager.removeView(head.view) }
        }
    }

    private fun removeHeads() {
        for (head in heads.values) {
            stopHeadAvatar(head)
            runCatching { manager.removeView(head.view) }
        }
        heads.clear()
        removeTrash()
    }

    private fun startMotion() {
        if (animating) return
        animating = true
        lastFrameNs = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun checkReflow() {
        val w = screenWidth
        val h = screenHeight
        if (w == lastScreenW && h == lastScreenH) return
        flungBotId = null
        lastScreenW = w; lastScreenH = h
        chatParams?.let { params ->
            val cw = params.width.coerceAtMost(w).coerceAtLeast(1)
            val ch = params.height.coerceAtMost(h).coerceAtLeast(1)
            params.width = cw; params.height = ch
            params.x = params.x.coerceIn(0, (w - cw).coerceAtLeast(0))
            params.y = params.y.coerceIn(0, (h - ch).coerceAtLeast(0))
            chat?.let { runCatching { manager.updateViewLayout(it, params) } }
        }
        val top = topBotId()?.let { heads[it] } ?: return
        val (x, y, side) = BubbleMotion.reflow(
            top.springX.position, top.springY.position, headSize, headSize,
            w, h, snapOffset, onRight)
        onRight = side
        top.springX.position = x; top.springX.endValue = x
        top.springY.position = y; top.springY.endValue = y
        layoutHead(top, x, y)
        renderHeads()
    }

    private var downX = 0f
    private var downY = 0f
    private var startX = 0.0
    private var startY = 0.0
    private var moved = false
    private var velocityTracker: VelocityTracker? = null

    private fun onHeadTouch(botId: String, event: MotionEvent): Boolean {
        val head = heads[botId] ?: return false
        val isTop = botId == topBotId()
        when (event.actionMasked) {
            MotionEvent.ACTION_OUTSIDE -> {
                if (rowOpen) {
                    handler.removeCallbacks(collapseRow)
                    handler.postDelayed(collapseRow, 180L)
                }
                return true
            }
            MotionEvent.ACTION_DOWN -> {
                handler.removeCallbacks(collapseRow)
                downX = event.rawX; downY = event.rawY
                startX = head.springX.position; startY = head.springY.position
                moved = false
                overTrash = false
                if (isTop) {
                    draggingBotId = botId
                    flungBotId = null
                    head.springX.config = BubbleMotion.DRAGGING
                    head.springY.config = BubbleMotion.DRAGGING
                    head.springX.endValue = head.springX.position
                    head.springY.endValue = head.springY.position
                    head.view.scaleX = 0.9f; head.view.scaleY = 0.9f
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain()
                    trackVelocity(event)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isTop) return true
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (abs(dx) + abs(dy) > dip(6)) {
                    moved = true
                    handler.removeCallbacks(collapseRow)
                    if (trash == null) showTrash()
                }
                trackVelocity(event)
                head.springX.position = (startX + dx).toDouble()
                head.springY.position = (startY + dy).coerceIn(0.0, (screenHeight - headSize).coerceAtLeast(0).toDouble())
                head.springX.endValue = head.springX.position
                head.springY.endValue = head.springY.position
                layoutHead(head, head.springX.position, head.springY.position)
                if (moved) {
                    val bounds = trashBounds()
                    val pad = dip(24)
                    val zone = Rect(bounds.left - pad, bounds.top - pad, bounds.right + pad, bounds.bottom + pad)
                    val center = Rect((head.springX.position + headSize / 2 - dip(24)).toInt(),
                        (head.springY.position + headSize / 2 - dip(24)).toInt(),
                        (head.springX.position + headSize / 2 + dip(24)).toInt(),
                        (head.springY.position + headSize / 2 + dip(24)).toInt())
                    setTrashHighlight(Rect.intersects(center, zone))
                }
                startMotion()
                return true
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(collapseRow)
                if (isTop) {
                    draggingBotId = null
                    head.view.scaleX = 1f; head.view.scaleY = 1f
                    head.springX.config = BubbleMotion.NOT_DRAGGING
                    head.springY.config = BubbleMotion.NOT_DRAGGING
                }
                if (!moved) {
                    if (BubbleMotion.shouldOpenChatOnTap(rowOpen, visibleBots().size)) {
                        openChat(botId, bots[botId]?.threadId.orEmpty())
                    } else {
                        expandRow()
                    }
                    return true
                }
                if (!isTop) return true
                val captured = moved && overTrash
                removeTrash()
                if (captured) {
                    overTrash = false
                    hideAll()
                    Toast.makeText(context, "Bubbles hidden", Toast.LENGTH_SHORT).show()
                    return true
                }
                val tracker = velocityTracker
                var xVelocity = 0f
                if (tracker != null) {
                    trackVelocity(event)
                    tracker.computeCurrentVelocity(1000)
                    xVelocity = tracker.xVelocity * 2f
                    tracker.recycle()
                    velocityTracker = null
                }
                val (snapX, side) = BubbleMotion.resolveSnap(head.springX.position, headSize, screenWidth, snapOffset)
                onRight = side
                flungBotId = if (BubbleMotion.isFling(xVelocity.toDouble())) botId else null
                head.springX.config = if (flungBotId != null) BubbleMotion.DRAGGING else BubbleMotion.NOT_DRAGGING
                head.springX.velocity = BubbleMotion.flingVelocity(
                    xVelocity.toDouble(), head.springX.position, headSize, screenWidth, dip(10), head.springX.config.friction)
                head.springX.endValue = snapX
                head.springY.config = BubbleMotion.NOT_DRAGGING
                head.springY.endValue = head.springY.position.coerceIn(0.0, (screenHeight - headSize).coerceAtLeast(0).toDouble())
                startMotion()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (isTop) {
                    draggingBotId = null
                    flungBotId = null
                    head.view.scaleX = 1f; head.view.scaleY = 1f
                    velocityTracker?.recycle(); velocityTracker = null
                    removeTrash()
                    val (snapX, side) = BubbleMotion.resolveSnap(head.springX.position, headSize, screenWidth, snapOffset)
                    onRight = side
                    head.springX.config = BubbleMotion.NOT_DRAGGING
                    head.springX.endValue = snapX
                    head.springY.config = BubbleMotion.NOT_DRAGGING
                    head.springY.endValue = head.springY.position.coerceIn(0.0, (screenHeight - headSize).coerceAtLeast(0).toDouble())
                    startMotion()
                }
                return true
            }
            else -> return false
        }
    }

    private fun trackVelocity(event: MotionEvent) {
        val screenEvent = MotionEvent.obtain(event)
        screenEvent.setLocation(event.rawX, event.rawY)
        velocityTracker?.addMovement(screenEvent)
        screenEvent.recycle()
    }

    // ACTION_OUTSIDE arrives on ACTION_DOWN before a different head's ACTION_UP, so collapsing
    // immediately would remove the row under the tap; deferring lets the head cancel it.
    private val collapseRow = Runnable {
        if (rowOpen && draggingBotId == null) removeRow()
    }

    private fun expandRow() {
        handler.removeCallbacks(collapseRow)
        closeChat()
        rowOpen = true
        startMotion()
        renderHeads()
        heads.values.lastOrNull()?.view?.announceForAccessibility("Chat bubbles expanded")
    }

    private fun removeRow() {
        handler.removeCallbacks(collapseRow)
        if (!rowOpen) return
        rowOpen = false
        startMotion()
        renderHeads()
        heads.values.lastOrNull()?.view?.announceForAccessibility("Chat bubbles collapsed")
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildChatWebView(botId: String, threadId: String): WebView {
        val view = WebView(context)
        view.setBackgroundColor(Color.parseColor("#0b0b0f"))
        view.contentDescription = "${bots[botId]?.name ?: botId} chat"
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
            if (isLocked()) return@post
            val state = bots[botId]
            val resolvedThread = threadId.ifBlank { state?.threadId.orEmpty() }
            removeRow()
            closeChat()
            val view = buildChatWebView(botId, resolvedThread)
            val width = (screenWidth - dip(150)).coerceAtMost(dip(820)).coerceAtLeast(dip(320))
            val height = (screenHeight - dip(180)).coerceAtMost(dip(1320)).coerceAtLeast(dip(400))
            val (hx, hy) = hubPosition()
            val x = (hx + headSize / 2 - width / 2).coerceIn(dip(8), (screenWidth - width - dip(8)).coerceAtLeast(0))
            val y = (hy + headSize - height / 2).coerceIn(dip(12), (screenHeight - height - dip(12)).coerceAtLeast(0))
            val params = overlayParams(width, height, x, y, focusable = true).apply {
                flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            }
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
            chatParams = params
            runCatching { manager.addView(shell, params) }
            markThreadRead(resolvedThread, botId)
        }
    }

    private fun closeChat() {
        chat?.let { runCatching { manager.removeView(it) } }
        chatWebView?.destroy()
        chat = null
        chatWebView = null
        chatParams = null
    }

    fun openFullApp(botId: String?, threadId: String) {
        handler.post {
            closeChat()
            removeRow()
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
            handler.removeCallbacks(collapseRow)
            removeTrash()
            closeChat()
            removeHeads()
            rowOpen = false
            flungBotId = null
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
            for (id in ids) notificationRows.remove(id)
            renderHeads()
        }
    }

    fun destroy() {
        handler.post {
            handler.removeCallbacks(collapseRow)
            runCatching { context.unregisterReceiver(screenReceiver) }
            closeChat()
            removeHeads()
            rowOpen = false
            flungBotId = null
        }
    }

    companion object {
        var instance: FloatingBubbles? = null
    }
}
