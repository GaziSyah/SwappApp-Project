package com.swapmate.app

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.swapmate.app.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var prefs: Prefs
    private var rootChecked = false
    private var rootAvailable = false
    private var sizeMb = 1024
    private var busy = false
    private var syncing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        prefs = Prefs(this)

        // Mode
        b.toggleMode.check(
            when (prefs.mode) {
                "root" -> R.id.btnModeRoot
                "nonroot" -> R.id.btnModeNonRoot
                else -> R.id.btnModeAuto
            }
        )
        b.toggleMode.addOnButtonCheckedListener { _, id, checked ->
            if (checked) {
                prefs.mode = when (id) {
                    R.id.btnModeRoot -> "root"
                    R.id.btnModeNonRoot -> "nonroot"
                    else -> "auto"
                }
                updateModeInfo()
            }
        }

        // Storage
        b.toggleStorage.check(if (prefs.storageType == "sd") R.id.btnSd else R.id.btnInternal)
        b.toggleStorage.addOnButtonCheckedListener { _, _, checked ->
            if (checked) refreshStorageInfo()
        }

        // Size
        sizeMb = prefs.sizeMb.coerceIn(SwapManager.MIN_MB, SwapManager.MAX_MB)
        b.sliderSize.addOnChangeListener { _, value, fromUser ->
            if (fromUser) setSize(value.toInt(), updateSlider = false)
        }
        b.etSize.doAfterTextChanged {
            if (!syncing) {
                val v = it?.toString()?.toIntOrNull() ?: return@doAfterTextChanged
                setSize(v, updateText = false)
            }
        }
        val presets = listOf(
            "256 MB" to 256, "512 MB" to 512, "1 GB" to 1024, "2 GB" to 2048,
            "4 GB" to 4096, "8 GB" to 8192, "12 GB" to 12288
        )
        for ((label, mb) in presets) {
            val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
            btn.text = label
            btn.setOnClickListener { setSize(mb) }
            b.presetContainer.addView(btn)
        }
        setSize(sizeMb)

        // Swappiness
        val sw = (Math.round(prefs.swappiness / 5f) * 5).coerceIn(10, 60)
        b.sliderSwappiness.value = sw.toFloat()
        b.tvSwappiness.text = "vm.swappiness: $sw (khusus mode Root)"
        b.sliderSwappiness.addOnChangeListener { _, v, _ ->
            b.tvSwappiness.text = "vm.swappiness: ${v.toInt()} (khusus mode Root)"
        }

        // Auto boot
        b.switchAutoBoot.isChecked = prefs.autoBoot
        b.switchAutoBoot.setOnCheckedChangeListener { _, c -> prefs.autoBoot = c }

        b.btnActivate.setOnClickListener { activate() }
        b.btnDelete.setOnClickListener { confirmDelete() }

        refreshStorageInfo()
        refreshStatus()
        updateModeInfo()

        lifecycleScope.launch {
            rootAvailable = withContext(Dispatchers.IO) { RootShell.isRootAvailable() }
            rootChecked = true
            updateModeInfo()
        }
    }

    // ---------- UI helpers ----------
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun log(s: String) {
        runOnUiThread {
            b.tvLog.text = (b.tvLog.text.toString() + s + "\n").takeLast(4000)
        }
    }

    private fun showProgress(p: Int) {
        runOnUiThread {
            b.progress.setProgressCompat(p, true)
            b.tvProgress.text = "$p%"
        }
    }

    private fun setBusy(v: Boolean) {
        busy = v
        b.btnActivate.isEnabled = !v
        b.btnDelete.isEnabled = !v
        b.progress.visibility = if (v) View.VISIBLE else View.GONE
        b.tvProgress.visibility = if (v) View.VISIBLE else View.GONE
        if (v) showProgress(0)
    }

    private fun setSize(v: Int, updateText: Boolean = true, updateSlider: Boolean = true) {
        syncing = true
        sizeMb = v
        if (updateText) b.etSize.setText(v.toString())
        if (updateSlider) {
            val r = Math.round(v.coerceIn(SwapManager.MIN_MB, SwapManager.MAX_MB) / 256f) * 256
            b.sliderSize.value = r.toFloat()
        }
        b.tvSizeLabel.text = "Ukuran: ${SwapManager.formatMb(v.toLong())}"
        syncing = false
        updateWarning()
    }

    private fun selectedStorage() = if (b.toggleStorage.checkedButtonId == R.id.btnSd) "sd" else "internal"

    private fun resolveMode(): String? = when (prefs.mode) {
        "root" -> if (rootAvailable) "root" else null
        "nonroot" -> "nonroot"
        else -> if (rootAvailable) "root" else "nonroot"
    }

    private fun updateModeInfo() {
        val rootTxt = when {
            !rootChecked -> "memeriksa…"
            rootAvailable -> "TERDETEKSI ✔"
            else -> "tidak tersedia ✘"
        }
        val eff = if (!rootChecked) "-" else when (resolveMode()) {
            "root" -> "Root"
            "nonroot" -> "Non-Root"
            else -> "Root dipilih tapi tidak tersedia!"
        }
        b.tvRoot.text = "Akses root: $rootTxt\nMode yang dipakai: $eff"
    }

    private fun refreshStorageInfo() {
        val sd = SwapManager.sdDir(this)
        b.btnSd.isEnabled = sd != null
        if (sd == null && selectedStorage() == "sd") {
            b.toggleStorage.check(R.id.btnInternal)
        }
        val st = selectedStorage()
        prefs.storageType = st
        val free = SwapManager.freeMb(this, st)
        b.tvStorageInfo.text = if (st == "sd" && sd != null) {
            "Kartu SD • FS: ${SwapManager.sdFsType(sd)} • Kosong: ${SwapManager.formatMb(free)}"
        } else {
            "Memori Internal • Kosong: ${SwapManager.formatMb(free)}" +
                if (sd == null) "\n(Kartu SD tidak terdeteksi)" else ""
        }
        updateWarning()
    }

    private fun updateWarning() {
        val sd = SwapManager.sdDir(this)
        val msgs = ArrayList<String>()
        if (selectedStorage() == "sd" && sd != null) {
            val fs = SwapManager.sdFsType(sd)
            if (SwapManager.isFat(fs)) {
                msgs.add("⚠ SD Card FAT32: ukuran maksimal ${SwapManager.FAT_MAX_MB} MB.")
                if (sizeMb > SwapManager.FAT_MAX_MB) msgs.add("Ukuran saat ini melebihi batas FAT32!")
            }
        }
        if (sizeMb !in SwapManager.MIN_MB..SwapManager.MAX_MB) {
            msgs.add("⚠ Ukuran harus ${SwapManager.MIN_MB}–${SwapManager.MAX_MB} MB.")
        }
        b.tvWarning.visibility = if (msgs.isEmpty()) View.GONE else View.VISIBLE
        b.tvWarning.text = msgs.joinToString("\n")
    }

    private fun refreshStatus() {
        val sb = StringBuilder()
        if (prefs.swapPath.isEmpty()) {
            sb.append("Belum ada virtual memory SwapMate.")
        } else {
            sb.append("Aktif: ${SwapManager.formatMb(prefs.sizeMb.toLong())} (${prefs.activeMode})\n")
            sb.append("Path: ${prefs.swapPath}\n")
            sb.append("Loop: ${prefs.loopDevice} • Lokasi: ${prefs.storageType}")
        }
        val lines = SwapManager.readSwaps().lines().drop(1).filter { it.isNotBlank() }
        if (lines.isNotEmpty()) sb.append("\n\n/proc/swaps:\n" + lines.joinToString("\n") { it.trim().replace(Regex("\\s+"), "  ") })
        b.tvSwapStatus.text = sb.toString()
    }

    // ---------- Aktifkan ----------
    private fun activate() {
        if (busy) return
        if (prefs.swapPath.isNotEmpty()) {
            toast("Hapus virtual memory lama dulu (Hapus Permanen).")
            return
        }
        val mode = resolveMode()
        if (mode == null) {
            toast("Mode Root dipilih tetapi root tidak tersedia.")
            return
        }
        val storage = selectedStorage()
        val size = sizeMb
        if (size !in SwapManager.MIN_MB..SwapManager.MAX_MB) {
            toast("Ukuran harus ${SwapManager.MIN_MB}–${SwapManager.MAX_MB} MB.")
            return
        }
        val sd = SwapManager.sdDir(this)
        if (storage == "sd" && sd == null) {
            toast("Kartu SD tidak terdeteksi.")
            return
        }
        if (storage == "sd" && SwapManager.isFat(SwapManager.sdFsType(sd!!)) && size > SwapManager.FAT_MAX_MB) {
            toast("FAT32 maksimal ${SwapManager.FAT_MAX_MB} MB.")
            return
        }
        val free = SwapManager.freeMb(this, storage)
        if (free - size < SwapManager.RESERVE_MB) {
            toast("Sisa ruang harus ≥ 1.5 GB setelah alokasi. Kosong: ${SwapManager.formatMb(free)}.")
            return
        }
        val aligned = size / 4 * 4
        val swp = b.sliderSwappiness.value.toInt()
        prefs.swappiness = swp

        lifecycleScope.launch {
            setBusy(true)
            b.tvLog.text = ""
            try {
                if (mode == "root") createRoot(storage, aligned, swp) else createNonRoot(storage, aligned)
                toast("Virtual memory aktif: ${SwapManager.formatMb(aligned.toLong())}")
            } catch (e: Exception) {
                log("GAGAL: ${e.message}")
                toast("Gagal: ${e.message}")
            } finally {
                setBusy(false)
                refreshStatus()
                refreshStorageInfo()
            }
        }
    }

    private suspend fun createRoot(storage: String, size: Int, swp: Int) {
        val (path, script) = withContext(Dispatchers.IO) {
            Pair(SwapManager.rootPath(this@MainActivity, storage), SwapManager.installScript(this@MainActivity))
        }
        log("Mode Root • $path")
        var loop = "none"
        var ok = false
        var err = ""
        val code = withContext(Dispatchers.IO) {
            RootShell.run("sh '$script' create '$path' $size $storage $swp none") { line ->
                when {
                    line.startsWith("PROGRESS ") -> showProgress(line.removePrefix("PROGRESS ").trim().toIntOrNull() ?: 0)
                    line.startsWith("LOOP=") -> loop = line.removePrefix("LOOP=").trim()
                    line.startsWith("ERROR ") -> err = line.removePrefix("ERROR ")
                    line.startsWith("LOG ") -> log(line.removePrefix("LOG "))
                    line.trim() == "OK" -> ok = true
                    else -> {}
                }
            }
        }
        if (!ok) throw IllegalStateException(if (err.isNotEmpty()) err else "exit code $code")
        prefs.swapPath = path
        prefs.loopDevice = loop
        prefs.storageType = storage
        prefs.sizeMb = size
        prefs.autoBoot = b.switchAutoBoot.isChecked
        prefs.activeMode = "root"
        log("Selesai. Loop device: $loop")
    }

    private suspend fun createNonRoot(storage: String, size: Int) {
        val path = SwapManager.nonRootPath(this, storage)
        log("Mode Non-Root • $path")
        SwapManager.allocateNonRoot(path, size) { showProgress(it) }
        withContext(Dispatchers.IO) { SwapManager.trimCache(this@MainActivity) }
        prefs.swapPath = path
        prefs.loopDevice = "none"
        prefs.storageType = storage
        prefs.sizeMb = size
        prefs.autoBoot = b.switchAutoBoot.isChecked
        prefs.activeMode = "nonroot"
        log("Selesai. Ruang dialokasikan & cache dibersihkan.")
    }

    // ---------- Hapus permanen ----------
    private fun confirmDelete() {
        if (busy) return
        if (prefs.swapPath.isEmpty()) {
            toast("Tidak ada virtual memory untuk dihapus.")
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Hapus Permanen")
            .setMessage("swapoff, lepas loop device, lalu hapus file:\n${prefs.swapPath}")
            .setPositiveButton("Hapus") { _, _ -> doDelete() }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun doDelete() {
        val path = prefs.swapPath
        val loop = prefs.loopDevice
        val freedMb = prefs.sizeMb.toLong()
        val usedRoot = prefs.activeMode == "root"
        lifecycleScope.launch {
            setBusy(true)
            b.tvLog.text = ""
            try {
                val stillExists = withContext(Dispatchers.IO) {
                    if (usedRoot) {
                        val script = SwapManager.installScript(this@MainActivity)
                        RootShell.run("sh '$script' delete '$path' 0 x 0 '$loop'") { line ->
                            if (line.startsWith("LOG ")) log(line.removePrefix("LOG "))
                            else if (line.startsWith("ERROR ")) log(line)
                        }
                    }
                    runCatching { File(path).delete() }
                    val e1 = File(path).exists()
                    val e2 = if (usedRoot) RootShell.exists(path) else false
                    e1 || e2
                }
                if (stillExists) {
                    log("GAGAL: file masih ada, verifikasi tidak lolos.")
                    toast("Gagal menghapus file swap.")
                } else {
                    prefs.clearSwap()
                    log("Terverifikasi: file sudah tidak ada.")
                    toast("Dihapus. Ruang dibebaskan: ${SwapManager.formatMb(freedMb)}")
                    log("Dibebaskan: ${SwapManager.formatMb(freedMb)}")
                }
            } catch (e: Exception) {
                log("GAGAL: ${e.message}")
            } finally {
                setBusy(false)
                refreshStatus()
                refreshStorageInfo()
            }
        }
    }
}
