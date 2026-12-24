package org.museswitcher.android.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyStore
import org.json.JSONObject
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Proxy per akun + profil WireGuard (permintaan Baginda Raja 2026-12-19:
 * "repo kita" — fitur proxy/VPN dipasang di Muse Switcher Indo sendiri).
 *
 * Proxy disimpan terenkripsi (proxyUrlEncrypted) di AccountRecord:
 *   http://[user:pass@]host:port   atau   socks5://[user:pass@]host:port
 * dan diterapkan ke WebView lewat AndroidX ProxyController saat akun
 * itu aktif (Android hanya mengizinkan satu proxy override per aplikasi,
 * jadi proxy mengikuti akun yang sedang dibuka).
 *
 * WireGuard: file .conf diimpor, diparse, ringkasannya disimpan dan isi
 * conf lengkap disimpan terenkripsi Android KeyStore. VPN sistem TIDAK
 * diaktifkan aplikasi ini — Android mewajibkan VpnService + izin
 * pengguna, dan stack WireGuard penuh tidak disertakan. Status di UI
 * menyatakan itu apa adanya; tombol membuka aplikasi WireGuard resmi
 * disediakan untuk mengaktifkan tunnel-nya.
 */

data class ProxySpec(
    val scheme: String, // "http" | "socks5"
    val host: String,
    val port: Int,
    val username: String = "",
    val password: String = "",
) {
    /** Aturan untuk ProxyConfig AndroidX (tanpa kredensial). */
    fun proxyRule(): String = "$scheme://$host:$port"

    /** Tampilan aman: password tidak pernah ditampilkan. */
    fun display(): String =
        if (username.isNotEmpty()) "$scheme://$username:•••@$host:$port"
        else "$scheme://$host:$port"

    fun toUrl(): String {
        val auth = if (username.isNotEmpty()) {
            val u = URLEncoder.encode(username, "UTF-8")
            val p = URLEncoder.encode(password, "UTF-8")
            "$u:$p@"
        } else {
            ""
        }
        return "$scheme://$auth$host:$port"
    }

    companion object {
        fun parse(url: String?): ProxySpec? {
            val raw = url?.trim().orEmpty()
            if (raw.isEmpty()) return null
            val schemeEnd = raw.indexOf("://")
            if (schemeEnd <= 0) return null
            val scheme = raw.substring(0, schemeEnd).lowercase()
            if (scheme != "http" && scheme != "https" && scheme != "socks5" && scheme != "socks") {
                return null
            }
            var rest = raw.substring(schemeEnd + 3).substringBefore("/")
            var username = ""
            var password = ""
            val at = rest.lastIndexOf('@')
            if (at >= 0) {
                val auth = rest.substring(0, at)
                rest = rest.substring(at + 1)
                val colon = auth.indexOf(':')
                if (colon >= 0) {
                    username = decode(auth.substring(0, colon))
                    password = decode(auth.substring(colon + 1))
                } else {
                    username = decode(auth)
                }
            }
            val colon = rest.lastIndexOf(':')
            if (colon <= 0) return null
            val host = rest.substring(0, colon).trim()
            val port = rest.substring(colon + 1).trim().toIntOrNull() ?: return null
            if (host.isEmpty() || port !in 1..65535) return null
            return ProxySpec(
                scheme = if (scheme == "socks") "socks5" else scheme,
                host = host,
                port = port,
                username = username,
                password = password,
            )
        }

        private fun decode(s: String): String = try {
            URLDecoder.decode(s, "UTF-8")
        } catch (_: Exception) {
            s
        }
    }
}

/**
 * Tes SATU proxy yang dimasukkan pengguna sendiri, dari HP pengguna.
 * HTTP: CONNECT ke muse.ai:443. SOCKS5: jabat tangan + CONNECT.
 * Lalu IP keluar + negara + ISP dibaca lewat proxy yang sama
 * (ip-api.com), supaya pengguna tahu proxy residential-nya keluar
 * di negara mana sebelum login/daftar.
 */
object ProxyTester {
    fun test(spec: ProxySpec): String {
        val mulai = System.currentTimeMillis()
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(spec.host, spec.port), 8000)
                socket.soTimeout = 8000
                tunnel(socket, spec, "muse.ai", 443)
            }
            val ms = System.currentTimeMillis() - mulai
            val keluar = try {
                fetchExitInfo(spec)
            } catch (_: Exception) {
                null
            }
            "Proxy jalan: ${spec.display()} menjawab dalam $ms ms." +
                (keluar?.let { "\n$it" }
                    ?: "\nIP keluar belum terbaca dari layanan cek IP; proxy-nya sendiri menjawab.")
        } catch (e: Exception) {
            "Proxy gagal: ${e.message ?: e.javaClass.simpleName}. " +
                "Periksa host/port/jenis proxy dan apakah proxy-nya masih hidup."
        }
    }

    private fun fetchExitInfo(spec: ProxySpec): String? {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(spec.host, spec.port), 8000)
            socket.soTimeout = 8000
            tunnel(socket, spec, "ip-api.com", 80)
            val req = "GET /json/?fields=status,country,countryCode,isp,query HTTP/1.1\r\n" +
                "Host: ip-api.com\r\nConnection: close\r\n\r\n"
            socket.getOutputStream().apply {
                write(req.toByteArray(Charsets.US_ASCII)); flush()
            }
            val raw = socket.getInputStream().readBytes().toString(Charsets.UTF_8)
            val start = raw.indexOf('{')
            val end = raw.lastIndexOf('}')
            if (start < 0 || end <= start) return null
            val json = JSONObject(raw.substring(start, end + 1))
            if (json.optString("status") != "success") return null
            val ip = json.optString("query")
            val negara = json.optString("country")
            val kode = json.optString("countryCode")
            val isp = json.optString("isp")
            if (ip.isBlank()) return null
            return "IP keluar: $ip" +
                (if (kode.isNotBlank()) " ($kode${if (negara.isNotBlank()) ", $negara" else ""})" else "") +
                (if (isp.isNotBlank()) " · $isp" else "")
        }
    }

    private fun tunnel(socket: Socket, spec: ProxySpec, host: String, port: Int) {
        if (spec.scheme == "socks5") testSocks5(socket, spec, host, port)
        else testHttpConnect(socket, spec, host, port)
    }

    private fun testHttpConnect(socket: Socket, spec: ProxySpec, host: String, port: Int) {
        val out = socket.getOutputStream()
        val sb = StringBuilder()
        sb.append("CONNECT $host:$port HTTP/1.1\r\n")
        sb.append("Host: $host:$port\r\n")
        if (spec.username.isNotEmpty()) {
            val token = Base64.encodeToString(
                "${spec.username}:${spec.password}".toByteArray(Charsets.UTF_8),
                Base64.NO_WRAP,
            )
            sb.append("Proxy-Authorization: Basic $token\r\n")
        }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.US_ASCII))
        out.flush()
        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.US_ASCII))
        val statusLine = reader.readLine()
            ?: throw IllegalStateException("proxy tidak menjawab CONNECT")
        if (!statusLine.contains(" 200")) {
            throw IllegalStateException("proxy menolak CONNECT: $statusLine")
        }
        // Habiskan header respons CONNECT sampai baris kosong.
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
        }
    }

    private fun testSocks5(socket: Socket, spec: ProxySpec, host: String, port: Int) {
        val out = socket.getOutputStream()
        val input = socket.getInputStream()
        val pakaiAuth = spec.username.isNotEmpty()
        if (pakaiAuth) out.write(byteArrayOf(5, 2, 0, 2)) else out.write(byteArrayOf(5, 1, 0))
        out.flush()
        val ver = input.read()
        val metode = input.read()
        if (ver != 5 || metode < 0) throw IllegalStateException("bukan proxy SOCKS5")
        if (metode == 2) {
            val u = spec.username.toByteArray(Charsets.UTF_8)
            val p = spec.password.toByteArray(Charsets.UTF_8)
            out.write(byteArrayOf(1, u.size.toByte()))
            out.write(u)
            out.write(byteArrayOf(p.size.toByte()))
            out.write(p)
            out.flush()
            val authVer = input.read()
            val authStatus = input.read()
            if (authVer != 1 || authStatus != 0) {
                throw IllegalStateException("username/password SOCKS5 ditolak")
            }
        } else if (metode != 0) {
            throw IllegalStateException("metode auth SOCKS5 tidak didukung ($metode)")
        }
        val domain = host.toByteArray(Charsets.US_ASCII)
        out.write(byteArrayOf(5, 1, 0, 3, domain.size.toByte()))
        out.write(domain)
        out.write(byteArrayOf((port shr 8).toByte(), (port and 0xFF).toByte()))
        out.flush()
        val head = ByteArray(4)
        var dibaca = 0
        while (dibaca < 4) {
            val n = input.read(head, dibaca, 4 - dibaca)
            if (n < 0) throw IllegalStateException("proxy SOCKS5 memutus koneksi")
            dibaca += n
        }
        if (head[0].toInt() != 5 || head[1].toInt() != 0) {
            throw IllegalStateException("CONNECT SOCKS5 gagal (kode ${head[1]})")
        }
        // Habiskan alamat bind sesuai ATYP.
        val sisa = when (head[3].toInt()) {
            1 -> 4 + 2
            3 -> input.read() + 2
            4 -> 16 + 2
            else -> 0
        }
        var terbuang = 0
        while (terbuang < sisa) {
            val n = input.read(ByteArray(sisa - terbuang))
            if (n < 0) break
            terbuang += n
        }
    }
}

/**
 * Enkripsi URL proxy per akun (termasuk password) dengan kunci
 * Android KeyStore AES-GCM. Gagal enkripsi = null, jangan simpan polos.
 */
object ProxyVault {
    private const val ALIAS = "muse_switcher_proxy"

    fun encrypt(plain: String): String? = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        Base64.encodeToString(cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    } catch (_: Exception) {
        null
    }

    fun decrypt(encoded: String): String? = try {
        val all = Base64.decode(encoded, Base64.DEFAULT)
        if (all.size <= 12) null else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, all.copyOfRange(0, 12)))
            String(cipher.doFinal(all.copyOfRange(12, all.size)), Charsets.UTF_8)
        }
    } catch (_: Exception) {
        null
    }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}

/** Ringkasan profil WireGuard hasil parse .conf (tanpa private key). */
data class WireGuardProfile(
    val name: String,
    val endpoint: String,
    val address: String,
    val allowedIps: String,
    val dns: String,
    val publicKey: String,
    val hasPrivateKey: Boolean,
    val hasPresharedKey: Boolean,
)

object WireGuardParser {
    /**
     * Parse isi file .conf WireGuard. Melempar IllegalArgumentException
     * dengan pesan Indonesia bila formatnya tidak valid.
     */
    fun parse(confText: String, nameHint: String = ""): WireGuardProfile {
        val iface = LinkedHashMap<String, String>()
        val peer = LinkedHashMap<String, String>()
        var section = ""
        for (rawLine in confText.lines()) {
            val line = rawLine.substringBefore('#').trim()
            if (line.isEmpty()) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.trim('[', ']').trim().lowercase()
                continue
            }
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim().lowercase()
            val value = line.substring(eq + 1).trim()
            when (section) {
                "interface" -> iface[key] = value
                "peer" -> peer[key] = value
            }
        }
        if (iface.isEmpty() && peer.isEmpty()) {
            throw IllegalArgumentException(
                "File ini bukan config WireGuard (tidak ada bagian [Interface]/[Peer])."
            )
        }
        val privateKey = iface["privatekey"].orEmpty()
        if (privateKey.isEmpty()) {
            throw IllegalArgumentException("Config tidak punya PrivateKey di [Interface].")
        }
        if (!isWireGuardKey(privateKey)) {
            throw IllegalArgumentException("PrivateKey tidak valid (harus base64 44 karakter).")
        }
        val publicKey = peer["publickey"].orEmpty()
        if (publicKey.isEmpty()) {
            throw IllegalArgumentException("Config tidak punya PublicKey di [Peer].")
        }
        if (!isWireGuardKey(publicKey)) {
            throw IllegalArgumentException("PublicKey tidak valid (harus base64 44 karakter).")
        }
        val endpoint = peer["endpoint"].orEmpty()
        if (endpoint.isEmpty()) {
            throw IllegalArgumentException("Config tidak punya Endpoint di [Peer].")
        }
        val epColon = endpoint.lastIndexOf(':')
        val epPort = if (epColon > 0) endpoint.substring(epColon + 1).toIntOrNull() else null
        if (epColon <= 0 || epPort == null || epPort !in 1..65535) {
            throw IllegalArgumentException("Endpoint tidak valid: $endpoint (harus host:port).")
        }
        val nama = nameHint.trim().removeSuffix(".conf").ifEmpty { endpoint.substring(0, epColon) }
        return WireGuardProfile(
            name = nama,
            endpoint = endpoint,
            address = iface["address"].orEmpty(),
            allowedIps = peer["allowedips"].orEmpty(),
            dns = iface["dns"].orEmpty(),
            publicKey = publicKey,
            hasPrivateKey = true,
            hasPresharedKey = !peer["presharedkey"].isNullOrEmpty(),
        )
    }

    private fun isWireGuardKey(key: String): Boolean {
        if (key.length != 44) return false
        return try {
            Base64.decode(key, Base64.DEFAULT).size == 32
        } catch (_: Exception) {
            false
        }
    }
}

/**
 * Enkripsi isi .conf WireGuard dengan kunci Android KeyStore (AES-GCM),
 * supaya private key tidak tersimpan polos di file state aplikasi.
 * Hasil: base64(iv || ciphertext). Gagal enkripsi = null (jangan simpan polos).
 */
object WireGuardVault {
    private const val ALIAS = "muse_switcher_wireguard"

    fun encrypt(plain: String): String? = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        Base64.encodeToString(iv + ct, Base64.NO_WRAP)
    } catch (_: Exception) {
        null
    }

    fun decrypt(encoded: String): String? = try {
        val all = Base64.decode(encoded, Base64.DEFAULT)
        if (all.size <= 12) {
            null
        } else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey(),
                GCMParameterSpec(128, all.copyOfRange(0, 12)),
            )
            String(cipher.doFinal(all.copyOfRange(12, all.size)), Charsets.UTF_8)
        }
    } catch (_: Exception) {
        null
    }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}
