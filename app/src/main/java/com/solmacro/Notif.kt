package com.solmacro

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

// Status notifications: Wireless debugging state, a pairing-code box in the shade (so the code can be typed while the
// Settings pairing dialog stays open), and the fishing progress.
object Notif {
    private const val CH = "status"
    const val ID_ADB = 2
    const val ID_FISH = 3
    private const val KEY_CODE = "code"

    private fun nm(c: Context) = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun allowed(c: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun base(c: Context, title: String, text: String): Notification.Builder {
        nm(c).createNotificationChannel(NotificationChannel(CH, "LuminFish status", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(c, CH)
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
    }

    fun post(c: Context, id: Int, title: String, text: String, ongoing: Boolean = false) {
        try {
            if (!allowed(c)) return
            nm(c).notify(id, base(c, title, text).setOngoing(ongoing).build())
        } catch (e: Throwable) {
            Dbg.add("Notification failed: " + e.message)
        }
    }

    fun cancel(c: Context, id: Int) {
        try { nm(c).cancel(id) } catch (_: Throwable) {}
    }

    fun adb(c: Context, ok: Boolean, msg: String) {
        post(c, ID_ADB, if (ok) "Wireless debugging connected" else "Wireless debugging", msg)
    }

    fun fishing(c: Context, text: String) = post(c, ID_FISH, "LuminFish is fishing", text, true)

    // a notification with a text box: type the 6 digit pairing code in it, the phone pairs and connects
    fun pairPrompt(c: Context, hint: String = "Open Pair device with pairing code in Wireless debugging, then type the code here") {
        try {
            if (!allowed(c)) return
            val ri = RemoteInput.Builder(KEY_CODE).setLabel("6 digit pairing code").build()
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pi = PendingIntent.getBroadcast(c, 1, Intent(c, PairReceiver::class.java), flags)
            val act = Notification.Action.Builder(android.R.drawable.ic_menu_edit, "Enter pairing code", pi).addRemoteInput(ri).build()
            nm(c).notify(ID_ADB, base(c, "Pair Wireless debugging", hint).addAction(act).build())
        } catch (e: Throwable) {
            Dbg.add("Pairing notification failed: " + e.message)
        }
    }

    fun readCode(i: Intent): String =
        RemoteInput.getResultsFromIntent(i)?.getCharSequence(KEY_CODE)?.toString()?.filter { it.isDigit() } ?: ""
}

class PairReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = c.applicationContext
        val code = Notif.readCode(i)
        if (code.length != 6) {
            Notif.pairPrompt(app, "The code has 6 digits. Type it again")
            return
        }
        Notif.post(app, Notif.ID_ADB, "Pairing...", "Please wait")
        val pr = goAsync()
        Adb.pair(app, code) { _, _ -> pr.finish() }
    }
}
