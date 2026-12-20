package app.signalsms

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import java.text.NumberFormat
import java.util.Locale

/** Sends the batch in the background, so it keeps going when the screen is off or the app is closed. */
class SendService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private val nf = NumberFormat.getIntegerInstance(Locale("fa", "IR"))
    private fun fa(n: Int) = nf.format(n)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            SendState.stopRequested = true
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel("send", "\u0627\u0631\u0633\u0627\u0644 \u067E\u06CC\u0627\u0645\u06A9", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        val first = notification("\u062F\u0631 \u062D\u0627\u0644 \u0622\u0645\u0627\u062F\u0647\u200C\u0633\u0627\u0632\u06CC...", 0, 0, true)
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, first)
        if (!SendState.running) {
            stopSelf()
            return START_NOT_STICKY
        }
        wake = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "signalsms:send").apply { setReferenceCounted(false); acquire() }
        Thread { run() }.start()
        return START_NOT_STICKY
    }

    private fun notification(text: String, done: Int, total: Int, ongoing: Boolean): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "send") else Notification.Builder(this)
        b.setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("\u0627\u0631\u0633\u0627\u0644 \u067E\u06CC\u0627\u0645\u06A9 \u06AF\u0631\u0648\u0647\u06CC")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(ongoing)
        if (ongoing && total > 0) b.setProgress(total, done, false)
        if (ongoing) {
            val stop = PendingIntent.getService(this, 1, Intent(this, SendService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE)
            b.addAction(Notification.Action.Builder(null, "\u062A\u0648\u0642\u0641", stop).build())
        }
        return b.build()
    }

    private fun run() {
        val s = Settings(this)
        val st = SendState
        val nm = getSystemService(NotificationManager::class.java)
        val chunk = s.chunk.coerceAtLeast(1)
        val delay = s.delayMs.coerceAtLeast(0).toLong()
        var consecutive = 0
        var lastNotify = 0L
        var i = 0
        try {
            while (i < st.numbers.size && !st.stopRequested && st.fatal.isEmpty()) {
                val batch = st.numbers.subList(i, minOf(i + chunk, st.numbers.size))
                val json = Body.build(s.template, s.sender, batch.map { Phones.format(it, s.numberStyle) }, st.message)
                val header = s.headerPrefix + s.token

                var res = Net.post(s.url, s.headerName, header, json)
                var kind = Reply.classify(res.code, res.body)
                var tries = 0
                while (!st.stopRequested && ((res.code == 0 && tries < 3) || (kind == Kind.RATE && tries < 6))) {
                    tries++
                    st.note = if (res.code == 0) "\u062E\u0637\u0627\u06CC \u0634\u0628\u06A9\u0647\u060C \u062A\u0644\u0627\u0634 \u062F\u0648\u0628\u0627\u0631\u0647 (${fa(tries)})..."
                              else "\u067E\u0646\u0644 \u0645\u06CC\u200C\u06AF\u0648\u06CC\u062F \u06A9\u0645\u06CC \u0635\u0628\u0631 \u06A9\u0646\u06CC\u062F..."
                    val wait = if (res.code == 0) 2000L * tries else maxOf(res.retryAfter, 5) * 1000L
                    try { Thread.sleep(wait) } catch (_: InterruptedException) {}
                    res = Net.post(s.url, s.headerName, header, json)
                    kind = Reply.classify(res.code, res.body)
                }
                if (st.stopRequested) break

                val detail = if (res.code == 0) "\u062E\u0637\u0627\u06CC \u0634\u0628\u06A9\u0647: ${res.error}" else "\u06A9\u062F ${res.code}: ${res.body.replace('\n', ' ').take(160)}"
                when {
                    res.code != 0 && kind == Kind.OK -> {
                        st.ok += batch.size; st.okSet.addAll(batch); consecutive = 0; st.note = ""
                    }
                    kind == Kind.AUTH -> st.fatal = "\u062A\u0648\u06A9\u0646 \u0646\u0627\u0645\u0639\u062A\u0628\u0631 \u0627\u0633\u062A \u06CC\u0627 \u062F\u0633\u062A\u0631\u0633\u06CC \u0646\u062F\u0627\u0631\u062F. \u062A\u0648\u06A9\u0646 \u0631\u0627 \u062F\u0631 \u062A\u0646\u0638\u06CC\u0645\u0627\u062A \u0628\u0631\u0631\u0633\u06CC \u06A9\u0646\u06CC\u062F. ($detail)"
                    kind == Kind.CREDIT -> st.fatal = "\u0627\u0639\u062A\u0628\u0627\u0631 \u067E\u0646\u0644 \u06A9\u0627\u0641\u06CC \u0646\u06CC\u0633\u062A. ($detail)"
                    else -> {
                        st.failed += batch.size
                        for (n in batch) if (st.failures.size < 20000) st.failures[n] = detail
                        st.note = detail
                        consecutive++
                        if (consecutive >= 10) st.fatal = "\u06F1\u06F0 \u062E\u0637\u0627\u06CC \u067E\u0634\u062A\u200C\u0633\u0631\u0647\u0645\u061B \u0627\u0631\u0633\u0627\u0644 \u0645\u062A\u0648\u0642\u0641 \u0634\u062F. \u0622\u062E\u0631\u06CC\u0646 \u062E\u0637\u0627: $detail"
                    }
                }
                if (st.fatal.isEmpty()) {
                    st.done += batch.size
                    i += batch.size
                }
                val now = System.currentTimeMillis()
                if (now - lastNotify > 1000) {
                    lastNotify = now
                    nm.notify(1, notification("${fa(st.done)} \u0627\u0632 ${fa(st.total)}", st.done, st.total, true))
                }
                if (delay > 0 && i < st.numbers.size) try { Thread.sleep(delay) } catch (_: InterruptedException) {}
            }
        } catch (e: Exception) {
            st.fatal = "\u062E\u0637\u0627\u06CC \u0646\u0627\u0645\u0646\u062A\u0638\u0631\u0647: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            st.running = false
            st.finished = true
            wake?.release()
            val summary = "\u0645\u0648\u0641\u0642 ${fa(st.ok)}\u060C \u0646\u0627\u0645\u0648\u0641\u0642 ${fa(st.failed)} \u0627\u0632 ${fa(st.total)}"
            nm.notify(2, notification(if (st.fatal.isNotEmpty()) "\u0645\u062A\u0648\u0642\u0641 \u0634\u062F: $summary" else "\u062A\u0645\u0627\u0645 \u0634\u062F: $summary", st.done, st.total, false))
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }
}
