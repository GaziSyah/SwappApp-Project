package com.swapflex.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Mengaktifkan kembali swapfile (mode root) setelah HP restart, jika toggle auto-start dinyalakan. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val mgr = SwapManager(context.applicationContext)
        if (!mgr.bootEnabled || !mgr.wantActive || mgr.swapPath == null) return

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                mgr.restoreAfterBoot()
            } finally {
                pending.finish()
            }
        }
    }
}
