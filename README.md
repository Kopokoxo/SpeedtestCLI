# NetCLI Speed

![Versi](https://img.shields.io/badge/versi-v1.0-1A73E8?style=flat-square)
![Ukuran APK](https://img.shields.io/badge/ukuran%20APK-~161%20KB-137333?style=flat-square)
![Platform](https://img.shields.io/badge/Android-7.0%2B%20(API%2024--37)-3DDC84?style=flat-square)
![Lisensi](https://img.shields.io/badge/penggunaan-pribadi%20(private)-57606F?style=flat-square)

**NetCLI Speed** adalah aplikasi speedtest Android super ringan, cepat, dan minimal dengan antarmuka **AOSP pure Android (Material You)** serta alur kerja dan format keluaran yang terinspirasi dari **Ookla Speedtest CLI**.

> **Catatan Penggunaan Pribadi:** Repositori dan aplikasi ini dibuat **khusus untuk pemakaian pribadi**. Saat mengunggah ke GitHub, pastikan visibilitas repositori diatur ke **Private** dan tidak didistribusikan untuk umum.

---

## Unduh Rilis Terbaru

Setiap kali ada push ke branch `main` atau tag versi `v*`, GitHub Actions otomatis membangun APK yang sudah diringkas (R8 + shrink resources) dan menerbitkannya pada halaman **Releases** di sisi kanan halaman awal repositori ini.

- **Rilis v1.0:** Buka tab **Releases** di halaman utama repositori GitHub ini, lalu unduh file **`NetCLI-Speed-v1.0.apk`**.
- **Ukuran APK:** **~161 KB (0,16 MB)** — tanpa pustaka pihak ketiga berat pada runtime.
- **Minimal Android:** Android 7.0 Nougat (API 24) ke atas.

*(Jika Anda menggunakan tombol unduhan langsung di repositori pribadi, pastikan sudah login ke akun GitHub Anda terlebih dahulu.)*

---

## Fitur Utama

### Pengukuran Kecepatan Real-Time
- **Deteksi ISP & IP Publik Otomatis:** Mengambil informasi jaringan aktif (IP publik, ISP/ASN, dan lokasi/POP) secara real-time melalui endpoint metadata.
- **Daftar Server Ookla & Edge CDN (`-L`):** Mengambil daftar server Speedtest terdekat (`speedtest.net`) beserta Cloudflare Edge otomatis terdekat, lengkap dengan pencarian, filter (`Semua`, `Ookla`, `Edge`), serta fitur **Uji Ping** paralel untuk mengurutkan server tercepat.
- **Ping, Jitter, Packet Loss & Ping Beban:** Mengukur latensi idle (avg/low/high), jitter, persentase packet loss, dan *loaded ping* (indikator bufferbloat) saat download/upload berlangsung.
- **Multi-Stream & Single-Stream:** Beralih cepat antara mode **`--multi`** (4 stream download / 3 stream upload) dan **`--single`** (1 stream) langsung dari layar utama.
- **Pembatalan Instan:** Tombol **Hentikan** langsung memutus seluruh koneksi HTTP aktif tanpa menunggu timeout.

### Pengalaman CLI & Ekspor Hasil
- **Konsol CLI Live:** Menampilkan log pengujian real-time bergaya terminal (`speedtest --multi --server=...`).
- **Format Output Human, JSON & CSV:** Ketuk konsol CLI atau riwayat tes untuk melihat dan menyalin hasil pengujian dalam format **Human-readable**, **JSON**, maupun **CSV** (kompatibel gaya Ookla CLI).

### Riwayat Lokal & Antarmuka AOSP
- **Penyimpanan SQLite Lokal:** Seluruh riwayat tes disimpan secara offline langsung di perangkat menggunakan `SQLiteOpenHelper` bawaan Android (tanpa cloud/akun).
- **Ringkasan Statistik:** Menampilkan total tes, rata-rata download, puncak kecepatan, dan rata-rata ping, lengkap dengan hapus satuan maupun hapus semua riwayat.
- **Desain AOSP Pure Android:** Menggunakan tema `DeviceDefault` dengan dukungan **Material You dynamic color** (Android 12+), fallback biru klasik AOSP, tipografi sistem (`sans-serif` & `monospace` tabular), mode **Terang & Gelap**, serta navigasi bawah bergaya pill untuk **Tes**, **Server**, dan **Riwayat**.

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

## Catatan Penting

Aplikasi ini **tidak** mengunduh atau menjalankan biner eksternal Ookla CLI (sesuai batasan keamanan Android). Daftar server terdekat diambil dari direktori publik Ookla (`speedtest.net/api/js/servers`), sedangkan pengukuran throughput HTTPS menggunakan endpoint kecepatan tinggi Cloudflare Edge (`speed.cloudflare.com`) agar tetap ringan, cepat, dan aman.

---

## Build Lokal & Rilis Otomatis

### Build Manual di Komputer
```bash
# Pastikan JDK 17+ dan Android SDK sudah terpasang
./gradlew :app:assembleDebug
```
Output APK berada di `app/build/outputs/apk/debug/app-debug.apk`.

### Mengaktifkan Rilis Otomatis di GitHub Actions
Agar push awal dari AI Studio tidak terblokir izin `workflow`, template workflow disimpan di **`docs/release.yml`**. Setelah repositori berhasil di-push ke GitHub:
1. Buka **Settings → Actions → General → Workflow permissions**, pilih **Read and write permissions**, lalu klik **Save**.
2. Buka tab **Actions** di repositori GitHub Anda → klik **set up a workflow yourself**.
3. Beri nama file `.github/workflows/release.yml`, lalu salin seluruh isi dari **`docs/release.yml`** (sudah menggunakan **JDK 21**, **Gradle 9.3.1**, dan instalasi **Android SDK API 37.0**) lalu commit ke branch `main`.
4. GitHub Actions akan otomatis membangun **`NetCLI-Speed-v1.0.apk`** dan menerbitkannya di bagian **Releases** halaman utama repositori.
- Tanpa secret tambahan: otomatis membangun APK R8-shrunk (~161 KB) menggunakan keystore debug.
- Dengan secret opsional (`KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD`): otomatis membangun APK **release** yang ditandatangani dengan upload keystore Anda sendiri.

*(Alternatif cepat: Anda juga bisa membuat rilis manual dari menu **Releases → Create a new release**, isi tag `v1.0`, lalu unggah file `app-debug.apk` hasil build lokal.)*

---

## Lisensi & Privasi

**Private / Personal Use Only.** Tidak untuk disebarkan, dipublikasikan ke store, atau digunakan oleh pihak lain tanpa izin pemilik repositori.
