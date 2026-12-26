package io.github.tr0st.codedraw

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBLabel
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import java.awt.AlphaComposite
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.JLayeredPane
import javax.swing.JPanel
import javax.swing.SwingConstants

private fun drawingsButton(overlay: DrawOverlay, size: () -> Dimension) = IslandButton(
    "Show or hide drawings in this editor", icon = { Look.icon(if (overlay.isVisible) "eye" else "eye-off") },
    buttonSize = size, base = null, isOn = { !overlay.isVisible },
) { overlay.toggleDrawings() }

/**
 * Panels of the drawing mode, arranged like in Excalidraw: tools at the top, zoom and undo at the bottom, properties at the side.
 * The tools do not cover the code, since the first lines could not be scrolled out from under them.
 * The properties are at the right, where there is usually no code.
 * Pinned tools take less place and stay when the code is edited, the other panels are only for drawing.
 */
class DrawIslands(private val overlay: DrawOverlay) {
    private val editor = overlay.editor
    private val commands = DrawCommands(overlay)
    private val strip = Strip()
    private val properties = PropertiesPanel(overlay, commands)
    private val layer = Layer()
    private val pane = editor.scrollPane.parent as? JLayeredPane

    fun show(fileEditor: FileEditor?) {
        if (fileEditor != null) FileEditorManager.getInstance(overlay.project).addTopComponent(fileEditor, strip)
    }

    fun dispose(fileEditor: FileEditor?) {
        commands.dispose()
        if (fileEditor != null) FileEditorManager.getInstance(overlay.project).removeTopComponent(fileEditor, strip)
        showLayer(false)
    }

    private fun showLayer(isShown: Boolean) {
        if (isShown == (layer.parent != null)) return
        if (isShown) pane?.add(layer, Integer.valueOf(LAYER) as Any) else pane?.remove(layer)
        pane?.repaint()
    }

    /** Shows the current tool and the properties of what is selected. */
    fun refresh() {
        strip.refresh()
        val drawing = overlay.tool != null && overlay.isVisible
        showLayer(drawing)
        if (!drawing) return
        properties.refresh()
        layer.setBounds(0, 0, 0, 0)
        layer.doLayout()
        layer.validate()
        layer.repaint()
    }

    fun showMenu(point: Point) = commands.showMenu(point)

    private fun button(command: DrawCommands.Command, icon: String, size: Dimension = Dimension(36, 36), isUsable: () -> Boolean = { true }, action: () -> Unit) =
        IslandButton(command.title, icon = Look.icon(icon).let { { it } }, shortcut = command.shortcut, buttonSize = { size }, base = null, isUsable = isUsable) { action() }

    /** The panel with tools above the code. */
    private inner class Strip : JPanel(null) {
        private val isPinned get() = DrawSettings.getInstance().isPinned
        private var buttonWidth = 36
        private val buttonSize = { Dimension(buttonWidth, if (isPinned) 28 else 36) }
        private val eye = drawingsButton(overlay, buttonSize)
        private val buttons = ArrayList<JComponent>()
        private val tools = Island(row(0, *parts()), 4)
        private val hint = JBLabel("", SwingConstants.CENTER).apply {
            foreground = Look.FAINT
            font = JBFont.label().deriveFont(JBUIScale.scale(12f))
        }
        private val done = IslandButton(
            commands.finish.title, text = { "Done" }, shortcut = commands.finish.shortcut, buttonSize = { Dimension(56, if (isPinned) 24 else 34) }, isPrimary = true,
        ) { overlay.setTool(null) }
        private val pin = IslandButton(
            "Keep the tools while the code is edited", icon = Look.icon("pin").let { { it } }, buttonSize = { if (isPinned) Dimension(28, 28) else Dimension(34, 34) },
            base = null, isOn = { isPinned },
        ) { commands.togglePin() }

        init {
            isOpaque = true
            listOf(tools, hint, done, pin).forEach(::add)
        }

        private fun parts(): Array<JComponent> {
            val settings = DrawSettings.getInstance()
            val keep = IslandButton(
                commands.keepTool.title, icon = { Look.icon(if (settings.keepTool) "lock" else "lock-open") }, shortcut = commands.keepTool.shortcut,
                buttonSize = buttonSize, base = null, isOn = { settings.keepTool },
            ) { commands.toggleKeepTool() }
            val tools = commands.tools.map { (tool, command) ->
                val icon = Look.icon(ICONS.getValue(tool))
                IslandButton(
                    command.title, icon = { icon }, key = command.shortcut.take(1).takeIf { tool != Tool.HAND }, shortcut = command.shortcuts, buttonSize = buttonSize, base = null,
                    isOn = { overlay.isVisible && overlay.tool == tool },
                ) {
                    if (!overlay.isVisible) overlay.toggleDrawings()
                    overlay.draw(tool)
                }
            }
            buttons.add(eye)
            buttons.add(keep)
            buttons.addAll(tools)
            // Excalidraw has no braces and bubbles, so they are apart.
            return arrayOf(eye, keep, Divider(24), *tools.take(10).toTypedArray(), Divider(24), *tools.drop(10).toTypedArray())
        }

        override fun getBackground(): Color = editor.backgroundColor
        override fun getPreferredSize() = Dimension(
            100, if (isPinned) JBUIScale.scale(35) else tools.preferredSize.height + hint.preferredSize.height + JBUIScale.scale(4),
        )

        override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
            fitButtons(width)
            super.setBounds(x, y, width, height)
        }

        /** Narrower buttons for a narrow editor. */
        private fun fitButtons(width: Int) {
            val end = done.preferredSize.width + pin.preferredSize.width + JBUIScale.scale(18)
            val count = buttons.count { it.isVisible }
            val fitting = if (isPinned) {
                ((width - end - JBUIScale.scale(18)) / count / JBUIScale.scale(1f)).toInt().coerceIn(20, 30)
            } else {
                if (width < JBUIScale.scale(count * 36 + 40) + end * 2) 27 else 36
            }
            if (fitting == buttonWidth) return
            buttonWidth = fitting
            buttons.forEach { it.invalidate() }
        }

        override fun doLayout() {
            val gap = JBUIScale.scale(6)
            val size = tools.preferredSize
            val doneSize = done.preferredSize
            val pinSize = pin.preferredSize
            val pinX = width - pinSize.width - gap
            val doneX = pinX - doneSize.width - gap
            val hintHeight = hint.preferredSize.height
            if (isPinned) {
                fun middle(part: Dimension) = (height - 1 - part.height) / 2
                val left = JBUIScale.scale(4)
                tools.setBounds(left, middle(size), size.width, size.height)
                pin.setBounds(pinX, middle(pinSize), pinSize.width, pinSize.height)
                done.setBounds(doneX, middle(doneSize), doneSize.width, doneSize.height)
                val hintX = left + size.width + gap * 2
                hint.setBounds(hintX, (height - 1 - hintHeight) / 2, maxOf(0, doneX - gap - hintX), hintHeight)
                return
            }
            tools.setBounds(minOf((width - size.width) / 2, doneX - size.width).coerceAtLeast(0), 0, size.width, size.height)
            if (size.width <= doneX) {
                done.setBounds(doneX, (size.height - doneSize.height) / 2, doneSize.width, doneSize.height)
                pin.setBounds(pinX, (size.height - pinSize.height) / 2, pinSize.width, pinSize.height)
                hint.setBounds(0, size.height, width, hintHeight)
            } else {
                // In a narrow editor there is only a place beside the hint.
                done.setBounds(doneX, size.height, doneSize.width, height - size.height)
                pin.setBounds(pinX, size.height, pinSize.width, height - size.height)
                hint.setBounds(0, size.height, doneX, hintHeight)
            }
        }

        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            if (!isPinned) return
            g.color = Look.LINE
            g.fillRect(0, height - 1, width, 1)
        }

        fun refresh() {
            // Keep the eye on the strip when the corner buttons are turned off in Tools.
            val showEye = !DrawSettings.getInstance().isSwitchShown
            if (tools.isFlat != isPinned || eye.isVisible != showEye) {
                eye.isVisible = showEye
                tools.isFlat = isPinned
                hint.horizontalAlignment = if (isPinned) SwingConstants.LEFT else SwingConstants.CENTER
                fitButtons(width)
                (buttons + done + pin).forEach { it.invalidate() }
                revalidate()
            }
            done.isVisible = overlay.tool != null
            // A blank hint keeps the height.
            hint.text = hint().ifEmpty { " " }
            repaint()
        }

        private fun hint(): String {
            val single = overlay.selected.singleOrNull()
            return when {
                !overlay.isVisible -> "Drawings are hidden. Click the eye or pick a tool to show them"
                overlay.tool == null -> ""
                overlay.isTyping -> "Esc or Ctrl+Enter to finish the text. A link: path/File.cs:42 or [title](path/File.cs:42)"
                overlay.tool == Tool.HAND -> "Drag to scroll the code"
                overlay.tool == Tool.ERASER -> "Drag over what is to be erased"
                overlay.tool == Tool.TEXT -> "Click where the text is to be. With the selection tool, a double click does the same"
                overlay.tool == Tool.LINE || overlay.tool == Tool.ARROW -> "Drag or click twice. Shift keeps even angles" +
                    if (overlay.tool == Tool.ARROW) ", Ctrl does not stick to shapes" else ""
                overlay.tool == Tool.BRACE -> "Drag along the lines: downwards it points to the right, upwards to the left"
                overlay.tool == Tool.CURVE -> "Drag to draw"
                overlay.tool?.figure != null -> "Drag to draw. Shift keeps the sides equal"
                single?.type?.isLinear == true -> "Drag the middle point to bend, Enter to add a text"
                single != null && single.label != null -> "Enter or a double click to edit the text, Ctrl+K to edit the link"
                single != null -> "Enter or a double click to add a text, Ctrl+K to add a link"
                overlay.selected.isNotEmpty() -> "Shift+click to select more, Alt+drag to copy"
                isPinned -> "Click past the figures to edit the code"
                else -> "Drag with Space pressed to scroll the code, Ctrl+click opens a link" +
                    commands.finish.shortcut.let { if (it.isEmpty()) "" else ", $it goes back to the code" }
            }
        }
    }

    /** Covers the editor, but takes the mouse only where the panels are. */
    private inner class Layer : JPanel(null) {
        private val zoom = Island(
            row(
                0,
                button(commands.zoomOut, "line") { overlay.changeZoom(-1) },
                IslandButton(commands.resetZoom.title, text = { "${overlay.zoom}%" }, shortcut = commands.resetZoom.shortcut, buttonSize = { Dimension(48, 36) }, base = null) { overlay.changeZoom(null) },
                button(commands.zoomIn, "plus") { overlay.changeZoom(1) },
            ),
            0, Look.FOOTER,
        )
        private val history = Island(
            row(
                0,
                button(commands.undo, "undo", isUsable = { overlay.canUndo }) { overlay.undo() },
                button(commands.redo, "redo", isUsable = { overlay.canRedo }) { overlay.redo() },
            ),
            0, Look.FOOTER,
        )
        private val help = Island(IslandButton("Keys", icon = Look.icon("help").let { { it } }, buttonSize = { Dimension(36, 36) }, base = null) { showKeys(it) }, 0, Look.FOOTER)

        init {
            isOpaque = false
            listOf(properties.island, zoom, history, help).forEach(::add)
        }

        /** The editor puts unknown components to the right and moves the scroll bar below them, so the height is where the bar already is. */
        override fun getPreferredSize() = Dimension(0, editor.scrollPane.verticalScrollBar.y)
        override fun setBounds(x: Int, y: Int, width: Int, height: Int) = super.setBounds(0, 0, parent?.width ?: 0, parent?.height ?: 0)
        override fun contains(x: Int, y: Int) = components.any { it.isVisible && it.bounds.contains(x, y) }

        override fun doLayout() {
            val gap = JBUIScale.scale(6)
            val right = width - editor.scrollPane.verticalScrollBar.width - gap
            val bottom = height - editor.scrollPane.horizontalScrollBar.let { if (it.isVisible) it.height else 0 } - gap
            val zoomSize = zoom.preferredSize
            zoom.setBounds(gap, bottom - zoomSize.height, zoomSize.width, zoomSize.height)
            val historySize = history.preferredSize
            history.setBounds(gap + zoomSize.width, bottom - historySize.height, historySize.width, historySize.height)
            val helpSize = help.preferredSize
            // The switch is in the corner.
            val helpRight = overlay.switch?.takeIf { it.width > 0 }?.x ?: right
            help.setBounds(helpRight - helpSize.width, bottom - helpSize.height, helpSize.width, helpSize.height)
            val size = properties.sizeFor(maxOf(0, bottom - helpSize.height))
            properties.island.setBounds(right - size.width, 0, size.width, size.height)
        }
    }

    private fun showKeys(owner: JComponent) {
        val columns = commands.described.map { (title, commands) ->
            commands.joinToString("", "<td valign='top'><b>$title</b><table cellpadding='2'>", "</table></td>") { "<tr><td>${it.title}</td><td><b>${it.shortcuts}</b></td></tr>" }
        }
        val half = columns.chunked(2).joinToString("") { it.joinToString("", "<tr>", "</tr>") }
        val label = JBLabel("<html><table cellpadding='6'>$half</table></html>").apply {
            border = JBUI.Borders.empty(8)
        }
        val popup = JBPopupFactory.getInstance().createComponentPopupBuilder(label, null).setTitle("Keys").createPopup()
        val size = label.preferredSize
        popup.show(RelativePoint(owner, Point(owner.width - size.width, -size.height - JBUIScale.scale(40))))
    }

    companion object {
        /** Above sticky lines and the scroll bar. */
        const val LAYER = 1000
        private val ICONS = mapOf(
            Tool.HAND to "hand", Tool.SELECT to "select", Tool.RECT to "rect", Tool.DIAMOND to "diamond", Tool.ELLIPSE to "ellipse", Tool.ARROW to "arrow",
            Tool.LINE to "line", Tool.CURVE to "draw", Tool.TEXT to "text", Tool.ERASER to "eraser", Tool.BRACE to "brace", Tool.BUBBLE to "bubble",
        )
    }
}

/** The drawings and the tools can be hidden independently, even with the tools folded away. */
class PanelSwitch(private val overlay: DrawOverlay) : JPanel(BorderLayout()) {
    private val editor = overlay.editor
    private val pane = editor.scrollPane.parent as? JLayeredPane
    private val eye = drawingsButton(overlay) { Dimension(30, 30) }
    private val pencil = IslandButton(
        "Draw over the code", icon = Look.icon("draw").let { { it } },
        shortcut = KeymapUtil.getFirstKeyboardShortcutText(ActionManager.getInstance().getAction("CodeDraw.Toggle")),
        buttonSize = { Dimension(30, 30) }, base = null, isOn = { overlay.hasPanels },
    ) { overlay.switchPanels() }
    private val island = Island(row(0, eye, pencil), 0, Look.FOOTER)

    init {
        isOpaque = false
        add(island)
        // Hovering either button changes the opacity of the whole island.
        val hover = object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) = repaint()
            override fun mouseExited(e: MouseEvent) = repaint()
        }
        eye.addMouseListener(hover)
        pencil.addMouseListener(hover)
    }

    fun attach() {
        // Above the other panels.
        pane?.add(this, Integer.valueOf(DrawIslands.LAYER + 1) as Any)
        pane?.revalidate()
    }

    fun detach() {
        pane?.remove(this)
        pane?.repaint()
    }

    /** See the layer of [DrawIslands]. */
    override fun getPreferredSize() = Dimension(0, editor.scrollPane.verticalScrollBar.y)

    override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
        val size = island.preferredSize
        val gap = JBUIScale.scale(6)
        val right = (parent?.width ?: 0) - editor.scrollPane.verticalScrollBar.width - gap
        val bottom = (parent?.height ?: 0) - editor.scrollPane.horizontalScrollBar.let { if (it.isVisible) it.height else 0 } - gap - JBUIScale.scale(3)
        super.setBounds(right - size.width, bottom - size.height, size.width, size.height)
    }

    /** It hardly distracts from the code. */
    override fun paint(g: Graphics) {
        val g2 = g.create() as Graphics2D
        if (!overlay.hasPanels && !eye.isHovered && !pencil.isHovered) g2.composite = AlphaComposite.SrcOver.derive(0.5f)
        super.paint(g2)
        g2.dispose()
    }
}
