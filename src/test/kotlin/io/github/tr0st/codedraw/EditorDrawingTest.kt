package io.github.tr0st.codedraw

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.util.ui.UIUtil
import io.github.tr0st.codedraw.core.FigureType
import io.github.tr0st.codedraw.core.Placed
import java.awt.Component
import java.awt.Container
import java.awt.datatransfer.StringSelection
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.geom.Point2D
import java.awt.image.BufferedImage
import javax.swing.JLabel
import javax.swing.JLayeredPane
import javax.swing.JTextArea
import javax.swing.KeyStroke
import javax.swing.text.DefaultEditorKit

/** Works with files on disk, since drawings are not shown for files that have no place for a `.draw` file. */
class EditorDrawingTest : HeavyPlatformTestCase() {
    private val code = "class A\n{\n\tint first;\n    int second;\n}\n"
    private lateinit var file: VirtualFile
    private lateinit var textEditor: TextEditor
    private lateinit var overlay: DrawOverlay
    private val editor get() = overlay.editor
    private val eyeTitle = "Show or hide drawings in this editor"

    override fun setUp() {
        super.setUp()
        file = write("A.cs", code)
        open()
    }

    override fun tearDown() {
        try {
            DrawSettings.getInstance().run {
                isPinned = false
                isCollapsed = false
                isSwitchShown = true
            }
            close()
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private fun write(name: String, text: String): VirtualFile = WriteAction.compute<VirtualFile, Exception> {
        val dir = VfsUtil.createDirectoryIfMissing(tempDir.createVirtualDir().path)!!.takeIf { !::file.isInitialized } ?: file.parent
        (dir.findChild(name) ?: dir.createChildData(this, name)).also { VfsUtil.saveText(it, text) }
    }

    private fun open() {
        textEditor = FileEditorManager.getInstance(project).openFile(file, true).filterIsInstance<TextEditor>().single()
        overlay = requireNotNull(textEditor.editor.getUserData(DrawingManager.OVERLAY)) {
            val e = textEditor.editor
            "no overlay: ${e.javaClass.name} kind=${e.editorKind} project=${e.project} " +
                "file=${FileDocumentManager.getInstance().getFile(e.document)} local=${file.isInLocalFileSystem} fs=${file.fileSystem}"
        }
        editor.contentComponent.setSize(2000, 1000)
        overlay.setSize(2000, 1000)
    }

    private fun close() {
        FileEditorManager.getInstance(project).closeFile(file)
        flush()
    }

    private fun flush() = PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    private fun drawFile() = file.parent.findChild(file.name + ".draw")
    private fun drawText() = VfsUtil.loadText(drawFile()!!)

    private fun mouse(id: Int, x: Int, y: Int, modifiers: Int = 0) = overlay.dispatchEvent(
        MouseEvent(overlay, id, 0, InputEvent.BUTTON1_DOWN_MASK or modifiers, x, y, 1, false, MouseEvent.BUTTON1),
    )

    private fun drag(tool: Tool, vararg points: Pair<Int, Int>, modifiers: Int = 0) {
        overlay.setTool(tool)
        mouse(MouseEvent.MOUSE_PRESSED, points[0].first, points[0].second, modifiers)
        points.drop(1).forEach { mouse(MouseEvent.MOUSE_DRAGGED, it.first, it.second, modifiers) }
        mouse(MouseEvent.MOUSE_RELEASED, points.last().first, points.last().second, modifiers)
        flush()
    }

    /** Figures the way they are shown. */
    private fun placed(): List<Placed> {
        val geometry = EditorGeometry(editor)
        return geometry.painter.connect(overlay.model.figures.mapNotNull(geometry::place))
    }

    private fun bounds(index: Int = 0) = EditorGeometry(editor).painter.bounds(placed()[index])
    private fun assertBounds(x: Int, y: Int, right: Int, bottom: Int, index: Int = 0) {
        val b = bounds(index)
        assertEquals("$b", listOf(x, y, right, bottom), listOf(b.x, b.y, b.maxX, b.maxY).map { Math.round(it).toInt() })
    }

    private fun drawLine() {
        drag(Tool.LINE, 20 to 5, 300 to 50)
        flush()
    }

    fun `test pixels to anchor and back`() {
        for (size in listOf(13, 24, 31)) {
            editor.setFontSize(size)
            val geometry = EditorGeometry(editor)
            for (x in 0..600 step 7) for (y in 0..editor.lineHeight * 7 step 5) {
                val p = Point2D.Double(x + 0.5, y + 0.5)
                val back = geometry.toPoint(geometry.toAnchor(p))!!
                assertEquals("x of $p at $size", p.x, back.x, 0.01)
                assertEquals("y of $p at $size", p.y, back.y, 0.01)
            }
        }
    }

    fun `test position inside symbol`() {
        val geometry = EditorGeometry(editor)
        val second = editor.document.text.indexOf("second")
        val origin = editor.offsetToPoint2D(second)
        val cell = geometry.toAnchor(Point2D.Double(origin.x + geometry.spaceWidth * 0.5, origin.y + geometry.lineHeight * 0.25))
            .toCell(editor.document)
        assertEquals(4, cell.line)
        assertEquals(9, cell.col)
        assertEquals(0.5, cell.x, 0.02)
        assertEquals(0.25, cell.y, 0.02)
    }

    fun `test drawing scales with font`() {
        drawLine()
        editor.setFontSize(12)
        val small = bounds()
        val smallLine = editor.lineHeight
        editor.setFontSize(36)
        val big = bounds()
        assertEquals(editor.lineHeight.toDouble() / smallLine, big.height / small.height, 0.05)
        assertTrue(big.width > small.width * 2)
    }

    fun `test line is saved, reopened, undone and redone`() {
        drawLine()
        assertTrue(drawText(), "\"type\":\"line\"" in drawText())
        val saved = drawText()
        close()
        open()
        assertEquals(1, overlay.model.figures.size)
        drag(Tool.CURVE, 10 to 10, 40 to 40, 90 to 20, 150 to 60)
        flush()
        assertTrue(overlay.model.figures[1].data.type == FigureType.CURVE)
        UndoManager.getInstance(project).undo(textEditor)
        flush()
        assertEquals(saved, drawText())
        UndoManager.getInstance(project).redo(textEditor)
        flush()
        assertEquals(2, overlay.model.figures.size)
    }

    fun `test last drawing removed deletes file and undo restores it`() {
        drawLine()
        val saved = drawText()
        overlay.setTool(Tool.SELECT)
        mouse(MouseEvent.MOUSE_PRESSED, 160, 27)
        assertEquals(1, overlay.selected.size)
        overlay.deleteSelected()
        flush()
        assertNull(drawFile())
        UndoManager.getInstance(project).undo(textEditor)
        flush()
        assertEquals(saved, drawText())
    }

    fun `test edits move drawing, which is written with the code`() {
        drawLine()
        val before = overlay.model.figures.single().anchors.map { it.toCell(editor.document) }
        WriteCommandAction.runWriteCommandAction(project) { editor.document.insertString(0, "using X;\n") }
        assertTrue("\"line\":1," in drawText())
        FileDocumentManager.getInstance().saveAllDocuments()
        flush()
        assertFalse("\"line\":1," in drawText())
        assertEquals(before.map { it.copy(line = it.line + 1) }, overlay.model.figures.single().anchors.map { it.toCell(editor.document) })
    }

    fun `test undo of code removal returns drawing exactly`() {
        drawLine()
        val before = overlay.model.figures.single().anchors.map { it.toCell(editor.document) }
        WriteCommandAction.runWriteCommandAction(project) { editor.document.deleteString(0, 8) }
        assertFalse(before == overlay.model.figures.single().anchors.map { it.toCell(editor.document) })
        UndoManager.getInstance(project).undo(textEditor)
        assertEquals(before, overlay.model.figures.single().anchors.map { it.toCell(editor.document) })
    }

    fun `test external change of draw file is picked up`() {
        drawLine()
        val two = drawText().replace("\n]\n}", ",\n" + drawText().lines()[3].replace(Regex("\"id\":\"\\w+\""), "\"id\":\"copy\"") + "\n]\n}")
        write("A.cs.draw", two)
        flush()
        assertEquals(2, overlay.model.figures.size)
    }

    fun `test broken draw file is never overwritten`() {
        close()
        write("A.cs.draw", "<<<<<<< conflict")
        open()
        assertNotNull(overlay.model.error)
        drawLine()
        FileDocumentManager.getInstance().saveAllDocuments()
        flush()
        assertEquals("<<<<<<< conflict", drawText())
    }

    fun `test rename carries drawing along`() {
        drawLine()
        WriteAction.run<Exception> { file.rename(this, "B.cs") }
        flush()
        assertNull(file.parent.findChild("A.cs.draw"))
        assertNotNull(file.parent.findChild("B.cs.draw"))
    }

    fun `test drawing in collapsed code is hidden`() {
        drawLine()
        editor.foldingModel.runBatchFoldingOperation {
            editor.foldingModel.addFoldRegion(0, code.indexOf("second"), "...")!!.isExpanded = false
        }
        assertNull(EditorGeometry(editor).place(overlay.model.figures.single()))
    }

    fun `test overlay is transparent for mouse outside of drawing mode`() {
        assertFalse(overlay.contains(10, 10))
        overlay.setTool(Tool.LINE)
        assertTrue(overlay.contains(10, 10))
        overlay.setTool(null)
        assertFalse(overlay.contains(10, 10))
    }

    fun `test new figure gets selected, moved and resized`() {
        drag(Tool.ELLIPSE, 100 to 40, 200 to 80)
        assertEquals(Tool.SELECT, overlay.tool)
        assertEquals(1, overlay.selected.size)
        drag(Tool.SELECT, 150 to 60, 155 to 65, 180 to 70)
        assertBounds(130, 50, 230, 90)
        drag(Tool.SELECT, 230 to 90, 260 to 100)
        assertBounds(130, 50, 260, 100)
        drag(Tool.SELECT, 130 to 75, 300 to 75)
        assertBounds(260, 50, 300, 100)
        repeat(3) { UndoManager.getInstance(project).undo(textEditor) }
        assertBounds(100, 40, 200, 80)
    }

    fun `test arrow follows the figure it is attached to`() {
        drag(Tool.ELLIPSE, 100 to 40, 200 to 80)
        drag(Tool.ARROW, 400 to 60, 300 to 60, 201 to 60)
        val target = overlay.model.figures[0].id
        assertEquals(target, overlay.model.figures[1].data.toShape)
        val before = placed()[1].b!!
        overlay.select(listOf(target))
        drag(Tool.SELECT, 150 to 60, 150 to 160)
        assertTrue(placed()[1].b!!.y > before.y + 50)
        overlay.select(listOf(target))
        val seen = placed()[1].b!!
        overlay.deleteSelected()
        flush()
        assertNull(overlay.model.figures.single().data.toShape)
        assertEquals(0.0, placed().single().b!!.distance(seen), 0.01)
    }

    fun `test bend of a line`() {
        drag(Tool.LINE, 100 to 50, 300 to 50)
        drag(Tool.SELECT, 200 to 50, 200 to 90)
        assertEquals(90.0, EditorGeometry(editor).painter.middle(placed().single()).y, 0.01)
        drag(Tool.SELECT, 200 to 90, 200 to 51)
        assertNull(overlay.model.figures.single().data.bend)
    }

    fun `test frame selects and keys change all selected figures`() {
        drag(Tool.ELLIPSE, 100 to 40, 140 to 60)
        drag(Tool.DIAMOND, 200 to 40, 240 to 60)
        drag(Tool.ELLIPSE, 400 to 40, 440 to 60)
        drag(Tool.SELECT, 80 to 20, 300 to 100)
        assertEquals(2, overlay.selected.size)
        overlay.changeStyle { it.copy(rough = 2) }
        assertEquals(listOf(2, 2, 0), overlay.model.figures.map { it.data.style.rough })
        val y = bounds(0).y
        overlay.moveSelected(0, 1)
        assertEquals(listOf(y + editor.lineHeight, y + editor.lineHeight, y), (0..2).map { bounds(it).y })
        overlay.reorderSelected(true)
        assertEquals(listOf(0, 2, 2), overlay.model.figures.map { it.data.style.rough })
        UndoManager.getInstance(project).undo(textEditor)
        assertEquals(listOf(2, 2, 0), overlay.model.figures.map { it.data.style.rough })
    }

    fun `test alt drag and paste copy figures with their arrows`() {
        drag(Tool.ELLIPSE, 100 to 40, 200 to 80)
        drag(Tool.ARROW, 400 to 60, 201 to 60)
        overlay.selectAll()
        drag(Tool.SELECT, 150 to 41, 150 to 80, 150 to 141, modifiers = InputEvent.ALT_DOWN_MASK)
        val figures = overlay.model.figures.map { it.data }
        assertEquals(4, figures.size)
        assertEquals(4, figures.map { it.id }.toSet().size)
        assertEquals(figures[2].id, figures[3].toShape)
        assertBounds(100, 40, 200, 80)
        assertBounds(100, 140, 200, 180, 2)
        overlay.copySelected()
        overlay.paste()
        assertEquals(6, overlay.model.figures.size)
        assertEquals(overlay.model.figures[4].id, overlay.model.figures[5].data.toShape)
        CopyPasteManager.getInstance().setContents(StringSelection("int x;"))
        overlay.paste()
        assertEquals(6, overlay.model.figures.size)
    }

    fun `test figure is turned by the handle and then resized`() {
        drag(Tool.ELLIPSE, 100 to 40, 200 to 80)
        drag(Tool.SELECT, 150 to 18, 180 to 30, 191 to 61)
        assertEquals(91.0, overlay.selected.single().angle)
        drag(Tool.SELECT, 191 to 61, 191 to 59, modifiers = InputEvent.SHIFT_DOWN_MASK)
        assertEquals(90.0, overlay.selected.single().angle)
        assertBounds(130, 10, 170, 110)
        // The right side is at the bottom now, the left one stays at the top.
        drag(Tool.SELECT, 150 to 110, 150 to 130)
        assertBounds(130, 10, 170, 130)
        assertTrue("\"angle\":90" in drawText())
        repeat(3) { UndoManager.getInstance(project).undo(textEditor) }
        assertBounds(100, 40, 200, 80)
    }

    fun `test selected figures are turned together`() {
        drag(Tool.ELLIPSE, 100 to 140, 140 to 160)
        drag(Tool.LINE, 200 to 150, 300 to 150)
        overlay.selectAll()
        overlay.rotateSelected(90.0)
        assertBounds(190, 50, 210, 90)
        assertBounds(200, 150, 200, 250, 1)
        overlay.rotateSelected(-90.0)
        assertBounds(100, 140, 140, 160)
        assertBounds(200, 150, 300, 150, 1)
    }

    fun `test brace is straight and its tip can be pulled to the other side`() {
        drag(Tool.BRACE, 300 to 20, 306 to 120)
        val figure = overlay.model.figures.single()
        assertEquals(FigureType.BRACE, figure.data.type)
        assertEquals(300.0, placed().single().b!!.x, 0.01)
        val tip = EditorGeometry(editor).painter.middle(placed().single())
        assertTrue(tip.x > 305)
        drag(Tool.SELECT, tip.x.toInt() to 70, 270 to 90)
        assertEquals(0.0, EditorGeometry(editor).painter.middle(placed().single()).distance(270.0, 90.0), 1.0)
    }

    fun `test tail of a bubble stays when the bubble is resized`() {
        write("A.cs.draw", """{"version":2,"shapes":[{"id":"b","type":"bubble","from":{"line":1,"col":30,"x":0,"y":0},"to":{"line":2,"col":50,"x":0,"y":1},"color":"#ff5555","width":0.1}]}""")
        flush()
        overlay.setTool(Tool.SELECT)
        overlay.select(listOf("b"))
        fun tail() = EditorGeometry(editor).painter.tail(placed().single())
        val start = tail()
        drag(Tool.SELECT, start.x.toInt() to start.y.toInt(), 60 to 100)
        // The handle was caught within a pixel from its point.
        val end = tail()
        assertEquals(0.0, end.distance(60.0, 100.0), 1.5)
        val b = bounds()
        drag(Tool.SELECT, b.maxX.toInt() to 0, b.maxX.toInt() + 50 to 0)
        assertEquals(b.maxX + 50, bounds().maxX, 1.0)
        assertEquals(0.0, tail().distance(end), 0.01)
    }

    fun `test pasted link opens the line even if it has moved`() {
        val other = write("Other.cs", "one();\ntwo();\nthree();\n")
        mouse(MouseEvent.MOUSE_MOVED, 300, 40)
        overlay.setTool(Tool.SELECT)
        mouse(MouseEvent.MOUSE_MOVED, 300, 40)
        CopyPasteManager.getInstance().setContents(StringSelection("${other.path}:3"))
        overlay.paste()
        flush()
        val figure = overlay.selected.single()
        assertEquals("[Other.cs](Other.cs:3)", figure.label!!.text)
        assertEquals("three();", figure.linkCode.values.single())

        overlay.paint(BufferedImage(2000, 1000, BufferedImage.TYPE_INT_RGB).createGraphics())
        val inside = bounds().let { it.centerX.toInt() to it.centerY.toInt() }
        fun click(modifiers: Int = 0) {
            mouse(MouseEvent.MOUSE_PRESSED, inside.first, inside.second, modifiers)
            mouse(MouseEvent.MOUSE_RELEASED, inside.first, inside.second, modifiers)
            flush()
        }
        fun opened() = FileEditorManager.getInstance(project).selectedTextEditor!!.let {
            FileDocumentManager.getInstance().getFile(it.document)!!.name to it.caretModel.logicalPosition.line
        }
        click()
        assertEquals("A.cs", opened().first)
        click(InputEvent.CTRL_DOWN_MASK)
        assertEquals("Other.cs" to 2, opened())

        WriteCommandAction.runWriteCommandAction(project) { FileDocumentManager.getInstance().getDocument(other)!!.insertString(0, "zero();\n") }
        FileEditorManager.getInstance(project).openFile(file, true)
        overlay.setTool(null)
        assertTrue(overlay.contains(inside.first, inside.second))
        assertFalse(overlay.contains(10, 10))
        overlay.toggleDrawings()
        assertFalse(overlay.contains(inside.first, inside.second))
        click()
        assertEquals("A.cs", opened().first)
        overlay.toggleDrawings()
        overlay.paint(BufferedImage(2000, 1000, BufferedImage.TYPE_INT_RGB).createGraphics())
        assertTrue(overlay.contains(inside.first, inside.second))
        click()
        assertEquals("Other.cs" to 3, opened())
        FileEditorManager.getInstance(project).closeFile(other)
    }

    fun `test eraser removes what it touches in one step`() {
        drag(Tool.LINE, 100 to 40, 100 to 100)
        drag(Tool.LINE, 200 to 40, 200 to 100)
        drag(Tool.LINE, 300 to 40, 300 to 100)
        drag(Tool.ERASER, 90 to 70, 100 to 70, 150 to 70, 200 to 70, 210 to 70)
        assertEquals(1, overlay.model.figures.size)
        UndoManager.getInstance(project).undo(textEditor)
        assertEquals(3, overlay.model.figures.size)
    }

    fun `test undo keeps figures added from outside`() {
        drawLine()
        overlay.moveSelected(3, 0)
        flush()
        val moved = drawText()
        write("A.cs.draw", moved.replace("\n]\n}", ",\n" + moved.lines()[3].replace(Regex("\"id\":\"\\w+\""), "\"id\":\"agent\"") + "\n]\n}"))
        flush()
        assertEquals(2, overlay.model.figures.size)
        UndoManager.getInstance(project).undo(textEditor)
        assertEquals(2, overlay.model.figures.size)
        assertNotNull(overlay.model.find("agent"))
    }

    fun `test code edited without the editor`() {
        drawLine()
        val before = overlay.model.figures.single().toFigure(editor.document)
        close()
        write("A.cs", "using X;\n\n" + code)
        open()
        val after = overlay.model.figures.single().toFigure(editor.document)
        assertEquals(before.from.line + 2 to before.to!!.line + 2, after.from.line to after.to!!.line)
    }

    /** The invisible component that takes the keys while a text is being typed. */
    private fun typedText() = overlay.components.filterIsInstance<JTextArea>().single()

    fun `test text is typed in its place`() {
        drag(Tool.TEXT, 200 to 50)
        assertTrue(overlay.isTyping)
        assertTrue(overlay.model.figures.isEmpty())
        typedText().replaceSelection("one\ntwo")
        overlay.changeLabel { it.copy(size = 1.0) }
        overlay.paint(BufferedImage(2000, 1000, BufferedImage.TYPE_INT_RGB).createGraphics())
        overlay.finishTyping()
        assertFalse(overlay.isTyping)
        assertEquals("one\ntwo" to 1.0, overlay.selected.single().label!!.let { it.text to it.size })
        assertEquals(Tool.SELECT, overlay.tool)
        assertEquals(200.0, bounds().x, 0.5)

        overlay.editSelectedLabel()
        assertEquals("one\ntwo", typedText().selectedText)
        typedText().replaceSelection(" ")
        overlay.finishTyping()
        assertTrue(overlay.model.figures.isEmpty())
        UndoManager.getInstance(project).undo(textEditor)
        assertEquals("one\ntwo", overlay.model.figures.single().data.label!!.text)
    }

    fun `test click beside the text finishes it and an unchanged one leaves nothing to undo`() {
        drag(Tool.RECT, 100 to 20, 300 to 100)
        assertFalse(overlay.isTyping)
        overlay.editSelectedLabel()
        typedText().replaceSelection("a")
        mouse(MouseEvent.MOUSE_PRESSED, 500, 300)
        mouse(MouseEvent.MOUSE_RELEASED, 500, 300)
        assertFalse(overlay.isTyping)
        val saved = overlay.model.figures.single()
        assertEquals("a", saved.data.label!!.text)
        overlay.select(listOf(saved.id))
        overlay.editSelectedLabel()
        overlay.finishTyping()
        assertSame(saved, overlay.model.figures.single())
    }

    fun `test box grows with its text and the caret goes by shown rows`() {
        drag(Tool.RECT, 100 to 20, 200 to 40)
        overlay.editSelectedLabel()
        typedText().replaceSelection("several words that are wrapped")
        overlay.finishTyping()
        val label = overlay.selected.single().label!!
        assertTrue(bounds().height >= label.size * editor.lineHeight * 3)
        assertEquals(100.0 to 200.0, Math.round(bounds().x).toDouble() to Math.round(bounds().maxX).toDouble())
        val places = EditorGeometry(editor).painter.textPlaces(placed().single())!!
        for (offset in 0..label.text.length) assertEquals(offset, places.caret(offset).let { places.offsetAt(Point2D.Double(it.x, it.y + 1)) })
    }

    fun `test arrow keys move the caret in the text`() {
        drag(Tool.TEXT, 200 to 50)
        val text = typedText()
        fun press(action: String) = text.actionMap[action].actionPerformed(ActionEvent(text, ActionEvent.ACTION_PERFORMED, null))
        fun press(code: Int, modifiers: Int = 0) = ActionUtil.getActions(text).single { action ->
            action.shortcutSet.shortcuts.contains(KeyboardShortcut(KeyStroke.getKeyStroke(code, modifiers), null))
        }.actionPerformed(TestActionEvent.createTestEvent())
        text.replaceSelection("one\ntwo")
        press(DefaultEditorKit.backwardAction)
        assertEquals(6, text.caretPosition)
        press(DefaultEditorKit.selectionBackwardAction)
        assertEquals("w", text.selectedText)
        press(KeyEvent.VK_HOME)
        assertEquals(4, text.caretPosition)
        press(KeyEvent.VK_UP)
        press(KeyEvent.VK_END, InputEvent.SHIFT_DOWN_MASK)
        assertEquals("one", text.selectedText)
    }

    fun `test text being typed is kept when the file is closed`() {
        drag(Tool.TEXT, 200 to 50)
        typedText().replaceSelection("kept")
        close()
        open()
        assertEquals("kept", overlay.model.figures.single().data.label!!.text)
    }

    fun `test escape goes from the tool to the selection and never to the code`() {
        drag(Tool.ELLIPSE, 100 to 40, 200 to 80)
        overlay.setTool(Tool.RECT)
        overlay.escape()
        assertEquals(Tool.SELECT, overlay.tool)
        overlay.selectAll()
        overlay.escape()
        assertTrue(overlay.selected.isEmpty())
        overlay.escape()
        assertEquals(Tool.SELECT, overlay.tool)
    }

    fun `test line is drawn by two clicks`() {
        overlay.setTool(Tool.LINE)
        mouse(MouseEvent.MOUSE_PRESSED, 100, 50)
        mouse(MouseEvent.MOUSE_RELEASED, 100, 50)
        overlay.dispatchEvent(MouseEvent(overlay, MouseEvent.MOUSE_MOVED, 0, 0, 200, 70, 0, false))
        assertTrue(overlay.model.figures.isEmpty())
        mouse(MouseEvent.MOUSE_PRESSED, 300, 90)
        mouse(MouseEvent.MOUSE_RELEASED, 300, 90)
        assertBounds(100, 50, 300, 90)
    }

    fun `test several figures are resized by the corner of their frame`() {
        drag(Tool.ELLIPSE, 100 to 40, 140 to 60)
        drag(Tool.LINE, 160 to 60, 200 to 80)
        overlay.selectAll()
        drag(Tool.SELECT, 200 to 80, 300 to 120)
        assertBounds(100, 40, 180, 80)
        assertBounds(220, 80, 300, 120, 1)
    }

    fun `test figures are flipped and moved by one layer`() {
        drag(Tool.ELLIPSE, 100 to 40, 140 to 60)
        drag(Tool.LINE, 160 to 60, 200 to 80)
        drag(Tool.DIAMOND, 400 to 40, 440 to 60)
        val ids = overlay.model.figures.map { it.id }
        overlay.select(ids.take(2))
        overlay.flipSelected(true)
        assertBounds(160, 40, 200, 60)
        assertEquals(listOf(140, 60, 100, 80), placed()[1].let { listOf(it.a.x, it.a.y, it.b!!.x, it.b!!.y) }.map { Math.round(it).toInt() })
        overlay.select(ids.take(1))
        overlay.shiftSelected(true)
        assertEquals(listOf(ids[1], ids[0], ids[2]), overlay.model.figures.map { it.id })
        overlay.reorderSelected(true)
        assertEquals(listOf(ids[1], ids[2], ids[0]), overlay.model.figures.map { it.id })
    }

    fun `test opacity is one step to undo`() {
        drag(Tool.ELLIPSE, 100 to 40, 140 to 60)
        for (value in listOf(80, 50, 30)) overlay.previewStyle { it.copy(opacity = value) }
        assertEquals(100, overlay.selected.single().style.opacity)
        overlay.changeStyle { it.copy(opacity = 30) }
        assertEquals(30, overlay.selected.single().style.opacity)
        UndoManager.getInstance(project).undo(textEditor)
        assertEquals(100, overlay.model.figures.single().data.style.opacity)
        overlay.changeStyle { it.copy(opacity = 100) }
    }

    fun `test panels show properties of what is selected`() {
        drag(Tool.ARROW, 100 to 40, 200 to 60)
        val pane = editor.scrollPane.parent as JLayeredPane
        pane.setSize(900, 700)
        overlay.updatePanels()
        fun captions(): List<String> = UIUtil.findComponentsOfType(pane, JLabel::class.java).filter { it.isShown() }.map { it.text }
        assertTrue("${captions()}", captions().containsAll(listOf("Stroke", "Arrowheads", "Layers")))
        assertFalse("Background" in captions())
        overlay.setTool(Tool.RECT)
        assertTrue("Background" in captions())
        assertFalse("Layers" in captions())
        overlay.setTool(Tool.SELECT)
        assertFalse("Stroke" in captions())
        val count = pane.componentCount
        overlay.setTool(null)
        assertEquals(count - 1, pane.componentCount)
    }

    fun `test pinned tools stay while the code is edited`() {
        fun click(x: Int, y: Int) = drag(Tool.SELECT, x to y)
        val lineHeight = editor.lineHeight
        drag(Tool.RECT, 300 to 5, 400 to 60)
        assertTrue(overlay.hasPanels)
        click(20, lineHeight * 2 + 3)
        assertEquals(Tool.SELECT, overlay.tool)
        overlay.setTool(null)
        assertFalse(overlay.hasPanels)

        DrawSettings.getInstance().isPinned = true
        DrawingManager.updatePanels()
        assertTrue(overlay.hasPanels)
        assertNull(overlay.tool)
        assertFalse(overlay.contains(350, 30))
        // One click is enough even if a figure is selected.
        overlay.setTool(Tool.SELECT)
        overlay.selectAll()
        click(1500, lineHeight * 2 + 3)
        assertNull(overlay.tool)
        assertTrue(overlay.selected.isEmpty())
        assertEquals(LogicalPosition(2, "\tint first;".length + 3), editor.caretModel.logicalPosition)
        assertTrue(overlay.hasPanels)
        // A frame still selects.
        drag(Tool.SELECT, 280 to 1, 420 to 80)
        assertEquals(1, overlay.selected.size)
        assertEquals(Tool.SELECT, overlay.tool)
        close()
        open()
        assertTrue(overlay.hasPanels)
        assertNull(overlay.tool)
    }

    fun `test switch in the corner shows and hides the tools`() {
        overlay.updatePanels()
        assertNotNull(overlay.switch)
        overlay.switchPanels()
        assertEquals(Tool.SELECT, overlay.tool)
        overlay.switchPanels()
        assertNull(overlay.tool)
        assertFalse(overlay.hasPanels)

        // Pinned tools are only hidden for a while, and the code can be edited when they are back.
        val settings = DrawSettings.getInstance()
        settings.isPinned = true
        overlay.updatePanels()
        overlay.setTool(Tool.RECT)
        overlay.switchPanels()
        assertNull(overlay.tool)
        assertFalse(overlay.hasPanels)
        overlay.setTool(Tool.RECT)
        assertTrue(overlay.hasPanels)
        overlay.setTool(null)
        assertFalse(overlay.hasPanels)
        overlay.switchPanels()
        assertTrue(overlay.hasPanels && settings.isPinned)
        assertNull(overlay.tool)

        // Without the switch collapsed tools could not be brought back.
        overlay.switchPanels()
        assertFalse(overlay.hasPanels)
        ToggleSwitchAction().setSelected(TestActionEvent.createTestEvent(), false)
        overlay.updatePanels()
        assertNull(overlay.switch)
        assertTrue(overlay.hasPanels)
    }

    private fun clickCorner(title: String) {
        val corner = checkNotNull(overlay.switch)
        fun layout(container: Container) {
            container.doLayout()
            container.components.filterIsInstance<Container>().forEach(::layout)
        }
        corner.parent.setSize(900, 700)
        corner.setBounds(0, 0, 0, 0)
        layout(corner)
        val button = UIUtil.findComponentsOfType(corner, IslandButton::class.java).single { it.name == title }
        assertTrue(button.isShown() && button.width > 0 && button.height > 0)
        for (id in listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED)) {
            button.dispatchEvent(MouseEvent(button, id, 0, 0, button.width / 2, button.height / 2, 1, false, MouseEvent.BUTTON1))
        }
        flush()
    }

    fun `test eye toggles all drawings independently of the pencil`() {
        fun eye() = clickCorner(eyeTitle)
        fun pencil() = clickCorner("Draw over the code")
        fun pixels(): IntArray {
            val image = BufferedImage(500, 100, BufferedImage.TYPE_INT_ARGB)
            val g = image.createGraphics()
            try {
                overlay.paint(g)
            } finally {
                g.dispose()
            }
            return image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
        }

        drawLine()
        drag(Tool.RECT, 330 to 30, 470 to 80)
        val saved = drawText()
        pencil()
        val shown = pixels()
        assertTrue(shown.any { it != 0 })
        eye()
        assertFalse(overlay.hasPanels)
        assertTrue(pixels().all { it == 0 })
        pencil()
        assertTrue(overlay.hasPanels)
        assertFalse(overlay.contains(100, 50))
        assertTrue(pixels().all { it == 0 })
        eye()
        assertTrue(overlay.hasPanels)
        assertTrue(overlay.contains(100, 50))
        assertTrue(shown.contentEquals(pixels()))
        eye()
        assertTrue(overlay.hasPanels)
        pencil()
        assertTrue(pixels().all { it == 0 })
        eye()
        assertFalse(overlay.hasPanels)
        assertTrue(shown.contentEquals(pixels()))
        assertEquals(saved, drawText())
        UndoManager.getInstance(project).undo(textEditor)
        assertEquals(FigureType.LINE, overlay.model.figures.single().data.type)
    }

    fun `test hiding drawings finishes the label and leaves pinned tools in place`() {
        DrawSettings.getInstance().isPinned = true
        drag(Tool.TEXT, 200 to 50)
        typedText().replaceSelection("kept")
        overlay.toggleDrawings()
        assertFalse(overlay.isTyping)
        assertTrue(overlay.hasPanels)
        assertFalse(overlay.contains(200, 50))
        overlay.switchPanels()
        assertFalse(overlay.hasPanels)
        clickCorner(eyeTitle)
        assertTrue(overlay.isVisible)
        assertFalse(overlay.hasPanels)
        assertEquals("kept", overlay.model.figures.single().data.label!!.text)
    }

    private fun Component.isShown(): Boolean = isVisible && (parent?.isShown() ?: true)

    fun `test keys of the drawing mode do not reach the code`() {
        overlay.setTool(Tool.SELECT)
        val context = SimpleDataContext.getSimpleContext(DrawOverlay.KEY, overlay)
        val actions = listOf("EditorBackSpace", "EditorDelete", "EditorDeleteLine", "EditorEnter").map { ActionManager.getInstance().getAction(it) }
        assertEquals(actions, DrawActionPromoter().suppress(actions, context))
        drag(Tool.TEXT, 200 to 50)
        assertNull(DrawActionPromoter().suppress(actions, context))
        overlay.finishTyping()
        overlay.setTool(null)
        assertNull(DrawActionPromoter().suppress(actions, context))
    }
}
