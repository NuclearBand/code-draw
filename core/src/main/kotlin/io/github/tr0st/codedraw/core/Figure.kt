package io.github.tr0st.codedraw.core

import java.awt.Color

/**
 * A point tied to the text: 1-based line and column of a symbol plus a position inside its cell,
 * where (0, 0) is the top left corner and (1, 1) is the bottom right one. The column may be past the line end.
 * [code] is the trimmed text of the line, by which the line is found again if the file was edited elsewhere.
 */
data class CellPoint(val line: Int, val col: Int, val x: Double, val y: Double, val code: String? = null)

/** A distance in symbol widths and line heights. */
data class Offset(val dx: Double, val dy: Double)

enum class FigureType {
    LINE, ARROW, RECT, ELLIPSE, DIAMOND, TEXT, CURVE, BRACE, BUBBLE;

    /** Its ends may be attached to other figures. */
    val isConnector get() = this == LINE || this == ARROW

    /** It is set by two ends and the middle, which may be pulled aside. */
    val isLinear get() = isConnector || this == BRACE

    /** It is set by the opposite corners. */
    val isBox get() = this == RECT || this == ELLIPSE || this == DIAMOND || this == BUBBLE
    val hasEnd get() = isLinear || isBox

    /** Connectors may be attached to it. */
    val isTarget get() = isBox || this == TEXT || this == BRACE
}

enum class Dash { SOLID, DASHED, DOTTED }
enum class FillStyle { SOLID, HACHURE, CROSS }
enum class Head { NONE, ARROW, TRIANGLE, DOT, BAR }
enum class Align { LEFT, CENTER, RIGHT }
enum class VAlign { TOP, MIDDLE, BOTTOM }

/** [size] is in code lines: text of size 2 takes exactly two of them. */
data class Label(
    val text: String,
    val font: String,
    val size: Double,
    val color: Color,
    val align: Align = Align.LEFT,
    val valign: VAlign = VAlign.TOP,
)

/** [width] is in line heights, so that drawings scale together with the code. */
data class Style(
    val color: Color,
    val width: Double,
    val fill: Color? = null,
    val fillStyle: FillStyle = FillStyle.SOLID,
    val dash: Dash = Dash.SOLID,
    /** 0 is neat, 1 and 2 look drawn by hand. */
    val rough: Int = 0,
    val round: Boolean = false,
    /** In percent. */
    val opacity: Int = 100,
    val startHead: Head = Head.NONE,
    val endHead: Head = Head.NONE,
)

/**
 * [to] is set for lines, arrows and boxes. A curve is [points] relative to [from]: if every point was tied
 * to the text, a line inserted in the middle would tear it apart.
 */
data class Figure(
    val id: String,
    /** Null for a figure written by a newer version: it is not shown, but [raw] is kept in the file. */
    val type: FigureType?,
    val from: CellPoint,
    val to: CellPoint? = null,
    val points: List<Offset> = emptyList(),
    /** How far the middle of a line or an arrow is pulled aside, or where the tip of a brace is from the middle of its ends. */
    val bend: Offset? = null,
    /** Where the tail of a bubble points to, from the center of the bubble before it is turned. */
    val tail: Offset? = null,
    /** Clockwise around the center, in degrees. Linear figures have none, since their ends are turned themselves. */
    val angle: Double = 0.0,
    /** Ids of the figures the ends are attached to. */
    val fromShape: String? = null,
    val toShape: String? = null,
    val style: Style,
    val label: Label? = null,
    val link: Link? = null,
    /** Trimmed text of the lines that [links] lead to. */
    val linkCode: Map<Link, String> = emptyMap(),
    val raw: String? = null,
) {
    /** Its own link and those in the text. */
    val links: List<Link> by lazy { listOfNotNull(link) + label?.text?.lines().orEmpty().flatMap { line -> Link.read(line).links.map { it.second } } }

    companion object {
        private const val ID_SYMBOLS = "abcdefghijkmnpqrstuvwxyz23456789"

        fun newId(used: Set<String>): String {
            while (true) {
                val id = String(CharArray(4) { ID_SYMBOLS.random() })
                if (id !in used) return id
            }
        }
    }
}
