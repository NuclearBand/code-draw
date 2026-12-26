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
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.FoldingListener
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import io.github.tr0st.codedraw.core.Align
import io.github.tr0st.codedraw.core.CellPoint
import io.github.tr0st.codedraw.core.DrawFormat
import io.github.tr0st.codedraw.core.Figure
import io.github.tr0st.codedraw.core.FigurePainter
import io.github.tr0st.codedraw.core.FigureType
import io.github.tr0st.codedraw.core.Label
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
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.AffineTransform
import java.awt.geom.Ellipse2D
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import java.util.Collections
import javax.swing.JComponent
import javax.swing.SwingUtilities
import javax.swing.ToolTipManager
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.roundToInt

enum class Tool(val figure: FigureType? = null) {
    HAND, SELECT, RECT(FigureType.RECT), DIAMOND(FigureType.DIAMOND), ELLIPSE(FigureType.ELLIPSE), ARROW(FigureType.ARROW),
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
    private var islands: DrawIslands? = null
    val hasPanels get() = islands != null
    var switch: PanelSwitch? = null
        private set
    private var typing: TextTyping? = null
    val isTyping get() = typing != null

    /** While it is pressed, the mouse scrolls the code. */
    private var isSpacePressed = false
    private var isDisposed = false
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
        addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) = space(e, true)
            override fun keyReleased(e: KeyEvent) = space(e, false)
        })
        addFocusListener(object : FocusAdapter() {
            override fun focusLost(e: FocusEvent) {
                isSpacePressed = false
            }
        })
        editor.addPropertyChangeListener({ if (it.propertyName == EditorEx.PROP_FONT_SIZE) islands?.refresh() }, lifetime)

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
        isDisposed = true
        setTool(null)
        updatePanels()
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

    /** Starts drawing if the file with drawings is all right. */
    fun draw(value: Tool) {
        val error = model.error
        if (error == null) setTool(value) else notifyError(project, "Cannot read ${model.drawFileName}, drawing is off so as not to overwrite it: $error")
    }

    fun setTool(value: Tool?) {
        if (typing != null) finishTyping()
        if (tool == value) return
        val hadFocus = isFocusOwner
        tool = value
        cancelDrag()
        if (value != Tool.SELECT) selection.clear()
        updateCursor()
        updatePanels()
        if (value != null) requestFocusInWindow() else if (hadFocus) editor.contentComponent.requestFocusInWindow()
        repaint()
    }

    private fun updateCursor() {
        cursor = Cursor.getPredefinedCursor(
            when {
                tool == null -> Cursor.HAND_CURSOR // Only links take the mouse.
                tool == Tool.HAND || isSpacePressed -> Cursor.HAND_CURSOR
                tool == Tool.SELECT -> Cursor.DEFAULT_CURSOR
                tool == Tool.TEXT -> Cursor.TEXT_CURSOR
                else -> Cursor.CROSSHAIR_CURSOR
            },
        )
    }

    private fun space(e: KeyEvent, isPressed: Boolean) {
        if (e.keyCode != KeyEvent.VK_SPACE || tool == null) return
        e.consume()
        if (isSpacePressed == isPressed) return
        isSpacePressed = isPressed
        updateCursor()
    }

    /** Keys go to the text being typed or to the drawing. */
    fun focus() {
        typing?.focus() ?: requestFocusInWindow()
    }

    /** The panels are shown while drawing, and pinned tools are always shown unless they are collapsed. */
    fun updatePanels() {
        val settings = DrawSettings.getInstance()
        val fileEditor = fileEditor()
        val hasPlace = fileEditor != null && !isDisposed
        val isNeeded = tool != null || settings.isPinned && !settings.isCollapsed && hasPlace
        if (isNeeded && islands == null) islands = DrawIslands(this).also { it.show(fileEditor) }
        if (!isNeeded) {
            islands?.dispose(fileEditor)
            islands = null
        }
        if (hasPlace && settings.isSwitchShown) {
            if (switch == null) switch = PanelSwitch(this).also { it.attach() }
        } else {
            switch?.detach()
            switch = null
        }
        switch?.repaint()
        islands?.refresh()
    }

    /** Shows the tools or hides them. */
    fun switchPanels() {
        val settings = DrawSettings.getInstance()
        settings.isCollapsed = hasPanels
        if (hasPanels) setTool(null) else if (!settings.isPinned) draw(Tool.SELECT)
        DrawingManager.updatePanels()
    }

    /** Hide only this editor's overlay. The tools stay open and the code takes input until drawings are shown again. */
    fun toggleDrawings() {
        if (isVisible) {
            finishTyping()
            cancelDrag()
            pressedLink = null
            linkAreas = emptyList()
        }
        isVisible = !isVisible
        if (tool != null) {
            if (isVisible) requestFocusInWindow() else editor.contentComponent.requestFocusInWindow()
        }
        updatePanels()
    }

    private fun fileEditor() = if (project.isDisposed) null else
        FileEditorManager.getInstance(project).getAllEditors(model.file).firstOrNull { it is TextEditor && it.editor === editor }

    fun figuresChanged() {
        selection.retainAll { model.find(it) != null }
        islands?.refresh()
        ApplicationManager.getApplication().invokeLater(::fitFigures) { editor.isDisposed || project.isDisposed }
        repaint()
    }

    // What is selected

    val selected: List<Figure> get() = selection.mapNotNull { model.find(it)?.data }

    /** Figures whose properties are shown: the edited one, the selected ones or the one to be drawn next. */
    val subject: List<Figure>
        get() {
            typing?.let { return listOf(it.placed.figure) }
            if (selection.isNotEmpty()) return selected
            val type = tool?.figure ?: return emptyList()
            return listOf(newFigure(type).copy(label = DrawSettings.getInstance().labelFor(type).takeIf { type == FigureType.TEXT }))
        }

    fun select(ids: Collection<String>) {
        selection.clear()
        selection.addAll(ids)
        islands?.refresh()
        repaint()
    }

    fun selectAll() {
        setTool(Tool.SELECT)
        select(placed(geometry()).map { it.figure.id })
    }

    /**
     * Cancels the current action, then the tool, then the selection.
     * Like in Excalidraw, it never ends the drawing, otherwise the next key of a tool would be typed into the code.
     */
    fun escape() = when {
        drag != null -> {
            cancelDrag()
            repaint()
        }
        tool != Tool.SELECT -> setTool(Tool.SELECT)
        else -> select(emptyList())
    }

    // Changes of selected figures

    /** Changes how figures look but not where they are, except that a box grows to [fit] its text. */
    private fun restyle(name: String, ids: Set<String>, fit: Boolean = false, change: (Figure) -> Figure) {
        val geometry = geometry()
        val figureEditor = FigureEditor(geometry.painter)
        preview.clear()
        model.update(name, model.figures.map { figure ->
            if (figure.id !in ids || figure.data.type == null) return@map figure
            val data = change(figure.data)
            if (data == figure.data) return@map figure
            val changed = LiveFigure(data, figure.from, figure.to)
            val place = (if (fit) geometry.place(changed) else null) ?: return@map changed
            val fitted = figureEditor.fit(place)
            if (fitted === place) changed
            else LiveFigure(fitted.figure, if (fitted.a == place.a) figure.from else geometry.toAnchor(fitted.a), geometry.toAnchor(fitted.b!!))
        })
        islands?.refresh()
        repaint()
    }

    private fun restyle(name: String, fit: Boolean = false, change: (Figure) -> Figure) {
        val current = typing
        if (current == null) return restyle(name, selection.toSet(), fit, change)
        current.change(change)
        islands?.refresh()
    }

    /** Applies the style to the selected figures and to those drawn later. */
    fun changeStyle(change: (Style) -> Style) {
        val settings = DrawSettings.getInstance()
        settings.style = change(settings.style)
        restyle("Change Drawing Style") { it.copy(style = change(it.style)) }
    }

    /** Shows the selected figures with the style until it is applied by [changeStyle]. */
    fun previewStyle(change: (Style) -> Style) {
        for (p in placed(geometry())) if (p.figure.id in selection) preview[p.figure.id] = p.copy(figure = p.figure.copy(style = change(p.figure.style)))
        repaint()
    }

    /** The color of the border and of the text, as long as they are the same. */
    fun changeColor(color: Color) {
        val settings = DrawSettings.getInstance()
        if (settings.label.color == settings.style.color) settings.label = settings.label.copy(color = color)
        settings.style = settings.style.copy(color = color)
        restyle("Change Drawing Color") { data ->
            val label = data.label?.let { if (it.color == data.style.color || data.type == FigureType.TEXT) it.copy(color = color) else it }
            data.copy(style = data.style.copy(color = color), label = label)
        }
    }

    /** Applies the change to the texts of the selected figures and to those typed later. */
    fun changeLabel(change: (Label) -> Label) {
        val settings = DrawSettings.getInstance()
        val used = change(settings.label)
        // Texts and arrows have their own alignment, which boxes should not inherit.
        settings.label = if (subject.all { it.type?.isBox == true }) used else used.copy(align = settings.label.align, valign = settings.label.valign)
        restyle("Change Drawing Text", fit = true) { it.copy(label = it.label?.let(change)) }
    }

    private var copiedStyle: Figure? = null

    fun copyStyle() {
        copiedStyle = selected.firstOrNull()
    }

    fun pasteStyle() {
        val source = copiedStyle ?: return
        restyle("Paste Drawing Style", fit = true) { data ->
            val font = source.label
            val style = source.style.let { if (data.type?.isBox == true) it else it.copy(fill = data.style.fill) }
            data.copy(
                style = style.copy(startHead = data.style.startHead, endHead = data.style.endHead),
                label = data.label?.let { if (font == null) it.copy(color = style.color) else it.copy(font = font.font, size = font.size, color = font.color) },
            )
        }
    }

    fun editLink() {
        val figure = selected.singleOrNull() ?: return
        val dialog = LinkDialog(this, links, figure.link)
        if (dialog.showAndGet() && !editor.isDisposed) restyle("Change Drawing Link", setOf(figure.id)) { links.prepare(it.copy(link = dialog.link)) }
        requestFocusInWindow()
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

    fun flipSelected(isHorizontal: Boolean) {
        val geometry = geometry()
        val figures = chosen(geometry).ifEmpty { return }
        val pivot = geometry.painter.pivot(figures)
        commit("Flip Drawing", figures.map { normalized(geometry.painter.flip(it, pivot, isHorizontal)) })
    }

    /** One step to the front or to the back. */
    fun shiftSelected(toFront: Boolean) {
        val figures = model.figures.toMutableList()
        val step = if (toFront) 1 else -1
        for (i in if (toFront) figures.indices.reversed() else figures.indices) {
            val next = i + step
            if (figures[i].id in selection && next in figures.indices && figures[next].id !in selection) Collections.swap(figures, i, next)
        }
        model.update("Reorder Drawings", figures)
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
        placed(geometry()).firstOrNull { it.figure.id == id }?.let { startTyping(it) }
    }

    /** Lets the text of the figure, which may be a new one, be typed in its place. */
    fun startTyping(p: Placed) {
        finishTyping()
        if (p.type == FigureType.CURVE || model.error != null) return
        val label = p.figure.label ?: DrawSettings.getInstance().labelFor(p.type)
        typing = TextTyping(this, p.copy(figure = p.figure.copy(label = label)), model.find(p.figure.id) == null).also { it.start() }
        typed()
        islands?.refresh()
    }

    /** Shows what has been typed so far. */
    fun typed() {
        val current = typing ?: return
        val painter = painter()
        preview[current.id] = current.placed
        current.placeArea(painter)?.let(::scrollRectToVisible)
        repaint()
    }

    fun finishTyping() {
        val current = typing ?: return
        val result = current.result
        val hadFocus = current.isFocused
        typing = null
        preview.remove(current.id)
        current.dispose()
        if (hadFocus) requestFocusInWindow()
        val figure = links.prepare(result.figure)
        when {
            figure.label != null && current.isNew -> commit("Draw Text", listOf(result.copy(figure = figure)))
            figure.label != null || figure.type != FigureType.TEXT ->
                restyle("Change Drawing Text", setOf(figure.id), fit = true) { it.copy(style = figure.style, label = figure.label, linkCode = figure.linkCode) }
            !current.isNew -> delete(setOf(figure.id))
        }
        if (current.isNew) finishFigure(figure.id)
        islands?.refresh()
        repaint()
    }

    fun painter() = geometry().painter

    private fun geometry() = EditorGeometry(editor)

    /** Visible figures the way they are painted now. */
    private fun placed(geometry: EditorGeometry): List<Placed> {
        val known = model.figures.mapNotNull { preview[it.id] ?: geometry.place(it) }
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

            /** The line is being drawn by two clicks and follows the mouse between them. */
            var isLoose = false
        }

        class Move(start: Point2D.Double) : Drag(start) {
            var isMoved = false
        }

        class Rotate(start: Point2D.Double, val base: List<Placed>, val pivot: Point2D.Double) : Drag(start)
        class Change(start: Point2D.Double, val base: Placed, val handle: Handle) : Drag(start)
        class Scale(start: Point2D.Double, val base: List<Placed>, val area: Rectangle2D, val handle: Handle.Side) : Drag(start)
        class Type(start: Point2D.Double) : Drag(start)

        /** Scrolls the code: [mouse] is on the screen, since the overlay moves. */
        class Pan(start: Point2D.Double, val mouse: Point, val scroll: Point) : Drag(start)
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
        if (tool == Tool.HAND || isSpacePressed || SwingUtilities.isMiddleMouseButton(e)) {
            val area = editor.scrollingModel.visibleArea
            drag = Drag.Pan(point, e.locationOnScreen, area.location)
            return
        }
        typing?.let {
            if (it.press(e, point)) {
                drag = Drag.Type(point)
                return
            }
            finishTyping()
        }
        if ((drag as? Drag.Create)?.isLoose == true) return drag(e, point)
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
                val isRotation = figureEditor.rotationHandle(chosen)?.let { it.distance(point) <= FigureEditor.REACH } == true
                val single = selection.singleOrNull()?.let { id -> placed.firstOrNull { it.figure.id == id } }
                val handle = single?.let { figureEditor.handleAt(it, point) }
                val area = if (chosen.size > 1) figureEditor.area(chosen) else null
                val corner = area?.let { figureEditor.nearest(figureEditor.corners(it), point) }
                val figure = geometry.painter.find(placed, point)
                when {
                    e.clickCount == 2 -> if (figure != null) startTyping(figure) else createText(point)
                    isRotation -> drag = Drag.Rotate(point, chosen, geometry.painter.pivot(chosen))
                    handle != null -> drag = Drag.Change(point, single, handle)
                    corner != null -> drag = Drag.Scale(point, chosen, area, corner)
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
        islands?.refresh()
        repaint()
    }

    private fun drag(e: MouseEvent, point: Point2D.Double) {
        val current = drag ?: return
        if (current is Drag.Pan) {
            val scrolling = editor.scrollingModel
            scrolling.disableAnimation()
            scrolling.scroll(current.scroll.x + current.mouse.x - e.xOnScreen, current.scroll.y + current.mouse.y - e.yOnScreen)
            scrolling.enableAnimation()
            return
        }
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
            is Drag.Change -> show(geometry, figureEditor.drag(current.base, current.handle, follow(point, current.start, current.handle), e.isShiftDown), current.handle, e)
            is Drag.Scale -> figureEditor.scale(current.base, current.area, current.handle, follow(point, current.start, current.handle))
                .associateByTo(preview) { it.figure.id }
            is Drag.Type -> typing?.drag(point)
            is Drag.Pan -> Unit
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

    /** The handle may be caught not exactly at its point. */
    private fun follow(point: Point2D.Double, start: Point2D.Double, handle: Handle) =
        Point2D.Double(point.x + handle.origin.x - start.x, point.y + handle.origin.y - start.y)

    private fun release(e: MouseEvent) {
        val current = drag ?: return
        if (current is Drag.Pan || current is Drag.Type) {
            drag = null
            return
        }
        if (current is Drag.Create && current.base.type.isConnector && !current.isLoose && current.path.all { it.distance(current.start) < MIN_SIZE }) {
            current.isLoose = true
            return
        }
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
            }
            is Drag.Scale -> commit("Resize Drawings", changed)
            is Drag.Type, is Drag.Pan -> Unit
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
            is Drag.Select -> if (isClick && !e.isShiftDown && DrawSettings.getInstance().isPinned) editCode(e.point)
            is Drag.Erase -> delete(removed)
        }
    }

    /** With the tools always at hand, a click past the figures is enough to go on with the code. */
    private fun editCode(point: Point) {
        setTool(null)
        editor.selectionModel.removeSelection()
        editor.caretModel.removeSecondaryCarets()
        editor.caretModel.moveToVisualPosition(editor.xyToVisualPosition(point))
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
        startTyping(Placed(newFigure(FigureType.TEXT), Point2D.Double(point.x, point.y - label.size * editor.lineHeight / 2), null))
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
            focus()
            if (SwingUtilities.isRightMouseButton(e)) selectForMenu(point(e)) else press(e, point(e))
            showMenu(e)
        }

        override fun mouseDragged(e: MouseEvent) = drag(e, point(e))

        override fun mouseReleased(e: MouseEvent) {
            pressedLink?.let { pressed ->
                pressedLink = null
                if (pressed.area.contains(point(e))) links.follow(pressed.figure, pressed.link)
                return
            }
            if (!SwingUtilities.isRightMouseButton(e)) release(e)
            showMenu(e)
        }

        /** Some systems open menus when the button is pressed, others when it is released. */
        private fun showMenu(e: MouseEvent) {
            if (e.isPopupTrigger && tool != null) islands?.showMenu(e.point)
        }

        private fun selectForMenu(point: Point2D.Double) {
            finishTyping()
            cancelDrag()
            setTool(Tool.SELECT)
            val geometry = geometry()
            val id = geometry.painter.find(placed(geometry), point)?.figure?.id
            if (id == null) select(emptyList()) else if (id !in selection) select(listOf(id))
        }

        override fun mouseMoved(e: MouseEvent) {
            val point = point(e)
            if ((drag as? Drag.Create)?.isLoose == true) return drag(e, point)
            if (tool == Tool.SELECT && !isSpacePressed) cursor = Cursor.getPredefinedCursor(cursorAt(e, point))
        }

        private fun cursorAt(e: MouseEvent, point: Point2D.Double): Int {
            val geometry = geometry()
            val placed = placed(geometry)
            val figureEditor = FigureEditor(geometry.painter)
            val chosen = placed.filter { it.figure.id in selection }
            val handle = when {
                isTyping || chosen.isEmpty() -> null
                figureEditor.rotationHandle(chosen)?.let { it.distance(point) <= FigureEditor.REACH } == true -> return Cursor.HAND_CURSOR
                chosen.size == 1 -> figureEditor.handleAt(chosen[0], point)
                else -> figureEditor.nearest(figureEditor.corners(figureEditor.area(chosen)), point)
            }
            if (handle is Handle.Side) return resizeCursor(handle, chosen.singleOrNull()?.figure?.angle ?: 0.0)
            if (handle != null) return Cursor.HAND_CURSOR
            return when {
                geometry.painter.find(placed, point) == null -> Cursor.DEFAULT_CURSOR
                followsLinks(e) && linkAt(point) != null -> Cursor.HAND_CURSOR
                else -> Cursor.MOVE_CURSOR
            }
        }

        /** The side the handle is on now, if the figure is turned. */
        private fun resizeCursor(handle: Handle.Side, angle: Double): Int {
            val direction = Math.toDegrees(atan2(handle.hy - 0.5, handle.hx - 0.5)) + angle
            return RESIZE_CURSORS[Math.floorMod((direction / 45).roundToInt(), 8)]
        }

        /** While drawing, a plain click selects the figure. */
        private fun followsLinks(e: MouseEvent) = tool == null || tool == Tool.SELECT && (e.isControlDown || e.isMetaDown)

        private fun point(e: MouseEvent) = Point2D.Double(e.x.toDouble(), e.y.toDouble()).also { lastMouse = it }
    }

    override fun contains(x: Int, y: Int) = isVisible && super.contains(x, y) && (tool != null || linkAt(Point2D.Double(x.toDouble(), y.toDouble())) != null)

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
        if (!isVisible || model.figures.isEmpty() && preview.isEmpty() && marquee == null) {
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
        for (p in placed) {
            if (!painter.paintedBounds(p).intersects(clip)) continue
            val style = p.figure.style
            // What is about to be erased fades.
            val shown = if (p.figure.id in erased) p.copy(figure = p.figure.copy(style = style.copy(opacity = style.opacity / 5))) else p
            painter.paint(g, shown, isEdited = p.figure.id == typing?.id)
        }
        if (tool == null) return

        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        typing?.paint(g, painter)
        placed.firstOrNull { it.figure.id == bindingTarget }?.let { target ->
            g.color = translucent(0x60)
            g.stroke = BasicStroke(6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.draw(painter.outline(target))
        }
        marquee?.let {
            g.color = translucent(0x14)
            g.fill(it)
            g.color = Look.ACCENT
            g.stroke = BasicStroke(1f)
            g.draw(it)
        }
        if (!isTyping) paintSelection(g, painter, placed.filter { it.figure.id in selection })
    }

    private fun paintSelection(g: Graphics2D, painter: FigurePainter, chosen: List<Placed>) {
        if (chosen.isEmpty()) return
        val figureEditor = FigureEditor(painter)
        g.color = Look.ACCENT
        g.stroke = BasicStroke(1f)
        chosen.filter { chosen.size > 1 || !it.type.isLinear }.forEach { g.draw(painter.frame(it, FigureEditor.FRAME)) }
        val area = if (chosen.size > 1) figureEditor.area(chosen) else null
        if (area != null) {
            g.stroke = BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1f, floatArrayOf(2f, 2f), 0f)
            val margin = FigureEditor.FRAME
            g.draw(Rectangle2D.Double(area.x - margin, area.y - margin, area.width + margin * 2, area.height + margin * 2))
            g.stroke = BasicStroke(1f)
        }
        if (drag is Drag.Move || drag is Drag.Rotate || drag is Drag.Select) return

        val handles = if (area != null) figureEditor.corners(area) else figureEditor.handles(chosen[0])
        val shapes = handles.map { handle ->
            val (x, y) = handle.point.x to handle.point.y
            when (handle) {
                is Handle.Side -> {
                    val square = RoundRectangle2D.Double(x - 4, y - 4, 8.0, 8.0, 4.0, 4.0)
                    val angle = if (area == null) chosen[0].figure.angle else 0.0
                    AffineTransform.getRotateInstance(Math.toRadians(angle), x, y).createTransformedShape(square)
                }
                is Handle.Middle -> Ellipse2D.Double(x - 4, y - 4, 8.0, 8.0)
                else -> Ellipse2D.Double(x - 5, y - 5, 10.0, 10.0)
            }
        } + listOfNotNull(figureEditor.rotationHandle(chosen)?.let { Ellipse2D.Double(it.x - 4, it.y - 4, 8.0, 8.0) })
        for ((i, shape) in shapes.withIndex()) {
            val isMiddle = handles.getOrNull(i) is Handle.Middle
            g.color = if (isMiddle) translucent(0xA0) else editor.backgroundColor
            g.fill(shape)
            g.color = Look.ACCENT
            if (!isMiddle) g.draw(shape)
        }
    }

    private fun translucent(alpha: Int) = Color(Look.ACCENT.red, Look.ACCENT.green, Look.ACCENT.blue, alpha)

    // The size of the text of the editor, with which the drawing scales

    val zoom: Int get() = (editor.colorsScheme.editorFontSize2D / EditorColorsManager.getInstance().globalScheme.editorFontSize2D * 100).roundToInt()

    /** Null returns the usual size. */
    fun changeZoom(step: Int?) {
        val usual = EditorColorsManager.getInstance().globalScheme.editorFontSize
        editor.setFontSize(if (step == null) usual else (editor.colorsScheme.editorFontSize + step).coerceIn(4, 100))
        islands?.refresh()
    }

    val canUndo: Boolean get() = fileEditor()?.let { UndoManager.getInstance(project).isUndoAvailable(it) } == true
    val canRedo: Boolean get() = fileEditor()?.let { UndoManager.getInstance(project).isRedoAvailable(it) } == true

    companion object {
        val KEY = DataKey.create<DrawOverlay>("codedraw.overlay")
        private const val MIN_SIZE = 4.0

        /** From the right side clockwise. */
        private val RESIZE_CURSORS = intArrayOf(
            Cursor.E_RESIZE_CURSOR, Cursor.SE_RESIZE_CURSOR, Cursor.S_RESIZE_CURSOR, Cursor.SW_RESIZE_CURSOR,
            Cursor.W_RESIZE_CURSOR, Cursor.NW_RESIZE_CURSOR, Cursor.N_RESIZE_CURSOR, Cursor.NE_RESIZE_CURSOR,
        )

        /** Ends of figures that are not tied to the text yet. */
        private val NOWHERE = CellPoint(1, 1, 0.0, 0.0)
    }
}
