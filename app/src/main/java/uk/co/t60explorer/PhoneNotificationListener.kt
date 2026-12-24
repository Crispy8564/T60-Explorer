package uk.co.t60explorer

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PhoneNotificationListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val extras = sbn.notification.extras
        val title = extras.getCharSequence("android.title")?.toString().orEmpty()
        val text = extras.getCharSequence("android.text")?.toString()
            ?: extras.getCharSequence("android.bigText")?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return

        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.UK).format(Date())
        val safe = listOf(stamp, sbn.packageName, title, text)
            .joinToString(" | ") { it.replace("\\n", " ").replace("\\r", " ") }
        val prefs = getSharedPreferences("phone_notification_capture", MODE_PRIVATE)
        val old = prefs.getString("recent_notifications", "").orEmpty()
        val updated = (old.split("\\n").filter { it.isNotBlank() } + safe).takeLast(30).joinToString("\\n")
        prefs.edit().putString("recent_notifications", updated).apply()
    }
}
