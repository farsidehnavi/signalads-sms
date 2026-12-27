package app.signalsms

import android.content.Context

/** Everything the user typed in the settings, kept on the phone (private to this app). */
class Settings(ctx: Context) {
    private val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun str(key: String, def: String) = p.getString(key, def) ?: def
    private fun put(key: String, v: String) = p.edit().putString(key, v).apply()

    var token: String get() = str("token", ""); set(v) = put("token", v.trim())
    var sender: String get() = str("sender", ""); set(v) = put("sender", v.trim())
    var url: String get() = str("url", DEFAULT_SMS_URL); set(v) = put("url", v.trim())
    var headerName: String get() = str("headerName", "Authorization"); set(v) = put("headerName", v.trim())
    var headerPrefix: String get() = str("headerPrefix", "Bearer "); set(v) = put("headerPrefix", v)
    var template: String get() = str("template", TEMPLATES[0]); set(v) = put("template", v)
    // Default 1 = 98... format (recommended by Transmitor API)
    var numberStyle: Int get() = p.getInt("numberStyle", 1); set(v) = p.edit().putInt("numberStyle", v).apply()
    var chunk: Int get() = p.getInt("chunk", 100); set(v) = p.edit().putInt("chunk", v).apply()
    var delayMs: Int get() = p.getInt("delayMs", 300); set(v) = p.edit().putInt("delayMs", v).apply()
    var message: String get() = str("message", ""); set(v) = put("message", v)
    var typedNumbers: String get() = str("typedNumbers", ""); set(v) = put("typedNumbers", v)

    /** 0 = SMS, 1 = Voice, 2 = Social (image/video/text) */
    var channel: Int get() = p.getInt("channel", 0); set(v) = p.edit().putInt("channel", v).apply()

    // Voice: POST /api_v1/audio/{audio_id}/send
    var audioId: String get() = str("audioId", ""); set(v) = put("audioId", v.trim())

    // Social: POST /api_v1/social/send
    var gateway: String get() = str("gateway", ""); set(v) = put("gateway", v.trim())
    var serviceId: String get() = str("serviceId", ""); set(v) = put("serviceId", v.trim())
    var fileId: String get() = str("fileId", ""); set(v) = put("fileId", v.trim())

    /** Recent media IDs: "id|label" lines, newest first. */
    var audioHistory: String get() = str("audioHistory", ""); set(v) = put("audioHistory", v)
    var fileHistory: String get() = str("fileHistory", ""); set(v) = put("fileHistory", v)

    fun rememberAudio(id: String, label: String = "") {
        val clean = id.trim(); if (clean.isEmpty()) return
        val lines = audioHistory.lines().filter { it.isNotBlank() && !it.startsWith("$clean|") && it != clean }
        audioHistory = (listOf(if (label.isBlank()) clean else "$clean|$label") + lines).take(20).joinToString("\n")
    }
    fun rememberFile(id: String, label: String = "") {
        val clean = id.trim(); if (clean.isEmpty()) return
        val lines = fileHistory.lines().filter { it.isNotBlank() && !it.startsWith("$clean|") && it != clean }
        fileHistory = (listOf(if (label.isBlank()) clean else "$clean|$label") + lines).take(20).joinToString("\n")
    }
    fun audioHistoryList(): List<Pair<String, String>> =
        audioHistory.lines().filter { it.isNotBlank() }.map {
            val p = it.split('|', limit = 2); p[0] to p.getOrNull(1).orEmpty()
        }
    fun fileHistoryList(): List<Pair<String, String>> =
        fileHistory.lines().filter { it.isNotBlank() }.map {
            val p = it.split('|', limit = 2); p[0] to p.getOrNull(1).orEmpty()
        }

    fun resetAdvanced() {
        url = DEFAULT_SMS_URL; headerName = "Authorization"; headerPrefix = "Bearer "
        template = TEMPLATES[0]; numberStyle = 1; chunk = 100; delayMs = 300
    }

    fun smsUrl(): String = url.ifBlank { DEFAULT_SMS_URL }
    fun voiceUrl(): String {
        val id = audioId.trim()
        return "$BASE/api_v1/audio/$id/send"
    }
    fun socialUrl(): String = "$BASE/api_v1/social/send"

    companion object {
        const val BASE = "https://transmitor.signalads.com"
        const val DEFAULT_SMS_URL = "$BASE/api_v1/sms/send"

        val CHANNEL_LABELS = listOf("پیامک (SMS)", "پیام صوتی (Voice)", "شبکه اجتماعی (تصویر/ویدیو)")

        /**
         * SMS request body templates matching SimpleSendRequestSchema.
         * Correct field is "numbers" (array of strings).
         */
        val TEMPLATES = listOf(
            "{\n  \"from\": \"{from}\",\n  \"numbers\": {to_json},\n  \"message\": \"{message}\"\n}",
            "{\n  \"from\": \"{from}\",\n  \"numbers\": [\"{to}\"],\n  \"message\": \"{message}\"\n}",
            "{\n  \"from\": \"{from}\",\n  \"to\": {to_json},\n  \"message\": \"{message}\"\n}"
        )
    }
}
