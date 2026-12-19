package org.museswitcher.android.data

import android.content.Context
import android.net.VpnService
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import java.io.BufferedReader
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * VPN WireGuard di dalam aplikasi, diadaptasi dari moccalatte/muse-deck
 * (MIT, Copyright (c) 2026 Muse Deck contributors) atas perintah
 * Baginda Raja 2026-12-20: "ambil vpn dalam apk nya sama setting
 * wireguard nya".
 *
 * Yang diambil dari muse-deck Android:
 * - TunnelManager: satu tunnel global GoBackend (library resmi
 *   WireGuard), config runtime hasil buildRuntimeConf.
 * - WgConfParser.buildRuntimeConf: IncludedApplications SELALU
 *   disuntikkan package aplikasi ini saja (kunci bawaan file dibuang),
 *   jadi hanya trafik aplikasi ini yang masuk tunnel; IP aplikasi
 *   lain di HP tidak berubah. Kunci script/routing berbahaya ditolak.
 * - VpnState: state machine fail-closed — CONNECTING/FAILED memblokir
 *   muatan, tidak pernah diam-diam bocor ke IP asli.
 * - IpProbe: bukti IP publik berubah sebelum status boleh CONNECTED.
 */

enum class VpnRouteStatus { DIRECT, CONNECTING, CONNECTED, FAILED }

data class VpnRouteState(
    val status: VpnRouteStatus = VpnRouteStatus.DIRECT,
    /** "warp" atau id akun pemilik profil .conf. */
    val profileId: String? = null,
    val profileName: String? = null,
    val ipBefore: String? = null,
    val ipNow: String? = null,
    val message: String = "VPN mati — memakai IP asli.",
    val generation: Long = 0,
) {
    val blocked: Boolean
        get() = status == VpnRouteStatus.CONNECTING || status == VpnRouteStatus.FAILED
    val desired: Boolean
        get() = status != VpnRouteStatus.DIRECT
}

sealed interface VpnRouteEvent {
    data class ConnectStart(val profileId: String, val profileName: String, val ipBefore: String?) : VpnRouteEvent
    data class ConnectOk(val ipNow: String) : VpnRouteEvent
    data class ConnectFail(val message: String) : VpnRouteEvent
    data class GoDirect(val ipNow: String?) : VpnRouteEvent
}

fun vpnTransition(state: VpnRouteState, event: VpnRouteEvent): VpnRouteState = when (event) {
    is VpnRouteEvent.ConnectStart -> state.copy(
        status = VpnRouteStatus.CONNECTING,
        profileId = event.profileId,
        profileName = event.profileName,
        ipBefore = event.ipBefore ?: state.ipBefore,
        ipNow = null,
        message = "Menyambung… muatan diblokir sementara supaya IP asli tidak bocor.",
        generation = state.generation + 1,
    )
    is VpnRouteEvent.ConnectOk ->
        if (state.status != VpnRouteStatus.CONNECTING) state else state.copy(
            status = VpnRouteStatus.CONNECTED,
            ipNow = event.ipNow,
            message = "VPN terhubung. Semua akun memakai IP ini.",
        )
    is VpnRouteEvent.ConnectFail ->
        if (state.status != VpnRouteStatus.CONNECTING &&
            state.status != VpnRouteStatus.CONNECTED
        ) {
            state
        } else {
            state.copy(
                status = VpnRouteStatus.FAILED,
                ipNow = null,
                message = event.message.ifBlank { "Gagal menyambung." },
            )
        }
    is VpnRouteEvent.GoDirect -> state.copy(
        status = VpnRouteStatus.DIRECT,
        profileId = null,
        profileName = null,
        ipBefore = null,
        ipNow = event.ipNow,
        message = "VPN mati — memakai IP asli.",
        generation = state.generation + 1,
    )
}

/** Probe IP publik dari dalam aplikasi (adaptasi IpProbe muse-deck). */
object IpProbe {
    private val ENDPOINTS = listOf(
        "https://api.ipify.org",
        "https://api64.ipify.org",
        "https://icanhazip.com",
    )
    private val IP_RE = Regex("^[0-9a-fA-F:.]{3,45}$")

    /** Panggil dari thread latar. Null bila semua endpoint gagal. */
    fun fetchPublicIp(timeoutMs: Int = 8_000): String? {
        for (endpoint in ENDPOINTS) {
            try {
                val conn = URL(endpoint).openConnection() as HttpURLConnection
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", "MuseSwitcherIndo")
                conn.inputStream.bufferedReader().use { reader ->
                    val body = reader.readText().trim()
                    if (IP_RE.matches(body)) return body
                }
            } catch (_: Exception) {
                // Coba endpoint cadangan berikutnya.
            }
        }
        return null
    }
}

/**
 * Bangun config runtime dari teks .conf (adaptasi buildRuntimeConf
 * muse-deck): kunci Included/ExcludedApplications bawaan file dibuang,
 * IncludedApplications package ini disuntikkan, kunci script/routing
 * berbahaya ditolak. Hasil mengandung PrivateKey — jangan ditampilkan.
 */
object WgRuntimeConf {
    private val DANGEROUS = setOf("preup", "postup", "predown", "postdown", "table", "saveconfig")
    private val STRIPPED = setOf("includedapplications", "excludedapplications")
    private val IFACE_KEYS = setOf("privatekey", "address", "dns", "mtu", "listenport")
    private val PEER_KEYS = setOf(
        "publickey", "presharedkey", "allowedips", "endpoint", "persistentkeepalive",
    )

    fun build(confText: String, ownPackage: String): String {
        require(ownPackage.matches(Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$"))) {
            "Nama package tidak valid."
        }
        val iface = LinkedHashMap<String, String>()
        val peer = LinkedHashMap<String, String>()
        var section = ""
        var ifaceCount = 0
        var peerCount = 0
        for (rawLine in confText.lines()) {
            val line = rawLine.substringBefore('#').substringBefore(';').trim()
            if (line.isEmpty()) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.trim('[', ']').trim().lowercase()
                when (section) {
                    "interface" -> ifaceCount++
                    "peer" -> peerCount++
                    else -> throw IllegalStateException(
                        "Bagian [$section] tidak dikenal. Config WireGuard hanya [Interface]/[Peer]."
                    )
                }
                continue
            }
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim().lowercase()
            val value = line.substring(eq + 1).trim()
            if (key in DANGEROUS) {
                throw IllegalStateException(
                    "Baris \"$key\" ditolak demi keamanan (perintah script/routing " +
                        "tidak boleh ditanam dari file)."
                )
            }
            if (key in STRIPPED) continue
            when (section) {
                "interface" -> {
                    if (key !in IFACE_KEYS) {
                        throw IllegalStateException("Kunci \"$key\" di [Interface] tidak dikenal/ditolak.")
                    }
                    iface[key] = value
                }
                "peer" -> {
                    if (key !in PEER_KEYS) {
                        throw IllegalStateException("Kunci \"$key\" di [Peer] tidak dikenal/ditolak.")
                    }
                    peer[key] = value
                }
            }
        }
        if (ifaceCount != 1 || peerCount != 1) {
            throw IllegalStateException(
                "Config harus punya tepat satu [Interface] dan satu [Peer]."
            )
        }
        fun wajib(map: Map<String, String>, key: String, label: String): String =
            map[key]?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("Config tidak punya $label.")
        val sb = StringBuilder()
        sb.appendLine("[Interface]")
        sb.appendLine("PrivateKey = ${wajib(iface, "privatekey", "PrivateKey")}")
        sb.appendLine("Address = ${wajib(iface, "address", "Address")}")
        iface["dns"]?.takeIf { it.isNotBlank() }?.let { sb.appendLine("DNS = $it") }
        iface["mtu"]?.takeIf { it.isNotBlank() }?.let { sb.appendLine("MTU = $it") }
        sb.appendLine("IncludedApplications = $ownPackage")
        sb.appendLine()
        sb.appendLine("[Peer]")
        sb.appendLine("PublicKey = ${wajib(peer, "publickey", "PublicKey")}")
        peer["presharedkey"]?.takeIf { it.isNotBlank() }
            ?.let { sb.appendLine("PresharedKey = $it") }
        sb.appendLine("AllowedIPs = ${wajib(peer, "allowedips", "AllowedIPs")}")
        sb.appendLine("Endpoint = ${wajib(peer, "endpoint", "Endpoint")}")
        sb.appendLine(
            "PersistentKeepalive = ${peer["persistentkeepalive"]?.takeIf { it.isNotBlank() } ?: "25"}"
        )
        return sb.toString()
    }
}

/**
 * Satu tunnel global untuk seluruh aplikasi (adaptasi TunnelManager
 * muse-deck). WARP dan profil .conf memakai tunnel yang sama —
 * menyalakan satu menggantikan yang lain.
 */
object TunnelManager {
    @Volatile
    private var backend: GoBackend? = null

    @Volatile
    var tunnelState: Tunnel.State = Tunnel.State.DOWN
        private set

    var onTunnelStateChanged: ((Tunnel.State) -> Unit)? = null

    private val tunnel = object : Tunnel {
        override fun getName(): String = "museswitcher"
        override fun onStateChange(newState: Tunnel.State) {
            tunnelState = newState
            onTunnelStateChanged?.invoke(newState)
        }
    }

    private fun backend(context: Context): GoBackend =
        backend ?: GoBackend(context.applicationContext).also { backend = it }

    fun prepareIntent(context: Context) = VpnService.prepare(context)

    fun isUp(): Boolean = tunnelState == Tunnel.State.UP

    /** Nyalakan tunnel dari teks .conf mentah. Thread latar. */
    fun start(context: Context, confText: String) {
        val runtime = WgRuntimeConf.build(confText, context.packageName)
        val config = try {
            Config.parse(BufferedReader(StringReader(runtime)))
        } catch (e: Exception) {
            throw IllegalStateException(
                "Config ditolak mesin WireGuard: ${e.message ?: "format tidak dikenal"}. " +
                    "Impor ulang file .conf-nya."
            )
        }
        try {
            backend(context).setState(tunnel, Tunnel.State.UP, config)
        } catch (e: Exception) {
            throw IllegalStateException(
                "Tunnel gagal dinyalakan: ${e.message ?: "alasan tidak dikenal"}. " +
                    "Coba lagi, atau periksa apakah VPN aplikasi lain sedang aktif."
            )
        }
        tunnelState = Tunnel.State.UP
    }

    fun stop(context: Context) {
        try {
            backend(context).setState(tunnel, Tunnel.State.DOWN, null)
        } catch (_: Exception) {
        }
        tunnelState = Tunnel.State.DOWN
    }
}
