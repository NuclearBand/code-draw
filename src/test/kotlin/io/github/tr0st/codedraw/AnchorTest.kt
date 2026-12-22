package io.github.tr0st.codedraw

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import io.github.tr0st.codedraw.core.CellPoint
import io.github.tr0st.codedraw.core.Figure
import io.github.tr0st.codedraw.core.FigureType
import io.github.tr0st.codedraw.core.Style
import java.awt.Color

class AnchorTest : BasePlatformTestCase() {
    private fun track(text: String, vararg cells: Pair<Int, Int>, edit: (Document) -> Unit): List<Pair<Int, Int>> {
        val document = EditorFactory.getInstance().createDocument(text)
        val anchors = cells.map { Anchor.of(document, CellPoint(it.first, it.second, 0.5, 0.5)) }
        val point = CellPoint(1, 1, 0.0, 0.0)
        val data = Figure("a", if (anchors.size == 1) FigureType.CURVE else FigureType.LINE, point, style = Style(Color.RED, 0.1))
        val tracker = AnchorTracker(listOf(LiveFigure(data, anchors[0], anchors.getOrNull(1))))
        document.addDocumentListener(object : DocumentListener {
            override fun beforeDocumentChange(event: DocumentEvent) = tracker.beforeChange(event)
            override fun documentChanged(event: DocumentEvent) {
                tracker.afterChange(event)
            }
        })
        WriteCommandAction.runWriteCommandAction(project) { edit(document) }
        return anchors.map { it.toCell(document) }.map { it.line to it.col }
    }

    fun `test position survives conversion`() {
        assertEquals(listOf(1 to 2, 2 to 80), track("abc\nde\n", 1 to 2, 2 to 80) {})
    }

    fun `test line inserted above moves drawing down`() {
        assertEquals(listOf(2 to 2, 3 to 80), track("abc\nde", 1 to 2, 2 to 80) { it.insertString(0, "new\n") })
    }

    fun `test typing before symbol moves it, typing at line end does not move point in empty space`() {
        assertEquals(listOf(1 to 5, 1 to 80), track("abc", 1 to 2, 1 to 80) { it.insertString(1, "xyz") })
    }

    fun `test enter in the middle of line keeps point to the right of it`() {
        assertEquals(listOf(1 to 80), track("abcdef", 1 to 80) { it.insertString(3, "\n") })
    }

    fun `test joining lines moves point in empty space to the joined line`() {
        assertEquals(listOf(1 to 80), track("abc\ndef", 2 to 80) { it.deleteString(3, 4) })
    }

    fun `test removed lines do not flatten the shape`() {
        assertEquals(listOf(2 to 1, 3 to 2), track("a\nbb\ncc\ndd\nee\nff", 2 to 1, 3 to 2) { it.deleteString(2, 8) })
    }

    fun `test whole text replacement finds the line`() {
        val old = "one\ntwo\nthree\nfour\n"
        assertEquals(listOf(5 to 3, 5 to 80), track(old, 3 to 3, 3 to 80) { it.setText("zero\nzero2\none\ntwo\nthree\nfour\nfive\n") })
    }

    fun `test empty document`() {
        assertEquals(listOf(1 to 80), track("", 5 to 80) {})
        assertEquals(listOf(1 to 80), track("abc\ndef", 2 to 80) { it.setText("") })
    }
}
