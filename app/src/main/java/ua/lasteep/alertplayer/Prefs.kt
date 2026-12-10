package ua.lasteep.alertplayer

import android.content.Context
import android.content.SharedPreferences
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** Все настройки и сохранённое состояние приложения. */
class Prefs(context: Context) {

    companion object {
        const val DEFAULT_START_TEXT =
            "Увага! Повітряна тривога! Просимо всіх негайно пройти до найближчого укриття."
        const val DEFAULT_END_TEXT =
            "Увага! Відбій повітряної тривоги."
    }

    private val p: SharedPreferences =
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    // ---------- Музыка ----------
    var musicFolderUri: String? by str("musicFolderUri")
    var musicFolderName: String? by str("musicFolderName")
    var shuffle: Boolean by bool("shuffle", false)
    var repeatAll: Boolean by bool("repeatAll", true)
    var musicVolume: Int by int("musicVolume", 80)          // 5..100 %

    // ---------- Регион ----------
    var regionId: String? by str("regionId")
    var regionName: String? by str("regionName")

    // ---------- Поведение при тревоге ----------
    var keepMusicDuringAlert: Boolean by bool("keepMusicDuringAlert", false)
    var repeatAnnounceMinutes: Int by int("repeatAnnounceMinutes", 5)
    var announceTimes: Int by int("announceTimes", 2)
    var chime: Boolean by bool("chime", true)

    // ---------- Объявления ----------
    var startUseFile: Boolean by bool("startUseFile", false)
    var startText: String? by str("startText")
    var startFileUri: String? by str("startFileUri")
    var startFileName: String? by str("startFileName")

    var endUseFile: Boolean by bool("endUseFile", false)
    var endText: String? by str("endText")
    var endFileUri: String? by str("endFileUri")
    var endFileName: String? by str("endFileName")

    // ---------- Прочее ----------
    var autostart: Boolean by bool("autostart", true)

    // ---------- Сохранённое состояние ----------
    var userWantsMusic: Boolean by bool("userWantsMusic", false)
    var lastTrackUri: String? by str("lastTrackUri")
    var lastPositionMs: Int by int("lastPositionMs", 0)
    var savedAlertActive: Boolean by bool("savedAlertActive", false)
    var savedAlertRegion: String? by str("savedAlertRegion")
    var savedAlertSince: Long by long("savedAlertSince", 0L)

    fun startTextOrDefault(): String =
        startText?.takeIf { it.isNotBlank() } ?: DEFAULT_START_TEXT

    fun endTextOrDefault(): String =
        endText?.takeIf { it.isNotBlank() } ?: DEFAULT_END_TEXT

    // ---------- Делегаты ----------
    private fun str(key: String) = object : ReadWriteProperty<Any?, String?> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): String? = p.getString(key, null)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: String?) {
            p.edit().putString(key, value).apply()
        }
    }

    private fun bool(key: String, def: Boolean) = object : ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): Boolean = p.getBoolean(key, def)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) {
            p.edit().putBoolean(key, value).apply()
        }
    }

    private fun int(key: String, def: Int) = object : ReadWriteProperty<Any?, Int> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): Int = p.getInt(key, def)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) {
            p.edit().putInt(key, value).apply()
        }
    }

    private fun long(key: String, def: Long) = object : ReadWriteProperty<Any?, Long> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): Long = p.getLong(key, def)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Long) {
            p.edit().putLong(key, value).apply()
        }
    }
}
