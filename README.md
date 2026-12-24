# Nuna TV

Nuna TV adalah aplikasi pemutar YouTube dan pengelola video offline untuk Android TV maupun ponsel Android dalam satu basis kode Kotlin dan Jetpack Compose. Tampilan dan navigasi menyesuaikan perangkat secara otomatis, mendukung remote D-Pad di TV serta layar sentuh di ponsel tanpa login akun Google.

## Unduh APK (v1.3.17)

APK release terbaru (`v1.3.17`, `versionCode = 21`) didistribusikan lewat **GitHub Releases** (bukan file biner APK di dalam repo). Cek daftar rilis di [GitHub Releases](https://github.com/18mson/nuna-tv/releases) dan metadata update in-app di [`releases/latest.json`](releases/latest.json). Riwayat perubahan lengkap tersedia di [`CHANGELOG.md`](CHANGELOG.md).

| Target Perangkat | Arsitektur ABI | Ukuran (perkiraan) | Berkas APK |
| :--- | :--- | :--- | :--- |
| Ponsel Android 64-bit dan emulator ARM64 | `arm64-v8a` | ~3,9 MB | [nuna-tv-v1.3.17-arm64-v8a.apk](https://github.com/18mson/nuna-tv/releases/download/v1.3.17/nuna-tv-v1.3.17-arm64-v8a.apk) |
| Android TV dan proyektor 32-bit | `armeabi-v7a` | ~3,9 MB | [nuna-tv-v1.3.17-armeabi-v7a.apk](https://github.com/18mson/nuna-tv/releases/download/v1.3.17/nuna-tv-v1.3.17-armeabi-v7a.apk) |

Contoh pemasangan melalui ADB (setelah APK diunduh):

```bash
# Untuk ponsel Android (arm64-v8a)
adb install -r nuna-tv-v1.3.17-arm64-v8a.apk

# Untuk Android TV / proyektor (armeabi-v7a)
adb -s <IP_TV>:5555 install -r nuna-tv-v1.3.17-armeabi-v7a.apk
```

Catatan build: rilis `v1.3.4` sampai `v1.3.17` ditandatangani dengan **debug signing** agar kompatibel untuk update langsung (tanpa uninstall) dari rilis sebelumnya. Konfigurasi `keystore.properties` tetap disiapkan untuk migrasi ke release keystore tetap di rilis berikutnya (migrasi key akan butuh strategi uninstall/reinstall).

Catatan ukuran: APK v1.3.17 saat ini ~3,9 MB per ABI karena migrasi ke jalur cepat murni Kotlin tanpa `youtubedl-android`/FFmpeg. Mode Sedang Hemat tidak lagi memakai transcode Media3; format HEVC/VP9/H.264 diunduh langsung setelah decoder perangkat diverifikasi. Untuk distribusi, unggah APK sebagai aset GitHub Release dan gunakan `releases/latest.json` untuk in-app update.

## Fitur Utama

### Beranda Video Offline (Pustaka Offline) & Multi-Kategori
- **Dukungan Multi-Kategori per Video**: Satu video dapat dimasukkan ke dalam beberapa kategori sekaligus dengan dialog pilihan checklist multi-select yang praktis.
- **Pemutaran Kategori Instan (Play & Shuffle)**: Di samping nama setiap kategori, tersedia tombol **Putar (Play A-Z)** untuk memutar seluruh video urut abjad, serta tombol **Acak (Shuffle)** untuk langsung memutar video secara acak.
- **Deteksi Kategori Otomatis**: Mendeteksi kategori secara cerdas saat video diunduh berdasarkan kategori YouTube resmi, tag, judul, dan nama channel, dilengkapi tombol otomatisasi untuk merapikan kategori lama.
- **Kartu Unduhan Realtime**: Video langsung tampil di Beranda sejak badge **“Menyiapkan…”** dengan skeleton loading dan overlay progres setengah transparan sesuai kemajuan unduhan. Metadata kartu diambil lewat jalur cepat Innertube/cache resolve pemutaran (bukan ekstraksi yt-dlp penuh yang diulang di fase download), status unduhan orphan dari proses yang mati di tengah jalan dibersihkan otomatis saat aplikasi dibuka, dan teks tahap pada notifikasi menunjukkan fase saat ini (“Mengambil info…”, “Memilih format…”, “Video/Audio/Menggabungkan”).
- **Navigasi TV & Ponsel**: Tahan tombol `OK` (650 ms) atau tekan tombol `Menu`, `Info`, `Delete`, atau `Merah` pada remote TV untuk membuka dialog aksi kartu; pada versi ponsel tersedia tombol menu di setiap kartu.

### Tab YouTube, Halaman Channel & Shorts
- **Jelajah Channel YouTube Lengkap**: Halaman channel menampilkan banner resmi, avatar foto profil, nama channel, handle (`@...`), deskripsi, serta kolom pencarian khusus di dalam channel (*"Cari di channel ini..."*) dan tab filter (*"Semua"*, *"Populer"*).
- **Beranda & Feed Adaptif**: State dan posisi scroll tersimpan persisten saat berpindah tab maupun kembali dari pemutar video.
- **YouTube Shorts**: Rak khusus Shorts di Beranda, tab/grid vertikal 9:16, serta gestur swipe atas/bawah di pemutar untuk berpindah video secara mulus.
- **Header Mobile & Input TV**: Pencarian mobile satu baris ringkas dengan bottom sheet Filter & Riwayat, tombol tempel tautan instan, dan gestur tarik untuk menyegarkan (*Pull-to-Refresh*). Di TV tersedia popup keyboard virtual QWERTY dengan sudut melengkung yang konsisten.

### Pemutar Video, Background Audio, PiP & Mini Player
- **ExoPlayer Berkecepatan Tinggi**: Jalur cepat Innertube `/youtubei/v1/player` tanpa overhead Python untuk memulai video instan, prefetch video berikutnya di latar belakang, dan dukungan siaran langsung **Live (HLS/DASH)**.
- **Penyimpanan Posisi Tonton Terakhir (`PlaybackPositionStore`)**: Melanjutkan pemutaran video secara otomatis dari posisi terakhir saat video dibuka kembali.
- **Pemutaran Latar Belakang (Background Audio)**: Berjalan melalui `MediaPlaybackService` dan notifikasi `MediaStyle` (opsional, dapat diaktifkan di Settings).
- **Jendela Popup / Picture-in-Picture (PiP)**: Mendukung mode PiP di ponsel dengan integrasi kontrol pemutaran audio di latar belakang.
- **Mini Player**: `MiniPlayerBar` interaktif di atas bilah navigasi bawah saat pemutar diperkecil.
- **Menu Pengaturan Pemutar Bersih**: Menu atas (`DPAD_UP` di TV atau ikon Pengaturan di HP) menyediakan akses ke channel utama, audio boost (`LoudnessEnhancer` hingga +18 dB), filter keterlihatan gambar (**Normal**, **Cerah**, **Proyektor**), autoplay, resolusi online, dan tombol unduh. Pada mode ponsel, menu otomatis tertutup saat layar di luar menu disentuh.
- **Filter Keterlihatan Video (Mode Proyektor)**: Meningkatkan keterbacaan gambar secara real-time melalui `TextureView` dan `ColorMatrixColorFilter` (preset **Normal**, **Cerah**, dan **Proyektor**). Preset **Cerah** dan **Proyektor** memakai kontras yang di-anchor di pivot midtone — bukan offset kecerahan positif yang justru mengangkat titik hitam menjadi abu-abu — sehingga warna hitam tetap hitam, separasi tonal wajah/garis diperbesar, dan saturasi dinaikkan agar tayangan tetap jelas di ruangan terang/lampu menyala maupun melalui proyektor. Dapat diatur dari menu **Pengaturan** atau tombol **Gambar** di pemutar.

### Pengaturan Resolusi Unduhan & Personalisasi Tema
- **Tingkatan Resolusi Unduhan Adaptif**:
  - **Tinggi**: 1080p - 2K (memilih kualitas terbaik yang tersedia).
  - **Sedang**: 720p - 480p (keseimbangan kualitas dan ukuran).
  - **Sedang Hemat**: mengunduh 480p sekali tanpa transcode, dengan format dipilih dari decoder yang benar-benar tersedia di perangkat. Urutannya `HEVC + AAC`, lalu `VP9 + Opus` (WebM), lalu `H.264 + AAC` (MP4). Sebelum memilih, aplikasi mencocokkan MIME dan resolusi stream dengan `MediaCodecList` sekaligus menguji `MediaCodec.configure()` pada codec tersebut, jadi format yang diunduh sudah dipastikan dapat dibuka perangkat. Tidak ada encode ulang dan tidak ada unduhan kedua ke Rendah. Login YouTube bersifat opsional.
  - **Rendah**: 360p - 240p (hemat kuota dan memori).
  - **Audio Saja**: mengekstrak format audio terbaik (M4A/MP3).
- **Hidden Setting (Easter Egg)**: Ketuk 5x pada opsi resolusi unduhan untuk beralih antara tingkatan adaptif dan rincian angka resolusi manual (1080p, 720p, 480p, 360p, 240p, Audio), dan ketuk 5x lagi untuk kembali.
- **Material 3 Expressive & Tema Warna**:
  - Pilihan tema warna dinamis (**Ungu**, **Merah**, **Biru**, **Coklat**) yang diterapkan seragam ke seluruh komponen aplikasi.
  - Mode Gelap (*Dark Mode*) dan Terang (*Light Mode*).
  - Floating pill navigation bar modern untuk ponsel portrait.
  - Bebas dari border line kasar untuk tampilan yang lebih halus dan modern.

## Teknologi yang Digunakan

- Bahasa & UI: Kotlin built-in AGP 9, Jetpack Compose BOM `2026.12.00`, Material 3 Expressive, Compose for TV `1.1.0`/`1.0.0`, minSdk `24`, targetSdk `35`, compileSdk `37` (minor `1`)
- Pemutar media: AndroidX Media3 ExoPlayer, HLS, DASH & UI `1.11.1`, serta AndroidX Media Compat `1.8.0`
- Penyimpanan & preferensi: Room `2.8.5` (KSP) dan DataStore Preferences `1.3.0`
- Ekstraktor & pengunduh video: resolver Innertube native Kotlin, OkHttp HTTP/1.1 IPv4-first, Android MediaMuxer, dan Media3 Transformer. FFmpeg serta `youtubedl-android` tidak diperlukan untuk jalur download utama.
- Pemuatan gambar: Coil Compose `2.7.0`
- Build: AGP `9.5.3`, Gradle `9.6.0`

## Cara Build dari Kode Sumber

1. Pastikan Android SDK platform `37.1` dan JDK 17+ tersedia (library Compose terbaru mewajibkan compileSdk 37.1; AGP 9 memakai built-in Kotlin sehingga plugin `org.jetbrains.kotlin.android` tidak lagi diterapkan). Bila Java sistem tidak terpasang (misalnya macOS tanpa Java Runtime), arahkan `JAVA_HOME` ke OpenJDK 17 yang tersedia, contoh Homebrew:
   ```bash
   export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
   ```
   JBR bawaan Android Studio juga dapat dipakai.
2. Sesuaikan `sdk.dir` pada file `local.properties` bila tidak memakai Android Studio secara langsung.
3. Jalankan perintah berikut dari root proyek:

```bash
./gradlew assembleRelease
```

Catatan: jangan menambahkan `-x lintVitalRelease` — task tersebut tidak tersedia pada kombinasi Gradle wrapper 9.6.0 / AGP 9.5.3 saat ini dan build akan gagal sebelum kompilasi. Peringatan deprecation (mis. `MediaSessionCompat`, Slider/TextField Compose lama) dapat diabaikan untuk build rilis ini.

Hasil build akan dibuat terpisah di `app/build/outputs/apk/release/` untuk `arm64-v8a` dan `armeabi-v7a`.

## Kredit

Nuna TV berjalan dengan dukungan berbagai proyek sumber terbuka berikut:

- [youtubedl-android](https://github.com/junkfood02/youtubedl-android) (`io.github.junkfood02.youtubedl-android` oleh JunkFood02 serta basis awal dari `yausername`) yang menyediakan integrasi Python dan runtime ekstraksi di Android.
- [yt-dlp](https://github.com/yt-dlp/yt-dlp) untuk mengambil metadata video, daftar resolusi stream, dan pengunduhan media.
- [FFmpeg](https://ffmpeg.org/) untuk menggabungkan stream video dan audio serta memproses berkas media hasil unduhan.
- AndroidX Media3 (ExoPlayer), Jetpack Compose, Compose for TV, Room, WorkManager, dan DataStore dari tim Android Open Source Project (Google) untuk pemutar media, antarmuka, penyimpanan lokal, dan tugas latar belakang.
- [Coil](https://github.com/coil-kt/coil) untuk pemuatan gambar thumbnail di Jetpack Compose.
- Kotlin dan Kotlinx Coroutines dari JetBrains.

## Lisensi

Proyek ini dirilis di bawah lisensi MIT. Lihat berkas [`LICENSE`](LICENSE) untuk ketentuan lengkap.
