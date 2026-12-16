# TCL View v1.4.1 (`com.tclview.nemo`)

Aplikasi remote view real-time ultra-rendah latensi dan remote control premium bertema Merah-Hitam untuk **TCL Google TV V5C** melalui jaringan Wi-Fi lokal (ADB TCP/IP port `5555`).

## Pembaruan v1.4.1
- **Scan Port LAN yang Lebih Andal**: Mengembalikan metode pemindaian `NetworkInterface` yang terbukti akurat di HyperOS/Android dengan fallback `WifiManager`, `ConnectivityManager`, serta subnet dari kolom IP tanpa popup palsu "Wi-Fi Tidak Aktif".
- **Voice Assistant dengan Mikrofon Ponsel (`RECORD_AUDIO`)**:
  - Tombol ikon mikrofon di kanan atas kartu navigasi langsung mengakses mikrofon HP Anda dengan indikator gelombang suara real-time dan transkripsi langsung.
  - Suara Anda otomatis diterjemahkan menjadi perintah kendali TV (Home, Kembali, Volume, Mute, Power, Buka PS3/YouTube/Netflix), input ketikan saat kolom teks TV aktif, atau pencarian Google TV Assistant.
