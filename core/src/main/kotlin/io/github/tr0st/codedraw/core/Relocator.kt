package io.github.tr0st.codedraw.core

import kotlin.math.abs

/** Finds lines the figures are tied to if the code was edited without them, e.g. by an agent or git. */
object Relocator {
    private const val MAX_CODE = 120

    /** Remembers the text of the lines. */
    fun withCode(figures: List<Figure>, line: (Int) -> String?): List<Figure> = figures.map { figure ->
        figure.mapPoints { it.copy(code = codeOf(line(it.line))) }
    }

    fun relocate(figures: List<Figure>, lines: List<String>): List<Figure> {
        val places = HashMap<String, MutableList<Int>>()
        lines.forEachIndexed { i, text -> codeOf(text)?.let { places.getOrPut(it) { ArrayList() }.add(i + 1) } }

        /** Null if it is unknown where the line is now. */
        fun shift(point: CellPoint) = places[point.code]?.minByOrNull { abs(it - point.line) }?.minus(point.line)

        val found = figures.flatMap { it.points() }.mapNotNull { p -> shift(p)?.let { p.line to it } }
        if (found.all { it.second == 0 }) return figures
        return figures.map { figure ->
            val own = figure.points().mapNotNull { p -> shift(p)?.let { p.line to it } }
            figure.mapPoints { p ->
                val moved = shift(p) ?: own.ifEmpty { found }.minBy { abs(it.first - p.line) }.second
                p.copy(line = (p.line + moved).coerceAtLeast(1))
            }
        }
    }

    /** Null for lines like a lone brace, which are the same all over the file. */
    private fun codeOf(line: String?) = line?.trim()?.take(MAX_CODE)?.takeIf { text -> text.count { it.isLetterOrDigit() } >= 3 }

    private fun Figure.points() = if (type == null) emptyList() else listOfNotNull(from, to)
    private fun Figure.mapPoints(change: (CellPoint) -> CellPoint) =
        if (type == null) this else copy(from = change(from), to = to?.let(change))
}
