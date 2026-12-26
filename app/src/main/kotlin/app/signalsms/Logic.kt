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

/** One recipient with optional display name from Excel/CSV. */
data class Contact(val number: String, val name: String = "")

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

object MessagePersonalize {
    /** Placeholder the user types in the message body. */
    const val TOKEN = "NAM"

    fun needsPersonalization(message: String): Boolean = message.contains(TOKEN)

    /** Replace every NAM with the contact name (empty if unknown). */
    fun apply(template: String, name: String): String = template.replace(TOKEN, name)
}

object Contacts {
    /**
     * Parse text rows: each non-empty line is "phone" or "phone,name" / "phone\tname" / "phone;name".
     * Returns unique contacts by normalized phone (first name wins).
     */
    fun parseLines(text: String, already: Map<String, String> = emptyMap()): Triple<List<Contact>, List<String>, Int> {
        val map = LinkedHashMap<String, String>(already)
        val before = map.size
        val invalid = ArrayList<String>()
        var dups = 0
        for (raw in text.split(Regex("[\r\n]+"))) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            // skip header-ish rows
            val lower = line.lowercase()
            if (lower.startsWith("phone") || lower.startsWith("mobile") || lower.startsWith("number")
                || lower.startsWith("شماره") || lower.startsWith("موبایل")) continue
            val parts = line.split(Regex("[,;\t|]"), limit = 2).map { it.trim() }
            val phonePart = parts.getOrNull(0).orEmpty()
            val namePart = parts.getOrNull(1).orEmpty()
            val n = Phones.normalize(phonePart)
            if (n == null) {
                // maybe whole line is only a phone with spaces
                val only = Phones.normalize(line)
                if (only != null) {
                    if (map.containsKey(only)) dups++ else map[only] = ""
                } else if (phonePart.isNotEmpty()) invalid.add(phonePart)
            } else {
                if (map.containsKey(n)) dups++ else map[n] = namePart
            }
        }
        val added = map.entries.drop(before).map { Contact(it.key, it.value) }
        // also include if already was empty and we rebuild - return full list of new unique from this parse relative to already
        val valid = ArrayList<Contact>()
        for ((k, v) in map) {
            if (k !in already) valid.add(Contact(k, v))
        }
        return Triple(valid, invalid, dups)
    }

    /** Merge contacts into a map (number -> name), first name wins. */
    fun merge(into: LinkedHashMap<String, String>, contacts: List<Contact>): Int {
        var dups = 0
        for (c in contacts) {
            if (into.containsKey(c.number)) dups++ else into[c.number] = c.name
        }
        return dups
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
/** Phone numbers (and optional names) from an .xlsx file (no library: an xlsx is a zip of small XML files). */
object Xlsx {
    private fun unescape(s: String): String = s
        .replace(Regex("&#x([0-9a-fA-F]+);")) { String(Character.toChars(it.groupValues[1].toInt(16))) }
        .replace(Regex("&#(\\d+);")) { String(Character.toChars(it.groupValues[1].toInt())) }
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    private fun colIndex(ref: String): Int {
        var n = 0
        for (c in ref) {
            if (c in 'A'..'Z') n = n * 26 + (c - 'A' + 1)
            else if (c in 'a'..'z') n = n * 26 + (c - 'a' + 1)
            else break
        }
        return (n - 1).coerceAtLeast(0)
    }

    /** Flat list of all cell values (legacy). */
    fun cells(input: InputStream): List<String> = rows(input).flatten().filter { it.isNotBlank() }

    /**
     * Rows of cell values. Column A = phone, column B = name when present.
     * Shared strings and inline strings supported.
     */
    fun rows(input: InputStream): List<List<String>> {
        val shared = ArrayList<String>()
        val sheetXml = ArrayList<String>()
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
                    } else sheetXml.add(text)
                }
            }
        }
        val out = ArrayList<List<String>>()
        for (sheet in sheetXml) {
            for (row in Regex("<row\\b[^>]*>(.*?)</row>", RegexOption.DOT_MATCHES_ALL).findAll(sheet)) {
                val cells = sortedMapOf<Int, String>()
                for (c in Regex("<c\\b([^>]*?)(?:/>|>(.*?)</c>)", RegexOption.DOT_MATCHES_ALL).findAll(row.groupValues[1])) {
                    val attrs = c.groupValues[1]
                    val inner = c.groupValues[2]
                    val ref = Regex("\\br=\"([A-Za-z]+)(\\d+)\"").find(attrs)
                    val col = if (ref != null) colIndex(ref.groupValues[1]) else cells.size
                    if (inner.isEmpty()) {
                        cells[col] = ""
                        continue
                    }
                    val type = Regex("\\bt=\"([^\"]*)\"").find(attrs)?.groupValues?.get(1)
                    val v = Regex("<v>(.*?)</v>", RegexOption.DOT_MATCHES_ALL).find(inner)?.groupValues?.get(1)
                    val value = when (type) {
                        "s" -> v?.trim()?.toIntOrNull()?.let { shared.getOrNull(it) } ?: ""
                        "inlineStr" -> unescape(Regex("<t\\b[^>]*>(.*?)</t>", RegexOption.DOT_MATCHES_ALL)
                            .findAll(inner).joinToString("") { it.groupValues[1] })
                        else -> if (v != null) unescape(v.trim()) else ""
                    }
                    cells[col] = value
                }
                if (cells.isNotEmpty()) {
                    val max = cells.keys.maxOrNull() ?: 0
                    out.add((0..max).map { cells[it] ?: "" })
                }
            }
        }
        return out
    }

    /** Convert rows to "phone,name" lines for Contacts.parseLines. */
    fun toContactText(input: InputStream): String {
        val lines = ArrayList<String>()
        for (row in rows(input)) {
            if (row.isEmpty()) continue
            val phone = row.getOrNull(0)?.trim().orEmpty()
            val name = row.getOrNull(1)?.trim().orEmpty()
            if (phone.isEmpty()) continue
            if (name.isEmpty()) lines.add(phone) else lines.add("$phone,$name")
        }
        return lines.joinToString("\n")
    }
}
