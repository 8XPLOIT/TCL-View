# TCL View v1.4.0 (`com.tclview.nemo`)

Aplikasi remote view real-time ultra-rendah latensi dan remote control premium bertema Merah-Hitam untuk **TCL Google TV V5C** melalui jaringan Wi-Fi lokal (ADB TCP/IP port `5555`).

## Pembaruan v1.4.0
- **Scan Port Wi-Fi Akurat**: Mendeteksi subnet Wi-Fi aktif melalui `ConnectivityManager` (menghindari interface seluler/VPN) dan menampilkan dialog **Hasil Scan Port** lengkap dengan status `OPEN` serta koneksi langsung.
- **Tombol PS3 & Voice Assistant di Kartu Navigasi**:
  - Sudut kiri atas kartu D-Pad dilengkapi tombol **PS3** untuk membuka paket `com.ps3timertv.nemo` langsung di TCL Google TV.
  - Sudut kanan atas kartu D-Pad dilengkapi tombol ikon mikrofon **Voice Assistant** (tanpa teks) untuk memicu asisten suara Google TV (`KEYCODE_ASSIST`).
  - Teks judul redundant pada kartu D-Pad dihilangkan agar tampilan lebih bersih dan premium.
- **Screenshot Layar TV di Bilah Navigasi**: Tab ke-4 pada bilah navigasi bawah diubah menjadi **Screenshot** untuk menangkap tampilan TV secara langsung dengan pratinjau modal serta opsi **Simpan** (ke galeri `Pictures/TCLView`) atau **Close**.
- **Mirroring Lebih Real-Time**: Decoder perangkat keras `MediaCodec` otomatis melewati frame antrean lama saat terjadi lonjakan paket Wi-Fi agar tampilan layar selalu sinkron tanpa lag.
