package io.github.tr0st.codedraw

import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.InlayModel
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.FoldingListener
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.JBColor
import io.github.tr0st.codedraw.core.Align
import io.github.tr0st.codedraw.core.CellPoint
import io.github.tr0st.codedraw.core.DrawFormat
import io.github.tr0st.codedraw.core.Figure
import io.github.tr0st.codedraw.core.FigurePainter
import io.github.tr0st.codedraw.core.FigureType
import io.github.tr0st.codedraw.core.Link
import io.github.tr0st.codedraw.core.Offset
import io.github.tr0st.codedraw.core.Placed
import io.github.tr0st.codedraw.core.Style
import io.github.tr0st.codedraw.core.VAlign
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Cursor
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Ellipse2D
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import javax.swing.JComponent
import javax.swing.SwingUtilities
import javax.swing.ToolTipManager
import kotlin.math.ceil

enum class Tool(val figure: FigureType? = null) {
    SELECT, RECT(FigureType.RECT), DIAMOND(FigureType.DIAMOND), ELLIPSE(FigureType.ELLIPSE), ARROW(FigureType.ARROW),
    LINE(FigureType.LINE), CURVE(FigureType.CURVE), TEXT(FigureType.TEXT), BRACE(FigureType.BRACE), BUBBLE(FigureType.BUBBLE), ERASER,
}

/** Transparent layer over the code. It takes mouse and keys only in the drawing mode, i.e. when [tool] is set. Links work without it. */
class DrawOverlay(val project: Project, val editor: EditorEx, val model: DrawingModel) : JComponent(), UiDataProvider {
    var tool: Tool? = null
        private set
    private val selection = LinkedHashSet<String>()

    /** Figures as they will be after the current mouse action, by id. */
    private val preview = LinkedHashMap<String, Placed>()
    private val erased = HashSet<String>()
    private var drag: Drag? = null
    private var marquee: Rectangle2D? = null
    private var bindingTarget: String? = null
    private var lastMouse = Point2D.Double()
    private var pressedLink: LinkArea? = null

    /** Links as they were painted last. The mouse is checked against them, since it is not always allowed to read the text at that time. */
    private var linkAreas = emptyList<LinkArea>()
    private val links = Links(project, model.file)

    /** The scroll margin the editor had by itself. */
    private val ownColumns = editor.settings.additionalColumnsCount
    private var toolbar: DrawToolbar? = null
    private val lifetime = Disposer.newDisposable("CodeDraw overlay")
    private val resizeListener = object : ComponentAdapter() {
        override fun componentResized(e: ComponentEvent) = fitEditor()
    }

    init {
        isOpaque = false
        isFocusable = true
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        ToolTipManager.sharedInstance().registerComponent(this)
        focusTraversalKeysEnabled = false // Tab would return the focus to the code.
        editor.contentComponent.add(this)
        editor.contentComponent.addComponentListener(resizeListener)
        fitEditor()
        figuresChanged()

        val mouse = Mouse()
        addMouseListener(mouse)
        addMouseMotionListener(mouse)

        // These move the code without changing the document, and the editor repaints only the affected lines.
        editor.foldingModel.addListener(object : FoldingListener {
            override fun onFoldRegionStateChange(region: FoldRegion) = repaintIfNeeded()
            override fun onFoldProcessingEnd() = repaintIfNeeded()
        }, lifetime)
        editor.inlayModel.addListener(object : InlayModel.SimpleAdapter() {
            override fun onUpdated(inlay: Inlay<*>) = repaintIfNeeded()
        }, lifetime)
    }

    fun dispose() {
        setTool(null)
        ToolTipManager.sharedInstance().unregisterComponent(this)
        Disposer.dispose(lifetime)
        editor.contentComponent.removeComponentListener(resizeListener)
        editor.contentComponent.remove(this)
        editor.contentComponent.repaint()
    }

    /**
     * Hides the editor from actions, otherwise keys pressed while drawing would change the code.
     * The platform also gets the editor from the file editor, so both are hidden.
     */
    override fun uiDataSnapshot(sink: DataSink) {
        sink[KEY] = this
        sink.setNull(CommonDataKeys.EDITOR)
        sink.setNull(CommonDataKeys.HOST_EDITOR)
        sink.setNull(CommonDataKeys.CARET)
        sink.setNull(PlatformCoreDataKeys.FILE_EDITOR)
    }

    /** The common actions do not find the file editor, see [uiDataSnapshot]. */
    fun undo() {
        val manager = UndoManager.getInstance(project)
        fileEditor()?.let { if (manager.isUndoAvailable(it)) manager.undo(it) }
    }

    fun redo() {
        val manager = UndoManager.getInstance(project)
        fileEditor()?.let { if (manager.isRedoAvailable(it)) manager.redo(it) }
    }

    fun setTool(value: Tool?) {
        if (tool == value) return
        val hadFocus = isFocusOwner
        tool = value
        cancelDrag()
        if (value != Tool.SELECT) selection.clear()
        cursor = Cursor.getPredefinedCursor(
            when (value) {
                null -> Cursor.HAND_CURSOR // Only links take the mouse.
                Tool.SELECT -> Cursor.DEFAULT_CURSOR
                else -> Cursor.CROSSHAIR_CURSOR
            },
        )
        if (value != null) {
            if (toolbar == null) {
                toolbar = DrawToolbar(this)
                fileEditor()?.let { FileEditorManager.getInstance(project).addTopComponent(it, toolbar!!) }
            }
            requestFocusInWindow()
        } else {
            toolbar?.let { bar ->
                bar.dispose()
                fileEditor()?.let { FileEditorManager.getInstance(project).removeTopComponent(it, bar) }
            }
            toolbar = null
            if (hadFocus) editor.contentComponent.requestFocusInWindow()
        }
        repaint()
    }

    private fun fileEditor() = if (project.isDisposed) null else
        FileEditorManager.getInstance(project).getAllEditors(model.file).firstOrNull { it is TextEditor && it.editor === editor }

    fun figuresChanged() {
        selection.retainAll { model.find(it) != null }
        ApplicationManager.getApplication().invokeLater(::fitFigures) { editor.isDisposed || project.isDisposed }
        repaint()
    }

    // What is selected

    val selected: List<Figure> get() = selection.mapNotNull { model.find(it)?.data }

    fun select(ids: Collection<String>) {
        selection.clear()
        selection.addAll(ids)
        repaint()
    }

    fun selectAll() {
        setTool(Tool.SELECT)
        select(placed(geometry()).map { it.figure.id })
    }

    /** Cancels the current action, then the selection, then the drawing mode. */
    fun escape() = when {
        drag != null -> {
            cancelDrag()
            repaint()
        }
        selection.isNotEmpty() -> select(emptyList())
        else -> setTool(null)
    }

    // Changes of selected figures

    /** Applies the style to the selected figures and to those drawn later. */
    fun changeStyle(change: (Style) -> Style) {
        val settings = DrawSettings.getInstance()
        settings.style = change(settings.style)
        val changed = model.figures.map { figure ->
            val style = figure.data.style
            if (figure.id !in selection || change(style) == style) figure
            else LiveFigure(figure.data.copy(style = change(style)), figure.from, figure.to)
        }
        model.update("Change Drawing Style", changed)
        toolbar?.repaint()
    }

    /** The color of the border and of the text, as long as they are the same. */
    fun changeColor(color: Color) {
        val settings = DrawSettings.getInstance()
        if (settings.label.color == settings.style.color) settings.label = settings.label.copy(color = color)
        settings.style = settings.style.copy(color = color)
        model.update("Change Drawing Color", model.figures.map { figure ->
            val data = figure.data
            if (figure.id !in selection) return@map figure
            val label = data.label?.let { if (it.color == data.style.color || data.type == FigureType.TEXT) it.copy(color = color) else it }
            LiveFigure(data.copy(style = data.style.copy(color = color), label = label), figure.from, figure.to)
        })
    }

    fun deleteSelected() = delete(selection.toSet())

    private fun delete(ids: Set<String>) {
        if (ids.isEmpty()) return
        // Arrows stay where they were seen last.
        val detached = placed(geometry()).filter { it.figure.id !in ids && (it.figure.fromShape in ids || it.figure.toShape in ids) }
            .map { p -> p.copy(figure = p.figure.copy(fromShape = p.figure.fromShape.takeIf { it !in ids }, toShape = p.figure.toShape.takeIf { it !in ids })) }
        commit("Delete Drawing", detached, ids)
    }

    fun moveSelected(cols: Int, lines: Int) {
        val geometry = geometry()
        commit("Move Drawing", chosen(geometry).map { it.move(cols * geometry.spaceWidth, lines * geometry.lineHeight) })
    }

    fun rotateSelected(degrees: Double) {
        val geometry = geometry()
        val figures = chosen(geometry).ifEmpty { return }
        val pivot = geometry.painter.pivot(figures)
        commit("Rotate Drawing", figures.map { geometry.painter.rotate(it, pivot, degrees) })
    }

    fun reorderSelected(toFront: Boolean) {
        val (chosen, rest) = model.figures.partition { it.id in selection }
        model.update("Reorder Drawings", if (toFront) rest + chosen else chosen + rest)
    }

    fun duplicateSelected() {
        val geometry = geometry()
        val copies = copies(placed(geometry).filter { it.figure.id in selection })
            .map { it.move(geometry.spaceWidth * 2, geometry.lineHeight) }
        commit("Duplicate Drawing", copies)
        select(copies.map { it.figure.id })
    }

    fun copySelected() {
        val figures = model.currentFigures().filter { it.id in selection && it.type != null }
        if (figures.isNotEmpty()) CopyPasteManager.getInstance().setContents(StringSelection(DrawFormat.write(figures)))
    }

    /** Puts figures copied here or in another file under the mouse. A copied place in a file becomes a text with a link. */
    fun paste() {
        val text = CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor) ?: return
        val figures = try {
            DrawFormat.read(text).filter { it.type != null }
        } catch (_: RuntimeException) {
            Link.parse(text)?.let(::pasteLink)
            return
        }
        val geometry = geometry()
        val document = editor.document
        val ids = figures.map { it.id }.toSet()
        val placed = figures.map { it.copy(fromShape = it.fromShape.takeIf(ids::contains), toShape = it.toShape.takeIf(ids::contains)) }
            .mapNotNull { geometry.place(LiveFigure.of(document, it)) }
        if (placed.isEmpty()) return
        val area = placed.map(geometry.painter::bounds).reduce { a, b -> a.createUnion(b) }
        val pasted = copies(placed).map { it.move(lastMouse.x - area.centerX, lastMouse.y - area.centerY) }
        setTool(Tool.SELECT)
        commit("Paste Drawing", pasted)
        select(pasted.map { it.figure.id })
    }

    private fun pasteLink(link: Link) {
        val target = links.find(link) ?: return
        val label = DrawSettings.getInstance().label.copy(text = "[${target.name}](${links.linkTo(target, link.line)})", align = Align.LEFT, valign = VAlign.TOP)
        val figure = links.prepare(newFigure(FigureType.TEXT).copy(label = label))
        setTool(Tool.SELECT)
        commit("Paste Link", listOf(Placed(figure, lastMouse, null)))
        select(listOf(figure.id))
    }

    private fun newFigure(type: FigureType) = Figure(
        Figure.newId(model.figures.map { it.id }.toSet()), type, NOWHERE, NOWHERE.takeIf { type.hasEnd }, style = DrawSettings.getInstance().styleFor(type),
    )

    fun editSelectedLabel() {
        val id = selection.singleOrNull() ?: return
        placed(geometry()).firstOrNull { it.figure.id == id }?.let { editLabel(it) }
    }

    /** Asks for the text of the figure, which may be a new one. */
    fun editLabel(p: Placed) {
        val isNew = model.find(p.figure.id) == null
        val dialog = LabelDialog(this, p, links) { figure ->
            preview[figure.id] = p.copy(figure = figure)
            repaint()
        }
        val isOk = dialog.showAndGet()
        preview.clear()
        repaint()
        if (editor.isDisposed || !isOk) return
        val figure = links.prepare(dialog.result())
        if (p.type == FigureType.TEXT && figure.label == null) {
            if (!isNew) delete(setOf(figure.id))
            return
        }
        commit(if (isNew) "Draw Text" else "Change Drawing Text", listOf(p.copy(figure = figure)))
        if (isNew) finishFigure(figure.id)
    }

    private fun geometry() = EditorGeometry(editor)

    /** Visible figures the way they are painted now. */
    private fun placed(geometry: EditorGeometry): List<Placed> {
        val known = model.figures.filter { it.id !in erased }.mapNotNull { preview[it.id] ?: geometry.place(it) }
        val new = preview.values.filter { model.find(it.figure.id) == null }
        return geometry.painter.connect(known + new)
    }

    /** Selected figures to be moved or turned. An arrow that goes without its figure comes off. */
    private fun chosen(geometry: EditorGeometry): List<Placed> = placed(geometry).filter { it.figure.id in selection }.map { p ->
        p.copy(
            figure = p.figure.copy(
                fromShape = p.figure.fromShape.takeIf { it in selection }, toShape = p.figure.toShape.takeIf { it in selection },
            ),
        )
    }

    private fun copies(figures: List<Placed>): List<Placed> {
        val used = model.figures.map { it.id }.toMutableSet()
        val ids = figures.associate { it.figure.id to Figure.newId(used).also(used::add) }
        return figures.map { p ->
            val f = p.figure
            p.copy(figure = f.copy(id = ids.getValue(f.id), fromShape = f.fromShape?.let { ids[it] ?: it }, toShape = f.toShape?.let { ids[it] ?: it }))
        }
    }

    /** Writes changed and new figures. An end that has not moved keeps its place in the text. */
    private fun commit(name: String, changed: List<Placed>, removed: Set<String> = emptySet()) {
        val geometry = geometry()
        val live = changed.associate { p ->
            val old = model.find(p.figure.id)
            val oldPlace = old?.let(geometry::place)
            p.figure.id to LiveFigure(
                p.figure,
                if (oldPlace?.a == p.a) old.from else geometry.toAnchor(p.a),
                p.b?.let { b -> old?.to?.takeIf { oldPlace?.b == b } ?: geometry.toAnchor(b) },
            )
        }
        val kept = model.figures.filter { it.id !in removed }.map { live[it.id] ?: it }
        model.update(name, kept + live.filterKeys { model.find(it) == null }.values)
    }

    // Mouse

    private class LinkArea(val area: Shape, val figure: Figure, val link: Link)

    private sealed class Drag(val start: Point2D.Double) {
        class Create(start: Point2D.Double, val base: Placed) : Drag(start) {
            val path = arrayListOf(start)
        }

        class Move(start: Point2D.Double) : Drag(start) {
            var isMoved = false
        }

        class Rotate(start: Point2D.Double, val base: List<Placed>, val pivot: Point2D.Double) : Drag(start)
        class Change(start: Point2D.Double, val base: Placed, val handle: Handle) : Drag(start)
        class Select(start: Point2D.Double, val before: Set<String>) : Drag(start)
        class Erase(start: Point2D.Double) : Drag(start)
    }

    private fun cancelDrag() {
        drag = null
        marquee = null
        bindingTarget = null
        preview.clear()
        erased.clear()
    }

    private fun press(e: MouseEvent, point: Point2D.Double) {
        val geometry = geometry()
        val placed = placed(geometry)
        val type = tool?.figure
        when {
            tool == Tool.ERASER -> {
                drag = Drag.Erase(point)
                erase(point)
            }
            type == FigureType.TEXT -> createText(point)
            type != null -> {
                val figure = newFigure(type).copy(
                    fromShape = if (type == FigureType.ARROW && !e.isControlDown) target(geometry, placed, point, null) else null,
                )
                drag = Drag.Create(point, Placed(figure, point, point.takeIf { type.hasEnd }))
            }
            else -> {
                val chosen = chosen(geometry)
                val figureEditor = FigureEditor(geometry.painter)
                val isRotation = chosen.isNotEmpty() && figureEditor.rotationHandle(chosen).distance(point) <= HANDLE_REACH
                val single = selection.singleOrNull()?.let { id -> placed.firstOrNull { it.figure.id == id } }
                val handle = single?.let(figureEditor::handles)?.minByOrNull { it.point.distance(point) }
                    ?.takeIf { it.point.distance(point) <= HANDLE_REACH }
                val figure = geometry.painter.find(placed, point)
                when {
                    e.clickCount == 2 -> if (figure != null) editLabel(figure) else createText(point)
                    isRotation -> drag = Drag.Rotate(point, chosen, geometry.painter.pivot(chosen))
                    handle != null -> drag = Drag.Change(point, single, handle)
                    figure == null -> {
                        drag = Drag.Select(point, if (e.isShiftDown) selection.toSet() else emptySet())
                        if (!e.isShiftDown) selection.clear()
                    }
                    e.isShiftDown -> if (!selection.remove(figure.figure.id)) selection.add(figure.figure.id)
                    else -> {
                        if (figure.figure.id !in selection) select(listOf(figure.figure.id))
                        drag = Drag.Move(point)
                    }
                }
            }
        }
        repaint()
    }

    private fun drag(e: MouseEvent, point: Point2D.Double) {
        val current = drag ?: return
        val geometry = geometry()
        val figureEditor = FigureEditor(geometry.painter)
        when (current) {
            is Drag.Create -> {
                current.path.add(point)
                val type = current.base.type
                val end = when {
                    e.isShiftDown && type.hasEnd -> figureEditor.even(type, current.start, point)
                    type == FigureType.BRACE -> figureEditor.straighten(current.start, point)
                    else -> point
                }
                val figure = if (type == FigureType.CURVE) current.base.figure.copy(points = offsets(geometry, current.path)) else current.base.figure
                show(geometry, current.base.copy(figure = figure, b = end.takeIf { type.hasEnd }), Handle.End(end), e)
            }
            is Drag.Change -> show(geometry, figureEditor.drag(current.base, current.handle, point, e.isShiftDown), current.handle, e)
            is Drag.Move -> {
                if (!current.isMoved && point.distance(current.start) < MIN_SIZE) return
                current.isMoved = true
                preview.clear()
                chosen(geometry).map { it.move(point.x - current.start.x, point.y - current.start.y) }.associateByTo(preview) { it.figure.id }
            }
            is Drag.Rotate -> {
                val degrees = figureEditor.turn(current.base, current.pivot, current.start, point, if (e.isShiftDown) 15.0 else 1.0)
                current.base.map { geometry.painter.rotate(it, current.pivot, degrees) }.associateByTo(preview) { it.figure.id }
            }
            is Drag.Select -> {
                val area = FigurePainter.rect(current.start, point)
                marquee = area
                selection.clear()
                selection.addAll(current.before)
                placed(geometry).filter { area.contains(geometry.painter.bounds(it)) }.mapTo(selection) { it.figure.id }
            }
            is Drag.Erase -> erase(point)
        }
        scrollRectToVisible(Rectangle(point.x.toInt(), point.y.toInt(), 1, 1))
        repaint()
    }

    private fun release(e: MouseEvent) {
        val current = drag ?: return
        val changed = preview.values.toList()
        val removed = erased.toSet()
        val isClick = Point2D.distance(e.x.toDouble(), e.y.toDouble(), current.start.x, current.start.y) < MIN_SIZE
        cancelDrag()
        repaint()
        when (current) {
            is Drag.Create -> {
                if (changed.isEmpty() || isClick && current.path.all { it.distance(current.start) < MIN_SIZE }) return
                val figure = changed.single()
                commit("Draw Figure", listOf(normalized(figure)))
                finishFigure(figure.figure.id)
                if (figure.type == FigureType.RECT || figure.type == FigureType.BUBBLE) ApplicationManager.getApplication().invokeLater {
                    if (!editor.isDisposed) placed(geometry()).firstOrNull { it.figure.id == figure.figure.id }?.let(::editLabel)
                }
            }
            is Drag.Change -> commit("Change Drawing", changed)
            is Drag.Rotate -> commit("Rotate Drawing", changed)
            is Drag.Move -> if (current.isMoved) {
                if (e.isAltDown) {
                    val copies = copies(changed)
                    commit("Duplicate Drawing", copies)
                    select(copies.map { it.figure.id })
                } else {
                    commit("Move Drawing", changed)
                }
            }
            is Drag.Select -> Unit
            is Drag.Erase -> delete(removed)
        }
    }

    /** Shows the changed figure and attaches the dragged end of an arrow. */
    private fun show(geometry: EditorGeometry, p: Placed, handle: Handle, e: MouseEvent) {
        var figure = p.figure
        bindingTarget = null
        if (p.type.isLinear && (handle is Handle.Start || handle is Handle.End)) {
            val isStart = handle is Handle.Start
            val other = if (isStart) figure.toShape else figure.fromShape
            val end = if (isStart) p.a else p.b!!
            val target = if (p.type == FigureType.ARROW && !e.isControlDown) {
                target(geometry, placed(geometry).filter { it.figure.id != figure.id }, end, other)
            } else null
            figure = if (isStart) figure.copy(fromShape = target) else figure.copy(toShape = target)
            bindingTarget = target
        }
        preview[figure.id] = p.copy(figure = figure)
    }

    /**
     * The figure an arrow gets attached to at the point. Frames around code have neither fill nor text,
     * and an arrow inside of one points to the code, so they catch arrows only by the border.
     */
    private fun target(geometry: EditorGeometry, figures: List<Placed>, point: Point2D, except: String?): String? = figures
        .filter { it.type.isTarget && it.figure.id != except }
        .filter { p ->
            val isSolid = p.figure.style.fill != null || p.figure.label != null
            geometry.painter.hits(p, point) || isSolid && geometry.painter.outline(p).contains(point)
        }
        .minByOrNull { p -> geometry.painter.bounds(p).let { it.width * it.height } }?.figure?.id

    private fun erase(point: Point2D) {
        val geometry = geometry()
        placed(geometry).filter { geometry.painter.hits(it, point) }.mapTo(erased) { it.figure.id }
    }

    private fun createText(point: Point2D.Double) {
        val label = DrawSettings.getInstance().label
        val top = Point2D.Double(point.x, point.y - label.size * editor.lineHeight / 2)
        ApplicationManager.getApplication().invokeLater { if (!editor.isDisposed) editLabel(Placed(newFigure(FigureType.TEXT), top, null)) }
    }

    private fun finishFigure(id: String) {
        if (DrawSettings.getInstance().keepTool || tool == Tool.CURVE) return
        setTool(Tool.SELECT)
        select(listOf(id))
    }

    private fun offsets(geometry: EditorGeometry, path: List<Point2D.Double>): List<Offset> = FigurePainter.simplify(path, 0.7)
        .map { Offset((it.x - path[0].x) / geometry.spaceWidth, (it.y - path[0].y) / geometry.lineHeight) }

    private fun normalized(p: Placed): Placed {
        if (!p.type.isBox) return p
        val r = FigurePainter.rect(p.a, p.b ?: p.a)
        return p.copy(a = Point2D.Double(r.x, r.y), b = Point2D.Double(r.maxX, r.maxY))
    }

    private inner class Mouse : MouseAdapter() {
        override fun mousePressed(e: MouseEvent) {
            pressedLink = if (SwingUtilities.isLeftMouseButton(e) && followsLinks(e)) linkAt(point(e)) else null
            if (tool == null || pressedLink != null) return
            requestFocusInWindow()
            if (SwingUtilities.isLeftMouseButton(e)) press(e, point(e))
        }

        override fun mouseDragged(e: MouseEvent) = drag(e, point(e))

        override fun mouseReleased(e: MouseEvent) {
            pressedLink?.let { pressed ->
                pressedLink = null
                if (pressed.area.contains(point(e))) links.follow(pressed.figure, pressed.link)
                return
            }
            if (SwingUtilities.isLeftMouseButton(e)) release(e)
        }

        override fun mouseMoved(e: MouseEvent) {
            val point = point(e)
            if (tool != Tool.SELECT) return
            val geometry = geometry()
            val isOver = geometry.painter.find(placed(geometry), point) != null
            val isLink = isOver && followsLinks(e) && linkAt(point) != null
            cursor = Cursor.getPredefinedCursor(if (isLink) Cursor.HAND_CURSOR else if (isOver) Cursor.MOVE_CURSOR else Cursor.DEFAULT_CURSOR)
        }

        /** While drawing, a plain click selects the figure. */
        private fun followsLinks(e: MouseEvent) = tool == null || tool == Tool.SELECT && (e.isControlDown || e.isMetaDown)

        private fun point(e: MouseEvent) = Point2D.Double(e.x.toDouble(), e.y.toDouble()).also { lastMouse = it }
    }

    override fun contains(x: Int, y: Int) = super.contains(x, y) && (tool != null || linkAt(Point2D.Double(x.toDouble(), y.toDouble())) != null)

    override fun getToolTipText(e: MouseEvent): String? = linkAt(Point2D.Double(e.x.toDouble(), e.y.toDouble()))?.let {
        val place = if (it.link.path.isEmpty()) "Line ${it.link.line}" else it.link.toString()
        val hint = if (tool == null) null else "Ctrl+Click to open"
        listOfNotNull(place, it.figure.linkCode[it.link], hint).joinToString("<br>", "<html>", "</html>", transform = StringUtil::escapeXmlEntities)
    }

    private fun linkAt(point: Point2D): LinkArea? = linkAreas.lastOrNull { it.area.contains(point) }

    private fun repaintIfNeeded() {
        if (model.figures.isNotEmpty()) repaint()
    }

    private fun fitEditor() {
        val content = editor.contentComponent
        // After an edit the editor shrinks its area to the width of the text, which would cut the drawings off.
        val visible = editor.scrollingModel.visibleArea
        if (content.width < visible.width || content.height < visible.height) {
            content.setSize(maxOf(content.width, visible.width), maxOf(content.height, visible.height))
        }
        setBounds(0, 0, content.width, content.height)
    }

    /** Lets the editor scroll to the figures to the right of the longest line. */
    private fun fitFigures() {
        if (editor.document.isInBulkUpdate) return
        val geometry = geometry()
        val right = placed(geometry).maxOfOrNull { geometry.painter.paintedBounds(it).maxX } ?: 0.0
        val textWidth = editor.contentComponent.preferredSize.width - editor.settings.additionalColumnsCount * geometry.spaceWidth
        val columns = maxOf(ownColumns, ceil((right - textWidth) / geometry.spaceWidth).toInt() + 2)
        if (columns != editor.settings.additionalColumnsCount) editor.settings.additionalColumnsCount = columns
    }

    // Painting

    override fun paintComponent(g: Graphics) {
        if (model.figures.isEmpty() && preview.isEmpty() && marquee == null) {
            linkAreas = emptyList()
            return
        }
        if (editor.isDisposed || editor.document.isInBulkUpdate) return
        val g2 = g.create() as Graphics2D
        try {
            ApplicationManager.getApplication().runReadAction { paintFigures(g2) }
        } finally {
            g2.dispose()
        }
    }

    private fun paintFigures(g: Graphics2D) {
        val geometry = geometry()
        val painter = geometry.painter
        val clip = g.clipBounds ?: bounds
        val placed = placed(geometry)
        // In the reverse order, so that links in a text precede the link of the whole figure.
        linkAreas = placed.flatMap { p -> painter.linkAreas(p).asReversed().map { (area, link) -> LinkArea(area, p.figure, link) } }
        placed.filter { painter.paintedBounds(it).intersects(clip) }.forEach { painter.paint(g, it) }
        if (tool == null) return

        g.color = SELECTION
        g.stroke = BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1f, floatArrayOf(4f, 4f), 0f)
        for (p in placed) {
            if (p.figure.id != bindingTarget && (p.figure.id !in selection || p.type.isLinear && selection.size == 1)) continue
            g.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING, if (p.figure.angle == 0.0) RenderingHints.VALUE_ANTIALIAS_OFF else RenderingHints.VALUE_ANTIALIAS_ON,
            )
            g.draw(painter.frame(p, 4.0))
        }
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        marquee?.let(g::draw)
        g.stroke = BasicStroke(1f)
        val chosen = placed.filter { it.figure.id in selection }
        if (chosen.isEmpty() || drag is Drag.Move || drag is Drag.Rotate || drag is Drag.Select) return
        val figureEditor = FigureEditor(painter)
        val round = figureEditor.rotationHandle(chosen).let { Ellipse2D.Double(it.x - 4.5, it.y - 4.5, 9.0, 9.0) }
        val squares = chosen.singleOrNull()?.let(figureEditor::handles).orEmpty()
            .map { Rectangle2D.Double(it.point.x - 3.5, it.point.y - 3.5, 7.0, 7.0) }
        for (handle in squares + round) {
            g.color = editor.backgroundColor
            g.fill(handle)
            g.color = SELECTION
            g.draw(handle)
        }
    }

    companion object {
        val KEY = DataKey.create<DrawOverlay>("codedraw.overlay")
        private const val MIN_SIZE = 4.0
        private const val HANDLE_REACH = 7.0
        private val SELECTION = JBColor(0x3574F0, 0x548AF7)

        /** Ends of figures that are not tied to the text yet. */
        private val NOWHERE = CellPoint(1, 1, 0.0, 0.0)
    }
}
