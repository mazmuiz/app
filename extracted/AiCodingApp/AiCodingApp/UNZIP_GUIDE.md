# Cara pakai

Workflow: .github/workflows/build-and-unzip.yml

1. Upload ZIP proyek ke folder uploads/ lalu push, atau push ke main.
2. Workflow mengekstrak ZIP ke extracted/<nama>/, mencari proyek Android, dan build APK.
3. Ambil hasil dari tab Actions > run terakhir > Artifacts > app-debug.
   Artifact berisi app-debug.apk dan build-output/ (APK yang sudah diekstrak).

Setting wajib: Settings > Actions > General > Workflow permissions > Read and write permissions.
