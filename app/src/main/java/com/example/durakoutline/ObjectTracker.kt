package com.example.durakoutline

import org.opencv.calib3d.Calib3d
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video
import kotlin.math.hypot

/**
 * Слежение за объектом, на который нажал палец. Всё считается на телефоне по кадрам камеры
 * (оптический поток Лукаса-Канаде), ничего никуда не отправляется.
 * Если нажали на карту, рамка дополнительно подтягивается к найденной карте, чтобы не уплывала.
 */
class ObjectTracker {
    private var poly: FloatArray? = null
    private var onCard = false
    private var lost = 0
    private var seeded = 0
    private val prev = Mat()
    private var pts = MatOfPoint2f()
    private val k5 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 5.0))

    /** Контур выбранного объекта (x0,y0,x1,y1... в долях кадра) или null. */
    val polygon: FloatArray? get() = poly
    val active: Boolean get() = poly != null

    fun clear() {
        poly = null
        lost = 0
    }

    /** Нажатие. true: объект выбран, false: его отпустили повторным нажатием. */
    fun select(nx: Float, ny: Float, gray: Mat, cards: List<FloatArray>): Boolean {
        val cur = poly
        if (cur != null && inside(cur, nx, ny)) { clear(); return false }
        val hit = cards.filter { inside(it, nx, ny) }.minByOrNull { dist(center(it), center(floatArrayOf(nx, ny))) }
        onCard = hit != null
        poly = hit?.copyOf() ?: segment(gray, nx, ny)
        lost = 0
        gray.copyTo(prev)
        seed(gray)
        return true
    }

    /** Вызывать на каждом кадре. cards: карты, найденные именно в этом кадре (может быть пусто). */
    fun update(gray: Mat, cards: List<FloatArray>) {
        val p = poly ?: return
        val w = gray.cols()
        val h = gray.rows()
        var ok = false

        val src = pts.toArray()
        if (src.size >= 4 && prev.cols() == w && prev.rows() == h) {
            val next = MatOfPoint2f()
            val st = MatOfByte()
            val err = MatOfFloat()
            Video.calcOpticalFlowPyrLK(prev, gray, pts, next, st, err, Size(21.0, 21.0), 3)
            val s = st.toArray()
            val n = next.toArray()
            val a = ArrayList<Point>()
            val b = ArrayList<Point>()
            for (i in s.indices) if (s[i].toInt() == 1) { a.add(src[i]); b.add(n[i]) }
            if (a.size >= 4) {
                val inl = Mat()
                val m = Calib3d.estimateAffinePartial2D(
                    MatOfPoint2f(*a.toTypedArray()), MatOfPoint2f(*b.toTypedArray()), inl
                )
                if (!m.empty() && m.rows() == 2 && m.cols() == 3) {
                    val d = DoubleArray(6)
                    m.get(0, 0, d)
                    val scale = hypot(d[0], d[3])
                    if (scale in 0.7..1.4) {
                        poly = FloatArray(p.size) { i ->
                            val x = p[i / 2 * 2] * w.toDouble()
                            val y = p[i / 2 * 2 + 1] * h.toDouble()
                            if (i % 2 == 0) ((d[0] * x + d[1] * y + d[2]) / w).toFloat()
                            else ((d[3] * x + d[4] * y + d[5]) / h).toFloat()
                        }
                        val iv = ByteArray(inl.rows())
                        inl.get(0, 0, iv)
                        val keep = ArrayList<Point>()
                        for (i in 0 until minOf(iv.size, b.size)) if (iv[i].toInt() != 0) keep.add(b[i])
                        pts = MatOfPoint2f(*keep.toTypedArray())
                        ok = true
                        if (keep.size < maxOf(10, seeded * 2 / 5)) seed(gray)
                    }
                }
                inl.release()
                m.release()
            }
            next.release(); st.release(); err.release()
        }

        // Подтягиваем рамку карты к найденной карте: убирает накопившийся дрейф
        val cur = poly ?: return
        if (onCard && cur.size == 8 && cards.isNotEmpty()) {
            val c = cards.minByOrNull { dist(center(it), center(cur)) }
            if (c != null) {
                val d = dist(center(c), center(cur))
                if (d < 0.07f) {
                    val al = align(cur, c)
                    poly = FloatArray(8) { cur[it] + (al[it] - cur[it]) * 0.4f }
                    ok = true
                } else if (!ok && d < 0.2f) {
                    poly = align(cur, c)
                    seed(gray)
                    ok = true
                }
            }
        }

        lost = if (ok) 0 else lost + 1
        val ctr = center(poly ?: return)
        if (lost > 20 || ctr[0] < -0.1f || ctr[0] > 1.1f || ctr[1] < -0.1f || ctr[1] > 1.1f) clear()
        gray.copyTo(prev)
    }

    /** Находит контур предмета под пальцем по цвету/яркости; если не вышло, берёт квадрат вокруг точки. */
    private fun segment(gray: Mat, nx: Float, ny: Float): FloatArray {
        val w = gray.cols()
        val h = gray.rows()
        val sx = (nx * w).toInt().coerceIn(1, w - 2)
        val sy = (ny * h).toInt().coerceIn(1, h - 2)
        val soft = Mat()
        Imgproc.GaussianBlur(gray, soft, Size(9.0, 9.0), 0.0)
        val mask = Mat.zeros(h + 2, w + 2, CvType.CV_8UC1)
        val flags = 4 or (255 shl 8) or Imgproc.FLOODFILL_MASK_ONLY or Imgproc.FLOODFILL_FIXED_RANGE
        Imgproc.floodFill(
            soft, mask, Point(sx.toDouble(), sy.toDouble()), Scalar(255.0),
            Rect(), Scalar(16.0), Scalar(16.0), flags
        )
        val region = Mat()
        mask.submat(1, h + 1, 1, w + 1).copyTo(region)
        Imgproc.morphologyEx(region, region, Imgproc.MORPH_CLOSE, k5)
        val contours = ArrayList<MatOfPoint>()
        val hier = Mat()
        Imgproc.findContours(region, contours, hier, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)

        var best: MatOfPoint? = null
        var bestArea = 0.0
        for (c in contours) {
            val a = Imgproc.contourArea(c)
            if (a > bestArea) { bestArea = a; best = c }
        }
        var out: FloatArray? = null
        val frameArea = w.toDouble() * h
        val b = best
        if (b != null && bestArea > frameArea * 0.004 && bestArea < frameArea * 0.5) {
            val hullIdx = MatOfInt()
            Imgproc.convexHull(b, hullIdx)
            val bp = b.toArray()
            val hull = MatOfPoint2f(*hullIdx.toArray().map { bp[it] }.toTypedArray())
            val approx = MatOfPoint2f()
            Imgproc.approxPolyDP(hull, approx, 0.02 * Imgproc.arcLength(hull, true), true)
            val ap = approx.toArray()
            if (ap.size >= 3) {
                out = FloatArray(ap.size * 2) { i ->
                    if (i % 2 == 0) (ap[i / 2].x / w).toFloat() else (ap[i / 2].y / h).toFloat()
                }
            }
            hullIdx.release(); hull.release(); approx.release()
        }
        for (c in contours) c.release()
        soft.release(); mask.release(); region.release(); hier.release()

        if (out != null) return out
        val rx = 0.09f
        val ry = rx * w / h
        return floatArrayOf(
            (nx - rx).coerceIn(0f, 1f), (ny - ry).coerceIn(0f, 1f),
            (nx + rx).coerceIn(0f, 1f), (ny - ry).coerceIn(0f, 1f),
            (nx + rx).coerceIn(0f, 1f), (ny + ry).coerceIn(0f, 1f),
            (nx - rx).coerceIn(0f, 1f), (ny + ry).coerceIn(0f, 1f)
        )
    }

    /** Выбирает точки для слежения внутри контура. */
    private fun seed(gray: Mat) {
        val p = poly ?: return
        val w = gray.cols()
        val h = gray.rows()
        val n = p.size / 2
        val mask = Mat.zeros(h, w, CvType.CV_8UC1)
        val poly2 = MatOfPoint(*Array(n) { Point(p[it * 2] * w.toDouble(), p[it * 2 + 1] * h.toDouble()) })
        Imgproc.fillConvexPoly(mask, poly2, Scalar(255.0))
        Imgproc.erode(mask, mask, k5)
        val corners = MatOfPoint()
        Imgproc.goodFeaturesToTrack(gray, corners, 80, 0.01, 6.0, mask)
        val list = ArrayList<Point>(corners.toArray().toList())
        if (list.size < 15) {
            var x0 = 1f; var y0 = 1f; var x1 = 0f; var y1 = 0f
            for (i in 0 until n) {
                x0 = minOf(x0, p[i * 2]); x1 = maxOf(x1, p[i * 2])
                y0 = minOf(y0, p[i * 2 + 1]); y1 = maxOf(y1, p[i * 2 + 1])
            }
            for (gy in 1..8) for (gx in 1..8) {
                val x = x0 + (x1 - x0) * gx / 9f
                val y = y0 + (y1 - y0) * gy / 9f
                if (inside(p, x, y)) list.add(Point(x * w.toDouble(), y * h.toDouble()))
            }
        }
        pts = MatOfPoint2f(*list.toTypedArray())
        seeded = list.size
        mask.release(); poly2.release(); corners.release()
    }

    private fun inside(p: FloatArray, x: Float, y: Float): Boolean {
        val n = p.size / 2
        var c = false
        var j = n - 1
        for (i in 0 until n) {
            val xi = p[i * 2]; val yi = p[i * 2 + 1]
            val xj = p[j * 2]; val yj = p[j * 2 + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) c = !c
            j = i
        }
        return c
    }

    private fun center(p: FloatArray): FloatArray {
        val n = p.size / 2
        var x = 0f
        var y = 0f
        for (i in 0 until n) { x += p[i * 2]; y += p[i * 2 + 1] }
        return floatArrayOf(x / n, y / n)
    }

    private fun dist(a: FloatArray, b: FloatArray) = hypot(a[0] - b[0], a[1] - b[1])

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
}
