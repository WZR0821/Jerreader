package com.jerreader.android.learning

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.MainActivity
import com.jerreader.android.R
import com.jerreader.shared.ai.LearningAISettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** 复习提醒 rules (2.10.0 R3 第二批), pure so a JVM test pins them. */
object ReviewReminderRules {
    /** The notification says only how many words are due, nothing of their content (SPEC 第 5 节). */
    fun message(count: Int): String = "今天有 $count 个词要复习"

    const val TITLE = "复习提醒"
    const val TEST_MESSAGE = "这是一条测试通知。收到它，说明每日复习提醒可以正常显示。"

    /** The next local [hour]:[minute] strictly after [nowMs]. */
    fun nextTriggerMs(nowMs: Long, hour: Int, minute: Int, zone: ZoneId): Long {
        val now = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone)
        var at = now.withHour(hour.coerceIn(0, 23)).withMinute(minute.coerceIn(0, 59)).withSecond(0).withNano(0)
        if (!at.toInstant().isAfter(now.toInstant())) at = at.plusDays(1)
        return at.toInstant().toEpochMilli()
    }
}

/**
 * 每日复习提醒 (2.10.0 R3 第二批): one inexact alarm a day at the reader's time (`setAndAllowWhileIdle`, so no exact-alarm
 * permission is asked), a local notification that only says how many words are due, a tap opens the app with
 * [EXTRA_OPEN_REVIEW] (the interface batch turns that into the review page). The notification permission (Android 13+)
 * is asked only when the reader turns the reminder on: the screen calls [needsPermissionRequest] and asks for
 * [Manifest.permission.POST_NOTIFICATIONS]; nothing here asks. [sendTestNotification] is for the 发一条测试通知 button.
 */
class ReviewReminderScheduler(private val context: Context) {
    private val alarms get() = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private val notifications get() = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /** Arms or cancels the alarm to match [settings]; call at start-up, after boot and after each change of the setting. */
    fun apply(settings: LearningAISettings, nowMs: Long = System.currentTimeMillis()) {
        if (!settings.reminderEnabled) { cancel(); return }
        val at = ReviewReminderRules.nextTriggerMs(nowMs, settings.reminderHour, settings.reminderMinute, ZoneId.systemDefault())
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarmIntent())
    }

    fun cancel() {
        alarms.cancel(alarmIntent())
    }

    /** True when the system lets the app post notifications now. */
    fun notificationsAllowed(): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return notifications.areNotificationsEnabled()
    }

    /** True when the screen should ask for the notification permission (Android 13+, not granted yet). */
    fun needsPermissionRequest(): Boolean =
        Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

    fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26 && notifications.getNotificationChannel(CHANNEL_ID) == null) {
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "每日复习提醒", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "每天在设定的时间提醒有多少个词要复习"
                }
            )
        }
    }

    /** Posts the reminder for [count] due words; false when notifications are not allowed. */
    fun post(count: Int, text: String = ReviewReminderRules.message(count), notificationId: Int = NOTIFICATION_ID): Boolean {
        if (!notificationsAllowed()) return false
        ensureChannel()
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA_OPEN_REVIEW, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(context, CHANNEL_ID) else android.app.Notification.Builder(context)
        notifications.notify(
            notificationId,
            builder.setSmallIcon(R.drawable.ic_launcher_monochrome).setContentTitle(ReviewReminderRules.TITLE).setContentText(text)
                .setContentIntent(open).setAutoCancel(true).build()
        )
        return true
    }

    /** 发一条测试通知: shows at once, without a count; false when notifications are not allowed (the screen says so). */
    fun sendTestNotification(): Boolean = post(0, ReviewReminderRules.TEST_MESSAGE, TEST_NOTIFICATION_ID)

    private fun alarmIntent(): PendingIntent = PendingIntent.getBroadcast(
        context, 1, Intent(context, ReviewReminderReceiver::class.java).setAction(ACTION_ALARM),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    companion object {
        const val CHANNEL_ID = "review_reminder"
        const val ACTION_ALARM = "com.jerreader.android.REVIEW_REMINDER"
        const val EXTRA_OPEN_REVIEW = "com.jerreader.android.OPEN_REVIEW"
        private const val NOTIFICATION_ID = 2101
        private const val TEST_NOTIFICATION_ID = 2102
    }
}

/** The alarm and the boot, time and time zone changes: posts the day's reminder and sets the next alarm. */
class ReviewReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val graph = (context.applicationContext as? JerreaderApplication)?.graph ?: return
        val scheduler = ReviewReminderScheduler(context.applicationContext)
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val settings = graph.learningAISettings.current()
                if (settings.reminderEnabled && intent.action == ReviewReminderScheduler.ACTION_ALARM) {
                    val due = runCatching { graph.learningRecords.dueWordCount() }.getOrDefault(0)
                    val direct = runCatching { graph.database.learningAiDao().dueDirectCount(System.currentTimeMillis()) }.getOrDefault(0)
                    if (direct > 0) scheduler.post(due + direct, "今天有 $due 个词、$direct 条译句要复习")
                    else if (due > 0) scheduler.post(due)
                }
                scheduler.apply(settings)
            } finally {
                pending.finish()
            }
        }
    }
}
