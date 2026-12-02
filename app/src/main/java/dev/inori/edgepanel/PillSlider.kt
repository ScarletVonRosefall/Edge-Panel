package dev.inori.edgepanel

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import kotlin.math.roundToInt

/** Loads a vector icon tinted white. Returns null instead of crashing if it can't be loaded. */
fun loadWhiteIcon(ctx: Context, res: Int): Drawable? = try {
    ctx.getDrawable(res)?.mutate()?.apply { setTint(Color.WHITE) }
} catch (e: Exception) {
    null
}

/** Rounded pill slider (ColorOS control-centre style): icon on the left, fill grows to the right. */
class PillSlider(
    context: Context,
    iconRes: Int,
    private val trackColor: Int,
    private val fillColor: Int,
    private val vertical: Boolean = false,
    private val showValue: Boolean = false
) : View(context) {

    var max = 15
    var value = 0
        set(v) {
            field = v.coerceIn(0, if (max > 0) max else 0)
            invalidate()
        }
    var onChange: ((Int) -> Unit)? = null

    fun setVolume(current: Int, maximum: Int) {
        max = maximum.coerceAtLeast(0)
        value = current
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val clip = Path()
    private val icon: Drawable? = loadWhiteIcon(context, iconRes)

    override fun onDraw(c: Canvas) {
        if (vertical) {
            drawVertical(c)
            return
        }

        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(0f, 0f, w, h)
        clip.reset()
        clip.addRoundRect(rect, h / 2, h / 2, Path.Direction.CW)

        c.save()
        c.clipPath(clip)
        paint.color = trackColor
        c.drawRect(rect, paint)
        if (max > 0) {
            paint.color = fillColor
            c.drawRect(0f, 0f, w * value / max, h, paint)
        }
        c.restore()

        icon?.let {
            val s = (h * 0.5f).toInt()
            val left = (h * 0.28f).toInt()
            val top = ((h - s) / 2).toInt()
            it.setBounds(left, top, left + s, top + s)
            it.draw(c)
        }
        if (showValue) drawVolumeValue(c, w, h)
    }

    private fun drawVertical(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(0f, 0f, w, h)
        clip.reset()
        clip.addRoundRect(rect, w / 2, w / 2, Path.Direction.CW)

        c.save()
        c.clipPath(clip)
        paint.color = trackColor
        c.drawRect(rect, paint)
        if (max > 0) {
            val fillTop = h * (1f - value.toFloat() / max)
            paint.color = fillColor
            c.drawRect(0f, fillTop, w, h, paint)
        }
        c.restore()

        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            13f,
            resources.displayMetrics
        )
        paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
        val percent = volumePercent()
        val textBaseline = h * 0.4f - (paint.ascent() + paint.descent()) / 2
        c.drawText(percent.toString(), w / 2, textBaseline, paint)

        icon?.let {
            val size = (w * 0.34f).toInt()
            val left = ((w - size) / 2).toInt()
            val top = (h - size - w * 0.32f).toInt()
            it.setBounds(left, top, left + size, top + size)
            it.draw(c)
        }
    }

    private fun drawVolumeValue(c: Canvas, w: Float, h: Float) {
        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.RIGHT
        paint.textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            11f,
            resources.displayMetrics
        )
        paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
        val textBaseline = h / 2 - (paint.ascent() + paint.descent()) / 2
        c.drawText("${volumePercent()}%", w - h * 0.2f, textBaseline, paint)
    }

    private fun volumePercent(): Int =
        if (max > 0) {
            ((value * 100f / max / 5f).roundToInt() * 5).coerceIn(0, 100)
        } else {
            0
        }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                update(if (vertical) e.y else e.x)
            }
            MotionEvent.ACTION_MOVE -> update(if (vertical) e.y else e.x)
        }
        return true
    }

    private fun update(position: Float) {
        val length = if (vertical) height else width
        if (length == 0 || max <= 0) return
        val fraction = if (vertical) 1f - position / length else position / length
        val v = Math.round(fraction.coerceIn(0f, 1f) * max)
        if (v != value) {
            value = v
            onChange?.invoke(v)
        }
    }
}
