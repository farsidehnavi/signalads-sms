package app.signalsms

import android.content.Context

/** Everything the user typed in the settings, kept on the phone (private to this app). */
class Settings(ctx: Context) {
    private val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun str(key: String, def: String) = p.getString(key, def) ?: def
    private fun put(key: String, v: String) = p.edit().putString(key, v).apply()

    var token: String get() = str("token", ""); set(v) = put("token", v.trim())
    var sender: String get() = str("sender", ""); set(v) = put("sender", v.trim())
    var url: String get() = str("url", DEFAULT_URL); set(v) = put("url", v.trim())
    var headerName: String get() = str("headerName", "Authorization"); set(v) = put("headerName", v.trim())
    var headerPrefix: String get() = str("headerPrefix", "Bearer "); set(v) = put("headerPrefix", v)
    var template: String get() = str("template", TEMPLATES[0]); set(v) = put("template", v)
    // Default 1 = 98... format (recommended by Transmitor API)
    var numberStyle: Int get() = p.getInt("numberStyle", 1); set(v) = p.edit().putInt("numberStyle", v).apply()
    // Default chunk 100 – Transmitor accepts many numbers per request
    var chunk: Int get() = p.getInt("chunk", 100); set(v) = p.edit().putInt("chunk", v).apply()
    var delayMs: Int get() = p.getInt("delayMs", 300); set(v) = p.edit().putInt("delayMs", v).apply()
    var message: String get() = str("message", ""); set(v) = put("message", v)
    var typedNumbers: String get() = str("typedNumbers", ""); set(v) = put("typedNumbers", v)

    fun resetAdvanced() {
        url = DEFAULT_URL; headerName = "Authorization"; headerPrefix = "Bearer "
        template = TEMPLATES[0]; numberStyle = 1; chunk = 100; delayMs = 300
    }

    companion object {
        const val DEFAULT_URL = "https://transmitor.signalads.com/api_v1/sms/send"

        /**
         * Request body templates matching the Transmitor API (SimpleSendRequestSchema).
         * Correct field is "numbers" (array of strings), not "to".
         */
        val TEMPLATES = listOf(
            // Correct Transmitor bulk format
            "{\n  \"from\": \"{from}\",\n  \"numbers\": {to_json},\n  \"message\": \"{message}\"\n}",
            // Single recipient still sent as a one-element numbers array
            "{\n  \"from\": \"{from}\",\n  \"numbers\": [\"{to}\"],\n  \"message\": \"{message}\"\n}",
            // Legacy template kept for older panels
            "{\n  \"from\": \"{from}\",\n  \"to\": {to_json},\n  \"message\": \"{message}\"\n}"
        )
    }
}
