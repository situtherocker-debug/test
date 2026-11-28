package org.bk.murli

import android.Manifest
import android.annotation.SuppressLint
import android.app.TimePickerDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Toast
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var timeBtn: Button
    private lateinit var enable: Switch
    private lateinit var statusTv: TextView
    private lateinit var nextTv: TextView

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = refresh()
    }

    @SuppressLint("SetJavaScriptEnabled", "UseSwitchCompatOrMaterialCode")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "BK Murli – दैनिक मुरली"
        val pad = (16 * resources.displayMetrics.density).toInt()

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }

        enable = Switch(this).apply {
            text = "Daily auto-start (रोज़ अपने आप चलाएँ)"
            isChecked = AlarmScheduler.enabled(this@MainActivity)
            setOnCheckedChangeListener { _, on -> saveAndSchedule(enabled = on) }
        }
        timeBtn = Button(this).apply { setOnClickListener { pickTime() } }
        nextTv = TextView(this)

        val rateLabel = TextView(this)
        val rate = SeekBar(this).apply {
            max = 15 // 0.5x … 2.0x
            progress = ((AlarmScheduler.prefs(this@MainActivity).getFloat("rate", 0.9f) - 0.5f) * 10).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, u: Boolean) {
                    val r = 0.5f + p / 10f
                    rateLabel.text = "Reading speed: ${"%.1f".format(r)}x"
                    AlarmScheduler.prefs(this@MainActivity).edit().putFloat("rate", r).apply()
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        rateLabel.text = "Reading speed: ${"%.1f".format(0.5f + rate.progress / 10f)}x"

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val play = Button(this).apply {
            text = "▶ Play now"
            setOnClickListener {
                ContextCompat.startForegroundService(
                    this@MainActivity,
                    Intent(this@MainActivity, MurliService::class.java).setAction(MurliService.ACTION_START)
                )
            }
        }
        val stop = Button(this).apply {
            text = "■ Stop"
            setOnClickListener {
                startService(Intent(this@MainActivity, MurliService::class.java).setAction(MurliService.ACTION_STOP))
            }
        }
        buttons.addView(play, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        buttons.addView(stop, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        statusTv = TextView(this).apply { setPadding(0, pad / 2, 0, pad / 2) }

        // Murli page for reading along.
        val web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {}
            loadUrl(MurliService.murliUrl(this@MainActivity))
        }

        // --- Murli website chosen by the user ---
        val urlLabel = TextView(this).apply {
            text = "Murli website or audio (MP3) link – मुरली वेबसाइट:"
            setPadding(0, pad / 2, 0, 0)
        }
        val urlBox = EditText(this).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_DONE
            setText(MurliService.murliUrl(this@MainActivity))
        }
        val urlButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val saveUrl = Button(this).apply {
            text = "Save website"
            setOnClickListener {
                var u = urlBox.text.toString().trim()
                if (u.isEmpty()) u = MurliService.MAIN_URL
                if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
                if (Uri.parse(u).host.isNullOrBlank()) {
                    Toast.makeText(this@MainActivity, "Please enter a valid web address", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                AlarmScheduler.prefs(this@MainActivity).edit().putString("url", u).apply()
                urlBox.setText(u)
                web.loadUrl(u)
                Toast.makeText(this@MainActivity, "Saved – murli will come from this website", Toast.LENGTH_SHORT).show()
            }
        }
        val resetUrl = Button(this).apply {
            text = "Use bkthai.org"
            setOnClickListener {
                AlarmScheduler.prefs(this@MainActivity).edit().putString("url", MurliService.MAIN_URL).apply()
                urlBox.setText(MurliService.MAIN_URL)
                web.loadUrl(MurliService.MAIN_URL)
            }
        }
        urlButtons.addView(saveUrl, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        urlButtons.addView(resetUrl, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val preferAudio = CheckBox(this).apply {
            text = "If the website has audio, play the audio (else read text aloud)"
            isChecked = MurliService.preferAudio(this@MainActivity)
            setOnCheckedChangeListener { _, on ->
                AlarmScheduler.prefs(this@MainActivity).edit().putBoolean("preferAudio", on).apply()
            }
        }

        listOf(enable, timeBtn, nextTv, urlLabel, urlBox, urlButtons, preferAudio, rateLabel, rate, buttons, statusTv)
            .forEach { root.addView(it) }
        root.addView(web, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)

        askPermissions()
        AlarmScheduler.schedule(this)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        ContextCompat.registerReceiver(
            this, statusReceiver, IntentFilter("org.bk.murli.STATUS"), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        AlarmScheduler.schedule(this) // in case exact-alarm permission was just granted
        refresh()
    }

    override fun onPause() {
        unregisterReceiver(statusReceiver)
        super.onPause()
    }

    private fun pickTime() {
        TimePickerDialog(this, { _, h, m -> saveAndSchedule(h, m) },
            AlarmScheduler.hour(this), AlarmScheduler.minute(this), false).show()
    }

    private fun saveAndSchedule(
        h: Int = AlarmScheduler.hour(this), m: Int = AlarmScheduler.minute(this),
        enabled: Boolean = AlarmScheduler.enabled(this)
    ) {
        AlarmScheduler.save(this, h, m, enabled)
        AlarmScheduler.schedule(this)
        refresh()
    }

    private fun refresh() {
        val fmt = SimpleDateFormat("hh:mm a", Locale.getDefault())
        val next = AlarmScheduler.nextTrigger(this)
        timeBtn.text = "Start time: ${fmt.format(next.time)}  (tap to change)"
        nextTv.text = if (AlarmScheduler.enabled(this))
            "Next murli: " + SimpleDateFormat("EEE d MMM, hh:mm a", Locale.getDefault()).format(next.time)
        else "Daily auto-start is OFF"
        statusTv.text = MurliService.status.ifEmpty { "Ready. ओम शांति 🙏" }
    }

    private fun askPermissions() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        if (!AlarmScheduler.canScheduleExact(this) && Build.VERSION.SDK_INT >= 31) {
            startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
        }
        val pm = getSystemService(PowerManager::class.java)
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            @SuppressLint("BatteryLife")
            val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            try { startActivity(i) } catch (_: Exception) {}
        }
    }
}
