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
        try {
            // Send ALL numbers in a single API request (Transmitor supports bulk).
            val batch = st.numbers
            st.note = "در حال ارسال همه شماره‌ها در یک درخواست..."
            nm.notify(1, notification("${fa(0)} از ${fa(st.total)}", 0, st.total, true))

            val json = Body.build(s.template, s.sender, batch.map { Phones.format(it, s.numberStyle) }, st.message)
            val header = s.headerPrefix + s.token

            var res = Net.post(s.url, s.headerName, header, json)
            var kind = Reply.classify(res.code, res.body)
            var tries = 0
            while (!st.stopRequested && ((res.code == 0 && tries < 3) || (kind == Kind.RATE && tries < 6))) {
                tries++
                st.note = if (res.code == 0) "خطای شبکه، تلاش دوباره (${fa(tries)})..."
                          else "پنل می‌گوید کمی صبر کنید..."
                nm.notify(1, notification(st.note, 0, st.total, true))
                val wait = if (res.code == 0) 2000L * tries else maxOf(res.retryAfter, 5) * 1000L
                try { Thread.sleep(wait) } catch (_: InterruptedException) {}
                res = Net.post(s.url, s.headerName, header, json)
                kind = Reply.classify(res.code, res.body)
            }

            if (st.stopRequested) {
                st.note = "ارسال لغو شد."
            } else {
                val detail = if (res.code == 0) "خطای شبکه: ${res.error}" else "کد ${res.code}: ${res.body.replace('\n', ' ').take(160)}"
                when {
                    res.code != 0 && kind == Kind.OK -> {
                        st.ok = batch.size
                        st.okSet.addAll(batch)
                        st.done = batch.size
                        st.note = ""
                    }
                    kind == Kind.AUTH -> st.fatal = "توکن نامعتبر است یا دسترسی ندارید. توکن را در تنظیمات بررسی کنید. ($detail)"
                    kind == Kind.CREDIT -> st.fatal = "اعتبار پنل کافی نیست. ($detail)"
                    else -> {
                        st.failed = batch.size
                        for (n in batch) if (st.failures.size < 20000) st.failures[n] = detail
                        st.done = batch.size
                        st.note = detail
                        st.fatal = "ارسال ناموفق بود. $detail"
                    }
                }
            }
            nm.notify(1, notification("${fa(st.done)} از ${fa(st.total)}", st.done, st.total, true))
        } catch (e: Exception) {
            st.fatal = "خطای نامنتظره: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            st.running = false
            st.finished = true
            wake?.release()
            val summary = "موفق ${fa(st.ok)}، ناموفق ${fa(st.failed)} از ${fa(st.total)}"
            nm.notify(2, notification(if (st.fatal.isNotEmpty()) "متوقف شد: $summary" else "تمام شد: $summary", st.done, st.total, false))
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }
}
