package com.willingtocode.mydidstation

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build

/**
 * Whether this app may set exact alarms, and how to ask for it.
 *
 * The grant exists from Android 12 and is off by default for a new install from Android 14, so
 * a manifest permission is not enough: the person has to allow it once in Special access. Below
 * 12 there is no grant, and every alarm is exact.
 *
 * Both screens that need it, calls and the poll cadence, ask here rather than each deciding for
 * itself what "allowed" means.
 */
internal object ExactAlarms {

    fun allowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true

    /** Opens the one system screen that changes it. There is no dialog for this grant. */
    fun openSettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                    .setData(Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
