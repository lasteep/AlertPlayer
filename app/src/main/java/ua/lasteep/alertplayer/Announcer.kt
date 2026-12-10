package ua.lasteep.alertplayer

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/**
 * Проигрывает объявления: сигнал «внимание» + свой аудиофайл или синтез речи.
 * Объявления идут строго по очереди в отдельном потоке.
 */
class Announcer(private val ctx: Context, private val prefs: Prefs) {

    enum class Kind { START, END }

    private val tag = "Announcer"
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private var tts: TextToSpeech? = null
    private val ttsReady = CountDownLatch(1)
    private val utterances = ConcurrentHashMap<String, CountDownLatch>()

    private val attrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val chimePcm: ShortArray by lazy { makeChime() }

    fun init() {
        tts = TextToSpeech(ctx, { status -> onTtsInit(status) }, "com.google.android.tts")
    }

    private fun onTtsInit(status: Int) {
        val t = tts
        if (status == TextToSpeech.SUCCESS && t != null) {
            val r = t.setLanguage(Locale.forLanguageTag("uk-UA"))
            Status.ttsInfo = if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                "Украинский голос не установлен. Установите «Синтезатор речи Google» " +
                    "и скачайте в нём украинский голос (см. инструкцию)."
            } else {
                null
            }
            t.setAudioAttributes(attrs)
            t.setSpeechRate(0.95f)
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}

                override fun onDone(utteranceId: String?) {
                    finishUtterance(utteranceId)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    finishUtterance(utteranceId)
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    finishUtterance(utteranceId)
                }
            })
        } else {
            Status.ttsInfo = "Синтез речи недоступен на телефоне. Используйте свои аудиофайлы."
        }
        ttsReady.countDown()
    }

    private fun finishUtterance(id: String?) {
        if (id != null) utterances.remove(id)?.countDown()
    }

    /** Поставить объявление в очередь. [onDone] вызывается в главном потоке. */
    fun announce(kind: Kind, onDone: () -> Unit) {
        executor.execute {
            try {
                play(kind)
            } catch (e: Exception) {
                Log.e(tag, "announce failed", e)
            }
            main.post { onDone() }
        }
    }

    private fun play(kind: Kind) {
        val useFile = if (kind == Kind.START) prefs.startUseFile else prefs.endUseFile
        val fileUri = if (kind == Kind.START) prefs.startFileUri else prefs.endFileUri
        val text = if (kind == Kind.START) prefs.startTextOrDefault() else prefs.endTextOrDefault()
        val times = prefs.announceTimes.coerceIn(1, 5)

        if (prefs.chime) playChime()
        for (i in 0 until times) {
            if (i > 0) Thread.sleep(1200)
            var ok = false
            if (useFile && fileUri != null) ok = playFile(Uri.parse(fileUri))
            if (!ok) speak(text) // если файла нет или он не открылся — читаем текст голосом
        }
        Thread.sleep(500)
    }

    private fun speak(text: String) {
        ttsReady.await(15, TimeUnit.SECONDS)
        val t = tts ?: return
        val id = UUID.randomUUID().toString()
        val latch = CountDownLatch(1)
        utterances[id] = latch
        val params = Bundle()
        params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f)
        val r = t.speak(text, TextToSpeech.QUEUE_FLUSH, params, id)
        if (r != TextToSpeech.SUCCESS) {
            utterances.remove(id)
            return
        }
        latch.await(3, TimeUnit.MINUTES)
    }

    private fun playFile(uri: Uri): Boolean {
        val done = CountDownLatch(1)
        var ok = true
        val p = MediaPlayer()
        return try {
            p.setAudioAttributes(attrs)
            p.setDataSource(ctx, uri)
            p.setOnCompletionListener { done.countDown() }
            p.setOnErrorListener { _, _, _ ->
                ok = false
                done.countDown()
                true
            }
            p.prepare()
            p.setVolume(1f, 1f)
            p.start()
            val dur = p.duration.toLong()
            val wait = if (dur > 0) dur + 5000 else 120_000L
            done.await(min(wait, 10 * 60_000L), TimeUnit.MILLISECONDS)
            ok
        } catch (e: Exception) {
            Log.e(tag, "file failed", e)
            false
        } finally {
            try {
                p.release()
            } catch (e: Exception) {
                Log.w(tag, "release failed", e)
            }
        }
    }

    // ---------- Сигнал «внимание»: три восходящих тона, генерируется в коде ----------

    private fun playChime() {
        val pcm = chimePcm
        var track: AudioTrack? = null
        try {
            track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(pcm.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(pcm, 0, pcm.size)
            track.setVolume(1f)
            track.play()
            Thread.sleep(pcm.size * 1000L / RATE + 300)
            track.stop()
        } catch (e: Exception) {
            Log.e(tag, "chime failed", e)
        } finally {
            try {
                track?.release()
            } catch (e: Exception) {
                Log.w(tag, "chime release failed", e)
            }
        }
    }

    private fun makeChime(): ShortArray {
        val notes = doubleArrayOf(523.25, 659.25, 783.99) // до-ми-соль
        val gap = 0.45
        val ring = 1.4
        val total = ((gap * (notes.size - 1) + ring) * RATE).toInt()
        val buf = DoubleArray(total)
        notes.forEachIndexed { k, f ->
            val start = (k * gap * RATE).toInt()
            val len = (ring * RATE).toInt()
            for (i in 0 until len) {
                val idx = start + i
                if (idx >= total) break
                val t = i.toDouble() / RATE
                val env = min(1.0, t / 0.01) * exp(-t * 3.0)
                buf[idx] += env * (sin(2 * PI * f * t) + 0.25 * sin(4 * PI * f * t) + 0.1 * sin(6 * PI * f * t))
            }
        }
        var peak = 0.0
        for (v in buf) peak = maxOf(peak, abs(v))
        val k = if (peak > 0) 0.8 / peak else 0.0
        return ShortArray(total) { (buf[it] * k * Short.MAX_VALUE).toInt().toShort() }
    }

    fun release() {
        executor.shutdownNow()
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (e: Exception) {
            Log.w(tag, "tts shutdown failed", e)
        }
        tts = null
    }

    companion object {
        private const val RATE = 44100
    }
}
