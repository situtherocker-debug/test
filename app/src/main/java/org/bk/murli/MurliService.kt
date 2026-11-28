package org.bk.murli

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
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
import org.json.JSONObject
import java.util.Locale

/**
 * Opens the murli website the user chose (default bkthai.org Hindi) in a hidden
 * WebView. If the page has an audio murli (or the link itself is an audio file)
 * it is played; otherwise the page text is read aloud with Hindi Text-to-Speech.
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
        private val AUDIO_EXT = Regex("\\.(mp3|m4a|aac|ogg|wav|opus)(\\?.*)?$", RegexOption.IGNORE_CASE)

        @Volatile var status: String = ""
        @Volatile var lastText: String = ""

        fun murliUrl(ctx: Context): String =
            AlarmScheduler.prefs(ctx).getString("url", MAIN_URL)!!.ifBlank { MAIN_URL }

        fun preferAudio(ctx: Context): Boolean =
            AlarmScheduler.prefs(ctx).getBoolean("preferAudio", true)

        fun isBkThai(url: String) = url.contains("bkthai.org", ignoreCase = true)
        fun isAudio(url: String) = AUDIO_EXT.containsMatchIn(url)
    }

    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var tts: TextToSpeech? = null
    private var player: MediaPlayer? = null
    private var ttsReady = false
    private var pendingText: String? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var attempt = 0
    private var done = false          // content found for this run
    private var extractScheduled = false
    private var clickedHindi = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { finish(); return START_NOT_STICKY }
        startInForeground("मुरली लोड हो रही है… (Loading today's murli)")
        if (wakeLock == null) begin()
        return START_NOT_STICKY
    }

    private fun begin() {
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bkmurli:read").apply {
            acquire(3 * 60 * 60 * 1000L)
        }
        tts = TextToSpeech(this, this)
        val url = murliUrl(this)
        if (isAudio(url)) playAudio(url, fallbackText = null) else loadPage()
    }

    override fun onInit(result: Int) {
        val t = tts ?: return
        if (result != TextToSpeech.SUCCESS) { update("Text-to-Speech not available"); return }
        val r = t.setLanguage(Locale("hi", "IN"))
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            update("Hindi voice missing – install it in Settings › Text-to-speech")
        }
        t.setSpeechRate(AlarmScheduler.prefs(this).getFloat("rate", 0.9f))
        t.setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        )
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            @Deprecated("Deprecated in Java") override fun onError(id: String) {}
            override fun onDone(id: String) {
                if (id == "last") main.post { update("मुरली समाप्त (Finished)"); finish() }
            }
        })
        ttsReady = true
        pendingText?.let { speak(it); pendingText = null }
    }

    // ---------- Web page ----------

    @SuppressLint("SetJavaScriptEnabled")
    private fun loadPage() {
        attempt++
        done = false; extractScheduled = false; clickedHindi = false
        web?.destroy()
        val url = murliUrl(this)
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.userAgentString = settings.userAgentString.replace("; wv", "")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, u: String) = onLoaded(u)
            }
            loadUrl(url)
        }
        update("Opening ${hostOf(url)} (attempt $attempt)…")
        val thisAttempt = attempt
        main.postDelayed({ if (!done && attempt == thisAttempt && web != null) retry("Timed out") }, 60_000)
    }

    private fun onLoaded(url: String) {
        if (done) return
        val onBkMain = isBkThai(url) && !url.contains("murli-", ignoreCase = true)
        if (onBkMain && !clickedHindi) {
            // bkthai.org main page: tap the Hindi murli like a user would.
            clickedHindi = true
            main.postDelayed({ clickHindi() }, 2500)
        } else if (!extractScheduled) {
            extractScheduled = true
            // Give the page's own scripts time to fill in the murli.
            main.postDelayed({ extract() }, 5000)
        }
    }

    private fun clickHindi() {
        val js = """
            (function(){
              var imgs = document.querySelectorAll('img');
              for (var i=0;i<imgs.length;i++){
                if ((imgs[i].src||'').toLowerCase().indexOf('hindi') >= 0){
                  var a = imgs[i].closest('a'); (a || imgs[i]).click(); return 'clicked';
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

    /** Collects page text and the first audio murli link on the page (if any). */
    private fun extract() {
        val js = """
            (function(){
              function scan(doc, out){
                try {
                  out.text += '\n' + (doc.body ? doc.body.innerText : '');
                  if (!out.audio){
                    var m = doc.querySelectorAll('audio, audio source, video source');
                    for (var i=0;i<m.length;i++){ var s = m[i].currentSrc || m[i].src; if (s){ out.audio = s; break; } }
                  }
                  if (!out.audio){
                    var a = doc.querySelectorAll('a[href]');
                    for (var j=0;j<a.length;j++){
                      if (/\.(mp3|m4a|aac|ogg|wav|opus)(\?|$)/i.test(a[j].href)){ out.audio = a[j].href; break; }
                    }
                  }
                  var f = doc.querySelectorAll('iframe');
                  for (var k=0;k<f.length;k++){ try { scan(f[k].contentDocument, out); } catch(e){} }
                } catch(e){}
              }
              var out = {text:'', audio:''};
              scan(document, out);
              return JSON.stringify(out);
            })();
        """.trimIndent()
        web?.evaluateJavascript(js) { raw ->
            val obj = try { JSONObject(JSONArray("[$raw]").getString(0)) } catch (e: Exception) { JSONObject() }
            val clean = cleanText(obj.optString("text"))
            val audio = obj.optString("audio")
            val looksLikeError = clean.length < 600 &&
                (clean.contains("reflesh", true) || clean.contains("refresh", true))

            if (audio.isNotBlank() && preferAudio(this)) {
                done = true
                web?.destroy(); web = null
                playAudio(audio, fallbackText = clean.takeIf { it.length >= 300 })
            } else if (clean.length >= 300 && !looksLikeError) {
                done = true
                web?.destroy(); web = null
                readText(clean)
            } else {
                retry("Murli not found on page")
            }
        }
    }

    // ---------- Playback ----------

    private fun readText(text: String) {
        lastText = text
        update("मुरली पढ़ी जा रही है… (Reading murli)")
        if (ttsReady) speak(text) else pendingText = text
    }

    private fun playAudio(url: String, fallbackText: String?) {
        update("मुरली सुनाई जा रही है… (Playing audio)")
        player?.release()
        player = MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            setWakeMode(this@MurliService, PowerManager.PARTIAL_WAKE_LOCK)
            setOnPreparedListener { it.start() }
            setOnCompletionListener { update("मुरली समाप्त (Finished)"); finish() }
            setOnErrorListener { _, _, _ ->
                release(); player = null
                if (fallbackText != null) readText(fallbackText)
                else retry("Could not play audio")
                true
            }
            try {
                setDataSource(url)
                prepareAsync()
            } catch (e: Exception) {
                release(); player = null
                if (fallbackText != null) readText(fallbackText) else retry("Bad audio link")
            }
        }
    }

    private fun retry(reason: String) {
        if (attempt >= MAX_ATTEMPTS) {
            update("$reason. Check internet / website / device date. Tap ▶ to try again.")
            finish(); return
        }
        update("$reason – retrying in 30 s…")
        web?.destroy(); web = null
        main.postDelayed({
            val url = murliUrl(this)
            if (isAudio(url)) { attempt++; playAudio(url, null) } else loadPage()
        }, 30_000)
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
            if (sb.length + sentence.length > max && sb.isNotEmpty()) { pieces += sb.toString(); sb.clear() }
            sb.append(sentence)
        }
        if (sb.isNotBlank()) pieces += sb.toString()
        t.speak("ओम शांति। आज की साकार मुरली।", TextToSpeech.QUEUE_FLUSH, Bundle(), "intro")
        pieces.forEachIndexed { i, p ->
            t.speak(p, TextToSpeech.QUEUE_ADD, Bundle(), if (i == pieces.lastIndex) "last" else "c$i")
        }
    }

    // ---------- Notification / lifecycle ----------

    private fun hostOf(url: String) = try { android.net.Uri.parse(url).host ?: url } catch (e: Exception) { url }

    private fun update(msg: String) {
        status = msg
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(msg))
        sendBroadcast(Intent("org.bk.murli.STATUS").setPackage(packageName))
    }

    private fun buildNotification(msg: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Daily Murli", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, 1, Intent(this, MurliService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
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
        player?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
        player = null
        stopForeground(STOP_FOREGROUND_DETACH)
        stopSelf()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        web?.destroy(); web = null
        player?.release(); player = null
        tts?.shutdown(); tts = null
        wakeLock?.let { if (it.isHeld) it.release() }
        sendBroadcast(Intent("org.bk.murli.STATUS").setPackage(packageName))
        super.onDestroy()
    }
}
