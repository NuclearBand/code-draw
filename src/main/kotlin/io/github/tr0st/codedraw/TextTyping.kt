package io.github.tr0st.codedraw

import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.ui.DocumentAdapter
import com.intellij.util.ui.ImageUtil
import com.intellij.util.ui.SwingUndoUtil
import io.github.tr0st.codedraw.core.Figure
import io.github.tr0st.codedraw.core.FigurePainter
import io.github.tr0st.codedraw.core.Placed
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.MouseEvent
import java.awt.geom.Line2D
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import javax.swing.JTextArea
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.event.DocumentEvent
import javax.swing.text.BadLocationException
import javax.swing.text.Utilities

/**
 * The text of a figure being typed right in its place. Keys go to an invisible text area, while the overlay paints
 * the text the way it will look, with the caret and the selection.
 */
class TextTyping(private val overlay: DrawOverlay, private var base: Placed, val isNew: Boolean) {
    val id: String = base.figure.id

    private val area = object : JTextArea(base.figure.label!!.text) {
        override fun paint(g: Graphics) = Unit
        override fun contains(x: Int, y: Int) = false
        override fun scrollRectToVisible(area: Rectangle) = Unit
    }
    private var isCaretShown = true
    private val blinking = Timer(BLINK_MS) {
        isCaretShown = !isCaretShown
        repaintCaret()
    }

    init {
        area.isOpaque = false
        area.focusTraversalKeysEnabled = false
        area.setBounds(0, 0, 1, 1)
        // Swing does not move the caret by keys in a text that has never been painted.
        ImageUtil.createImage(1, 1, BufferedImage.TYPE_INT_ARGB).createGraphics().let {
            it.clipRect(0, 0, 1, 1)
            area.ui.paint(it, area)
            it.dispose()
        }
        SwingUndoUtil.addUndoRedoActions(area)
        area.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = overlay.typed()
        })
        area.addCaretListener {
            isCaretShown = true
            blinking.restart()
            overlay.typed()
        }
        area.addFocusListener(object : FocusAdapter() {
            override fun focusLost(e: FocusEvent) {
                val next = e.oppositeComponent ?: return
                // Popups with fonts and colors are in windows of their own.
                if (!e.isTemporary && SwingUtilities.getWindowAncestor(next) === SwingUtilities.getWindowAncestor(overlay)) overlay.finishTyping()
            }
        })
        bind("ESCAPE", "control ENTER", "meta ENTER") { overlay.finishTyping() }
        bind("TAB") { area.replaceSelection("    ") }
        bind("UP") { moveRow(-1, false) }
        bind("DOWN") { moveRow(1, false) }
        bind("shift UP") { moveRow(-1, true) }
        bind("shift DOWN") { moveRow(1, true) }
        bind("HOME") { moveInRow(-FAR, false) }
        bind("END") { moveInRow(FAR, false) }
        bind("shift HOME") { moveInRow(-FAR, true) }
        bind("shift END") { moveInRow(FAR, true) }
    }

    private val typed get() = base.copy(figure = base.figure.copy(label = base.figure.label!!.copy(text = area.text)))

    /** The figure with the text typed so far. */
    val placed: Placed get() = FigureEditor(overlay.painter()).fit(typed, isEdited = true)

    /** Without a label if the text is left empty. */
    val result: Placed get() = typed.let { if (area.text.isBlank()) it.copy(figure = it.figure.copy(label = null)) else it }
    val isFocused: Boolean get() = area.isFocusOwner

    fun start() {
        overlay.add(area)
        area.selectAll()
        area.requestFocusInWindow()
        blinking.start()
    }

    fun dispose() {
        blinking.stop()
        overlay.remove(area)
    }

    fun focus() = area.requestFocusInWindow()

    fun change(change: (Figure) -> Figure) {
        base = base.copy(figure = change(base.figure))
        overlay.typed()
    }

    private fun bind(vararg keys: String, action: () -> Unit) = object : DumbAwareAction() {
        override fun actionPerformed(e: AnActionEvent) = action()
    }.registerCustomShortcutSet(CustomShortcutSet.fromString(*keys), area)

    /** Rows of a wrapped text are known only to the painter. */
    private fun moveRow(rows: Int, isSelecting: Boolean) = move(0.0, rows, isSelecting)
    private fun moveInRow(distance: Double, isSelecting: Boolean) = move(distance, 0, isSelecting)

    private fun move(distance: Double, rows: Int, isSelecting: Boolean) {
        val places = overlay.painter().textPlaces(placed) ?: return
        val caret = places.caret(area.caretPosition)
        moveTo(places.offsetAt(Point2D.Double(caret.x + distance, caret.y + places.rowHeight * (rows + 0.5))), isSelecting)
    }

    private fun moveTo(offset: Int, isSelecting: Boolean) = if (isSelecting) area.moveCaretPosition(offset) else area.caretPosition = offset

    /** True if the mouse is pressed on the text, false if it is outside. */
    fun press(e: MouseEvent, point: Point2D.Double): Boolean {
        val painter = overlay.painter()
        val shown = placed
        val places = painter.textPlaces(shown) ?: return false
        val inside = painter.unturned(shown, point)
        val margin = places.rowHeight / 2
        val bounds = places.bounds.let { Rectangle2D.Double(it.x - margin, it.y - margin, it.width + margin * 2, it.height + margin * 2) }
        if (!bounds.contains(inside)) return false
        focus()
        val offset = places.offsetAt(inside)
        if (e.clickCount == 2) selectWord(offset) else moveTo(offset, e.isShiftDown)
        return true
    }

    fun drag(point: Point2D.Double) {
        val painter = overlay.painter()
        val shown = placed
        painter.textPlaces(shown)?.let { moveTo(it.offsetAt(painter.unturned(shown, point)), true) }
    }

    private fun selectWord(offset: Int) = try {
        area.select(Utilities.getWordStart(area, offset), Utilities.getWordEnd(area, offset))
    } catch (_: BadLocationException) {
        area.caretPosition = offset
    }

    private fun repaintCaret() = overlay.repaint(Rectangle(area.bounds).apply { grow(height + 2, height + 2) })

    /** Where the caret is, for input methods and scrolling. */
    fun placeArea(painter: FigurePainter): Rectangle? {
        val shown = placed
        val places = painter.textPlaces(shown) ?: return null
        val caret = painter.turned(shown, places.caret(area.caretPosition))
        return Rectangle(caret.x.toInt(), caret.y.toInt(), 1, places.rowHeight.toInt()).also(area::setBounds)
    }

    fun paint(target: Graphics2D, painter: FigurePainter) {
        val shown = placed
        val places = painter.textPlaces(shown) ?: return
        val g = target.create() as Graphics2D
        g.transform(painter.turn(shown))
        g.color = Color(Look.ACCENT.red, Look.ACCENT.green, Look.ACCENT.blue, 0x50)
        places.selection(area.selectionStart, area.selectionEnd).forEach(g::fill)
        if (isCaretShown) {
            val caret = places.caret(area.caretPosition)
            g.color = shown.figure.label!!.color
            g.stroke = BasicStroke(maxOf(1.0, places.rowHeight * 0.05).toFloat())
            g.draw(Line2D.Double(caret.x, caret.y + places.rowHeight * 0.1, caret.x, caret.y + places.rowHeight * 0.95))
        }
        g.dispose()
    }

    private companion object {
        const val BLINK_MS = 530

        /** Wider than any row. */
        const val FAR = 1e6
    }
}
