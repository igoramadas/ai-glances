package net.ramadas.aiglances.widget

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.SizeF
import android.util.TypedValue
import androidx.core.graphics.createBitmap
import net.ramadas.aiglances.R
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The light on a pane of glass: a soft sheen from above and a bright rim where light catches the edge. Android widgets
 * can't blur or bend what is behind them, so together with the translucent fill this stands in for real glass.
 *
 * Like [pieMask] it only has an alpha channel, a quarter of the memory of a full bitmap; the view tints it.
 */
fun glassOverlay(resources: Resources, size: SizeF, rim: Boolean): Bitmap {
    fun px(dp: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, resources.displayMetrics)
    val width = px(size.width).coerceAtLeast(1f)
    val height = px(size.height).coerceAtLeast(1f)
    // An update has a limit for all its bitmaps, and it can hold one for each of four sizes.
    val scale = min(1f, sqrt(MAX_GLASS / (width * height)))
    val bitmap = createBitmap(
        (width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ALPHA_8,
    )
    val canvas = Canvas(bitmap).apply { scale(bitmap.width / width, bitmap.height / height) }
    val radius = resources.getDimension(R.dimen.widget_radius)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    paint.shader = LinearGradient(
        0f, 0f, 0f, height,
        intArrayOf(white(0.20f), white(0.04f), white(0f), white(0.07f)),
        floatArrayOf(0f, 0.35f, 0.7f, 1f),
        Shader.TileMode.CLAMP,
    )
    canvas.drawRoundRect(RectF(0f, 0f, width, height), radius, radius, paint)

    if (!rim) return bitmap

    val stroke = px(1.25f)
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = stroke
    paint.shader = LinearGradient(
        0f, 0f, width, height,
        intArrayOf(white(0.90f), white(0.25f), white(0.15f), white(0.60f)),
        floatArrayOf(0f, 0.4f, 0.65f, 1f),
        Shader.TileMode.CLAMP,
    )
    val inset = stroke / 2
    canvas.drawRoundRect(RectF(inset, inset, width - inset, height - inset), radius - inset, radius - inset, paint)
    return bitmap
}

/**
 * A slice of [percent] of a circle, from 12 o'clock. A drawable could do this too, but some launchers draw small curved
 * shapes of their own in its place: Android's GPU cache mixes them up. A bitmap is safe from that.
 */
fun pieMask(resources: Resources, percent: Double, diameter: Float): Bitmap {
    val side = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, diameter, resources.displayMetrics)
        .toInt().coerceIn(1, MAX_PIE)
    val bitmap = createBitmap(side, side, Bitmap.Config.ALPHA_8)
    val circle = RectF(0f, 0f, side.toFloat(), side.toFloat())
    Canvas(bitmap).drawArc(circle, -90f, (percent * 3.6).toFloat().coerceIn(0f, 360f), true, Paint(Paint.ANTI_ALIAS_FLAG))
    return bitmap
}

/** In pixels, about a large widget on a phone. Larger ones are scaled up, which only softens the rim. */
private const val MAX_GLASS = 1_000_000f

/** In pixels. Larger pies are scaled up, which doesn't show at that size. */
private const val MAX_PIE = 512

private fun white(alpha: Float): Int = ((alpha * 255).toInt() shl 24) or 0xFFFFFF
