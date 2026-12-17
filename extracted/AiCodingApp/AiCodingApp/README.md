# AI Coding App

Proyek Android (Kotlin) dengan dukungan ZIP.

## Fitur
- Import ZIP: mengekstrak file ZIP ke folder kerja aplikasi.
- Export ZIP: mengemas folder kerja menjadi file ZIP.
- Kirim ke AI: placeholder, hubungkan ke backend yang memanggil Claude API.

## Cara menjalankan
1. Buka folder ini di Android Studio.
2. Tunggu Gradle sync selesai.
3. Klik Run, atau Build > Build APK(s).

## Catatan keamanan
Jangan taruh API key Claude di dalam APK. Panggil Claude lewat backend milikmu.

## CI/CD
Workflow ada di `.github/workflows/build.yml`. Setiap push ke `main` akan membangun APK debug.
Ambil hasilnya dari tab Actions > Artifacts (lihat UNZIP_GUIDE.md).
