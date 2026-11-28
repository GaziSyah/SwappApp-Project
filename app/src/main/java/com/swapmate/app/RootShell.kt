package com.swapmate.app

object RootShell {
    fun isRootAvailable(): Boolean = try {
        val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "id"))
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        out.contains("uid=0")
    } catch (e: Exception) {
        false
    }

    /** Menjalankan perintah via su, mengalirkan setiap baris output ke [onLine]. */
    fun run(cmd: String, onLine: (String) -> Unit = {}): Int {
        val p = ProcessBuilder("su").redirectErrorStream(true).start()
        p.outputStream.bufferedWriter().use {
            it.write(cmd + "\nexit\n")
            it.flush()
        }
        p.inputStream.bufferedReader().forEachLine { onLine(it) }
        return p.waitFor()
    }

    fun exists(path: String): Boolean {
        var found = false
        run("[ -e '$path' ] && echo SM_YES || echo SM_NO") { if (it.trim() == "SM_YES") found = true }
        return found
    }
}
