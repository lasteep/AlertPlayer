package ua.lasteep.alertplayer

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    companion object {
        private const val REQ_FOLDER = 1
        private const val REQ_START_FILE = 2
        private const val REQ_END_FILE = 3
    }

    private lateinit var prefs: Prefs
    private val handler = Handler(Looper.getMainLooper())
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val secFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private lateinit var statusTitle: TextView
    private lateinit var regionLine: TextView
    private lateinit var statusNet: TextView
    private lateinit var trackText: TextView
    private lateinit var infoText: TextView
    private lateinit var playBtn: Button
    private lateinit var folderBtn: Button
    private lateinit var regionBtn: Button
    private lateinit var startFileBtn: Button
    private lateinit var endFileBtn: Button
    private lateinit var startFileRadio: RadioButton
    private lateinit var endFileRadio: RadioButton
    private lateinit var batteryBtn: Button

    // ---------- Черновик настроек: применяется кнопкой «Применить» ----------
    private var dShuffle = false
    private var dRepeatAll = true
    private var dVolume = 80
    private var dKeepMusic = false
    private var dChime = true
    private var dTimes = "2"
    private var dRepeatMin = "5"
    private var dStartUseFile = false
    private var dStartText = ""
    private var dStartFileUri: String? = null
    private var dStartFileName: String? = null
    private var dEndUseFile = false
    private var dEndText = ""
    private var dEndFileUri: String? = null
    private var dEndFileName: String? = null

    private val musicSec = Section { applyMusic() }
    private val alertSec = Section { applyAlert() }
    private val startSec = Section { applyStart() }
    private val endSec = Section { applyEnd() }

    /** Кнопка «Применить» для одного раздела настроек. */
    private inner class Section(private val onApply: () -> Boolean) {
        private var btn: Button? = null
        var dirty = false
            private set

        fun attach(root: LinearLayout) {
            val b = Button(this@MainActivity)
            b.isAllCaps = false
            b.textSize = 16f
            b.setOnClickListener {
                if (dirty && onApply()) {
                    dirty = false
                    showApplied("✔ Применено в ${secFmt.format(Date())}")
                    Toast.makeText(this@MainActivity, "Настройки применены", Toast.LENGTH_SHORT).show()
                }
            }
            root.addView(b)
            btn = b
            showApplied("✔ Настройки сохранены")
        }

        fun changed() {
            val b = btn ?: return
            dirty = true
            b.isEnabled = true
            b.text = "💾 Применить изменения"
            b.setTextColor(Color.rgb(191, 54, 12))
        }

        private fun showApplied(text: String) {
            val b = btn ?: return
            b.isEnabled = false
            b.text = text
            b.setTextColor(Color.rgb(46, 125, 50))
        }
    }

    private fun loadDraft() {
        dShuffle = prefs.shuffle
        dRepeatAll = prefs.repeatAll
        dVolume = prefs.musicVolume
        dKeepMusic = prefs.keepMusicDuringAlert
        dChime = prefs.chime
        dTimes = prefs.announceTimes.toString()
        dRepeatMin = prefs.repeatAnnounceMinutes.toString()
        dStartUseFile = prefs.startUseFile
        dStartText = prefs.startTextOrDefault()
        dStartFileUri = prefs.startFileUri
        dStartFileName = prefs.startFileName
        dEndUseFile = prefs.endUseFile
        dEndText = prefs.endTextOrDefault()
        dEndFileUri = prefs.endFileUri
        dEndFileName = prefs.endFileName
    }

    private fun volumeText(v: Int) = "Громкость музыки: $v% (объявления всегда на полной громкости)"

    private fun applyMusic(): Boolean {
        val reshuffle = prefs.shuffle != dShuffle
        prefs.repeatAll = dRepeatAll
        prefs.shuffle = dShuffle
        prefs.musicVolume = dVolume
        if (reshuffle) AlertService.send(this, AlertService.ACTION_RESHUFFLE)
        AlertService.send(this, AlertService.ACTION_VOLUME)
        return true
    }

    private fun applyAlert(): Boolean {
        val times = dTimes.trim().toIntOrNull()
        val minutes = dRepeatMin.trim().toIntOrNull()
        if (times == null || times !in 1..3) {
            Toast.makeText(this, "Количество объявлений подряд: число от 1 до 3", Toast.LENGTH_LONG).show()
            return false
        }
        if (minutes == null || minutes !in 0..240) {
            Toast.makeText(this, "Интервал повтора: число минут от 0 до 240", Toast.LENGTH_LONG).show()
            return false
        }
        prefs.keepMusicDuringAlert = dKeepMusic
        prefs.chime = dChime
        prefs.announceTimes = times
        prefs.repeatAnnounceMinutes = minutes
        AlertService.send(this, AlertService.ACTION_SETTINGS)
        return true
    }

    private fun applyStart(): Boolean {
        if (dStartUseFile && dStartFileUri == null) {
            Toast.makeText(this, "Выберите аудиофайл или переключитесь на «Голосом»", Toast.LENGTH_LONG).show()
            return false
        }
        prefs.startUseFile = dStartUseFile
        prefs.startText = dStartText
        prefs.startFileUri = dStartFileUri
        prefs.startFileName = dStartFileName
        return true
    }

    private fun applyEnd(): Boolean {
        if (dEndUseFile && dEndFileUri == null) {
            Toast.makeText(this, "Выберите аудиофайл или переключитесь на «Голосом»", Toast.LENGTH_LONG).show()
            return false
        }
        prefs.endUseFile = dEndUseFile
        prefs.endText = dEndText
        prefs.endFileUri = dEndFileUri
        prefs.endFileName = dEndFileName
        return true
    }

    private val refresher = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
        }
        loadDraft()
        setContentView(buildUi())
        AlertService.send(this, AlertService.ACTION_START)
    }

    override fun onResume() {
        super.onResume()
        if (!Status.serviceRunning) AlertService.send(this, AlertService.ACTION_START)
        handler.post(refresher)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refresher)
    }

    // ================= Интерфейс =================

    private fun px(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildUi(): View {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(px(16), px(12), px(16), px(40))

        // ---------- Статус ----------
        statusTitle = TextView(this).apply {
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
        }
        root.addView(statusTitle)
        regionLine = TextView(this).apply {
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
        }
        root.addView(regionLine)
        statusNet = TextView(this).apply { textSize = 14f }
        root.addView(statusNet)
        button(root, "🔄 Проверить тревогу сейчас") {
            if (prefs.regionId == null) {
                Toast.makeText(this, "Сначала выберите регион", Toast.LENGTH_LONG).show()
            } else {
                Status.checking = true
                AlertService.send(this, AlertService.ACTION_CHECK_NOW)
                refresh()
            }
        }
        trackText = TextView(this).apply {
            textSize = 16f
            setPadding(0, px(8), 0, 0)
        }
        root.addView(trackText)
        infoText = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.rgb(191, 54, 12))
            setPadding(0, px(6), 0, 0)
        }
        root.addView(infoText)

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        playBtn = Button(this)
        playBtn.setOnClickListener { onPlayPause() }
        row.addView(playBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val nextBtn = Button(this)
        nextBtn.text = "⏭ Следующий"
        nextBtn.setOnClickListener { AlertService.send(this, AlertService.ACTION_NEXT) }
        row.addView(nextBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(row)

        // ---------- Музыка ----------
        header(root, "Музыка")
        folderBtn = button(root, "") { pickFolder() }
        switch(root, "Повтор плейлиста по кругу", dRepeatAll) {
            dRepeatAll = it
            musicSec.changed()
        }
        switch(root, "Перемешивать треки", dShuffle) {
            dShuffle = it
            musicSec.changed()
        }
        val volLabel = TextView(this)
        volLabel.textSize = 14f
        volLabel.setPadding(0, px(8), 0, px(2))
        volLabel.text = volumeText(dVolume)
        root.addView(volLabel)
        val seek = SeekBar(this)
        seek.max = 100
        seek.progress = dVolume
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                dVolume = maxOf(5, progress)
                volLabel.text = volumeText(dVolume)
                musicSec.changed()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        root.addView(seek)
        musicSec.attach(root)

        // ---------- Регион ----------
        header(root, "Регион тревоги")
        regionBtn = button(root, "") { pickRegion() }
        label(root, "Регион применяется сразу после выбора.")

        // ---------- Во время тревоги ----------
        header(root, "Во время тревоги")
        radioPair(
            root,
            "Музыка молчит до отбоя",
            "Музыка играет дальше после объявления",
            dKeepMusic
        ) { second ->
            dKeepMusic = second
            alertSec.changed()
        }
        switch(root, "Сигнал «внимание» перед объявлением", dChime) {
            dChime = it
            alertSec.changed()
        }
        numberField(root, "Сколько раз подряд звучит объявление (1–3):", dTimes) {
            dTimes = it
            alertSec.changed()
        }
        numberField(root, "Повторять объявление о тревоге каждые N минут (0 — не повторять):", dRepeatMin) {
            dRepeatMin = it
            alertSec.changed()
        }
        alertSec.attach(root)

        // ---------- Объявление о тревоге ----------
        header(root, "Объявление о начале тревоги")
        startFileRadio = radioPair(root, "Голосом (текст ниже)", "Свой аудиофайл", dStartUseFile) {
            dStartUseFile = it
            startSec.changed()
        }
        textField(root, dStartText) {
            dStartText = it
            startSec.changed()
        }
        startFileBtn = button(root, "") { pickAudio(REQ_START_FILE) }
        startSec.attach(root)
        button(root, "▶ Прослушать (тест тревоги)") {
            if (startSec.dirty || alertSec.dirty) {
                Toast.makeText(this, "Сначала нажмите «Применить»: тест использует сохранённые настройки", Toast.LENGTH_LONG).show()
            } else {
                AlertService.send(this, AlertService.ACTION_TEST_START)
            }
        }

        // ---------- Объявление об отбое ----------
        header(root, "Объявление об отбое")
        endFileRadio = radioPair(root, "Голосом (текст ниже)", "Свой аудиофайл", dEndUseFile) {
            dEndUseFile = it
            endSec.changed()
        }
        textField(root, dEndText) {
            dEndText = it
            endSec.changed()
        }
        endFileBtn = button(root, "") { pickAudio(REQ_END_FILE) }
        endSec.attach(root)
        button(root, "▶ Прослушать (тест отбоя)") {
            if (endSec.dirty || alertSec.dirty) {
                Toast.makeText(this, "Сначала нажмите «Применить»: тест использует сохранённые настройки", Toast.LENGTH_LONG).show()
            } else {
                AlertService.send(this, AlertService.ACTION_TEST_END)
            }
        }
        label(root, "Тест не меняет статус тревоги: музыка приглушится, прозвучит объявление, и музыка продолжится.")

        // ---------- Надёжность ----------
        header(root, "Надёжная работа")
        batteryBtn = button(root, "") { openBatterySettings() }
        button(root, "Открыть настройки приложения (Батарея → Без ограничений)") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        switch(root, "Запускать автоматически после перезагрузки", prefs.autostart) {
            prefs.autostart = it
            Toast.makeText(this, if (it) "Автозапуск включён" else "Автозапуск выключен", Toast.LENGTH_SHORT).show()
        }
        button(root, "Выключить приложение полностью") {
            AlertService.send(this, AlertService.ACTION_EXIT)
            finish()
        }

        updateLabels()
        val scroll = ScrollView(this)
        scroll.addView(root)
        return scroll
    }

    private fun header(root: LinearLayout, text: String) {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = 19f
        tv.setTypeface(tv.typeface, Typeface.BOLD)
        tv.setTextColor(Color.rgb(21, 101, 192))
        tv.setPadding(0, px(24), 0, px(4))
        root.addView(tv)
    }

    private fun label(root: LinearLayout, text: String) {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = 14f
        tv.setPadding(0, px(8), 0, px(2))
        root.addView(tv)
    }

    private fun button(root: LinearLayout, text: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = text
        b.isAllCaps = false
        b.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        b.setOnClickListener { onClick() }
        root.addView(b)
        return b
    }

    private fun switch(root: LinearLayout, text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        val s = Switch(this)
        s.text = text
        s.textSize = 16f
        s.isChecked = checked
        s.setPadding(0, px(8), 0, px(8))
        s.setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
        root.addView(s)
    }

    /** Две радиокнопки. Возвращает вторую (чтобы её можно было отметить из кода). */
    private fun radioPair(
        root: LinearLayout,
        first: String,
        second: String,
        secondChecked: Boolean,
        onChange: (Boolean) -> Unit
    ): RadioButton {
        val group = RadioGroup(this)
        val a = RadioButton(this)
        a.id = View.generateViewId()
        a.text = first
        a.textSize = 16f
        val b = RadioButton(this)
        b.id = View.generateViewId()
        b.text = second
        b.textSize = 16f
        group.addView(a)
        group.addView(b)
        group.check(if (secondChecked) b.id else a.id)
        group.setOnCheckedChangeListener { _, id -> onChange(id == b.id) }
        root.addView(group)
        return b
    }

    private fun textField(root: LinearLayout, value: String, onChange: (String) -> Unit) {
        val et = EditText(this)
        et.setText(value)
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        et.minLines = 2
        watch(et, onChange)
        root.addView(et)
    }

    private fun numberField(root: LinearLayout, text: String, value: String, onChange: (String) -> Unit) {
        label(root, text)
        val et = EditText(this)
        et.setText(value)
        et.inputType = InputType.TYPE_CLASS_NUMBER
        watch(et, onChange)
        root.addView(et, LinearLayout.LayoutParams(px(120), LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun watch(et: EditText, onChange: (String) -> Unit) {
        et.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                onChange(s?.toString() ?: "")
            }
        })
    }

    private fun updateLabels() {
        folderBtn.text = "📁 Папка с музыкой: " + (prefs.musicFolderName ?: "не выбрана (нажмите)")
        regionBtn.text = "📍 Регион: " + (prefs.regionName ?: "не выбран (нажмите)")
        startFileBtn.text = "🎵 Аудиофайл: " + (dStartFileName ?: "не выбран (нажмите)")
        endFileBtn.text = "🎵 Аудиофайл: " + (dEndFileName ?: "не выбран (нажмите)")
    }

    private fun refresh() {
        val now = System.currentTimeMillis()
        when {
            prefs.regionId == null -> {
                statusTitle.text = "Выберите регион тревоги ↓"
                statusTitle.setTextColor(Color.DKGRAY)
            }
            !Status.alertKnown || Status.confirming -> {
                statusTitle.text = if (Status.confirming) "⏳ Статус меняется, перепроверяю…" else "⏳ Проверяю тревогу…"
                statusTitle.setTextColor(Color.DKGRAY)
            }
            Status.alertActive -> {
                statusTitle.text = "🚨 ТРЕВОГА с ${timeFmt.format(Date(Status.alertSince))}"
                statusTitle.setTextColor(Color.rgb(198, 40, 40))
            }
            else -> {
                statusTitle.text = "✅ Тревоги нет"
                statusTitle.setTextColor(Color.rgb(46, 125, 50))
            }
        }

        regionLine.text = "📍 " + (prefs.regionName ?: "Регион не выбран")

        val off = Status.offlineSince
        statusNet.text = when {
            Status.checking -> "Проверяю…"
            off > 0 -> {
                val sec = (now - off) / 1000
                "⚠ Нет связи с сервером тревог уже $sec с. Повторяю каждые 10 с. " +
                    "Статус не меняется, звуковых сообщений об этом нет."
            }
            Status.lastCheckOk > 0 -> "Связь в порядке. Последняя проверка: ${secFmt.format(Date(Status.lastCheckOk))}"
            else -> "Связь ещё не проверялась"
        }
        statusNet.setTextColor(if (off > 0) Color.rgb(191, 54, 12) else Color.GRAY)

        trackText.text = when {
            Status.announcing -> "📢 Идёт объявление…"
            Status.trackCount == 0 -> "Музыка не выбрана"
            !prefs.userWantsMusic -> "⏸ ${Status.trackName ?: ""}  (${Status.trackIndex}/${Status.trackCount})"
            Status.alertActive && !prefs.keepMusicDuringAlert -> "⏸ Музыка ждёт отбоя: ${Status.trackName ?: ""}"
            else -> "▶ ${Status.trackName ?: ""}  (${Status.trackIndex}/${Status.trackCount})"
        }

        val info = listOfNotNull(Status.musicInfo, Status.ttsInfo)
        infoText.text = info.joinToString("\n")
        infoText.visibility = if (info.isEmpty()) View.GONE else View.VISIBLE

        playBtn.text = if (prefs.userWantsMusic) "⏸ Пауза" else "▶ Играть"

        val pm = getSystemService(PowerManager::class.java)
        batteryBtn.text = if (pm.isIgnoringBatteryOptimizations(packageName)) {
            "🔋 Оптимизация батареи отключена ✓"
        } else {
            "🔋 ВАЖНО: отключить оптимизацию батареи"
        }
    }

    // ================= Действия =================

    private fun onPlayPause() {
        if (prefs.userWantsMusic) {
            AlertService.send(this, AlertService.ACTION_PAUSE)
            prefs.userWantsMusic = false
        } else {
            if (prefs.musicFolderUri == null) {
                Toast.makeText(this, "Сначала выберите папку с музыкой", Toast.LENGTH_LONG).show()
                return
            }
            AlertService.send(this, AlertService.ACTION_PLAY)
            prefs.userWantsMusic = true
        }
        refresh()
    }

    private fun pickFolder() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        try {
            startActivityForResult(i, REQ_FOLDER)
        } catch (e: Exception) {
            Toast.makeText(this, "Не удалось открыть выбор папки", Toast.LENGTH_LONG).show()
        }
    }

    private fun pickAudio(req: Int) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("audio/*")
        try {
            startActivityForResult(i, req)
        } catch (e: Exception) {
            Toast.makeText(this, "Не удалось открыть выбор файла", Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
            Toast.makeText(this, "Не удалось сохранить доступ к файлу", Toast.LENGTH_LONG).show()
        }
        when (requestCode) {
            REQ_FOLDER -> {
                prefs.musicFolderUri = uri.toString()
                prefs.musicFolderName = try {
                    DocumentsContract.getTreeDocumentId(uri).substringAfter(':').ifEmpty { "Память телефона" }
                } catch (e: Exception) {
                    uri.lastPathSegment
                }
                prefs.lastTrackUri = null
                prefs.lastPositionMs = 0
                AlertService.send(this, AlertService.ACTION_RELOAD_MUSIC)
                Toast.makeText(this, "Папка применена: ${prefs.musicFolderName}", Toast.LENGTH_LONG).show()
            }
            REQ_START_FILE -> {
                dStartFileUri = uri.toString()
                dStartFileName = displayName(uri)
                dStartUseFile = true
                startFileRadio.isChecked = true
                startSec.changed()
            }
            REQ_END_FILE -> {
                dEndFileUri = uri.toString()
                dEndFileName = displayName(uri)
                dEndUseFile = true
                endFileRadio.isChecked = true
                endSec.changed()
            }
        }
        updateLabels()
    }

    private fun displayName(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val name = c.getString(0)
                    if (!name.isNullOrEmpty()) return name
                }
            }
        } catch (e: Exception) {
            // имя не критично
        }
        return uri.lastPathSegment ?: "файл"
    }

    private fun openBatterySettings() {
        val pm = getSystemService(PowerManager::class.java)
        val intent = if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        } else {
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    // ================= Выбор региона =================

    private fun pickRegion() {
        Toast.makeText(this, "Загружаю список регионов…", Toast.LENGTH_SHORT).show()
        Thread {
            val regions: List<AlertApi.Region>? = try {
                AlertApi.loadRegions()
            } catch (e: Exception) {
                null
            }
            handler.post {
                if (isFinishing) return@post
                if (regions.isNullOrEmpty()) {
                    Toast.makeText(this, "Не удалось загрузить регионы. Проверьте интернет.", Toast.LENGTH_LONG).show()
                } else {
                    showRegionLevel(regions, null)
                }
            }
        }.start()
    }

    private fun showRegionLevel(list: List<AlertApi.Region>, parent: AlertApi.Region?) {
        val names = ArrayList<String>()
        if (parent != null) names.add("✔ Весь регион: ${parent.name}")
        for (r in list) names.add(if (r.children.isNotEmpty()) "${r.name}  ›" else r.name)
        val offset = if (parent != null) 1 else 0
        AlertDialog.Builder(this)
            .setTitle(if (parent == null) "Выберите область" else parent.name)
            .setItems(names.toTypedArray()) { _, which ->
                if (parent != null && which == 0) {
                    saveRegion(parent)
                } else {
                    val r = list[which - offset]
                    if (r.children.isEmpty()) saveRegion(r) else showRegionLevel(r.children, r)
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun saveRegion(r: AlertApi.Region) {
        prefs.regionId = r.id
        prefs.regionName = r.name
        updateLabels()
        Status.alertKnown = false
        Status.checking = true
        AlertService.send(this, AlertService.ACTION_RELOAD_REGION)
        refresh()
        Toast.makeText(this, "Регион изменён: ${r.name}. Проверяю тревогу…", Toast.LENGTH_LONG).show()
    }
}
