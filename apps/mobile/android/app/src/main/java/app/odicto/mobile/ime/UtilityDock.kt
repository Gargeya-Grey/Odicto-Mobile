package app.odicto.mobile.ime

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout

/**
 * The bottom utility row (`function_row`): microphone, emoji, clipboard and switch in one centred capsule.
 *
 * Each button keeps its [CELL_DP] design width, and the buttons share the row evenly when it is narrower
 * (split screen, a 300dp phone), so the last button is never clipped. A touch in the row's top or bottom
 * padding is passed to the button above or below it, so every button answers across the full row height.
 */
class UtilityDock @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {
    private val cellPx = (CELL_DP * resources.displayMetrics.density + 0.5f).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val shown = (0 until childCount).map(::getChildAt).filter { it.visibility != View.GONE }
            if (shown.isNotEmpty()) {
                val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
                val cell = minOf(cellPx, available / shown.size).coerceAtLeast(0)
                shown.forEach { it.layoutParams.width = cell }
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val top = paddingTop.toFloat()
        val bottom = (height - paddingBottom).toFloat() - 1f
        if (bottom <= top || event.y in top..bottom) return super.dispatchTouchEvent(event)
        val inside = MotionEvent.obtain(event)
        inside.offsetLocation(0f, event.y.coerceIn(top, bottom) - event.y)
        return try { super.dispatchTouchEvent(inside) } finally { inside.recycle() }
    }

    private companion object {
        const val CELL_DP = 72f
    }
}
