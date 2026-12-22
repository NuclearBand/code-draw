package io.github.tr0st.codedraw

import com.intellij.openapi.editor.Document
import io.github.tr0st.codedraw.core.CellPoint
import io.github.tr0st.codedraw.core.Figure

/**
 * A point tied to the text of an open document.
 * If [virtualCol] is null, [offset] is the symbol itself. Otherwise the point is to the right of the line end:
 * [offset] is the line start and [virtualCol] is a 0-based column that does not depend on the line length.
 */
class Anchor(var offset: Int, var virtualCol: Int?, val x: Double, val y: Double) {
    fun toCell(document: Document): CellPoint {
        val line = document.getLineNumber(offset)
        val col = virtualCol ?: (offset - document.getLineStartOffset(line))
        return CellPoint(line + 1, col + 1, x, y)
    }

    fun moveTo(document: Document, line: Int, col: Int) {
        val safeLine = line.coerceIn(0, maxOf(0, document.lineCount - 1))
        val start = document.getLineStartOffset(safeLine)
        if (start + col < document.getLineEndOffset(safeLine)) {
            offset = start + col
            virtualCol = null
        } else {
            offset = start
            virtualCol = col
        }
    }

    companion object {
        fun of(document: Document, cell: CellPoint): Anchor =
            Anchor(0, null, cell.x, cell.y).apply { moveTo(document, cell.line - 1, cell.col - 1) }
    }
}

/** A figure in an open document: its ends are [from] and [to], those in [data] are outdated. */
class LiveFigure(val data: Figure, val from: Anchor, val to: Anchor?) {
    val id: String get() = data.id
    val anchors: List<Anchor> = if (data.type == null) emptyList() else listOfNotNull(from, to)

    fun toFigure(document: Document): Figure = data.copy(from = from.toCell(document), to = to?.toCell(document))

    companion object {
        fun of(document: Document, figure: Figure) =
            LiveFigure(figure, Anchor.of(document, figure.from), figure.to?.let { Anchor.of(document, it) })
    }
}
