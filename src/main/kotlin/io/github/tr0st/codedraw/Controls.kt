package io.github.tr0st.codedraw

import com.intellij.ide.HelpTooltip
import com.intellij.openapi.util.IconLoader
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.ImageUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Ellipse2D
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import javax.swing.Box
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities
import kotlin.math.roundToInt

/** Colors and sizes of the panels, close to those of Excalidraw. */
object Look {
    val ISLAND = JBColor(0xFFFFFF, 0x232329)
    val FOOTER = JBColor(0xECECF4, 0x232329)
    val TEXT = JBColor(0x1B1B1F, 0xE3E3E8)
    val BUTTON = JBColor(0xF6F6F9, 0x2E2D39)
    val HOVER = JBColor(0xF1F0FF, 0x363541)
    val SELECTED = JBColor(0xE0DFFF, 0x403E6A)
    val ON_SELECTED = JBColor(0x030064, 0xE0DFFE)
    val FAINT = JBColor(0x999999, 0x7A7A7A)
    val ACCENT = JBColor(0x6965DB, 0xA8A5FF)
    val ON_ACCENT = JBColor(0xFFFFFF, 0x121212)
    val LINE = JBColor(0xEBEBEF, 0x35343F)

    fun icon(name: String): Icon = IconLoader.getIcon("/icons/$name.svg", DrawOverlay::class.java)

    /** Paints a one-color icon with another color. */
    fun paintIcon(g: Graphics2D, icon: Icon, color: Color, x: Int, y: Int) {
        val image = ImageUtil.createImage(g, icon.iconWidth, icon.iconHeight, BufferedImage.TYPE_INT_ARGB)
        val g2 = image.createGraphics()
        icon.paintIcon(null, g2, 0, 0)
        g2.composite = AlphaComposite.SrcIn
        g2.color = color
        g2.fillRect(0, 0, icon.iconWidth, icon.iconHeight)
        g2.dispose()
        UIUtil.drawImage(g, image, x, y, null)
    }

    fun smooth(g: Graphics): Graphics2D = (g.create() as Graphics2D).apply {
        setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    }

    fun rounded(x: Double, y: Double, width: Double, height: Double, radius: Int) =
        JBUIScale.scale(radius * 2f).toDouble().let { RoundRectangle2D.Double(x, y, width, height, it, it) }
}

/** A floating panel with round corners and a shadow. */
class Island(content: JComponent, private val padding: Int, private val color: Color = Look.ISLAND, private val right: Int = padding) : JPanel(BorderLayout()) {
    /** Only the content is left. */
    var isFlat = false
        set(value) {
            field = value
            updateBorder()
        }

    init {
        isOpaque = false
        updateBorder()
        add(content)
        // The mouse must not reach the code below.
        addMouseListener(object : MouseAdapter() {})
        cursor = Cursor.getDefaultCursor()
    }

    private fun updateBorder() {
        border = if (isFlat) JBUI.Borders.empty() else JBUI.Borders.empty(SHADOW + padding, SHADOW + padding, SHADOW + padding, SHADOW + right)
    }

    override fun paintComponent(g: Graphics) {
        if (isFlat) return
        val g2 = Look.smooth(g)
        val edge = JBUIScale.scale(SHADOW).toDouble()
        for (i in SHADOW downTo 1) {
            val spread = JBUIScale.scale(i.toFloat()).toDouble()
            g2.color = Color(0, 0, 0, 5)
            g2.fill(Look.rounded(edge - spread, edge - spread + 1, width - 2 * (edge - spread), height - 2 * (edge - spread), 8 + i))
        }
        g2.color = color
        g2.fill(Look.rounded(edge, edge, width - edge * 2, height - edge * 2, 8))
        g2.dispose()
    }

    companion object {
        const val SHADOW = 6
    }
}

/** A button of a floating panel. It never takes the focus, so keys keep working for the drawing. */
class IslandButton(
    private val title: String,
    private val icon: () -> Icon? = { null },
    private val text: () -> String? = { null },
    private val key: String? = null,
    shortcut: String? = null,
    private val buttonSize: () -> Dimension = { Dimension(32, 32) },
    private val base: Color? = Look.BUTTON,
    private val isPrimary: Boolean = false,
    private val isOn: () -> Boolean = { false },
    private val isUsable: () -> Boolean = { true },
    private val action: (IslandButton) -> Unit,
) : JComponent() {
    var isHovered = false
        private set
    private var isPressed = false

    init {
        name = title
        HelpTooltip().setPlainTextTitle(title).also { if (shortcut != null) it.setShortcut(shortcut) }.installOn(this)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) = change { isHovered = true }
            override fun mouseExited(e: MouseEvent) = change { isHovered = false }
            override fun mousePressed(e: MouseEvent) = change { isPressed = SwingUtilities.isLeftMouseButton(e) }
            override fun mouseReleased(e: MouseEvent) {
                val isClick = isPressed && contains(e.point) && isUsable()
                change { isPressed = false }
                if (isClick) action(this@IslandButton)
            }
        })
    }

    private fun change(action: () -> Unit) {
        action()
        repaint()
    }

    override fun getPreferredSize(): Dimension = buttonSize().let { size ->
        val label = text()
        val width = JBUIScale.scale(size.width)
        val needed = if (label == null) 0 else getFontMetrics(textFont()).stringWidth(label) + JBUIScale.scale(if (isPrimary) 24 else 12)
        Dimension(maxOf(width, needed), JBUIScale.scale(size.height))
    }

    override fun getMinimumSize(): Dimension = preferredSize
    override fun getMaximumSize(): Dimension = preferredSize
    private fun textFont() = JBFont.label()

    override fun paintComponent(g: Graphics) {
        val g2 = Look.smooth(g)
        val on = isOn()
        val usable = isUsable()
        val back = when {
            isPrimary -> Look.ACCENT
            on -> Look.SELECTED
            usable && (isPressed || isHovered) -> Look.HOVER
            else -> base
        }
        if (back != null) {
            g2.color = back
            g2.fill(Look.rounded(0.0, 0.0, width.toDouble(), height.toDouble(), 8))
        }
        val front = if (isPrimary) Look.ON_ACCENT else if (on) Look.ON_SELECTED else Look.TEXT
        if (!usable) g2.composite = AlphaComposite.SrcOver.derive(0.35f)
        icon()?.let { Look.paintIcon(g2, it, front, (width - it.iconWidth) / 2, (height - it.iconHeight) / 2) }
        text()?.let {
            g2.font = textFont()
            g2.color = front
            val metrics = g2.fontMetrics
            g2.drawString(it, (width - metrics.stringWidth(it)) / 2, (height - metrics.height) / 2 + metrics.ascent)
        }
        if (key != null && width >= JBUIScale.scale(36)) {
            g2.font = JBFont.label().deriveFont(JBUIScale.scale(9f))
            g2.color = if (on) front else Look.FAINT
            g2.drawString(key, width - g2.fontMetrics.stringWidth(key) - JBUIScale.scale(3), height - JBUIScale.scale(4))
        }
        g2.dispose()
    }
}

/** A square with a color, null is for no color. */
class Swatch(private val title: String, private val color: () -> Color?, private val isOn: () -> Boolean, private val action: (Swatch) -> Unit) : JComponent() {
    init {
        toolTipText = title
        name = title
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(object : MouseAdapter() {
            override fun mouseReleased(e: MouseEvent) {
                if (SwingUtilities.isLeftMouseButton(e) && contains(e.point)) action(this@Swatch)
            }
        })
    }

    override fun getPreferredSize(): Dimension = JBUI.size(26, 26)

    override fun paintComponent(g: Graphics) {
        val g2 = Look.smooth(g)
        val gap = JBUIScale.scale(2f).toDouble()
        val inner = Look.rounded(gap, gap, width - gap * 2, height - gap * 2, 4)
        val value = color()
        if (value == null) {
            val clip = g2.create() as Graphics2D
            clip.clip(inner)
            val cell = width / 5.0
            clip.color = Look.LINE
            for (row in 0..5) for (col in 0..5) if ((row + col) % 2 == 0) clip.fill(Rectangle2D.Double(col * cell, row * cell, cell, cell))
            clip.dispose()
        } else {
            g2.color = value
            g2.fill(inner)
        }
        g2.stroke = BasicStroke(1f)
        g2.color = Look.LINE
        g2.draw(inner)
        if (isOn()) {
            g2.color = Look.ACCENT
            g2.draw(Look.rounded(0.5, 0.5, width - 1.0, height - 1.0, 5))
        }
        g2.dispose()
    }
}

/** Opacity from 0 to 100. [preview] is called while the knob is dragged and [change] at the end. */
class Slider(private val value: () -> Int, private val preview: (Int) -> Unit, private val change: (Int) -> Unit) : JComponent() {
    private var dragged: Int? = null

    init {
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        name = "Opacity"
        val mouse = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) = drag(e)
            override fun mouseDragged(e: MouseEvent) = drag(e)
            override fun mouseReleased(e: MouseEvent) {
                val result = dragged ?: return
                dragged = null
                change(result)
                repaint()
            }
        }
        addMouseListener(mouse)
        addMouseMotionListener(mouse)
    }

    private fun drag(e: MouseEvent) {
        val result = ((e.x - RADIUS) * 10.0 / (width - RADIUS * 2)).roundToInt().coerceIn(0, 10) * 10
        if (result == dragged) return
        dragged = result
        preview(result)
        repaint()
    }

    override fun getPreferredSize(): Dimension = JBUI.size(170, 34)

    override fun paintComponent(g: Graphics) {
        val g2 = Look.smooth(g)
        val current = dragged ?: value()
        val y = RADIUS.toDouble()
        val x = RADIUS + (width - RADIUS * 2) * current / 100.0
        val half = JBUIScale.scale(2f).toDouble()
        g2.color = Look.LINE
        g2.fill(Look.rounded(0.0, y - half, width.toDouble(), half * 2, 2))
        g2.color = Look.SELECTED
        g2.fill(Look.rounded(0.0, y - half, x, half * 2, 2))
        g2.color = Look.ACCENT
        g2.fill(Ellipse2D.Double(x - RADIUS, 0.0, RADIUS * 2.0, RADIUS * 2.0))
        g2.font = JBFont.small()
        g2.color = Look.TEXT
        val metrics = g2.fontMetrics
        val base = height - metrics.descent
        val label = current.toString()
        g2.drawString("0", 0, base)
        if (current > 10) g2.drawString(label, (x - metrics.stringWidth(label) / 2).toInt().coerceAtMost(width - metrics.stringWidth(label)), base)
        g2.dispose()
    }

    private companion object {
        val RADIUS get() = JBUIScale.scale(8)
    }
}

/** A thin line between buttons. */
class Divider(private val length: Int) : JComponent() {
    override fun getPreferredSize(): Dimension = JBUI.size(9, length)
    override fun paintComponent(g: Graphics) {
        g.color = Look.LINE
        g.fillRect(width / 2, 0, 1, height)
    }
}

fun row(gap: Int, vararg parts: Component): JPanel = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
    isOpaque = false
    parts.forEachIndexed { i, part ->
        if (i > 0 && gap > 0) add(Box.createHorizontalStrut(JBUIScale.scale(gap)))
        add(part)
    }
}

fun caption(text: String) = JBLabel(text).apply {
    foreground = Look.TEXT
    font = JBFont.label().deriveFont(JBUIScale.scale(12f))
}
