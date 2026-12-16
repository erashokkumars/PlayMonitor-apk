package com.example.playmonitor

import android.content.Context
import java.security.MessageDigest

object Cfg {
    private fun p(c: Context) = c.getSharedPreferences("cfg", Context.MODE_PRIVATE)
    private fun hash(s: String) =
        MessageDigest.getInstance("SHA-256").digest(("pm:$s").toByteArray()).joinToString("") { "%02x".format(it) }

    fun enabled(c: Context) = p(c).getBoolean("enabled", false)
    fun setEnabled(c: Context, v: Boolean) = p(c).edit().putBoolean("enabled", v).apply()

    fun games(c: Context): Set<String> = p(c).getStringSet("games", emptySet())!!.toSet()
    fun setGames(c: Context, s: Set<String>) = p(c).edit().putStringSet("games", s).apply()

    fun hasPin(c: Context) = p(c).getString("pin", null) != null
    fun setPin(c: Context, pin: String) = p(c).edit().putString("pin", hash(pin)).apply()
    fun checkPin(c: Context, pin: String) = p(c).getString("pin", null) == hash(pin)

    fun interval(c: Context) = p(c).getInt("interval", 45)          // seconds between photos
    fun setInterval(c: Context, v: Int) = p(c).edit().putInt("interval", v).apply()
    fun retention(c: Context) = p(c).getInt("retention", 7)         // days to keep photos (default 7)
    fun setRetention(c: Context, v: Int) = p(c).edit().putInt("retention", v).apply()
}
