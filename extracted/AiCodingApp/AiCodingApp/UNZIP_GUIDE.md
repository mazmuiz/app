# Cara ambil APK hasil build

1. Buka tab **Actions** di repo GitHub kamu.
2. Pilih run **Build APK** yang terakhir berhasil.
3. Di bagian **Artifacts**, unduh `app-debug`.
4. Unzip file tersebut. Di dalamnya ada `app-debug.apk`.
5. Pindahkan ke HP dan install (aktifkan "Install from unknown sources").

Build manual dengan Gradle:
  ./gradlew assembleDebug

## Auto unzip
- Taruh file .zip di folder `uploads/`, lalu push.
- Workflow `auto-unzip.yml` akan mengekstrak ke `extracted/<nama-zip>/` dan commit otomatis.
- Artifact build juga berisi `build-output/` yang sudah terekstrak.
