package com.quarkcoaching.ssc2027

import android.Manifest
import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Window
import android.widget.ImageButton
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.media.AudioDeviceInfo
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {

    companion object {
        private const val LIVE_PORTAL_URL = "https://quark-ssc-2027.web.app/"
        private const val LOCAL_FALLBACK_URL = "file:///android_asset/www/index.html"
    }

    private lateinit var webView: WebView
    private lateinit var splashOverlay: LinearLayout
    private lateinit var offlineOverlay: LinearLayout
    private lateinit var topProgress: ProgressBar

    private lateinit var nativeSipCallBar: LinearLayout
    private lateinit var sipCallRemote: TextView
    private lateinit var sipCallStatus: TextView
    private lateinit var btnSipAnswer: Button
    private lateinit var btnSipMute: Button
    private lateinit var btnSipSpeaker: Button
    private lateinit var btnSipHangup: Button
    private lateinit var fabSipStatusDot: View
    private var liveDialerStatusTv: TextView? = null

    private lateinit var sipManager: SipManager
    private lateinit var audioManager: AudioManager
    private var defaultRingtone: Ringtone? = null
    private var isVibrating = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var outgoingToneGen: ToneGenerator? = null
    private var outgoingToneRunnable: Runnable? = null
    private var isOutgoingTonePlaying = false
    private val INCOMING_CALL_CHANNEL_ID = "quark_incoming_call_popup_v1"
    private val INCOMING_CALL_NOTIF_ID = 20279

    private var fileUploadCallback: ValueCallback<Array<Uri>>? = null
    private var pendingWebPermissionRequest: PermissionRequest? = null
    private var lastBackPressedTime = 0L
    private var splashHidden = false

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = fileUploadCallback
        fileUploadCallback = null
        if (callback == null) return@registerForActivityResult

        val uris: Array<Uri>? = if (result.resultCode == RESULT_OK && result.data != null) {
            val data = result.data!!
            if (data.clipData != null) {
                val count = data.clipData!!.itemCount
                Array(count) { i -> data.clipData!!.getItemAt(i).uri }
            } else if (data.data != null) {
                arrayOf(data.data!!)
            } else null
        } else null
        callback.onReceiveValue(uris)
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val pending = pendingWebPermissionRequest
        pendingWebPermissionRequest = null
        if (pending != null) {
            val audioGranted = permissions[Manifest.permission.RECORD_AUDIO] == true ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (audioGranted) {
                pending.grant(pending.resources)
            } else {
                pending.deny()
                Toast.makeText(this, "ভয়েস কলের জন্য মাইক্রোফোন পারমিশন প্রয়োজন", Toast.LENGTH_SHORT).show()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        webView = findViewById(R.id.webView)
        splashOverlay = findViewById(R.id.splashOverlay)
        offlineOverlay = findViewById(R.id.offlineOverlay)
        topProgress = findViewById(R.id.topProgress)

        nativeSipCallBar = findViewById(R.id.nativeSipCallBar)
        sipCallRemote = findViewById(R.id.sipCallRemote)
        sipCallStatus = findViewById(R.id.sipCallStatus)
        btnSipAnswer = findViewById(R.id.btnSipAnswer)
        btnSipMute = findViewById(R.id.btnSipMute)
        btnSipSpeaker = findViewById(R.id.btnSipSpeaker)
        btnSipHangup = findViewById(R.id.btnSipHangup)

        fabSipStatusDot = findViewById(R.id.fabSipStatusDot)
        setupNativeSip()
        findViewById<ImageButton>(R.id.btnFloatingSip).setOnClickListener { openNativeSipHubDialog() }

        findViewById<Button>(R.id.btnRetry).setOnClickListener {
            offlineOverlay.visibility = View.GONE
            webView.loadUrl(LIVE_PORTAL_URL)
        }

        findViewById<Button>(R.id.btnOfflineMode).setOnClickListener {
            offlineOverlay.visibility = View.GONE
            webView.loadUrl(LOCAL_FALLBACK_URL)
            Toast.makeText(this, "অফলাইন মোডে পোর্টাল খোলা হয়েছে", Toast.LENGTH_SHORT).show()
        }

        setupWebView()
        requestInitialPermissions()
        setupBackNavigation()

        webView.loadUrl(LIVE_PORTAL_URL)
    }

    private fun startKeepAliveService() {
        try {
            val intent = Intent(this, CallKeepAliveService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (_: Exception) {}
    }

    private fun stopKeepAliveService() {
        try {
            val intent = Intent(this, CallKeepAliveService::class.java).apply {
                action = CallKeepAliveService.ACTION_STOP
            }
            startService(intent)
        } catch (_: Exception) {}
    }

    private fun getVibrator(): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private fun startPhoneDefaultRingtone() {
        runOnUiThread {
            try {
                stopPhoneDefaultRingtone()
                val mode = audioManager.ringerMode
                if (mode == AudioManager.RINGER_MODE_SILENT) return@runOnUiThread

                if (mode == AudioManager.RINGER_MODE_NORMAL) {
                    val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                        ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                    defaultRingtone = RingtoneManager.getRingtone(applicationContext, uri)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        defaultRingtone?.isLooping = true
                    }
                    defaultRingtone?.play()
                }

                val vib = getVibrator()
                if (vib != null && vib.hasVibrator()) {
                    val pattern = longArrayOf(0, 600, 800)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        vib.vibrate(VibrationEffect.createWaveform(pattern, 0))
                    } else {
                        @Suppress("DEPRECATION")
                        vib.vibrate(pattern, 0)
                    }
                    isVibrating = true
                }
            } catch (_: Exception) {}
        }
    }

    private fun stopPhoneDefaultRingtone() {
        runOnUiThread {
            try {
                defaultRingtone?.stop()
                defaultRingtone = null
                if (isVibrating) {
                    getVibrator()?.cancel()
                    isVibrating = false
                }
            } catch (_: Exception) {}
        }
    }

    private var desiredSpeakerOn = false

    private fun applyAudioRouteNow(speakerOn: Boolean) {
        try {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val devices = audioManager.availableCommunicationDevices
                val targetType = if (speakerOn) AudioDeviceInfo.TYPE_BUILTIN_SPEAKER else AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                val targetDevice = devices.firstOrNull { it.type == targetType }
                if (targetDevice != null) {
                    audioManager.setCommunicationDevice(targetDevice)
                } else if (!speakerOn) {
                    audioManager.clearCommunicationDevice()
                }
            }
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = speakerOn
        } catch (_: Exception) {}
    }

    private fun setCallAudioRoute(speakerOn: Boolean) {
        desiredSpeakerOn = speakerOn
        runOnUiThread {
            applyAudioRouteNow(speakerOn)
            // Re-apply after WebView WebRTC stream attaches so Chromium doesn't force loudspeaker
            mainHandler.postDelayed({ applyAudioRouteNow(desiredSpeakerOn) }, 450)
            mainHandler.postDelayed({ applyAudioRouteNow(desiredSpeakerOn) }, 1200)
        }
    }

    private fun resetCallAudioRoute() {
        runOnUiThread {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    audioManager.clearCommunicationDevice()
                }
                audioManager.isMicrophoneMute = false
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = false
                audioManager.mode = AudioManager.MODE_NORMAL
            } catch (_: Exception) {}
        }
    }

    private fun startOutgoingBeepTone(isOnlineHeartbeat: Boolean) {
        runOnUiThread {
            stopOutgoingBeepTone()
            setCallAudioRoute(false) // Default to Earpiece on outgoing call
            try {
                outgoingToneGen = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 75)
                isOutgoingTonePlaying = true

                val r = object : Runnable {
                    override fun run() {
                        if (!isOutgoingTonePlaying) return
                        try {
                            if (isOnlineHeartbeat) {
                                // Heartbeat double-beep ("lub-dub") when callee is online / ringing
                                outgoingToneGen?.startTone(ToneGenerator.TONE_PROP_BEEP, 110)
                                mainHandler.postDelayed({
                                    if (isOutgoingTonePlaying) {
                                        outgoingToneGen?.startTone(ToneGenerator.TONE_PROP_BEEP, 110)
                                    }
                                }, 210)
                                mainHandler.postDelayed(this, 1650)
                            } else {
                                // Single slow waiting beep when callee is offline / unreachable
                                outgoingToneGen?.startTone(ToneGenerator.TONE_SUP_CONGESTION, 280)
                                mainHandler.postDelayed(this, 2200)
                            }
                        } catch (_: Exception) {}
                    }
                }
                outgoingToneRunnable = r
                mainHandler.post(r)
            } catch (_: Exception) {}
        }
    }

    private fun stopOutgoingBeepTone() {
        runOnUiThread {
            isOutgoingTonePlaying = false
            outgoingToneRunnable?.let { mainHandler.removeCallbacks(it) }
            outgoingToneRunnable = null
            try {
                outgoingToneGen?.stopTone()
                outgoingToneGen?.release()
            } catch (_: Exception) {}
            outgoingToneGen = null
        }
    }

    private fun showIncomingCallPopup(callerName: String, subtitle: String) {
        runOnUiThread {
            try {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val ch = NotificationChannel(
                        INCOMING_CALL_CHANNEL_ID,
                        "ইনকামিং কল পপ-আপ",
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        description = "যেকোনো অ্যাপের উপরে ইনকামিং কল পপ-আপ দেখানোর জন্য"
                        lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                    }
                    nm.createNotificationChannel(ch)
                }

                val fullScreenIntent = Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra("incoming_call_popup", true)
                }
                val fullScreenPendingIntent = PendingIntent.getActivity(
                    this, 101, fullScreenIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )

                val notif = NotificationCompat.Builder(this, INCOMING_CALL_CHANNEL_ID)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("ইনকামিং কল: $callerName")
                    .setContentText(subtitle)
                    .setPriority(NotificationCompat.PRIORITY_MAX)
                    .setCategory(NotificationCompat.CATEGORY_CALL)
                    .setOngoing(true)
                    .setAutoCancel(true)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setFullScreenIntent(fullScreenPendingIntent, true)
                    .setContentIntent(fullScreenPendingIntent)
                    .build()

                nm.notify(INCOMING_CALL_NOTIF_ID, notif)
            } catch (_: Exception) {}
        }
    }

    private fun dismissIncomingCallPopup() {
        runOnUiThread {
            try {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(INCOMING_CALL_NOTIF_ID)
            } catch (_: Exception) {}
        }
    }

    private fun setupNativeSip() {
        sipManager = SipManager(
            context = this,
            onRegChanged = { _, isOk, message ->
                runOnUiThread {
                    fabSipStatusDot.setBackgroundResource(
                        if (isOk) R.drawable.bg_status_dot_online else R.drawable.bg_status_dot_offline
                    )
                    liveDialerStatusTv?.let { tv ->
                        tv.text = "● $message"
                        tv.setBackgroundResource(if (isOk) R.drawable.bg_pill_status_ok else R.drawable.bg_pill_status_err)
                        tv.setTextColor(if (isOk) 0xFF166534.toInt() else 0xFF991B1B.toInt())
                    }
                    val safeMsg = message.replace("'", "\\'")
                    webView.evaluateJavascript(
                        "if(window.updateNativeSipBadge){window.updateNativeSipBadge($isOk, '$safeMsg');}",
                        null
                    )
                }
            },
            onCallChanged = { status, remote, isIncoming, isOutgoing, isConnected ->
                runOnUiThread {
                    if (isIncoming) {
                        stopOutgoingBeepTone()
                        startPhoneDefaultRingtone()
                        showIncomingCallPopup(remote, "কোয়ার্ক কোচিং — ইনকামিং SIP কল")
                    } else if (isOutgoing) {
                        stopPhoneDefaultRingtone()
                        dismissIncomingCallPopup()
                        setCallAudioRoute(false)
                        startOutgoingBeepTone(status.contains("রিং"))
                    } else if (isConnected) {
                        stopPhoneDefaultRingtone()
                        stopOutgoingBeepTone()
                        dismissIncomingCallPopup()
                        setCallAudioRoute(false)
                    } else {
                        stopPhoneDefaultRingtone()
                        stopOutgoingBeepTone()
                        dismissIncomingCallPopup()
                        resetCallAudioRoute()
                    }

                    if (isIncoming || isOutgoing || isConnected) {
                        nativeSipCallBar.visibility = View.VISIBLE
                        sipCallRemote.text = remote
                        sipCallStatus.text = status
                        btnSipAnswer.visibility = if (isIncoming) View.VISIBLE else View.GONE
                    } else {
                        nativeSipCallBar.visibility = View.GONE
                        btnSipMute.text = "মিউট"
                        btnSipSpeaker.text = "স্পিকার"
                    }
                }
            }
        )
        sipManager.initCore()

        btnSipAnswer.setOnClickListener {
            stopPhoneDefaultRingtone()
            sipManager.acceptIncomingCall()
        }
        btnSipHangup.setOnClickListener {
            stopPhoneDefaultRingtone()
            sipManager.hangUp()
        }
        btnSipMute.setOnClickListener {
            val muted = sipManager.toggleMute()
            btnSipMute.text = if (muted) "আনমিউট" else "মিউট"
        }
        btnSipSpeaker.setOnClickListener {
            val spk = sipManager.toggleSpeaker()
            setCallAudioRoute(spk)
            btnSipSpeaker.text = if (spk) "ইয়ারপিস" else "স্পিকার"
        }
    }

    private fun openNativeSipHubDialog() {
        runOnUiThread {
            val d = resources.displayMetrics.density
            fun dp(v: Int) = (v * d).toInt()

            val dialog = Dialog(this)
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
            dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

            val root = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_dialog_sheet)
                setPadding(dp(20), dp(18), dp(20), dp(20))
            }

            // Top Header: Title + Live Status Pill + Close
            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val titleCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val titleTv = TextView(this).apply {
                text = "SIP ডায়ালার"
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(0xFF0F172A.toInt())
            }
            val statusTv = TextView(this).apply {
                text = "● ${sipManager.currentRegStatus}"
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(10), dp(3), dp(10), dp(3))
                setBackgroundResource(if (sipManager.isRegistered) R.drawable.bg_pill_status_ok else R.drawable.bg_pill_status_err)
                setTextColor(if (sipManager.isRegistered) 0xFF166534.toInt() else 0xFF991B1B.toInt())
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(4)
                }
            }
            liveDialerStatusTv = statusTv
            titleCol.addView(titleTv)
            titleCol.addView(statusTv)

            val btnClose = TextView(this).apply {
                text = "✕"
                textSize = 16f
                gravity = Gravity.CENTER
                setTextColor(0xFF64748B.toInt())
                setBackgroundResource(R.drawable.bg_dial_key)
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
                setOnClickListener { dialog.dismiss() }
            }
            topRow.addView(titleCol)
            topRow.addView(btnClose)
            root.addView(topRow)

            // Number Display Box
            val displayRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_input_modern)
                setPadding(dp(14), dp(6), dp(8), dp(6))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(14)
                    bottomMargin = dp(14)
                }
            }
            val etNum = EditText(this).apply {
                hint = "নম্বর তুলুন"
                setHintTextColor(0xFF94A3B8.toInt())
                setTextColor(0xFF0F172A.toInt())
                textSize = 24f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                background = null
                isSingleLine = true
                inputType = InputType.TYPE_CLASS_PHONE
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val btnBack = TextView(this).apply {
                text = "⌫"
                textSize = 20f
                gravity = Gravity.CENTER
                setTextColor(0xFF475569.toInt())
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
                setOnClickListener {
                    val cur = etNum.text.toString()
                    if (cur.isNotEmpty()) etNum.setText(cur.substring(0, cur.length - 1))
                }
                setOnLongClickListener {
                    etNum.setText("")
                    true
                }
            }
            displayRow.addView(etNum)
            displayRow.addView(btnBack)
            root.addView(displayRow)

            // Modern 3x4 Circular Keypad
            val grid = GridLayout(this).apply {
                columnCount = 3
                rowCount = 4
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            val keys = arrayOf(
                "1" to "", "2" to "ABC", "3" to "DEF",
                "4" to "GHI", "5" to "JKL", "6" to "MNO",
                "7" to "PQRS", "8" to "TUV", "9" to "WXYZ",
                "*" to "", "0" to "+", "#" to ""
            )
            for ((digit, sub) in keys) {
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    layoutParams = GridLayout.LayoutParams().apply {
                        width = 0
                        height = dp(64)
                        columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                        setMargins(dp(4), dp(4), dp(4), dp(4))
                    }
                }
                val keyBtn = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setBackgroundResource(R.drawable.bg_dial_key)
                    layoutParams = LinearLayout.LayoutParams(dp(60), dp(60))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { etNum.append(digit) }
                }
                val tvDigit = TextView(this).apply {
                    text = digit
                    textSize = 22f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(0xFF0F172A.toInt())
                    gravity = Gravity.CENTER
                }
                keyBtn.addView(tvDigit)
                if (sub.isNotEmpty()) {
                    val tvSub = TextView(this).apply {
                        text = sub
                        textSize = 9f
                        setTextColor(0xFF64748B.toInt())
                        gravity = Gravity.CENTER
                    }
                    keyBtn.addView(tvSub)
                }
                cell.addView(keyBtn)
                grid.addView(cell)
            }
            root.addView(grid)

            // Bottom Action Bar: Settings | Big Green Call Button | Reconnect
            val bottomRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(16)
                }
            }

            val btnSettings = TextView(this).apply {
                text = "⚙ সেটিংস"
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(0xFF334155.toInt())
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_btn_subtle_pill)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                setOnClickListener {
                    dialog.dismiss()
                    openNativeSipSettingsDialog()
                }
            }

            val btnCall = ImageButton(this).apply {
                setBackgroundResource(R.drawable.bg_fab_sip)
                setImageResource(R.drawable.ic_phone_white)
                setPadding(dp(16), dp(16), dp(16), dp(16))
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                elevation = dp(6).toFloat()
                layoutParams = LinearLayout.LayoutParams(dp(62), dp(62)).apply {
                    marginStart = dp(20)
                    marginEnd = dp(20)
                }
                setOnClickListener {
                    val target = etNum.text.toString().trim()
                    if (target.isEmpty()) {
                        Toast.makeText(this@MainActivity, "কল করার জন্য নম্বর তুলুন", Toast.LENGTH_SHORT).show()
                    } else if (!sipManager.hasSavedAccount()) {
                        Toast.makeText(this@MainActivity, "প্রথমে SIP সেটিংস যুক্ত করুন", Toast.LENGTH_LONG).show()
                        dialog.dismiss()
                        openNativeSipSettingsDialog()
                    } else {
                        val ok = sipManager.makeCall(target)
                        if (ok) dialog.dismiss()
                        else Toast.makeText(this@MainActivity, "কল শুরু করা যায়নি", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            val btnReconnect = TextView(this).apply {
                text = "↻ রিফ্রেশ"
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(0xFF047857.toInt())
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_pill_status_ok)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                setOnClickListener {
                    if (sipManager.hasSavedAccount()) {
                        sipManager.registerSavedAccount()
                        Toast.makeText(this@MainActivity, "পুনরায় কানেক্ট করা হচ্ছে...", Toast.LENGTH_SHORT).show()
                    } else {
                        dialog.dismiss()
                        openNativeSipSettingsDialog()
                    }
                }
            }

            bottomRow.addView(btnSettings)
            bottomRow.addView(btnCall)
            bottomRow.addView(btnReconnect)
            root.addView(bottomRow)

            dialog.setOnDismissListener { liveDialerStatusTv = null }
            dialog.setContentView(ScrollView(this).apply { addView(root) })
            dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.92).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
            dialog.show()
        }
    }

    private fun openNativeSipSettingsDialog() {
        runOnUiThread {
            val d = resources.displayMetrics.density
            fun dp(v: Int) = (v * d).toInt()
            val cfg = sipManager.getSavedConfig()

            val dialog = Dialog(this)
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
            dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

            val root = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_dialog_sheet)
                setPadding(dp(20), dp(18), dp(20), dp(20))
            }

            // Header
            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val titleTv = TextView(this).apply {
                text = "SIP অ্যাকাউন্ট সেটিংস"
                textSize = 17f
                setTypeface(null, Typeface.BOLD)
                setTextColor(0xFF0F172A.toInt())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val btnClose = TextView(this).apply {
                text = "✕"
                textSize = 15f
                gravity = Gravity.CENTER
                setTextColor(0xFF64748B.toInt())
                setBackgroundResource(R.drawable.bg_dial_key)
                layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
                setOnClickListener { dialog.dismiss() }
            }
            topRow.addView(titleTv)
            topRow.addView(btnClose)
            root.addView(topRow)

            val statusTv = TextView(this).apply {
                text = "বর্তমান অবস্থা: ${sipManager.currentRegStatus}"
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                setBackgroundResource(if (sipManager.isRegistered) R.drawable.bg_pill_status_ok else R.drawable.bg_pill_status_err)
                setTextColor(if (sipManager.isRegistered) 0xFF166534.toInt() else 0xFF991B1B.toInt())
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(10)
                    bottomMargin = dp(12)
                }
            }
            root.addView(statusTv)

            fun addModernField(label: String, hint: String, value: String, isPass: Boolean = false): EditText {
                val lbl = TextView(this).apply {
                    text = label
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(0xFF475569.toInt())
                    setPadding(dp(4), dp(4), 0, dp(4))
                }
                val et = EditText(this).apply {
                    this.hint = hint
                    setText(value)
                    setTextColor(0xFF0F172A.toInt())
                    setHintTextColor(0xFF94A3B8.toInt())
                    textSize = 14f
                    setBackgroundResource(R.drawable.bg_input_modern)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    isSingleLine = true
                    if (isPass) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(6)
                    }
                }
                root.addView(lbl)
                root.addView(et)
                return et
            }

            val etUser = addModernField("SIP ইউজারনেম / এক্সটেনশন *", "যেমন: 1001 বা 88096...", cfg["user"] ?: "")
            val etPass = addModernField("SIP পাসওয়ার্ড *", "পাসওয়ার্ড দিন", cfg["pass"] ?: "", true)
            val etDomain = addModernField("SIP সার্ভার / ডোমেইন *", "যেমন: sip.provider.com", cfg["domain"] ?: "")
            val etPort = addModernField("পোর্ট (ঐচ্ছিক)", "যেমন: 5060 বা 5061", cfg["port"] ?: "")
            val etProxy = addModernField("Outbound Proxy (ঐচ্ছিক)", "না থাকলে খালি রাখুন", cfg["proxy"] ?: "")

            val protoLbl = TextView(this).apply {
                text = "প্রোটোকল (Transport) *"
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(0xFF475569.toInt())
                setPadding(dp(4), dp(6), 0, dp(4))
            }
            root.addView(protoLbl)

            val protocols = arrayOf("UDP", "TCP", "TLS")
            val spinner = Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, protocols)
                setBackgroundResource(R.drawable.bg_input_modern)
                setPadding(dp(8), dp(4), dp(8), dp(4))
                val idx = protocols.indexOf((cfg["transport"] ?: "UDP").uppercase())
                if (idx >= 0) setSelection(idx)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)).apply {
                    bottomMargin = dp(14)
                }
            }
            root.addView(spinner)

            // Save & Clear Buttons
            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val btnSave = Button(this).apply {
                text = "কানেক্ট ও সেভ করুন"
                textSize = 14f
                isAllCaps = false
                setTextColor(Color.WHITE)
                setTypeface(null, Typeface.BOLD)
                setBackgroundResource(R.drawable.bg_btn_primary_pill)
                layoutParams = LinearLayout.LayoutParams(0, dp(46), 1.6f).apply { marginEnd = dp(8) }
                setOnClickListener {
                    val u = etUser.text.toString().trim()
                    val p = etPass.text.toString()
                    val dom = etDomain.text.toString().trim()
                    val port = etPort.text.toString().trim()
                    val prx = etProxy.text.toString().trim()
                    val tr = spinner.selectedItem.toString()
                    if (u.isEmpty() || dom.isEmpty()) {
                        Toast.makeText(this@MainActivity, "ইউজারনেম এবং ডোমেইন অবশ্যই দিতে হবে", Toast.LENGTH_SHORT).show()
                    } else {
                        sipManager.saveAndRegister(u, p, dom, port, tr, prx)
                        Toast.makeText(this@MainActivity, "SIP ($tr) কানেক্ট করা হচ্ছে...", Toast.LENGTH_SHORT).show()
                        dialog.dismiss()
                        openNativeSipHubDialog()
                    }
                }
            }
            val btnClear = Button(this).apply {
                text = "মুছুন"
                textSize = 13f
                isAllCaps = false
                setTextColor(0xFFDC2626.toInt())
                setTypeface(null, Typeface.BOLD)
                setBackgroundResource(R.drawable.bg_pill_status_err)
                layoutParams = LinearLayout.LayoutParams(0, dp(46), 0.7f)
                setOnClickListener {
                    sipManager.clearAccount()
                    Toast.makeText(this@MainActivity, "SIP অ্যাকাউন্ট মুছে ফেলা হয়েছে", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
            }
            btnRow.addView(btnSave)
            btnRow.addView(btnClear)
            root.addView(btnRow)

            dialog.setContentView(ScrollView(this).apply { addView(root) })
            dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.92).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
            dialog.show()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.javaScriptCanOpenWindowsAutomatically = true
        settings.setSupportMultipleWindows(false)
        settings.mediaPlaybackRequiresUserGesture = false
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.addJavascriptInterface(WebAppInterface(this), "AndroidDownload")
        webView.addJavascriptInterface(NativeSipBridge(), "AndroidSip")
        webView.addJavascriptInterface(NativeAudioBridge(), "AndroidAudio")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                return handleCustomUrl(request.url.toString())
            }

            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                hideSplashSmoothly()
                topProgress.visibility = View.GONE
                injectAppCallFixesJs(view)
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                super.onReceivedError(view, request, error)
                if (request.isForMainFrame) {
                    hideSplashSmoothly()
                    offlineOverlay.visibility = View.VISIBLE
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (newProgress < 100) {
                    topProgress.visibility = View.VISIBLE
                    topProgress.progress = newProgress
                } else {
                    topProgress.visibility = View.GONE
                    hideSplashSmoothly()
                }
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    val needsMic = request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                    val hasMic = ContextCompat.checkSelfPermission(
                        this@MainActivity, Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED

                    if (!needsMic || hasMic) {
                        request.grant(request.resources)
                    } else {
                        pendingWebPermissionRequest = request
                        permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                    }
                }
            }

            override fun onShowFileChooser(
                webView: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                fileUploadCallback?.onReceiveValue(null)
                fileUploadCallback = filePathCallback
                return try {
                    val intent = fileChooserParams.createIntent()
                    fileChooserLauncher.launch(intent)
                    true
                } catch (e: ActivityNotFoundException) {
                    fileUploadCallback = null
                    Toast.makeText(this@MainActivity, "ফাইল সিলেক্টর খোলা যায়নি", Toast.LENGTH_SHORT).show()
                    false
                }
            }
        }

        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            if (url.startsWith("blob:") || url.startsWith("data:")) {
                val js = """
                    (function(){
                      fetch('$url').then(r=>r.blob()).then(b=>{
                        var rd=new FileReader();
                        rd.onloadend=function(){
                          var b64=rd.result.split(',')[1];
                          var fn='quark_export_' + Date.now();
                          if(window.AndroidDownload){ window.AndroidDownload.saveBase64File(b64, fn, '$mimeType'); }
                        };
                        rd.readAsDataURL(b);
                      });
                    })();
                """.trimIndent()
                webView.evaluateJavascript(js, null)
            } else {
                try {
                    val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
                    val req = DownloadManager.Request(Uri.parse(url))
                    req.setMimeType(mimeType)
                    req.addRequestHeader("User-Agent", userAgent)
                    req.setTitle(fileName)
                    req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                    val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    dm.enqueue(req)
                    Toast.makeText(this, "ডাউনলোড শুরু হয়েছে: $fileName", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "ডাউনলোড করা যায়নি", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun injectAppCallFixesJs(view: WebView) {
        val js = """
            (function() {
              if (window.__quarkV82AppCallPatchApplied) return;
              window.__quarkV82AppCallPatchApplied = true;
              window._v82SpeakerOn = false;
              window._v82OutgoingOnline = true;

              // 1. Hook startRtcCall: track online/offline status & default to Earpiece
              if (typeof window.startRtcCall === 'function') {
                const _origStartCall = window.startRtcCall;
                window.startRtcCall = function(targetPeerId, targetName, targetSubId, targetIsOnline) {
                  window._v82OutgoingOnline = !!targetIsOnline;
                  window._v82SpeakerOn = false;
                  if (window.AndroidAudio) {
                    if (window.AndroidAudio.stopRingtone) window.AndroidAudio.stopRingtone();
                    if (window.AndroidAudio.setSpeakerphone) window.AndroidAudio.setSpeakerphone(false);
                  }
                  return _origStartCall.apply(this, arguments);
                };
              }

              // 2. Hook startRtcRingtone(isRingback):
              //    - isRingback=true (Outgoing): play Offline single beep OR Online heartbeat beep (NEVER incoming ringtone!)
              //    - isRingback=false (Incoming): play default ringtone + Over-the-App Full-Screen Pop-up
              window.startRtcRingtone = function(isRingback) {
                if (typeof window.stopRtcRingtone === 'function') {
                  try { window.stopRtcRingtone(); } catch(e) {}
                }
                if (isRingback) {
                  if (window.AndroidAudio) {
                    if (window.AndroidAudio.stopRingtone) window.AndroidAudio.stopRingtone();
                    if (window.AndroidAudio.setSpeakerphone) window.AndroidAudio.setSpeakerphone(false);
                    if (window.AndroidAudio.playOutgoingTone) {
                      window.AndroidAudio.playOutgoingTone(!!window._v82OutgoingOnline);
                    }
                  }
                } else {
                  if (window.AndroidAudio) {
                    if (window.AndroidAudio.stopOutgoingTone) window.AndroidAudio.stopOutgoingTone();
                    if (window.AndroidAudio.playDefaultRingtone) window.AndroidAudio.playDefaultRingtone();
                    if (window.AndroidAudio.showIncomingCallPopup) {
                      const nm = (document.getElementById('rtc-bar-name') && document.getElementById('rtc-bar-name').innerText) || 'শিক্ষক / অ্যাডমিন';
                      window.AndroidAudio.showIncomingCallPopup(nm);
                    }
                  }
                }
              };

              // 3. Hook stopRtcRingtone
              const _origStopRing = typeof window.stopRtcRingtone === 'function' ? window.stopRtcRingtone : null;
              window.stopRtcRingtone = function() {
                if (window.AndroidAudio) {
                  if (window.AndroidAudio.stopRingtone) window.AndroidAudio.stopRingtone();
                  if (window.AndroidAudio.stopOutgoingTone) window.AndroidAudio.stopOutgoingTone();
                  if (window.AndroidAudio.dismissIncomingCallPopup) window.AndroidAudio.dismissIncomingCallPopup();
                }
                if (_origStopRing) { try { _origStopRing(); } catch(e) {} }
              };

              // 4. Hook acceptRtcCall: force Earpiece when answering
              if (typeof window.acceptRtcCall === 'function') {
                const _origAccept = window.acceptRtcCall;
                window.acceptRtcCall = function() {
                  window._v82SpeakerOn = false;
                  if (window.AndroidAudio) {
                    if (window.AndroidAudio.stopRingtone) window.AndroidAudio.stopRingtone();
                    if (window.AndroidAudio.stopOutgoingTone) window.AndroidAudio.stopOutgoingTone();
                    if (window.AndroidAudio.dismissIncomingCallPopup) window.AndroidAudio.dismissIncomingCallPopup();
                    if (window.AndroidAudio.setSpeakerphone) window.AndroidAudio.setSpeakerphone(false);
                  }
                  return _origAccept.apply(this, arguments);
                };
              }

              // 5. Hook switchRtcAudioOutput: true native Earpiece <-> Loudspeaker toggle
              window.switchRtcAudioOutput = function() {
                window._v82SpeakerOn = !window._v82SpeakerOn;
                if (window.AndroidAudio && window.AndroidAudio.setSpeakerphone) {
                  window.AndroidAudio.setSpeakerphone(window._v82SpeakerOn);
                }
                if (typeof window.showToast === 'function') {
                  window.showToast(window._v82SpeakerOn ? 'লাউড স্পিকার চালু হয়েছে' : 'ইয়ারপিস (কানের স্পিকার) চালু হয়েছে');
                }
              };

              // 6. Hook cleanupRtcCall: stop all tones, dismiss popup, reset audio
              if (typeof window.cleanupRtcCall === 'function') {
                const _origCleanup = window.cleanupRtcCall;
                window.cleanupRtcCall = function() {
                  window._v82SpeakerOn = false;
                  if (window.AndroidAudio && window.AndroidAudio.resetAudioMode) {
                    window.AndroidAudio.resetAudioMode();
                  }
                  return _origCleanup.apply(this, arguments);
                };
              }
            })();
        """.trimIndent()
        view.evaluateJavascript(js, null)
    }

    private fun handleCustomUrl(url: String): Boolean {
        val lower = url.lowercase()

        if (lower.startsWith("sip:") || lower.startsWith("callto:")) {
            if (sipManager.hasSavedAccount()) {
                val ok = sipManager.makeCall(url)
                if (!ok) Toast.makeText(this, "সঠিক SIP নম্বর পাওয়া যায়নি", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "প্রথমে আপনার SIP অ্যাকাউন্ট (UDP/TCP/TLS) সেটআপ করুন", Toast.LENGTH_LONG).show()
                openNativeSipSettingsDialog()
            }
            return true
        }

        val isExternalApp = lower.startsWith("tel:") ||
            lower.startsWith("mailto:") ||
            lower.startsWith("whatsapp:") ||
            lower.contains("wa.me/") ||
            lower.contains("api.whatsapp.com") ||
            lower.contains("facebook.com/") ||
            lower.contains("fb.com/") ||
            lower.contains("youtube.com/") ||
            lower.contains("youtu.be/") ||
            lower.contains("drive.google.com/")

        if (isExternalApp) {
            return try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                true
            } catch (e: Exception) {
                Toast.makeText(this, "সংশ্লিষ্ট অ্যাপটি ফোনে পাওয়া যায়নি", Toast.LENGTH_SHORT).show()
                true
            }
        }
        return false
    }

    private fun hideSplashSmoothly() {
        if (splashHidden) return
        splashHidden = true
        splashOverlay.animate()
            .alpha(0f)
            .setDuration(350)
            .withEndAction { splashOverlay.visibility = View.GONE }
            .start()
    }

    private fun requestInitialPermissions() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    val now = System.currentTimeMillis()
                    if (now - lastBackPressedTime < 2000) {
                        moveTaskToBack(true)
                    } else {
                        lastBackPressedTime = now
                        Toast.makeText(this@MainActivity, "অ্যাপটি ব্যাকগ্রাউন্ডে রাখতে আবার ব্যাক চাপুন", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        })
    }

    override fun onDestroy() {
        stopPhoneDefaultRingtone()
        stopOutgoingBeepTone()
        dismissIncomingCallPopup()
        sipManager.destroy()
        super.onDestroy()
    }

    inner class NativeAudioBridge {
        @JavascriptInterface
        fun startBackgroundService() {
            runOnUiThread { startKeepAliveService() }
        }

        @JavascriptInterface
        fun stopBackgroundService() {
            runOnUiThread { stopKeepAliveService() }
        }

        @JavascriptInterface
        fun playDefaultRingtone() {
            startPhoneDefaultRingtone()
        }

        @JavascriptInterface
        fun stopRingtone() {
            stopPhoneDefaultRingtone()
        }

        @JavascriptInterface
        fun playOutgoingTone(isOnlineHeartbeat: Boolean) {
            startOutgoingBeepTone(isOnlineHeartbeat)
        }

        @JavascriptInterface
        fun stopOutgoingTone() {
            stopOutgoingBeepTone()
        }

        @JavascriptInterface
        fun showIncomingCallPopup(callerName: String) {
            showIncomingCallPopup(callerName, "কোয়ার্ক কোচিং — অ্যাপ-টু-অ্যাপ ভয়েস কল")
        }

        @JavascriptInterface
        fun dismissIncomingCallPopup() {
            dismissIncomingCallPopup()
        }

        @JavascriptInterface
        fun setSpeakerphone(enabled: Boolean) {
            setCallAudioRoute(enabled)
        }

        @JavascriptInterface
        fun setMicrophoneMute(muted: Boolean) {
            runOnUiThread {
                try {
                    audioManager.isMicrophoneMute = muted
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun resetAudioMode() {
            stopOutgoingBeepTone()
            stopPhoneDefaultRingtone()
            dismissIncomingCallPopup()
            resetCallAudioRoute()
        }
    }

    inner class NativeSipBridge {
        @JavascriptInterface
        fun openSettings() {
            openNativeSipSettingsDialog()
        }

        @JavascriptInterface
        fun saveAndRegister(user: String, pass: String, domain: String, port: String, transport: String, proxy: String) {
            runOnUiThread {
                sipManager.saveAndRegister(user, pass, domain, port, transport, proxy)
                Toast.makeText(this@MainActivity, "SIP ($transport) কানেক্ট করা হচ্ছে...", Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        fun clearAccount() {
            runOnUiThread {
                sipManager.clearAccount()
                Toast.makeText(this@MainActivity, "SIP অ্যাকাউন্ট মুছে ফেলা হয়েছে", Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        fun getStatus(): String {
            return sipManager.currentRegStatus
        }

        @JavascriptInterface
        fun isRegistered(): Boolean {
            return sipManager.isRegistered
        }

        @JavascriptInterface
        fun call(number: String) {
            runOnUiThread {
                if (sipManager.hasSavedAccount()) {
                    val ok = sipManager.makeCall(number)
                    if (!ok) Toast.makeText(this@MainActivity, "সঠিক নম্বর দিন", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@MainActivity, "প্রথমে সেটিংস ট্যাব থেকে SIP অ্যাকাউন্ট যুক্ত করুন", Toast.LENGTH_LONG).show()
                    openNativeSipSettingsDialog()
                }
            }
        }
    }

    class WebAppInterface(private val context: Context) {
        @JavascriptInterface
        fun saveBase64File(base64Data: String, fileName: String, mimeType: String) {
            try {
                val ext = when {
                    mimeType.contains("spreadsheet") || mimeType.contains("excel") -> ".xlsx"
                    mimeType.contains("json") -> ".json"
                    mimeType.contains("png") -> ".png"
                    mimeType.contains("pdf") -> ".pdf"
                    mimeType.contains("csv") -> ".csv"
                    else -> ""
                }
                val finalName = if (fileName.contains(".")) fileName else "$fileName$ext"
                val bytes = Base64.decode(base64Data, Base64.DEFAULT)
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!dir.exists()) dir.mkdirs()
                val outFile = File(dir, finalName)
                FileOutputStream(outFile).use { it.write(bytes) }
                (context as? AppCompatActivity)?.runOnUiThread {
                    Toast.makeText(context, "ডাউনলোড সম্পন্ন: Downloads/$finalName", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                (context as? AppCompatActivity)?.runOnUiThread {
                    Toast.makeText(context, "ফাইল সেভ করা যায়নি", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
