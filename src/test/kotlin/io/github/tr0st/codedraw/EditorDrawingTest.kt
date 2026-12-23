package io.github.tr0st.codedraw

import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.awt.geom.Point2D
import java.awt.image.BufferedImage
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.ide.CopyPasteManager
import io.github.tr0st.codedraw.core.FigureType
import io.github.tr0st.codedraw.core.Placed
import java.awt.datatransfer.StringSelection

/** Works with files on disk, since drawings are not shown for files that have no place for a `.draw` file. */
class EditorDrawingTest : HeavyPlatformTestCase() {
    private val code = "class A\n{\n\tint first;\n    int second;\n}\n"
    private lateinit var file: VirtualFile
    private lateinit var textEditor: TextEditor
    private lateinit var overlay: DrawOverlay
    private val editor get() = overlay.editor

    override fun setUp() {
        super.setUp()
        file = write("A.cs", code)
        open()
    }

    override fun tearDown() {
        try {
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
        assertEquals(0.0, EditorGeometry(editor).painter.middle(placed().single()).distance(270.0, 90.0), 0.01)
    }

    fun `test tail of a bubble stays when the bubble is resized`() {
        write("A.cs.draw", """{"version":2,"shapes":[{"id":"b","type":"bubble","from":{"line":1,"col":30,"x":0,"y":0},"to":{"line":2,"col":50,"x":0,"y":1},"color":"#ff5555","width":0.1}]}""")
        flush()
        overlay.setTool(Tool.SELECT)
        overlay.select(listOf("b"))
        fun tail() = EditorGeometry(editor).painter.tail(placed().single())
        val start = tail()
        drag(Tool.SELECT, start.x.toInt() to start.y.toInt(), 60 to 100)
        assertEquals(0.0, tail().distance(60.0, 100.0), 0.01)
        val b = bounds()
        drag(Tool.SELECT, b.maxX.toInt() to 0, b.maxX.toInt() + 50 to 0)
        assertEquals(b.maxX + 50, bounds().maxX, 1.0)
        assertEquals(0.0, tail().distance(60.0, 100.0), 0.01)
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

    fun `test keys of the drawing mode do not reach the code`() {
        overlay.setTool(Tool.SELECT)
        val context = SimpleDataContext.getSimpleContext(DrawOverlay.KEY, overlay)
        val actions = listOf("EditorBackSpace", "EditorDelete", "EditorDeleteLine", "EditorEnter").map { ActionManager.getInstance().getAction(it) }
        assertEquals(actions, DrawActionPromoter().suppress(actions, context))
        overlay.setTool(null)
        assertNull(DrawActionPromoter().suppress(actions, context))
    }
}
