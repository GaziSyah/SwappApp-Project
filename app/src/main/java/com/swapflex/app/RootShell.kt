package com.swapflex.app

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException

/** Eksekusi perintah shell (root via `su`, atau `sh` biasa) tanpa memblokir main thread. */
object RootShell {

    data class ShellResult(val code: Int, val out: String, val err: String) {
        val ok: Boolean get() = code == 0
    }

    @Volatile
    private var rootChecked: Boolean? = null

    /** Hasil cek root terakhir (null = belum pernah dicek). */
    fun cachedRoot(): Boolean? = rootChecked

    suspend fun isRootAvailable(force: Boolean = false): Boolean {
        if (!force) rootChecked?.let { return it }
        val r = exec("id", root = true, timeoutMs = 30_000L)
        val ok = r.code == 0 && r.out.contains("uid=0")
        rootChecked = ok
        return ok
    }

    /**
     * Menjalankan [command]. Jika [root] true perintah dikirim ke stdin `su`, jika tidak ke `sh`.
     * [onLine] dipanggil (dari thread IO) untuk setiap baris stdout.
     */
    suspend fun exec(
        command: String,
        root: Boolean,
        timeoutMs: Long = 60_000L,
        onLine: ((String) -> Unit)? = null
    ): ShellResult = withContext(Dispatchers.IO) {
        var proc: Process? = null
        try {
            val p = ProcessBuilder(if (root) "su" else "sh").start()
            proc = p
            p.outputStream.bufferedWriter().use { w ->
                w.write(command)
                w.write("\nexit\n")
            }
            val outSb = StringBuilder()
            val errSb = StringBuilder()
            val outJob = async {
                try {
                    p.inputStream.bufferedReader().forEachLine { l ->
                        synchronized(outSb) { outSb.append(l).append('\n') }
                        onLine?.invoke(l)
                    }
                } catch (e: IOException) {
                    // stream ditutup
                }
            }
            val errJob = async {
                try {
                    p.errorStream.bufferedReader().forEachLine { l -> errSb.append(l).append('\n') }
                } catch (e: IOException) {
                    // stream ditutup
                }
            }

            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            var code = -1
            var finished = false
            while (!finished) {
                try {
                    code = p.exitValue()
                    finished = true
                } catch (e: IllegalThreadStateException) {
                    if (SystemClock.elapsedRealtime() > deadline) {
                        p.destroy()
                        outJob.await()
                        errJob.await()
                        return@withContext ShellResult(-2, outSb.toString(), "Timeout: perintah melebihi ${timeoutMs / 1000} detik")
                    }
                    delay(50)
                }
            }
            outJob.await()
            errJob.await()
            ShellResult(code, outSb.toString(), errSb.toString())
        } catch (e: IOException) {
            ShellResult(-1, "", e.message ?: "IO error")
        } catch (e: SecurityException) {
            ShellResult(-1, "", e.message ?: "Security error")
        } finally {
            proc?.destroy()
        }
    }
}
