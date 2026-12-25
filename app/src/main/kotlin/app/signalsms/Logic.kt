package app.signalsms

import java.io.InputStream
import java.util.zip.ZipInputStream

/** Pure logic (no Android classes) so it can be tested on a normal JVM. */

object Digits {
    /** Persian and Arabic-Indic digits to ASCII. */
    fun ascii(s: String): String = buildString(s.length) {
        for (c in s) append(
            when (c) {
                in '\u06F0'..'\u06F9' -> '0' + (c - '\u06F0')
                in '\u0660'..'\u0669' -> '0' + (c - '\u0660')
                else -> c
            }
        )
    }
}

data class Parsed(val valid: List<String>, val invalid: List<String>, val duplicates: Int)

object Phones {
    private val FIELD = Regex("[\\r\\n,;|\\t\u060C\u061B]+")
    private val SPACE = Regex("\\s+")

    /** Any common way of writing an Iranian mobile number -> 09xxxxxxxxx, or null when it is not one. */
    fun normalize(token: String): String? {
        var t = Digits.ascii(token).filter { it.isDigit() }
        t = when {
            t.startsWith("0098") -> t.substring(4)
            t.startsWith("98") && t.length == 12 -> t.substring(2)
            t.startsWith("0") && t.length == 11 -> t.substring(1)
            else -> t
        }
        return if (t.length == 10 && t[0] == '9') "0$t" else null
    }

    /**
     * Fields are separated by new lines, commas, semicolons or |. A field that is one number is accepted even
     * when written with spaces or dashes ("0912 123 4567"); otherwise it is split on spaces.
     */
    fun parse(text: String, already: Collection<String> = emptyList()): Parsed {
        val seen = LinkedHashSet<String>(already)
        val before = seen.size
        val valid = ArrayList<String>()
        val invalid = ArrayList<String>()
        var dup = 0
        fun take(n: String) { if (seen.add(n)) valid.add(n) else dup++ }
        for (field in FIELD.split(text)) {
            val f = field.trim()
            if (f.isEmpty()) continue
            val whole = normalize(f)
            if (whole != null) { take(whole); continue }
            for (token in SPACE.split(f)) {
                val n = normalize(token)
                if (n != null) take(n) else if (token.isNotEmpty()) invalid.add(token)
            }
        }
        check(seen.size - before == valid.size)
        return Parsed(valid, invalid, dup)
    }

    /** style: 0 = 0912..., 1 = 98912..., 2 = +98912..., 3 = 912... */
    fun format(n09: String, style: Int): String = when (style) {
        1 -> "98" + n09.substring(1)
        2 -> "+98" + n09.substring(1)
        3 -> n09.substring(1)
        else -> n09
    }
}

object Body {
    private val PLACEHOLDER = Regex("\\{(to_json|to_csv|to|from|message)\\}")

    fun esc(s: String): String = buildString(s.length + 8) {
        for (c in s) when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
    }

    /** One pass over the template, so text inside the message is never treated as a placeholder. */
    fun build(template: String, from: String, to: List<String>, message: String): String =
        PLACEHOLDER.replace(template) { m ->
            when (m.groupValues[1]) {
                "to_json" -> to.joinToString(",", "[", "]") { "\"" + esc(it) + "\"" }
                "to_csv" -> esc(to.joinToString(","))
                "to" -> esc(to.firstOrNull() ?: "")
                "from" -> esc(from)
                else -> esc(message)
            }
        }

    /** Voice: POST /api_v1/audio/{audio_id}/send — AudioSendRequestSchema */
    fun buildVoice(receptors: List<String>): String {
        val arr = receptors.joinToString(",", "[", "]") { "\"" + esc(it) + "\"" }
        return "{\n  \"receptors\": $arr\n}"
    }

    /**
     * Social: POST /api_v1/social/send — SocialMediaSendRequestSchema
     * At least one of message or file_id is required by the panel.
     */
    fun buildSocial(
        gateway: String,
        serviceId: Int,
        recipients: List<String>,
        message: String?,
        fileId: Int?
    ): String = buildString {
        append("{\n")
        append("  \"gateway\": \"").append(esc(gateway)).append("\",\n")
        append("  \"service_id\": ").append(serviceId).append(",\n")
        append("  \"recipients\": ")
        append(recipients.joinToString(",", "[", "]") { "\"" + esc(it) + "\"" })
        if (!message.isNullOrBlank()) {
            append(",\n  \"message\": \"").append(esc(message)).append("\"")
        }
        if (fileId != null) {
            append(",\n  \"file_id\": ").append(fileId)
        }
        append("\n}")
    }
}

enum class Kind { OK, AUTH, CREDIT, RATE, FAIL }

object Reply {
    private val CREDIT_WORDS = listOf("insufficient", "not enough", "balance", "\u0627\u0639\u062A\u0628\u0627\u0631")  // اعتبار

    fun classify(code: Int, body: String): Kind {
        if (code == 401 || code == 403) return Kind.AUTH
        if (code == 402) return Kind.CREDIT
        if (code == 429) return Kind.RATE
        val compact = body.replace(Regex("\\s+"), "").lowercase()
        val bad = compact.contains("\"success\":false") || compact.contains("\"status\":\"error\"") ||
            compact.contains("\"status\":\"failed\"") || compact.contains("\"error\":true")
        if (code in 200..299 && !bad) return Kind.OK
        val lower = body.lowercase()
        return if (CREDIT_WORDS.any { lower.contains(it) }) Kind.CREDIT else Kind.FAIL
    }
}

data class SmsInfo(val chars: Int, val parts: Int, val unicode: Boolean)

object Sms {
    private const val GSM = "@\u00A3\$\u00A5\u00E8\u00E9\u00F9\u00EC\u00F2\u00C7\n\u00D8\u00F8\r\u00C5\u00E5\u0394_\u03A6\u0393\u039B\u03A9\u03A0\u03A8\u03A3\u0398\u039E\u00C6\u00E6\u00DF\u00C9 !\"#\u00A4%&'()*+,-./0123456789:;<=>?\u00A1ABCDEFGHIJKLMNOPQRSTUVWXYZ\u00C4\u00D6\u00D1\u00DC\u00A7\u00BFabcdefghijklmnopqrstuvwxyz\u00E4\u00F6\u00F1\u00FC\u00E0"

    fun info(text: String): SmsInfo {
        val n = text.length
        if (n == 0) return SmsInfo(0, 0, false)
        val unicode = text.any { it !in GSM }
        val parts = if (unicode) (if (n <= 70) 1 else (n + 66) / 67) else (if (n <= 160) 1 else (n + 152) / 153)
        return SmsInfo(n, parts, unicode)
    }
}

/** Phone numbers from an .xlsx file (no library: an xlsx is a zip of small XML files). */
object Xlsx {
    private fun unescape(s: String): String = s
        .replace(Regex("&#x([0-9a-fA-F]+);")) { String(Character.toChars(it.groupValues[1].toInt(16))) }
        .replace(Regex("&#(\\d+);")) { String(Character.toChars(it.groupValues[1].toInt())) }
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    fun cells(input: InputStream): List<String> {
        val shared = ArrayList<String>()
        val sheets = ArrayList<String>()
        ZipInputStream(input).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val name = e.name
                if (name == "xl/sharedStrings.xml" || (name.startsWith("xl/worksheets/") && name.endsWith(".xml"))) {
                    val text = zip.readBytes().toString(Charsets.UTF_8)
                    if (name == "xl/sharedStrings.xml") {
                        for (si in Regex("<si\\b[^>]*>(.*?)</si>", RegexOption.DOT_MATCHES_ALL).findAll(text)) {
                            shared.add(unescape(Regex("<t\\b[^>]*>(.*?)</t>", RegexOption.DOT_MATCHES_ALL)
                                .findAll(si.groupValues[1]).joinToString("") { it.groupValues[1] }))
                        }
                    } else sheets.add(text)
                }
            }
        }
        val out = ArrayList<String>()
        for (sheet in sheets) {
            for (c in Regex("<c\\b([^>]*?)(?:/>|>(.*?)</c>)", RegexOption.DOT_MATCHES_ALL).findAll(sheet)) {
                val attrs = c.groupValues[1]
                val inner = c.groupValues[2]
                if (inner.isEmpty()) continue
                val type = Regex("\\bt=\"([^\"]*)\"").find(attrs)?.groupValues?.get(1)
                val v = Regex("<v>(.*?)</v>", RegexOption.DOT_MATCHES_ALL).find(inner)?.groupValues?.get(1)
                when (type) {
                    "s" -> v?.trim()?.toIntOrNull()?.let { shared.getOrNull(it) }?.let(out::add)
                    "inlineStr" -> out.add(unescape(Regex("<t\\b[^>]*>(.*?)</t>", RegexOption.DOT_MATCHES_ALL)
                        .findAll(inner).joinToString("") { it.groupValues[1] }))
                    else -> if (v != null) out.add(unescape(v.trim()))
                }
            }
        }
        return out
    }
}
