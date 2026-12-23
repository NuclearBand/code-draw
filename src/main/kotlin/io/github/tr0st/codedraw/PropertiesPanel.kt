package io.github.tr0st.codedraw

import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.ui.ColorChooserService
import com.intellij.ui.ColorUtil
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBUI
import io.github.tr0st.codedraw.core.Align
import io.github.tr0st.codedraw.core.Dash
import io.github.tr0st.codedraw.core.Figure
import io.github.tr0st.codedraw.core.FigureType
import io.github.tr0st.codedraw.core.FillStyle
import io.github.tr0st.codedraw.core.Head
import io.github.tr0st.codedraw.core.VAlign
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GraphicsEnvironment
import java.awt.GridLayout
import java.awt.Point
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants
import javax.swing.SwingUtilities

/** Colors, strokes and fonts of the selected figures or of the one to be drawn next. */
class PropertiesPanel(private val overlay: DrawOverlay, private val commands: DrawCommands) {
    private class Section(val title: String, val content: () -> JComponent)

    private val content = JPanel(VerticalLayout(JBUIScale.scale(8))).apply { isOpaque = false }
    private val scroll =
        JBScrollPane(content, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER).apply {
            border = JBUI.Borders.empty()
            isOpaque = false
            viewport.isOpaque = false
            verticalScrollBar.isOpaque = false
            verticalScrollBar.preferredSize = JBUI.size(BAR, 0)
            verticalScrollBar.unitIncrement = JBUIScale.scale(16)
        }
    val island = Island(scroll, 12, right = 2)
    private var shown = emptyList<String>()

    /** It is read many times while the panel is painted. */
    private var subject = emptyList<Figure>()

    fun refresh() {
        subject = overlay.subject.filter { it.type != null }
        val sections = sections()
        island.isVisible = sections.isNotEmpty()
        val titles = sections.map { it.title }
        if (titles != shown) {
            shown = titles
            content.removeAll()
            for (section in sections) {
                content.add(JPanel(VerticalLayout(JBUIScale.scale(5))).apply {
                    isOpaque = false
                    add(caption(section.title))
                    add(section.content())
                })
            }
            content.revalidate()
        }
        island.repaint()
    }

    /** The size for a place of the given height. The scroll bar is shown in the margin, so that the width never changes. */
    fun sizeFor(height: Int): Dimension {
        content.border = JBUI.Borders.emptyRight(BAR)
        val size = island.preferredSize
        if (size.height > height) content.border = JBUI.Borders.empty()
        return Dimension(size.width, minOf(size.height, height))
    }

    private fun sections(): List<Section> {
        if (subject.isEmpty()) return emptyList()
        val types = subject.map { it.type!! }
        val hasStroke = types.any { it != FigureType.TEXT }
        val isSelected = overlay.selected.isNotEmpty() && !overlay.isTyping
        return listOfNotNull(
            Section("Stroke", ::strokeColors),
            Section("Background", ::backgrounds).takeIf { types.any { it.isBox } },
            Section("Fill", ::fills).takeIf { subject.any { it.type!!.isBox && it.style.fill != null } },
            Section("Stroke width", ::widths).takeIf { hasStroke },
            Section("Stroke style", ::dashes).takeIf { hasStroke },
            Section("Sloppiness", ::sloppiness).takeIf { hasStroke },
            Section("Edges", ::edges).takeIf { FigureType.RECT in types },
            Section("Arrowheads", ::heads).takeIf { FigureType.ARROW in types },
            Section("Font family", ::fonts).takeIf { subject.any { it.label != null } },
            Section("Font size", ::sizes).takeIf { subject.any { it.label != null } },
            Section("Text align", ::aligns).takeIf { subject.any { it.label != null } },
            Section("Opacity", ::opacity),
            Section("Layers", ::layers).takeIf { isSelected },
            Section("Actions", ::actions).takeIf { isSelected },
        )
    }

    private fun <T> choices(values: List<Triple<String, String, T>>, get: (Figure) -> T?, set: (T) -> Unit): JComponent =
        row(6, *values.map { (title, icon, value) ->
            IslandButton(title, icon = Look.icon(icon).let { { it } }, isOn = { subject.mapNotNull(get).let { it.isNotEmpty() && it.all { v -> v == value } } }) { set(value) }
        }.toTypedArray())

    private fun widths() = choices(
        listOf(Triple("Thin", "width-thin", 0.05), Triple("Normal", "width-normal", 0.1), Triple("Thick", "width-thick", 0.2), Triple("Marker", "width-marker", 0.5)),
        { it.style.width },
    ) { value -> overlay.changeStyle { it.copy(width = value) } }

    private fun dashes() = choices(
        listOf(Triple("Solid", "dash-solid", Dash.SOLID), Triple("Dashed", "dash-dashed", Dash.DASHED), Triple("Dotted", "dash-dotted", Dash.DOTTED)),
        { it.style.dash },
    ) { value -> overlay.changeStyle { it.copy(dash = value) } }

    private fun sloppiness() = choices(
        listOf(Triple("Architect", "rough-0", 0), Triple("Artist", "rough-1", 1), Triple("Cartoonist", "rough-2", 2)), { it.style.rough },
    ) { value -> overlay.changeStyle { it.copy(rough = value) } }

    private fun edges() = choices(
        listOf(Triple("Sharp", "corner-sharp", false), Triple("Round", "corner-round", true)), { figure -> figure.style.round.takeIf { figure.type == FigureType.RECT } },
    ) { value -> overlay.changeStyle { it.copy(round = value) } }

    private fun fills() = choices(
        listOf(Triple("Hachure", "fill-hachure", FillStyle.HACHURE), Triple("Cross-hatch", "fill-cross", FillStyle.CROSS), Triple("Solid", "fill-solid", FillStyle.SOLID)),
        { it.style.fillStyle },
    ) { value -> overlay.changeStyle { it.copy(fillStyle = value) } }

    private fun sizes(): JComponent = row(6, *listOf("S" to 1.0, "M" to 1.5, "L" to 2.0, "XL" to 3.0).map { (name, size) ->
        IslandButton("$name: ${if (size == 1.0) "a line" else "${size.toString().removeSuffix(".0")} lines"} high", text = { name }, isOn = { labels().all { it.size == size } }) {
            overlay.changeLabel { it.copy(size = size) }
        }
    }.toTypedArray())

    private fun aligns(): JComponent = JPanel(VerticalLayout(JBUIScale.scale(6))).apply {
        isOpaque = false
        add(choices(
            listOf(Triple("Left", "align-left", Align.LEFT), Triple("Center", "align-center", Align.CENTER), Triple("Right", "align-right", Align.RIGHT)), { it.label?.align },
        ) { value -> overlay.changeLabel { it.copy(align = value) } })
        if (subject.any { it.type!!.isBox }) add(choices(
            listOf(Triple("Top", "valign-top", VAlign.TOP), Triple("Middle", "valign-middle", VAlign.MIDDLE), Triple("Bottom", "valign-bottom", VAlign.BOTTOM)), { it.label?.valign },
        ) { value -> overlay.changeLabel { it.copy(valign = value) } })
    }

    private fun labels() = subject.mapNotNull { it.label }

    private fun fonts(): JComponent {
        val code = EditorColorsManager.getInstance().globalScheme.editorFontName
        val normal = "SansSerif"
        fun button(title: String, icon: String, font: String) = IslandButton(title, icon = Look.icon(icon).let { { it } }, isOn = { labels().all { it.font == font } }) {
            overlay.changeLabel { it.copy(font = font) }
        }
        val more = IslandButton(
            "More fonts", icon = Look.icon("font-more").let { { it } }, isOn = { labels().none { it.font == code || it.font == normal } },
        ) { chooseFont(it) }
        return row(6, button("Normal", "font-normal", normal), button("Code: $code", "font-code", code), more)
    }

    private fun chooseFont(owner: JComponent) {
        val fonts = GraphicsEnvironment.getLocalGraphicsEnvironment().availableFontFamilyNames.toList()
        show(
            JBPopupFactory.getInstance().createPopupChooserBuilder(fonts).setTitle("Font").setNamerForFiltering { it }
                .setItemChosenCallback { font -> overlay.changeLabel { it.copy(font = font) } }
                .also { builder -> labels().firstOrNull()?.let { builder.setSelectedValue(it.font, true) } }.createPopup(),
            owner,
        )
    }

    private fun opacity(): JComponent = Slider(
        { subject.firstOrNull()?.style?.opacity ?: 100 }, { value -> overlay.previewStyle { it.copy(opacity = value) } },
    ) { value -> overlay.changeStyle { it.copy(opacity = value) } }

    private fun button(command: DrawCommands.Command, icon: String, action: () -> Unit) =
        IslandButton(command.title, icon = Look.icon(icon).let { { it } }, shortcut = command.shortcut) { action() }

    private fun layers(): JComponent = row(
        6, button(commands.back, "back") { overlay.reorderSelected(false) }, button(commands.backward, "backward") { overlay.shiftSelected(false) },
        button(commands.forward, "forward") { overlay.shiftSelected(true) }, button(commands.front, "front") { overlay.reorderSelected(true) },
    )

    private fun actions(): JComponent = row(
        6, button(commands.duplicate, "duplicate") { overlay.duplicateSelected() }, button(commands.delete, "delete") { overlay.deleteSelected() },
        IslandButton(
            commands.link.title, icon = Look.icon("link").let { { it } }, shortcut = commands.link.shortcut,
            isOn = { subject.singleOrNull()?.link != null }, isUsable = { subject.size == 1 },
        ) { overlay.editLink() },
    )

    private fun heads(): JComponent {
        fun button(title: String, isStart: Boolean, get: (Figure) -> Head): JComponent = IslandButton(
            title, icon = { headIcon(subject.firstOrNull { it.type == FigureType.ARROW }?.let(get) ?: Head.NONE, isStart) },
        ) { owner ->
            val buttons = Head.entries.map { head ->
                IslandButton(head.name.lowercase().replaceFirstChar(Char::uppercase), icon = { headIcon(head, isStart) }, isOn = { subject.filter { it.type == FigureType.ARROW }.all { get(it) == head } }) {
                    overlay.changeStyle { if (isStart) it.copy(startHead = head) else it.copy(endHead = head) }
                    it.parent?.repaint()
                }
            }
            showPanel(row(6, *buttons.toTypedArray()), owner)
        }
        return row(6, button("Start", true) { it.style.startHead }, button("End", false) { it.style.endHead })
    }

    private fun headIcon(head: Head, isStart: Boolean): Icon = Look.icon("head-" + head.name.lowercase()).let { if (isStart) Mirrored(it) else it }

    private class Mirrored(private val icon: Icon) : Icon {
        override fun getIconWidth() = icon.iconWidth
        override fun getIconHeight() = icon.iconHeight
        override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
            val g2 = g.create() as Graphics2D
            g2.translate(x + iconWidth, y)
            g2.scale(-1.0, 1.0)
            icon.paintIcon(c, g2, 0, 0)
            g2.dispose()
        }
    }

    // Colors

    private fun colorOf(figure: Figure): Color = if (figure.type == FigureType.TEXT) figure.label?.color ?: figure.style.color else figure.style.color

    private fun strokeColors() = colors("Stroke", STROKES, ::colorOf) { overlay.changeColor(it ?: return@colors) }

    private fun backgrounds() = colors("Background", FILLS, { it.style.fill }) { color -> overlay.changeStyle { it.copy(fill = color) } }

    private fun colors(title: String, palette: List<Pair<String, Color?>>, get: (Figure) -> Color?, set: (Color?) -> Unit): JComponent {
        val isFill = title == "Background"
        fun figures() = if (isFill) subject.filter { it.type!!.isBox } else subject
        val quick = palette.map { (name, color) -> Swatch(name, { onIsland(color) }, { figures().all { get(it) == color } }) { set(color) } }
        val current = Swatch("$title color", { onIsland(figures().firstOrNull()?.let(get)) }, { false }) { owner ->
            showPanel(ColorPicker(isFill, { figures().firstOrNull()?.let(get) }, set), owner)
        }
        return row(1, *quick.toTypedArray(), Divider(22), current)
    }

    /** A translucent color the way it looks over the code. */
    private fun onIsland(color: Color?): Color? = color?.let { ColorUtil.mix(overlay.editor.backgroundColor, Color(it.red, it.green, it.blue), it.alpha / 255.0) }

    private inner class ColorPicker(private val isFill: Boolean, private val get: () -> Color?, private val set: (Color?) -> Unit) : JPanel(VerticalLayout(JBUIScale.scale(6))) {
        private var hue = HUES.indexOfFirst { hue -> hue.second.any(::isCurrent) }.coerceAtLeast(0)
        private val hex = JBTextField(8).apply {
            text = get()?.let(ColorUtil::toHex).orEmpty()
            addActionListener { parse(text)?.let { choose(it) } }
        }

        init {
            isOpaque = false
            val grid = JPanel(GridLayout(0, 5, JBUIScale.scale(2), JBUIScale.scale(2))).apply { isOpaque = false }
            if (isFill) grid.add(swatch("Transparent", { null }, { get() == null }))
            HUES.forEachIndexed { i, (name, shades) ->
                grid.add(Swatch(name, { Color(shades[if (isFill) 2 else 4]) }, { i == hue && get() != null }) {
                    hue = i
                    choose(Color(shades[if (isFill) 2 else 4]))
                })
            }
            add(caption("Colors"))
            add(grid)
            add(caption("Shades"))
            add(row(2, *(0..4).map { i -> swatch("Shade ${i + 1}", { Color(HUES[hue].second[i]) }, { isCurrent(HUES[hue].second[i]) }) }.toTypedArray()))
            add(caption("Hex code"))
            add(hex)
            add(IslandButton("Any color", text = { "More..." }) {
                ColorChooserService.getInstance()
                    .showDialog(overlay.project, overlay.editor.component, "Color", get() ?: Color(HUES[0].second[3]), true)?.let(::apply)
            })
        }

        private fun swatch(title: String, color: () -> Color?, isOn: () -> Boolean) = Swatch(title, color, isOn) { choose(color()) }
        private fun isCurrent(rgb: Int) = get()?.let { it.rgb and 0xFFFFFF == rgb } == true

        // The code must stay readable through the fill.
        private fun choose(color: Color?) = apply(if (color != null && isFill) Color(color.red, color.green, color.blue, FILL_ALPHA) else color)

        private fun apply(color: Color?) {
            set(color)
            hex.text = color?.let(ColorUtil::toHex).orEmpty()
            repaint()
        }

        private fun parse(text: String): Color? = text.trim().removePrefix("#").takeIf { it.length == 6 }?.toIntOrNull(16)?.let(::Color)
    }

    private fun showPanel(panel: JComponent, owner: JComponent) {
        val back = JPanel(BorderLayout()).apply {
            background = Look.ISLAND
            border = JBUI.Borders.empty(10)
            add(panel)
        }
        show(JBPopupFactory.getInstance().createComponentPopupBuilder(back, null).setRequestFocus(false).setFocusable(true).createPopup(), owner)
    }

    /** To the left of the panel. */
    private fun show(popup: JBPopup, owner: JComponent) {
        popup.addListener(object : JBPopupListener {
            override fun onClosed(event: LightweightWindowEvent) = overlay.focus()
        })
        val left = SwingUtilities.convertPoint(island, 0, 0, owner).x
        popup.show(RelativePoint(owner, Point(left - popup.content.preferredSize.width - JBUIScale.scale(4), 0)))
    }

    private companion object {
        /** Width of the scroll bar. */
        const val BAR = 10
        const val FILL_ALPHA = 0x40

        /** They are seen both on a light and on a dark background. */
        val STROKES: List<Pair<String, Color?>> = listOf(
            "Gray" to Color(0x868E96), "Red" to Color(0xFF5555), "Green" to Color(0x2F9E44), "Blue" to Color(0x228BE6), "Orange" to Color(0xF08C00),
        )
        val FILLS: List<Pair<String, Color?>> = listOf("Transparent" to null) +
            listOf("Red" to 0xFF5555, "Green" to 0x40C057, "Blue" to 0x228BE6, "Yellow" to 0xFAB005).map { (name, rgb) -> name to Color(rgb shr 16, rgb shr 8 and 0xFF, rgb and 0xFF, FILL_ALPHA) }

        /** Names with five shades from light to dark. */
        val HUES: List<Pair<String, IntArray>> = listOf(
            "Gray" to intArrayOf(0xF8F9FA, 0xE9ECEF, 0xCED4DA, 0x868E96, 0x343A40),
            "Bronze" to intArrayOf(0xF8F1EE, 0xEADDD7, 0xD2BAB0, 0xA18072, 0x846358),
            "Red" to intArrayOf(0xFFF5F5, 0xFFC9C9, 0xFF8787, 0xFA5252, 0xE03131),
            "Pink" to intArrayOf(0xFFF0F6, 0xFCC2D7, 0xF783AC, 0xE64980, 0xC2255C),
            "Grape" to intArrayOf(0xF8F0FC, 0xEEBEFA, 0xDA77F2, 0xBE4BDB, 0x9C36B5),
            "Violet" to intArrayOf(0xF3F0FF, 0xD0BFFF, 0x9775FA, 0x7950F2, 0x6741D9),
            "Blue" to intArrayOf(0xE7F5FF, 0xA5D8FF, 0x4DABF7, 0x228BE6, 0x1971C2),
            "Cyan" to intArrayOf(0xE3FAFC, 0x99E9F2, 0x3BC9DB, 0x15AABF, 0x0C8599),
            "Teal" to intArrayOf(0xE6FCF5, 0x96F2D7, 0x38D9A9, 0x12B886, 0x099268),
            "Green" to intArrayOf(0xEBFBEE, 0xB2F2BB, 0x69DB7C, 0x40C057, 0x2F9E44),
            "Yellow" to intArrayOf(0xFFF9DB, 0xFFEC99, 0xFFD43B, 0xFAB005, 0xF08C00),
            "Orange" to intArrayOf(0xFFF4E6, 0xFFD8A8, 0xFFA94D, 0xFD7E14, 0xE8590C),
        )
    }
}
