package app.odicto.mobile.ime

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout

/**
 * The bottom rail (`function_row`): the panels (emoji, clipboard) in the left corner, and the microphone (when the
 * voice strip is hidden) and the keyboard switch in the right corner.
 *
 * A corner is where a thumb already rests, on a phone and on a tablet held in two hands, and a touch there cannot
 * overshoot. The middle of the rail, under the space bar, holds nothing: a space tap that lands low opens no panel.
 *
 * Each button keeps its [CELL_DP] design width, and the buttons share the row evenly when it is narrower (split
 * screen, a 300dp phone), so the last button is never clipped. A touch in the row's padding is passed to the nearest
 * button, so a corner button answers from the edge of the screen and across the full row height.
 */
class UtilityDock @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {
    private val cellPx = (CELL_DP * resources.displayMetrics.density + 0.5f).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val shown = (0 until childCount).map(::getChildAt).filter { it is ImageButton && it.visibility != View.GONE }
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
        val left = paddingLeft.toFloat()
        val right = (width - paddingRight).toFloat() - 1f
        if (bottom <= top || right <= left || (event.y in top..bottom && event.x in left..right)) return super.dispatchTouchEvent(event)
        val inside = MotionEvent.obtain(event)
        inside.offsetLocation(event.x.coerceIn(left, right) - event.x, event.y.coerceIn(top, bottom) - event.y)
        return try { super.dispatchTouchEvent(inside) } finally { inside.recycle() }
    }

    private companion object {
        const val CELL_DP = 54f
    }
}
