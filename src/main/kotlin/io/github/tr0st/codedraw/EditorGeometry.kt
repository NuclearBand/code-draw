package io.github.tr0st.codedraw

import com.intellij.openapi.editor.VisualPosition
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.util.ui.UIUtil
import io.github.tr0st.codedraw.core.FigurePainter
import io.github.tr0st.codedraw.core.Placed
import java.awt.Font
import java.awt.Point
import java.awt.geom.Point2D
import kotlin.math.floor

/** Converts anchors to editor pixels and back. Must be created anew after the font or the text changes. */
class EditorGeometry(private val editor: EditorEx) {
    val lineHeight: Double = editor.lineHeight.toDouble()

    /** Measured on virtual space over many columns, since the width may be fractional. */
    val spaceWidth: Double = run {
        val from = editor.visualPositionToPoint2D(VisualPosition(0, 10_000)).x
        val to = editor.visualPositionToPoint2D(VisualPosition(0, 10_100)).x
        ((to - from) / 100).takeIf { it > 0 } ?: 1.0
    }

    val painter = FigurePainter(lineHeight, spaceWidth) { UIUtil.getFontWithFallback(Font(it, Font.PLAIN, 1)) }

    /** Null if the anchor is inside a collapsed region. */
    fun toPoint(anchor: Anchor): Point2D.Double? {
        val document = editor.document
        val virtualCol = anchor.virtualCol
        if (virtualCol != null) {
            val line = document.getLineNumber(anchor.offset)
            val start = document.getLineStartOffset(line)
            val end = document.getLineEndOffset(line)
            // The line might have grown under the point since it was placed.
            val offset = minOf(start + virtualCol, end)
            if (editor.foldingModel.isOffsetCollapsed(offset)) return null
            if (offset < end) return inCell(offset, anchor)
            val eol = symbolStart(end)
            return Point2D.Double(eol.x + (start + virtualCol - end + anchor.x) * spaceWidth, eol.y + anchor.y * lineHeight)
        }
        if (editor.foldingModel.isOffsetCollapsed(anchor.offset)) return null
        return inCell(anchor.offset, anchor)
    }

    fun toAnchor(point: Point2D): Anchor {
        val document = editor.document
        val lastVisualLine = maxOf(0, editor.offsetToVisualPosition(document.textLength).line)
        val visualLine = editor.yToVisualLine(point.y.toInt()).coerceIn(0, lastVisualLine)
        val logical = editor.xyToLogicalPosition(Point(point.x.toInt(), editor.visualLineToY(visualLine) + editor.lineHeight / 2))
        val line = logical.line.coerceIn(0, maxOf(0, document.lineCount - 1))
        val start = document.getLineStartOffset(line)
        val end = document.getLineEndOffset(line)

        // xyToLogicalPosition returns the nearest caret position, while the symbol under the point is needed.
        var offset = editor.logicalPositionToOffset(logical).coerceIn(start, end)
        while (offset > start && symbolStart(offset).x > point.x && symbolStart(offset - 1).y == symbolStart(offset).y) offset--

        // A collapsed symbol would hide the new drawing at once.
        val collapsed = editor.foldingModel.getCollapsedRegionAtOffset(offset)
        if (collapsed != null && collapsed.startOffset in (start + 1)..offset) offset = collapsed.startOffset - 1

        val origin = symbolStart(offset)
        val y = (point.y - origin.y) / lineHeight
        if (offset < end) return Anchor(offset, null, (point.x - origin.x) / symbolWidth(offset, origin), y)
        val columns = maxOf(0.0, (point.x - origin.x) / spaceWidth)
        return Anchor(start, end - start + floor(columns).toInt(), columns - floor(columns), y)
    }

    /** Null if the figure is not shown: its code is collapsed or its type is unknown. */
    fun place(figure: LiveFigure): Placed? {
        if (figure.data.type == null) return null
        val a = toPoint(figure.from) ?: return null
        return Placed(figure.data, a, figure.to?.let { toPoint(it) ?: return null })
    }

    private fun inCell(offset: Int, anchor: Anchor): Point2D.Double {
        val origin = symbolStart(offset)
        return Point2D.Double(origin.x + anchor.x * symbolWidth(offset, origin), origin.y + anchor.y * lineHeight)
    }

    private fun symbolStart(offset: Int): Point2D = editor.offsetToPoint2D(offset, true, false)

    private fun symbolWidth(offset: Int, origin: Point2D): Double {
        val end = editor.offsetToPoint2D(offset + 1, false, true)
        return if (end.y == origin.y && end.x > origin.x) end.x - origin.x else spaceWidth
    }
}
