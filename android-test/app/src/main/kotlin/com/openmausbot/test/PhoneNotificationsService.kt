package com.openmausbot.test

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

/** Mirrors the last notifications into app-private storage so the WebView bridge can read them. */
class PhoneNotificationsService : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn ?: return
        val extras = notification.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val channel = (extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()).orEmpty()
        if (title.isBlank() && text.isBlank() && bigText.isBlank()) return
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val items = JSONArray(prefs.getString(KEY, "[]") ?: "[]")
        val row = JSONObject()
            .put("app", notification.packageName ?: "")
            .put("title", title)
            .put("channel", channel)
            .put("text", if (bigText.isNotBlank()) bigText else text)
            .put("at", notification.postTime)
        for (index in items.length() - 1 downTo 0) {
            val older = items.optJSONObject(index) ?: continue
            if (older.optString("app") == row.optString("app") && older.optString("title") == title && older.optString("text") == text) items.remove(index)
        }
        items.put(row)
        while (items.length() > LIMIT) items.remove(0)
        prefs.edit().putString(KEY, items.toString()).apply()
    }

    companion object {
        const val PREFS = "phone-notifications"
        const val KEY = "recent"
        private const val LIMIT = 30

        fun recent(context: android.content.Context): String =
            context.getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
    }
}
