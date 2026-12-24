# Changelog

## [1.3.17] - 2026-12-24

### Diperbaiki
- **Sedang Hemat memilih codec dari kemampuan decoder yang diverifikasi**: sebelum memilih format, aplikasi mencocokkan MIME, resolusi, dan `MediaCodec` dengan stream YouTube. Decoder yang hanya ada di daftar tetapi gagal `configure()` dilewati, sehingga video tidak diunduh dengan format yang tidak bisa diputar.
- **Urutan format Sedang Hemat**: `HEVC + AAC` bila decoder HEVC hardware lolos verifikasi, lalu `VP9 + Opus` (WebM) bila decoder VP9 hardware lolos verifikasi, lalu `H.264 + AAC` (MP4). Semua jalur mengunduh sekali tanpa encoder dan tanpa download kedua.
- **Error "format tidak didukung"**: VP9 hanya dipasangkan dengan audio Opus yang valid untuk WebM, AV1 tidak lagi masuk jalur VP9, dan fallback MP4 memilih stream H.264 secara eksplisit. File sementara dibersihkan sebelum pindah jalur.
- **Transcode Sedang Hemat dihapus**: `transcodeHeight` dimatikan, jadi HP, TV, dan projector tidak lagi menjalankan percobaan encoder, encode ulang bitrate, atau fallback unduh ulang ke Rendah.
- **Progress download tidak mundur**: retry jaringan dan pergantian jalur format tidak lagi menurunkan angka progres di notifikasi dan kartu unduhan.
- **Resolve gagal `HTTP 400` padahal sudah login**: Client device Innertube (`VISIONOS`, `IOS_PRODUCER`, `ANDROID_VR`) tidak mendukung cookie sesi (`SUPPORTS_COOKIES` di yt-dlp). Sebelumnya aplikasi selalu melampirkan `Cookie` + `Authorization: SAPISIDHASH` ke semua client, sehingga setelah login YouTube menolak seluruh permintaan `/youtubei/v1/player` dengan HTTP 400 dan video gagal diputar. Cookie/auth kini hanya dikirim ke client yang memang mendukung cookie, dan jalur cepat memakai client device tanpa cookie sama sekali.
- **visitorData harus anonim untuk client device**: Jalur cepat kini selalu mengambil `visitorData` dari homepage `www.youtube.com` memakai cookie consent saja (`SOCS=CAISAiAD`), bukan cookies akun. `visitorData` yang terikat sesi login dipakai bersama request tanpa cookie dan ikut memicu penolakan. Nilai tersimpan diverifikasi panjangnya (~450 karakter) dan diberi versi baru, jadi sisa `visitorData` pendek/basi dari versi sebelumnya otomatis dibuang saat upgrade.
- **Pemutaran putus di tengah video**: DataSource stream menyambung chunk range 2 MB secara transparan dalam satu `open()` dan melaporkan panjang total dari `Content-Range` ke Media3 (dibatasi sisa resource saat seek dekat akhir file). Sebelumnya `ProgressiveMediaPeriod` mengira video selesai di akhir chunk pertama dan `SimpleCache` menyimpan metadata panjang terpotong yang permanen. Chunk yang terputus di tengah koneksi kini disambung ulang otomatis dari posisi terakhir, dan client stream memakai read timeout 45 detik supaya jaringan TV yang lambat tidak diputus di tengah chunk.
- **`ANDROID_VR` hanya fallback terakhir**: URL stream dari `ANDROID_VR` 1.65.10 terverifikasi memberi HTTP 403 untuk range setelah beberapa MB pertama, jadi client ini tidak lagi ikut race dengan `VISIONOS`/`IOS_PRODUCER` yang stabil 206 sampai akhir file. `VISIONOS` selalu diprioritaskan bila berhasil.
- **Pemutar TV tidak lagi turun kualitas saat error di tengah film**: Pemulihan otomatis me-resolve ulang URL segar di kualitas yang sedang ditonton dan melanjutkan dari posisi terakhir. Fallback ke stream muxed hanya dilakukan bila kegagalan terjadi di awal pemutaran.
- **Deteksi sesi login**: Sesi dianggap valid hanya bila cookie memuat `LOGIN_INFO` plus salah satu `SAPISID`/`__Secure-1PAPISID`/`__Secure-3PAPISID`, sama seperti aturan yt-dlp. `Authorization` memakai format multi-skim (`SAPISIDHASH`/`SAPISID1PHASH`/`SAPISID3PHASH`) dengan `X-Origin` dan `X-Goog-AuthUser` yang sesuai.
- **Tombol Login di layar error pemutar**: Bila error stream meminta login/verifikasi/sesi, layar error pemutar menampilkan tombol **Login YouTube** yang langsung membuka jendela login lalu memuat ulang stream.
- **Log debug stream**: Kegagalan HTTP/offset, posisi tayang, kualitas, panjang `visitorData`, dan status sesi kini tercatat di `DebugLogStore` untuk diagnosa langsung dari perangkat TV.

## [1.3.16] - 2026-12-23

- **Playlist lokal**: buat playlist, tambahkan video offline dari dialog opsi video, simpan urutan item, dan hapus playlist melalui Room.
- **Subtitle offline**: caption pertama yang tersedia dari YouTube disimpan sebagai WebVTT dan dimuat saat video lokal diputar.
- **Pembersihan storage**: Settings menyediakan pembersihan file sementara `.part`, `.temp`, dan `.ytdl` dari lokasi download serta cache aplikasi.
- **Migration database**: metadata subtitle dan tabel playlist lokal dimigrasikan tanpa menghapus data lama.

## [1.3.15] - 2026-12-23

- **Batas direct codec Sedang Hemat dinaikkan menjadi 120% dari ukuran Rendah**: VP9/AV1 480p diberi ruang lebih untuk kualitas gambar, tetapi tetap diprobe sebelum download agar stream yang terlalu besar ditolak tanpa membuang kuota.
- **Prioritas codec direct diperjelas**: VP9 dipilih sebelum AV1 untuk kompatibilitas Android TV yang lebih luas.
- **Resolver anonim YouTube Music**: menambahkan percobaan client `WEB_REMIX` dengan fallback ke client anonim lain.

Semua perubahan penting pada proyek Nuna TV dicatat di dokumen ini mengikuti format Semantic Versioning (`MAJOR.MINOR.PATCH`).

## [1.3.14] - 2026-12-23

### Diubah
- **Target bitrate Sedang Hemat kini adaptif per-video**: Sebelumnya dikunci tetap 400 kbps video + 64 kbps audio, padahal bitrate total stream Rendah YouTube ternyata hanya ~250 kbps (terukur: video 3:14 Rendah 6,1 MB vs Sedang Hemat lama 11,6 MB). Kini target dihitung dari ukuran stream Rendah video itu sendiri (probe `Content-Range` stream ≤240p dibagi durasi; audio 20% total, dibatasi 32–64 kbps, video minimal 128 kbps). Bila probe gagal, fallback ke 200 kbps video + 48 kbps audio.
- **Loop koreksi bitrate transcode**: Sebagian encoder mengabaikan bitrate rendah yang diminta (terukur di emulator: permintaan total 252 kbps menghasilkan ~350 kbps). Hasil encode pertama kini diukur, dan bila >12% di atas target, video di-encode ulang sekali dengan bitrate yang diskalakan proporsional. Resolusi tetap 480p (best-effort mengikuti kemampuan encoder perangkat).
- **Codec modern HEVC-first untuk Sedang Hemat**: Bila perangkat punya encoder HEVC hardware, video di-encode HEVC (kualitas per-bit lebih baik daripada H.264 pada ukuran yang sama) dengan fallback otomatis ke H.264 bila gagal — termasuk bila encoder fallback Media3 diam-diam menurunkan resolusi di bawah 480p, hasil codec tersebut ditolak. Sedang Hemat juga mencoba jalur hemat-kuota tanpa transcode (stream VP9 YouTube diunduh apa adanya sebagai WebM) bila respons client menyediakannya; saat ini client Innertube anonim yang dipakai app hanya mengembalikan AVC, jadi jalur tersebut pasif dan transcode yang berjalan.

## [1.3.13] - 2026-12-22

### Ditambahkan
- **Preset unduhan Sedang Hemat**: Tingkatan baru di Pengaturan Resolusi Unduhan. Video diunduh pada 480p lalu di-encode ulang (Media3 Transformer, H.264+AAC) dengan bitrate video 400 kbps dan audio 64 kbps &mdash; setara preset Rendah &mdash; sehingga ukuran file akhir mendekati Rendah untuk durasi yang sama. Progres transcode tampil pada notifikasi/kartu unduhan ("Memampatkan ke 480p..."); bila transcode gagal di perangkat, file sumber tetap disimpan apa adanya.
- **Progres muxing unduhan berjenjang**: Tahap penggabungan stream video+audio (MediaMuxer) kini melaporkan progres berdasarkan byte yang disalin (petakan ke 90&ndash;95%; 90&ndash;92% untuk Sedang Hemat sebelum transcode), sehingga kartu unduhan di TV tidak lagi terlihat stuck di 94%.

### Diubah
- **Redesain tampilan TV & ponsel**: Rail navigasi TV dengan aksen warna terpilih, navbar pill melayang kaca (glassmorphic) di ponsel, overlay pemutar TV baru (top bar, progress bar ramping, panel "Pengaturan Pemutar" dengan tile Resolusi/Audio Boost/Filter Gambar/Unduhan/Autoplay), penyelarasan palet warna tema terang, serta styling MiniPlayer dan dialog yang konsisten (`versionCode = 17`).

## [1.3.12] - 2026-12-22

Migrasi penuh ke jalur cepat murni Kotlin (HTTP/1.1 + IPv4-first + login YouTube WebView + native `MediaMuxer`) dan penghapusan dependensi `youtubedl-android`/`FFmpeg` sehingga ukuran APK jauh lebih kecil dan penggunaan RAM lebih ringan (`versionCode = 16`).

### Ditambahkan
- **Login YouTube WebView (`YoutubeSignInActivity`)**: Opsi Login / Ganti Akun / Logout di Pengaturan agar jalur cepat memakai cookies sesi akun (`Cookie` + `Authorization: SAPISIDHASH`) untuk melewati *bot check* YouTube.
- **Mode Log Debug bawaan (`DebugLogStore`)**: Tombol **Lihat / Salin Log Debug** di Pengaturan untuk melihat dan menyalin log diagnosa langsung tanpa perlu ADB.
- **Disk cache ExoPlayer (`SimpleCache`)**: Cache stream progresif non-live (128 MB LRU) dengan `customCacheKey` terpisah untuk video dan audio.
- **Direct parallel download + native muxing**: `downloadVideoFast` mengunduh video dan audio secara paralel per chunk 4 MB via `FastHttpClient` dan menggabungkannya secara native dengan `MediaExtractor` + `MediaMuxer`.
- **Cover thumbnail lokal untuk offline**: Cover video (`<videoId>.jpg`) kini ikut diunduh dan disimpan lokal saat unduhan selesai.

### Diubah
- **Hapus `youtubedl-android` & `FFmpeg`**: Mengurangi ukuran APK debug dari ~72–79 MB menjadi ~25 MB dan menghilangkan overhead proses Python/FFmpeg.
- **Client InnerTube diperbarui**: Menggunakan `VISIONOS`, `IOS_PRODUCER`, dan `ANDROID_VR` dengan `visitorData` yang diambil & di-cache dari YouTube, plus reset `visitorData` otomatis saat mendeteksi *bot check*.

### Diperbaiki
- **Metadata audio-only offline**: Judul, subtitle/channel, durasi, dan cover thumbnail kini diperbarui ulang dari cache resolve setelah `downloadVideoFast` selesai agar tidak tersimpan sebagai `"YouTube Video (<id>)"`.
- **Short-circuit *bot check***: Jika jalur cepat mendapat `LOGIN_REQUIRED` tanpa cookie login, aplikasi langsung menampilkan pesan yang jelas tanpa menunggu fallback panjang.

## [1.3.11] - 2026-12-14

Perbaikan pemutaran video unduhan dari folder publik di Android TV, thumbnail hasil impor, dan klik putar yang membuat aplikasi keluar (`versionCode = 15`). Terverifikasi di emulator Android TV: video dari folder publik ter-import, thumbnail tampil, dan terputar tanpa crash.

### Diperbaiki
- **Video folder publik tidak terbaca**: Manifest kini mendeklarasikan `READ_EXTERNAL_STORAGE` (`maxSdkVersion="32"`) di samping `READ_MEDIA_VIDEO`, dan aplikasi meminta izin storage saat dibuka. Sebelumnya video hasil export di `Download/NunaTV` tidak bisa dipindai/diputar sama sekali di Android ≤12 (izin tidak dideklarasikan) dan Android 13+ (izin tidak pernah diminta).
- **Thumbnail hasil impor kosong**: Video yang diimpor dari pemindaian folder tanpa ID YouTube asli kini dibuatkan thumbnail dari frame video itu sendiri (tersimpan sebagai JPG lokal), bukan URL `img.youtube.com` palsu dari hash nama file yang selalu 404.
- **Klik video unduhan membuat aplikasi keluar**: Penyiapan player lokal dan preload thumbnail notifikasi kini dibungkus penanganan error — kegagalan saat memutar video unduhan menjadi layar error player “Ketuk Coba Lagi”, bukan crash yang menutup aplikasi.

## [1.3.10] - 2026-12-14

Perbaikan pemutaran stream yang error di tengah video, pagination scroll hasil pencarian, kartu aktif inversi warna dengan tanggal posting, serta penyesuaian player portrait (`versionCode = 14`).

### Ditambahkan
- **Pagination scroll hasil pencarian**: Halaman berikutnya dimuat otomatis saat scroll/fokus mendekati akhir daftar (grid TV/Shorts dan list mobile) berbasis continuation token Innertube, dengan footer “Memuat video lain…”. Berlaku untuk hasil pencarian, chip kategori, tab Live, dan tab Shorts; hasil digabung dengan dedup per `videoId` dan halaman basi dari query lama dibuang.
- **Tanggal posting video**: Kartu pencarian menampilkan waktu posting relatif dari YouTube (mis. “3 hari yang lalu”); kartu video terunduh menampilkan tanggal unduh. Tanggal ikut tersimpan di riwayat tontonan.
- **Teks tahap saat menyiapkan video**: Layar loading kini menampilkan tahap prosesnya (“Menghubungi YouTube (jalur cepat)…”, “Jalur cepat gagal, memakai yt-dlp…”) dan durasi resolve tiap jalur dicatat di logcat.

### Diubah
- **Kartu aktif inversi warna**: Kartu video yang terpilih memakai inversi warna tema (tema gelap: bg putih/teks hitam; tema terang: bg hitam/teks putih) di kartu YouTube TV, Home, dan Downloads. Scale dan shadow kartu dihapus, tinggi blok info dikunci (judul selalu 2 baris, baris meta dan tanggal selalu dirender, ruang progress bar dicadangkan) agar tinggi row konsisten saat fokus berpindah.
- **Player portrait**: Pill “Pengaturan” di bar atas player dihapus khusus split view portrait (pengaturan kini lewat tombol kualitas di bawah player); slider seekbar dipadatkan dan tombol tengah diperkecil agar responsif di area player yang pendek. Tampilan TV tidak berubah.

### Diperbaiki
- **Video error di tengah pemutaran**: Header `Range` default 1 MB dihapus. Stream progresif googlevideo kini dimuat per chunk 1 MB dengan range terbatas (`BoundedRangeHttpDataSource`) karena server menolak request tanpa Range maupun range terbuka (HTTP 403) — sebelumnya request lanjutan ExoPlayer memakai range terbuka sehingga pemutaran selalu gagal setelah chunk pertama habis. Recovery error kini bisa mencoba ulang setelah jeda 2 menit dan melanjutkan dari posisi terakhir; log error mencatat kode HTTP dan posisi.
- **“Coba Lagi” tidak bisa dikonfirmasi di TV**: `onPreviewKeyEvent` player tidak lagi menelan DPAD_CENTER saat loading/error (sebelumnya ditelan sebagai toggle play/pause sebelum tombol sempat menerima), dan fokus D-Pad otomatis berpindah ke tombol “Coba Lagi” saat error muncul.
- **“Menyiapkan video…” terlalu lama**: Probe URL video dan audio pada jalur cepat Innertube kini paralel, budget jalur cepat diperpanjang 4,5→6 detik, timeout probe dipadatkan, dan resolve yt-dlp kedua untuk opsi kualitas ditunda 5 detik agar tidak merebut CPU TV dari buffering awal.

## [1.3.9] - 2026-12-13

Perbaikan pemutaran & unduhan YouTube yang berhenti bekerja karena perubahan server YouTube, plus pembaruan menyeluruh dependensi build (`versionCode = 13`).

### Diperbaiki
- **Client yt-dlp `ios`/`android` tidak lagi memberikan format**: Sejak perubahan YouTube 2026, `player_client=ios` kosong (hanya storyboard) dan `android` hanya menyisakan muxed 360p. Ekstraksi & unduhan yt-dlp kini mencoba client default (QuickJS/EJS) lebih dulu, baru kombinasi lama sebagai fallback; hasil berisi storyboard saja kini diperlakukan sebagai kegagalan agar rantai fallback lanjut.
- **Jalur cepat Innertube menyerahkan URL mati**: Client `ANDROID_VR` (adaptif hanya `signatureCipher`, muxed selalu 403) dihapus dari kandidat, versi client ANDROID/iOS diperbarui, dan stream muxed kini ikut diuji 1-byte — bila semua opsi terblokir, kandidat dibuang dan pemutaran lanjut ke fallback yt-dlp alih-alih gagal total di player.
- **Update binary yt-dlp yang beku**: Bila semua client ekstraksi/unduhan gagal, aplikasi kini memaksa update binary yt-dlp (melewati throttle 24 jam) lalu mencoba sekali lagi.

### Diubah
- **Dependensi diperbarui ke versi stabil terbaru**: AGP `9.5.3` (built-in Kotlin, plugin `kotlin-android` dihapus), Kotlin `2.3.21`, KSP `2.3.15`, Compose BOM `2026.12.00`, Media3 `1.11.1`, Room `2.8.5`, Navigation `2.10.2`, WorkManager `2.12.0`, DataStore `1.3.0`, Core-ktx `1.19.1`, Lifecycle `2.11.1`, Activity Compose `1.13.0`, Coroutines `1.11.0`, Media Compat `1.8.0`, TV Material `1.1.0`. compileSdk naik ke `37` (minor `1`) untuk memenuhi syarat library terbaru; minSdk/targetSdk tidak berubah.

## [1.3.8] - 2026-12-10

Perbaikan download yang stuck/lama memulai, filter Proyektor untuk ruangan terang, dan konsistensi fokus tombol Pengaturan di TV/proyektor (`versionCode = 12`).

### Diperbaiki & Dioptimalkan
- **Download stuck di 0%**: Mengatasi unduhan yang menggantung di badge 0% selamanya. Record `QUEUED`/`DOWNLOADING` orphan dari proses yang mati di tengah jalan kini dibersihkan otomatis saat aplikasi dibuka (`deleteStaleDownloads`) dan saat download ulang dicoba; exception apa pun selama proses download kini menangani pembersihan record + notifikasi gagal, bukan meninggalkan kartu yatim.
- **Unduhan mulai lebih cepat**: Metadata kartu (judul, channel, durasi, thumbnail, kategori/tag) diambil lewat jalur cepat Innertube/cache resolve pemutaran, bukan ekstraksi yt-dlp penuh yang sebelumnya diulang lagi di fase download. Timeout fase metadata dibatasi 15 detik dan bila gagal unduhan langsung lanjut dengan metadata fallback. Notifikasi menampilkan teks tahap (“Mengambil info…”, “Memilih format…”, “Video/Audio/Menggabungkan”) dan badge kartu saat menyiapkan berubah dari “0%” menjadi “Menyiapkan…”.
- **Update yt-dlp dibatasi**: Pengecekan/update binary yt-dlp saat aplikasi dibuka kini maksimal sekali per 24 jam, agar tidak bersaing dengan inisialisasi Python saat unduhan pertama dimulai.
- **Filter Proyektor/ruangan terang**: Kontras preset **Cerah** dan **Proyektor** kini di-anchor di pivot midtone alih-alih offset kecerahan positif, sehingga titik hitam tetap hitam (tidak terangkat menjadi abu-abu oleh cahaya lampu) dan separasi tonal wajah/garis tetap terbaca di ruangan terang.
- **Fokus tombol Pengaturan konsisten di TV/proyektor**: Tombol **Amankan Video**, **Pindai/Impor**, **Cek Pembaruan**, **Unduh & Pasang**, dan **Bersihkan Cache APK Update** kini memakai `dpadFocusable` gaya `PILL` yang sama dengan kartu opsi Pengaturan lainnya (border + scale saat fokus), dengan parameter `hasOwnFocusable` di `dpadFocusable` untuk menghindari focus node ganda pada Material Button.

## [1.3.7] - 2026-12-09

Perbaikan deteksi file hasil unduhan pada filesystem Android dengan timestamp berpresisi detik (`versionCode = 11`).

### Diperbaiki
- **Deteksi hasil unduhan**: Memberi toleransi timestamp 2 detik agar file yang berhasil diunduh tidak dianggap hilang pada filesystem yang membulatkan waktu modifikasi.

## [1.3.6] - 2026-12-09

Perbaikan pemutaran video YouTube di ponsel dan inisialisasi yt-dlp pada APK release (`versionCode = 10`).

### Diperbaiki
- **Inisialisasi yt-dlp di APK release**: Mengembalikan ekstraksi pustaka native agar `libpython.zip.so` tersedia di `nativeLibraryDir`; konfigurasi packaging sebelumnya menyebabkan yt-dlp gagal diinisialisasi.
- **Fallback pemutaran stream**: Saat stream adaptif gagal, pemutar mencoba stream muxed, lalu mencoba ulang melalui yt-dlp jika opsi muxed tidak tersedia.
- **Coba Lagi**: Cache URL stream yang gagal dibuang agar pemutaran ulang memperoleh URL baru.

## [1.3.5] - 2026-12-09

Pembaruan mekanisme update aplikasi dari dalam aplikasi (cek update, unduh APK sesuai ABI, pasang lewat installer Android) serta pembersihan cache APK update.

### Ditambahkan
- **Pembaruan Aplikasi (In-App Update)** di layar Pengaturan: cek versi terbaru, tampilkan info versi/ABI, unduh APK update sesuai arsitektur perangkat (`arm64-v8a` / `armeabi-v7a`), lalu buka installer Android.
- **Verifikasi SHA256** untuk APK update sebelum proses pemasangan (jika hash tersedia di manifest).
- **Pembersihan Cache APK Update**: tombol manual di Pengaturan, pembersihan otomatis file update lama/stale saat aplikasi dibuka, dan pembersihan APK lama setelah unduhan update baru berhasil.
- **Manifest Update (`latest.json`) + script generator** (`scripts/generate_latest_json.py`) untuk menyiapkan metadata rilis GitHub.
- **Konfigurasi signing release via `keystore.properties`** (template: `keystore.properties.example`) agar rilis dapat ditandatangani konsisten untuk update in-app.

### Catatan
- Instalasi update tetap memerlukan konfirmasi pengguna Android (tidak silent install).
- Untuk distribusi publik, gunakan signing release yang konsisten dan unggah APK + `latest.json` ke GitHub Release.

## [1.3.4] - 2026-12-05

Pembaruan filter video khusus proyektor/ruangan terang (`Normal`, `Cerah`, `Proyektor`), perbaikan pemulihan video offline & migrasi database yang aman, serta penyempurnaan navigasi remote TV (`versionCode = 8`).

### Ditambahkan
- **Filter Keterlihatan Video (Mode Proyektor)**:
  - Menambahkan `ProjectorVideoMode` dengan tiga preset: **Normal** (warna asli), **Cerah** (sedikit meningkatkan kecerahan, kontras, dan saturasi), serta **Proyektor** (peningkatan kecerahan, kontras, dan warna lebih tinggi untuk ruangan terang atau tampilan proyektor).
  - Menerapkan render video berbasis `TextureView` (`player_view_texture.xml`) dengan `ColorMatrixColorFilter` melalui `setLayerPaint` agar filter bekerja mulus dan real-time di semua versi Android.
  - Dapat diatur melalui menu **Pengaturan -> Keterlihatan Video** maupun diubah langsung dari tombol cepat **Gambar** di bar atas pemutar video.
- **Pemulihan Video Offline Otomatis**: Saat aplikasi dimulai, `NunaTvApplication` memindai folder internal maupun folder publik `Download/NunaTV` untuk memulihkan video offline yang belum tercatat di database, lengkap dengan ekstraksi durasi (`MediaMetadataRetriever`) dan deteksi kategori otomatis.

### Diperbaiki & Dioptimalkan
- **Migrasi Database Room yang Aman (`MIGRATION_1_3`, `MIGRATION_2_3`)**: Menambahkan migrasi eksplisit untuk tabel `subscribed_channels` agar data video offline tidak terhapus saat upgrade dari versi lama.
- **Navigasi Remote TV/Proyektor**: Menahan tombol panah kiri (`DPAD_LEFT`) saat durasi pemutaran > 10 detik (atau tidak ada video sebelumnya) kini mengulang video dari awal (`00:00`) sebelum berpindah ke video sebelumnya.

## [1.3.3] - 2026-11-16

Pembaruan stabilitas orientasi player mobile, penguncian vertikal YouTube Shorts, pencegahan pemutaran Shorts pada antrean/rekomendasi, reposisi slider kontrol di batas video, dan animasi mulus transisi mini player (`versionCode = 7`).

### Diperbaiki & Dioptimalkan
- **Stabilitas Orientasi Fullscreen Landscape**: Memindahkan `PlayerScreen` menjadi root overlay di atas `AdaptiveScaffold` pada `MainActivity` sehingga saat beralih ke mode landscape horizontal di ponsel, layar tidak ter-dispose dan orientasi tidak lagi terpental kembali ke mode potret.
- **Penguncian Layar Shorts Vertikal**: Menetapkan orientasi permanen Portrait untuk video YouTube Shorts dan menyembunyikan tombol rotasi horizontal, sehingga video vertikal selalu ditampilkan penuh secara vertikal.
- **Penyaringan Shorts Menyeluruh pada Antrean & Rekomendasi**: Saat opsi *"Sembunyikan YouTube Shorts"* diaktifkan di Pengaturan, video Shorts disaring secara ketat dari daftar *Video Terkait* dan antrean pemutaran otomatis (*autoplay next/previous*), serta saat fetching *related videos* YouTube.
- **Reposisi Kontrol & Slider Pemutar Mobile**:
  - Slider/scrubber dipindahkan tepat ke garis pembatas bawah video dan daftar detail rekomendasi, dilengkapi garis progres tipis saat kontrol idle.
  - Teks penunjuk durasi dan tombol fullscreen diposisikan rapi tepat di atas slider.
- **Animasi Transisi Mini Player**: Menekan tombol Back fisik/gesture saat mode PiP atau Background Playback aktif akan meminimalkan pemutar video menjadi mini player melayang dengan animasi slide-down vertikal halus ala YouTube aslinya.

## [1.3.2] - 2026-11-16

Pembaruan tombol kontrol player mobile: mengganti tombol rekomendasi pada overlay player mobile dengan tombol Fullscreen/Layar Penuh instan (`versionCode = 6`).

### Diperbaiki & Dioptimalkan
- **Navigasi & Status Bar 100% Transparan**: Menambahkan `isNavigationBarContrastEnforced = false` dan `isStatusBarContrastEnforced = false` sehingga tidak ada lagi bar putih/scrim yang menghalangi di bagian bawah layar ponsel.
- **Ikon Status Bar Otomatis Adaptif**: Ikon status bar (baterai, jam, sinyal) otomatis menjadi gelap saat aplikasi berada di Mode Terang (Light Mode) agar terlihat jelas.
- **Tombol Fullscreen di Player Mobile**: Pada mobile view (portrait), tombol *"Rekomendasi"* di baris kontrol player digantikan dengan tombol icon **Fullscreen** (`Fullscreen` & `FullscreenExit`) yang dapat langsung memutar layar ke posisi Landscape layar penuh dan sebaliknya.
- **Navigasi Tombol Back saat Fullscreen**: Menekan tombol Back fisik/gesture saat dalam mode Fullscreen landscape di ponsel akan otomatis mengembalikan orientasi ke Portrait terlebih dahulu sebelum keluar dari player.
- **D-Pad TV Tetap Terjaga**: Tombol *"Rekomendasi (N)"* tetap dipertahankan khusus untuk Android TV agar navigasi D-Pad remote tetap berfungsi normal.

## [1.3.1] - 2026-11-16

Pembaruan patch untuk kenyamanan mobile view, menu resolusi inline yang dapat diperluas, penyempurnaan resolusi stream (1080p, 720p, 480p, 360p), dan penonaktifan popup overlay rekomendasi di atas video mobile (`versionCode = 5`).

### Diperbaiki & Dioptimalkan
- **Mobile Quality & Settings Section Inline**: Menekan tombol pill resolusi (misal `360p` / `Kualitas`) pada mobile portrait tidak lagi memunculkan popup yang menutupi layar video dari atas, melainkan membuka section expand/collapse yang rapi tepat di bawah deretan tombol aksi.
- **Resolusi Video Lebih Lengkap**: Mengoptimalkan extractor `yt-dlp` (`web,ios,android`) dan Innertube client `ANDROID_TESTSUITE` sehingga seluruh opsi resolusi tinggi (1080p, 720p, 480p, 360p) berhasil diekstrak dan dapat langsung dipilih oleh pengguna.
- **Nonaktifkan Overlay Rekomendasi di Mobile View**: Menghilangkan popup horizontal *"Rekomendasi Video Lainnya"* yang menutupi video player pada tampilan mobile (hanya aktif di Android TV atau saat ponsel dalam orientasi Fullscreen landscape).
- **Pengaturan Cepat di Bawah Video**: Menambahkan tombol Audio Boost (Normal, +6 dB, +12 dB, +18 dB) langsung di dalam section pengaturan resolusi di bawah video.

## [1.3.0] - 2026-11-16

Pembaruan besar untuk pengalaman ponsel (Mobile Split View & gestures), integrasi QuickJS engine untuk download video dengan proteksi YouTube EJS, sistem langganan channel lokal, keamanan video anti-hapus, dan perbaikan tampilan status bar di Mode Terang (`versionCode = 4`).

### Ditambahkan
- **Mobile Video Detail (Split View)**: Pada orientasi portrait di ponsel, pemutar video tampil di bagian atas dengan rasio 16:9, sementara di bawahnya terdapat detail judul video, baris channel dengan tombol langganan, tombol aksi cepat (**Download**, **Bagikan**, **Kualitas**), serta daftar **Video Terkait (Rekomendasi)** yang bisa langsung diputar.
- **Dukungan JavaScript Engine QuickJS (`youtubedl-android:0.18.1`)**: Mengintegrasikan engine native QuickJS (`libqjs.so`) dan argumen `--js-runtimes quickjs` sehingga video berproteksi YouTube JavaScript Player Challenge (seperti video *"Made for Kids"* BabyBus) dapat diunduh tanpa error.
- **Sistem Retry Download Berlapis Otomatis**: Jika client utama mengalami limitasi dari YouTube, sistem otomatis mencoba fallback ke client lain (`android,ios` $\rightarrow$ `ios,web` $\rightarrow$ default extractor).
- **Langganan Channel Lokal (Offline Subscriptions)**: Menyimpan daftar channel favorit ke Room Database lokal (`subscribed_channels`) tanpa perlu login akun Google, lengkap dengan chip filter *"Langganan"* di tab YouTube dan tombol subscribe di detail channel & player.
- **Keamanan Video Anti-Hapus (Export & Import Public Storage)**: Fitur di Pengaturan untuk memindahkan video offline ke direktori publik (`/Download/NunaTV`) agar video tidak terhapus saat aplikasi di-uninstall, serta tombol pemindaian/impor otomatis untuk memulihkan video saat aplikasi diinstall ulang.
- **Gestur Double-Tap Seek (±10 detik)**: Ketuk dua kali di sisi kiri layar untuk mundur 10 detik dan sisi kanan untuk maju 10 detik dengan animasi badge ripple ala aplikasi YouTube resmi.

### Diperbaiki & Dioptimalkan
- **Ikon Status Bar pada Mode Terang**: Memperbaiki `WindowInsetsControllerCompat.isAppearanceLightStatusBars = true` sehingga ikon jam, baterai, dan sinyal otomatis berwarna hitam pekat dan terlihat jelas di latar belakang terang.
- **Padding Bilah Navigasi Bawah**: Menambahkan bottom padding `108.dp` pada Beranda, YouTube, dan Pengaturan agar konten paling bawah tidak tertutup oleh floating pill navbar.
- **Pemisahan Folder Rilis**: Folder APK rilis dipisahkan per versi (`releases/v1.3.0/`) sehingga tidak lagi menimpa artefak rilis sebelumnya.

## [1.2.0] - 2026-11-13

Pembaruan besar untuk Material 3 Expressive, tema warna dinamis, multi-kategori dan pemutaran instan per kategori, resolusi unduhan bertingkat dengan hidden setting, serta tampilan halaman channel YouTube lengkap (`versionCode = 3`).

### Ditambahkan
- **Multi-Kategori per Video**: Mendukung penempatan satu video ke dalam beberapa kategori sekaligus dengan dialog pilihan checklist multi-select.
- **Tombol Play & Random per Kategori**: Memutar seluruh video dalam suatu kategori secara berurutan sesuai abjad (A-Z) atau acak (shuffle) langsung dari baris Beranda atau header kategori.
- **Pilihan Resolusi Unduhan Bertingkat & Hidden Setting (Easter Egg)**: Opsi unduhan dikelompokkan menjadi tingkatan adaptif (Tinggi, Sedang, Rendah, Audio) dengan fitur tersembunyi (ketuk 5x pada opsi resolusi) untuk membuka rincian angka resolusi manual (1080p, 720p, 480p, 360p, 240p, Audio).
- **Halaman Profil Channel YouTube Lengkap**: Banner channel, foto profil avatar, handle channel (`@...`), tab filter ("Semua", "Populer"), dan kolom pencarian in-channel (*"Cari di channel ini..."*).
- **Material 3 Expressive & Personalisasi Tema**: Pilihan tema warna dinamis (Ungu, Merah, Biru, Coklat), mode Gelap/Terang, floating pill bottom navigation bar, konsistensi sudut lengkung input/keyboard, dan menu atas player yang lebih bersih (auto-close on tap outside).
- **Penyimpanan Posisi Tonton Terakhir (`PlaybackPositionStore`)**: Melanjutkan pemutaran video secara otomatis dari posisi terakhir.
- **Stabilitas Jaringan**: Konfigurasi `java.net.preferIPv4Stack = true` untuk mencegah timeout IPv6 pada jaringan seluler dan emulator.

## [1.1.0] - 2026-11-12

Pembaruan besar untuk pengalaman ponsel, pemutaran latar belakang, jendela popup (PiP), YouTube Shorts, siaran Live, optimasi kecepatan stream, dan deteksi kategori otomatis (`versionCode = 2`).

### Ditambahkan
- **Pemutaran Latar Belakang (Background Audio)** melalui `MediaPlaybackService` (`MediaSessionCompat` + `NotificationCompat.MediaStyle`) dengan kontrol Sebelumnya, Putar/Jeda, Berikutnya, dan Tutup di panel notifikasi maupun layar kunci (bawaan OFF, diaktifkan dari Settings).
- **Jendela Popup / Picture-in-Picture (PiP)** khusus perangkat non-TV dengan `RemoteAction` kontrol pemutaran, tombol PiP di player, serta aturan penutupan jendela PiP (berhenti total bila pemutaran latar belakang mati, atau lanjut memutar audio di notifikasi bila pemutaran latar belakang aktif).
- **Mini Player Dalam Aplikasi (`MiniPlayerBar`)** di atas bilah navigasi bawah saat player diperkecil agar pengguna dapat tetap menjelajahi tab lain sambil menonton atau mendengarkan.
- **Dukungan YouTube Shorts**: parsing renderer Shorts (`reelItemRenderer`, `shortsLockupViewModel`), rak carousel Shorts di Beranda, grid vertikal 9:16 pada tab Shorts, serta gestur swipe atas/bawah di player untuk berpindah antar Shorts.
- **Dukungan Siaran Live (HLS/DASH)** dengan menambahkan `media3-exoplayer-hls` dan `media3-exoplayer-dash`, penanganan manifest `m3u8`/`mpd`, serta badge `LIVE` di player dan media session.
- **Deteksi Kategori Otomatis (`CategoryDetector`)** saat mengunduh video berdasarkan kategori YouTube resmi, tag, judul, dan channel, plus tombol **Deteksi Otomatis Video 'Umum'** di dialog kelola kategori Home.
- **Kartu Unduhan Instan di Home**: video yang mulai diunduh langsung muncul di Home dengan status `0%` dan skeleton loading sebelum metadata selesai diambil, dilengkapi overlay progres setengah gelap pada thumbnail.
- **Panduan Awal (`OnboardingDialog`)** 3 langkah yang tampil otomatis saat pertama kali membuka aplikasi dan dapat dibuka ulang dari Settings.

### Diperbaiki & Dioptimalkan
- **Percepatan Muat Stream YouTube**: jalur cepat langsung ke `/youtubei/v1/player` tanpa proses Python/`yt-dlp` (dengan fallback otomatis ke `yt-dlp`), sinkronisasi `User-Agent`, dan prefetch video berikutnya di latar belakang.
- **Persistensi Tab YouTube (`YoutubeViewModel`)**: hasil pencarian, kategori aktif, filter, dan posisi scroll tetap terjaga saat berpindah tab atau kembali dari player.
- **Pemutaran Video Offline**: menggunakan `DefaultDataSource.Factory` agar file lokal (`file://`) dapat diputar lancar bersama stream HTTP.
- **Notifikasi Download**: membersihkan notifikasi progres foreground secara otomatis saat unduhan selesai atau gagal.
- **Desain UI & Responsivitas Mobile**: header tab YouTube 1 baris dengan bottom sheet Filter & Riwayat serta `PullToRefreshBox`, bilah navigasi bawah ramping dengan aksen atas `#E50914`, kontrol player mobile yang lebih bersih, dan pemindahan tombol Download ke menu bar atas player.

## [1.0.0] - 2026-11-12

Rilis awal aplikasi hybrid Android TV dan Android Mobile (`versionCode = 1`).

### Ditambahkan
- Beranda video offline berbasis Room database dengan kategori kustom, filter cepat, spotlight banner acak, serta indikator ruang penyimpanan di Beranda dan Settings.
- Menu aksi kartu video di mode TV melalui tahan tombol `OK` (650 ms) atau tombol `Menu` / `Info` / `Delete` / `Merah`, serta pelindung agar pelepasan tahan `OK` tidak memicu tombol pertama secara tidak sengaja.
- Tab YouTube Native tanpa WebView dengan feed `Untuk Anda`, riwayat tontonan hingga 20 video, riwayat pencarian, filter tipe dan durasi (`Semua`, `Video >= 4 mnt`, `Shorts / Pendek`, `Live`), serta pengurutan durasi.
- Dialog keyboard QWERTY dengan autocomplete di TV dan tombol tempel tautan YouTube beserta dialog responsif di ponsel.
- Menu titik tiga pada kartu YouTube (serta long-press `OK` / `Menu` di TV) untuk putar langsung, antrean putar berikutnya, unduh, halaman utama channel, dan salin/bagikan tautan.
- Pemutar Media3 ExoPlayer dengan penguat suara `LoudnessEnhancer` (`Normal`, `+6 dB`, `+12 dB`, `+18 dB`), menu atas (`DPAD_UP`) untuk berpindah ke halaman utama channel dan mengganti resolusi stream online (`MergingMediaSource`), panel rekomendasi bawah (`DPAD_DOWN`), popup autoplay 5 detik, dan banner download non-blocking 7 detik.
- Tata letak adaptif antara Android TV, ponsel horizontal, dan ponsel portrait (termasuk kontrol player 5 tombol yang simetris dan aman terhadap status bar maupun bar navigasi).
