package com.manga.fox

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * @N5CR4 — Pixel-derived speech-balloon geometry.
 *
 * A candidate is accepted only when a bright interior component can be found around
 * the OCR text, is enclosed by darker artwork/ink, and has a plausible compact shape.
 * The resulting path follows the measured left/right contour for every scanline;
 * it never substitutes a guessed oval or a synthetic spiky polygon.
 *
 * Failure is intentionally represented by null. Callers must keep the source region
 * untouched rather than painting outside an uncertain speech balloon.
 */
internal object MangaFoxBubbleMask {
    data class Mask internal constructor(
        val bounds: Rect,
        val contentBounds: Rect,
        val path: Path,
        private val maskPixels: BooleanArray,
        private val sampleWidth: Int,
        private val sampleHeight: Int,
        private val scaleX: Float,
        private val scaleY: Float,
        private val textBounds: Rect
    ) {
        fun contains(globalX: Int, globalY: Int): Boolean {
            if (!bounds.contains(globalX, globalY)) return false
            // The interior flood-fill describes balloon background, not ink. Always
            // admit the OCR glyph rectangle (plus antialias fringe), otherwise the
            // renderer protects the very dark pixels it is supposed to erase.
            if (globalX in (textBounds.left - 3)..(textBounds.right + 3) &&
                globalY in (textBounds.top - 3)..(textBounds.bottom + 3)) return true
            val sx = ((globalX - bounds.left) * scaleX).toInt().coerceIn(0, sampleWidth - 1)
            val sy = ((globalY - bounds.top) * scaleY).toInt().coerceIn(0, sampleHeight - 1)
            return maskPixels[sy * sampleWidth + sx]
        }
    }

    fun create(source: Bitmap, requestedBounds: Rect, textBounds: Rect): Mask? {
        if (source.isRecycled || source.width < 4 || source.height < 4) return null
        val bounds = Rect(requestedBounds).apply {
            left = left.coerceIn(0, source.width - 1)
            top = top.coerceIn(0, source.height - 1)
            right = right.coerceIn(left + 1, source.width)
            bottom = bottom.coerceIn(top + 1, source.height)
        }
        if (bounds.width() < 24 || bounds.height() < 20) return null

        // Keep memory bounded for long vertical chapters and 4K screenshots.
        val area = bounds.width().toLong() * bounds.height().toLong()
        val scale = min(1f, min(1200f / max(bounds.width(), bounds.height()).toFloat(),
            kotlin.math.sqrt(720_000f / area.toFloat()))).coerceAtLeast(0.06f)
        val sw = (bounds.width() * scale).roundToInt().coerceAtLeast(1)
        val sh = (bounds.height() * scale).roundToInt().coerceAtLeast(1)
        val crop = runCatching {
            Bitmap.createBitmap(source, bounds.left, bounds.top, bounds.width(), bounds.height())
        }.getOrNull() ?: return null
        val sample = try {
            if (sw == crop.width && sh == crop.height) crop else Bitmap.createScaledBitmap(crop, sw, sh, true)
        } catch (_: Throwable) {
            if (!crop.isRecycled) crop.recycle()
            return null
        }
        try {
            val total = sw * sh
            if (total <= 0 || total > 800_000) return null
            val colors = IntArray(total)
            sample.getPixels(colors, 0, sw, 0, 0, sw, sh)

            fun interior(c: Int): Boolean {
                val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
                val lum = (r * 30 + g * 59 + b * 11) / 100
                val chroma = max(r, max(g, b)) - min(r, min(g, b))
                // White/gray balloons and very pale colored interiors; saturated panel art is excluded.
                return lum >= 188 && (chroma <= 102 || lum >= 232)
            }

            val targetX = ((textBounds.centerX() - bounds.left) * sw.toFloat() / bounds.width())
                .roundToInt().coerceIn(0, sw - 1)
            val targetY = ((textBounds.centerY() - bounds.top) * sh.toFloat() / bounds.height())
                .roundToInt().coerceIn(0, sh - 1)
            val maxRadius = max(8f, min(sw, sh) * 0.42f).toInt()
            var seed = -1
            var bestDistance = Int.MAX_VALUE
            val searchLeft = (targetX - maxRadius).coerceAtLeast(1)
            val searchRight = (targetX + maxRadius).coerceAtMost(sw - 2)
            val searchTop = (targetY - maxRadius).coerceAtLeast(1)
            val searchBottom = (targetY + maxRadius).coerceAtMost(sh - 2)
            for (y in searchTop..searchBottom) {
                for (x in searchLeft..searchRight) {
                    val idx = y * sw + x
                    if (!interior(colors[idx])) continue
                    val dx = x - targetX; val dy = y - targetY
                    val d = dx * dx + dy * dy
                    if (d < bestDistance) { bestDistance = d; seed = idx }
                }
            }
            if (seed < 0) return null

            val seen = BooleanArray(total)
            val insideMask = BooleanArray(total)
            val queue = IntArray(total)
            var head = 0; var tail = 0
            queue[tail++] = seed
            seen[seed] = true
            insideMask[seed] = true
            var minX = sw; var minY = sh; var maxX = -1; var maxY = -1
            var borderHits = 0
            while (head < tail) {
                val idx = queue[head++]
                val x = idx % sw; val y = idx / sw
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                if (x <= 1 || x >= sw - 2 || y <= 1 || y >= sh - 2) borderHits++
                val left = if (x > 0) idx - 1 else -1
                val right = if (x < sw - 1) idx + 1 else -1
                val up = if (y > 0) idx - sw else -1
                val down = if (y < sh - 1) idx + sw else -1
                if (left >= 0 && !seen[left]) { seen[left] = true; if (interior(colors[left])) { insideMask[left] = true; queue[tail++] = left } }
                if (right >= 0 && !seen[right]) { seen[right] = true; if (interior(colors[right])) { insideMask[right] = true; queue[tail++] = right } }
                if (up >= 0 && !seen[up]) { seen[up] = true; if (interior(colors[up])) { insideMask[up] = true; queue[tail++] = up } }
                if (down >= 0 && !seen[down]) { seen[down] = true; if (interior(colors[down])) { insideMask[down] = true; queue[tail++] = down } }
            }
            val componentW = maxX - minX + 1
            val componentH = maxY - minY + 1
            if (componentW < 18 || componentH < 14 || tail < 90) return null
            val bboxArea = componentW.toLong() * componentH.toLong()
            val occupancy = tail.toFloat() / bboxArea.coerceAtLeast(1L).toFloat()
            val borderRatio = borderHits.toFloat() / tail.coerceAtLeast(1).toFloat()
            // A face that leaks into the page margin or becomes a solid rectangular region is untrusted.
            if (occupancy !in 0.24f..0.965f || borderRatio > 0.035f) return null

            val rowLeft = IntArray(sh) { -1 }
            val rowRight = IntArray(sh) { -1 }
            for (i in 0 until tail) {
                val idx = queue[i]
                val x = idx % sw; val y = idx / sw
                if (rowLeft[y] < 0 || x < rowLeft[y]) rowLeft[y] = x
                if (rowRight[y] < 0 || x > rowRight[y]) rowRight[y] = x
            }
            // Fill small absent rows caused by lettering holes, but reject large disconnected vertical gaps.
            var validRows = 0
            for (y in minY..maxY) if (rowLeft[y] >= 0) validRows++
            if (validRows < componentH * 0.72f) return null
            for (y in minY..maxY) {
                if (rowLeft[y] >= 0) continue
                var above = y - 1
                while (above >= minY && rowLeft[above] < 0) above--
                var below = y + 1
                while (below <= maxY && rowLeft[below] < 0) below++
                if (above >= minY && below <= maxY) {
                    rowLeft[y] = (rowLeft[above] + rowLeft[below]) / 2
                    rowRight[y] = (rowRight[above] + rowRight[below]) / 2
                } else return null
            }

            val originalScaleX = bounds.width().toFloat() / sw
            val originalScaleY = bounds.height().toFloat() / sh
            val path = Path()
            val leftPoints = ArrayList<Pair<Float, Float>>()
            val rightPoints = ArrayList<Pair<Float, Float>>()
            for (y in minY..maxY step max(1, componentH / 320)) {
                val lx = (bounds.left + rowLeft[y] * originalScaleX + 1.5f).coerceAtLeast(bounds.left.toFloat())
                val rx = (bounds.left + (rowRight[y] + 1) * originalScaleX - 1.5f).coerceAtMost(bounds.right.toFloat())
                val py = bounds.top + (y + 0.5f) * originalScaleY
                if (rx - lx >= 4f) {
                    leftPoints.add(lx to py)
                    rightPoints.add(rx to py)
                }
            }
            if (leftPoints.size < 8 || rightPoints.size < 8) return null
            path.moveTo(leftPoints.first().first, leftPoints.first().second)
            leftPoints.drop(1).forEach { path.lineTo(it.first, it.second) }
            rightPoints.asReversed().forEach { path.lineTo(it.first, it.second) }
            path.close()

            // Derive a conservative text-safe rectangle from the intersection of the middle 58% of scanlines.
            val bandTop = (minY + componentH * 0.21f).roundToInt().coerceIn(minY, maxY)
            val bandBottom = (maxY - componentH * 0.21f).roundToInt().coerceIn(bandTop + 1, maxY)
            var safeLeft = minX
            var safeRight = maxX
            for (y in bandTop..bandBottom) {
                safeLeft = max(safeLeft, rowLeft[y])
                safeRight = min(safeRight, rowRight[y])
            }
            val insetX = max(3, (safeRight - safeLeft) / 24)
            val insetY = max(3, (bandBottom - bandTop) / 22)
            safeLeft += insetX
            safeRight -= insetX
            val content = Rect(
                (bounds.left + safeLeft * originalScaleX).roundToInt(),
                (bounds.top + bandTop * originalScaleY).roundToInt() + insetY,
                (bounds.left + (safeRight + 1) * originalScaleX).roundToInt(),
                (bounds.top + (bandBottom + 1) * originalScaleY).roundToInt() - insetY
            )
            if (content.width() < 22 || content.height() < 18) return null

            return Mask(
                bounds = bounds,
                contentBounds = content,
                path = path,
                maskPixels = insideMask,
                sampleWidth = sw,
                sampleHeight = sh,
                scaleX = sw.toFloat() / bounds.width(),
                scaleY = sh.toFloat() / bounds.height(),
                textBounds = Rect(textBounds).apply { intersect(bounds) }
            )
        } finally {
            if (sample !== crop && !sample.isRecycled) sample.recycle()
            if (!crop.isRecycled) crop.recycle()
        }
    }
}
