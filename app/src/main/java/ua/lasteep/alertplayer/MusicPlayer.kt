package ua.lasteep.alertplayer

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.DocumentsContract
import android.util.Log
import kotlin.math.max

/**
 * Плеер плейлиста из папки. Все методы вызываются только из главного потока.
 */
class MusicPlayer(private val ctx: Context, private val prefs: Prefs) {

    class Track(val uri: Uri, val title: String, val sortKey: String)

    private val tag = "MusicPlayer"
    private val handler = Handler(Looper.getMainLooper())

    private var tracks: List<Track> = emptyList()
    private var order: MutableList<Int> = mutableListOf()
    private var pos = 0                 // позиция в order
    private var pendingSeek = 0         // с какой секунды продолжить трек

    private var mp: MediaPlayer? = null
    private var prepared = false
    private var wantPlaying = false
    private var errorsInRow = 0

    private var fade = 1f
    private var fadeRunnable: Runnable? = null
    private var fadingOut = false
    private val afterPause = ArrayList<() -> Unit>()

    var onStateChanged: (() -> Unit)? = null
    var onPlaylistEnded: (() -> Unit)? = null

    private val audioAttrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    val hasTracks: Boolean get() = tracks.isNotEmpty()

    val isPlayingNow: Boolean
        get() = try {
            mp?.isPlaying == true
        } catch (e: Exception) {
            false
        }

    // ================= Загрузка папки =================

    fun loadFolder(done: (() -> Unit)? = null) {
        savePosition()
        releaseMp()
        val uriStr = prefs.musicFolderUri
        if (uriStr == null) {
            tracks = emptyList()
            order = mutableListOf()
            Status.musicInfo = null
            publish()
            done?.invoke()
            return
        }
        Thread {
            var list: List<Track>? = null
            try {
                list = scan(Uri.parse(uriStr))
            } catch (e: Exception) {
                Log.e(tag, "scan failed", e)
            }
            handler.post {
                val found = list
                if (found == null) {
                    tracks = emptyList()
                    Status.musicInfo = "Нет доступа к папке с музыкой. Выберите папку заново."
                } else {
                    tracks = found
                    Status.musicInfo = if (found.isEmpty()) "В выбранной папке нет аудиофайлов." else null
                }
                buildOrder()
                val last = prefs.lastTrackUri
                val idx = tracks.indexOfFirst { it.uri.toString() == last }
                if (idx >= 0) {
                    pos = max(0, order.indexOf(idx))
                    pendingSeek = prefs.lastPositionMs
                } else {
                    pos = 0
                    pendingSeek = 0
                }
                errorsInRow = 0
                publish()
                done?.invoke()
            }
        }.start()
    }

    private fun scan(tree: Uri): List<Track> {
        val out = ArrayList<Track>()
        scanDir(tree, DocumentsContract.getTreeDocumentId(tree), out, 0, "")
        out.sortWith { a, b -> a.sortKey.compareTo(b.sortKey, ignoreCase = true) }
        return out
    }

    private fun scanDir(tree: Uri, docId: String, out: MutableList<Track>, depth: Int, prefix: String) {
        if (depth > 6) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val cursor = ctx.contentResolver.query(childrenUri, cols, null, null, null) ?: return
        cursor.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val name = c.getString(1) ?: ""
                val mime = c.getString(2) ?: ""
                if (id != null) {
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        scanDir(tree, id, out, depth + 1, "$prefix$name/")
                    } else if (isAudio(name, mime)) {
                        out.add(
                            Track(
                                DocumentsContract.buildDocumentUriUsingTree(tree, id),
                                name.substringBeforeLast('.'),
                                prefix + name
                            )
                        )
                    }
                }
            }
        }
    }

    private fun isAudio(name: String, mime: String): Boolean {
        if (mime.startsWith("audio/")) return true
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in setOf("mp3", "m4a", "aac", "flac", "ogg", "oga", "opus", "wav", "wma", "amr", "mka")
    }

    private fun buildOrder() {
        order = tracks.indices.toMutableList()
        if (prefs.shuffle) order.shuffle()
    }

    /** Пересобрать порядок после переключения «Перемешивать». Текущий трек не прерывается. */
    fun reorder() {
        val cur = order.getOrNull(pos)
        buildOrder()
        if (cur != null) {
            if (prefs.shuffle) {
                order.remove(cur)
                order.add(0, cur)
                pos = 0
            } else {
                pos = max(0, order.indexOf(cur))
            }
        }
        publish()
    }

    // ================= Управление =================

    fun play() {
        if (tracks.isEmpty()) {
            publish()
            return
        }
        wantPlaying = true
        if (fadingOut) {
            cancelFade()
            fadingOut = false
            runAfterPause()
        }
        val p = mp
        if (p == null) {
            val seek = pendingSeek
            pendingSeek = 0
            openTrack(seek, true)
            return
        }
        if (prepared) {
            if (!p.isPlaying) {
                fade = 0f
                applyVolume()
                try {
                    p.start()
                } catch (e: Exception) {
                    Log.e(tag, "start failed", e)
                    skipBroken()
                    return
                }
                fadeTo(1f, 1500, null)
            } else if (fade < 1f) {
                fadeTo(1f, 800, null)
            }
        }
        publish()
    }

    /** Плавно приглушить и поставить на паузу, затем вызвать [cb]. */
    fun fadeOutAndPause(cb: () -> Unit) {
        wantPlaying = false
        afterPause.add(cb)
        val p = mp
        val playing = try {
            p != null && prepared && p.isPlaying
        } catch (e: Exception) {
            false
        }
        if (!playing) {
            cancelFade()
            fadingOut = false
            runAfterPause()
            publish()
            return
        }
        if (fadingOut) return
        fadingOut = true
        fadeTo(0f, 1200) {
            fadingOut = false
            try {
                if (mp?.isPlaying == true) mp?.pause()
            } catch (e: Exception) {
                Log.e(tag, "pause failed", e)
            }
            savePosition()
            runAfterPause()
            publish()
        }
    }

    fun next() {
        if (order.isEmpty()) return
        if (pos + 1 < order.size) {
            pos++
        } else {
            if (prefs.shuffle) buildOrder()
            pos = 0
        }
        pendingSeek = 0
        errorsInRow = 0
        val play = wantPlaying
        releaseMp()
        if (play) {
            wantPlaying = true
            openTrack(0, false)
        } else {
            publish()
        }
    }

    fun applyVolume() {
        val base = prefs.musicVolume.coerceIn(0, 100) / 100f
        val v = base * base * fade
        try {
            mp?.setVolume(v, v)
        } catch (e: Exception) {
            // плеер ещё не готов — громкость применится позже
        }
    }

    fun savePosition() {
        val t = currentTrack() ?: return
        prefs.lastTrackUri = t.uri.toString()
        val p = mp
        prefs.lastPositionMs = if (p != null && prepared) {
            try {
                p.currentPosition
            } catch (e: Exception) {
                0
            }
        } else {
            pendingSeek
        }
    }

    fun release() {
        savePosition()
        wantPlaying = false
        releaseMp()
    }

    // ================= Внутреннее =================

    private fun currentTrack(): Track? = order.getOrNull(pos)?.let { tracks.getOrNull(it) }

    private fun openTrack(seekMs: Int, fadeIn: Boolean) {
        releaseMp()
        val track = currentTrack() ?: return
        val player = MediaPlayer()
        mp = player
        prepared = false
        player.setAudioAttributes(audioAttrs)
        player.setWakeMode(ctx, PowerManager.PARTIAL_WAKE_LOCK)
        player.setOnPreparedListener {
            if (mp !== player) return@setOnPreparedListener
            prepared = true
            if (seekMs > 0) {
                try {
                    player.seekTo(seekMs)
                } catch (e: Exception) {
                    Log.w(tag, "seek failed", e)
                }
            }
            if (wantPlaying) {
                fade = if (fadeIn) 0f else 1f
                applyVolume()
                player.start()
                errorsInRow = 0
                if (fadeIn) fadeTo(1f, 1500, null)
            }
            publish()
        }
        player.setOnCompletionListener {
            if (mp === player) onTrackFinished()
        }
        player.setOnErrorListener { _, what, extra ->
            Log.e(tag, "error $what/$extra on ${track.title}")
            handler.post { if (mp === player) skipBroken() }
            true
        }
        try {
            player.setDataSource(ctx, track.uri)
            player.prepareAsync()
        } catch (e: Exception) {
            Log.e(tag, "open failed: ${track.title}", e)
            handler.post { if (mp === player) skipBroken() }
        }
        publish()
    }

    private fun onTrackFinished() {
        errorsInRow = 0
        if (order.isEmpty()) return
        if (pos + 1 < order.size) {
            pos++
        } else {
            if (!prefs.repeatAll) {
                wantPlaying = false
                pos = 0
                pendingSeek = 0
                releaseMp()
                publish()
                onPlaylistEnded?.invoke()
                return
            }
            if (prefs.shuffle) buildOrder()
            pos = 0
        }
        pendingSeek = 0
        releaseMp()
        if (wantPlaying) openTrack(0, false) else publish()
    }

    private fun skipBroken() {
        releaseMp()
        errorsInRow++
        if (order.isEmpty() || errorsInRow >= tracks.size) {
            wantPlaying = false
            Status.musicInfo = "Не удаётся воспроизвести файлы из папки."
            publish()
            onPlaylistEnded?.invoke()
            return
        }
        pos = (pos + 1) % order.size
        pendingSeek = 0
        if (wantPlaying) openTrack(0, false) else publish()
    }

    private fun releaseMp() {
        cancelFade()
        fadingOut = false
        runAfterPause()
        val p = mp
        mp = null
        prepared = false
        if (p != null) {
            try {
                p.release()
            } catch (e: Exception) {
                Log.w(tag, "release failed", e)
            }
        }
    }

    private fun runAfterPause() {
        if (afterPause.isEmpty()) return
        val list = ArrayList(afterPause)
        afterPause.clear()
        list.forEach { it() }
    }

    private fun fadeTo(target: Float, ms: Long, then: (() -> Unit)?) {
        cancelFade()
        val start = fade
        val steps = 25
        val stepMs = max(10L, ms / steps)
        var i = 0
        val r = object : Runnable {
            override fun run() {
                i++
                fade = start + (target - start) * i / steps
                applyVolume()
                if (i < steps) {
                    handler.postDelayed(this, stepMs)
                } else {
                    fadeRunnable = null
                    then?.invoke()
                }
            }
        }
        fadeRunnable = r
        handler.postDelayed(r, stepMs)
    }

    private fun cancelFade() {
        fadeRunnable?.let { handler.removeCallbacks(it) }
        fadeRunnable = null
    }

    private fun publish() {
        val t = currentTrack()
        Status.trackCount = tracks.size
        Status.trackIndex = if (tracks.isEmpty()) 0 else pos + 1
        Status.trackName = t?.title
        Status.musicPlaying = wantPlaying
        onStateChanged?.invoke()
    }
}
