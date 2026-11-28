package com.swapmate.app

import android.content.Context

class Prefs(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("swapmate", Context.MODE_PRIVATE)

    var swapPath: String
        get() = sp.getString("swap_path", "") ?: ""
        set(v) = sp.edit().putString("swap_path", v).apply()
    var loopDevice: String
        get() = sp.getString("loop_device", "none") ?: "none"
        set(v) = sp.edit().putString("loop_device", v).apply()
    var storageType: String
        get() = sp.getString("storage_type", "internal") ?: "internal"
        set(v) = sp.edit().putString("storage_type", v).apply()
    var sizeMb: Int
        get() = sp.getInt("size_mb", 1024)
        set(v) = sp.edit().putInt("size_mb", v).apply()
    var autoBoot: Boolean
        get() = sp.getBoolean("auto_boot", false)
        set(v) = sp.edit().putBoolean("auto_boot", v).apply()
    var mode: String
        get() = sp.getString("mode", "auto") ?: "auto"
        set(v) = sp.edit().putString("mode", v).apply()
    var activeMode: String
        get() = sp.getString("active_mode", "") ?: ""
        set(v) = sp.edit().putString("active_mode", v).apply()
    var swappiness: Int
        get() = sp.getInt("swappiness", 30)
        set(v) = sp.edit().putInt("swappiness", v).apply()

    fun clearSwap() {
        sp.edit().remove("swap_path").remove("loop_device").remove("active_mode").apply()
    }
}
