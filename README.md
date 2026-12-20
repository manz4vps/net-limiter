# Net Limiter

VPN lokal Android: semua aplikasi, TCP + UDP, hitung data, batas kecepatan (Mbps).

## Setup rilis (sekali saja)

1. Buat keystore (simpan file & passwordnya baik-baik, jangan sampai hilang):

       keytool -genkeypair -v -keystore release.jks -alias netlimiter \
         -keyalg RSA -keysize 2048 -validity 36500

2. Ubah ke base64: `base64 -w0 release.jks` (Mac: `base64 -i release.jks`).
3. Di GitHub: Settings -> Secrets and variables -> Actions, tambahkan:
   `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` (netlimiter), `KEY_PASSWORD`.
4. Repo harus **public** supaya app bisa cek update tanpa login.

## Rilis versi baru (otomatis)

Cukup push ke branch `main`. Actions akan build APK release bertanda tangan, memberi versi
`1.0.<nomor build>`, dan mempublikasikannya di tab Releases. App yang terpasang akan
menawarkan update saat dibuka (atau lewat "Cek update").

Untuk naik versi besar, ubah `1.0` di langkah "Tentukan versi" pada `.github/workflows/build.yml`.
