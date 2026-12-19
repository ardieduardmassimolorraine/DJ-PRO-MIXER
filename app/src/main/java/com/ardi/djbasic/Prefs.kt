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

    val zoomMs: Float get() = when (zoom) {
        0 -> 4000f
        2 -> 12000f
        else -> 7000f
    }
}
