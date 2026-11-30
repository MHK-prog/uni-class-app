package com.mhkprog.uniclass

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

internal object ClassAlarmScheduler {
    internal const val ACTION_CLASS_ALARM = "com.mhkprog.uniclass.CLASS_ALARM"
    internal const val ACTION_REFRESH_ALARMS = "com.mhkprog.uniclass.REFRESH_CLASS_ALARMS"
    private const val CHANNEL_ID = "class-reminders"
    private const val SILENT_CHANNEL_ID = "class-reminders-with-ringtone"
    private const val SCHEDULER_PREFS = "eclass-alarm-scheduler"
    private const val KEY_PENDING_URIS = "pending-alarm-uris"
    private const val EXTRA_TITLE = "course-title"
    private const val EXTRA_TEACHER = "course-teacher"
    private const val EXTRA_CLASS = "class-name"
    private const val EXTRA_START = "class-start"
    private const val EXTRA_SEND_NOTIFICATION = "send-notification"
    private const val EXTRA_PLAY_ALARM = "play-alarm"
    private const val EXTRA_ALARM_SOUND = "alarm-sound"
    private const val EXTRA_IS_REFRESH = "is-refresh"
    private const val REFRESH_URI = "uniclass://class-reminder/refresh"
    private val tehranZone = ZoneId.of(PersianDates.TEHRAN_ZONE)

    fun hasExactAlarmAccess(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return manager.canScheduleExactAlarms()
    }

    fun requestExactAlarmAccess(context: Context): Boolean {
        if (hasExactAlarmAccess(context)) return true
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                    .setData(Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        return false
    }

    fun sync(context: Context, state: AppState) {
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val schedulerPrefs = appContext.getSharedPreferences(SCHEDULER_PREFS, Context.MODE_PRIVATE)
        val oldUris = schedulerPrefs.getStringSet(KEY_PENDING_URIS, emptySet()).orEmpty().toSet()
        oldUris.forEach { uri -> cancel(manager, appContext, uri) }

        val preferences = state.preferences
        val pendingUris = mutableSetOf<String>()
        if (!preferences.notificationsEnabled && !preferences.alarmsEnabled) {
            schedulerPrefs.edit().putStringSet(KEY_PENDING_URIS, emptySet()).apply()
            return
        }
        if (preferences.notificationsEnabled) ensureNotificationChannels(appContext)
        val exactAlarmAccess = hasExactAlarmAccess(appContext)

        val now = ZonedDateTime.now(tehranZone)
        val today = now.toLocalDate()
        for (dayOffset in 0L..20L) {
            val date = today.plusDays(dayOffset)
            val weekIndex = PersianDates.weekIndex(PersianDates.iso(date), state.termStartDate)
            val weekday = PersianDates.weekday(date)
            val meetings = state.courses.flatMap { course ->
                course.scheduleByWeek.getOrNull(weekIndex).orEmpty()
                    .filter { it.day == weekday && validTime(it.start) }
                    .map { course to it }
            }
            val firstStart = meetings.minOfOrNull { it.second.start.enDigits() }

            meetings.forEach meetingLoop@{ (course, meeting) ->
                val start = runCatching { LocalTime.parse(meeting.start.enDigits()) }.getOrNull() ?: return@meetingLoop
                val sendNotification = preferences.notificationsEnabled &&
                    (!preferences.notificationsFirstSessionOnly || meeting.start.enDigits() == firstStart)
                val playAlarm = preferences.alarmsEnabled && exactAlarmAccess &&
                    (!preferences.alarmsFirstSessionOnly || meeting.start.enDigits() == firstStart)
                if (!sendNotification && !playAlarm) return@meetingLoop

                val reminderAt = date.atTime(start).minusMinutes(preferences.alarmMinutesBefore.toLong())
                    .atZone(tehranZone)
                if (reminderAt.isAfter(now)) {
                    val uri = alarmUri(course.id, date, meeting.start)
                    val intent = alarmIntent(appContext, uri)
                        .putExtra(EXTRA_TITLE, course.title)
                        .putExtra(EXTRA_TEACHER, course.teacher)
                        .putExtra(EXTRA_CLASS, course.className)
                        .putExtra(EXTRA_START, meeting.start)
                        .putExtra(EXTRA_SEND_NOTIFICATION, sendNotification)
                        .putExtra(EXTRA_PLAY_ALARM, playAlarm)
                        .putExtra(EXTRA_ALARM_SOUND, preferences.alarmSound)
                    schedule(manager, appContext, intent, reminderAt.toInstant().toEpochMilli())
                    pendingUris += uri
                }
            }
        }

        // Rebuild the next day’s schedule while the app may be closed.
        val refreshAt = today.plusDays(1).atTime(3, 0).atZone(tehranZone)
        if (refreshAt.isAfter(now)) {
            val refreshIntent = alarmIntent(appContext, REFRESH_URI, ACTION_REFRESH_ALARMS)
                .putExtra(EXTRA_IS_REFRESH, true)
            schedule(manager, appContext, refreshIntent, refreshAt.toInstant().toEpochMilli())
            pendingUris += REFRESH_URI
        }
        schedulerPrefs.edit().putStringSet(KEY_PENDING_URIS, pendingUris).apply()
    }

    fun deliver(context: Context, intent: Intent) {
        if (intent.getBooleanExtra(EXTRA_IS_REFRESH, false)) return
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "کلاس" }
        val teacher = intent.getStringExtra(EXTRA_TEACHER).orEmpty()
        val className = intent.getStringExtra(EXTRA_CLASS).orEmpty()
        val start = intent.getStringExtra(EXTRA_START).orEmpty().faDigits()
        val detail = buildList {
            if (start.isNotBlank()) add("ساعت $start")
            if (className.isNotBlank()) add("کلاس $className")
            if (teacher.isNotBlank()) add("استاد $teacher")
        }.joinToString(" · ").ifBlank { "زمان برگزاری کلاس رسیده است." }

        if (intent.getBooleanExtra(EXTRA_PLAY_ALARM, false)) {
            val playbackIntent = Intent(context, ClassAlarmPlaybackService::class.java)
                .setAction(ClassAlarmPlaybackService.ACTION_PLAY)
                .putExtra(ClassAlarmPlaybackService.EXTRA_TITLE, title)
                .putExtra(ClassAlarmPlaybackService.EXTRA_DETAIL, detail)
                .putExtra(ClassAlarmPlaybackService.EXTRA_SOUND, intent.getStringExtra(EXTRA_ALARM_SOUND).orEmpty())
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(playbackIntent)
                else context.startService(playbackIntent)
            }
        }

        if (intent.getBooleanExtra(EXTRA_SEND_NOTIFICATION, false) && canShowNotifications(context)) {
            showClassNotification(context, intent, title, detail, intent.getBooleanExtra(EXTRA_PLAY_ALARM, false))
        }
    }

    private fun showClassNotification(context: Context, intent: Intent, title: String, detail: String, withRingtone: Boolean) {
        ensureNotificationChannels(context)
        val notificationId = intent.dataString?.hashCode() ?: title.hashCode()
        val openApp = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .setData(Uri.parse("uniclass://class-reminder/open/$notificationId"))
        val contentIntent = PendingIntent.getActivity(
            context, notificationId, openApp, PendingIntent.FLAG_UPDATE_CURRENT or immutableFlag()
        )
        val channel = if (withRingtone) SILENT_CHANNEL_ID else CHANNEL_ID
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(context, channel)
        else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        val notification = builder
            .setSmallIcon(R.drawable.ic_notification_alarm)
            .setContentTitle("یادآوری کلاس: $title")
            .setContentText(detail)
            .setStyle(Notification.BigTextStyle().bigText(detail))
            .setCategory(Notification.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .setDefaults(if (withRingtone) 0 else Notification.DEFAULT_ALL)
            .build()
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(notificationId, notification)
    }

    private fun canShowNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        return (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).areNotificationsEnabled()
    }

    private fun ensureNotificationChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "اعلان‌های کلاس", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "یادآوری زمان شروع کلاس‌های یونی‌کلاس"
                    enableVibration(true)
                    setShowBadge(true)
                }
            )
            manager.createNotificationChannel(
                NotificationChannel(SILENT_CHANNEL_ID, "اعلان همراه با زنگ", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "جزئیات جلسه‌ای که زنگ هشدار صوتی دارد"
                    enableVibration(false)
                    setSound(null, null)
                    setShowBadge(true)
                }
            )
        }
    }

    private fun schedule(manager: AlarmManager, context: Context, intent: Intent, triggerAtMillis: Long) {
        val pendingIntent = PendingIntent.getBroadcast(
            context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or immutableFlag()
        )
        val exactAvailable = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
        val scheduledExactly = if (exactAvailable) runCatching {
            manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
        }.isSuccess else false
        if (!scheduledExactly) manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
    }

    private fun cancel(manager: AlarmManager, context: Context, uri: String) {
        val action = if (uri == REFRESH_URI) ACTION_REFRESH_ALARMS else ACTION_CLASS_ALARM
        val pendingIntent = PendingIntent.getBroadcast(
            context, 0, alarmIntent(context, uri, action), PendingIntent.FLAG_NO_CREATE or immutableFlag()
        ) ?: return
        manager.cancel(pendingIntent)
        pendingIntent.cancel()
    }

    private fun alarmIntent(context: Context, uri: String, action: String = ACTION_CLASS_ALARM) =
        Intent(context, ClassAlarmReceiver::class.java).setAction(action).setData(Uri.parse(uri))

    private fun alarmUri(courseId: String, date: LocalDate, start: String) =
        Uri.Builder().scheme("uniclass").authority("class-reminder")
            .appendPath(courseId).appendPath(date.toString()).appendPath(start).build().toString()

    private fun immutableFlag() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
}

class ClassAlarmPlaybackService : Service() {
    private var player: MediaPlayer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopAlarm()
            return START_NOT_STICKY
        }
        val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "کلاس" }
        val detail = intent?.getStringExtra(EXTRA_DETAIL).orEmpty()
        ensurePlaybackChannel()
        startForeground(NOTIFICATION_ID, playbackNotification(title, detail))

        stopPlayer()
        val resource = when (intent?.getStringExtra(EXTRA_SOUND)) {
            "beep_02" -> R.raw.alarm_beep_02
            "classic" -> R.raw.alarm_classic
            else -> R.raw.alarm_beep_01
        }
        player = runCatching {
            val created = MediaPlayer()
            try {
                created.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                resources.openRawResourceFd(resource).use { source ->
                    created.setDataSource(source.fileDescriptor, source.startOffset, source.length)
                }
                created.prepare()
                created.isLooping = true
                created.start()
                created
            } catch (failure: Exception) {
                runCatching { created.release() }
                throw failure
            }
        }.getOrNull()
        if (player == null) stopAlarm()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopPlayer()
        super.onDestroy()
    }

    private fun stopAlarm() {
        stopPlayer()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopPlayer() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
    }

    private fun ensurePlaybackChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(PLAYBACK_CHANNEL_ID, "پخش زنگ کلاس", NotificationManager.IMPORTANCE_LOW).apply {
                description = "نمایش وضعیت زنگ صوتی کلاس و دکمهٔ توقف آن"
                setSound(null, null)
                enableVibration(false)
            }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    private fun playbackNotification(title: String, detail: String): Notification {
        val stopIntent = PendingIntent.getService(
            this, 901, Intent(this, ClassAlarmPlaybackService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, PLAYBACK_CHANNEL_ID)
        else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder.setSmallIcon(R.drawable.ic_notification_alarm)
            .setContentTitle("زنگ کلاس: $title")
            .setContentText(detail.ifBlank { "برای خاموش کردن زنگ، توقف را بزنید." })
            .setCategory(Notification.CATEGORY_ALARM)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_media_pause, "توقف زنگ", stopIntent)
            .build()
    }

    companion object {
        internal const val ACTION_PLAY = "com.mhkprog.uniclass.PLAY_CLASS_ALARM"
        internal const val EXTRA_TITLE = "playback-title"
        internal const val EXTRA_DETAIL = "playback-detail"
        internal const val EXTRA_SOUND = "playback-sound"
        private const val ACTION_STOP = "com.mhkprog.uniclass.STOP_CLASS_ALARM"
        private const val PLAYBACK_CHANNEL_ID = "class-alarm-playback"
        private const val NOTIFICATION_ID = 91001
    }
}

class ClassAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_DATE_CHANGED -> ClassAlarmScheduler.sync(context, ScheduleStore(context).state)
            ClassAlarmScheduler.ACTION_CLASS_ALARM -> {
                ClassAlarmScheduler.deliver(context, intent)
                ClassAlarmScheduler.sync(context, ScheduleStore(context).state)
            }
            ClassAlarmScheduler.ACTION_REFRESH_ALARMS ->
                ClassAlarmScheduler.sync(context, ScheduleStore(context).state)
        }
    }
}
