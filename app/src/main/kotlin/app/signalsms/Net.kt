package app.signalsms

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections

object Net {
    /** code 0 means the request never got an answer (no internet, timeout...); the reason is in [error]. */
    class Result(val code: Int, val body: String, val error: String?, val retryAfter: Int)

    fun post(url: String, headerName: String, headerValue: String, json: String): Result {
        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Accept", "application/json")
            if (headerName.isNotBlank() && headerValue.isNotBlank()) conn.setRequestProperty(headerName, headerValue)
            conn.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..399) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return Result(code, body.take(2000), null, conn.getHeaderField("Retry-After")?.trim()?.toIntOrNull() ?: 0)
        } catch (e: IOException) {
            return Result(0, "", e.message ?: e.javaClass.simpleName, 0)
        } catch (e: IllegalArgumentException) {
            return Result(0, "", "آدرس سرویس نامعتبر است", 0)
        } finally {
            conn?.disconnect()
        }
    }
}

/** The one running job, shared between the screen and the background service. */
object SendState {
    @Volatile var running = false
    @Volatile var stopRequested = false
    @Volatile var finished = false
    @Volatile var total = 0
    @Volatile var done = 0
    @Volatile var ok = 0
    @Volatile var failed = 0
    @Volatile var note = ""
    @Volatile var fatal = ""
    @Volatile var numbers: List<String> = emptyList()
    /** Parallel to numbers: display names (may be empty). */
    @Volatile var names: List<String> = emptyList()
    @Volatile var message = ""
    @Volatile var channel = 0  // 0=SMS 1=Voice 2=Social
    /** When true, each recipient gets their own request with NAM replaced. */
    @Volatile var personalize = false
    val okSet: MutableSet<String> = Collections.synchronizedSet(HashSet())
    val failures: MutableMap<String, String> = Collections.synchronizedMap(LinkedHashMap())

    fun begin(nums: List<String>, nameList: List<String>, text: String, ch: Int = 0, personalizeMsg: Boolean = false) {
        numbers = nums
        names = nameList
        message = text
        channel = ch
        personalize = personalizeMsg
        total = nums.size; done = 0; ok = 0; failed = 0
        note = ""; fatal = ""; finished = false; stopRequested = false; running = true
        okSet.clear(); failures.clear()
    }
}
