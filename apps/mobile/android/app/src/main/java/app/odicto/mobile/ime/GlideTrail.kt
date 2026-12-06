package app.odicto.mobile.ime

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.hypot

/**
 * The finger path of one glide: the points the decoder reads and the fading line drawn under the
 * finger. Every array is allocated once; recording a move and drawing a frame allocate nothing.
 *
 * Points closer than [minStepPx] to the last recorded point are skipped. When the arrays fill up on
 * a very long glide, every other point is dropped and the step doubles, so the whole path stays.
 */
internal class GlideTrail(private val minStepPx: Float, private val capacity: Int = 512) {
    private val xs = FloatArray(capacity)
    private val ys = FloatArray(capacity)
    private val times = LongArray(capacity)
    private var step = minStepPx
    private val segment = Path()

    var count = 0
        private set
    /** Total distance the finger travelled, in pixels. */
    var travel = 0f
        private set
    /** The farthest the finger has been from where it landed, in pixels. */
    var reach = 0f
        private set

    val active: Boolean get() = count > 0

    fun start(x: Float, y: Float, uptimeMs: Long) {
        count = 0
        travel = 0f
        reach = 0f
        step = minStepPx
        put(x, y, uptimeMs)
    }

    /** Records a point; returns true when it was far enough from the last one to keep. */
    fun add(x: Float, y: Float, uptimeMs: Long): Boolean {
        if (count == 0) {
            start(x, y, uptimeMs)
            return true
        }
        val moved = hypot(x - xs[count - 1], y - ys[count - 1])
        reach = maxOf(reach, hypot(x - xs[0], y - ys[0]))
        if (moved < step) return false
        travel += moved
        if (count == capacity) compact()
        put(x, y, uptimeMs)
        return true
    }

    fun clear() {
        count = 0
        travel = 0f
        reach = 0f
    }

    fun x(index: Int): Float = xs[index]
    fun y(index: Int): Float = ys[index]

    /** The path as x, y pairs divided by [unit] (the key pitch), for the decoder. Allocates once per glide. */
    fun normalized(unit: Float): FloatArray {
        val out = FloatArray(count * 2)
        for (i in 0 until count) {
            out[i * 2] = xs[i] / unit
            out[i * 2 + 1] = ys[i] / unit
        }
        return out
    }

    /**
     * Draws the recent part of the path as smooth quadratic curves through the midpoints of the
     * recorded points. The line is [headWidth] at the fingertip and narrows to [tailWidth] and fades
     * out over [fadeMs]. Returns true while part of the line is still fading, so the caller can ask
     * for another frame when the finger rests.
     */
    fun draw(canvas: Canvas, paint: Paint, nowMs: Long, headWidth: Float, tailWidth: Float, fadeMs: Long): Boolean {
        if (count < 2) return false
        var first = count - 1
        while (first > 0 && nowMs - times[first - 1] < fadeMs) first--
        if (first >= count - 1) return false
        val baseAlpha = paint.alpha
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        var startX = xs[first]
        var startY = ys[first]
        for (i in first + 1 until count) {
            val endX: Float
            val endY: Float
            if (i == count - 1) {
                endX = xs[i]; endY = ys[i]
            } else {
                endX = (xs[i] + xs[i + 1]) / 2f; endY = (ys[i] + ys[i + 1]) / 2f
            }
            val fresh = 1f - ((nowMs - times[i]).coerceIn(0L, fadeMs).toFloat() / fadeMs)
            paint.strokeWidth = tailWidth + (headWidth - tailWidth) * fresh
            paint.alpha = (baseAlpha * (0.25f + 0.75f * fresh)).toInt().coerceIn(0, 255)
            segment.rewind()
            segment.moveTo(startX, startY)
            if (i == count - 1) segment.lineTo(endX, endY) else segment.quadTo(xs[i], ys[i], endX, endY)
            canvas.drawPath(segment, paint)
            startX = endX; startY = endY
        }
        paint.alpha = baseAlpha
        // Something was drawn, so time alone will still change the picture until the line has faded.
        return true
    }

    private fun put(x: Float, y: Float, uptimeMs: Long) {
        xs[count] = x
        ys[count] = y
        times[count] = uptimeMs
        count++
    }

    /** Keeps every other point (and always the last), then doubles the step. */
    private fun compact() {
        var kept = 0
        for (i in 0 until count step 2) {
            xs[kept] = xs[i]; ys[kept] = ys[i]; times[kept] = times[i]; kept++
        }
        if ((count - 1) % 2 != 0) {
            xs[kept] = xs[count - 1]; ys[kept] = ys[count - 1]; times[kept] = times[count - 1]; kept++
        }
        count = kept
        step *= 2f
    }
}
