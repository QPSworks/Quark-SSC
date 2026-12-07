package com.quarkcoaching.ssc2027

import android.content.Context
import org.linphone.core.Account
import org.linphone.core.AudioDevice
import org.linphone.core.Call
import org.linphone.core.Core
import org.linphone.core.CoreListenerStub
import org.linphone.core.Factory
import org.linphone.core.RegistrationState
import org.linphone.core.TransportType

class SipManager(
    private val context: Context,
    private val onRegChanged: (state: String, isOk: Boolean, message: String) -> Unit,
    private val onCallChanged: (state: String, remoteLabel: String, isIncoming: Boolean, isActive: Boolean) -> Unit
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
                    onCallChanged("ইনকামিং SIP কল...", remote, true, false)
                }
                Call.State.OutgoingInit, Call.State.OutgoingProgress, Call.State.OutgoingRinging -> {
                    onCallChanged("রিং হচ্ছে...", remote, false, true)
                }
                Call.State.Connected, Call.State.StreamsRunning -> {
                    onCallChanged("সংযুক্ত", remote, false, true)
                }
                Call.State.End, Call.State.Released, Call.State.Error -> {
                    speakerEnabled = false
                    onCallChanged("কল শেষ", remote, false, false)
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

            // Critical NAT & mobile network fixes for BD ISPs / mobile data
            c.isIpv6Enabled = false
            c.isAutoIterateEnabled = true
            c.isNetworkReachable = true
            c.config.setBool("sip", "verify_server_certs", false)
            c.config.setBool("sip", "verify_server_cn", false)
            c.config.setBool("sip", "rport", true)
            c.config.setInt("sip", "keepalive_period", 25000)

            // Bind UDP, TCP, and TLS on random local ports before start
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
        val transportStr = prefs.getString(K_TRANSPORT, "UDP")?.uppercase() ?: "UDP"
        val proxy = prefs.getString(K_PROXY, "")?.trim().orEmpty()

        if (username.isEmpty() || rawDomain.isEmpty()) return

        val pureDomain = if (rawDomain.contains(":")) rawDomain.substringBefore(":") else rawDomain
        val effectivePort = when {
            rawPort.isNotEmpty() -> rawPort
            rawDomain.contains(":") -> rawDomain.substringAfter(":")
            else -> ""
        }

        try {
            c.isNetworkReachable = true
            c.clearAllAuthInfo()
            c.clearAccounts()

            val factory = Factory.instance()
            val transportType = when (transportStr) {
                "TCP" -> TransportType.Tcp
                "TLS" -> TransportType.Tls
                else -> TransportType.Udp
            }

            // Null realm & domain allows matching any SIP server realm cleanly
            val authInfo = factory.createAuthInfo(username, null, password, null, null, null, null)
            val accountParams = c.createAccountParams()

            val identity = factory.createAddress("sip:$username@$pureDomain")
            accountParams.identityAddress = identity

            val serverHost = if (effectivePort.isNotEmpty()) "$pureDomain:$effectivePort" else pureDomain
            val serverAddress = factory.createAddress("sip:$serverHost")
            serverAddress?.transport = transportType
            accountParams.serverAddress = serverAddress
            accountParams.expires = 300

            if (proxy.isNotEmpty()) {
                val proxyClean = proxy.replace("sip:", "", ignoreCase = true).trim()
                val proxyAddr = factory.createAddress("sip:$proxyClean")
                proxyAddr?.transport = transportType
                if (proxyAddr != null) {
                    accountParams.setRoutesAddresses(arrayOf(proxyAddr))
                    accountParams.isOutboundProxyEnabled = true
                }
            } else {
                accountParams.isOutboundProxyEnabled = false
            }

            accountParams.isRegisterEnabled = true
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

    fun toggleSpeaker(): Boolean {
        val c = core ?: return false
        val call = c.currentCall ?: return false
        speakerEnabled = !speakerEnabled
        val targetType = if (speakerEnabled) AudioDevice.Type.Speaker else AudioDevice.Type.Earpiece
        val device = c.audioDevices.firstOrNull { it.type == targetType }
        if (device != null) {
            call.outputAudioDevice = device
        }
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
