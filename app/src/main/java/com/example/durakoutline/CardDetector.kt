package com.example.durakoutline

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.RotatedRect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min

/**
 * Поиск карт через OpenCV. Два независимых способа, результаты объединяются:
 *  1) границы (Canny) - находит карты любого цвета, в том числе рубашками вверх и на светлом столе;
 *  2) светлые пятна (Otsu, порог подбирается сам) - добирает карты с бледными краями.
 * Дальше берём контуры, подгоняем под повёрнутый прямоугольник и оставляем только то,
 * что по пропорциям (63x88 мм) и размеру похоже на карту.
 */
class CardDetector {
    private class Cand(val pts: FloatArray, val rect: RotatedRect, val score: Double, val longSide: Double)

    private var nv = Mat()
    private val rot = Mat()
    private val small = Mat()
    private val blur = Mat()
    private val edges = Mat()
    private val otsu = Mat()
    private val hier = Mat()
    private val k3 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
    private val k5 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 5.0))

    /** Кадр после поворота и уменьшения (серый). Годится для слежения. */
    val frame: Mat get() = small

    /** Готовит кадр камеры NV21: берёт яркость, поворачивает, уменьшает. Вызывать на каждом кадре. */
    fun prepare(data: ByteArray, fw: Int, fh: Int, rotation: Int) {
        val rows = fh * 3 / 2
        if (nv.rows() != rows || nv.cols() != fw) {
            nv.release()
            nv = Mat(rows, fw, CvType.CV_8UC1)
        }
        nv.put(0, 0, data)
        val gray = nv.submat(0, fh, 0, fw)
        Core.rotate(
            gray, rot,
            if (rotation == 270) Core.ROTATE_90_COUNTERCLOCKWISE else Core.ROTATE_90_CLOCKWISE
        )
        gray.release()
        val scale = TARGET_W / rot.cols().toDouble()
        Imgproc.resize(rot, small, Size(), scale, scale, Imgproc.INTER_AREA)
    }

    /** Ищет карты в подготовленном кадре. Углы: 8 чисел (x0,y0..x3,y3) в долях кадра 0..1. */
    fun detect(sens: Int, minPct: Int): List<FloatArray> {
        val w = small.cols()
        val h = small.rows()
        Imgproc.GaussianBlur(small, blur, Size(5.0, 5.0), 0.0)

        val cands = ArrayList<Cand>()

        Imgproc.Canny(blur, edges, sens.toDouble(), sens * 3.0)
        Imgproc.dilate(edges, edges, k3)
        collect(edges, w, h, minPct, cands)

        Imgproc.threshold(blur, otsu, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
        Imgproc.morphologyEx(otsu, otsu, Imgproc.MORPH_OPEN, k5)
        collect(otsu, w, h, minPct, cands)

        return filter(cands)
    }

    private fun collect(bin: Mat, w: Int, h: Int, minPct: Int, out: MutableList<Cand>) {
        val contours = ArrayList<MatOfPoint>()
        Imgproc.findContours(bin, contours, hier, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE)

        val minH = h * minPct / 100.0
        val minArea = 0.6 * 0.716 * minH * minH
        val maxArea = 0.5 * w * h

        for (c in contours) {
            val area = Imgproc.contourArea(c)
            if (area < minArea || area > maxArea) { c.release(); continue }

            val pts = c.toArray()
            val c2 = MatOfPoint2f(*pts)
            val rect = Imgproc.minAreaRect(c2)
            val rw = rect.size.width
            val rh = rect.size.height
            val longS = max(rw, rh)
            val shortS = min(rw, rh)
            val rectArea = rw * rh

            var ok = shortS > 2 && longS >= minH * 0.8 && longS <= h * 0.7
            var solidity = 0.0
            if (ok) {
                val ratio = shortS / longS
                ok = ratio in 0.55..0.88
            }
            if (ok) {
                val hullIdx = MatOfInt()
                Imgproc.convexHull(c, hullIdx)
                val hp = hullIdx.toArray().map { pts[it] }.toTypedArray()
                val hull2 = MatOfPoint2f(*hp)
                val hullArea = Imgproc.contourArea(hull2)
                hull2.release()
                hullIdx.release()
                solidity = if (rectArea > 0) hullArea / rectArea else 0.0
                val fill = if (hullArea > 0) area / hullArea else 0.0
                ok = solidity >= 0.86 && fill >= 0.75
            }
            if (ok) {
                out.add(Cand(corners(rect, w, h), rect, solidity, longS))
            }
            c2.release()
            c.release()
        }
    }

    /** Углы прямоугольника по кругу, начиная с левого верхнего, в долях кадра. */
    private fun corners(rect: RotatedRect, w: Int, h: Int): FloatArray {
        val p = Array(4) { Point() }
        rect.points(p)
        val cx = p.sumOf { it.x } / 4
        val cy = p.sumOf { it.y } / 4
        val sorted = p.sortedBy { atan2(it.y - cy, it.x - cx) }
        var start = 0
        var best = Double.MAX_VALUE
        for (i in 0 until 4) {
            val s = sorted[i].x + sorted[i].y
            if (s < best) { best = s; start = i }
        }
        val out = FloatArray(8)
        for (i in 0 until 4) {
            val q = sorted[(start + i) % 4]
            out[i * 2] = (q.x / w).toFloat().coerceIn(0f, 1f)
            out[i * 2 + 1] = (q.y / h).toFloat().coerceIn(0f, 1f)
        }
        return out
    }

    private fun filter(all: List<Cand>): List<FloatArray> {
        // 1) убираем дубликаты (одна карта найдена обоими способами или внешним и внутренним контуром)
        val sorted = all.sortedByDescending { it.score }
        val kept = ArrayList<Cand>()
        for (c in sorted) {
            if (kept.none { iou(it.rect, c.rect) > 0.5 }) kept.add(c)
        }
        // 2) убираем «обёртки»: большой прямоугольник, внутри которого уже лежат две и больше карт
        val noWrap = kept.filter { c ->
            kept.count { o ->
                o !== c && o.rect.size.area() < c.rect.size.area() * 0.7 &&
                    inter(c.rect, o.rect) / o.rect.size.area() > 0.8
            } < 2
        }
        // 3) все карты в кадре примерно одного размера: выбросы по размеру отсекаем
        val result = if (noWrap.size >= 3) {
            val med = noWrap.map { it.longSide }.sorted()[noWrap.size / 2]
            noWrap.filter { it.longSide in med * 0.6..med * 1.6 }
        } else noWrap
        return result.map { it.pts }
    }

    private fun inter(a: RotatedRect, b: RotatedRect): Double {
        val m = Mat()
        val t = Imgproc.rotatedRectangleIntersection(a, b, m)
        val area = if (t == Imgproc.INTERSECT_NONE || m.rows() < 3) 0.0 else Imgproc.contourArea(m)
        m.release()
        return area
    }

    private fun iou(a: RotatedRect, b: RotatedRect): Double {
        val i = inter(a, b)
        val u = a.size.area() + b.size.area() - i
        return if (u > 0) i / u else 0.0
    }

    companion object {
        private const val TARGET_W = 480.0
    }
}
