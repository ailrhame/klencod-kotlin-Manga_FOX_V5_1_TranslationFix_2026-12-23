package com.manga.fox

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import kotlin.math.min

/** @N5CR4 — Original vector artwork for the V5 Manga FOX home/workbench identity. */
internal class MangaFoxHeroArtView(context: Context) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = min(width, height).toFloat().coerceAtLeast(1f)
        val cx = width * 0.50f
        val cy = height * 0.51f
        val r = s * 0.37f

        fill.shader = RadialGradient(cx, cy, r * 1.55f,
            intArrayOf(Color.argb(140, 172, 91, 255), Color.argb(34, 130, 74, 208), Color.TRANSPARENT),
            floatArrayOf(0f, 0.68f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, r * 1.55f, fill)
        fill.shader = null

        stroke.color = Color.argb(105, 208, 174, 255)
        stroke.strokeWidth = s * 0.012f
        canvas.drawCircle(cx, cy, r * 1.17f, stroke)
        stroke.color = Color.argb(180, 255, 190, 92)
        stroke.strokeWidth = s * 0.018f
        canvas.drawArc(cx - r * 1.34f, cy - r * 1.34f, cx + r * 1.34f, cy + r * 1.34f,
            205f, 108f, false, stroke)
        stroke.color = Color.argb(125, 177, 128, 255)
        canvas.drawArc(cx - r * 1.48f, cy - r * 1.48f, cx + r * 1.48f, cy + r * 1.48f,
            22f, 74f, false, stroke)

        val fox = Path().apply {
            moveTo(cx - r * 0.84f, cy - r * 0.42f)
            lineTo(cx - r * 0.96f, cy - r * 1.08f)
            lineTo(cx - r * 0.28f, cy - r * 0.79f)
            quadTo(cx, cy - r * 0.94f, cx + r * 0.28f, cy - r * 0.79f)
            lineTo(cx + r * 0.96f, cy - r * 1.08f)
            lineTo(cx + r * 0.84f, cy - r * 0.42f)
            quadTo(cx + r * 0.94f, cy + r * 0.56f, cx, cy + r * 0.98f)
            quadTo(cx - r * 0.94f, cy + r * 0.56f, cx - r * 0.84f, cy - r * 0.42f)
            close()
        }
        fill.color = Color.rgb(34, 23, 55)
        canvas.drawPath(fox, fill)
        stroke.color = Color.argb(235, 230, 193, 255)
        stroke.strokeWidth = s * 0.018f
        canvas.drawPath(fox, stroke)

        val muzzle = Path().apply {
            moveTo(cx - r * 0.52f, cy + r * 0.14f)
            quadTo(cx, cy + r * 0.00f, cx + r * 0.52f, cy + r * 0.14f)
            quadTo(cx + r * 0.31f, cy + r * 0.65f, cx, cy + r * 0.70f)
            quadTo(cx - r * 0.31f, cy + r * 0.65f, cx - r * 0.52f, cy + r * 0.14f)
            close()
        }
        fill.color = Color.rgb(246, 222, 255)
        canvas.drawPath(muzzle, fill)

        fill.color = Color.rgb(255, 194, 95)
        val eyeY = cy - r * 0.13f
        canvas.drawCircle(cx - r * 0.39f, eyeY, r * 0.075f, fill)
        canvas.drawCircle(cx + r * 0.39f, eyeY, r * 0.075f, fill)
        fill.color = Color.rgb(30, 19, 48)
        canvas.drawCircle(cx - r * 0.39f, eyeY, r * 0.032f, fill)
        canvas.drawCircle(cx + r * 0.39f, eyeY, r * 0.032f, fill)
        fill.color = Color.rgb(120, 62, 145)
        val nose = Path().apply {
            moveTo(cx, cy + r * 0.30f)
            lineTo(cx - r * 0.10f, cy + r * 0.22f)
            lineTo(cx + r * 0.10f, cy + r * 0.22f)
            close()
        }
        canvas.drawPath(nose, fill)

        fill.color = Color.rgb(255, 201, 115)
        canvas.drawCircle(cx - r * 1.22f, cy - r * 0.83f, s * 0.022f, fill)
        canvas.drawCircle(cx + r * 1.26f, cy + r * 0.74f, s * 0.016f, fill)
        canvas.drawCircle(cx + r * 0.98f, cy - r * 1.28f, s * 0.012f, fill)
    }
}
