package com.solmacro

import android.content.Context
import android.net.Uri
import org.json.JSONObject

// Export / import of all macro settings (points, keys, timings, switches) as one small text file.
// Sign-in, Wireless debugging pairing and ban data are never exported or imported.
object ConfigIO {
    private fun skip(k: String) = k.startsWith("auth") || k.startsWith("ban") || k.startsWith("adb") || k.startsWith("bl_") ||
        k == "last_user" || k == "cfgver" || k.startsWith("blacklist")

    fun export(c: Context, uri: Uri): Boolean = try {
        val o = JSONObject()
        o.put("luminfish_config", 1)
        for ((k, v) in Cfg.all(c)) if (!skip(k) && (v is Int || v is String)) o.put(k, v)
        c.contentResolver.openOutputStream(uri, "wt")?.use { it.write(o.toString(1).toByteArray()) } ?: throw Exception("cannot write")
        true
    } catch (e: Throwable) {
        Dbg.add("Settings not exported: " + e.message)
        false
    }

    // returns how many settings were loaded, or -1 when the file is not a LuminFish settings file
    fun load(c: Context, uri: Uri): Int = try {
        val txt = c.contentResolver.openInputStream(uri)?.use { String(it.readBytes()) } ?: throw Exception("cannot read")
        val o = JSONObject(txt)
        if (!o.has("luminfish_config")) -1
        else {
            val m = HashMap<String, Any?>()
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k == "luminfish_config" || skip(k)) continue
                val v = o.get(k)
                if (v is Int || v is String) m[k] = v
            }
            Cfg.restore(c, m)
            m.size
        }
    } catch (e: Throwable) {
        Dbg.add("Settings not imported: " + e.message)
        -1
    }
}
