# Muse Switcher Indo

Fork Bahasa Indonesia dari [lucaisgrowing/muse-switcher](https://github.com/lucaisgrowing/muse-switcher)
(lisensi MIT, kredit penuh untuk penulis aslinya). Aplikasi Android untuk
mengelola banyak akun Muse dalam wadah WebView terpisah, pindah akun instan
tanpa sesi tercampur.

## Unduh

Rilis terbaru ada di halaman Releases repo ini. Ada 3 clone yang bisa
terinstall berdampingan di satu HP, sesi masing-masing terpisah:

| Aset | Package | Nama di HP |
| --- | --- | --- |
| `MuseSwitcher-indo-...-clone1.apk` | `org.museswitcher.android` | Muse Switcher |
| `MuseSwitcher-indo-...-clone2.apk` | `org.museswitcher.android2` | Muse Switcher 2 |
| `MuseSwitcher-indo-...-clone3.apk` | `org.museswitcher.android3` | Muse Switcher 3 |

Tiap clone mengecek pembaruan ke repo ini sendiri-sendiri, memberi
notifikasi versi baru, dan tombol "Unduh & install versi baru" di
Pengaturan mengunduh APK clone yang sesuai package-nya lalu membuka
installer (install menimpa clone itu sendiri, sesi aman).

## Perbaikan versi Indo (v1.9.1-indo.2 s.d. indo.5)

- Seluruh UI Bahasa Indonesia.
- Foto avatar akun tampil di sidebar (diambil dari halaman Muse).
- Data usage/kuota tampil di sidebar (dari data subscription halaman Muse).
- Kolom ketik tidak lagi tertutup keyboard.
- Menu **Repo** di sidebar paling bawah: daftar repo/skill terpasang,
  tempel link repo, pilih agent tujuan, kirim perintah Install/Clone.
- Menu **Grup** ala Diehao di atas menu Repo: buat grup dari akun yang ada,
  satu pesan disiarkan ke semua anggota, balasan tiap agent masuk transkrip.
- Cek update + notifikasi dari repo ini, per clone.
- Foto profil diperbaiki lagi (indo.3): avatar Muse elemen video
  animasi, status ambil profil + tombol Ambil ulang profil.
- Menu **Proxy/VPN** (indo.4): proxy HTTP/SOCKS5 per akun yang
  benar-benar dipakai WebView saat akun itu aktif + tombol Tes proxy,
  dan impor profil WireGuard .conf (parse + simpan terenkripsi;
  VPN sistem belum diaktifkan dari aplikasi ini, status jujur di UI).
- Header atas tanpa ikon Home, tinggal refresh (indo.5). Gear
  Pengaturan pindah ke menu bawah sidebar (Proxy/VPN, Grup,
  Pengaturan, Repo).
- Usage mingguan diperbaiki (indo.5): bridge aktif memanggil server
  action subscription lewat runtime TURBOPACK pola desktop upstream
  + intersepsi WebSocket; sisa % + reset tampil di kartu akun sidebar
  dengan bar, status berhasil/gagal + tombol Ambil ulang usage di
  Pengaturan.
- UI tidak flat (indo.5): gradasi + shadow/elevasi kartu akun, menu,
  header, chip akun; logo Muse Switcher di heading sidebar.
- Toggle tema Gelap/Terang di menu bawah sidebar (indo.5), pilihan
  tersimpan, default gelap.

## Build sendiri

Butuh JDK 21, Android SDK, Gradle 8.9. Signing key tidak disertakan di repo;
sediakan lewat environment variable `ANDROID_KEYSTORE_PATH`,
`ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`.

```bash
cd android
gradle assembleRelease -x lintVitalAnalyzeRelease \
  -PappVersionName=1.9.1-indo.5 -PappVersionCode=10915 \
  -PappApplicationId=org.museswitcher.android \
  -PappLabel="Muse Switcher"
```

Untuk clone 2/3 ganti `appApplicationId` jadi `org.museswitcher.android2` /
`org.museswitcher.android3` dan `appLabel` jadi `Muse Switcher 2` /
`Muse Switcher 3`.

## Lisensi

MIT, sama seperti upstream. Lihat file `LICENSE`.
