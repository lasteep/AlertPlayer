package ua.lasteep.alertplayer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Запуск службы после перезагрузки телефона и после обновления приложения. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val ok = action == Intent.ACTION_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (ok && Prefs(context).autostart) {
            AlertService.send(context, AlertService.ACTION_START)
        }
    }
}
