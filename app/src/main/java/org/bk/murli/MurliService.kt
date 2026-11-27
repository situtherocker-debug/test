package org.bk.murli

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import java.util.Locale

/**
 * Loads bkthai.org in a hidden WebView (the site takes today's date from the
 * device clock via JavaScript), opens the Hindi murli, extracts the text and
 * reads it aloud with Hindi Text-to-Speech.
 */
class MurliService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val ACTION_START = "org.bk.murli.START"
        const val ACTION_STOP = "org.bk.murli.STOP"
        const val MAIN_URL = "https://www.bkthai.org/murli/"
        const val HINDI_URL = "https://www.bkthai.org/murli/murli-hindi.php"
        private const val CHANNEL = "murli"
        private const val NOTIF_ID = 7
        private const val MAX_ATTEMPTS = 4

        /** Last status, shown on the main screen. */
        @Volatile var status: String = ""
        @Volatile var lastText: String = ""
    }

    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingText: String? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var attempt = 0
    private var extracted = false
    private var chunks: List<String> = emptyList()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { finish(); return START_NOT_STICKY }
        startInForeground("मुरली लोड हो रही है… (Loading today's murli)")
        if (web == null) begin()
        return START_NOT_STICKY
    }

    private fun begin() {
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bkmurli:read").apply {
            acquire(3 * 60 * 60 * 1000L) // up to 3 hours
        }
        tts = TextToSpeech(this, this)
        loadPage()
    }

    override fun onInit(result: Int) {
        val t = tts ?: return
        if (result != TextToSpeech.SUCCESS) { update("Text-to-Speech not available"); return }
        val r = t.setLanguage(Locale("hi", "IN"))
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            update("Hindi voice missing – install it in Settings › Text-to-speech")
        }
        val prefs = AlarmScheduler.prefs(this)
        t.setSpeechRate(prefs.getFloat("rate", 0.9f))
        t.setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        )
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            override fun onError(id: String) {}
            override fun onDone(id: String) {
                if (id == "last") main.post { update("मुरली समाप्त (Finished)"); finish() }
            }
        })
        ttsReady = true
        pendingText?.let { speak(it); pendingText = null }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun loadPage() {
        attempt++
        extracted = false
        web?.destroy()
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = settings.userAgentString.replace("; wv", "")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    if (url.contains("murli-hindi", ignoreCase = true)) {
                        // Give the page's own scripts time to fill in the murli.
                        main.postDelayed({ extract() }, 4000)
                    } else {
                        main.postDelayed({ clickHindi() }, 2500)
                    }
                }
            }
            loadUrl(MAIN_URL)
        }
        update("Opening bkthai.org (attempt $attempt)…")
        // Safety timeout for this attempt.
        main.postDelayed({ if (!extracted && web != null) retry("Timed out") }, 60_000)
    }

    /** On the main page, click the Hindi murli image/link like a user would. */
    private fun clickHindi() {
        val js = """
            (function(){
              var imgs = document.querySelectorAll('img');
              for (var i=0;i<imgs.length;i++){
                if ((imgs[i].src||'').toLowerCase().indexOf('hindi') >= 0){
                  var a = imgs[i].closest('a');
                  (a || imgs[i]).click(); return 'clicked';
                }
              }
              var links = document.querySelectorAll('a');
              for (var j=0;j<links.length;j++){
                if ((links[j].href||'').toLowerCase().indexOf('hindi') >= 0){ links[j].click(); return 'clicked'; }
              }
              return 'none';
            })();
        """.trimIndent()
        web?.evaluateJavascript(js) { res ->
            if (!res.contains("clicked")) web?.loadUrl(HINDI_URL)
        }
    }

    private fun extract() {
        val js = """
            (function(){
              var t = document.body ? document.body.innerText : '';
              var fr = document.querySelectorAll('iframe');
              for (var i=0;i<fr.length;i++){
                try { t += '\n' + fr[i].contentDocument.body.innerText; } catch(e){}
              }
              return t;
            })();
        """.trimIndent()
        web?.evaluateJavascript(js) { raw ->
            val text = try { JSONArray("[$raw]").getString(0) } catch (e: Exception) { "" }
            val clean = cleanText(text)
            val looksLikeError = clean.contains("reflesh", true) || clean.contains("refresh", true)
            if (clean.length < 300 || looksLikeError) {
                retry("Murli not found on page")
            } else {
                extracted = true
                lastText = clean
                web?.destroy(); web = null
                update("मुरली पढ़ी जा रही है… (Reading murli)")
                if (ttsReady) speak(clean) else pendingText = clean
            }
        }
    }

    private fun retry(reason: String) {
        if (attempt >= MAX_ATTEMPTS) {
            update("$reason. Check internet / device date. Tap ▶ to try again.")
            finish(); return
        }
        update("$reason – retrying in 30 s…")
        web?.destroy(); web = null
        main.postDelayed({ loadPage() }, 30_000)
    }

    private fun cleanText(s: String): String =
        s.lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("http") && !it.equals("back", true) }
            .joinToString("\n")

    /** TTS engines limit input length, so split into sentence-sized chunks. */
    private fun speak(text: String) {
        val t = tts ?: return
        val max = minOf(TextToSpeech.getMaxSpeechInputLength(), 3000)
        val pieces = mutableListOf<String>()
        val sb = StringBuilder()
        for (sentence in text.split(Regex("(?<=[।!?\\n.])"))) {
            if (sb.length + sentence.length > max && sb.isNotEmpty()) {
                pieces += sb.toString(); sb.clear()
            }
            sb.append(sentence)
        }
        if (sb.isNotBlank()) pieces += sb.toString()
        chunks = pieces
        t.speak("ओम शांति। आज की साकार मुरली।", TextToSpeech.QUEUE_FLUSH, Bundle(), "intro")
        pieces.forEachIndexed { i, p ->
            val id = if (i == pieces.lastIndex) "last" else "c$i"
            t.speak(p, TextToSpeech.QUEUE_ADD, Bundle(), id)
        }
    }

    private fun update(msg: String) {
        status = msg
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(msg))
        sendBroadcast(Intent("org.bk.murli.STATUS").setPackage(packageName))
    }

    private fun buildNotification(msg: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Daily Murli", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, MurliService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_murli)
            .setContentTitle("BK Murli – आज की मुरली")
            .setContentText(msg)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(0, "Stop", stop)
            .build()
    }

    private fun startInForeground(msg: String) {
        status = msg
        val n = buildNotification(msg)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else startForeground(NOTIF_ID, n)
    }

    private fun finish() {
        main.removeCallbacksAndMessages(null)
        tts?.stop()
        stopForeground(STOP_FOREGROUND_DETACH)
        stopSelf()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        web?.destroy(); web = null
        tts?.shutdown(); tts = null
        wakeLock?.let { if (it.isHeld) it.release() }
        sendBroadcast(Intent("org.bk.murli.STATUS").setPackage(packageName))
        super.onDestroy()
    }
}
