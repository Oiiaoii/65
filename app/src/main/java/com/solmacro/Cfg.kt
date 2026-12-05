package com.solmacro

import android.content.Context

object Cfg {
    const val ROBLOX = "com.roblox.client"
    val keys = listOf("cast", "reel", "inv", "sellall", "confirm", "joy", "cam", "shift", "dismiss")
    val label = mapOf(
        "cast" to "Cast button", "reel" to "Reel area", "inv" to "Inventory button",
        "sellall" to "Sell all button", "confirm" to "Confirm button",
        "joy" to "Movement joystick center", "cam" to "Camera swipe start", "shift" to "Shift Lock button",
        "dismiss" to "Close (X) button on the caught or failed panel"
    )
    val extra = listOf("p1", "p2", "p3", "p4", "p5", "p6")
    val label2: Map<String, String> = emptyMap<String, String>() + extra.associateWith { "extra point " + it.uppercase() + " (use it in scripts as: tap " + it + ")" }
    private val def = mapOf(
        "cast" to 900, "wait" to 4000, "taps" to 12, "gap" to 120, "mdelay" to 700,
        "every" to 10, "sell" to 1,
        "kbmove" to 1, "mouseclick" to 1, "azerty" to 0, "rejoinevery" to 0, "app_bg_custom" to 0, "app_bg_dim" to 60, "hz" to 120, "kbfish" to 1, "tealui" to 1,
        "cast_x" to 2000, "cast_y" to 820, "reel_x" to 1170, "reel_y" to 330,
        "inv_x" to 120, "inv_y" to 500, "sellall_x" to 1100, "sellall_y" to 760,
        "confirm_x" to 1250, "confirm_y" to 660,
        "joy_x" to 250, "joy_y" to 800, "cam_x" to 1700, "cam_y" to 500, "shift_x" to 2150, "shift_y" to 250, "joyr" to 130,
        "icon_custom" to 0, "full" to 1, "castdelay" to 150, "postcatch" to 600, "gonems" to 500, "adapt" to 1, "detect" to 1, "afk" to 1, "afkmin" to 10, "shoton" to 0, "shotmin" to 30, "bio" to 0, "biosec" to 1, "t1min" to 30, "t2min" to 30, "t3min" to 30, "whon" to 1, "whevery" to 10, "maxcatch" to 0, "color2" to -14581335, "dismiss_x" to 1500, "dismiss_y" to 110, "tapms" to 70, "axis" to 0, "holddir" to 1, "deadband" to 15, "holdms" to 220, "tol" to 28, "minpx" to 150, "maxwait" to 30, "color" to -15039198,
        "r1_x" to 900, "r1_y" to 300, "r2_x" to 1500, "r2_y" to 500,
        "dismisswait" to 900, "resultms" to 500, "learn" to 1,
        "rejoin" to 0, "rejoinsec" to 45, "watch" to 0, "watchsec" to 4, "pingrare" to 1, "pingwatch" to 1,
        // new in 1.4: AI autopilot (learns the aim, recovers when stuck), tap press length, seconds without progress
        "ai" to 0, "ai_bias" to 0, "taphold" to 35, "stuck" to 120, "menu_open" to 1,
        // AI memory: kp x10, timing trim ms, wait factor %, lowest safe wait factor %, gain and drain as 1/10000 of screen width
        "ai_kp" to 80, "ai_trim" to 0, "ai_cycle" to 100, "ai_cyfloor" to 50, "ai_gain" to 248, "ai_drain" to 919,
        "statuson" to 0, "statusmin" to 30,
        // v1.9: smart timing, click recovery, anti-freeze, catch verification, auto-sell options
        "smart" to 1, "recover" to 1, "freeze" to 1, "freezesec" to 30, "verify" to 1,
        "sellmode" to 0, "sellmin" to 10, "sellconf" to 1,
        // v2.3: find Fish / Exit / X buttons on the screen, any zone colour, small circles where taps land
        // v2.0: adaptive scan speed, panel size (0 small, 1 normal, 2 big), custom panel background and how dark it is
        "autojoin" to 1, "adbtap" to 1, "pcmode" to 0, "keysonly" to 1, "anim" to 1, "edgetap" to 1,
        "adaptfps" to 1, "tapeng" to 1, "tap_lat" to 0, "tapmode" to 1, "tapprec" to 1, "psize" to 1, "bg_custom" to 0, "bg_dim" to 45
    )

    // v2.3: one-time clean-up. The AI autopilot is off (taps and timing come from the screen detection only) and what it
    // learned before, including a drifted tap strength, is forgotten.
    fun migrate(c: Context) {
        if (get(c, "cfgver") >= 23) return
        put(c, "cfgver", 23)
    }

    private fun sp(c: Context) = c.getSharedPreferences("macro", Context.MODE_PRIVATE)
    fun get(c: Context, k: String): Int = sp(c).getInt(k, def[k] ?: 0)
    fun gets(c: Context, k: String): String = sp(c).getString(k, "") ?: ""
    fun all(c: Context): Map<String, *> = sp(c).all
    fun restore(c: Context, m: Map<String, Any?>) {
        val e = sp(c).edit()
        for ((k, v) in m) when (v) { is Int -> e.putInt(k, v); is String -> e.putString(k, v) }
        e.apply()
    }
    fun puts(c: Context, k: String, v: String) = sp(c).edit().putString(k, v).apply()
    fun put(c: Context, k: String, v: Int) = sp(c).edit().putInt(k, v).apply()
}
