package io.github.tr0st.codedraw.cli

import io.github.tr0st.codedraw.core.CellPoint
import io.github.tr0st.codedraw.core.Figure
import io.github.tr0st.codedraw.core.Placed
import java.awt.geom.Point2D

/** Code as a monospace grid, the way an editor shows it. */
class TextGrid(val lines: List<String>, val charWidth: Double, val lineHeight: Double) {
    /** Column on the screen, 0-based: a tab takes up to [TAB] columns. */
    fun visualColumn(line: Int, index: Int): Int {
        val text = lines.getOrElse(line - 1) { "" }
        var column = 0
        for (i in 0 until minOf(index, text.length)) column += width(text[i], column)
        return column + maxOf(0, index - text.length)
    }

    fun expand(text: String) = buildString {
        for (c in text) if (c == '\t') repeat(width(c, length)) { append(' ') } else append(c)
    }

    fun toPixels(p: CellPoint): Point2D.Double {
        val start = visualColumn(p.line, p.col - 1)
        val width = visualColumn(p.line, p.col) - start
        return Point2D.Double((start + p.x * width) * charWidth, (p.line - 1 + p.y) * lineHeight)
    }

    fun place(figures: List<Figure>): List<Placed> =
        figures.filter { it.type != null }.map { Placed(it, toPixels(it.from), it.to?.let(::toPixels)) }

    private fun width(c: Char, column: Int) = if (c == '\t') TAB - column % TAB else 1

    private companion object {
        const val TAB = 4
    }
}
