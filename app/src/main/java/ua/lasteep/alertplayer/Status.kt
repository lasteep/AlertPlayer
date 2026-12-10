package ua.lasteep.alertplayer

/** Текущее состояние службы, которое показывает экран приложения. */
object Status {
    @Volatile var serviceRunning = false

    @Volatile var alertKnown = false       // была ли хоть одна успешная проверка
    @Volatile var alertActive = false
    @Volatile var alertSince = 0L

    @Volatile var checking = false         // идёт ручная проверка
    @Volatile var confirming = false       // статус изменился, ждём подтверждения
    @Volatile var lastCheckOk = 0L          // время последней успешной проверки
    @Volatile var offlineSince = 0L         // 0 = связь есть

    @Volatile var musicPlaying = false
    @Volatile var trackName: String? = null
    @Volatile var trackIndex = 0
    @Volatile var trackCount = 0
    @Volatile var announcing = false

    @Volatile var musicInfo: String? = null // предупреждения про музыку
    @Volatile var ttsInfo: String? = null   // предупреждения про голос
}
