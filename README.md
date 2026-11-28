# SwapFlex – Android Virtual RAM / Swap Manager

Kotlin + XML (Material Design 3) + Gradle Kotlin DSL. APK dibuild otomatis oleh GitHub Actions.

## Cara build lewat GitHub
1. Buat repo kosong di GitHub, lalu dari folder proyek ini:
   ```
   git init && git add . && git commit -m "SwapFlex"
   git branch -M main
   git remote add origin https://github.com/<user>/<repo>.git
   git push -u origin main
   ```
2. Buka tab **Actions** → workflow **Build SwapFlex APK** → setelah hijau, unduh artifact `SwapFlex-debug-apk` (berisi `app-debug.apk`).

Workflow memasang Gradle 8.7 lewat `gradle/actions/setup-gradle@v4`, jadi `gradlew` / `gradle-wrapper.jar` tidak diperlukan.
Jika ingin build lokal dengan wrapper: `gradle wrapper --gradle-version 8.7` lalu `./gradlew assembleDebug`.

## Struktur
- `app/src/main/assets/swapctl.sh` – skrip root (create / swapon / swapoff / delete / tune / dropcaches / zram), line ending LF.
- `RootShell.kt` – eksekusi `su`/`sh` async dengan timeout.
- `SwapManager.kt` – logika swap root & non-root, `deleteSwap()` terverifikasi, tuning, ZRAM.
- `BootReceiver.kt` – auto-start saat boot.
- `MainActivity.kt` – dashboard real-time & kontrol.

## Catatan teknis
- Mode Root: file swap di `/data/local/swapflex/swapfile`, `swapon -p` otomatis dipilih lebih rendah dari prioritas ZRAM (default 10; jika ZRAM berprioritas ≤ 10 dipakai nilai di bawahnya / prioritas otomatis).
- Mode Non-Root: hanya alokasi file + GC/trim cache. Android tanpa root tidak mengizinkan `swapon`, jadi ini bukan RAM virtual sungguhan.
