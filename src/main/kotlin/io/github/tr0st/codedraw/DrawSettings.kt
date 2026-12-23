package io.github.tr0st.codedraw

import com.google.gson.JsonParser
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.colors.EditorColorsManager
import io.github.tr0st.codedraw.core.Align
import io.github.tr0st.codedraw.core.CellPoint
import io.github.tr0st.codedraw.core.DrawFormat
import io.github.tr0st.codedraw.core.Figure
import io.github.tr0st.codedraw.core.FigureType
import io.github.tr0st.codedraw.core.Head
import io.github.tr0st.codedraw.core.Label
import io.github.tr0st.codedraw.core.Style
import io.github.tr0st.codedraw.core.VAlign
import java.awt.Color

/** Last used style: new figures start with it. */
@Service(Service.Level.APP)
@State(name = "CodeDraw", storages = [Storage("code-draw.xml")])
class DrawSettings : PersistentStateComponent<DrawSettings.Values> {
    class Values {
        /** A figure in the format of `.draw` files. */
        var template = ""
        var keepTool = false
        var isPinned = false
        var isCollapsed = false
        var isSwitchShown = true
    }

    private var values = Values()
    private var template: Figure? = null

    override fun getState() = values
    override fun loadState(state: Values) {
        values = state
        template = null
    }

    var keepTool: Boolean
        get() = values.keepTool
        set(value) {
            values.keepTool = value
        }

    /** The tools stay above the code while it is edited. */
    var isPinned: Boolean
        get() = values.isPinned
        set(value) {
            values.isPinned = value
        }

    /** Pinned tools are hidden until the switch in the corner is pressed again. */
    var isCollapsed: Boolean
        get() = values.isCollapsed
        set(value) {
            values.isCollapsed = value
        }

    /** The switch in the corner of editors. */
    var isSwitchShown: Boolean
        get() = values.isSwitchShown
        set(value) {
            values.isSwitchShown = value
        }

    var style: Style
        get() = template().style
        set(value) = remember(template().copy(style = value))

    var label: Label
        get() = template().label!!
        set(value) = remember(template().copy(label = value.copy(text = "")))

    fun styleFor(type: FigureType): Style = style.let {
        it.copy(
            fill = if (type.isBox) it.fill else null,
            round = it.round && type == FigureType.RECT,
            startHead = if (type == FigureType.ARROW) it.startHead else Head.NONE,
            endHead = if (type == FigureType.ARROW) it.endHead else Head.NONE,
        )
    }

    fun labelFor(type: FigureType): Label = label.let {
        when {
            type == FigureType.TEXT -> it.copy(align = Align.LEFT, valign = VAlign.TOP)
            type == FigureType.BRACE -> it.copy(size = minOf(it.size, 1.0), align = Align.LEFT)
            type.isLinear -> it.copy(size = minOf(it.size, 1.0))
            else -> it
        }
    }

    private fun template(): Figure = template ?: (read() ?: default()).also { template = it }

    private fun read(): Figure? = values.template.takeIf { it.isNotEmpty() }?.let {
        try {
            DrawFormat.readFigure(JsonParser.parseString(it).asJsonObject, "template").takeIf { figure -> figure.label != null }
        } catch (e: RuntimeException) {
            logger<DrawSettings>().warn("Bad saved style: $it", e)
            null
        }
    }

    private fun default(): Figure {
        val color = Color(0xFF5555)
        val point = CellPoint(1, 1, 0.0, 0.0)
        val font = EditorColorsManager.getInstance().globalScheme.editorFontName
        return Figure(
            "template", FigureType.RECT, point, point, style = Style(color, 0.1, endHead = Head.ARROW),
            label = Label("", font, 2.0, color, Align.CENTER, VAlign.MIDDLE),
        )
    }

    private fun remember(figure: Figure) {
        template = figure
        values.template = DrawFormat.writeFigure(figure)
    }

    companion object {
        fun getInstance(): DrawSettings = service()
    }
}
