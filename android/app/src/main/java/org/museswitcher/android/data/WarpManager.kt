package org.museswitcher.android.data

import android.content.Context
import android.net.VpnService
import com.wireguard.android.backend.Backend
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import com.wireguard.crypto.KeyPair
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.StringReader
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Mode WARP 1.1.1.1 di dalam aplikasi (indo.5, perintah Baginda Raja
 * "coba dulu"). Registrasi perangkat anonim ke API klien Cloudflare
 * dengan cara yang sama seperti klien open-source wgcf: kunci
 * WireGuard dibuat di HP pengguna, tidak ada akun, tidak ada bayar,
 * tidak ada kunci/config siapa pun yang tertanam di aplikasi.
 * Config hasil registrasi disimpan terenkripsi Android KeyStore
 * (WireGuardVault). Tunnel dijalankan library resmi WireGuard
 * (com.wireguard.android:tunnel, GoBackend) lewat VpnService Android;
 * izin VPN diminta sekali dari pengguna.
 *
 * Jujur: API registrasi ini API aplikasi 1.1.1.1, bukan API publik
 * resmi untuk pihak ketiga. Cloudflare bisa menolak (mis. HTTP 429)
 * atau mengubahnya kapan saja; kegagalan dilaporkan apa adanya di UI.
 * Satu VPN aktif di Android: semua akun keluar lewat IP WARP yang sama.
 */
object WarpManager {
    private const val API_BASE = "https://api.cloudflareclient.com/v0a5641"
    private const val CLIENT_VERSION = "a-6.38.9-5641"
    private const val USER_AGENT = "1.1.1.1/6.38.9-5641 (Android 16.0.0)"

    @Volatile
    private var backend: Backend? = null

    @Volatile
    var tunnelState: Tunnel.State = Tunnel.State.DOWN
        private set

    private val tunnel = object : Tunnel {
        override fun getName(): String = "warp"
        override fun onStateChange(newState: Tunnel.State) {
            tunnelState = newState
        }
    }

    private fun backend(context: Context): Backend =
        backend ?: GoBackend(context.applicationContext).also { backend = it }

    /** Intent izin VPN bila belum diberikan; null = izin sudah ada. */
    fun prepareIntent(context: Context) = VpnService.prepare(context)

    fun isUp(): Boolean = tunnelState == Tunnel.State.UP

    /**
     * Nyalakan WARP. [confTersimpan] = config terenkripsi dari
     * registrasi sebelumnya (boleh null). Mengembalikan config
     * terenkripsi yang harus disimpan pemanggil + pesan status.
     * Lempar IllegalStateException dengan sebab jujur bila gagal.
     */
    fun nyalakan(context: Context, confTersimpan: String?): Pair<String, String> {
        var conf = confTersimpan?.let { WireGuardVault.decrypt(it) }
        var baruDaftar = false
        if (conf.isNullOrBlank()) {
            conf = daftarPerangkat()
            baruDaftar = true
        }
        val config = try {
            Config.parse(BufferedReader(StringReader(conf)))
        } catch (e: Exception) {
            throw IllegalStateException("config WARP tidak terbaca: ${e.message}")
        }
        try {
            backend(context).setState(tunnel, Tunnel.State.UP, config)
        } catch (e: Exception) {
            throw IllegalStateException("tunnel WARP gagal nyala: ${e.message}")
        }
        val terenkripsi = WireGuardVault.encrypt(conf)
            ?: throw IllegalStateException("config WARP gagal disimpan terenkripsi")
        return terenkripsi to if (baruDaftar) {
            "WARP nyala (perangkat baru terdaftar anonim)"
        } else {
            "WARP nyala"
        }
    }

    fun matikan(context: Context) {
        try {
            backend(context).setState(tunnel, Tunnel.State.DOWN, null)
        } catch (_: Exception) {
        }
        tunnelState = Tunnel.State.DOWN
    }

    /**
     * Registrasi perangkat anonim ala wgcf. Kunci dibuat lokal;
     * yang dikirim ke Cloudflare hanya kunci publik.
     */
    private fun daftarPerangkat(): String {
        val keyPair = KeyPair()
        val installId = UUID.randomUUID().toString()
        val body = JsonObject(
            mapOf(
                "fcm_token" to kotlinx.serialization.json.JsonPrimitive(""),
                "install_id" to kotlinx.serialization.json.JsonPrimitive(installId),
                "key" to kotlinx.serialization.json.JsonPrimitive(keyPair.publicKey.toBase64()),
                "locale" to kotlinx.serialization.json.JsonPrimitive("id_ID"),
                "model" to kotlinx.serialization.json.JsonPrimitive(android.os.Build.MODEL ?: "Android"),
                "tos" to kotlinx.serialization.json.JsonPrimitive(Instant.now().toString()),
                "serial_number" to kotlinx.serialization.json.JsonPrimitive(installId),
                "os_version" to kotlinx.serialization.json.JsonPrimitive(
                    android.os.Build.VERSION.RELEASE ?: ""
                ),
                "key_type" to kotlinx.serialization.json.JsonPrimitive("curve25519"),
                "tunnel_type" to kotlinx.serialization.json.JsonPrimitive("wireguard"),
            )
        ).toString()
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder()
            .url("$API_BASE/reg")
            .header("User-Agent", USER_AGENT)
            .header("CF-Client-Version", CLIENT_VERSION)
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        val (kode, teks) = try {
            client.newCall(request).execute().use { res ->
                res.code to (res.body?.string() ?: "")
            }
        } catch (e: Exception) {
            throw IllegalStateException("registrasi WARP gagal jaringan: ${e.message}")
        }
        if (kode !in 200..299) {
            throw IllegalStateException(
                if (kode == 429) {
                    "registrasi WARP ditolak Cloudflare (HTTP 429, dibatasi). " +
                        "Coba lagi nanti, jangan diulang-ulang."
                } else {
                    "registrasi WARP ditolak Cloudflare (HTTP $kode)"
                }
            )
        }
        val root = try {
            Json.parseToJsonElement(teks).jsonObject
        } catch (_: Exception) {
            throw IllegalStateException("respons registrasi WARP tidak terbaca")
        }
        val cfg = root["config"]?.jsonObject
            ?: throw IllegalStateException("respons registrasi WARP tanpa config")
        val addresses = cfg["interface"]?.jsonObject?.get("addresses")?.jsonObject
        val v4 = addresses?.get("v4")?.jsonPrimitive?.content
        val v6 = addresses?.get("v6")?.jsonPrimitive?.content
        val peer = cfg["peers"]?.jsonArray?.firstOrNull()?.jsonObject
            ?: throw IllegalStateException("respons registrasi WARP tanpa peer")
        val peerKey = peer["public_key"]?.jsonPrimitive?.content
            ?: throw IllegalStateException("respons registrasi WARP tanpa kunci peer")
        val endpointHost = peer["endpoint"]?.jsonObject?.get("host")?.jsonPrimitive?.content
            ?: "engage.cloudflareclient.com:2408"
        val alamat = listOfNotNull(
            v4?.let { "$it/32" },
            v6?.let { "$it/128" },
        ).joinToString(", ")
        if (alamat.isBlank()) {
            throw IllegalStateException("respons registrasi WARP tanpa alamat tunnel")
        }
        return """
            [Interface]
            PrivateKey = ${keyPair.privateKey.toBase64()}
            Address = $alamat
            DNS = 1.1.1.1, 1.0.0.1
            MTU = 1280

            [Peer]
            PublicKey = $peerKey
            AllowedIPs = 0.0.0.0/0, ::/0
            Endpoint = $endpointHost
            PersistentKeepalive = 25
        """.trimIndent()
    }
}
