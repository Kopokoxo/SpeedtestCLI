# NetCLI Speed

![Versi](https://img.shields.io/badge/versi-v4.0%20(Latest)-1A73E8?style=flat-square)
![Ukuran APK](https://img.shields.io/badge/ukuran%20APK-~277%20KB-137333?style=flat-square)
![Platform](https://img.shields.io/badge/Android-7.0%2B%20(API%2024--37)-3DDC84?style=flat-square)
![Lisensi](https://img.shields.io/badge/penggunaan-pribadi%20(private)-57606F?style=flat-square)

**NetCLI Speed** adalah aplikasi speedtest Android super ringan, cepat, dan minimal dengan antarmuka **AOSP pure Android (Material You)** serta alur kerja dan format keluaran yang terinspirasi dari **Ookla Speedtest CLI**.

> **Catatan Penggunaan Pribadi:** Repositori dan aplikasi ini dibuat **khusus untuk pemakaian pribadi**. Pastikan visibilitas repositori diatur ke **Private** dan tidak didistribusikan untuk umum.

---

## Rilis & Unduhan (v4.0 Latest · v3.0 · v2.0 · v1.0)

| Versi | Status | Ukuran APK | Ringkasan Pembaruan |
| :--- | :--- | :--- | :--- |
| **`v4.0`** | **Latest** | **~277 KB** | Tampilan **Tes** tanpa kartu nama server di atas gauge, kartu **Riwayat** ringkas (hanya **Ping**, **↓ Download**, **↑ Upload**), dan ping **ICMP `/system/bin/ping` native** yang jauh lebih rendah & akurat. |
| **`v3.0`** | Sebelumnya | **~276 KB** | Protokol publik **Ookla Speedtest** (`speedtest-config.php` + sesi persisten **TCP `HI`/`PING`/`PONG`** port 8080) & auto-match **semua ISP secara dinamis** (Starlite, Starlink/SpaceX, IRA, Telkom/IndiHome, Biznet, dll.). |
| **`v2.0`** | Sebelumnya | **~146 KB** | Menghapus tab **Server** agar ringkas (hanya **Tes** & **Riwayat**), koneksi otomatis Cloudflare Edge, dan badge versi di header. |
| **`v1.0`** | Awal | **~161 KB** | Rilis pertama AOSP pure Android (0 dependensi pihak ketiga) dengan output CLI Human/JSON/CSV dan riwayat SQLite lokal. |

- **Cara Unduh APK Terbaru (`v4.0`):** Buka tab **Releases** di sisi kanan halaman utama repositori GitHub ini, lalu unduh **`NetCLI-Speed-v4.0.apk`**.
- **Minimal Android:** Android 7.0 Nougat (API 24) ke atas.

### Detail Perubahan Terbaru (`v4.0`)
- **UI Lebih Bersih:** Kartu nama server di atas speedtest dihilangkan (pencocokan ISP & Wi-Fi tetap berjalan otomatis di latar belakang).
- **Riwayat Minimalis:** Setiap item riwayat hanya menampilkan **Ping**, **↓ Download**, dan **↑ Upload** beserta tombol hapus.
- **Ping ICMP Native + Floor RTT:** Mengutamakan `/system/bin/ping` langsung ke IP server (fallback Ookla TCP `PING`/`PONG` → TCP RTT), menghitung rata-rata separuh sampel terendah, dan memperketat toleransi pemilihan server ISP menjadi **+5 ms**.
- **Badge Versi `v4.0`:** Diperbarui pada header aplikasi, footer, User-Agent, serta output CLI/JSON (`"version": "4.0"`).

### Detail Perubahan `v2.0`
- Menghapus tab **Server** agar antarmuka lebih ringkas dan fokus pada **Tes** dan **Riwayat**.
- Menambahkan badge versi pada header aplikasi dan field `"version"` pada output CLI/JSON.

---

## Fitur Utama

### Pengukuran Kecepatan Real-Time
- **Pemilihan Server Otomatis Sesuai ISP & Jaringan:** Mengambil daftar node Speedtest terdekat, memprioritaskan server dari **ISP yang sama** dengan latensi terendah, lalu otomatis mendeteksi ulang setiap kali berganti Wi-Fi/seluler (dengan fallback ke **Cloudflare Edge** jika ping langsung dibatasi jaringan).
- **Deteksi ISP & IP Publik Otomatis:** Menampilkan IP publik, ISP/ASN, jaringan aktif, dan status kecocokan server secara real-time.
- **Ping, Jitter, Packet Loss & Ping Beban:** Mengukur latensi idle (avg/low/high), jitter, persentase packet loss, dan *loaded ping* (indikator bufferbloat) saat download/upload berlangsung.
- **Multi-Stream & Single-Stream:** Beralih cepat antara mode **`--multi`** (4 stream download / 3 stream upload) dan **`--single`** (1 stream) langsung dari layar utama.
- **Pembatalan Instan:** Tombol **Hentikan** langsung memutus seluruh koneksi HTTP aktif tanpa menunggu timeout.

### Pengalaman CLI & Ekspor Hasil
- **Konsol CLI Live:** Menampilkan log pengujian real-time bergaya terminal (`speedtest --multi`).
- **Format Output Human, JSON & CSV:** Ketuk konsol CLI atau riwayat tes untuk melihat dan menyalin hasil pengujian dalam format **Human-readable**, **JSON**, maupun **CSV** (kompatibel gaya Ookla CLI).

### Riwayat Lokal & Antarmuka AOSP
- **Penyimpanan SQLite Lokal:** Seluruh riwayat tes disimpan secara offline langsung di perangkat menggunakan `SQLiteOpenHelper` bawaan Android (tanpa cloud/akun).
- **Ringkasan Statistik:** Menampilkan total tes, rata-rata download, puncak kecepatan, dan rata-rata ping, lengkap dengan hapus satuan maupun hapus semua riwayat.
- **Desain AOSP Pure Android (2 Tab):** Menggunakan tema `DeviceDefault` dengan dukungan **Material You dynamic color** (Android 12+), fallback biru klasik AOSP, tipografi sistem (`sans-serif` & `monospace` tabular), mode **Terang & Gelap**, serta navigasi bawah bergaya pill hanya untuk **Tes** dan **Riwayat**.

---

## Ringkasan Teknis (Ultra-Ringan)

| Komponen | Implementasi |
| :--- | :--- |
| Bahasa | Kotlin (Android SDK murni, 0 dependensi runtime pihak ketiga) |
| Networking | `HttpsURLConnection` + thread pool paralel + buffer 64 KB yang digunakan ulang |
| Database | `SQLiteOpenHelper` bawaan Android (`netcli_speed.db`, v2) |
| UI & Animasi | Native Android Views, `Canvas`, `ValueAnimator` (tanpa Compose/Material Icons berat) |
| Ikon | Adaptive Vector Drawable + fallback PNG terkompresi |
| Optimasi Build | R8 `isMinifyEnabled = true`, `isShrinkResources = true`, `isCrunchPngs = true` |
| Izin Android | `INTERNET` & `ACCESS_NETWORK_STATE` saja (tanpa izin sensitif/runtime popup) |

---

## Build Lokal & Rilis Otomatis

### Build Manual di Komputer
```bash
# Pastikan JDK 21 dan Android SDK API 37.0 sudah terpasang
./gradlew :app:assembleDebug
```
Output APK berada di `app/build/outputs/apk/debug/app-debug.apk`.

### Mengaktifkan Rilis Otomatis di GitHub Actions
Agar push awal dari AI Studio tidak terblokir izin `workflow`, template workflow disimpan di **`docs/release.yml`**.
1. Buka **Settings → Actions → General → Workflow permissions**, pilih **Read and write permissions**, lalu klik **Save**.
2. Buka tab **Actions** → **New workflow** → **set up a workflow yourself**, beri nama **`.github/workflows/release.yml`**, salin isi dari **`docs/release.yml`**, lalu commit ke `main`.
3. GitHub Actions akan otomatis membaca `versionName` dari `app/build.gradle.kts`, membangun **`NetCLI-Speed-v4.0.apk`**, dan menerbitkannya sebagai **Latest** di bagian **Releases** halaman utama repo Anda.

---

## Lisensi & Privasi

**Private / Personal Use Only.** Tidak untuk disebarkan, dipublikasikan ke store, atau digunakan oleh pihak lain tanpa izin pemilik repositori.
