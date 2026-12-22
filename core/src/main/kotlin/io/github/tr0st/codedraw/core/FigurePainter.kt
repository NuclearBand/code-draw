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
}

/** Geometry and painting of figures over a text grid with the given cell size. */
class FigurePainter(
    val lineHeight: Double,
    val charWidth: Double,
    private val font: (String) -> Font = { Font(it, Font.PLAIN, 1) },
) {
    private class Row(val text: String, val x: Double, val baseline: Double)
    private class Text(val font: Font, val rows: List<Row>, val bounds: Rectangle2D.Double)

    /** Moves attached ends of arrows to the borders of their figures. */
    fun connect(all: List<Placed>): List<Placed> {
        val byId = all.associateBy { it.figure.id }
        fun target(id: String?) = byId[id]?.takeIf { it.type.isBox || it.type == FigureType.TEXT }
        return all.map { p ->
            val b = p.b
            if (!p.type.isLinear || b == null) return@map p
            val start = target(p.figure.fromShape)
            val end = target(p.figure.toShape)
            if (start == null && end == null) return@map p
            val from = start?.let(::center) ?: p.a
            val to = end?.let(::center) ?: b
            val aim = p.figure.bend?.let { control(from, to, it) }
            p.copy(a = start?.let { border(it, aim ?: to) } ?: p.a, b = end?.let { border(it, aim ?: from) } ?: b)
        }
    }

    fun outline(p: Placed): Shape {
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
            FigureType.TEXT -> layout(p)?.bounds ?: Rectangle2D.Double(p.a.x, p.a.y, charWidth, lineHeight)
            FigureType.CURVE -> smooth(p.figure.points.map { Point2D.Double(p.a.x + it.dx * charWidth, p.a.y + it.dy * lineHeight) })
        }
    }

    /** Bounds of the figure itself, without a label sticking out. */
    fun bounds(p: Placed): Rectangle2D = outline(p).bounds2D

    /** Everything that may be painted. */
    fun paintedBounds(p: Placed): Rectangle2D {
        val margin = strokeWidth(p.figure.style) + p.figure.style.rough * ROUGHNESS * lineHeight * 2 +
            (if (p.type.isLinear) headSize(p.figure.style) else 0.0) + 2
        val b = bounds(p)
        val area = Rectangle2D.Double(b.x - margin, b.y - margin, b.width + 2 * margin, b.height + 2 * margin)
        layout(p)?.let { area.add(it.bounds) }
        return area
    }

    fun paint(target: Graphics2D, p: Placed) {
        val g = target.create() as Graphics2D
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            val style = p.figure.style
            if (style.opacity < 100) g.composite = AlphaComposite.SrcOver.derive(style.opacity.coerceIn(0, 100) / 100f)
            val text = layout(p)
            val outline = outline(p)
            if (style.fill != null && (p.type.isBox || p.type == FigureType.CURVE || p.type == FigureType.TEXT)) paintFill(g, outline, style)
            if (p.type != FigureType.TEXT) {
                val g2 = g.create() as Graphics2D
                if (p.type.isLinear && text != null) {
                    // The line does not cross its own label.
                    val visible = Area(paintedBounds(p)).apply { subtract(Area(text.bounds)) }
                    g2.clip(visible)
                }
                paintStroke(g2, outline, p.figure)
                g2.dispose()
                if (p.type.isLinear) paintHeads(g, p)
            }
            if (text != null) {
                g.font = text.font
                g.color = p.figure.label!!.color
                text.rows.forEach { g.drawString(it.text, it.x.toFloat(), it.baseline.toFloat()) }
            }
        } finally {
            g.dispose()
        }
    }

    /** The figure under the point: first the one whose line or fill is hit, then the smallest one around the point. */
    fun find(all: List<Placed>, point: Point2D): Placed? =
        all.lastOrNull { hits(it, point) }
            ?: all.filter { it.type.isBox && outline(it).contains(point) }.minByOrNull { p -> bounds(p).let { it.width * it.height } }

    fun hits(p: Placed, point: Point2D): Boolean {
        if (layout(p)?.bounds?.contains(point) == true) return true
        val outline = outline(p)
        if ((p.type == FigureType.TEXT || p.figure.style.fill != null && !p.type.isLinear) && outline.contains(point)) return true
        return BasicStroke(maxOf(strokeWidth(p.figure.style).toFloat(), HIT_WIDTH)).createStrokedShape(outline).contains(point)
    }

    /** The point a line passes in the middle. Pulling it changes [Figure.bend]. */
    fun middle(p: Placed): Point2D.Double {
        val b = p.b ?: p.a
        val bend = p.figure.bend ?: Offset(0.0, 0.0)
        return Point2D.Double((p.a.x + b.x) / 2 + bend.dx * charWidth, (p.a.y + b.y) / 2 + bend.dy * lineHeight)
    }

    /** Size of the text in columns and lines. */
    fun measure(label: Label): Offset {
        val font = labelFont(label)
        val rows = label.text.lines()
        return Offset(rows.maxOf { font.getStringBounds(it, CONTEXT).width } / charWidth, rows.size * label.size)
    }

    fun labelFont(label: Label): Font {
        val sample = font(label.font).deriveFont(100f)
        val height = sample.getLineMetrics("Ag", CONTEXT).height
        return sample.deriveFont((100 * label.size * lineHeight / height).toFloat())
    }

    private fun layout(p: Placed): Text? {
        val label = p.figure.label ?: return null
        if (label.text.isEmpty()) return null
        val font = labelFont(label)
        fun width(text: String) = font.getStringBounds(text, CONTEXT).width
        val rowHeight = label.size * lineHeight
        val box = rect(p.a, p.b ?: p.a)
        val inner = when (p.type) {
            FigureType.RECT -> inset(box, charWidth / 2, 0.0)
            FigureType.ELLIPSE -> inset(box, box.width * 0.146, box.height * 0.146)
            FigureType.DIAMOND -> inset(box, box.width / 4, box.height / 4)
            else -> null
        }
        val rows = if (inner == null) label.text.lines() else wrap(label.text, inner.width, ::width)
        val widths = rows.map(::width)
        val textWidth = widths.max()
        val textHeight = rows.size * rowHeight
        val area = when {
            inner != null -> inner
            p.type.isLinear -> middle(p).let { Rectangle2D.Double(it.x - textWidth / 2, it.y - textHeight / 2, textWidth, textHeight) }
            else -> Rectangle2D.Double(p.a.x, p.a.y, textWidth, textHeight)
        }
        val top = when (label.valign) {
            VAlign.TOP -> area.y
            VAlign.MIDDLE -> area.centerY - textHeight / 2
            VAlign.BOTTOM -> area.maxY - textHeight
        }
        val ascent = font.getLineMetrics("Ag", CONTEXT).ascent
        val placed = rows.mapIndexed { i, row ->
            val x = when (label.align) {
                Align.LEFT -> area.x
                Align.CENTER -> area.centerX - widths[i] / 2
                Align.RIGHT -> area.maxX - widths[i]
            }
            Row(row, x, top + i * rowHeight + ascent)
        }
        return Text(font, placed, Rectangle2D.Double(placed.minOf { it.x }, top, textWidth, textHeight))
    }

    private fun wrap(text: String, width: Double, measure: (String) -> Double): List<String> = text.lines().flatMap { line ->
        val rows = ArrayList<String>()
        var row = ""
        for (word in line.split(' ')) {
            val longer = if (row.isEmpty()) word else "$row $word"
            if (row.isNotEmpty() && measure(longer) > width) {
                rows.add(row)
                row = word
            } else {
                row = longer
            }
        }
        rows + row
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

    private fun center(p: Placed) = bounds(p).let { Point2D.Double(it.centerX, it.centerY) }

    /** Where the way from the center of the figure to [outside] leaves the figure. */
    private fun border(p: Placed, outside: Point2D): Point2D.Double {
        val center = center(p)
        val length = center.distance(outside)
        if (length < 1) return center
        var farthest = 0.0
        segments(outline(p)) { a, b, _ ->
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

    companion object {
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
