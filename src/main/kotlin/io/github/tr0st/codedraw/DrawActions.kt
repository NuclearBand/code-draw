package io.github.tr0st.codedraw

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPromoter
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.editor.actionSystem.EditorAction
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.IconLoader
import com.intellij.ui.ColorChooserService
import com.intellij.ui.JBColor
import com.intellij.util.ui.ColorIcon
import com.intellij.util.ui.JBUI
import io.github.tr0st.codedraw.core.Dash
import io.github.tr0st.codedraw.core.FillStyle
import io.github.tr0st.codedraw.core.Head
import io.github.tr0st.codedraw.core.Style
import java.awt.BorderLayout
import java.awt.Color
import javax.swing.Icon
import javax.swing.JPanel

private fun icon(name: String): Icon = IconLoader.getIcon("/icons/$name.svg", DrawOverlay::class.java)

/** Turns the drawing mode of the current editor on and off. */
class ToggleDrawModeAction : DumbAwareToggleAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    private fun overlay(e: AnActionEvent): DrawOverlay? {
        val project = e.project ?: return null
        e.getData(DrawOverlay.KEY)?.let { return it }
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return null
        return DrawingManager.getInstance(project).attach(editor)
    }

    override fun update(e: AnActionEvent) {
        super.update(e)
        e.presentation.isEnabledAndVisible = overlay(e) != null
    }

    override fun isSelected(e: AnActionEvent) = overlay(e)?.tool != null

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        val overlay = overlay(e) ?: return
        val error = overlay.model.error
        when {
            !state -> overlay.setTool(null)
            error != null -> notifyError(overlay.project, "Cannot read ${overlay.model.drawFileName}, drawing is off so as not to overwrite it: $error")
            else -> overlay.setTool(Tool.SELECT)
        }
    }
}

/** Keys pressed while drawing must not change the code, even if an action finds the editor some other way. */
class DrawActionPromoter : ActionPromoter {
    override fun suppress(actions: List<AnAction>, context: DataContext): List<AnAction>? =
        if (context.getData(DrawOverlay.KEY)?.tool == null) null else actions.filter { it is EditorAction }
}

/** Panel above the editor shown in the drawing mode. Its shortcuts work while the overlay has the focus. */
class DrawToolbar(private val overlay: DrawOverlay) : JPanel(BorderLayout()) {
    private val shortcuts = ArrayList<AnAction>()

    init {
        val group = DefaultActionGroup()
        group.add(ToolAction(Tool.SELECT, "Select", icon("select"), "V", "1"))
        group.add(ToolAction(Tool.RECT, "Rectangle", icon("rect"), "R", "2"))
        group.add(ToolAction(Tool.DIAMOND, "Diamond", icon("diamond"), "D", "3"))
        group.add(ToolAction(Tool.ELLIPSE, "Ellipse", icon("ellipse"), "O", "4"))
        group.add(ToolAction(Tool.ARROW, "Arrow", icon("arrow"), "A", "5"))
        group.add(ToolAction(Tool.LINE, "Line", icon("line"), "L", "6"))
        group.add(ToolAction(Tool.CURVE, "Freehand", icon("curve"), "P", "7"))
        group.add(ToolAction(Tool.TEXT, "Text", icon("text"), "T", "8"))
        group.add(ToolAction(Tool.BRACE, "Curly Brace", icon("brace"), "B", "9"))
        group.add(ToolAction(Tool.BUBBLE, "Speech Bubble", icon("bubble"), "C"))
        group.add(ToolAction(Tool.ERASER, "Eraser", icon("eraser"), "E", "0"))
        group.add(KeepToolAction())
        group.addSeparator()
        group.add(ColorAction("Color", { it.color }) { color -> overlay.changeColor(color ?: return@ColorAction) })
        group.add(ColorAction("Fill", { it.fill }) { color -> overlay.changeStyle { it.copy(fill = color) } })
        group.add(StyleAction())
        group.addSeparator()
        group.add(command("Edit Text and Link", AllIcons.Actions.Edit, "ENTER", isEnabled = { overlay.selected.size == 1 }) { overlay.editSelectedLabel() })
        group.add(command("Bring to Front", AllIcons.Actions.MoveUp, "control CLOSE_BRACKET") { overlay.reorderSelected(true) })
        group.add(command("Send to Back", AllIcons.Actions.MoveDown, "control OPEN_BRACKET") { overlay.reorderSelected(false) })
        group.add(command("Delete", AllIcons.General.Remove, "DELETE", "BACK_SPACE") { overlay.deleteSelected() })
        group.add(command("Finish Drawing", AllIcons.Actions.Close, "ESCAPE", isEnabled = { true }) { overlay.escape() })

        command("Undo", null, "control Z", isEnabled = { true }) { overlay.undo() }
        command("Redo", null, "control shift Z", "control Y", isEnabled = { true }) { overlay.redo() }
        command("Copy", null, "control C", "control INSERT") { overlay.copySelected() }
        command("Cut", null, "control X", "shift DELETE") { overlay.copySelected(); overlay.deleteSelected() }
        command("Paste", null, "control V", "shift INSERT", isEnabled = { true }) { overlay.paste() }
        command("Duplicate", null, "control D") { overlay.duplicateSelected() }
        command("Select All", null, "control A", isEnabled = { true }) { overlay.selectAll() }
        for ((key, cols, lines) in listOf(Triple("LEFT", -1, 0), Triple("RIGHT", 1, 0), Triple("UP", 0, -1), Triple("DOWN", 0, 1))) {
            command("Move", null, key) { overlay.moveSelected(cols, lines) }
            command("Move Far", null, "shift $key") { overlay.moveSelected(cols * 5, lines * 5) }
        }

        command("Rotate Left", null, "control LEFT") { overlay.rotateSelected(-15.0) }
        command("Rotate Right", null, "control RIGHT") { overlay.rotateSelected(15.0) }

        val bar = ActionManager.getInstance().createActionToolbar("CodeDraw", group, true)
        bar.targetComponent = overlay
        bar.component.isOpaque = false
        add(bar.component, BorderLayout.WEST)
        border = JBUI.Borders.customLineBottom(JBColor.border())
    }

    fun dispose() = shortcuts.forEach { it.unregisterCustomShortcutSet(overlay) }

    private fun bind(action: AnAction, vararg keys: String) {
        action.registerCustomShortcutSet(CustomShortcutSet.fromString(*keys), overlay)
        shortcuts.add(action)
    }

    private fun command(
        text: String, icon: Icon?, vararg keys: String, isEnabled: () -> Boolean = { overlay.selected.isNotEmpty() }, action: () -> Unit,
    ): AnAction = object : DumbAwareAction(text, null, icon) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = isEnabled()
        }

        override fun actionPerformed(e: AnActionEvent) = action()
    }.also { bind(it, *keys) }

    private inner class ToolAction(private val tool: Tool, text: String, icon: Icon, vararg keys: String) : DumbAwareToggleAction(text, null, icon) {
        init {
            bind(this, *keys)
        }

        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun isSelected(e: AnActionEvent) = overlay.tool == tool
        override fun setSelected(e: AnActionEvent, state: Boolean) = overlay.setTool(tool)
    }

    private inner class KeepToolAction : DumbAwareToggleAction("Keep the Tool after Drawing", null, AllIcons.Nodes.Padlock) {
        init {
            bind(this, "Q")
        }

        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun isSelected(e: AnActionEvent) = DrawSettings.getInstance().keepTool
        override fun setSelected(e: AnActionEvent, state: Boolean) {
            DrawSettings.getInstance().keepTool = state
        }
    }

    private fun currentStyle() = overlay.selected.firstOrNull()?.style ?: DrawSettings.getInstance().style

    private fun choose(e: AnActionEvent, title: String, group: DefaultActionGroup) {
        val popup = JBPopupFactory.getInstance().createActionGroupPopup(
            title, group, e.dataContext, JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, true,
        )
        val source = e.inputEvent?.component
        if (source != null) popup.showUnderneathOf(source) else popup.showInBestPositionFor(e.dataContext)
    }

    private inner class ColorAction(
        private val name: String, private val current: (Style) -> Color?, private val change: (Color?) -> Unit,
    ) : DumbAwareAction(name) {
        private val isFill = name == "Fill"

        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun update(e: AnActionEvent) {
            val color = current(currentStyle())
            e.presentation.icon = if (color == null) icon("nofill") else ColorIcon(16, if (isFill) 14 else 12, color, true)
        }

        override fun actionPerformed(e: AnActionEvent) {
            val group = DefaultActionGroup()
            if (isFill) group.add(choice("None", icon("nofill")) { change(null) })
            for ((colorName, rgb) in COLORS) {
                // The code must stay readable through the fill.
                val color = if (isFill) Color(rgb.red, rgb.green, rgb.blue, 0x40) else rgb
                group.add(choice(colorName, ColorIcon(16, 12, rgb, true)) { change(color) })
            }
            group.add(choice("Custom...", null) {
                ColorChooserService.getInstance()
                    .showDialog(overlay.project, overlay.editor.component, name, current(currentStyle()) ?: COLORS[0].second, true)?.let(change)
            })
            choose(e, name, group)
        }
    }

    private inner class StyleAction : DumbAwareAction("Style", null, icon("width")) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun actionPerformed(e: AnActionEvent) {
            val group = DefaultActionGroup()
            group.add(options("Width", WIDTHS, { it.width }) { s, v -> s.copy(width = v) })
            group.add(options("Stroke", listOf("Solid" to Dash.SOLID, "Dashed" to Dash.DASHED, "Dotted" to Dash.DOTTED), { it.dash }) { s, v -> s.copy(dash = v) })
            group.add(options("Sloppiness", listOf("Neat" to 0, "Artist" to 1, "Cartoonist" to 2), { it.rough }) { s, v -> s.copy(rough = v) })
            group.add(options("Corners", listOf("Sharp" to false, "Round" to true), { it.round }) { s, v -> s.copy(round = v) })
            group.add(options("Fill Style", listOf("Solid" to FillStyle.SOLID, "Hachure" to FillStyle.HACHURE, "Cross-Hatch" to FillStyle.CROSS), { it.fillStyle }) { s, v -> s.copy(fillStyle = v) })
            group.add(options("Arrow Start", HEADS, { it.startHead }) { s, v -> s.copy(startHead = v) })
            group.add(options("Arrow End", HEADS, { it.endHead }) { s, v -> s.copy(endHead = v) })
            group.add(options("Opacity", listOf(100, 75, 50, 25).map { "$it%" to it }, { it.opacity }) { s, v -> s.copy(opacity = v) })
            choose(e, "Style", group)
        }
    }

    private fun <T> options(name: String, values: List<Pair<String, T>>, current: (Style) -> T, change: (Style, T) -> Style) =
        DefaultActionGroup(name, true).apply {
            for ((text, value) in values) {
                val icon = if (current(currentStyle()) == value) AllIcons.Actions.Checked else null
                add(choice(text, icon) { overlay.changeStyle { change(it, value) } })
            }
        }

    private fun choice(text: String, icon: Icon?, action: () -> Unit): AnAction = object : DumbAwareAction(text, null, icon) {
        override fun getActionUpdateThread() = ActionUpdateThread.BGT
        override fun actionPerformed(e: AnActionEvent) {
            action()
            overlay.requestFocusInWindow()
        }
    }

    private companion object {
        val COLORS = listOf(
            "Red" to Color(0xFF5555), "Orange" to Color(0xFF9F40), "Yellow" to Color(0xF2C94C), "Green" to Color(0x4CBB6C),
            "Blue" to Color(0x4A90E2), "Purple" to Color(0xA675E0), "Gray" to Color(0x909090),
        )
        val WIDTHS = listOf("Thin" to 0.05, "Normal" to 0.1, "Thick" to 0.2, "Marker" to 0.5)
        val HEADS = listOf("None" to Head.NONE, "Arrow" to Head.ARROW, "Triangle" to Head.TRIANGLE, "Dot" to Head.DOT, "Bar" to Head.BAR)
    }
}
