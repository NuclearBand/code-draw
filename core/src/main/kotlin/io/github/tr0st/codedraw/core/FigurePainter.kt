package io.github.tr0st.codedraw.core

import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.font.FontRenderContext
import java.awt.geom.AffineTransform
import java.awt.geom.Area
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.PathIterator
import java.awt.geom.Point2D
import java.awt.geom.QuadCurve2D
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/** A figure with the ends in pixels. */
data class Placed(val figure: Figure, val a: Point2D.Double, val b: Point2D.Double?) {
    val type: FigureType get() = requireNotNull(figure.type)

    fun move(dx: Double, dy: Double) = copy(a = Point2D.Double(a.x + dx, a.y + dy), b = b?.let { Point2D.Double(it.x + dx, it.y + dy) })
}

/** Geometry and painting of figures over a text grid with the given cell size. */
class FigurePainter(
    val lineHeight: Double,
    val charWidth: Double,
    private val font: (String) -> Font = { Font(it, Font.PLAIN, 1) },
) {
    /** A part of a row, either the whole of a link in it or a text without links. */
    private class Piece(val text: String, val area: Rectangle2D.Double, val baseline: Double, val link: Link?)
    private class Text(val font: Font, val pieces: List<Piece>, val bounds: Rectangle2D.Double, val rows: List<Row>)

    /** A row of a text as it is shown: its symbols are those of the whole text from [start]. */
    internal class Row(val start: Int, val text: String, val x: Double, val top: Double)

    /** Places of the symbols of a text that is being edited, before the figure is turned. */
    class TextPlaces internal constructor(private val font: Font, internal val rows: List<Row>, val bounds: Rectangle2D.Double, val rowHeight: Double) {
        private fun width(row: Row, length: Int) = font.getStringBounds(row.text.substring(0, length), CONTEXT).width
        private fun rowOf(offset: Int) = rows.indexOfLast { it.start <= offset }.coerceAtLeast(0)

        /** The top of the caret before the symbol. */
        fun caret(offset: Int): Point2D.Double = rows[rowOf(offset)].let {
            Point2D.Double(it.x + width(it, (offset - it.start).coerceIn(0, it.text.length)), it.top)
        }

        fun offsetAt(point: Point2D): Int {
            val row = rows.lastOrNull { it.top <= point.y } ?: rows.first()
            return row.start + (0..row.text.length).minBy { abs(row.x + width(row, it) - point.x) }
        }

        fun selection(from: Int, to: Int): List<Rectangle2D.Double> = rows.mapNotNull { row ->
            val start = maxOf(from, row.start) - row.start
            val end = minOf(to, row.start + row.text.length) - row.start
            if (start >= end) null else (row.x + width(row, start)).let { Rectangle2D.Double(it, row.top, row.x + width(row, end) - it, rowHeight) }
        }
    }

    /** Moves attached ends of arrows to the borders of their figures. */
    fun connect(all: List<Placed>): List<Placed> {
        val byId = all.associateBy { it.figure.id }
        fun target(id: String?) = byId[id]?.takeIf { it.type.isTarget }
        return all.map { p ->
            val b = p.b
            if (!p.type.isConnector || b == null) return@map p
            val start = target(p.figure.fromShape)
            val end = target(p.figure.toShape)
            if (start == null && end == null) return@map p
            val from = start?.let(::aim) ?: p.a
            val to = end?.let(::aim) ?: b
            val control = p.figure.bend?.let { control(from, to, it) }
            p.copy(a = start?.let { border(it, control ?: to) } ?: p.a, b = end?.let { border(it, control ?: from) } ?: b)
        }
    }

    fun outline(p: Placed): Shape = turned(p, shape(p))

    /** The outline before the figure is turned. */
    private fun shape(p: Placed): Shape {
        val b = p.b ?: p.a
        val box = rect(p.a, b)
        return when (p.type) {
            FigureType.LINE, FigureType.ARROW -> {
                val bend = p.figure.bend ?: return Line2D.Double(p.a, b)
                QuadCurve2D.Double().apply { setCurve(p.a, control(p.a, b, bend), b) }
            }
            FigureType.RECT ->
                if (p.figure.style.round) minOf(lineHeight, box.width / 2, box.height / 2).let {
                    RoundRectangle2D.Double(box.x, box.y, box.width, box.height, it, it)
                } else box
            FigureType.ELLIPSE -> Ellipse2D.Double(box.x, box.y, box.width, box.height)
            FigureType.DIAMOND -> Path2D.Double().apply {
                moveTo(box.centerX, box.y)
                lineTo(box.maxX, box.centerY)
                lineTo(box.centerX, box.maxY)
                lineTo(box.x, box.centerY)
                closePath()
            }
            FigureType.BRACE -> Brace(p).shape()
            FigureType.BUBBLE -> bubble(p, box)
            FigureType.TEXT -> layout(p)?.bounds ?: Rectangle2D.Double(p.a.x, p.a.y, charWidth, lineHeight)
            FigureType.CURVE -> smooth(p.figure.points.map { Point2D.Double(p.a.x + it.dx * charWidth, p.a.y + it.dy * lineHeight) })
        }
    }

    /** Bounds of the figure itself, without a label sticking out. */
    fun bounds(p: Placed): Rectangle2D = outline(p).bounds2D

    /** The place of the figure before it is turned, without the tail of a bubble. */
    fun box(p: Placed): Rectangle2D.Double =
        if (p.type.isBox) rect(p.a, p.b ?: p.a) else shape(p).bounds2D.let { Rectangle2D.Double(it.x, it.y, it.width, it.height) }

    /** Everything that may be painted. */
    fun paintedBounds(p: Placed): Rectangle2D {
        val margin = strokeWidth(p.figure.style) + p.figure.style.rough * ROUGHNESS * lineHeight * 2 +
            (if (p.type.isConnector) headSize(p.figure.style) else 0.0) + 2
        val b = shape(p).bounds2D
        val area = inset(b, -margin, -margin)
        layout(p)?.let { area.add(it.bounds) }
        linkIcon(p)?.let { area.add(inset(it, -margin, -margin)) }
        return turned(p, area).bounds2D
    }

    /** A text [isEdited] is shown with the addresses of its links. */
    fun paint(target: Graphics2D, p: Placed, isEdited: Boolean = false) {
        val g = target.create() as Graphics2D
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.transform(turn(p))
            val style = p.figure.style
            if (style.opacity < 100) g.composite = AlphaComposite.SrcOver.derive(style.opacity.coerceIn(0, 100) / 100f)
            val text = layout(p, isEdited)
            val shape = shape(p)
            if (style.fill != null && !p.type.isLinear) paintFill(g, shape, style)
            if (p.type != FigureType.TEXT) {
                val g2 = g.create() as Graphics2D
                if (p.type.isConnector && text != null) {
                    // The line does not cross its own label.
                    val visible = Area(paintedBounds(p)).apply { subtract(Area(text.bounds)) }
                    g2.clip(visible)
                }
                paintStroke(g2, shape, p.figure)
                g2.dispose()
                if (p.type.isConnector) paintHeads(g, p)
            }
            if (text != null) paintText(g, text, p.figure.label!!)
            linkIcon(p)?.let { paintLinkIcon(g, it, p.figure) }
        } finally {
            g.dispose()
        }
    }

    // Turning

    /** What turns the figure from the position its [box] is given for. */
    fun turn(p: Placed): AffineTransform {
        if (p.type.isLinear || p.figure.angle == 0.0) return AffineTransform()
        val box = box(p)
        return AffineTransform.getRotateInstance(Math.toRadians(p.figure.angle), box.centerX, box.centerY)
    }

    private fun turned(p: Placed, shape: Shape): Shape = turn(p).let { if (it.isIdentity) shape else it.createTransformedShape(shape) }

    /** Where a point of the figure gets when the figure is turned. */
    fun turned(p: Placed, point: Point2D): Point2D.Double = Point2D.Double().also { turn(p).transform(point, it) }

    /** The reverse of [turned]. */
    fun unturned(p: Placed, point: Point2D): Point2D.Double = Point2D.Double().also { turn(p).inverseTransform(point, it) }

    /** [box] with a margin, turned together with the figure. */
    fun frame(p: Placed, margin: Double): Shape = turned(p, inset(box(p), -margin, -margin))

    /** The point around which the figures are turned together. */
    fun pivot(figures: List<Placed>): Point2D.Double {
        val single = figures.singleOrNull()
        if (single?.type?.isLinear == true) return Point2D.Double((single.a.x + single.b!!.x) / 2, (single.a.y + single.b.y) / 2)
        val area = if (single != null) box(single) else figures.map(::bounds).reduce { a, b -> a.createUnion(b) }
        return Point2D.Double(area.centerX, area.centerY)
    }

    fun rotate(p: Placed, pivot: Point2D, degrees: Double): Placed {
        val turn = AffineTransform.getRotateInstance(Math.toRadians(degrees), pivot.x, pivot.y)
        fun turned(point: Point2D) = Point2D.Double().also { turn.transform(point, it) }
        if (p.type.isLinear) {
            val bend = p.figure.bend?.let { bend ->
                val pulled = turn.deltaTransform(Point2D.Double(bend.dx * charWidth, bend.dy * lineHeight), null)
                Offset(pulled.x / charWidth, pulled.y / lineHeight)
            }
            return p.copy(figure = p.figure.copy(bend = bend), a = turned(p.a), b = p.b?.let(::turned))
        }
        val center = box(p).let { Point2D.Double(it.centerX, it.centerY) }
        val angle = ((p.figure.angle + degrees) % 360 + 360) % 360
        return turned(center).let { p.copy(figure = p.figure.copy(angle = angle)).move(it.x - center.x, it.y - center.y) }
    }

    /** Mirrors the figure from left to right or upside down, except for its text. */
    fun flip(p: Placed, pivot: Point2D, isHorizontal: Boolean): Placed {
        fun mirrored(point: Point2D) =
            if (isHorizontal) Point2D.Double(2 * pivot.x - point.x, point.y) else Point2D.Double(point.x, 2 * pivot.y - point.y)
        // Zero is added to get rid of the negative one.
        fun mirrored(offset: Offset) = if (isHorizontal) Offset(-offset.dx + 0.0, offset.dy) else Offset(offset.dx, -offset.dy + 0.0)
        val f = p.figure
        val angle = (360 - f.angle) % 360
        if (p.type == FigureType.TEXT) {
            val center = box(p).let { Point2D.Double(it.centerX, it.centerY) }
            return mirrored(center).let { p.copy(figure = f.copy(angle = angle)).move(it.x - center.x, it.y - center.y) }
        }
        val figure = f.copy(bend = f.bend?.let(::mirrored), tail = f.tail?.let(::mirrored), points = f.points.map(::mirrored), angle = angle)
        return p.copy(figure = figure, a = mirrored(p.a), b = p.b?.let(::mirrored))
    }

    /** Changes the size of the figure together with its text, so that the [fixed] point stays. */
    fun scale(p: Placed, fixed: Point2D, factor: Double): Placed {
        fun scaled(point: Point2D) = Point2D.Double(fixed.x + (point.x - fixed.x) * factor, fixed.y + (point.y - fixed.y) * factor)
        fun scaled(offset: Offset) = Offset(offset.dx * factor, offset.dy * factor)
        val f = p.figure
        val label = f.label?.let { it.copy(size = maxOf(0.1, Math.round(it.size * factor * 100) / 100.0)) }
        val figure = f.copy(bend = f.bend?.let(::scaled), tail = f.tail?.let(::scaled), points = f.points.map(::scaled), label = label)
        return p.copy(figure = figure, a = scaled(p.a), b = p.b?.let(::scaled))
    }

    /** The figure under the point: first the one whose line or fill is hit, then the smallest one around the point. */
    fun find(all: List<Placed>, point: Point2D): Placed? =
        all.lastOrNull { hits(it, point) }
            ?: all.filter { it.type.isBox && outline(it).contains(point) }.minByOrNull { p -> bounds(p).let { it.width * it.height } }

    fun hits(p: Placed, at: Point2D): Boolean {
        val point = unturned(p, at)
        if (layout(p)?.bounds?.contains(point) == true || linkIcon(p)?.contains(point) == true) return true
        val shape = shape(p)
        if ((p.type == FigureType.TEXT || p.figure.style.fill != null && !p.type.isLinear) && shape.contains(point)) return true
        return BasicStroke(maxOf(strokeWidth(p.figure.style).toFloat(), HIT_WIDTH)).createStrokedShape(shape).contains(point)
    }

    /** Places where the figure can be clicked to follow a link. The link of the figure itself is on its icon and its text. */
    fun linkAreas(p: Placed): List<Pair<Shape, Link>> {
        if (p.figure.links.isEmpty()) return emptyList()
        val text = layout(p)
        val inText = text?.pieces.orEmpty().mapNotNull { piece -> piece.link?.let { piece.area to it } }
        val own = p.figure.link?.let { link -> listOfNotNull(linkIcon(p), text?.bounds).map { it to link } }.orEmpty()
        return (inText + own).map { (area, link) -> turned(p, area) to link }
    }

    /** The point a line passes in the middle or the tip of a brace. Pulling it changes [Figure.bend]. */
    fun middle(p: Placed): Point2D.Double {
        if (p.type == FigureType.BRACE) return Brace(p).tip
        val b = p.b ?: p.a
        val bend = p.figure.bend ?: Offset(0.0, 0.0)
        return Point2D.Double((p.a.x + b.x) / 2 + bend.dx * charWidth, (p.a.y + b.y) / 2 + bend.dy * lineHeight)
    }

    /** Size of the text in columns and lines. */
    fun measure(label: Label): Offset {
        val font = labelFont(label)
        val rows = label.text.lines().map { Link.read(it).text }
        return Offset(rows.maxOf { font.getStringBounds(it, CONTEXT).width } / charWidth, rows.size * label.size)
    }

    fun labelFont(label: Label): Font {
        val sample = font(label.font).deriveFont(100f)
        val height = sample.getLineMetrics("Ag", CONTEXT).height
        return sample.deriveFont((100 * label.size * lineHeight / height).toFloat())
    }

    /** Null if the figure has no label. An empty one still has a place for the caret. */
    fun textPlaces(p: Placed): TextPlaces? =
        layout(p, true)?.let { TextPlaces(it.font, it.rows, it.bounds, p.figure.label!!.size * lineHeight) }

    /** The height a box must have for its text to fit. */
    fun neededHeight(p: Placed, isEdited: Boolean): Double = (layout(p, isEdited)?.bounds?.height ?: 0.0) / when (p.type) {
        FigureType.ELLIPSE -> 1 - ELLIPSE_INSET * 2
        FigureType.DIAMOND -> 0.5
        else -> 1.0
    }

    private fun layout(p: Placed, isEdited: Boolean = false): Text? {
        val label = p.figure.label ?: return null
        if (label.text.isEmpty() && !isEdited) return null
        val font = labelFont(label)
        fun width(text: String) = font.getStringBounds(text, CONTEXT).width
        val rowHeight = label.size * lineHeight
        val box = rect(p.a, p.b ?: p.a)
        val inner = when (p.type) {
            FigureType.RECT, FigureType.BUBBLE -> inset(box, charWidth / 2, 0.0)
            FigureType.ELLIPSE -> inset(box, box.width * ELLIPSE_INSET, box.height * ELLIPSE_INSET)
            FigureType.DIAMOND -> inset(box, box.width / 4, box.height / 4)
            else -> null
        }
        val starts = ArrayList<Int>()
        var lineStart = 0
        val rows = label.text.lines().flatMap { source ->
            val line = if (isEdited) LinkedText(source, emptyList()) else Link.read(source)
            val ranges = if (inner == null) listOf(line.text.indices) else wrap(line.text, inner.width, ::width)
            ranges.mapTo(starts) { lineStart + it.first }
            lineStart += source.length + 1
            ranges.map { line to it }
        }
        val widths = rows.map { (line, range) -> width(line.text.substring(range)) }
        val textWidth = widths.max()
        val textHeight = rows.size * rowHeight
        val area = when {
            inner != null -> inner
            p.type == FigureType.BRACE -> Brace(p).labelArea(textWidth, textHeight)
            p.type.isLinear -> middle(p).let { Rectangle2D.Double(it.x - textWidth / 2, it.y - textHeight / 2, textWidth, textHeight) }
            else -> Rectangle2D.Double(p.a.x, p.a.y, textWidth, textHeight)
        }
        val top = when (label.valign) {
            VAlign.TOP -> area.y
            VAlign.MIDDLE -> area.centerY - textHeight / 2
            VAlign.BOTTOM -> area.maxY - textHeight
        }
        val ascent = font.getLineMetrics("Ag", CONTEXT).ascent
        var left = Double.MAX_VALUE
        val places = ArrayList<Row>()
        val pieces = rows.flatMapIndexed { i, (line, range) ->
            val x = when (label.align) {
                Align.LEFT -> area.x
                Align.CENTER -> area.centerX - widths[i] / 2
                Align.RIGHT -> area.maxX - widths[i]
            }
            left = minOf(left, x)
            val y = top + i * rowHeight
            places.add(Row(starts[i], line.text.substring(range), x, y))
            split(line, range).map { (part, link) ->
                val start = x + width(line.text.substring(range.first, part.first))
                val text = line.text.substring(part)
                Piece(text, Rectangle2D.Double(start, y, width(text), rowHeight), y + ascent, link)
            }
        }
        return Text(font, pieces, Rectangle2D.Double(left, top, textWidth, textHeight), places)
    }

    /** Parts of the range of the line, which are links and texts between them. */
    private fun split(line: LinkedText, range: IntRange): List<Pair<IntRange, Link?>> {
        val parts = ArrayList<Pair<IntRange, Link?>>()
        var start = range.first
        for ((place, link) in line.links) {
            val part = maxOf(place.first, range.first)..minOf(place.last, range.last)
            if (part.isEmpty()) continue
            if (start < part.first) parts.add((start until part.first) to null)
            parts.add(part to link)
            start = part.last + 1
        }
        if (start <= range.last) parts.add((start..range.last) to null)
        return parts
    }

    /** Ranges of the rows into which the line is broken at spaces. A word wider than a row is broken, too. */
    private fun wrap(line: String, width: Double, measure: (String) -> Double): List<IntRange> {
        val rows = ArrayList<IntRange>()
        var start = 0
        var end = 0
        var word = 0
        while (word <= line.length) {
            val wordEnd = line.indexOf(' ', word).let { if (it < 0) line.length else it }
            if (start == end) {
                start = word
            } else if (measure(line.substring(start, wordEnd)) > width) {
                rows.add(start until end)
                start = word
            }
            while (start < wordEnd && measure(line.substring(start, wordEnd)) > width) {
                var cut = line.offsetByCodePoints(start, 1)
                while (cut < wordEnd && measure(line.substring(start, line.offsetByCodePoints(cut, 1))) <= width) cut = line.offsetByCodePoints(cut, 1)
                if (cut >= wordEnd) break
                rows.add(start until cut)
                start = cut
            }
            end = wordEnd
            word = wordEnd + 1
        }
        return rows + listOf(start until end)
    }

    private fun paintText(g: Graphics2D, text: Text, label: Label) {
        g.font = text.font
        g.color = label.color
        g.stroke = BasicStroke(maxOf(1.0, label.size * lineHeight * 0.05).toFloat())
        for (piece in text.pieces) {
            g.drawString(piece.text, piece.area.x.toFloat(), piece.baseline.toFloat())
            val y = piece.baseline + label.size * lineHeight * 0.1
            if (piece.link != null) g.draw(Line2D.Double(piece.area.x, y, piece.area.maxX, y))
        }
    }

    /** Place of the arrow that shows that the figure itself is a link. */
    private fun linkIcon(p: Placed): Rectangle2D.Double? {
        if (p.figure.link == null) return null
        val size = lineHeight * 0.6
        val gap = lineHeight * 0.25
        val text = layout(p)?.bounds
        return when {
            text != null && !p.type.isBox -> {
                val isLeft = p.type == FigureType.BRACE && Brace(p).out.dx < -0.5
                Rectangle2D.Double(if (isLeft) text.x - gap - size else text.maxX + gap, text.y + gap, size, size)
            }
            p.type == FigureType.BRACE -> Brace(p).labelArea(size, size)
            p.type.isLinear -> middle(p).let { Rectangle2D.Double(it.x + gap, it.y - gap - size, size, size) }
            else -> box(p).let { Rectangle2D.Double(it.maxX + gap, it.y, size, size) }
        }
    }

    private fun paintLinkIcon(g: Graphics2D, area: Rectangle2D.Double, figure: Figure) {
        g.color = figure.label?.color ?: figure.style.color
        g.stroke = BasicStroke(maxOf(1.0, lineHeight * 0.08).toFloat(), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        fun x(part: Double) = area.x + area.width * part
        fun y(part: Double) = area.y + area.height * part
        g.draw(Line2D.Double(x(0.1), y(0.9), x(0.9), y(0.1)))
        g.draw(Path2D.Double().apply { moveTo(x(0.3), y(0.1)); lineTo(x(0.9), y(0.1)); lineTo(x(0.9), y(0.7)) })
    }

    private fun paintFill(g: Graphics2D, outline: Shape, style: Style) {
        g.color = style.fill
        if (style.fillStyle == FillStyle.SOLID) {
            g.fill(outline)
            return
        }
        val hatch = g.create() as Graphics2D
        hatch.clip(outline)
        hatch.stroke = BasicStroke(maxOf(1.0, lineHeight * 0.05).toFloat())
        val b = outline.bounds2D
        val step = lineHeight * 0.4
        var x = b.x - b.height
        while (x < b.maxX) {
            hatch.draw(Line2D.Double(x, b.maxY, x + b.height, b.y))
            if (style.fillStyle == FillStyle.CROSS) hatch.draw(Line2D.Double(x, b.y, x + b.height, b.maxY))
            x += step
        }
        hatch.dispose()
    }

    private fun paintStroke(g: Graphics2D, outline: Shape, figure: Figure) {
        val style = figure.style
        val width = strokeWidth(style).toFloat()
        val dash = when (style.dash) {
            Dash.SOLID -> null
            Dash.DASHED -> floatArrayOf((lineHeight * 0.45).toFloat(), (lineHeight * 0.3).toFloat() + width)
            Dash.DOTTED -> floatArrayOf(0.1f, width * 1.5f + (lineHeight * 0.12).toFloat())
        }
        g.color = style.color
        g.stroke = BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 10f, dash, 0f)
        if (style.rough == 0) {
            g.draw(outline)
            return
        }
        // Dashes of two passes would fill the gaps of each other.
        repeat(if (dash == null) 2 else 1) { pass -> g.draw(sketch(outline, style.rough, figure.id.hashCode() * 31 + pass)) }
    }

    /** Shifts the outline by smooth noise. The seed is constant, so the figure does not tremble when repainted. */
    private fun sketch(outline: Shape, rough: Int, seed: Int): Shape {
        val random = Random(seed)
        val knots = List(256) { Offset(random.nextDouble(-1.0, 1.0), random.nextDouble(-1.0, 1.0)) }
        fun noise(position: Double): Offset {
            val i = floor(position).toInt()
            val t = position - i
            val k = t * t * (3 - 2 * t)
            val from = knots[i % knots.size]
            val to = knots[(i + 1) % knots.size]
            return Offset(from.dx + (to.dx - from.dx) * k, from.dy + (to.dy - from.dy) * k)
        }

        val result = Path2D.Double()
        val step = lineHeight * 0.2
        val amplitude = rough * ROUGHNESS * lineHeight
        var length = 0.0
        segments(outline) { a, b, isFirst ->
            val distance = a.distance(b)
            val count = maxOf(1, ceil(distance / step).toInt())
            for (i in (if (isFirst) 0 else 1)..count) {
                val t = i.toDouble() / count
                val shift = noise((length + distance * t) / (lineHeight * 1.8))
                val x = a.x + (b.x - a.x) * t + shift.dx * amplitude
                val y = a.y + (b.y - a.y) * t + shift.dy * amplitude
                if (isFirst && i == 0) result.moveTo(x, y) else result.lineTo(x, y)
            }
            length += distance
        }
        return result
    }

    private fun paintHeads(g: Graphics2D, p: Placed) {
        val b = p.b ?: return
        val aim = p.figure.bend?.let { control(p.a, b, it) }
        paintHead(g, p.figure.style, p.figure.style.startHead, p.a, aim ?: b)
        paintHead(g, p.figure.style, p.figure.style.endHead, b, aim ?: p.a)
    }

    private fun paintHead(g: Graphics2D, style: Style, head: Head, tip: Point2D, from: Point2D) {
        if (head == Head.NONE || tip.distance(from) < 1) return
        val size = headSize(style)
        val direction = atan2(from.y - tip.y, from.x - tip.x)
        fun at(angle: Double, distance: Double) =
            Point2D.Double(tip.x + cos(direction + angle) * distance, tip.y + sin(direction + angle) * distance)
        g.color = style.color
        g.stroke = BasicStroke(strokeWidth(style).toFloat(), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        when (head) {
            Head.ARROW, Head.TRIANGLE -> {
                val left = at(0.45, size)
                val right = at(-0.45, size)
                val path = Path2D.Double().apply { moveTo(left.x, left.y); lineTo(tip.x, tip.y); lineTo(right.x, right.y) }
                if (head == Head.TRIANGLE) {
                    path.closePath()
                    g.fill(path)
                }
                g.draw(path)
            }
            Head.DOT -> (size * 0.3).let { g.fill(Ellipse2D.Double(tip.x - it, tip.y - it, it * 2, it * 2)) }
            Head.BAR -> g.draw(Line2D.Double(at(Math.PI / 2, size / 2), at(-Math.PI / 2, size / 2)))
            Head.NONE -> Unit
        }
    }

    private fun headSize(style: Style) = maxOf(lineHeight * 0.65, strokeWidth(style) * 3)
    private fun strokeWidth(style: Style) = maxOf(1.0, style.width * lineHeight)

    /** The point a connector attached to the figure is directed to. */
    private fun aim(p: Placed): Point2D.Double {
        val label = if (p.type == FigureType.BRACE) layout(p)?.bounds ?: return Brace(p).tip else box(p)
        return Point2D.Double(label.centerX, label.centerY)
    }

    /** Where the way from the center of the figure to [outside] leaves the figure. */
    private fun border(p: Placed, outside: Point2D): Point2D.Double {
        val label = if (p.type == FigureType.BRACE) layout(p)?.bounds ?: return Brace(p).outside(GAP * lineHeight) else null
        val center = aim(p)
        val length = center.distance(outside)
        if (length < 1) return center
        var farthest = 0.0
        segments(label ?: outline(p)) { a, b, _ ->
            val dx = outside.x - center.x
            val dy = outside.y - center.y
            val ex = b.x - a.x
            val ey = b.y - a.y
            val d = dx * ey - dy * ex
            if (abs(d) > 1e-9) {
                val t = ((a.x - center.x) * ey - (a.y - center.y) * ex) / d
                val u = ((a.x - center.x) * dy - (a.y - center.y) * dx) / d
                if (t > 0 && u in -1e-6..1.000001) farthest = maxOf(farthest, t)
            }
        }
        val t = farthest + GAP * lineHeight / length
        return Point2D.Double(center.x + (outside.x - center.x) * t, center.y + (outside.y - center.y) * t)
    }

    /** Control point of the quadratic curve that passes [bend] away from the middle of the line. */
    private fun control(a: Point2D, b: Point2D, bend: Offset) =
        Point2D.Double((a.x + b.x) / 2 + 2 * bend.dx * charWidth, (a.y + b.y) / 2 + 2 * bend.dy * lineHeight)

    /** The tip of the tail before the bubble is turned. */
    fun tail(p: Placed): Point2D.Double {
        val box = box(p)
        val tail = p.figure.tail ?: return Point2D.Double(box.x + box.width * 0.2, box.maxY + lineHeight * 0.9)
        return Point2D.Double(box.centerX + tail.dx * charWidth, box.centerY + tail.dy * lineHeight)
    }

    private fun bubble(p: Placed, box: Rectangle2D.Double): Shape {
        val round = minOf(lineHeight * 1.2, box.width, box.height)
        val body = RoundRectangle2D.Double(box.x, box.y, box.width, box.height, round, round)
        val tip = tail(p)
        if (box.isEmpty || box.contains(tip)) return body
        val dx = tip.x - box.centerX
        val dy = tip.y - box.centerY

        /** The place on a side of the box where the tail grows, by the place where the way to the tip crosses the side. */
        fun base(crossing: Double, side: Double): Pair<Double, Double> {
            val half = minOf(lineHeight * 0.45, side * 0.2)
            val limit = maxOf(0.0, (side - round) / 2 - half)
            return crossing.coerceIn(-limit, limit).let { it - half to it + half }
        }

        val tail = Path2D.Double()
        if (abs(dy) * box.width >= abs(dx) * box.height) {
            val (from, to) = base(dx * box.height / 2 / abs(dy), box.width)
            val side = if (dy > 0) box.maxY - 1 else box.y + 1
            tail.moveTo(box.centerX + from, side)
            tail.lineTo(tip.x, tip.y)
            tail.lineTo(box.centerX + to, side)
        } else {
            val (from, to) = base(dy * box.width / 2 / abs(dx), box.height)
            val side = if (dx > 0) box.maxX - 1 else box.x + 1
            tail.moveTo(side, box.centerY + from)
            tail.lineTo(tip.x, tip.y)
            tail.lineTo(side, box.centerY + to)
        }
        tail.closePath()
        return Area(body).apply { add(Area(tail)) }
    }

    /** A curly brace between two ends. It points to the right if drawn downwards. */
    private inner class Brace(p: Placed) {
        private val a = p.a
        private val b = p.b ?: p.a
        private val length = a.distance(b)
        private val along = if (length < 1e-6) Offset(0.0, 1.0) else Offset((b.x - a.x) / length, (b.y - a.y) / length)
        private val side = Offset(along.dy, -along.dx)
        private val pulled = p.figure.bend?.let { Offset(it.dx * charWidth, it.dy * lineHeight) }
        private val depth = pulled?.let { it.dx * side.dx + it.dy * side.dy } ?: (lineHeight * 0.6)
        private val place = (length / 2 + (pulled?.let { it.dx * along.dx + it.dy * along.dy } ?: 0.0)).coerceIn(length * 0.1, length * 0.9)

        /** Where the brace points to. */
        val out = if (depth < 0) Offset(-side.dx, -side.dy) else side
        val tip = at(place, depth)

        private fun at(distance: Double, aside: Double) =
            Point2D.Double(a.x + along.dx * distance + side.dx * aside, a.y + along.dy * distance + side.dy * aside)

        fun outside(gap: Double) = Point2D.Double(tip.x + out.dx * gap, tip.y + out.dy * gap)

        /** Next to the tip. */
        fun labelArea(width: Double, height: Double): Rectangle2D.Double {
            val center = outside(lineHeight * 0.3 + abs(out.dx) * width / 2 + abs(out.dy) * height / 2)
            return Rectangle2D.Double(center.x - width / 2, center.y - height / 2, width, height)
        }

        fun shape(): Shape = Path2D.Double().apply {
            val spine = depth / 2
            val round = minOf(abs(depth) * 0.6, place / 2, (length - place) / 2)
            fun line(distance: Double) = at(distance, spine).let { lineTo(it.x, it.y) }
            fun corner(distance: Double, end: Point2D.Double) = at(distance, spine).let { quadTo(it.x, it.y, end.x, end.y) }
            moveTo(a.x, a.y)
            corner(0.0, at(round, spine))
            line(place - round)
            corner(place, tip)
            corner(place, at(place + round, spine))
            line(length - round)
            corner(length, b)
        }
    }

    companion object {
        /** How far from its box the text of an ellipse is, as a part of the size. */
        private const val ELLIPSE_INSET = 0.146
        private const val HIT_WIDTH = 8f
        private const val ROUGHNESS = 0.06
        private const val GAP = 0.2
        private val CONTEXT = FontRenderContext(AffineTransform(), true, true)

        fun rect(a: Point2D, b: Point2D) =
            Rectangle2D.Double(minOf(a.x, b.x), minOf(a.y, b.y), abs(a.x - b.x), abs(a.y - b.y))

        private fun inset(r: Rectangle2D, dx: Double, dy: Double) =
            Rectangle2D.Double(r.x + dx, r.y + dy, maxOf(0.0, r.width - 2 * dx), maxOf(0.0, r.height - 2 * dy))

        /** Input points are control points, the path goes through the middles between them. */
        fun smooth(points: List<Point2D>): Shape = Path2D.Double().apply {
            if (points.isEmpty()) return@apply
            moveTo(points[0].x, points[0].y)
            for (i in 1 until points.size - 1) {
                val p = points[i]
                val next = points[i + 1]
                quadTo(p.x, p.y, (p.x + next.x) / 2, (p.y + next.y) / 2)
            }
            lineTo(points.last().x, points.last().y)
        }

        /** Ramer-Douglas-Peucker: drops points closer than [tolerance] to the simplified line. */
        fun simplify(points: List<Point2D>, tolerance: Double): List<Point2D> {
            if (points.size < 3) return points
            val keep = BooleanArray(points.size)
            keep[0] = true
            keep[points.lastIndex] = true
            val ranges = ArrayDeque(listOf(0 to points.lastIndex))
            while (ranges.isNotEmpty()) {
                val (from, to) = ranges.removeLast()
                val farthest = (from + 1 until to).maxByOrNull { distance(points[it], points[from], points[to]) } ?: continue
                if (distance(points[farthest], points[from], points[to]) <= tolerance) continue
                keep[farthest] = true
                ranges.add(from to farthest)
                ranges.add(farthest to to)
            }
            return points.filterIndexed { i, _ -> keep[i] }
        }

        private fun distance(p: Point2D, a: Point2D, b: Point2D) =
            if (a == b) hypot(p.x - a.x, p.y - a.y) else Line2D.ptSegDist(a.x, a.y, b.x, b.y, p.x, p.y)

        private fun segments(shape: Shape, action: (a: Point2D.Double, b: Point2D.Double, isFirst: Boolean) -> Unit) {
            val iterator = shape.getPathIterator(null, 0.3)
            val c = DoubleArray(6)
            var start = Point2D.Double()
            var last = Point2D.Double()
            var isFirst = true
            while (!iterator.isDone) {
                when (iterator.currentSegment(c)) {
                    PathIterator.SEG_MOVETO -> {
                        start = Point2D.Double(c[0], c[1])
                        last = start
                        isFirst = true
                    }
                    PathIterator.SEG_LINETO -> {
                        val next = Point2D.Double(c[0], c[1])
                        action(last, next, isFirst)
                        last = next
                        isFirst = false
                    }
                    PathIterator.SEG_CLOSE -> {
                        if (last != start) action(last, start, isFirst)
                        last = start
                    }
                }
                iterator.next()
            }
        }
    }
}
