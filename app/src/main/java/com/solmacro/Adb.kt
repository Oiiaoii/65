package com.solmacro

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

// Wireless Debugging link (required). The phone talks to its own adb daemon, the way a PC does.
// Only the 6 digit pairing code is typed: the pairing and connect ports are found by the phone itself (mDNS).
object Adb {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val tapIo = Executors.newFixedThreadPool(3)
    private val pending = AtomicInteger(0)
    private var lastTry = 0L

    @Volatile var note = "Not connected"
    @Volatile var busy = false

    fun isUp(): Boolean = AdbLib.isUp()

    // runs job on a worker thread; done(ok, message) comes back on the main thread
    private fun work(label: String, job: () -> String, done: (Boolean, String) -> Unit, tries: Int = 12) {
        // a connect that is still running finishes first, then this job runs (it used to fail with "Still working")
        if (busy) {
            if (tries > 0) main.postDelayed({ work(label, job, done, tries - 1) }, 700L) else done(false, "Still working, try again in a moment")
            return
        }
        busy = true
        io.execute {
            var ok = false
            var msg: String
            try {
                msg = job()
                ok = true
            } catch (e: Throwable) {
                msg = e.message ?: e.javaClass.simpleName
            }
            busy = false
            note = if (ok) msg else "$label failed: $msg"
            Dbg.add("Wireless debugging: $note")
            main.post { done(ok, note) }
        }
    }

    // looks for the phone's own adb service on Wi-Fi and returns its port (127.0.0.1 is used as the address)
    private fun findPort(c: Context, type: String, what: String): Int {
        val nsd = c.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
        val latch = CountDownLatch(1)
        val resolving = AtomicBoolean(false)
        var found = 0
        val disc = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) { latch.countDown() }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceLost(s: NsdServiceInfo) {}
            override fun onServiceFound(s: NsdServiceInfo) {
                if (!resolving.compareAndSet(false, true)) return
                nsd.resolveService(s, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo, e: Int) { resolving.set(false) }
                    override fun onServiceResolved(i: NsdServiceInfo) {
                        if (i.port > 0) {
                            found = i.port
                            latch.countDown()
                        }
                        resolving.set(false)
                    }
                })
            }
        }
        try {
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, disc)
            latch.await(15, TimeUnit.SECONDS)
        } finally {
            try { nsd.stopServiceDiscovery(disc) } catch (e: Throwable) { }
        }
        if (found <= 0) throw IllegalStateException(what)
        return found
    }

    private const val HOST = "127.0.0.1"

    private fun connectNow(c: Context) {
        val port = findPort(c, "_adb-tls-connect._tcp.", "Wireless debugging is off or Wi-Fi is not connected")
        if (!AdbLib.connect(c, HOST, port)) throw IllegalStateException("Could not connect. Pair first with the code")
    }

    // pair with only the 6 digit code from Wireless debugging > Pair device with pairing code (keep that box open),
    // then connect right away
    fun pair(c: Context, code: String, done: (Boolean, String) -> Unit) {
        val d0 = done
        val done: (Boolean, String) -> Unit = { ok, msg -> Notif.adb(c, ok, msg); d0(ok, msg) }
        work("Pairing", {
            val port = findPort(c, "_adb-tls-pairing._tcp.", "Open Pair device with pairing code first, then tap Pair")
            if (!AdbLib.pair(c, HOST, port, code)) throw IllegalStateException("The phone did not accept the code")
            Cfg.put(c, "adb_paired", 1)
            Thread.sleep(1500)
            connectNow(c)
            "Paired and connected"
        }, done)
    }

    // connect again later (no code needed once paired)
    fun connect(c: Context, done: (Boolean, String) -> Unit) {
        val d0 = done
        val done: (Boolean, String) -> Unit = { ok, msg -> if (ok) Notif.adb(c, true, msg); d0(ok, msg) }
        work("Connecting", {
            if (AdbLib.isUp()) "Connected" else { connectNow(c); "Connected" }
        }, done)
    }

    // quiet retry: used by the Control page and before Start. Throttled, does nothing if never paired.
    fun ensure(c: Context) {
        if (AdbLib.isUp() || busy || Cfg.get(c, "adb_paired") != 1) return
        val now = SystemClock.uptimeMillis()
        if (now - lastTry < 10000L) return
        lastTry = now
        connect(c) { _, _ -> }
    }

    fun disconnect(done: (Boolean, String) -> Unit) {
        work("Disconnect", {
            AdbLib.down()
            "Not connected"
        }, done)
    }

    // one shell command. If the link went stale (Wi-Fi change, phone slept) it connects again once and retries.
    private fun shell(c: Context, cmd: String): String {
        try {
            return AdbLib.run(c, cmd)
        } catch (e: Throwable) {
            try {
                AdbLib.down()
                connectNow(c)
            } catch (e2: Throwable) {
                throw IllegalStateException("Wireless debugging link lost: " + (e2.message ?: e.message ?: "unknown"))
            }
            return AdbLib.run(c, cmd)
        }
    }

    // PC mode: desktop style window flags through the adb shell (some phones need a restart for them to apply).
    // Connects by itself when needed, reports the real error, and reads the setting back to be sure it was kept.
    fun pcMode(c: Context, on: Boolean, done: (Boolean, String) -> Unit) {
        work("PC mode", {
            if (!AdbLib.isUp()) {
                if (Cfg.get(c, "adb_paired") != 1) throw IllegalStateException("Pair Wireless debugging first (PC mode page, 6 digit code)")
                connectNow(c)
            }
            val v = if (on) "1" else "0"
            val bad = ArrayList<String>()
            for (k in listOf("enable_freeform_support", "force_resizable_activities", "force_desktop_mode_on_external_displays")) {
                val out = shell(c, "settings put global $k $v").trim()
                if (out.contains("Exception", true) || out.contains("denied", true) || out.contains("Error", true) || out.contains("not found", true))
                    bad.add(k + ": " + out.lineSequence().first().take(90))
            }
            val got = shell(c, "settings get global enable_freeform_support").trim()
            if (got != v) throw IllegalStateException(if (bad.isNotEmpty()) bad.first() else "Android did not keep the setting (it says '$got')")
            Cfg.put(c, "pcmode", if (on) 1 else 0)
            if (on) "PC mode on (restart the phone if the windows do not change)" else "PC mode off"
        }, done)
    }

    // one tap through the adb shell. Returns false when it is not connected (the caller then uses the normal tap).
    fun tap(c: Context, x: Int, y: Int, hold: Long): Boolean {
        if (!AdbLib.isUp()) return false
        // PC style reeling: a tap on the reel point becomes a key press when a reel key is set
        val rk = Cfg.gets(c, "key_reel").trim()
        val keysOnly = Cfg.get(c, "keysonly") == 1
        if (rk.isNotEmpty() && (keysOnly || Cfg.get(c, "kbfish") == 1) && x == Cfg.get(c, "reel_x") && y == Cfg.get(c, "reel_y")) {
            if (key(c, rk, hold)) return true
        }
        // keys only: nothing ever touches the screen, only keyboard keys leave the app
        if (keysOnly) {
            Dbg.add("Screen tap blocked (keys only mode)")
            return true
        }
        if (pending.get() >= 4) return true      // never build a queue: a late tap is worse than a missed one
        pending.incrementAndGet()
        // PC mode: the click comes from a mouse, like on a PC (Settings: "Click like a PC mouse")
        val src = if (Cfg.get(c, "mouseclick") == 1) "mouse " else ""
        val cmd = if (hold > 40L) "input ${src}swipe $x $y $x $y $hold" else "input ${src}tap $x $y"
        tapIo.execute {
            try {
                AdbLib.run(c, cmd)
            } catch (e: Throwable) {
                Dbg.add("Wireless tap failed: " + e.message)
            }
            pending.decrementAndGet()
        }
        return true
    }

    // one swipe / hold through the adb shell (movement joystick, camera). Returns false when not connected.
    fun swipe(c: Context, x1: Int, y1: Int, x2: Int, y2: Int, ms: Long): Boolean {
        if (!AdbLib.isUp()) return false
        if (Cfg.get(c, "keysonly") == 1) return true      // keys only: no swipes, movement and camera use keyboard keys
        val cmd = "input swipe $x1 $y1 $x2 $y2 ${maxOf(ms, 1L)}"
        tapIo.execute {
            try {
                AdbLib.run(c, cmd)
            } catch (e: Throwable) {
                Dbg.add("Wireless swipe failed: " + e.message)
            }
        }
        return true
    }

    // ---------- simulated keyboard (Roblox sees a PC keyboard) ----------
    private val keyMap = mapOf(
        "space" to "KEYCODE_SPACE", "enter" to "KEYCODE_ENTER", "tab" to "KEYCODE_TAB", "esc" to "KEYCODE_ESCAPE",
        "escape" to "KEYCODE_ESCAPE", "shift" to "KEYCODE_SHIFT_LEFT", "ctrl" to "KEYCODE_CTRL_LEFT", "alt" to "KEYCODE_ALT_LEFT",
        "up" to "KEYCODE_DPAD_UP", "down" to "KEYCODE_DPAD_DOWN", "left" to "KEYCODE_DPAD_LEFT", "right" to "KEYCODE_DPAD_RIGHT",
        "backspace" to "KEYCODE_DEL", "/" to "KEYCODE_SLASH", "slash" to "KEYCODE_SLASH", "." to "KEYCODE_PERIOD", "," to "KEYCODE_COMMA",
        "lshift" to "KEYCODE_SHIFT_LEFT", "rshift" to "KEYCODE_SHIFT_RIGHT", "lctrl" to "KEYCODE_CTRL_LEFT", "rctrl" to "KEYCODE_CTRL_RIGHT",
        "lalt" to "KEYCODE_ALT_LEFT", "ralt" to "KEYCODE_ALT_RIGHT", "capslock" to "KEYCODE_CAPS_LOCK", "delete" to "KEYCODE_FORWARD_DEL",
        "home" to "KEYCODE_MOVE_HOME", "end" to "KEYCODE_MOVE_END", "pageup" to "KEYCODE_PAGE_UP", "pagedown" to "KEYCODE_PAGE_DOWN",
        "-" to "KEYCODE_MINUS", "=" to "KEYCODE_EQUALS", ";" to "KEYCODE_SEMICOLON", "'" to "KEYCODE_APOSTROPHE",
        "[" to "KEYCODE_LEFT_BRACKET", "]" to "KEYCODE_RIGHT_BRACKET", "\\" to "KEYCODE_BACKSLASH", "`" to "KEYCODE_GRAVE")
    @Volatile private var durOk = true

    // "w", "space", "shift", "f5", "up" ... -> Android key code name, or null when unknown
    fun keyCode(name: String): String? {
        val n = name.trim().lowercase()
        if (n.isEmpty()) return null
        val m = keyMap[n]
        if (m != null) return m
        if (n.length == 1 && n[0].code < 128 && n[0].isLetterOrDigit()) return "KEYCODE_" + n.uppercase()
        if (n.startsWith("keycode_")) return n.uppercase()
        if (n.length in 2..3 && n[0] == 'f' && n.substring(1).all { it.isDigit() }) return "KEYCODE_" + n.uppercase()
        return null
    }

    // press a key, or hold it for ms. Returns false when the key is unknown or Wireless debugging is not connected.
    fun key(c: Context, name: String, ms: Long): Boolean {
        val code = keyCode(name) ?: return false
        if (!AdbLib.isUp()) return false
        tapIo.execute {
            try {
                if (ms < 120L) AdbLib.run(c, "input keyboard keyevent $code") else holdKey(c, code, ms)
            } catch (e: Throwable) {
                Dbg.add("Key $name failed: " + e.message)
            }
        }
        return true
    }

    private fun holdKey(c: Context, code: String, ms: Long) {
        if (durOk) {
            val out = AdbLib.run(c, "input keyboard keyevent --duration $ms $code")
            val bad = out.contains("Unknown", true) || out.contains("Usage", true) || out.contains("Error", true) || out.contains("Exception", true)
            if (!bad) return
            durOk = false
            Dbg.add("This Android has no key hold time, repeating the key instead")
        }
        val n = maxOf(1L, ms / 90L)
        AdbLib.run(c, "i=0; while [ \$i -lt $n ]; do input keyboard keyevent $code; i=\$((i+1)); done")
    }

    // type text like a keyboard (letters, digits and . , / : _ - @ and spaces)
    fun type(c: Context, text: String): Boolean {
        if (!AdbLib.isUp()) return false
        val safe = text.filter { it.isLetterOrDigit() || it == ' ' || it in "./:_-@," }.replace(" ", "%s")
        if (safe.isEmpty()) return false
        tapIo.execute {
            try {
                AdbLib.run(c, "input keyboard text $safe")
            } catch (e: Throwable) {
                Dbg.add("Typing failed: " + e.message)
            }
        }
        return true
    }
}
