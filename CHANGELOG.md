# Changelog AudioCast

Aturan versi (MAJOR.MINOR.PATCH), ubah di `app/build.gradle.kts` baris `val appVersion`:
- MAJOR: perombakan besar (mis. UI baru, arsitektur berubah)
- MINOR: fitur baru
- PATCH: perbaikan bug kecil

## 2.1.0
- Video YouTube ikut diputar di iPhone (mode transparan: video di kiri, lirik di kanan). ID video dicari otomatis dari judul lagu di aplikasi YouTube, atau tempel link manual. Lirik mengikuti waktu video
- Lirik tampil di lock screen iPhone (baris yang sedang dinyanyikan jadi judul Now Playing)
- Layar selamat datang di web iPhone
- Nama perangkat iPhone tampil real time di kartu perangkat Android (diatur dari pengaturan web)
- Log System: auto-scroll ke baris terbaru (sebelumnya berhenti setelah 200 baris), warna peringatan/error, tombol Salin dan Bersihkan
- Opsi tukar sisi duet; judul video YouTube ("Artis - Judul (Official Video)") dibersihkan sebelum mencari lirik

## 2.0.2
- Perbaikan tombol tengah: saat Listening ikonnya kini berubah jadi pause (sebelumnya tetap play)

## 2.0.1
- Perbaikan tampilan lirik di landscape: daftar lirik meluber ke atas (menabrak jam) dan ke bawah (menimpa judul) saat lirik panjang

## 2.0.0
- UI iPhone baru sesuai desain Figma (mode Kontrol dan Transparan, potret/lanskap), font Inter
- Jam WIB/WITA/WIT (waktu perangkat atau internet) dan pengingat jadwal kuliah dari file .ics
- Lirik sinkron multi-penyedia (LyricsPlus, QQ, lrc.red/BiniLyrics, Unison, LRCLIB, KuGou), mode Otomatis, efek karaoke per kata, gulir halus, geser waktu lirik
- Perbaikan crash NetworkOnMainThreadException saat lagu berganti
- Pencatat crash di dalam app (tampil di Log System)
- Ganti WebRTC ke android-prefixed 125.6422.06.1

## 1.0.0
- Versi awal: kirim audio internal Android ke iPhone lewat hotspot
