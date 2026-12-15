# TCL View (`com.tclview.nemo`)

Aplikasi remote view real-time dan kontrol remote fisik untuk **TCL Google TV V5C** melalui open port jaringan lokal (ADB TCP/IP port `5555`).

## Fitur Utama
- **Auto-Scan IP TV**: Pemindaian subnet Wi-Fi lokal otomatis untuk mendeteksi perangkat TV dengan port `5555` terbuka.
- **Real-Time Screen Stream**: Dekoder perangkat keras H.264 (`MediaCodec`) untuk menampilkan layar TCL V5C secara langsung.
- **Touch Gesture**: Mendukung **Tap** (`input tap`) dan **Swipe** (`input swipe`) langsung di layar pratinjau TV.
- **Remote Fisik & Keyboard**: Navigasi D-Pad, Power, Input, Volume, serta panel Keyboard virtual lengkap dengan tombol `Spasi`, `Hapus`, dan `Enter TV`.

## Persiapan di TCL Google TV V5C
1. Buka **Setelan > Sistem > Tentang**.
2. Tekan **OK** sebanyak 7 kali pada **Build OS Android TV** hingga **Opsi developer** aktif.
3. Masuk ke **Opsi developer** dan aktifkan **Debugging USB** (membuka port `5555`).

## Cara Build APK di GitHub
1. Ekstrak seluruh isi file ZIP ini dan upload ke repositori GitHub Anda (cabang `main`).
2. Buka tab **Actions** pada repositori GitHub.
3. Pilih workflow **Build TCL View APK** dan unduh file **TCL-View-v1.1.1-debug** di bagian **Artifacts**.
