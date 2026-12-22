package io.github.tr0st.codedraw

import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.ColorPanel
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.FontComboBox
import com.intellij.ui.ScreenUtil
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import io.github.tr0st.codedraw.core.Align
import io.github.tr0st.codedraw.core.Figure
import io.github.tr0st.codedraw.core.FigureType
import io.github.tr0st.codedraw.core.Placed
import io.github.tr0st.codedraw.core.VAlign
import java.awt.Color
import java.awt.Point
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.JComponent
import javax.swing.JSpinner
import javax.swing.KeyStroke
import javax.swing.SpinnerNumberModel
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent

/** Text of a figure with its font and colors. Every change is passed to [preview]. */
class LabelDialog(private val overlay: DrawOverlay, private val placed: Placed, private val preview: (Figure) -> Unit) :
    DialogWrapper(overlay.project, false) {

    private val original = placed.figure
    private val isText = placed.type == FigureType.TEXT
    private val label = original.label ?: DrawSettings.getInstance().label.let {
        if (isText) it.copy(align = Align.LEFT, valign = VAlign.TOP) else if (placed.type.isLinear) it.copy(size = minOf(it.size, 1.0)) else it
    }

    private val text = JBTextArea(label.text, 3, 40).apply { lineWrap = true; wrapStyleWord = true }
    private val font = FontComboBox().apply { fontName = label.font }
    private val textSize = JSpinner(SpinnerNumberModel(label.size.coerceIn(0.5, 50.0), 0.5, 50.0, 0.5))
    private val textColor = colorPanel(label.color)
    private val align = ComboBox(Align.entries.toTypedArray()).apply { selectedItem = label.align }
    private val valign = ComboBox(VAlign.entries.toTypedArray()).apply { selectedItem = label.valign }
    private val borderColor = colorPanel(original.style.color)
    private val isFilled = JBCheckBox("Fill:", original.style.fill != null)
    private val fill = colorPanel(original.style.fill ?: Color(0x40, 0x40, 0x40, 0xC0))

    init {
        title = "Text and Colors"
        init()
        text.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = update()
        })
        textSize.addChangeListener { update() }
        listOf(font, align, valign).forEach { it.addActionListener { update() } }
        listOf(textColor, borderColor, fill).forEach { it.addActionListener { update() } }
        isFilled.addActionListener { update() }
        rootPane.registerKeyboardAction(
            { doOKAction() }, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.CTRL_DOWN_MASK), JComponent.WHEN_IN_FOCUSED_WINDOW,
        )
        setInitialLocationCallback(::locationNearFigure)
    }

    override fun createCenterPanel(): JComponent = FormBuilder.createFormBuilder().apply {
        addComponent(JBScrollPane(text))
        addLabeledComponent("Font:", font)
        addLabeledComponent("Text height, code lines:", textSize)
        addLabeledComponent("Text color:", textColor)
        if (placed.type.isBox) {
            addLabeledComponent("Horizontal:", align)
            addLabeledComponent("Vertical:", valign)
            addLabeledComponent("Border color:", borderColor)
            addLabeledComponent(isFilled, fill)
        } else if (isText) {
            addLabeledComponent("Align:", align)
        }
    }.panel

    override fun getPreferredFocusedComponent() = text

    private fun colorPanel(color: Color) = ColorPanel().apply {
        setSupportTransparency(true)
        selectedColor = color
    }

    private fun currentLabel() = label.copy(
        text = text.text, font = font.fontName ?: label.font, size = (textSize.value as Number).toDouble(),
        color = textColor.selectedColor ?: label.color, align = align.item, valign = valign.item,
    )

    fun result(): Figure {
        val style = if (!placed.type.isBox) original.style else original.style.copy(
            color = borderColor.selectedColor ?: original.style.color, fill = if (isFilled.isSelected) fill.selectedColor else null,
        )
        return original.copy(style = style, label = currentLabel().takeIf { it.text.isNotEmpty() })
    }

    private fun update() = preview(result())

    /** Below the figure or, if there is no room, above it, so that the preview stays visible. */
    private fun locationNearFigure(): Point {
        val b = EditorGeometry(overlay.editor).painter.bounds(placed).bounds
        val top = Point(b.x, b.y).also { SwingUtilities.convertPointToScreen(it, overlay) }
        val gap = JBUI.scale(12)
        val below = top.y + b.height + gap
        val screen = ScreenUtil.getScreenRectangle(top)
        val fits = below + size.height <= screen.y + screen.height
        return Point(top.x, if (fits) below else maxOf(screen.y, top.y - gap - size.height))
    }

    override fun doOKAction() {
        textSize.commitEdit()
        val settings = DrawSettings.getInstance()
        val used = currentLabel()
        // Texts and arrows have their own alignment and size, which boxes should not inherit.
        settings.label = if (placed.type.isBox) used else settings.label.copy(font = used.font, color = used.color)
        if (placed.type.isBox) result().style.let { settings.style = settings.style.copy(color = it.color, fill = it.fill) }
        super.doOKAction()
    }
}
