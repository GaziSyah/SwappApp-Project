package com.swapflex.app

import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.swapflex.app.databinding.ActivityMainBinding
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var mgr: SwapManager

    /** null = sedang diperiksa */
    private var rootAvailable: Boolean? = null
    private var busy = false
    private var sizeOk = true
    private var ignoreUi = false

    private val presetChips by lazy {
        mapOf(
            b.chip512 to 512,
            b.chip1024 to 1024,
            b.chip1536 to 1536,
            b.chip2048 to 2048
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        mgr = SwapManager(applicationContext)

        setupModeToggle()
        setupSizeControls()
        setupTuningControls()
        setupButtons()

        b.swBoot.isChecked = mgr.bootEnabled
        b.swBoot.setOnCheckedChangeListener { _, checked -> mgr.bootEnabled = checked }
        b.tvRootStatus.setOnClickListener { detectRoot(force = true) }

        updateModeUi()
        detectRoot(force = false)

        // Dashboard real-time (hanya saat activity terlihat)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    refresh(allowRoot = false)
                    delay(2000)
                }
            }
        }
    }

    // ------------------------------------------------------------------ root & mode

    private fun useRoot(): Boolean = mgr.mode != Mode.NON_ROOT && rootAvailable == true

    private fun detectRoot(force: Boolean) {
        rootAvailable = null
        updateModeUi()
        lifecycleScope.launch {
            rootAvailable = RootShell.isRootAvailable(force)
            updateModeUi()
            if (rootAvailable == true) loadZramInfo()
            refresh(allowRoot = true)
        }
    }

    private fun setupModeToggle() {
        b.tgMode.check(
            when (mgr.mode) {
                Mode.AUTO -> R.id.btn_mode_auto
                Mode.ROOT -> R.id.btn_mode_root
                Mode.NON_ROOT -> R.id.btn_mode_nonroot
            }
        )
        b.tgMode.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            mgr.mode = when (id) {
                R.id.btn_mode_root -> Mode.ROOT
                R.id.btn_mode_nonroot -> Mode.NON_ROOT
                else -> Mode.AUTO
            }
            if (mgr.mode == Mode.ROOT && rootAvailable != true) detectRoot(force = true)
            updateModeUi()
            lifecycleScope.launch { refresh(allowRoot = true) }
        }
    }

    private fun updateModeUi() {
        val root = useRoot()
        b.tvRootStatus.text = when (rootAvailable) {
            null -> "⏳ Memeriksa akses root…"
            true -> "✅ Root: TERSEDIA"
            false -> "⛔ Root: tidak tersedia (ketuk untuk cek ulang)"
        }
        val modeName = if (root) "ROOT (swapfile native, ZRAM diprioritaskan)" else "NON-ROOT (alokasi file + pembersihan memori)"
        val extra = if (mgr.mode == Mode.ROOT && rootAvailable == false) "\n⚠ Mode Root dipilih tetapi root tidak tersedia, memakai Non-Root." else ""
        b.tvModeInfo.text = "Mode aktif: $modeName$extra"
        b.cardTuning.visibility = if (root) View.VISIBLE else View.GONE
        b.tvNonrootNote.visibility = if (root) View.GONE else View.VISIBLE
    }

    // ------------------------------------------------------------------ kontrol ukuran

    private fun setupSizeControls() {
        b.slSize.setLabelFormatter { "${it.toInt()} MB" }
        val saved = ((mgr.selectedSizeMb.coerceIn(256, 2048)) / 128) * 128
        b.slSize.value = saved.toFloat()
        onSizeChanged(saved)

        b.slSize.addOnChangeListener { _, v, _ -> onSizeChanged(v.toInt()) }
        b.cgPresets.setOnCheckedStateChangeListener { _, ids ->
            if (ignoreUi) return@setOnCheckedStateChangeListener
            val id = ids.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val size = presetChips.entries.firstOrNull { it.key.id == id }?.value ?: return@setOnCheckedStateChangeListener
            if (size.toFloat() <= b.slSize.valueTo) b.slSize.value = size.toFloat()
        }
    }

    private fun onSizeChanged(mb: Int) {
        b.tvSizeLabel.text = "Ukuran swap: $mb MB"
        mgr.selectedSizeMb = mb
        ignoreUi = true
        val match = presetChips.entries.firstOrNull { it.value == mb }
        if (match == null) b.cgPresets.clearCheck() else match.key.isChecked = true
        ignoreUi = false
    }

    /** Batasi slider agar sisa penyimpanan minimal 2 GB setelah swap dibuat. */
    private fun updateSizeLimits(s: Snapshot) {
        val existingMb = if (mgr.swapPath != null) mgr.swapSizeMb.toLong() else 0L
        val limit = s.storageFreeBytes / 1048576L + existingMb - 2048L
        val steps = ((minOf(limit, 8192L) - 256L) / 128L).toInt()
        sizeOk = steps >= 1
        val newTo = if (sizeOk) 256f + 128f * steps else 384f

        b.slSize.isEnabled = sizeOk && !busy
        if (b.slSize.valueTo != newTo) {
            if (b.slSize.value > newTo) b.slSize.value = newTo
            b.slSize.valueTo = newTo
        }
        presetChips.forEach { (chip, size) -> chip.isEnabled = sizeOk && !busy && size.toFloat() <= newTo }

        b.tvSizeHint.text = if (sizeOk) {
            "Maks. ${newTo.toInt()} MB • sisa penyimpanan ${Fmt.bytes(s.storageFreeBytes)} • minimal 2 GB tetap dikosongkan"
        } else {
            "⚠ Ruang penyimpanan tidak cukup. Sisa ${Fmt.bytes(s.storageFreeBytes)}; butuh minimal 2 GB kosong setelah swap dibuat."
        }
        updateButtons()
    }

    // ------------------------------------------------------------------ tuning

    private fun setupTuningControls() {
        val sw = mgr.swappiness.coerceIn(10, 60)
        b.slSwappiness.value = sw.toFloat()
        b.tvSwappinessLabel.text = "vm.swappiness: $sw"
        b.slSwappiness.addOnChangeListener { _, v, _ ->
            b.tvSwappinessLabel.text = "vm.swappiness: ${v.toInt()}"
            mgr.swappiness = v.toInt()
        }

        b.slZramSize.setLabelFormatter { "${it.toInt()} MB" }
        b.slZramSize.addOnChangeListener { _, v, _ -> b.tvZramSizeLabel.text = "Ukuran ZRAM: ${v.toInt()} MB" }
    }

    private fun loadZramInfo() {
        lifecycleScope.launch {
            val z = mgr.zramInfo()
            if (!z.available) {
                b.tilZramAlgo.isEnabled = false
                b.slZramSize.isEnabled = false
                b.btnApplyZram.isEnabled = false
                b.tilZramAlgo.hint = "ZRAM tidak didukung kernel ini"
                return@launch
            }
            b.actvZramAlgo.setAdapter(ArrayAdapter(this@MainActivity, android.R.layout.simple_list_item_1, z.algos))
            b.actvZramAlgo.setText(z.current ?: z.algos.firstOrNull().orEmpty(), false)
            if (z.sizeMb > 0) {
                val v = ((z.sizeMb / 256) * 256).toInt().coerceIn(256, 4096)
                b.slZramSize.value = v.toFloat()
                b.tvZramSizeLabel.text = "Ukuran ZRAM: $v MB"
            }
        }
    }

    // ------------------------------------------------------------------ tombol

    private fun setupButtons() {
        b.btnActivate.setOnClickListener {
            val size = b.slSize.value.toInt()
            val root = useRoot()
            val sw = b.slSwappiness.value.toInt()
            runOp {
                showProgress(0, "Menyiapkan…")
                val res = mgr.activate(size, root, sw) { pct, msg -> runOnUiThread { showProgress(pct, msg) } }
                hideProgress()
                showResult("Aktifkan Swap", res)
            }
        }

        b.btnDeactivate.setOnClickListener {
            runOp {
                showProgress(50, "Mematikan swap (swapoff)…")
                val res = mgr.deactivate()
                hideProgress()
                showResult("Matikan Swap", res)
            }
        }

        b.btnDelete.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Hapus file swap permanen?")
                .setMessage("Swap akan dimatikan (swapoff), file dihapus, lalu ruang penyimpanan dikembalikan. Proses ini bisa memakan waktu jika swap sedang banyak terpakai.")
                .setNegativeButton("Batal", null)
                .setPositiveButton("Hapus") { _, _ ->
                    runOp {
                        showProgress(50, "Swapoff, menghapus & memverifikasi…")
                        val res = mgr.deleteSwap()
                        hideProgress()
                        showResult("Hapus File Swap", res)
                    }
                }
                .show()
        }

        b.btnApplyTuning.setOnClickListener {
            val sw = b.slSwappiness.value.toInt()
            runOp {
                val res = mgr.applyTuning(sw)
                showResult("Tuning Kernel", res)
            }
        }

        b.btnDropCaches.setOnClickListener {
            runOp { showResult("Drop Caches", mgr.dropCaches()) }
        }

        b.btnApplyZram.setOnClickListener {
            val size = b.slZramSize.value.toInt()
            val algo = b.actvZramAlgo.text?.toString()?.trim().orEmpty()
            MaterialAlertDialogBuilder(this)
                .setTitle("Atur ulang ZRAM?")
                .setMessage("ZRAM akan dimatikan sementara lalu dibuat ulang ($size MB, ${algo.ifBlank { "algoritma bawaan" }}). Pastikan RAM kosong cukup. Pengaturan ini tidak permanen setelah restart.")
                .setNegativeButton("Batal", null)
                .setPositiveButton("Terapkan") { _, _ ->
                    runOp {
                        showProgress(50, "Mengatur ulang ZRAM…")
                        val res = mgr.applyZram(size, algo)
                        hideProgress()
                        showResult("ZRAM", res)
                    }
                }
                .show()
        }
    }

    private fun runOp(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        updateButtons()
        lifecycleScope.launch {
            try {
                block()
            } finally {
                busy = false
                hideProgress()
                refresh(allowRoot = true)
            }
        }
    }

    private fun updateButtons() {
        b.btnActivate.isEnabled = !busy && sizeOk
        b.btnDeactivate.isEnabled = !busy
        b.btnDelete.isEnabled = !busy
        b.btnApplyTuning.isEnabled = !busy
        b.btnDropCaches.isEnabled = !busy
        b.btnApplyZram.isEnabled = !busy && b.tilZramAlgo.isEnabled
        b.slSize.isEnabled = !busy && sizeOk
        b.tgMode.isEnabled = !busy
    }

    private fun showProgress(pct: Int, msg: String) {
        b.pbProgress.visibility = View.VISIBLE
        b.tvProgress.visibility = View.VISIBLE
        b.pbProgress.setProgressCompat(pct.coerceIn(0, 100), true)
        b.tvProgress.text = "$msg ($pct%)"
    }

    private fun hideProgress() {
        b.pbProgress.visibility = View.GONE
        b.tvProgress.visibility = View.GONE
    }

    private fun showResult(title: String, res: OpResult) {
        MaterialAlertDialogBuilder(this)
            .setTitle(if (res.ok) "✅ $title" else "❌ $title")
            .setMessage(res.message)
            .setPositiveButton("OK", null)
            .show()
        if (res.ok && res.freedBytes > 0) {
            Snackbar.make(b.root, "Penyimpanan dikembalikan: ${Fmt.bytes(res.freedBytes)}", Snackbar.LENGTH_LONG).show()
        }
    }

    // ------------------------------------------------------------------ dashboard

    private suspend fun refresh(allowRoot: Boolean) {
        val s = mgr.snapshot(allowRoot)
        render(s)
    }

    private fun render(s: Snapshot) {
        // RAM fisik
        val used = (s.memTotalKb - s.memAvailKb).coerceAtLeast(0L)
        val pct = if (s.memTotalKb > 0) (used * 100 / s.memTotalKb).toInt() else 0
        b.pbRam.setProgressCompat(pct, true)
        b.tvRamDetail.text = "Terpakai ${Fmt.kb(used)} dari ${Fmt.kb(s.memTotalKb)} ($pct%) • Tersedia ${Fmt.kb(s.memAvailKb)}"

        // ZRAM
        val swaps = s.swaps
        b.tvZramStatus.text = when {
            swaps == null -> "ZRAM: tidak bisa dibaca tanpa root (lihat total swap sistem di bawah)"
            swaps.none { it.isZram } -> "ZRAM: tidak aktif / tidak terdeteksi"
            else -> swaps.filter { it.isZram }.joinToString("\n") {
                "ZRAM AKTIF: ${Fmt.kb(it.sizeKb)} • terpakai ${Fmt.kb(it.usedKb)} • prioritas ${it.priority}"
            }
        }

        // Swap SwapFlex
        val path = mgr.swapPath
        val entry = if (path != null) swaps?.firstOrNull { it.path == path } else null
        b.tvSwapStatus.text = when {
            path == null -> "Swap SwapFlex: belum dibuat"
            s.ourSwapActive -> {
                val type = if (mgr.swapIsRoot) "Root" else "Non-Root"
                val prio = entry?.let { " • prioritas ${it.priority} • terpakai ${Fmt.kb(it.usedKb)}" }.orEmpty()
                "Swap SwapFlex: AKTIF ($type) • ${mgr.swapSizeMb} MB$prio\nLokasi: $path"
            }
            else -> "Swap SwapFlex: NONAKTIF • file tersimpan ${mgr.swapSizeMb} MB\nLokasi: $path"
        }
        b.tvSystemSwap.text = "Total swap sistem: ${Fmt.kb(s.swapTotalKb)} • terpakai ${Fmt.kb((s.swapTotalKb - s.swapFreeKb).coerceAtLeast(0L))}"

        // Penyimpanan internal
        val usedStorage = (s.storageTotalBytes - s.storageFreeBytes).coerceAtLeast(0L)
        val sp = if (s.storageTotalBytes > 0) (usedStorage * 100 / s.storageTotalBytes).toInt() else 0
        b.pbStorage.setProgressCompat(sp, true)
        b.tvStorageDetail.text = "Penyimpanan internal: sisa ${Fmt.bytes(s.storageFreeBytes)} dari ${Fmt.bytes(s.storageTotalBytes)} ($sp% terpakai)"

        updateSizeLimits(s)
    }
}
