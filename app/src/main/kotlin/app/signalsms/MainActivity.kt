package app.signalsms

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayInputStream
import java.io.File
import java.text.NumberFormat
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var s: Settings
    private val ui = Handler(Looper.getMainLooper())
    private val nf = NumberFormat.getIntegerInstance(Locale("fa", "IR"))
    private fun fa(n: Int): String = nf.format(n)

    // numbers (+ optional names) from files / clipboard; typed ones live in the text box
    private val imported = LinkedHashMap<String, String>() // number -> name
    private var importedInvalid = 0
    private var importedDuplicates = 0

    private lateinit var tokenEdit: EditText
    private lateinit var senderEdit: EditText
    private lateinit var channelSpinner: Spinner
    private lateinit var voiceBox: LinearLayout
    private lateinit var socialBox: LinearLayout
    private lateinit var audioIdEdit: EditText
    private lateinit var gatewayEdit: EditText
    private lateinit var serviceIdEdit: EditText
    private lateinit var fileIdEdit: EditText
    private lateinit var advBox: LinearLayout
    private lateinit var advToggle: TextView
    private lateinit var presetSpinner: Spinner
    private lateinit var templateEdit: EditText
    private lateinit var styleSpinner: Spinner
    private lateinit var numbersSummary: TextView
    private lateinit var numbersHint: TextView
    private lateinit var messageEdit: EditText
    private lateinit var messageInfo: TextView
    private lateinit var btnSend: Button
    private lateinit var btnStop: Button
    private lateinit var progressBox: LinearLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var progressText: TextView
    private lateinit var noteText: TextView

    private fun <T : View> v(id: Int): T = findViewById(id)

    private fun EditText.onChange(block: (String) -> Unit) {
        addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(e: Editable?) = block(e?.toString() ?: "")
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        s = Settings(this)

        tokenEdit = v(R.id.tokenEdit); senderEdit = v(R.id.senderEdit)
        channelSpinner = v(R.id.channelSpinner)
        voiceBox = v(R.id.voiceBox); socialBox = v(R.id.socialBox)
        audioIdEdit = v(R.id.audioIdEdit)
        gatewayEdit = v(R.id.gatewayEdit); serviceIdEdit = v(R.id.serviceIdEdit); fileIdEdit = v(R.id.fileIdEdit)
        advBox = v(R.id.advBox); advToggle = v(R.id.advToggle)
        presetSpinner = v(R.id.presetSpinner); templateEdit = v(R.id.templateEdit); styleSpinner = v(R.id.styleSpinner)
numbersSummary = v(R.id.numbersSummary); numbersHint = v(R.id.numbersHint)
        messageEdit = v(R.id.messageEdit); messageInfo = v(R.id.messageInfo)
        btnSend = v(R.id.btnSend); btnStop = v(R.id.btnStop)
        progressBox = v(R.id.progressBox); progressBar = v(R.id.progressBar)
        progressText = v(R.id.progressText); noteText = v(R.id.noteText)

        setupSettings()
        loadNumbers()
        setupNumbers()
        setupMessage()
        setupSending()

        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        refreshNumbers()
        refreshMessageInfo()
    }

    // ------------------------------------------------------------------ settings
    private fun setupSettings() {
        tokenEdit.setText(s.token)
        senderEdit.setText(s.sender)
        audioIdEdit.setText(s.audioId)
        gatewayEdit.setText(s.gateway)
        serviceIdEdit.setText(s.serviceId)
        fileIdEdit.setText(s.fileId)

        channelSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, Settings.CHANNEL_LABELS)
        channelSpinner.setSelection(s.channel.coerceIn(0, 2), false)
        channelSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                s.channel = pos
                applyChannelUi()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        applyChannelUi()

        v<EditText>(R.id.urlEdit).setText(s.url)
        v<EditText>(R.id.headerNameEdit).setText(s.headerName)
        v<EditText>(R.id.headerPrefixEdit).setText(s.headerPrefix)
        templateEdit.setText(s.template)
        v<EditText>(R.id.chunkEdit).setText(s.chunk.toString())
        v<EditText>(R.id.delayEdit).setText(s.delayMs.toString())

        tokenEdit.onChange { s.token = it }
        senderEdit.onChange { s.sender = it }
        audioIdEdit.onChange { s.audioId = it }
        v<Button>(R.id.btnAudioHistory).setOnClickListener { pickFromHistory(true) }
        v<Button>(R.id.btnFileHistory).setOnClickListener { pickFromHistory(false) }
        gatewayEdit.onChange { s.gateway = it }
        serviceIdEdit.onChange { s.serviceId = it }
        fileIdEdit.onChange { s.fileId = it }
        v<EditText>(R.id.urlEdit).onChange { s.url = it }
        v<EditText>(R.id.headerNameEdit).onChange { s.headerName = it }
        v<EditText>(R.id.headerPrefixEdit).onChange { s.headerPrefix = it }
        templateEdit.onChange { s.template = it }
        v<EditText>(R.id.chunkEdit).onChange { s.chunk = it.toIntOrNull()?.coerceIn(1, 500) ?: 1 }
        v<EditText>(R.id.delayEdit).onChange { s.delayMs = it.toIntOrNull()?.coerceIn(0, 60000) ?: 300 }

        v<CheckBox>(R.id.tokenShow).setOnCheckedChangeListener { _, shown ->
            val sel = tokenEdit.selectionStart
            tokenEdit.inputType = InputType.TYPE_CLASS_TEXT or
                if (shown) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
            tokenEdit.setSelection(sel.coerceAtLeast(0).coerceAtMost(tokenEdit.text.length))
        }

        advToggle.setOnClickListener {
            val open = advBox.visibility != View.VISIBLE
            advBox.visibility = if (open) View.VISIBLE else View.GONE
            advToggle.text = if (open) "تنظیمات پیشرفته ▲" else "تنظیمات پیشرفته ▼"
        }

        val presets = listOf(
            "قالب ۱: numbers (توصیه‌شده – Transmitor)",
            "قالب ۲: یک گیرنده در numbers",
            "قالب ۳: قدیمی (to)",
            "سفارشی"
        )
        presetSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, presets)
        presetSpinner.setSelection(Settings.TEMPLATES.indexOf(s.template).let { if (it < 0) 3 else it }, false)
        presetSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (pos < Settings.TEMPLATES.size && templateEdit.text.toString() != Settings.TEMPLATES[pos]) templateEdit.setText(Settings.TEMPLATES[pos])
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        val styles = listOf("09121234567", "989121234567", "+989121234567", "9121234567")
        styleSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, styles)
        styleSpinner.setSelection(s.numberStyle.coerceIn(0, 3), false)
        styleSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, view: View?, pos: Int, id: Long) { s.numberStyle = pos }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        v<Button>(R.id.btnResetAdv).setOnClickListener {
            s.resetAdvanced()
            v<EditText>(R.id.urlEdit).setText(s.url)
            v<EditText>(R.id.headerNameEdit).setText(s.headerName)
            v<EditText>(R.id.headerPrefixEdit).setText(s.headerPrefix)
            templateEdit.setText(s.template)
            presetSpinner.setSelection(0, false)
            styleSpinner.setSelection(1, false)  // 98... format
            v<EditText>(R.id.chunkEdit).setText("100")
            v<EditText>(R.id.delayEdit).setText("300")
        }
    }

    // ------------------------------------------------------------------ numbers
    private val numbersFile get() = File(filesDir, "numbers.txt")

    private fun loadNumbers() {
        if (numbersFile.exists()) {
            for (line in numbersFile.readLines()) {
                val p = line.split(',', limit = 2)
                val n = p[0].trim()
                if (n.isNotEmpty()) imported[n] = p.getOrNull(1)?.trim().orEmpty()
            }
        }
    }

    private fun saveNumbers() {
        numbersFile.writeText(imported.entries.joinToString("\n") { (n, name) -> if (name.isBlank()) n else "$n,$name" })
    }

    override fun onStop() {
        saveNumbers()
        s.message = messageEdit.text.toString()
        super.onStop()
    }

    private fun setupNumbers() {
        v<Button>(R.id.btnFile).setOnClickListener {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                    "text/plain", "text/csv", "text/comma-separated-values", "application/csv",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/octet-stream"))
            }
            startActivityForResult(i, PICK_FILE)
        }
        v<Button>(R.id.btnPaste).setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            if (text.isBlank()) toast("کلیپ‌بورد خالی است") else addToImported(text, "کلیپ‌بورد")
        }
        v<Button>(R.id.btnClear).setOnClickListener {
            AlertDialog.Builder(this).setMessage("همه‌ی شماره‌ها پاک شوند؟")
                .setPositiveButton("پاک کن") { _, _ ->
                    imported.clear(); importedInvalid = 0; importedDuplicates = 0
                    saveNumbers(); refreshNumbers()
                }.setNegativeButton("انصراف", null).show()
        }
        v<Button>(R.id.btnExport).setOnClickListener { exportContactsCsv() }
        v<Button>(R.id.btnBackup).setOnClickListener { exportFullBackup() }
        v<Button>(R.id.btnRestore).setOnClickListener { pickRestoreFile() }
        v<Button>(R.id.btnHelpNumbers).setOnClickListener { showHelp(HELP_NUMBERS) }
        v<Button>(R.id.btnHelpMessage).setOnClickListener { showHelp(HELP_NAM) }
        v<Button>(R.id.btnHelpVoice).setOnClickListener { showHelp(HELP_VOICE) }
        v<Button>(R.id.btnHelpSocial).setOnClickListener { showHelp(HELP_SOCIAL) }
    }


    private fun addToImported(text: String, source: String) {
        val already = LinkedHashMap(imported)
        val (valid, invalid, dups) = Contacts.parseLines(text, already)
        Contacts.merge(imported, valid)
        importedInvalid += invalid.size
        importedDuplicates += dups
        refreshNumbers()
        val named = valid.count { it.name.isNotBlank() }
        val msg = "${fa(valid.size)} شماره از $source اضافه شد" +
            (if (named > 0) " (${fa(named)} با نام)" else "")
        toast(msg)
    }

    @Deprecated("Deprecated in Java")
        override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (resultCode != RESULT_OK || data?.data == null) {
            @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
            return
        }
        val uri = data.data!!
        if (requestCode == PICK_RESTORE) {
            Thread {
                try {
                    val bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                    val body = bytes.toString(Charsets.UTF_8).removePrefix("﻿")
                    runOnUiThread { applyBackup(body) }
                } catch (e: Exception) {
                    runOnUiThread { alert("خواندن پشتیبان ناموفق بود: ${e.message}") }
                }
            }.start()
            return
        }
        if (requestCode != PICK_FILE) {
            @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
            return
        }
        Thread {
            try {
                val bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                val name = contentResolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
                } ?: "فایل"
                val isZip = bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
                val isOldXls = bytes.size > 4 && bytes[0] == 0xD0.toByte() && bytes[1] == 0xCF.toByte()
                when {
                    isOldXls -> runOnUiThread { alert("فایل .xls قدیمی پشتیبانی نمی‌شود. آن را در اکسل با «Save As» به .xlsx یا .csv تبدیل کنید.") }
                    else -> {
                        val text = if (isZip) Xlsx.toContactText(ByteArrayInputStream(bytes))
                                   else bytes.toString(Charsets.UTF_8).removePrefix("﻿")
                        runOnUiThread { addToImported(text, name) }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { alert("خواندن فایل ناموفق بود: ${e.message}") }
            }
        }.start()
    }

    /** Every valid number: imported ones first, then the typed ones, without repeats. */
    private fun allNumbers(): List<String> = allContacts().map { it.number }

    /** Contacts with names from import + typed numbers (empty name). */
    private fun allContacts(): List<Contact> =
        imported.entries.map { Contact(it.key, it.value) }

    private fun refreshNumbers() {
        val contacts = allContacts()
        val total = contacts.size
        val named = contacts.count { it.name.isNotBlank() }
        numbersSummary.text = "${fa(total)} مخاطب" +
            (if (named > 0) " — ${fa(named)} با نام" else "") +
            (if (importedInvalid > 0) " — ${fa(importedInvalid)} نامعتبر" else "") +
            (if (importedDuplicates > 0) " — ${fa(importedDuplicates)} تکراری حذف شد" else "")
        numbersHint.text = when {
            total == 0 -> "فایل اکسل با ستون شماره و نام را وارد کنید"
            named > 0 -> "در متن پیام بنویسید NAM تا با نام هر نفر جایگزین شود"
            else -> "می‌توانید در اکسل ستون نام هم بگذارید و از NAM در متن استفاده کنید"
        }
    }

    // ------------------------------------------------------------------ message
    private fun setupMessage() {
        messageEdit.setText(s.message)
        messageEdit.onChange { refreshMessageInfo() }
    }

    private fun refreshMessageInfo() {
        val text = messageEdit.text.toString()
        val info = Sms.info(text)
        val base = if (info.chars == 0) "" else
            "${fa(info.chars)} کاراکتر — ${fa(info.parts)} پیامک" + (if (info.unicode) " (متن فارسی: هر پیامک ۷۰ کاراکتر)" else "")
        val namTip = if (MessagePersonalize.needsPersonalization(text))
            (if (base.isEmpty()) "" else "\n") + "NAM با نام هر گیرنده جایگزین می‌شود (ارسال تکی)"
        else ""
        val suffixWarn = if (text.isNotBlank() && !hasUnsubscribeSuffix(text) && s.channel == 0)
            (if (base.isEmpty() && namTip.isEmpty()) "" else "\n") + "⚠ پیام باید با «لغو 11» تمام شود"
        else ""
        messageInfo.text = base + namTip + suffixWarn
        messageInfo.setTextColor(
            when {
                suffixWarn.isNotEmpty() -> Color.parseColor("#B3261E")
                namTip.isNotEmpty() -> Color.parseColor("#0F6B63")
                else -> Color.parseColor("#5C5C5C")
            }
        )
    }

    // ------------------------------------------------------------------ sending
    private fun setupSending() {
        btnSend.setOnClickListener { confirmAndSend() }
        btnStop.setOnClickListener { SendState.stopRequested = true }
        v<Button>(R.id.btnTest).setOnClickListener { testSend() }
        v<Button>(R.id.btnReport).setOnClickListener { saveReport() }
    }

    /** True when message ends with the required unsubscribe text (لغو 11 / لغو ۱۱). */
    private fun hasUnsubscribeSuffix(msg: String): Boolean {
        val t = Digits.ascii(msg.trimEnd())
        return t.endsWith("لغو 11") || t.endsWith("لغو11")
    }

    private fun applyChannelUi() {
        val ch = s.channel
        voiceBox.visibility = if (ch == 1) View.VISIBLE else View.GONE
        socialBox.visibility = if (ch == 2) View.VISIBLE else View.GONE
        // SMS-only advanced template section still available for all, but message rules differ
        messageEdit.isEnabled = ch != 1
        if (ch == 1) messageInfo.text = "پیام صوتی از audio_id از پیش آپلود‌شده پخش می‌شود؛ متن لازم نیست."
        else refreshMessageInfo()
    }

    private fun problem(): String? {
        if (s.token.isBlank()) return "توکن پنل را در بخش «تنظیمات پنل» وارد کنید."
        when (s.channel) {
            1 -> { // Voice
                if (s.audioId.isBlank()) return "شناسه فایل صوتی (audio_id) را وارد کنید."
                if (s.audioId.toIntOrNull() == null) return "audio_id باید عدد باشد."
            }
            2 -> { // Social
                if (s.gateway.isBlank()) return "Gateway را وارد کنید (مثلاً bale یا rubika)."
                if (s.serviceId.toIntOrNull() == null) return "Service ID باید عدد معتبر باشد."
                val hasMsg = messageEdit.text.toString().isNotBlank()
                val hasFile = s.fileId.trim().isNotEmpty()
                if (!hasMsg && !hasFile) return "برای شبکه اجتماعی یا متن پیام یا File ID لازم است."
                if (hasFile && s.fileId.toIntOrNull() == null) return "File ID باید عدد باشد."
            }
            else -> { // SMS
                if (s.url.isBlank()) return "آدرس سرویس خالی است."
                if (messageEdit.text.isBlank()) return "متن پیام را بنویسید."
                if (!hasUnsubscribeSuffix(messageEdit.text.toString()))
                    return "متن پیام باید با «لغو 11» تمام شود (الزام پنل سیگنال)."
            }
        }
        return null
    }

    private fun confirmAndSend() {
        problem()?.let { alert(it); return }
        val contacts = allContacts()
        if (contacts.isEmpty()) { alert("هیچ شماره‌ی معتبری وارد نشده است."); return }
        val msg = messageEdit.text.toString().trim()
        val personalize = s.channel == 0 && MessagePersonalize.needsPersonalization(msg)
        val parts = Sms.info(msg).parts
        val warn = if (s.sender.isBlank()) "\n\nتوجه: شماره‌ی فرستنده خالی است." else ""
        val mode = if (personalize)
            "هر پیام با نام شخصی‌سازی می‌شود (NAM) و جداگانه ارسال می‌گردد."
        else
            "همه شماره‌ها در یک درخواست ارسال می‌شوند."
        val body = "پیام برای ${fa(contacts.size)} شماره ارسال شود؟\n$mode\nهر پیام حدود ${fa(parts)} صفحه است.$warn"
        AlertDialog.Builder(this)
            .setTitle("ارسال")
            .setMessage(body)
            .setPositiveButton("ارسال") { _, _ ->
                if (s.channel == 1) s.rememberAudio(s.audioId)
                if (s.channel == 2 && s.fileId.isNotBlank()) s.rememberFile(s.fileId)
                SendState.begin(
                    contacts.map { it.number },
                    contacts.map { it.name },
                    msg,
                    s.channel,
                    personalize
                )
                val i = Intent(this, SendService::class.java)
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
                render()
            }
            .setNegativeButton("انصراف", null).show()
    }

    private fun testSend() {
        problem()?.let { alert(it); return }
        val input = EditText(this).apply {
            hint = "شماره‌ی موبایل، مثلاً 09121234567"
            inputType = InputType.TYPE_CLASS_PHONE
            textDirection = View.TEXT_DIRECTION_LTR
            setText(allNumbers().firstOrNull() ?: "")
            setPadding(48, 32, 48, 32)
        }
        AlertDialog.Builder(this)
            .setTitle("ارسال آزمایشی")
            .setMessage("پیام فقط به همین یک شماره فرستاده می‌شود. جواب خام سرویس هم نشان داده می‌شود.")
            .setView(input)
            .setPositiveButton("ارسال") { _, _ ->
                val n = Phones.normalize(input.text.toString())
                if (n == null) { alert("شماره‌ی واردشده معتبر نیست."); return@setPositiveButton }
                val msg = messageEdit.text.toString().trim()
                toast("در حال ارسال...")
                Thread {
                    val formatted = listOf(Phones.format(n, s.numberStyle))
                    val (url, json) = when (s.channel) {
                        1 -> s.voiceUrl() to Body.buildVoice(formatted)
                        2 -> {
                            val sid = s.serviceId.toIntOrNull() ?: 0
                            val fid = s.fileId.trim().toIntOrNull()
                            s.socialUrl() to Body.buildSocial(s.gateway, sid, formatted, msg.ifBlank { null }, fid)
                        }
                        else -> s.smsUrl() to Body.build(s.template, s.sender, formatted, msg)
                    }
                    val r = Net.post(url, s.headerName, s.headerPrefix + s.token, json)
                    val kind = Reply.classify(r.code, r.body)
                    val verdict = when {
                        r.code == 0 -> "پاسخی نیامد: ${r.error}"
                        kind == Kind.OK -> "درخواست پذیرفته شد (کد ${r.code})."
                        kind == Kind.AUTH -> "توکن نامعتبر است یا دسترسی ندارد (کد ${r.code})."
                        kind == Kind.CREDIT -> "اعتبار کافی نیست (کد ${r.code})."
                        else -> "ناموفق (کد ${r.code})."
                    }
                    runOnUiThread { alert("$verdict\n\nپاسخ سرویس:\n${r.body.ifBlank { "(خالی)" }}\n\nدرخواست ارسال‌شده:\n$json") }
                }.start()
            }
            .setNegativeButton("انصراف", null).show()
    }

    private val poll = object : Runnable {
        override fun run() { render(); ui.postDelayed(this, 500) }
    }

    override fun onResume() { super.onResume(); ui.post(poll) }
    override fun onPause() { ui.removeCallbacks(poll); super.onPause() }

    private fun render() {
        val st = SendState
        btnSend.visibility = if (st.running) View.GONE else View.VISIBLE
        btnStop.visibility = if (st.running) View.VISIBLE else View.GONE
        progressBox.visibility = if (st.total > 0) View.VISIBLE else View.GONE
        if (st.total == 0) return
        progressBar.progress = (st.done.toLong() * 1000 / st.total).toInt()
        progressText.text = "${fa(st.done)} از ${fa(st.total)} — موفق ${fa(st.ok)}، ناموفق ${fa(st.failed)}"
        val (text, color) = when {
            st.fatal.isNotEmpty() -> "متوقف شد: ${st.fatal}" to "#B3261E"
            st.finished && st.stopRequested -> "ارسال متوقف شد. ${fa(st.total - st.done)} شماره ارسال نشده ماند." to "#8A5A00"
            st.finished && st.failed > 0 -> "ارسال تمام شد، اما ${fa(st.failed)} شماره ناموفق بود. آخرین خطا: ${st.note}" to "#B3261E"
            st.finished -> "ارسال با موفقیت تمام شد." to "#1B7A3D"
            else -> st.note to "#5D6B79"
        }
        noteText.text = text
        noteText.setTextColor(Color.parseColor(color))
    }

    private fun saveReport() {
        val st = SendState
        if (st.total == 0) { toast("گزارشی وجود ندارد"); return }
        val sb = StringBuilder("\uFEFFnumber,status,detail\r\n")
        for (n in st.numbers) {
            val status = when {
                st.okSet.contains(n) -> "sent"
                st.failures.containsKey(n) -> "failed"
                else -> "not_sent"
            }
            val detail = (st.failures[n] ?: "").replace("\"", "\"\"")
            sb.append(n).append(',').append(status).append(",\"").append(detail).append("\"\r\n")
        }
        val name = "sms-report-${System.currentTimeMillis() / 1000}.csv"
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/SignalSMS")
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw RuntimeException("cannot create file")
                contentResolver.openOutputStream(uri)!!.use { it.write(sb.toString().toByteArray(Charsets.UTF_8)) }
                toast("ذخیره شد: Downloads/SignalSMS/$name")
            } else {
                val f = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), name)
                f.writeText(sb.toString())
                toast("ذخیره شد: ${f.absolutePath}")
            }
        } catch (e: Exception) {
            alert("ذخیره‌ی گزارش ناموفق بود: ${e.message}")
        }
    }


    // --- Local backup & media history (phone storage) ---

    private fun exportContactsCsv() {
        val contacts = allContacts()
        if (contacts.isEmpty()) { toast("شماره‌ای برای خروجی نیست"); return }
        val sb = StringBuilder()
        sb.append("phone,name\n")
        for (c in contacts) {
            val name = c.name.replace("\"", "\"\"")
            sb.append(c.number).append(",").append(if (name.any { it == ',' || it == '"' }) "\"$name\"" else name).append("\n")
        }
        val name = "signalads_numbers_${System.currentTimeMillis()}.csv"
        writeToDownloads(name, "text/csv", sb.toString().toByteArray(Charsets.UTF_8))
    }

    private fun exportFullBackup() {
        val contacts = allContacts()
        val sb = StringBuilder()
        sb.append("# signalads-sms backup\n")
        sb.append("message=").append(messageEdit.text.toString().replace("\n", "\\n")).append("\n")
        sb.append("sender=").append(s.sender).append("\n")
        sb.append("audioId=").append(s.audioId).append("\n")
        sb.append("fileId=").append(s.fileId).append("\n")
        sb.append("gateway=").append(s.gateway).append("\n")
        sb.append("serviceId=").append(s.serviceId).append("\n")
        sb.append("channel=").append(s.channel).append("\n")
        sb.append("# numbers\n")
        for (c in contacts) {
            if (c.name.isBlank()) sb.append(c.number).append("\n")
            else sb.append(c.number).append(",").append(c.name).append("\n")
        }
        val name = "signalads_backup_${System.currentTimeMillis()}.txt"
        writeToDownloads(name, "text/plain", sb.toString().toByteArray(Charsets.UTF_8))
    }

    private fun writeToDownloads(fileName: String, mime: String, bytes: ByteArray) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/SignalSMS")
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw RuntimeException("cannot create file")
                contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
                toast("ذخیره شد: Downloads/SignalSMS/$fileName")
            } else {
                val f = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir, fileName)
                f.writeBytes(bytes)
                toast("ذخیره شد: ${f.absolutePath}")
            }
        } catch (e: Exception) {
            alert("خطا در ذخیره: ${e.message}")
        }
    }


    private fun pickRestoreFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/*", "text/csv", "text/plain"))
        }
        @Suppress("DEPRECATION")
        startActivityForResult(i, PICK_RESTORE)
    }

    private fun applyBackup(raw: String) {
        var msg: String? = null
        val numberLines = StringBuilder()
        for (line in raw.lines()) {
            when {
                line.startsWith("message=") -> msg = line.removePrefix("message=").replace("\\n", "\n")
                line.startsWith("sender=") -> {
                    s.sender = line.removePrefix("sender=")
                    senderEdit.setText(s.sender)
                }
                line.startsWith("audioId=") -> {
                    s.audioId = line.removePrefix("audioId=")
                    audioIdEdit.setText(s.audioId)
                }
                line.startsWith("fileId=") -> {
                    s.fileId = line.removePrefix("fileId=")
                    fileIdEdit.setText(s.fileId)
                }
                line.startsWith("gateway=") -> {
                    s.gateway = line.removePrefix("gateway=")
                    gatewayEdit.setText(s.gateway)
                }
                line.startsWith("serviceId=") -> {
                    s.serviceId = line.removePrefix("serviceId=")
                    serviceIdEdit.setText(s.serviceId)
                }
                line.startsWith("channel=") -> {
                    s.channel = line.removePrefix("channel=").toIntOrNull() ?: 0
                    channelSpinner.setSelection(s.channel.coerceIn(0, 2))
                }
                line.startsWith("#") || line.isBlank() -> {}
                line.startsWith("phone", ignoreCase = true) -> {}
                else -> numberLines.appendLine(line)
            }
        }
        if (msg != null) {
            messageEdit.setText(msg)
            s.message = msg
        }
        if (numberLines.isNotEmpty()) {
            imported.clear(); importedInvalid = 0; importedDuplicates = 0
            addToImported(numberLines.toString(), "پشتیبان")
        }
        saveNumbers()
        refreshNumbers()
        toast("بازیابی انجام شد")
    }

    private fun pickFromHistory(audio: Boolean) {
        val items = if (audio) s.audioHistoryList() else s.fileHistoryList()
        if (items.isEmpty()) {
            toast(if (audio) "هنوز شناسه صوتی ذخیره نشده" else "هنوز شناسه فایل ذخیره نشده")
            return
        }
        val labels = items.map { (id, label) -> if (label.isBlank()) id else "$label ($id)" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(if (audio) "شناسه صوتی قبلی" else "شناسه فایل قبلی")
            .setItems(labels) { _, which ->
                val id = items[which].first
                if (audio) {
                    s.audioId = id
                    audioIdEdit.setText(id)
                } else {
                    s.fileId = id
                    fileIdEdit.setText(id)
                }
            }
            .setNegativeButton("بستن", null)
            .show()
    }


    private fun showHelp(kind: Int) {
        val (title, body) = when (kind) {
            HELP_NUMBERS -> "راهنمای لیست مخاطبین" to """
فقط از فایل اکسل یا CSV استفاده کنید (تایپ دستی شماره حذف شده).

فرمت فایل:
• ستون اول: شماره موبایل (مثلاً 09121234567)
• ستون دوم: نام (اختیاری)

مثال:
phone,name
09121234567,علی
09129876543,مریم

دکمه «وارد کردن از فایل» را بزنید و فایل را انتخاب کنید.
چسباندن از کلیپ‌بورد هم با همان فرمت (هر خط: شماره یا شماره,نام) کار می‌کند.
""".trimIndent()
            HELP_NAM -> "راهنمای نام شخصی (NAM)" to """
اگر در اکسل برای هر شماره یک نام گذاشته‌اید، در متن پیام بنویسید:

NAM

اپلیکیشن هنگام ارسال، به‌جای NAM نام همان نفر را می‌گذارد.

مثال متن:
سلام NAM عزیز، سفارش شما ثبت شد. لغو 11

برای علی می‌شود:
سلام علی عزیز، سفارش شما ثبت شد. لغو 11

نکته‌ها:
• اگر نامی در اکسل نباشد، NAM خالی می‌شود.
• وقتی NAM در متن باشد، هر پیام جداگانه ارسال می‌شود (نه یک درخواست گروهی).
• بدون NAM همچنان همه شماره‌ها در یک درخواست ارسال می‌شوند.
• برای پیامک تبلیغاتی، پایان متن باید «لغو 11» باشد.
""".trimIndent()
            HELP_VOICE -> "راهنمای پیام صوتی (audio_id)" to """
فایل صوتی را نمی‌توان از داخل این اپ آپلود کرد.

روش کار سیگنال:
1) وارد پنل وب سیگنال شوید
2) فایل صوتی (MP3 / WAV / M4A، حداکثر حدود ۶۰ ثانیه) را آپلود و تأیید کنید
3) شناسه audio_id را از پنل کپی کنید
4) همان عدد را در این کادر بچسبانید

این اپ فقط audio_id را به سرور می‌فرستد؛ خود فایل روی سرور سیگنال است.

دکمه «شناسه‌های صوتی قبلی» شناسه‌هایی که قبلاً در این گوشی استفاده کرده‌اید را نشان می‌دهد.
""".trimIndent()
            HELP_SOCIAL -> "راهنمای تصویر/ویدیو و شبکه اجتماعی" to """
برای ارسال در پیام‌رسان‌ها (مثل بله، روبیکا، تلگرام):

• Gateway: نام پلتفرم (مثلاً bale / rubika / telegram) — مقدار دقیق را از پنل بگیرید
• Service ID: شناسه سرویس/اکانت شما در پنل
• File ID: شناسه فایل تصویر یا ویدیو که قبلاً در پنل آپلود شده

مثل صوت، فایل باید اول در پنل وب سیگنال آپلود شود؛ این اپ فقط شناسه‌ها را می‌فرستد.

اگر فقط متن می‌خواهید، File ID را خالی بگذارید و متن را در بخش پیام بنویسید.
""".trimIndent()
            else -> "راهنما" to ""
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(body)
            .setPositiveButton("باشه", null)
            .show()
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun alert(t: String) {
        AlertDialog.Builder(this).setMessage(t).setPositiveButton("باشه", null).show()
    }

    companion object {
        private const val PICK_FILE = 41
        private const val PICK_RESTORE = 42
        private const val HELP_NUMBERS = 1
        private const val HELP_NAM = 2
        private const val HELP_VOICE = 3
        private const val HELP_SOCIAL = 4
    }
}
