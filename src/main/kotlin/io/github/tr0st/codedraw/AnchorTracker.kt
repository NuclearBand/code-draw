package io.github.tr0st.codedraw

import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.util.diff.Diff
import io.github.tr0st.codedraw.core.CellPoint

/** Moves anchors together with the code when the document is edited. */
class AnchorTracker(private val figures: List<LiveFigure>) {
    private class Position(val anchor: Anchor, val offset: Int, val virtualCol: Int?)

    /** Anchor positions before edits that removed the text under them, by document stamp: undo returns to that stamp. */
    private val beforeRemoval = object : LinkedHashMap<Long, List<Position>>() {
        override fun removeEldestEntry(eldest: Map.Entry<Long, List<Position>>) = size > 100
    }
    private var removedCells = emptyMap<Anchor, CellPoint>()

    fun beforeChange(e: DocumentEvent) {
        val removed = figures.flatMap { it.anchors }.filter { isRemoved(it, e) }
        removedCells = removed.associateWith { it.toCell(e.document) }
        if (removed.isNotEmpty()) {
            beforeRemoval[e.document.modificationStamp] =
                figures.flatMap { it.anchors }.map { Position(it, it.offset, it.virtualCol) }
        }
    }

    /** Returns true if any anchor has moved. */
    fun afterChange(e: DocumentEvent): Boolean {
        val restored = beforeRemoval[e.document.modificationStamp].orEmpty().associateBy { it.anchor }
        var moved = false
        for (figure in figures) {
            val wholeFigureRemoved = figure.anchors.all { it in removedCells }
            val topLine = figure.anchors.mapNotNull { removedCells[it]?.line }.minOrNull() ?: 0
            for (anchor in figure.anchors) {
                val offset = anchor.offset
                val position = restored[anchor]
                val cell = removedCells[anchor]
                when {
                    position != null -> {
                        anchor.offset = position.offset
                        anchor.virtualCol = position.virtualCol
                    }
                    cell != null -> moveRemoved(anchor, cell, e, if (wholeFigureRemoved) cell.line - topLine else 0)
                    offset >= e.offset + e.oldLength -> anchor.offset += e.newLength - e.oldLength
                }
                if (anchor.virtualCol != null) {
                    anchor.offset = e.document.getLineStartOffset(e.document.getLineNumber(anchor.offset))
                }
                moved = moved || anchor.offset != offset
            }
        }
        removedCells = emptyMap()
        return moved
    }

    private fun isRemoved(anchor: Anchor, e: DocumentEvent) =
        anchor.offset >= e.offset && anchor.offset < e.offset + e.oldLength

    private fun moveRemoved(anchor: Anchor, cell: CellPoint, e: DocumentEvent, lineInFigure: Int) {
        val document = e.document
        val startLine = document.getLineNumber(e.offset)
        if ('\n' !in e.oldFragment) {
            anchor.offset = minOf(anchor.offset, e.offset + e.newLength)
            return
        }
        // Reload from disk and the like replace a big piece of text at once: look for the same line in the new text.
        val oldLine = e.oldFragment.subSequence(0, anchor.offset - e.offset).count { it == '\n' }
        val newLine = if (e.newLength == 0) -1 else Diff.translateLine(e.oldFragment, e.newFragment, oldLine, true)
        anchor.moveTo(document, startLine + if (newLine >= 0) newLine else lineInFigure, cell.col - 1)
    }
}
