package com.example.durakoutline

import kotlin.math.hypot

/** Сопровождает карты между кадрами: сглаживает рамки, убирает мерцание, помнит подписи ИИ. */
class CardTracker {
    private class Track(var pts: FloatArray) {
        var hits = 1
        var miss = 0
        var suit = ""
        var label = ""
    }

    private val tracks = ArrayList<Track>()

    fun clearLabels() {
        for (t in tracks) { t.suit = ""; t.label = "" }
    }

    /** Принимает карты, найденные в новом кадре, возвращает рамки для показа. */
    fun update(found: List<FloatArray>): List<CardBox> {
        val used = BooleanArray(found.size)
        val taken = BooleanArray(tracks.size)
        val pairs = ArrayList<Triple<Float, Int, Int>>()
        for (t in tracks.indices) for (f in found.indices) {
            val d = hypot(cx(tracks[t].pts) - cx(found[f]), cy(tracks[t].pts) - cy(found[f]))
            if (d < 0.15f) pairs.add(Triple(d, t, f))
        }
        pairs.sortBy { it.first }
        for ((_, t, f) in pairs) {
            if (taken[t] || used[f]) continue
            taken[t] = true
            used[f] = true
            val tr = tracks[t]
            val np = align(tr.pts, found[f])
            val old = tr.pts
            tr.pts = FloatArray(8) { old[it] + (np[it] - old[it]) * 0.6f }
            tr.hits++
            tr.miss = 0
        }
        for (t in tracks.indices) if (!taken[t]) tracks[t].miss++
        tracks.removeAll { it.miss > 5 }
        for (f in found.indices) if (!used[f]) tracks.add(Track(found[f]))
        return tracks.filter { it.hits >= 2 && it.miss <= 3 }.map { toBox(it) }
    }

    /** Подписывает рамки тем, что ИИ увидел на кадре. */
    fun applyAi(cards: List<CardBox>) {
        for (t in tracks) {
            val x = cx(t.pts)
            val y = cy(t.pts)
            val best = cards.minByOrNull { hypot(it.x + it.w / 2 - x, it.y + it.h / 2 - y) } ?: continue
            if (hypot(best.x + best.w / 2 - x, best.y + best.h / 2 - y) < 0.2f) {
                t.suit = best.suit
                t.label = best.label
            }
        }
    }

    private fun cx(p: FloatArray) = (p[0] + p[2] + p[4] + p[6]) / 4
    private fun cy(p: FloatArray) = (p[1] + p[3] + p[5] + p[7]) / 4

    /** Выстраивает углы нового кадра в том же порядке, что и у трека. */
    private fun align(prev: FloatArray, n: FloatArray): FloatArray {
        var best = 0
        var bd = Float.MAX_VALUE
        for (s in 0 until 4) {
            var d = 0f
            for (i in 0 until 4) {
                val j = (i + s) % 4
                val dx = prev[i * 2] - n[j * 2]
                val dy = prev[i * 2 + 1] - n[j * 2 + 1]
                d += dx * dx + dy * dy
            }
            if (d < bd) { bd = d; best = s }
        }
        return FloatArray(8) { k -> n[((k / 2 + best) % 4) * 2 + k % 2] }
    }

    private fun toBox(t: Track): CardBox {
        var x0 = 1f; var y0 = 1f; var x1 = 0f; var y1 = 0f
        for (i in 0 until 4) {
            val x = t.pts[i * 2]
            val y = t.pts[i * 2 + 1]
            if (x < x0) x0 = x
            if (x > x1) x1 = x
            if (y < y0) y0 = y
            if (y > y1) y1 = y
        }
        return CardBox(x0, y0, x1 - x0, y1 - y0, t.suit, t.label, t.pts)
    }
}
