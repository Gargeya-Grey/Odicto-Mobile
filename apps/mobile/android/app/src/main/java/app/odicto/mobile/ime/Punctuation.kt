package app.odicto.mobile.ime

import kotlin.math.abs
import kotlin.math.floor

/**
 * Symbols offered by holding comma or period.
 *
 * The comma key already typed a comma on touch-down, so the strip does not offer another comma. The full stop is
 * the first mark and the choice when the strip opens.
 *
 * The strip opens with that first mark over the finger, wherever the finger rests on the key, and the choice follows
 * how far the finger has moved since then. The finger's place on the key chooses nothing: on a wide key (a tablet)
 * a thumb on the right part of the comma used to get the exclamation mark.
 */
internal object Punctuation {
    fun options(output: String): List<String>? = when (output) {
        "," -> listOf(".", "!", "?", ":", ";", "'")
        "." -> listOf("!", "?", ",", ":", ";", "'")
        else -> null
    }

    /**
     * How far past the middle between two cells the finger must be before the choice changes, in cells. With cells of
     * 34 dp the first change needs 22 dp of travel, more than a resting thumb rolls, and the way back needs as much.
     */
    const val HYSTERESIS = 0.15f

    /**
     * An open strip. [options] are in drawn order, [home] is the first mark's cell, [left] is the strip's left edge
     * and [originX] is where the finger was when the strip opened.
     */
    class Strip(val options: List<String>, val home: Int, val left: Float, val originX: Float, val cellPx: Float) {
        /** The cell for a finger at [x] when [current] is chosen. */
        fun index(x: Float, current: Int): Int {
            val position = home + (x - originX) / cellPx
            val target = floor(position + 0.5f).toInt().coerceIn(0, options.size - 1)
            return if (target == current || abs(position - current) <= 0.5f + HYSTERESIS) current else target
        }
    }

    /**
     * Opens the strip for the key that typed [output], or null when that key has none. The first mark sits over
     * [fingerX] and the others follow to the right. Near the right edge of the view the order is mirrored, so the
     * first mark is still over the finger and the others are reached to the left.
     */
    fun open(output: String, fingerX: Float, viewWidth: Float, cellPx: Float, margin: Float): Strip? {
        val marks = options(output) ?: return null
        if (cellPx <= 0f) return null
        val reach = cellPx * (marks.size - 0.5f) + margin
        val roomRight = viewWidth - fingerX
        val mirrored = roomRight < reach && fingerX > roomRight
        val home = if (mirrored) marks.size - 1 else 0
        val width = cellPx * marks.size
        val left = (fingerX - cellPx * (home + 0.5f)).coerceIn(margin, (viewWidth - width - margin).coerceAtLeast(margin))
        return Strip(if (mirrored) marks.reversed() else marks, home, left, fingerX, cellPx)
    }

    fun indexFromLeft(count: Int, left: Float, x: Float, cellPx: Float): Int {
        if (count <= 0 || cellPx <= 0f) return 0
        return ((x - left) / cellPx).toInt().coerceIn(0, count - 1)
    }
}
