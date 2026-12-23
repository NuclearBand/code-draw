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
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import java.awt.Point
import javax.swing.Icon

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
        if (state) overlay.draw(Tool.SELECT) else overlay.setTool(null)
    }
}

/** Shows or hides [PanelSwitch] in all editors. */
class ToggleSwitchAction : DumbAwareToggleAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun isSelected(e: AnActionEvent) = DrawSettings.getInstance().isSwitchShown

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        val settings = DrawSettings.getInstance()
        settings.isSwitchShown = state
        // Collapsed tools could not be brought back without the switch.
        if (!state) settings.isCollapsed = false
        DrawingManager.updatePanels()
    }
}

/** Keys pressed while drawing must not change the code, even if an action finds the editor some other way. */
class DrawActionPromoter : ActionPromoter {
    override fun suppress(actions: List<AnAction>, context: DataContext): List<AnAction>? {
        val overlay = context.getData(DrawOverlay.KEY)
        // A text being typed needs the actions that move the caret, delete and copy.
        return if (overlay?.tool == null || overlay.isTyping) null else actions.filter { it is EditorAction }
    }
}

/** What can be done to drawings with keys and the context menu. The keys work while the overlay has the focus and no text is being typed. */
class DrawCommands(private val overlay: DrawOverlay) {
    class Command(val title: String, val action: AnAction, private val keys: List<String>) {
        /** All the keys for a table, the first ones for a tooltip. */
        val shortcuts: String get() = if (keys.isEmpty()) shortcut else keys.joinToString(" or ") { KeymapUtil.getShortcutsText(CustomShortcutSet.fromString(it).shortcuts) }
        val shortcut: String get() = KeymapUtil.getFirstKeyboardShortcutText(action)
    }

    private val registered = ArrayList<AnAction>()
    private val hasSelection = { overlay.selected.isNotEmpty() }
    private val always = { true }

    val keepTool = command("Keep the tool after drawing", null, listOf("Q"), always) { toggleKeepTool() }
    val tools: Map<Tool, Command> = listOf(
        Triple(Tool.HAND, "Hand, scroll the code", listOf("H")),
        Triple(Tool.SELECT, "Selection", listOf("V", "1")),
        Triple(Tool.RECT, "Rectangle", listOf("R", "2")),
        Triple(Tool.DIAMOND, "Diamond", listOf("D", "3")),
        Triple(Tool.ELLIPSE, "Ellipse", listOf("O", "4")),
        Triple(Tool.ARROW, "Arrow", listOf("A", "5")),
        Triple(Tool.LINE, "Line", listOf("L", "6")),
        Triple(Tool.CURVE, "Draw", listOf("P", "7")),
        Triple(Tool.TEXT, "Text", listOf("T", "8")),
        Triple(Tool.ERASER, "Eraser", listOf("E", "0")),
        Triple(Tool.BRACE, "Curly brace", listOf("B", "9")),
        Triple(Tool.BUBBLE, "Speech bubble", listOf("C")),
    ).associate { (tool, title, keys) -> tool to command(title, null, keys, always) { overlay.setTool(tool) } }

    val edit = command("Edit text", AllIcons.Actions.Edit, listOf("ENTER"), { overlay.selected.size == 1 }) { overlay.editSelectedLabel() }
    val link = command("Edit link", null, listOf("control K"), { overlay.selected.size == 1 }) { overlay.editLink() }
    private val cut = command("Cut", AllIcons.Actions.MenuCut, listOf("control X", "shift DELETE")) { overlay.copySelected(); overlay.deleteSelected() }
    private val copy = command("Copy", AllIcons.Actions.Copy, listOf("control C", "control INSERT")) { overlay.copySelected() }
    private val paste = command("Paste", AllIcons.Actions.MenuPaste, listOf("control V", "shift INSERT"), always) { overlay.paste() }
    private val copyStyle = command("Copy styles", null, listOf("control alt C")) { overlay.copyStyle() }
    private val pasteStyle = command("Paste styles", null, listOf("control alt V")) { overlay.pasteStyle() }
    val duplicate = command("Duplicate", null, listOf("control D")) { overlay.duplicateSelected() }
    val delete = command("Delete", AllIcons.General.Remove, listOf("DELETE", "BACK_SPACE")) { overlay.deleteSelected() }
    private val selectAll = command("Select all", null, listOf("control A"), always) { overlay.selectAll() }

    val backward = command("Send backward", null, listOf("control OPEN_BRACKET")) { overlay.shiftSelected(false) }
    val forward = command("Bring forward", null, listOf("control CLOSE_BRACKET")) { overlay.shiftSelected(true) }
    val back = command("Send to back", null, listOf("control shift OPEN_BRACKET")) { overlay.reorderSelected(false) }
    val front = command("Bring to front", null, listOf("control shift CLOSE_BRACKET")) { overlay.reorderSelected(true) }
    private val flipAcross = command("Flip horizontal", null, listOf("shift H")) { overlay.flipSelected(true) }
    private val flipDown = command("Flip vertical", null, listOf("shift V")) { overlay.flipSelected(false) }

    val undo = command("Undo", null, listOf("control Z"), always) { overlay.undo() }
    val redo = command("Redo", null, listOf("control shift Z", "control Y"), always) { overlay.redo() }
    val zoomIn = command("Zoom in", null, listOf("control EQUALS", "control ADD"), always) { overlay.changeZoom(1) }
    val zoomOut = command("Zoom out", null, listOf("control MINUS", "control SUBTRACT"), always) { overlay.changeZoom(-1) }
    val resetZoom = command("Reset zoom", null, listOf("control 0"), always) { overlay.changeZoom(null) }
    private val escape = command("Selection tool, deselect", null, listOf("ESCAPE"), always) { overlay.escape() }

    /** Its keys are in the keymap. */
    val finish = Command("Back to the code", ActionManager.getInstance().getAction("CodeDraw.Toggle"), emptyList())

    private val turnLeft = command("Rotate left by 15°", null, listOf("control LEFT")) { overlay.rotateSelected(-15.0) }
    private val turnRight = command("Rotate right by 15°", null, listOf("control RIGHT")) { overlay.rotateSelected(15.0) }
    private val bigger = command("Bigger text", null, listOf("control shift PERIOD")) { overlay.changeLabel { it.copy(size = resized(it.size, 1.1)) } }
    private val smaller = command("Smaller text", null, listOf("control shift COMMA")) { overlay.changeLabel { it.copy(size = resized(it.size, 1 / 1.1)) } }

    init {
        for ((key, cols, lines) in listOf(Triple("LEFT", -1, 0), Triple("RIGHT", 1, 0), Triple("UP", 0, -1), Triple("DOWN", 0, 1))) {
            command("Move", null, listOf(key)) { overlay.moveSelected(cols, lines) }
            command("Move far", null, listOf("shift $key")) { overlay.moveSelected(cols * 5, lines * 5) }
        }
    }

    /** For the table of keys. */
    val described: List<Pair<String, List<Command>>> get() = listOf(
        "Tools" to tools.values + keepTool,
        "Editing" to listOf(edit, link, duplicate, delete, cut, copy, paste, copyStyle, pasteStyle, selectAll, undo, redo),
        "Arranging" to listOf(front, forward, backward, back, flipAcross, flipDown, turnLeft, turnRight, bigger, smaller),
        "View" to listOf(zoomIn, zoomOut, resetZoom, escape, finish),
    )

    fun toggleKeepTool() {
        val settings = DrawSettings.getInstance()
        settings.keepTool = !settings.keepTool
        DrawingManager.updatePanels()
    }

    fun togglePin() {
        val settings = DrawSettings.getInstance()
        settings.isPinned = !settings.isPinned
        settings.isCollapsed = false
        DrawingManager.updatePanels()
    }

    fun showMenu(point: Point) {
        val group = DefaultActionGroup()
        if (hasSelection()) {
            val parts = listOf(
                listOf(cut, copy, paste), listOf(copyStyle, pasteStyle), listOf(front, forward, backward, back), listOf(flipAcross, flipDown),
                listOf(edit, link), listOf(duplicate, delete),
            )
            for (part in parts) {
                part.forEach { group.add(it.action) }
                group.addSeparator()
            }
        } else {
            listOf(paste, selectAll).forEach { group.add(it.action) }
            group.addSeparator()
            listOf(undo, redo).forEach { group.add(it.action) }
        }
        val menu = ActionManager.getInstance().createActionPopupMenu("CodeDraw", group)
        menu.setTargetComponent(overlay)
        menu.component.show(overlay, point.x, point.y)
    }

    private fun resized(size: Double, factor: Double) = (Math.round(size * factor * 10) / 10.0).let { if (it == size) it + (if (factor > 1) 0.1 else -0.1) else it }.coerceIn(0.5, 50.0)

    private fun command(
        title: String, icon: Icon?, keys: List<String>, isEnabled: () -> Boolean = hasSelection, run: () -> Unit,
    ): Command {
        val action = object : DumbAwareAction(title, null, icon) {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) {
                e.presentation.isEnabled = !overlay.isTyping && isEnabled()
            }

            override fun actionPerformed(e: AnActionEvent) = run()
        }
        action.registerCustomShortcutSet(CustomShortcutSet.fromString(*keys.toTypedArray()), overlay)
        registered.add(action)
        return Command(title, action, keys)
    }

    fun dispose() = registered.forEach { it.unregisterCustomShortcutSet(overlay) }
}
