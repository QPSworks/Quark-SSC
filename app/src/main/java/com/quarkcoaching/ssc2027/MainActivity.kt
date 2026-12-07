package com.quarkcoaching.ssc2027

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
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

    private lateinit var sipManager: SipManager
    private lateinit var audioManager: AudioManager
    private var defaultRingtone: Ringtone? = null
    private var isVibrating = false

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

        setupNativeSip()
        findViewById<Button>(R.id.btnFloatingSip).setOnClickListener { openNativeSipHubDialog() }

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

    private fun setupNativeSip() {
        sipManager = SipManager(
            context = this,
            onRegChanged = { _, isOk, message ->
                runOnUiThread {
                    val safeMsg = message.replace("'", "\'")
                    webView.evaluateJavascript(
                        "if(window.updateNativeSipBadge){window.updateNativeSipBadge($isOk, '$safeMsg');}",
                        null
                    )
                }
            },
            onCallChanged = { status, remote, isIncoming, isActive ->
                runOnUiThread {
                    if (isIncoming) {
                        startPhoneDefaultRingtone()
                    } else {
                        stopPhoneDefaultRingtone()
                    }
                    if (isIncoming || isActive) {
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
            btnSipSpeaker.text = if (spk) "ইয়ারপিস" else "স্পিকার"
        }
    }

    private fun openNativeSipHubDialog() {
        runOnUiThread {
            val d = resources.displayMetrics.density
            val pad = (14 * d).toInt()
            val root = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad / 2, pad, pad / 2)
            }

            val statusTv = TextView(this).apply {
                text = "SIP স্ট্যাটাস: ${sipManager.currentRegStatus}"
                textSize = 13f
                setPadding(0, 0, 0, (10 * d).toInt())
                setTextColor(if (sipManager.isRegistered) 0xFF15803D.toInt() else 0xFFB91C1C.toInt())
            }
            root.addView(statusTv)

            val displayRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val etNum = EditText(this).apply {
                hint = "নম্বর তুলুন (যেমন: 017...)"
                textSize = 18f
                gravity = Gravity.CENTER
                inputType = InputType.TYPE_CLASS_PHONE
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val btnBack = Button(this).apply {
                text = "⌫"
                textSize = 16f
                setOnClickListener {
                    val cur = etNum.text.toString()
                    if (cur.isNotEmpty()) etNum.setText(cur.substring(0, cur.length - 1))
                }
            }
            displayRow.addView(etNum)
            displayRow.addView(btnBack)
            root.addView(displayRow)

            val grid = GridLayout(this).apply {
                columnCount = 3
                rowCount = 4
                setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
            }
            val keys = arrayOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "0", "#")
            for (k in keys) {
                val btn = Button(this).apply {
                    text = k
                    textSize = 18f
                    setOnClickListener { etNum.append(k) }
                }
                val lp = GridLayout.LayoutParams().apply {
                    width = 0
                    height = (48 * d).toInt()
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins((3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt())
                }
                grid.addView(btn, lp)
            }
            root.addView(grid)

            AlertDialog.Builder(this)
                .setTitle("SIP ডায়ালার ও সেটিংস")
                .setView(ScrollView(this).apply { addView(root) })
                .setPositiveButton("📞 SIP কল করুন") { _, _ ->
                    val target = etNum.text.toString().trim()
                    if (target.isEmpty()) {
                        Toast.makeText(this, "কল করার জন্য নম্বর তুলুন", Toast.LENGTH_SHORT).show()
                    } else if (!sipManager.hasSavedAccount()) {
                        Toast.makeText(this, "প্রথমে SIP সেটিংস যুক্ত করুন", Toast.LENGTH_LONG).show()
                        openNativeSipSettingsDialog()
                    } else {
                        val ok = sipManager.makeCall(target)
                        if (!ok) Toast.makeText(this, "কল শুরু করা যায়নি", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNeutralButton("⚙ SIP সেটিংস (UDP/TCP/TLS)") { _, _ ->
                    openNativeSipSettingsDialog()
                }
                .setNegativeButton("বন্ধ", null)
                .show()
        }
    }

    private fun openNativeSipSettingsDialog() {
        runOnUiThread {
            val cfg = sipManager.getSavedConfig()
            val pad = (16 * resources.displayMetrics.density).toInt()
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad / 2, pad, pad / 2)
            }

            val statusTv = TextView(this).apply {
                text = "বর্তমান অবস্থা: ${sipManager.currentRegStatus}"
                textSize = 13f
                setPadding(0, 0, 0, 12)
            }
            container.addView(statusTv)

            fun addField(hint: String, value: String, isPass: Boolean = false): EditText {
                val et = EditText(this).apply {
                    this.hint = hint
                    setText(value)
                    if (isPass) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
                container.addView(et)
                return et
            }

            val etUser = addField("SIP ইউজারনেম / এক্সটেনশন (যেমন: 1001)", cfg["user"] ?: "")
            val etPass = addField("SIP পাসওয়ার্ড", cfg["pass"] ?: "", true)
            val etDomain = addField("SIP সার্ভার / ডোমেইন (যেমন: sip.provider.com)", cfg["domain"] ?: "")
            val etPort = addField("পোর্ট (ঐচ্ছিক, যেমন: 5060 বা 5061)", cfg["port"] ?: "")
            val etProxy = addField("Outbound Proxy (ঐচ্ছিক)", cfg["proxy"] ?: "")

            val protoLbl = TextView(this).apply {
                text = "প্রোটোকল নির্বাচন করুন (UDP / TCP / TLS):"
                textSize = 12f
                setPadding(0, 8, 0, 4)
            }
            container.addView(protoLbl)

            val protocols = arrayOf("UDP", "TCP", "TLS")
            val spinner = Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, protocols)
                val idx = protocols.indexOf((cfg["transport"] ?: "UDP").uppercase())
                if (idx >= 0) setSelection(idx)
            }
            container.addView(spinner)

            AlertDialog.Builder(this)
                .setTitle("বিল্ট-ইন SIP অ্যাকাউন্ট (UDP/TCP/TLS)")
                .setView(ScrollView(this).apply { addView(container) })
                .setPositiveButton("কানেক্ট ও সেভ") { _, _ ->
                    val u = etUser.text.toString().trim()
                    val p = etPass.text.toString()
                    val d = etDomain.text.toString().trim()
                    val port = etPort.text.toString().trim()
                    val prx = etProxy.text.toString().trim()
                    val tr = spinner.selectedItem.toString()
                    if (u.isEmpty() || d.isEmpty()) {
                        Toast.makeText(this, "ইউজারনেম এবং ডোমেইন অবশ্যই দিতে হবে", Toast.LENGTH_SHORT).show()
                    } else {
                        sipManager.saveAndRegister(u, p, d, port, tr, prx)
                        Toast.makeText(this, "SIP ($tr) কানেক্ট করা হচ্ছে...", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNeutralButton("মুছুন") { _, _ ->
                    sipManager.clearAccount()
                    Toast.makeText(this, "SIP অ্যাকাউন্ট মুছে ফেলা হয়েছে", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("বাতিল", null)
                .show()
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
        fun setSpeakerphone(enabled: Boolean) {
            runOnUiThread {
                try {
                    audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                    @Suppress("DEPRECATION")
                    audioManager.isSpeakerphoneOn = enabled
                } catch (_: Exception) {}
            }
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
            runOnUiThread {
                try {
                    audioManager.isMicrophoneMute = false
                    @Suppress("DEPRECATION")
                    audioManager.isSpeakerphoneOn = false
                    audioManager.mode = AudioManager.MODE_NORMAL
                } catch (_: Exception) {}
            }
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
