# SwapMate — Android Virtual Memory & Swap Manager (Root & Non-Root)

[![Android CI](https://github.com/GaziSyah/SwapMate/actions/workflows/build.yml/badge.svg)](https://github.com/GaziSyah/SwapMate/actions)
[![Platform](https://img.shields.io/badge/Platform-Android%207.0%2B%20(API%2024%2B)-brightgreen.svg)](https://developer.android.com)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

**SwapMate** is a lightweight, flexible, and stability-focused virtual memory (swap) manager for Android devices. Built with Kotlin and Material Design 3, SwapMate supports both **Rooted** and **Non-Rooted** devices, allows users to allocate virtual memory from either **Internal Storage** or **External SD Cards** (across virtually any filesystem), and ensures clean, permanent removal of swap files when no longer needed.

---

## ✨ Key Features

* **Hybrid Dual-Mode Architecture (Root & Non-Root):**
  * **Root Mode (`su`):** Utilizes native Linux kernel swap (`mkswap` & `swapon`) for genuine virtual RAM expansion, complete with kernel VM tuning (`vm.swappiness` & `vm.vfs_cache_pressure`).
  * **Non-Root Mode:** Safely allocates storage space inside the app's private directory using chunked asynchronous I/O buffers (`Dispatchers.IO`) alongside background cache trimming and garbage collection optimization—zero root access required.
* **Internal & External Storage (SD Card) Support:**
  * Seamlessly switch between **Internal Storage** and **External MicroSD Card** with real-time free space monitoring (`StatFs`).
  * **Universal SD Card Filesystem Compatibility:** Automatically detects the target partition's filesystem (`FAT32`, `exFAT`, `NTFS`, `ext4`, `f2fs`). On non-Linux filesystems such as FAT32 or exFAT where direct `swapon` typically fails with `Invalid argument`, SwapMate mounts the swap file through a Linux loop device (`losetup`) before activating swap.
  * Built-in 4 GB (4000 MB) safety cap and warning when using `FAT32` formatted SD cards.
* **Anti-Lag ZRAM Priority Balancing:**
  * Reads existing ZRAM priority values from `/proc/swaps` and automatically assigns a lower priority to the disk-based swap file. This guarantees the Android kernel always utilizes fast compressed ZRAM first before paging to internal flash or SD storage, preventing I/O bottlenecks and UI stutter.
* **Flexible Capacity Scaling (256 MB – 12 GB):**
  * Customize swap size from **256 MB up to 12,288 MB (12 GB)** via an interactive slider, manual input, or quick presets (`256 MB`, `512 MB`, `1 GB`, `2 GB`, `4 GB`, `8 GB`, `12 GB`).
  * Enforces a mandatory **1.5 GB free-space safety buffer** so your device storage never runs critically low.
* **Clean & Verified Permanent Deletion:**
  * Unmounts active swap (`swapoff`), detaches any active loop devices (`losetup -d`), deletes the physical swap file (`rm -f`), and verifies complete removal from both the filesystem and `/proc/swaps`—reclaiming 100% of your storage space with zero leftover files.
* **Auto-Start on Boot (Optional):**
  * Automatically re-enables your configured swap space after a device reboot via `BootReceiver`.

---

## ⚙️ How It Works Under the Hood

| Component | Root Mode Behavior | Non-Root Mode Behavior |
| :--- | :--- | :--- |
| **Storage Path (Internal)** | `/data/local/swapmate/swapfile` | `/Android/data/com.swapmate.app/files/swapfile` |
| **Storage Path (SD Card)** | `/mnt/media_rw/<UUID>/swapmate/swapfile` (with fallback to external app files dir) | `/storage/<UUID>/Android/data/com.swapmate.app/files/swapfile` |
| **Allocation Method** | `fallocate -l` with automatic fallback to chunked `dd bs=4M` | Chunked 4 MB `FileOutputStream` / `RandomAccessFile` on `Dispatchers.IO` |
| **Swap Activation** | Loop device binding (`losetup`) for FAT32/exFAT/NTFS + `mkswap` + `swapon -p <prio>` | Storage reservation + system cache trim & memory pressure optimization |
| **Kernel Tuning** | Configurable `vm.swappiness` (10–60, default 30) & `vm.vfs_cache_pressure=50` | Standard Android userspace memory management |

> **Note on Non-Root Mode:** Android restricts the `swapon` system call exclusively to root (`CAP_SYS_ADMIN`). In Non-Root mode, SwapMate reserves storage blocks and triggers safe memory/cache cleanup without modifying kernel swap tables.

---

## 📥 Download & Installation

1. Go to the [**Releases**](https://github.com/GaziSyah/SwapMate/releases) page of this repository.
2. Download the latest `SwapMate-vX.X.X.apk` (or `app-debug.apk`).
3. Enable **Install from Unknown Sources** in your Android settings and install the APK.
4. Launch **SwapMate**:
   * If your device is rooted (Magisk / KernelSU / APatch), grant Superuser permission when prompted to unlock full kernel swap and VM tuning features.
   * If your device is not rooted, SwapMate will automatically switch to **Non-Root Mode**.

---

## 🛠️ Building from Source

This project uses **Gradle Kotlin DSL** and is configured with **GitHub Actions** for automated cloud builds.

1. Clone the repository:
   ```bash
   git clone [https://github.com/GaziSyah/SwapMate.git](https://github.com/GaziSyah/SwapMate.git)
   cd SwapMate
   ```

1. Build the debug APK using Gradle (requires JDK 17 and Android SDK API 34):
   ```bash
   gradle assembleDebug
   ```
2. The compiled APK will be generated at:app/build/outputs/apk/debug/app-debug.apk

⚠️ Disclaimer & Best Practices
SD Card Wear & Speed: Using an external SD card as virtual memory performs frequent read/write operations. For best performance and longevity, use a high-endurance UHS-I U3 / A1 / A2 microSD card rather than older Class 4/6 cards.

Recommended Swap Size: For most devices with 2 GB – 4 GB of physical RAM, a swap size between 512 MB and 2048 MB (2 GB) provides the best balance between multitasking stability and storage I/O speed.


📄 License
Distributed under the MIT License. See LICENSE for more information.
