package com.gentlemanjoel.xapp

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    private fun sp(c: Context): SharedPreferences = c.getSharedPreferences("grabtrim", Context.MODE_PRIVATE)

    // Grab seconds for the four time buttons, left to right
    fun dirSeconds(c: Context): IntArray = intArrayOf(
        sp(c).getInt("dirUp", 5), sp(c).getInt("dirRight", 15),
        sp(c).getInt("dirDown", 30), sp(c).getInt("dirLeft", 60)
    )
    fun setDirSeconds(c: Context, index: Int, v: Int) {
        val key = arrayOf("dirUp", "dirRight", "dirDown", "dirLeft")[index]
        sp(c).edit().putInt(key, v).apply()
    }

    /** Length of the handle preview loop, in milliseconds. */
    fun loopMs(c: Context) = sp(c).getInt("loopMs", 1000)
    fun setLoopMs(c: Context, v: Int) = sp(c).edit().putInt("loopMs", v).apply()
    fun editorAutoPlay(c: Context) = sp(c).getBoolean("editorAutoPlay", true)
    fun setEditorAutoPlay(c: Context, v: Boolean) = sp(c).edit().putBoolean("editorAutoPlay", v).apply()
    /** Overlay border weight: 0 off, 1 thin, 2 thick. */
    fun border(c: Context) = sp(c).getInt("border", 1)
    fun setBorder(c: Context, v: Int) = sp(c).edit().putInt("border", v).apply()
    /** Thickness of the buffer arc on the dot rim, in dp. */
    fun arcDp(c: Context) = sp(c).getInt("arcDp", 3)
    fun setArcDp(c: Context, v: Int) = sp(c).edit().putInt("arcDp", v).apply()
    fun autoShrinkSec(c: Context) = sp(c).getInt("autoShrink", 3)
    fun setAutoShrinkSec(c: Context, v: Int) = sp(c).edit().putInt("autoShrink", v).apply()
    fun autoResume(c: Context) = sp(c).getBoolean("autoResume", false)
    fun setAutoResume(c: Context, v: Boolean) = sp(c).edit().putBoolean("autoResume", v).apply()
    fun haptic(c: Context) = sp(c).getBoolean("haptic", true)
    fun setHaptic(c: Context, v: Boolean) = sp(c).edit().putBoolean("haptic", v).apply()
    fun gifWidth(c: Context) = sp(c).getInt("gifWidth", 480)
    fun setGifWidth(c: Context, v: Int) = sp(c).edit().putInt("gifWidth", v).apply()
    fun gifFps(c: Context) = sp(c).getInt("gifFps", 15)
    fun setGifFps(c: Context, v: Int) = sp(c).edit().putInt("gifFps", v).apply()

    fun getPos(c: Context, key: String, defX: Int, defY: Int): IntArray =
        intArrayOf(sp(c).getInt(key + "X", defX), sp(c).getInt(key + "Y", defY))
    fun setPos(c: Context, key: String, x: Int, y: Int) =
        sp(c).edit().putInt(key + "X", x).putInt(key + "Y", y).apply()
}
