package com.swapmate.app

import android.content.Context
import android.os.Environment
import android.os.StatFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

object SwapManager {
    const val MIN_MB = 256
    const val MAX_MB = 12288
    const val RESERVE_MB = 1536L
    const val FAT_MAX_MB = 4000

    fun installScript(ctx: Context): String {
        val out = File(ctx.filesDir, "swapctl.sh")
        ctx.assets.open("swapctl.sh").use { i -> out.outputStream().use { o -> i.copyTo(o) } }
        out.setReadable(true, false)
        out.setExecutable(true, false)
        return out.absolutePath
    }

    fun internalDir(ctx: Context): File =
        ctx.getExternalFilesDirs(null).firstOrNull() ?: ctx.filesDir

    fun sdDir(ctx: Context): File? {
        val dirs = ctx.getExternalFilesDirs(null)
        for (i in 1 until dirs.size) {
            val d = dirs[i] ?: continue
            if (Environment.getExternalStorageState(d) == Environment.MEDIA_MOUNTED) return d
        }
        return null
    }

    fun freeMb(ctx: Context, storage: String): Long {
        val path = if (storage == "sd") (sdDir(ctx)?.path ?: return 0L)
        else Environment.getDataDirectory().path
        return try {
            StatFs(path).availableBytes / 1048576L
        } catch (e: Exception) {
            0L
        }
    }

    fun sdUuid(dir: File): String? =
        Regex("/storage/([^/]+)/").find(dir.path)?.groupValues?.get(1)

    fun sdFsType(dir: File): String {
        val uuid = sdUuid(dir) ?: return "unknown"
        return try {
            val types = File("/proc/mounts").readLines()
                .filter { it.contains(uuid) }
                .map { it.split(" ").getOrNull(2) ?: "" }
            types.firstOrNull { it !in setOf("fuse", "sdcardfs", "esdfs", "") }
                ?: types.firstOrNull() ?: "unknown"
        } catch (e: Exception) {
            "unknown"
        }
    }

    fun isFat(fs: String) = fs.lowercase() in setOf("vfat", "msdos", "fat", "fat32", "fat16")

    fun nonRootPath(ctx: Context, storage: String): String {
        val dir = if (storage == "sd") sdDir(ctx) ?: throw IllegalStateException("Kartu SD tidak terdeteksi")
        else internalDir(ctx)
        return File(dir, "swapfile").absolutePath
    }

    /** Blocking (butuh root) — panggil dari Dispatchers.IO. */
    fun rootPath(ctx: Context, storage: String): String {
        if (storage != "sd") return "/data/local/swapmate/swapfile"
        val sd = sdDir(ctx) ?: throw IllegalStateException("Kartu SD tidak terdeteksi")
        val uuid = sdUuid(sd)
        if (uuid != null && RootShell.exists("/mnt/media_rw/$uuid")) {
            return "/mnt/media_rw/$uuid/swapmate/swapfile"
        }
        return File(sd, "swapfile").absolutePath
    }

    /** Non-root: alokasi file 4MB per chunk di IO thread (anti-OOM & anti-freeze). */
    suspend fun allocateNonRoot(path: String, sizeMb: Int, onProgress: (Int) -> Unit) =
        withContext(Dispatchers.IO) {
            val f = File(path)
            f.parentFile?.mkdirs()
            if (f.exists()) f.delete()
            val buf = ByteArray(4 * 1024 * 1024)
            val chunks = sizeMb / 4
            var last = -1
            try {
                FileOutputStream(f).use { out ->
                    for (i in 0 until chunks) {
                        ensureActive()
                        out.write(buf)
                        if (i % 16 == 15) out.flush()
                        val pct = (i + 1) * 100 / chunks
                        if (pct != last) {
                            last = pct
                            onProgress(pct)
                        }
                    }
                    out.flush()
                    out.fd.sync()
                }
            } catch (e: Throwable) {
                f.delete()
                throw e
            }
        }

    fun trimCache(ctx: Context) {
        try {
            ctx.cacheDir.deleteRecursively()
            ctx.cacheDir.mkdirs()
        } catch (_: Exception) {
        }
        System.gc()
        Runtime.getRuntime().gc()
    }

    fun readSwaps(): String = try {
        File("/proc/swaps").readText()
    } catch (e: Exception) {
        ""
    }

    fun formatMb(mb: Long): String =
        if (mb >= 1024) String.format(Locale.US, "%.2f GB", mb / 1024.0) else "$mb MB"
}
