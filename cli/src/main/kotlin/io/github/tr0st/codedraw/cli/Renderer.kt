package io.github.tr0st.codedraw.cli

import io.github.tr0st.codedraw.core.Figure
import io.github.tr0st.codedraw.core.FigurePainter
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.GraphicsEnvironment
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import kotlin.math.ceil

/** Paints the code with the drawings over it. */
object Renderer {
    private const val MAX_SIDE = 12_000
    private val BACKGROUND = Color(0x1E1F22)
    private val TEXT = Color(0xBCBEC4)
    private val NUMBERS = Color(0x5A5D63)
    private val fonts by lazy { GraphicsEnvironment.getLocalGraphicsEnvironment().availableFontFamilyNames.toSet() }

    fun font(name: String) = Font(if (name in fonts) name else Font.MONOSPACED, Font.PLAIN, 1)

    fun render(lines: List<String>, figures: List<Figure>, range: IntRange?, fontSize: Int): BufferedImage {
        val font = font("JetBrains Mono").deriveFont(fontSize.toFloat())
        val probe = BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics()
        hints(probe)
        val charWidth = font.getStringBounds("0".repeat(100), probe.fontRenderContext).width / 100
        val lineHeight = ceil(fontSize * 1.6)
        val ascent = font.getLineMetrics("Ag", probe.fontRenderContext).let { (lineHeight - it.height) / 2 + it.ascent }
        probe.dispose()

        val grid = TextGrid(lines, charWidth, lineHeight)
        val painter = FigurePainter(lineHeight, charWidth, ::font)
        val placed = painter.connect(grid.place(figures))
        val areas = placed.map(painter::paintedBounds)

        val first = range?.first ?: 1
        val top = (first - 1) * lineHeight
        val bottom = if (range != null) range.last * lineHeight else maxOf(lines.size * lineHeight, areas.maxOfOrNull { it.maxY } ?: 0.0)
        val last = ceil(bottom / lineHeight).toInt()
        val shown = areas.filter { it.maxY > top && it.y < bottom }
        val codeWidth = (first..minOf(last, lines.size)).maxOfOrNull { grid.expand(lines[it - 1]).length } ?: 0
        val gutter = (last.toString().length + 2) * charWidth
        val width = gutter + maxOf(codeWidth * charWidth, shown.maxOfOrNull { it.maxX } ?: 0.0) + charWidth * 2
        val height = bottom - top
        require(width <= MAX_SIDE && height <= MAX_SIDE) {
            "the picture would be ${width.toInt()}x${height.toInt()} pixels, choose a part with --lines A-B or a smaller --font-size"
        }

        val image = BufferedImage(ceil(width).toInt(), maxOf(1, ceil(height).toInt()), BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        hints(g)
        g.color = BACKGROUND
        g.fillRect(0, 0, image.width, image.height)
        g.translate(gutter, -top)
        g.font = font
        for (line in first..last) {
            val y = ((line - 1) * lineHeight + ascent).toFloat()
            g.color = NUMBERS
            g.drawString(line.toString().padStart(last.toString().length), (-gutter + charWidth / 2).toFloat(), y)
            g.color = TEXT
            // By symbols, so that figures match the columns even if some glyphs have another width.
            grid.expand(lines.getOrElse(line - 1) { "" }).forEachIndexed { i, c ->
                if (c != ' ') g.drawString(c.toString(), (i * charWidth).toFloat(), y)
            }
        }
        placed.forEach { painter.paint(g, it) }
        g.dispose()
        return image
    }

    private fun hints(g: Graphics2D) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
    }
}
