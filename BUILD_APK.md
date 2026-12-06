# Cara membuat APK SoftCam

## A. Android Studio (paling mudah)
1. Ekstrak zip, buka Android Studio -> Open -> pilih folder proyek.
2. Tunggu Gradle sync selesai (butuh internet, unduhan pertama cukup besar).
3. Build -> Build Bundle(s) / APK(s) -> Build APK(s).
4. Hasil: app/build/outputs/apk/debug/app-debug.apk

## B. Terminal (JDK 17+ dan Android SDK)
    ./gradlew assembleDebug
Hasil: app/build/outputs/apk/debug/app-debug.apk

## C. GitHub Actions (tanpa install apa pun)
1. Buat repo GitHub, unggah seluruh isi folder ini (folder .github harus ikut).
2. Tab Actions -> "Build SoftCam APK" -> Run workflow.
3. Setelah hijau, unduh artifact "SoftCam-APK".
Workflow membuat debug.keystore sendiri bila tidak ada.

## APK release (opsional)
Isi secret: KEYSTORE_BASE64, STORE_PASSWORD, KEY_PASSWORD (alias key: upload).
Jalankan workflow dengan build_type = release, atau push tag (git tag v1.0 && git push --tags).

## Catatan
- debug.keystore (password: android) disertakan khusus untuk build debug lokal.
- Uji di HP asli: multi-lensa (0.6x), EIS, dan Foto Live tidak berjalan sempurna di emulator.
