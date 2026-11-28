package com.swapflex.app

import android.app.ActivityManager
import android.content.Context
import android.os.Environment
import android.os.StatFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Locale

enum class Mode { AUTO, ROOT, NON_ROOT }

data class OpResult(val ok: Boolean, val message: String, val freedBytes: Long = 0L)

data class SwapEntry(
    val path: String,
    val type: String,
    val sizeKb: Long,
    val usedKb: Long,
    val priority: Int
) {
    val isZram: Boolean get() = path.contains("zram")
}

data class Snapshot(
    val memTotalKb: Long,
    val memAvailKb: Long,
    val swapTotalKb: Long,
    val swapFreeKb: Long,
    /** null = /proc/swaps tidak bisa dibaca (butuh root). */
    val swaps: List<SwapEntry>?,
    val storageFreeBytes: Long,
    val storageTotalBytes: Long,
    val ourSwapActive: Boolean
)

data class ZramInfo(
    val available: Boolean,
    val algos: List<String>,
    val current: String?,
    val sizeMb: Long
)

object Fmt {
    fun bytes(b: Long): String {
        val mb = b / 1048576.0
        return if (mb >= 1024.0) String.format(Locale.US, "%.2f GB", mb / 1024.0)
        else String.format(Locale.US, "%.0f MB", mb)
    }

    fun kb(kb: Long): String = bytes(kb * 1024L)
}

class SwapManager(context: Context) {

    private val ctx: Context = context.applicationContext
    private val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------------------------------------------------------------- preferensi

    var mode: Mode
        get() = try {
            Mode.valueOf(prefs.getString(K_MODE, Mode.AUTO.name) ?: Mode.AUTO.name)
        } catch (e: IllegalArgumentException) {
            Mode.AUTO
        }
        set(v) {
            prefs.edit().putString(K_MODE, v.name).apply()
        }

    /** Path file swap yang dilacak (bertahan setelah app di-force-close / HP restart). */
    val swapPath: String? get() = prefs.getString(K_PATH, null)
    val swapSizeMb: Int get() = prefs.getInt(K_SIZE, 0)
    val swapIsRoot: Boolean get() = prefs.getBoolean(K_IS_ROOT, false)
    val wantActive: Boolean get() = prefs.getBoolean(K_ACTIVE, false)

    var bootEnabled: Boolean
        get() = prefs.getBoolean(K_BOOT, false)
        set(v) {
            prefs.edit().putBoolean(K_BOOT, v).apply()
        }

    var swappiness: Int
        get() = prefs.getInt(K_SWAPPINESS, 30)
        set(v) {
            prefs.edit().putInt(K_SWAPPINESS, v).apply()
        }

    var selectedSizeMb: Int
        get() = prefs.getInt(K_SELECTED, 1024)
        set(v) {
            prefs.edit().putInt(K_SELECTED, v).apply()
        }

    private fun saveSwapState(path: String, sizeMb: Int, isRoot: Boolean, active: Boolean) {
        prefs.edit()
            .putString(K_PATH, path)
            .putInt(K_SIZE, sizeMb)
            .putBoolean(K_IS_ROOT, isRoot)
            .putBoolean(K_ACTIVE, active)
            .commit()
    }

    private fun setActive(active: Boolean) {
        prefs.edit().putBoolean(K_ACTIVE, active).commit()
    }

    private fun clearSwapState() {
        prefs.edit().remove(K_PATH).remove(K_SIZE).remove(K_IS_ROOT).putBoolean(K_ACTIVE, false).commit()
    }

    // ---------------------------------------------------------------- util

    fun nonRootPath(): String = File(ctx.filesDir, "swapflex.swap").absolutePath

    private fun q(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /** Menyalin swapctl.sh dari assets ke filesDir (dipastikan LF) dan mengembalikan perintah sh-nya. */
    private fun sh(vararg args: String): String {
        val f = File(ctx.filesDir, "swapctl.sh")
        val text = ctx.assets.open("swapctl.sh").bufferedReader().use { it.readText() }.replace("\r\n", "\n").replace("\r", "\n")
        f.writeText(text)
        f.setReadable(true, false)
        return "sh " + q(f.absolutePath) + " " + args.joinToString(" ") { q(it) }
    }

    private fun parse(r: RootShell.ShellResult): Pair<Boolean, String> {
        val lines = r.out.lines().map { it.trim() }
        val err = lines.lastOrNull { it.startsWith("ERR:") }
        if (err != null) return false to err.removePrefix("ERR:")
        val ok = lines.lastOrNull { it.startsWith("OK:") }
        if (ok != null && r.code == 0) return true to ok.removePrefix("OK:")
        val e = r.err.trim().ifBlank { "Perintah gagal (kode ${r.code})" }
        return false to e
    }

    private fun fail(msg: String) = OpResult(false, msg)

    private fun freeBytes(): Long = StatFs(Environment.getDataDirectory().absolutePath).availableBytes

    private suspend fun fileExists(path: String, root: Boolean): Boolean =
        if (root) {
            RootShell.exec("[ -e ${q(path)} ] && echo YES || echo NO", true, 20_000L).out.contains("YES")
        } else {
            File(path).exists()
        }

    // ---------------------------------------------------------------- status

    suspend fun snapshot(allowRoot: Boolean): Snapshot = withContext(Dispatchers.IO) {
        val mem = readMeminfo()
        val swaps = readSwaps(allowRoot)
        val st = StatFs(Environment.getDataDirectory().absolutePath)
        val path = swapPath
        val active = when {
            path == null -> false
            swapIsRoot -> if (swaps != null) swaps.any { it.path == path } else wantActive
            else -> wantActive && File(path).exists()
        }
        Snapshot(
            memTotalKb = mem["MemTotal"] ?: 0L,
            memAvailKb = mem["MemAvailable"] ?: ((mem["MemFree"] ?: 0L) + (mem["Cached"] ?: 0L)),
            swapTotalKb = mem["SwapTotal"] ?: 0L,
            swapFreeKb = mem["SwapFree"] ?: 0L,
            swaps = swaps,
            storageFreeBytes = st.availableBytes,
            storageTotalBytes = st.totalBytes,
            ourSwapActive = active
        )
    }

    private fun readMeminfo(): Map<String, Long> = try {
        File("/proc/meminfo").readLines().mapNotNull { l ->
            val p = l.split(":")
            if (p.size < 2) null else p[0].trim() to (p[1].trim().split(" ")[0].toLongOrNull() ?: 0L)
        }.toMap()
    } catch (e: Exception) {
        emptyMap()
    }

    private suspend fun readSwaps(allowRoot: Boolean): List<SwapEntry>? {
        val direct = try {
            File("/proc/swaps").readText()
        } catch (e: Exception) {
            null
        }
        val text = when {
            !direct.isNullOrBlank() -> direct
            allowRoot && RootShell.cachedRoot() == true -> RootShell.exec("cat /proc/swaps", true, 15_000L).out
            else -> null
        } ?: return null
        return text.lines().drop(1).mapNotNull { l ->
            val p = l.trim().split(Regex("\\s+"))
            if (p.size < 5) null
            else SwapEntry(
                path = p[0],
                type = p[1],
                sizeKb = p[2].toLongOrNull() ?: 0L,
                usedKb = p[3].toLongOrNull() ?: 0L,
                priority = p[4].toIntOrNull() ?: 0
            )
        }
    }

    // ---------------------------------------------------------------- aktivasi

    /**
     * Membuat (jika perlu) dan mengaktifkan swap.
     * Root: dd chunked + mkswap + `swapon -p` (prioritas selalu di bawah ZRAM) + tuning kernel.
     * Non-root: alokasi file chunked 4 MB di filesDir + pembersihan memori.
     */
    suspend fun activate(
        sizeMb: Int,
        root: Boolean,
        swappinessValue: Int,
        onProgress: (Int, String) -> Unit
    ): OpResult = withContext(Dispatchers.IO) {
        val path = if (root) ROOT_SWAP_PATH else nonRootPath()
        val tracked = swapPath
        val reuse = tracked != null && tracked == path && swapIsRoot == root &&
            swapSizeMb == sizeMb && fileExists(path, root)

        if (root && !RootShell.isRootAvailable()) {
            return@withContext fail("Akses root tidak tersedia atau ditolak.")
        }

        if (!reuse) {
            val oldBytes = if (tracked != null) swapSizeMb.toLong() * MB else 0L
            val free = freeBytes()
            val after = free + oldBytes - sizeMb.toLong() * MB
            if (after < RESERVE_BYTES) {
                return@withContext fail(
                    "Ruang penyimpanan tidak cukup. Sisa ${Fmt.bytes(free)}; setelah membuat swap ${sizeMb} MB " +
                        "harus tersisa minimal 2 GB (akan tersisa ${Fmt.bytes(maxOf(after, 0L))})."
                )
            }
            if (tracked != null) {
                onProgress(0, "Menghapus file swap lama…")
                val d = deleteSwap()
                if (!d.ok) return@withContext d
            }
        }

        if (root) {
            if (!reuse) {
                onProgress(0, "Membuat file swap ${sizeMb} MB…")
                val r = RootShell.exec(sh("create", path, sizeMb.toString()), true, 30 * 60_000L) { line ->
                    if (line.startsWith("PROGRESS:")) {
                        val n = line.removePrefix("PROGRESS:").trim().toIntOrNull()
                        if (n != null) onProgress((n * 90L / sizeMb).toInt(), "Membuat file swap… $n / $sizeMb MB")
                    }
                }
                val (ok, msg) = parse(r)
                if (!ok) return@withContext fail("Gagal membuat file swap: $msg")
                saveSwapState(path, sizeMb, true, false)
            }
            onProgress(92, "Mengaktifkan swap (prioritas di bawah ZRAM)…")
            val on = parse(RootShell.exec(sh("swapon", path), true, 60_000L))
            if (!on.first) {
                return@withContext fail("Swap gagal diaktifkan: ${on.second}\nFile swap tetap tersimpan di $path; kamu bisa mencoba lagi atau menghapusnya.")
            }
            setActive(true)
            onProgress(96, "Menerapkan tuning kernel…")
            swappiness = swappinessValue
            val t = applyTuning(swappinessValue)
            onProgress(100, "Selesai")
            OpResult(
                true,
                "Swap ${sizeMb} MB aktif di $path\n(${on.second})\n" +
                    if (t.ok) "Tuning: ${t.message}" else "Peringatan tuning: ${t.message}"
            )
        } else {
            if (!reuse) {
                val a = allocateNonRoot(path, sizeMb, onProgress)
                if (!a.ok) return@withContext a
                saveSwapState(path, sizeMb, false, true)
            } else {
                setActive(true)
            }
            onProgress(97, "Membersihkan memori…")
            val info = optimizeMemory()
            onProgress(100, "Selesai")
            OpResult(
                true,
                "File alokasi ${sizeMb} MB siap di $path.\n$info\n\n" +
                    "Catatan: tanpa root, Android tidak mengizinkan swapon, jadi mode ini tidak menambah RAM virtual sungguhan."
            )
        }
    }

    private suspend fun allocateNonRoot(path: String, sizeMb: Int, onProgress: (Int, String) -> Unit): OpResult =
        withContext(Dispatchers.IO) {
            val f = File(path)
            val total = sizeMb.toLong() * MB
            try {
                RandomAccessFile(f, "rw").use { raf ->
                    raf.setLength(0)
                    val buf = ByteArray(CHUNK_BYTES)
                    var written = 0L
                    while (written < total) {
                        ensureActive()
                        val n = minOf(buf.size.toLong(), total - written).toInt()
                        raf.write(buf, 0, n)
                        written += n
                        val mb = (written / MB).toInt()
                        onProgress((written * 95 / total).toInt(), "Mengalokasikan… $mb / $sizeMb MB")
                    }
                    raf.fd.sync()
                }
                OpResult(true, "OK")
            } catch (e: IOException) {
                f.delete()
                fail("Gagal mengalokasikan file: ${e.message} (ruang penyimpanan mungkin penuh). File parsial dihapus.")
            } catch (e: kotlinx.coroutines.CancellationException) {
                f.delete()
                throw e
            }
        }

    /** Non-root: GC + trim cache milik app, lalu laporkan memori tersedia. */
    fun optimizeMemory(): String {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val before = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        System.gc()
        System.runFinalization()
        Runtime.getRuntime().gc()
        ctx.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
        ctx.externalCacheDir?.listFiles()?.forEach { it.deleteRecursively() }
        val after = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return "GC & trim cache selesai. RAM tersedia: ${Fmt.bytes(before.availMem)} → ${Fmt.bytes(after.availMem)}."
    }

    // ---------------------------------------------------------------- nonaktifkan / hapus

    /** Matikan swap saja (unmount); file tetap tersimpan. */
    suspend fun deactivate(): OpResult = withContext(Dispatchers.IO) {
        val path = swapPath ?: return@withContext OpResult(true, "Tidak ada swap yang terlacak.")
        if (swapIsRoot) {
            if (!RootShell.isRootAvailable()) return@withContext fail("Akses root tidak tersedia untuk menjalankan swapoff.")
            val (ok, msg) = parse(RootShell.exec(sh("swapoff", path), true, 5 * 60_000L))
            if (!ok) return@withContext fail("swapoff gagal: $msg")
            val still = readSwaps(true)?.any { it.path == path } ?: false
            if (still) return@withContext fail("swapoff selesai tetapi $path masih terdaftar di /proc/swaps.")
        }
        setActive(false)
        OpResult(true, "Swap dimatikan (${swapSizeMb} MB). File masih tersimpan; gunakan \"Hapus File Swap Permanen\" untuk mengembalikan ruang penyimpanan.")
    }

    /**
     * Hapus permanen, berurutan & terverifikasi:
     * 1) swapoff + cek /proc/swaps  2) rm -f (root) dan File.delete()  3) cek ulang exists  4) bersihkan state.
     */
    suspend fun deleteSwap(): OpResult = withContext(Dispatchers.IO) {
        var path: String? = swapPath
        var isRoot = swapIsRoot
        if (path == null) {
            if (File(nonRootPath()).exists()) {
                path = nonRootPath(); isRoot = false
            } else if (RootShell.cachedRoot() == true && fileExists(ROOT_SWAP_PATH, true)) {
                path = ROOT_SWAP_PATH; isRoot = true
            } else {
                return@withContext OpResult(true, "Tidak ada file swap yang perlu dihapus.")
            }
        }
        val target: String = path ?: return@withContext OpResult(true, "Tidak ada file swap yang perlu dihapus.")
        var freed = 0L

        if (isRoot) {
            if (!RootShell.isRootAvailable()) {
                return@withContext fail("Akses root tidak tersedia. File swap root ($target) tidak bisa dihapus tanpa root.")
            }
            // Langkah 1 & 2 dijalankan berurutan di dalam skrip: swapoff -> verifikasi /proc/swaps -> rm -f
            val (ok, msg) = parse(RootShell.exec(sh("delete", target), true, 5 * 60_000L))
            if (!ok) return@withContext fail("Penghapusan gagal: $msg")
            freed = Regex("freed=(\\d+)").find(msg)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            File(target).delete() // sekadar jaga-jaga jika path terlihat oleh app
            // Langkah 3: verifikasi ulang
            val stillRoot = fileExists(target, true)
            if (stillRoot || File(target).exists()) {
                return@withContext fail("File $target MASIH ADA setelah rm -f. Kemungkinan filesystem read-only, file bersifat immutable, atau swap masih dipakai kernel.")
            }
        } else {
            val f = File(target)
            if (f.exists()) {
                freed = f.length()
                f.delete()
            }
            if (f.exists()) {
                return@withContext fail("File.delete() gagal: $target masih ada (izin ditolak atau file sedang dikunci).")
            }
        }

        if (freed <= 0L && swapSizeMb > 0) freed = swapSizeMb.toLong() * MB
        clearSwapState()
        OpResult(true, "File swap terhapus. Kapasitas penyimpanan dikembalikan: ${Fmt.bytes(freed)}.", freed)
    }

    // ---------------------------------------------------------------- tuning (root)

    suspend fun applyTuning(swappinessValue: Int, vfs: Int = 50): OpResult = withContext(Dispatchers.IO) {
        if (!RootShell.isRootAvailable()) return@withContext fail("Butuh akses root.")
        val (ok, msg) = parse(RootShell.exec(sh("tune", swappinessValue.toString(), vfs.toString()), true, 30_000L))
        OpResult(ok, msg)
    }

    suspend fun dropCaches(): OpResult = withContext(Dispatchers.IO) {
        if (!RootShell.isRootAvailable()) return@withContext fail("Butuh akses root.")
        val (ok, msg) = parse(RootShell.exec(sh("dropcaches"), true, 60_000L))
        OpResult(ok, if (ok) "Cache dibersihkan (sync; echo 3 > /proc/sys/vm/drop_caches)." else msg)
    }

    suspend fun zramInfo(): ZramInfo = withContext(Dispatchers.IO) {
        val r = RootShell.exec(sh("zraminfo"), true, 20_000L)
        val lines = r.out.lines().map { it.trim() }
        val algoLine = lines.firstOrNull { it.startsWith("ALGOS:") }?.removePrefix("ALGOS:").orEmpty()
        val tokens = algoLine.split(" ").filter { it.isNotBlank() }
        val size = lines.firstOrNull { it.startsWith("DISKSIZE:") }?.removePrefix("DISKSIZE:")?.trim()?.toLongOrNull() ?: 0L
        ZramInfo(
            available = lines.any { it == "OK:zram" },
            algos = tokens.map { it.trim('[', ']') },
            current = tokens.firstOrNull { it.startsWith("[") }?.trim('[', ']'),
            sizeMb = size / MB
        )
    }

    suspend fun applyZram(sizeMb: Int, algo: String): OpResult = withContext(Dispatchers.IO) {
        if (!RootShell.isRootAvailable()) return@withContext fail("Butuh akses root.")
        val (ok, msg) = parse(RootShell.exec(sh("zram", sizeMb.toString(), algo), true, 5 * 60_000L))
        OpResult(ok, msg)
    }

    // ---------------------------------------------------------------- boot

    /** Dipanggil BootReceiver: aktifkan lagi swapfile root + tuning. */
    suspend fun restoreAfterBoot(): OpResult {
        val path = swapPath ?: return fail("Tidak ada swap terlacak.")
        if (!swapIsRoot) return OpResult(true, "Mode non-root: tidak ada yang perlu diaktifkan.")
        var attempt = 0
        while (attempt < 3) {
            if (RootShell.isRootAvailable(force = attempt > 0)) break
            attempt++
            delay(2000)
        }
        if (RootShell.cachedRoot() != true) return fail("Root tidak tersedia saat boot.")
        if (!fileExists(path, true)) return fail("File swap tidak ditemukan: $path")
        val (ok, msg) = parse(RootShell.exec(sh("swapon", path), true, 60_000L))
        if (ok) applyTuning(swappiness)
        return OpResult(ok, msg)
    }

    companion object {
        private const val PREFS = "swapflex"
        private const val K_MODE = "mode"
        private const val K_PATH = "swap_path"
        private const val K_SIZE = "swap_size_mb"
        private const val K_IS_ROOT = "swap_is_root"
        private const val K_ACTIVE = "swap_want_active"
        private const val K_BOOT = "boot_enabled"
        private const val K_SWAPPINESS = "swappiness"
        private const val K_SELECTED = "selected_size_mb"

        const val ROOT_SWAP_PATH = "/data/local/swapflex/swapfile"
        private const val MB = 1024L * 1024L
        private const val CHUNK_BYTES = 4 * 1024 * 1024
        private const val RESERVE_BYTES = 2048L * MB
    }
}
