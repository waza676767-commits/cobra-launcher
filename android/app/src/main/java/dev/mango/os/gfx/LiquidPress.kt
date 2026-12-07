package dev.mango.os.gfx

import android.view.View
import dev.mango.os.core.Spring

/**
 * Touch on Liquid Glass, the way iOS 26 does it: the glass lights up under the finger, bends
 * harder (a lens forms in it), swells a little, and when you let go it settles back with a
 * soft jelly wobble. [swell] < 0 sinks instead (app icons). Drive any number of painters with
 * [applyTo] and scale the drawing by [scale].
 */
class LiquidPress(private val v: View, private val swell: Float = 0.08f, private val lens: Boolean = true) {
    /** 0 at rest, 1 fully pressed; dips below 0 for a moment while wobbling back. */
    var amount = 0f
        private set
    var x = 0f
        private set
    var y = 0f
        private set
    val pressed get() = spring.target > 0.5f
    private val spring = Spring(900f, 0.8f, 0.002f).apply { onUpdate = { amount = it; v.invalidate() } }

    fun down(px: Float, py: Float) {
        x = px; y = py
        spring.stiffness = 1000f
        spring.dampingRatio = 0.82f
        spring.animateTo(1f)
    }

    fun move(px: Float, py: Float) {
        x = px; y = py
        v.invalidate()
    }

    fun up() {
        // released glass overshoots its resting size and wobbles once, like a drop of liquid
        spring.stiffness = 420f
        spring.dampingRatio = 0.45f
        spring.animateTo(0f)
    }

    /** A tap quicker than the press could show: flash it, then let go. */
    fun tap(px: Float, py: Float) {
        down(px, py)
        v.postDelayed({ up() }, 110)
    }

    val scale get() = 1f + swell * amount

    fun applyTo(g: GlassPainter) {
        val a = amount.coerceIn(0f, 1f)
        g.touchAt(x, y)
        g.touchAmount = a
        g.magnify = if (lens) a else 0f
        g.refraction = 1f + 0.35f * a
    }
}
