package dev.mango.os.gfx

import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Mango's dot-matrix type: a 5×7 grid of round dots per character, like an LED display.
 * Used for clocks, big numbers and small status labels. Drawn as circles, so it stays crisp at
 * any size. Unlit dots can be shown faintly ([ghost]) for a display-panel look.
 */
object DotMatrix {
    private val glyphs = HashMap<Char, Array<String>>()

    private fun def(ch: Char, vararg rows: String) { glyphs[ch] = arrayOf(*rows) }

    init {
        def('0', ".###.", "#...#", "#...#", "#...#", "#...#", "#...#", ".###.")
        def('1', "..#..", ".##..", "..#..", "..#..", "..#..", "..#..", ".###.")
        def('2', ".###.", "#...#", "....#", "...#.", "..#..", ".#...", "#####")
        def('3', ".###.", "#...#", "....#", "..##.", "....#", "#...#", ".###.")
        def('4', "...#.", "..##.", ".#.#.", "#..#.", "#####", "...#.", "...#.")
        def('5', "#####", "#....", "####.", "....#", "....#", "#...#", ".###.")
        def('6', "..##.", ".#...", "#....", "####.", "#...#", "#...#", ".###.")
        def('7', "#####", "....#", "...#.", "..#..", ".#...", ".#...", ".#...")
        def('8', ".###.", "#...#", "#...#", ".###.", "#...#", "#...#", ".###.")
        def('9', ".###.", "#...#", "#...#", ".####", "....#", "...#.", ".##..")
        def('A', ".###.", "#...#", "#...#", "#####", "#...#", "#...#", "#...#")
        def('B', "####.", "#...#", "#...#", "####.", "#...#", "#...#", "####.")
        def('C', ".###.", "#...#", "#....", "#....", "#....", "#...#", ".###.")
        def('D', "####.", "#...#", "#...#", "#...#", "#...#", "#...#", "####.")
        def('E', "#####", "#....", "#....", "####.", "#....", "#....", "#####")
        def('F', "#####", "#....", "#....", "####.", "#....", "#....", "#....")
        def('G', ".###.", "#...#", "#....", "#.###", "#...#", "#...#", ".####")
        def('H', "#...#", "#...#", "#...#", "#####", "#...#", "#...#", "#...#")
        def('I', ".###.", "..#..", "..#..", "..#..", "..#..", "..#..", ".###.")
        def('J', "..###", "...#.", "...#.", "...#.", "...#.", "#..#.", ".##..")
        def('K', "#...#", "#..#.", "#.#..", "##...", "#.#..", "#..#.", "#...#")
        def('L', "#....", "#....", "#....", "#....", "#....", "#....", "#####")
        def('M', "#...#", "##.##", "#.#.#", "#.#.#", "#...#", "#...#", "#...#")
        def('N', "#...#", "#...#", "##..#", "#.#.#", "#..##", "#...#", "#...#")
        def('O', ".###.", "#...#", "#...#", "#...#", "#...#", "#...#", ".###.")
        def('P', "####.", "#...#", "#...#", "####.", "#....", "#....", "#....")
        def('Q', ".###.", "#...#", "#...#", "#...#", "#.#.#", "#..#.", ".##.#")
        def('R', "####.", "#...#", "#...#", "####.", "#.#..", "#..#.", "#...#")
        def('S', ".####", "#....", "#....", ".###.", "....#", "....#", "####.")
        def('T', "#####", "..#..", "..#..", "..#..", "..#..", "..#..", "..#..")
        def('U', "#...#", "#...#", "#...#", "#...#", "#...#", "#...#", ".###.")
        def('V', "#...#", "#...#", "#...#", "#...#", "#...#", ".#.#.", "..#..")
        def('W', "#...#", "#...#", "#...#", "#.#.#", "#.#.#", "#.#.#", ".#.#.")
        def('X', "#...#", "#...#", ".#.#.", "..#..", ".#.#.", "#...#", "#...#")
        def('Y', "#...#", "#...#", ".#.#.", "..#..", "..#..", "..#..", "..#..")
        def('Z', "#####", "....#", "...#.", "..#..", ".#...", "#....", "#####")
        def('%', "##...", "##..#", "...#.", "..#..", ".#...", "#..##", "...##")
        def('°', ".#.", "#.#", ".#.", "...", "...", "...", "...")
        def('-', "...", "...", "...", "###", "...", "...", "...")
        def(':', ".", ".", "#", ".", "#", ".", ".")
        def('.', ".", ".", ".", ".", ".", ".", "#")
        def(',', ".", ".", ".", ".", ".", "#", "#")
        def('/', "....#", "...#.", "...#.", "..#..", ".#...", ".#...", "#....")
        def('+', ".....", "..#..", "..#..", "#####", "..#..", "..#..", ".....")
        def(' ', "..", "..", "..", "..", "..", "..", "..")
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun glyph(ch: Char): Array<String> = glyphs[ch.uppercaseChar()] ?: glyphs.getValue(' ')

    /** Width in px of [text] drawn with dot spacing [pitch] (one empty column between characters). */
    fun width(text: String, pitch: Float): Float {
        if (text.isEmpty()) return 0f
        var cols = 0
        for (ch in text) cols += glyph(ch)[0].length + 1
        return (cols - 1) * pitch
    }

    fun height(pitch: Float) = 7 * pitch

    /**
     * Draws [text] with its top-left at ([x], [y]) (or centred / right-aligned on x).
     * [dot] = dot diameter as a fraction of [pitch].
     */
    fun draw(
        c: Canvas, text: String, x: Float, y: Float, pitch: Float, color: Int,
        dot: Float = 0.8f, ghost: Int = 0, align: Paint.Align = Paint.Align.LEFT
    ) {
        val w = width(text, pitch)
        var cx = when (align) { Paint.Align.CENTER -> x - w / 2f; Paint.Align.RIGHT -> x - w; else -> x }
        val r = pitch * dot / 2f
        val half = pitch / 2f
        for (ch in text) {
            val g = glyph(ch)
            for (row in g.indices) {
                val line = g[row]
                for (col in line.indices) {
                    val on = line[col] == '#'
                    if (!on && ghost == 0) continue
                    paint.color = if (on) color else ghost
                    c.drawCircle(cx + col * pitch + half, y + row * pitch + half, r, paint)
                }
            }
            cx += (g[0].length + 1) * pitch
        }
    }

    /** Largest pitch that fits [text] into [maxW] × [maxH] (whole pixels, so dots line up). */
    fun fit(text: String, maxW: Float, maxH: Float): Float {
        val cols = width(text, 1f).coerceAtLeast(1f)
        val p = minOf(maxW / cols, maxH / 7f)
        return if (p >= 3f) p.roundToInt().toFloat().coerceAtMost(p) else p
    }

    /**
     * A ring of [count] dots; the first [lit] fraction (clockwise from 12 o'clock) in [on],
     * the rest in [off].
     */
    fun ring(c: Canvas, cx: Float, cy: Float, radius: Float, count: Int, lit: Float, dotR: Float, on: Int, off: Int) {
        val n = (lit.coerceIn(0f, 1f) * count).roundToInt()
        for (i in 0 until count) {
            val a = -PI / 2 + 2 * PI * i / count
            paint.color = if (i < n) on else off
            if (paint.color == 0) continue
            c.drawCircle(cx + (radius * cos(a)).toFloat(), cy + (radius * sin(a)).toFloat(), dotR, paint)
        }
    }

    /** A horizontal bar of dots, [lit] fraction filled from the left. */
    fun bar(c: Canvas, l: Float, cy: Float, w: Float, pitch: Float, lit: Float, on: Int, off: Int, dot: Float = 0.7f) {
        val count = (w / pitch).toInt().coerceAtLeast(1)
        val n = (lit.coerceIn(0f, 1f) * count).roundToInt()
        val r = pitch * dot / 2f
        for (i in 0 until count) {
            paint.color = if (i < n) on else off
            if (paint.color == 0) continue
            c.drawCircle(l + i * pitch + pitch / 2f, cy, r, paint)
        }
    }
}
