package com.quarkcoaching.ssc2027

import android.content.Context
import org.linphone.core.Account
import org.linphone.core.AudioDevice
import org.linphone.core.Call
import org.linphone.core.Core
import org.linphone.core.CoreListenerStub
import org.linphone.core.Factory
import org.linphone.core.RegistrationState

class SipManager(
    private val context: Context,
    private val onRegChanged: (state: String, isOk: Boolean, message: String) -> Unit,
    private val onCallChanged: (state: String, remoteLabel: String, isIncoming: Boolean, isOutgoing: Boolean, isConnected: Boolean) -> Unit
) {
    companion object {
        private const val PREF_NAME = "quark_native_sip_v1"
        private const val K_USER = "sip_user"
        private const val K_PASS = "sip_pass"
        private const val K_DOMAIN = "sip_domain"
        private const val K_PORT = "sip_port"
        private const val K_TRANSPORT = "sip_transport"
        private const val K_PROXY = "sip_proxy"
    }

    private val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private var core: Core? = null
    private var speakerEnabled = false

    var currentRegStatus: String = "সংযুক্ত নয়"
        private set
    var isRegistered: Boolean = false
        private set

    private val coreListener = object : CoreListenerStub() {
        override fun onAccountRegistrationStateChanged(
            core: Core,
            account: Account,
            state: RegistrationState?,
            message: String
        ) {
            when (state) {
                RegistrationState.Ok -> {
                    isRegistered = true
                    currentRegStatus = "অনলাইন (রেজিস্টার্ড)"
                    onRegChanged("ok", true, currentRegStatus)
                }
                RegistrationState.Progress -> {
                    isRegistered = false
                    currentRegStatus = "কানেক্ট হচ্ছে..."
                    onRegChanged("progress", false, currentRegStatus)
                }
                RegistrationState.Failed -> {
                    isRegistered = false
                    currentRegStatus = "ব্যর্থ: $message"
                    onRegChanged("failed", false, currentRegStatus)
                }
                RegistrationState.Cleared, RegistrationState.None -> {
                    isRegistered = false
                    currentRegStatus = "ডিসকানেক্টেড"
                    onRegChanged("none", false, currentRegStatus)
                }
                else -> {}
            }
        }

        override fun onCallStateChanged(
            core: Core,
            call: Call,
            state: Call.State?,
            message: String
        ) {
            val remote = call.remoteAddress?.username
                ?: call.remoteAddress?.displayName
                ?: call.remoteAddress?.asStringUriOnly()
                ?: "অজানা নম্বর"

            when (state) {
                Call.State.IncomingReceived -> {
                    onCallChanged("ইনকামিং SIP কল...", remote, true, false, false)
                }
                Call.State.OutgoingInit, Call.State.OutgoingProgress -> {
                    onCallChanged("কানেক্ট হচ্ছে...", remote, false, true, false)
                }
                Call.State.OutgoingRinging -> {
                    onCallChanged("রিং হচ্ছে...", remote, false, true, false)
                }
                Call.State.Connected, Call.State.StreamsRunning -> {
                    applyLinphoneSpeaker(speakerEnabled)
                    onCallChanged("সংযুক্ত", remote, false, false, true)
                }
                Call.State.End, Call.State.Released, Call.State.Error -> {
                    speakerEnabled = false
                    onCallChanged("কল শেষ", remote, false, false, false)
                }
                else -> {}
            }
        }
    }

    fun initCore() {
        if (core != null) return
        try {
            val factory = Factory.instance()
            factory.setDebugMode(false, "QuarkSIP")
            val c = factory.createCore(null, null, context)

            c.isIpv6Enabled = false
            c.isAutoIterateEnabled = true
            c.isNetworkReachable = true
            c.config.setBool("sip", "verify_server_certs", false)
            c.config.setBool("sip", "verify_server_cn", false)
            c.config.setBool("sip", "rport", true)
            c.config.setInt("sip", "keepalive_period", 25000)

            val transports = c.transports
            transports.udpPort = -1
            transports.tcpPort = -1
            transports.tlsPort = -1
            c.transports = transports

            c.addListener(coreListener)
            c.start()
            core = c

            if (hasSavedAccount()) {
                registerSavedAccount()
            }
        } catch (e: Exception) {
            currentRegStatus = "ইঞ্জিন এরর: ${e.localizedMessage}"
            onRegChanged("failed", false, currentRegStatus)
        }
    }

    fun hasSavedAccount(): Boolean {
        val u = prefs.getString(K_USER, "")?.trim().orEmpty()
        val d = prefs.getString(K_DOMAIN, "")?.trim().orEmpty()
        return u.isNotEmpty() && d.isNotEmpty()
    }

    fun getSavedConfig(): Map<String, String> = mapOf(
        "user" to (prefs.getString(K_USER, "") ?: ""),
        "pass" to (prefs.getString(K_PASS, "") ?: ""),
        "domain" to (prefs.getString(K_DOMAIN, "") ?: ""),
        "port" to (prefs.getString(K_PORT, "") ?: ""),
        "transport" to (prefs.getString(K_TRANSPORT, "UDP") ?: "UDP"),
        "proxy" to (prefs.getString(K_PROXY, "") ?: "")
    )

    fun saveAndRegister(
        username: String,
        password: String,
        domain: String,
        port: String,
        transport: String,
        proxy: String
    ) {
        prefs.edit()
            .putString(K_USER, username.trim())
            .putString(K_PASS, password)
            .putString(K_DOMAIN, domain.trim())
            .putString(K_PORT, port.trim())
            .putString(K_TRANSPORT, transport.uppercase())
            .putString(K_PROXY, proxy.trim())
            .apply()
        registerSavedAccount()
    }

    fun clearAccount() {
        prefs.edit().clear().apply()
        core?.clearAllAuthInfo()
        core?.clearAccounts()
        isRegistered = false
        currentRegStatus = "সংযুক্ত নয়"
        onRegChanged("none", false, currentRegStatus)
    }

    fun registerSavedAccount() {
        val c = core ?: return
        val username = prefs.getString(K_USER, "")?.trim().orEmpty()
        val password = prefs.getString(K_PASS, "").orEmpty()
        val rawDomain = prefs.getString(K_DOMAIN, "")?.trim()
            ?.replace("sip:", "", ignoreCase = true)
            ?.replace("http://", "", ignoreCase = true)
            ?.replace("https://", "", ignoreCase = true)
            ?.trimEnd('/')
            .orEmpty()
        val rawPort = prefs.getString(K_PORT, "")?.trim().orEmpty()
        val transport = (prefs.getString(K_TRANSPORT, "UDP") ?: "UDP").lowercase().ifBlank { "udp" }
        val rawProxy = prefs.getString(K_PROXY, "")?.trim()
            ?.replace("http://", "", ignoreCase = true)
            ?.replace("https://", "", ignoreCase = true)
            ?.trimEnd('/')
            .orEmpty()

        if (username.isEmpty() || rawDomain.isEmpty()) return

        val pureDomain = if (rawDomain.contains(":")) rawDomain.substringBefore(":") else rawDomain
        val port = when {
            rawPort.isNotEmpty() -> rawPort
            rawDomain.contains(":") -> rawDomain.substringAfter(":")
            else -> if (transport == "tls") "5061" else "5060"
        }

        try {
            c.isNetworkReachable = true
            c.clearAllAuthInfo()
            c.clearAccounts()

            val factory = Factory.instance()

            // Exact proven CallerX registration pattern for Alaap Cloud & multi-tenant IPPBX:
            // Identity = sip:user@domain, ServerAddress = proxy (when provided) with ;transport=...
            val authInfo = factory.createAuthInfo(username, null, password, null, null, pureDomain)
            val accountParams = c.createAccountParams()
            val identity = factory.createAddress("sip:$username@$pureDomain") ?: return

            val serverStr = when {
                rawProxy.isNotBlank() -> {
                    val px = rawProxy.trim()
                    val base = if (px.startsWith("sip:", ignoreCase = true)) px else "sip:$px"
                    if (base.contains(";transport=", ignoreCase = true)) base else "$base;transport=$transport"
                }
                else -> "sip:$pureDomain:$port;transport=$transport"
            }
            val serverAddress = factory.createAddress(serverStr) ?: return

            accountParams.identityAddress = identity
            accountParams.serverAddress = serverAddress
            accountParams.isRegisterEnabled = true
            accountParams.expires = 120

            try {
                val nat = (c.natPolicy ?: c.createNatPolicy()).apply {
                    isStunEnabled = true
                    isIceEnabled = true
                    stunServer = "stun.l.google.com:19302"
                }
                accountParams.natPolicy = nat
            } catch (_: Exception) {}

            c.addAuthInfo(authInfo)
            val account = c.createAccount(accountParams)
            c.addAccount(account)
            c.defaultAccount = account
            c.refreshRegisters()
        } catch (e: Exception) {
            currentRegStatus = "কনফিগ এরর: ${e.localizedMessage}"
            onRegChanged("failed", false, currentRegStatus)
        }
    }

    fun makeCall(rawTarget: String): Boolean {
        val c = core ?: return false
        val cleaned = rawTarget
            .replace("sip:", "", ignoreCase = true)
            .replace("callto:", "", ignoreCase = true)
            .replace("tel:", "", ignoreCase = true)
            .trim()
        if (cleaned.isEmpty()) return false

        speakerEnabled = false
        val rawDomain = prefs.getString(K_DOMAIN, "")?.trim().orEmpty()
        val pureDomain = if (rawDomain.contains(":")) rawDomain.substringBefore(":") else rawDomain
        val uri = if (cleaned.contains("@")) "sip:$cleaned" else "sip:$cleaned@$pureDomain"
        val remoteAddress = c.interpretUrl(uri) ?: return false
        val params = c.createCallParams(null) ?: return false
        params.isAudioEnabled = true
        params.isVideoEnabled = false
        c.inviteAddressWithParams(remoteAddress, params)
        return true
    }

    fun acceptIncomingCall() {
        speakerEnabled = false
        val call = core?.currentCall ?: core?.calls?.firstOrNull() ?: return
        val params = core?.createCallParams(call)
        if (params != null) {
            params.isAudioEnabled = true
            params.isVideoEnabled = false
            call.acceptWithParams(params)
        } else {
            call.accept()
        }
    }

    fun hangUp() {
        val c = core ?: return
        if (c.callsNb > 0) {
            val call = c.currentCall ?: c.calls.firstOrNull()
            call?.terminate()
        }
    }

    fun toggleMute(): Boolean {
        val c = core ?: return false
        c.isMicEnabled = !c.isMicEnabled
        return !c.isMicEnabled
    }

    fun applyLinphoneSpeaker(enabled: Boolean) {
        speakerEnabled = enabled
        val c = core ?: return
        val call = c.currentCall ?: return
        val targetType = if (enabled) AudioDevice.Type.Speaker else AudioDevice.Type.Earpiece
        val device = c.audioDevices.firstOrNull { it.type == targetType }
        if (device != null) {
            call.outputAudioDevice = device
        }
    }

    fun toggleSpeaker(): Boolean {
        speakerEnabled = !speakerEnabled
        applyLinphoneSpeaker(speakerEnabled)
        return speakerEnabled
    }

    fun sendDtmf(digit: Char) {
        core?.currentCall?.sendDtmf(digit)
    }

    fun destroy() {
        try {
            core?.removeListener(coreListener)
            core?.stop()
            core = null
        } catch (_: Exception) {}
    }
}
