package org.museswitcher.android.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

val MuseJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = false
    coerceInputValues = true
}

@Serializable
data class QuotaInfo(
    val usedPercent: Int? = null,
    val remainingPercent: Int? = null,
    val resetText: String? = null,
    val planName: String? = null,
    val extraRemainingPercent: Int? = null,
    /** "ada" = bonus topup terbaca, "kosong" = data subscription utuh tanpa field topup (akun tidak punya bonus), null = belum tahu. */
    val bonusState: String? = null,
    val updatedAtMs: Long = 0L,
)

@Serializable
data class AccountRecord(
    val id: String,
    val alias: String,
    val email: String? = null,
    val note: String = "",
    val tags: List<String> = emptyList(),
    val pinned: Boolean = false,
    val timezone: String? = null,
    /** Legacy plaintext (versi lama); dimigrasi ke proxyUrlEncrypted saat aplikasi dibuka. */
    val proxyUrl: String? = null,
    /** URL proxy lengkap (termasuk password) terenkripsi Android KeyStore AES-GCM. */
    val proxyUrlEncrypted: String? = null,
    /** Proxy per akun nyala/mati; diterapkan saat akun ini aktif. */
    val proxyEnabled: Boolean = false,
    /** Status proxy terakhir (diterapkan/tes/gagal + sebab). */
    val proxyStatus: String? = null,
    val proxyStatusAtMs: Long = 0,
    /** Ringkasan profil WireGuard terimpor (tanpa private key). */
    val wireGuardName: String? = null,
    val wireGuardEndpoint: String? = null,
    val wireGuardAddress: String? = null,
    val wireGuardAllowedIps: String? = null,
    val wireGuardDns: String? = null,
    /** Isi .conf lengkap, terenkripsi Android KeyStore. Tidak diekspor backup. */
    val wireGuardConfEncrypted: String? = null,
    val avatarColor: String = "#0064E0",
    /** Foto avatar akun (data URL JPEG kecil) dari halaman Muse; null = inisial. */
    val avatarUrl: String? = null,
    /** Repo/skill/plugin terpasang yang terbaca dari halaman Muse akun ini. */
    val installedItems: List<String> = emptyList(),
    /** Status scrape daftar repo/skill akun ini: berhasil/belum kebaca + sebab. */
    val installedStatus: String? = null,
    val installedStatusAtMs: Long = 0,
    /** Status ambil foto profil terakhir: berhasil/gagal/mencoba + sebab. */
    val avatarStatus: String? = null,
    val avatarStatusAtMs: Long = 0,
    /** Status ambil usage mingguan terakhir: berhasil/gagal/mencoba + sebab. */
    val usageStatus: String? = null,
    val usageStatusAtMs: Long = 0,
    val createdAtMs: Long = System.currentTimeMillis(),
    val authState: String = "unknown", // "ok" | "logged_out" | "unknown"
    val botState: String = "idle", // "idle" | "working" | "needs_auth"
    val quota: QuotaInfo? = null,
    val cookieExpiryMs: Long? = null,
) {
    /** Stable, filesystem-safe AndroidX WebView ProfileStore key */
    fun profileName(): String {
        val clean = id.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return "muse_acc_$clean"
    }

    fun hasProxy(): Boolean = !proxyUrlEncrypted.isNullOrBlank() || !proxyUrl.isNullOrBlank()

    /** Spec proxy dari penyimpanan terenkripsi (fallback legacy plaintext). */
    fun proxySpec(): ProxySpec? =
        ProxySpec.parse(proxyUrlEncrypted?.let { ProxyVault.decrypt(it) } ?: proxyUrl)
}

@Serializable
data class CookieSpec(
    val name: String,
    val value: String,
    val domain: String = ".muse.ai",
    val path: String = "/",
    val secure: Boolean = true,
    val httpOnly: Boolean = false,
    val sameSite: String? = null,
    val expirationDate: Double? = null,
    val hostOnly: Boolean? = null,
    val session: Boolean? = null,
)

@Serializable
data class BackupSummary(
    val accountCount: Int = 0,
    val cookieAccountCount: Int = 0,
    val groupCount: Int = 0,
    val skillCount: Int = 0,
    val pluginCount: Int = 0,
)

@Serializable
data class BackupEnvelope(
    val format: String = BackupCrypto.BACKUP_FORMAT,
    val version: Int = 1,
    val kdf: String = "pbkdf2-sha256",
    val iterations: Int = BackupCrypto.PBKDF2_ITERATIONS,
    val cipher: String = "AES-256-GCM",
    val salt: String,
    val iv: String,
    val tag: String,
    val ciphertext: String,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val summary: BackupSummary = BackupSummary(),
)

/**
 * Mirrors desktop BackupPayload (camelCase). Desktop-only collections
 * (groupChats / externalAgents / skills / plugins) are preserved as raw JSON
 * elements when present or ignored safely on Android.
 */
@Serializable
data class BackupPayload(
    val version: Int = 1,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val accounts: List<BackupAccountDto> = emptyList(),
    val accountCookies: Map<String, List<CookieSpec>> = emptyMap(),
    val groupChats: List<JsonElement> = emptyList(),
    val externalAgents: List<JsonElement> = emptyList(),
    val museCodeProviders: List<JsonElement> = emptyList(),
    val skills: List<JsonElement> = emptyList(),
    val plugins: List<JsonElement> = emptyList(),
    val siteAdapterOverrides: List<JsonElement> = emptyList(),
)

@Serializable
data class BackupAccountDto(
    val id: String,
    val alias: String,
    val email: String? = null,
    val note: String = "",
    val tags: List<String> = emptyList(),
    val pinned: Boolean = false,
    val timezone: String? = null,
    val proxyUrl: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val authState: String = "unknown",
)

@Serializable
data class WebDavConfig(
    val url: String = "",
    val username: String = "",
    val password: String = "",
    val filename: String = "muse-switcher-sync.musebackup",
)

@Serializable
data class AppSettings(
    val autoApproveEnabled: Boolean = false,
    val autoApprovePreferAlways: Boolean = true,
    val autoApproveAllTools: Boolean = false,
    val maxWarmWebViews: Int = 4,
    val desktopUserAgent: Boolean = false,
    val darkMode: String = "dark", // "system" | "light" | "dark" (default gelap, indo.5)
    /** Label pembeda clone di heading sidebar (indo.8), mis. "Affiliate".
     *  null = pakai label bawaan build per clone (1/2/3). */
    val cloneLabel: String? = null,
    /** Mode WARP 1.1.1.1 di dalam aplikasi (indo.5). */
    val warpEnabled: Boolean = false,
    val warpStatus: String? = null,
    /** Config WARP hasil registrasi anonim, terenkripsi KeyStore. */
    val warpConfEncrypted: String? = null,
    /** VPN dalam aplikasi ala muse-deck (indo.9): "off" | "warp" | "profile". */
    val vpnMode: String = "off",
    /** Id akun pemilik profil .conf yang dipilih untuk mode profile. */
    val vpnProfileAccountId: String? = null,
    val vpnStatus: String? = null,
    val webDav: WebDavConfig = WebDavConfig(),
)

@Serializable
data class DesktopBackupCollections(
    val groupChats: List<JsonElement> = emptyList(),
    val externalAgents: List<JsonElement> = emptyList(),
    val museCodeProviders: List<JsonElement> = emptyList(),
    val skills: List<JsonElement> = emptyList(),
    val plugins: List<JsonElement> = emptyList(),
    val siteAdapterOverrides: List<JsonElement> = emptyList(),
)

@Serializable
data class GroupMessage(
    val from: String,
    val text: String,
    val atMs: Long = System.currentTimeMillis(),
)

@Serializable
data class GroupRecord(
    val id: String,
    val name: String,
    val memberIds: List<String> = emptyList(),
    val messages: List<GroupMessage> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class PersistedAppState(
    val activeAccountId: String? = null,
    val accounts: List<AccountRecord> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val desktopCollections: DesktopBackupCollections = DesktopBackupCollections(),
    val groups: List<GroupRecord> = emptyList(),
)

data class ReleaseUpdateInfo(
    val tagName: String,
    val version: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkDownloadUrl: String?,
    val apkSha256Url: String?,
    val hasUpdate: Boolean,
)

@Serializable
internal data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    val body: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    val assets: List<GitHubAssetDto> = emptyList(),
)

@Serializable
internal data class GitHubAssetDto(
    val name: String = "",
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
)
