package com.ardi.djbasic

import android.content.Context
import android.content.SharedPreferences

/** Small settings store. Call [init] once at start-up. */
object Prefs {
    private var sp: SharedPreferences? = null

    fun init(context: Context) {
        sp = context.applicationContext.getSharedPreferences("dj_settings", Context.MODE_PRIVATE)
    }

    val store: SharedPreferences? get() = sp

    private fun bool(key: String, def: Boolean) = sp?.getBoolean(key, def) ?: def
    private fun int(key: String, def: Int) = sp?.getInt(key, def) ?: def
    private fun float(key: String, def: Float) = sp?.getFloat(key, def) ?: def

    var discs: Boolean
        get() = bool("discs", false)
        set(v) {
            sp?.edit()?.putBoolean("discs", v)?.apply()
        }

    /** 0 = 4 s, 1 = 7 s, 2 = 12 s of waveform on screen. */
    var zoom: Int
        get() = int("zoom", 1)
        set(v) {
            sp?.edit()?.putInt("zoom", v)?.apply()
        }

    /** 0 = smooth, 1 = equal power, 2 = sharp cut. */
    var curve: Int
        get() = int("curve", 0)
        set(v) {
            sp?.edit()?.putInt("curve", v)?.apply()
        }

    var quantize: Boolean
        get() = bool("quantize", false)
        set(v) {
            sp?.edit()?.putBoolean("quantize", v)?.apply()
        }

    var keepScreenOn: Boolean
        get() = bool("screenOn", true)
        set(v) {
            sp?.edit()?.putBoolean("screenOn", v)?.apply()
        }

    var hpMix: Float
        get() = float("hpMix", 0.5f)
        set(v) {
            sp?.edit()?.putFloat("hpMix", v)?.apply()
        }

    var hpVol: Float
        get() = float("hpVol", 0.8f)
        set(v) {
            sp?.edit()?.putFloat("hpVol", v)?.apply()
        }

    /** 0 = classic mixer, 1 = big waveforms, 2 = big discs. */
    var theme: Int
        get() = int("theme", 0)
        set(v) {
            sp?.edit()?.putInt("theme", v)?.apply()
        }

    /** Index into the auto-loop lengths: 1/2, 1, 2, 4, 8, 16 beats. */
    var autoLoop: Int
        get() = int("autoLoop", 3)
        set(v) {
            sp?.edit()?.putInt("autoLoop", v)?.apply()
        }

    val autoLoopBeats: Double get() = doubleArrayOf(0.5, 1.0, 2.0, 4.0, 8.0, 16.0)[autoLoop.coerceIn(0, 5)]

    /** Library source: "all" or a folder tree URI. */
    var libSource: String
        get() = sp?.getString("libSource", "all") ?: "all"
        set(v) {
            sp?.edit()?.putString("libSource", v)?.apply()
        }

    var folders: List<String>
        get() = (sp?.getString("folders", "") ?: "").split('\n').filter { it.isNotBlank() }
        set(v) {
            sp?.edit()?.putString("folders", v.joinToString("\n"))?.apply()
        }

    val zoomMs: Float get() = when (zoom) {
        0 -> 4000f
        2 -> 12000f
        else -> 7000f
    }
}
