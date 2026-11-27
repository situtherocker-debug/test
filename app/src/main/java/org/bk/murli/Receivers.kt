package org.bk.murli

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/** Fired at 4 AM: starts the murli reader and books tomorrow's alarm. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ContextCompat.startForegroundService(
            context, Intent(context, MurliService::class.java).setAction(MurliService.ACTION_START)
        )
        AlarmScheduler.schedule(context)
    }
}

/** Re-creates the alarm after reboot, app update or clock change. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AlarmScheduler.schedule(context)
    }
}
