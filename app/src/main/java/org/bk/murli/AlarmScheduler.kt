package org.bk.murli

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.Calendar

/** Schedules the daily murli alarm (default 4:00 AM). */
object AlarmScheduler {
    private const val PREFS = "murli_prefs"

    fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun hour(ctx: Context) = prefs(ctx).getInt("hour", 4)
    fun minute(ctx: Context) = prefs(ctx).getInt("minute", 0)
    fun enabled(ctx: Context) = prefs(ctx).getBoolean("enabled", true)

    fun save(ctx: Context, hour: Int, minute: Int, enabled: Boolean) {
        prefs(ctx).edit().putInt("hour", hour).putInt("minute", minute)
            .putBoolean("enabled", enabled).apply()
    }

    private fun pending(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, 1001, Intent(ctx, AlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    fun nextTrigger(ctx: Context): Calendar {
        val c = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour(ctx))
            set(Calendar.MINUTE, minute(ctx))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= System.currentTimeMillis() + 1000) c.add(Calendar.DAY_OF_YEAR, 1)
        return c
    }

    fun canScheduleExact(ctx: Context): Boolean {
        val am = ctx.getSystemService(AlarmManager::class.java)
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
    }

    /** Schedules the next alarm. Uses setAlarmClock so it fires even in Doze. */
    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.cancel(pending(ctx))
        if (!enabled(ctx)) return
        val at = nextTrigger(ctx).timeInMillis
        val show = PendingIntent.getActivity(
            ctx, 1002, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        if (canScheduleExact(ctx)) {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pending(ctx))
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(ctx))
        }
    }
}
