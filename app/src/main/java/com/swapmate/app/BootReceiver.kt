package com.swapmate.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val p = Prefs(context)
        if (!p.autoBoot || p.swapPath.isEmpty() || p.activeMode != "root") return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val script = SwapManager.installScript(context)
                RootShell.run(
                    "sh '$script' enable '${p.swapPath}' ${p.sizeMb} ${p.storageType} ${p.swappiness} '${p.loopDevice}'"
                )
            } finally {
                pending.finish()
            }
        }
    }
}
