# TCL View v1.3.0 (`com.tclview.nemo`)

Aplikasi remote view real-time ultra-rendah latensi dan remote control premium bertema Merah-Hitam untuk **TCL Google TV V5C** melalui jaringan Wi-Fi lokal (ADB TCP/IP port `5555`).

## Pembaruan v1.3.0
- **Logo Aplikasi Resmi TCL**: Menggunakan ikon lingkaran merah TCL beresolusi tinggi sebagai ikon aplikasi (`ic_launcher` & `ic_launcher_round` semua densitas + Adaptive Icon v26) serta emblem utama di bilah atas aplikasi.
- **Tata Letak Utama Premium**:
  - **Screen Mirroring Real-Time** di bagian atas lengkap dengan indikator telemetri langsung (`LIVE • FPS • Latency`).
  - **NAVIGASI & AUDIO** dipindahkan tepat di bawah bilah koneksi, menampilkan D-Pad lingkaran konsentris beraksen cahaya merah lembut dengan tombol **OK** glossy di tengah dan tombol **VOL − / MUTE / VOL +**.
  - **KONTROL CEPAT** berada tepat di bawah Navigasi & Audio dengan tata letak 2x2 bergaya kartu premium (**Daya TV**, **Sumber**, **Setelan**, **Keyboard**).
  - **Bilah Navigasi Bawah 4-Tab** (**Home**, **Kembali**, **Keyboard**, **Scan**) dilengkapi umpan balik getar (haptic feedback).
- **Screen Mirroring Lebih Real-Time (`1024x576` Low-Latency)**:
  - Konfigurasi `MediaCodec` mode latensi rendah (`KEY_LOW_LATENCY`, `KEY_OPERATING_RATE`, `KEY_PRIORITY = 0`) tanpa buffer penundaan B-frame.
  - Multiplexer paket ADB non-blocking serta auto-restart aliran video mulus melewati batas 180 detik Android `screenrecord`.
