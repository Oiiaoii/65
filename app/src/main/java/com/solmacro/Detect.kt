package com.solmacro

import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Screen detection. It reads only the live Screen Capture: Pn compares pictures (result panel seen / gone), Adapt keeps the scan
// speed in step with the phone, Pointer finds the reel bar.
object Pn {
    const val GX = 64
    const val GY = 36

    fun sig(px: IntArray, w: Int, h: Int): IntArray {
        val out = IntArray(GX * GY)
        if (w < 2 || h < 2 || px.size < w * h) return out
        for (gy in 0 until GY) {
            val y = (((gy + 0.5) * h) / GY).toInt().coerceIn(0, h - 1)
            for (gx in 0 until GX) {
                val x = (((gx + 0.5) * w) / GX).toInt().coerceIn(0, w - 1)
                val p = px[y * w + x]
                out[gy * GX + gx] = (((p shr 16) and 255) * 3 + ((p shr 8) and 255) * 6 + (p and 255)) / 10
            }
        }
        return out
    }

    // fraction of samples that changed at all (used by the anti-freeze check: a frozen screen changes nothing)
    fun motion(a: IntArray, b: IntArray): Double {
        val n = minOf(a.size, b.size)
        if (n <= 0) return 0.0
        var changed = 0
        for (i in 0 until n) if (Math.abs(a[i] - b[i]) > 6) changed++
        return changed.toDouble() / n
    }

    // fraction of samples that changed a lot; ex = box to ignore as fractions of the screen [x0, y0, x1, y1]
    fun diff(a: IntArray, b: IntArray, ex: FloatArray?): Double {
        val n = minOf(a.size, b.size)
        if (n < GX * GY) return 0.0
        var changed = 0
        var total = 0
        for (gy in 0 until GY) {
            val fy = (gy + 0.5f) / GY
            for (gx in 0 until GX) {
                val fx = (gx + 0.5f) / GX
                if (ex != null && fx >= ex[0] && fx <= ex[2] && fy >= ex[1] && fy <= ex[3]) continue
                total++
                val i = gy * GX + gx
                if (Math.abs(a[i] - b[i]) > 40) changed++
            }
        }
        return if (total == 0) 0.0 else changed.toDouble() / total
    }
}

// Adaptive frame processing (v2.0). Watches how long each scan takes compared with how fast the screen delivers
// frames and how often the bar is found, then picks the scan detail on its own:
//   - scans too slow for the frame rate  -> coarser sampling (every pixel step bigger), so no frame is ever late
//   - plenty of time left and the bar is being missed -> finer sampling for a more exact marker position
// It only changes by one step at a time and at most twice a second, so it never jumps around.
object Adapt {
    private var fullStep = 0
    private var roiStep = 0
    private var fullMs = 0.0
    private var roiMs = 0.0
    private var hit = 1.0
    private var lastChange = 0L
    private var screenW = 0

    @Synchronized
    fun reset(w: Int) {
        screenW = w
        fullStep = maxOf(2, w / 500)
        roiStep = if (w >= 1600) 2 else 1
        fullMs = 0.0
        roiMs = 0.0
        hit = 1.0
        lastChange = 0L
        info()
    }

    @Synchronized
    fun full(w: Int, on: Boolean): Int {
        if (!on) return maxOf(2, w / 500)
        if (fullStep == 0 || screenW != w) reset(w)
        return fullStep
    }

    @Synchronized
    fun roi(w: Int, on: Boolean): Int {
        if (!on) return if (w >= 1600) 2 else 1
        if (roiStep == 0 || screenW != w) reset(w)
        return roiStep
    }

    // ms = time the scan itself took, found = the bar was found, inRoi = it was the small-box scan
    @Synchronized
    fun report(ms: Long, found: Boolean, inRoi: Boolean, w: Int) {
        if (screenW != w || fullStep == 0) reset(w)
        if (inRoi) roiMs = if (roiMs == 0.0) ms.toDouble() else 0.8 * roiMs + 0.2 * ms
        else fullMs = if (fullMs == 0.0) ms.toDouble() else 0.8 * fullMs + 0.2 * ms
        hit = 0.9 * hit + 0.1 * (if (found) 1.0 else 0.0)
        val now = SystemClock.uptimeMillis()
        if (now - lastChange < 500L) return
        val fps = Dbg.capFps
        // time budget for one scan: a bit less than the gap between two frames (8 - 40 ms)
        val budget = (if (fps in 5..240) 1000.0 / fps else 33.0).coerceIn(8.0, 40.0) * 0.8
        if (inRoi) {
            if (roiMs > budget && roiStep < 3) { roiStep++; lastChange = now }
            else if (roiStep > 1 && roiMs < budget * 0.35 && hit < 0.85) { roiStep--; lastChange = now }
        } else {
            val maxStep = maxOf(4, w / 300)
            if (fullMs > budget && fullStep < maxStep) { fullStep++; lastChange = now }
            else if (fullStep > 2 && fullMs < budget * 0.4 && hit < 0.85) { fullStep--; lastChange = now }
        }
        info()
    }

    private fun info() {
        Dbg.scanInfo = "full 1/$fullStep ${fullMs.toInt()} ms, box 1/$roiStep ${roiMs.toInt()} ms"
    }
}

// ---------- teal reel bar (the current Sol's RNG fishing UI) ----------
// The bar is a dark track with a teal zone that moves, and a teal fill that grows from the left end up to the marker.
// The marker can sit at the very left end (empty fill), which the old blue-fill scan could not see. Plain Kotlin, no OpenCV.
// Output layout: [zoneArea, zoneL, zoneR, fillPx, tip, 1, boxL, boxT, boxR, boxB, 0] in screen pixels.
object Pointer {
    @Volatile var active = false

    // 0 other, 1 zone teal, 2 fill teal, 3 both (brighter), 4 dark track, 5 white
    private fun cls(p: Int): Int {
        val r = (p shr 16) and 255
        val g = (p shr 8) and 255
        val b = p and 255
        if (r > 200 && g > 200 && b > 200) return 5
        if (g >= 110 && g - r >= 70 && Math.abs(g - b) <= 34) return if (g < 158) 1 else if (g < 190) 2 else 3
        if (r < 24 && g < 46 && b < 34) return 4
        return 0
    }

    fun scan(px: IntArray, w: Int, h: Int, step: Int, ox: Int, oy: Int, screenH: Int, roi: Boolean): DoubleArray? {
        if (w < 16 || h < 6 || px.size < w * h) return null
        val cl = ByteArray(w * h)
        for (i in 0 until w * h) cl[i] = cls(px[i]).toByte()
        val minRun = ((if (roi) 0.55 else 0.22) * w).toInt()
        val gapMax = maxOf(2, w / 60)
        val runLen = IntArray(h)
        val runS = IntArray(h)
        val runE = IntArray(h)
        for (y in 0 until h) {
            var best = 0
            var bs = 0
            var be = 0
            var s = -1
            var last = -1
            var gap = 0
            val o = y * w
            for (x in 0..w) {
                val c = if (x < w) cl[o + x].toInt() else 0
                if (c in 1..5) {
                    if (c != 5) {
                        if (s < 0) s = x
                        last = x
                        gap = 0
                    }
                } else if (s >= 0) {
                    gap++
                    if (gap > gapMax || x == w) {
                        val len = last - s + 1
                        if (len > best) { best = len; bs = s; be = last }
                        s = -1
                        gap = 0
                    }
                }
            }
            runLen[y] = best
            runS[y] = bs
            runE[y] = be
        }
        // a band of rows that all have a long run, as tall as the bar (2 to 9 percent of the screen height)
        val minH = maxOf(3, (0.02 * screenH / step).toInt())
        val maxH = (0.09 * screenH / step).toInt()
        var y = 0
        var cy0 = -1
        var cy1 = -1
        var cxl = 0
        var cxr = 0
        var ccnt = -1
        while (y < h) {
            if (runLen[y] >= minRun) {
                val y0 = y
                while (y < h && (runLen[y] >= minRun || (y + 1 < h && runLen[y + 1] >= minRun))) y++
                val y1 = y - 1
                val gh = y1 - y0 + 1
                if (gh in minH..maxH) {
                    var bi = y0
                    for (i in y0..y1) if (runLen[i] > runLen[bi]) bi = i
                    val xl = runS[bi]
                    val xr = runE[bi]
                    var cnt = 0
                    for (yy in y0..y1) {
                        val o = yy * w
                        for (xx in xl..xr) {
                            val c = cl[o + xx].toInt()
                            if (c == 1 || c == 3) cnt++
                        }
                    }
                    if (cnt >= 30 && cnt > ccnt) { ccnt = cnt; cy0 = y0; cy1 = y1; cxl = xl; cxr = xr }
                }
            } else {
                y++
            }
        }
        if (ccnt < 0) return null
        val gh = cy1 - cy0 + 1
        val n = cxr - cxl + 1
        // zone / fill columns are read in two strips near the top and the bottom of the bar, away from the text in the middle
        val valid = IntArray(n)
        val nz = IntArray(n)
        val nf = IntArray(n)
        var rows = 0
        fun addRow(yy: Int) {
            if (yy < cy0 || yy > cy1) return
            rows++
            val o = yy * w + cxl
            for (i in 0 until n) {
                val c = cl[o + i].toInt()
                if (c != 5) valid[i]++
                if (c == 1 || c == 3) nz[i]++
                if (c == 2 || c == 3) nf[i]++
            }
        }
        val ta = cy0 + maxOf(1, Math.round(gh * 0.10).toInt())
        val tb = cy0 + maxOf(2, Math.round(gh * 0.28).toInt())
        val ba = cy1 - maxOf(2, Math.round(gh * 0.28).toInt())
        val bb = cy1 - maxOf(1, Math.round(gh * 0.10).toInt())
        for (yy in ta..tb) addRow(yy)
        for (yy in ba..bb) addRow(yy)
        if (rows == 0) for (yy in cy0..cy1) addRow(yy)
        if (rows == 0) return null
        val zc = BooleanArray(n)
        val fc = BooleanArray(n)
        for (i in 0 until n) {
            val enough = valid[i] * 10 >= rows * 3
            zc[i] = enough && nz[i] * 2 >= valid[i]
            fc[i] = enough && nf[i] * 2 >= valid[i]
        }
        val gz = maxOf(2, w / 150)
        var bestL = 0
        var bestS = 0
        var bestE = 0
        var s = -1
        var last = -1
        var gap = 0
        for (x in 0..n) {
            if (x < n && zc[x]) {
                if (s < 0) s = x
                last = x
                gap = 0
            } else if (s >= 0) {
                gap++
                if (gap > gz || x == n) {
                    val len = last - s + 1
                    if (len > bestL) { bestL = len; bestS = s; bestE = last }
                    s = -1
                    gap = 0
                }
            }
        }
        if (bestL < maxOf(3, (0.012 * w).toInt())) return null
        // the fill grows from the left end of the track; its right end is the marker. Empty fill = marker at the left end.
        var tip = 0
        var x0 = 0
        while (x0 < n && !fc[x0] && x0 <= 3) x0++
        if (x0 <= 3 && x0 < n && fc[x0]) {
            var e = x0
            var g2 = 0
            var k = x0
            while (k < n) {
                if (fc[k]) { e = k; g2 = 0 } else { g2++; if (g2 > gz) break }
                k++
            }
            tip = e + 1
        }
        var zoneCount = 0
        for (yy in cy0..cy1) {
            val o = yy * w
            for (xx in cxl..cxr) {
                val c = cl[o + xx].toInt()
                if (c == 1 || c == 3) zoneCount++
            }
        }
        val zl = cxl + bestS
        val zr = cxl + bestE
        val out = DoubleArray(11)
        out[0] = zoneCount.toDouble() * step * step
        out[1] = (ox + zl * step).toDouble()
        out[2] = (ox + (zr + 1) * step).toDouble()
        out[3] = maxOf(1, tip * step).toDouble()
        out[4] = (ox + (cxl + tip) * step).toDouble()
        out[5] = 1.0
        out[6] = (ox + cxl * step - 2 * step).toDouble()
        out[7] = (oy + cy0 * step - 2 * step).toDouble()
        out[8] = (ox + (cxr + 1) * step + 2 * step).toDouble()
        out[9] = (oy + (cy1 + 1) * step + 2 * step).toDouble()
        out[10] = 0.0
        return out
    }
}
