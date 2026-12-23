package io.github.tr0st.codedraw

import io.github.tr0st.codedraw.core.FigurePainter
import io.github.tr0st.codedraw.core.FigureType
import io.github.tr0st.codedraw.core.Offset
import io.github.tr0st.codedraw.core.Placed
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.round
import kotlin.math.sin

/** Points by which a selected figure is changed. [origin] is the point of the figure that follows the mouse. */
sealed class Handle(val point: Point2D.Double, val origin: Point2D.Double = point) {
    class Start(point: Point2D.Double) : Handle(point)
    class End(point: Point2D.Double) : Handle(point)
    class Middle(point: Point2D.Double) : Handle(point)
    class Tail(point: Point2D.Double) : Handle(point)

    /** [hx] and [hy] are 0, 0.5 or 1: the place on the border from the top left corner. */
    class Side(point: Point2D.Double, origin: Point2D.Double, val hx: Double, val hy: Double) : Handle(point, origin)
}

/** Changes of placed figures, in pixels. */
class FigureEditor(private val painter: FigurePainter) {
    fun handles(p: Placed): List<Handle> {
        if (p.type.isLinear) return listOf(Handle.Start(p.a), Handle.Middle(painter.middle(p)), Handle.End(p.b ?: p.a))
        val corners = corners(painter.box(p)).map { Handle.Side(painter.turned(p, it.point), painter.turned(p, it.origin), it.hx, it.hy) }
        return if (p.type == FigureType.BUBBLE) corners + Handle.Tail(painter.turned(p, painter.tail(p))) else corners
    }

    /** Handles at the corners of the frame around the area. */
    fun corners(area: Rectangle2D): List<Handle.Side> = listOf(0.0, 1.0).flatMap { hx ->
        listOf(0.0, 1.0).map { hy ->
            val origin = Point2D.Double(area.x + area.width * hx, area.y + area.height * hy)
            Handle.Side(Point2D.Double(origin.x + (hx * 2 - 1) * FRAME, origin.y + (hy * 2 - 1) * FRAME), origin, hx, hy)
        }
    }

    /** A handle or a side of the frame under the point. */
    fun handleAt(p: Placed, point: Point2D.Double): Handle? = nearest(handles(p), point) ?: sideAt(p, point)

    fun <T : Handle> nearest(handles: List<T>, point: Point2D): T? {
        fun distance(handle: Handle) = minOf(handle.point.distance(point), handle.origin.distance(point))
        return handles.minByOrNull(::distance)?.takeIf { distance(it) <= REACH }
    }

    private fun sideAt(p: Placed, point: Point2D.Double): Handle? {
        if (p.type.isLinear || p.type == FigureType.TEXT) return null
        val inside = painter.unturned(p, point)
        val b = painter.box(p)
        fun isNear(value: Double, side: Double) = abs(value - side) <= FRAME + 0.5
        val (hx, hy) = when {
            inside.y in b.y..b.maxY && isNear(inside.x, b.x - FRAME) -> 0.0 to 0.5
            inside.y in b.y..b.maxY && isNear(inside.x, b.maxX + FRAME) -> 1.0 to 0.5
            inside.x in b.x..b.maxX && isNear(inside.y, b.y - FRAME) -> 0.5 to 0.0
            inside.x in b.x..b.maxX && isNear(inside.y, b.maxY + FRAME) -> 0.5 to 1.0
            else -> return null
        }
        val origin = Point2D.Double(if (hx == 0.5) inside.x else b.x + b.width * hx, if (hy == 0.5) inside.y else b.y + b.height * hy)
        return Handle.Side(point, painter.turned(p, origin), hx, hy)
    }

    /** The point by which the figures are turned: above them or, if there is no room, below. A single line is turned by its ends. */
    fun rotationHandle(figures: List<Placed>): Point2D.Double? {
        val single = figures.singleOrNull()
        if (figures.isEmpty() || single?.type?.isLinear == true) return null
        val area = if (single != null) painter.box(single) else area(figures)
        val places = listOf(area.y - ROTATION_GAP, area.maxY + ROTATION_GAP).map { y ->
            Point2D.Double(area.centerX, y).let { if (single != null) painter.turned(single, it) else it }
        }
        return places.firstOrNull { it.x > 4 && it.y > 4 } ?: places.first()
    }

    fun area(figures: List<Placed>): Rectangle2D = figures.map(painter::bounds).reduce { a, b -> a.createUnion(b) }

    /** Pulls a corner of the [area] with the figures, keeping its proportions. */
    fun scale(figures: List<Placed>, area: Rectangle2D, handle: Handle.Side, to: Point2D): List<Placed> {
        val fixed = Point2D.Double(if (handle.hx == 0.0) area.maxX else area.x, if (handle.hy == 0.0) area.maxY else area.y)
        val factor = maxOf(abs(to.x - fixed.x) / maxOf(1.0, area.width), abs(to.y - fixed.y) / maxOf(1.0, area.height), 0.05)
        return figures.map { painter.scale(it, fixed, factor) }
    }

    /** Makes a box higher if its text does not fit. */
    fun fit(p: Placed, isEdited: Boolean = false): Placed {
        if (!p.type.isBox || p.figure.angle != 0.0) return p
        val box = painter.box(p)
        val height = painter.neededHeight(p, isEdited)
        if (height <= box.height + 0.01) return p
        val grown = p.copy(a = Point2D.Double(box.x, box.y), b = Point2D.Double(box.maxX, box.y + height))
        return if (p.figure.tail == null) grown else withTail(grown, painter.tail(p))
    }

    /** Degrees to turn by when the mouse goes from one point to another. [step] is for the angle of a single figure if it has one. */
    fun turn(figures: List<Placed>, pivot: Point2D, from: Point2D, to: Point2D, step: Double): Double {
        val angle = figures.singleOrNull()?.figure?.angle ?: 0.0
        fun direction(point: Point2D) = atan2(point.y - pivot.y, point.x - pivot.x)
        return round((angle + Math.toDegrees(direction(to) - direction(from))) / step) * step - angle
    }

    /** [isEven] keeps lines at angles divisible by 15 degrees and boxes square. */
    fun drag(p: Placed, handle: Handle, to: Point2D.Double, isEven: Boolean): Placed = when (handle) {
        is Handle.Start -> p.copy(a = if (isEven) snap(p.b ?: p.a, to) else to)
        is Handle.End -> p.copy(b = if (isEven) snap(p.a, to) else to)
        is Handle.Middle -> {
            val b = p.b ?: p.a
            val bend = Offset((to.x - (p.a.x + b.x) / 2) / painter.charWidth, (to.y - (p.a.y + b.y) / 2) / painter.lineHeight)
            val isStraight = hypot(bend.dx * painter.charWidth, bend.dy * painter.lineHeight) < 5
            p.copy(figure = p.figure.copy(bend = bend.takeIf { !isStraight }))
        }
        is Handle.Tail -> withTail(p, painter.unturned(p, to))
        is Handle.Side -> resize(p, handle, painter.unturned(p, to), isEven)
    }

    /** Makes a brace vertical or horizontal if it is almost so. */
    fun straighten(from: Point2D.Double, to: Point2D.Double): Point2D.Double {
        val dx = abs(to.x - from.x)
        val dy = abs(to.y - from.y)
        return if (dx < dy * 0.2) Point2D.Double(from.x, to.y) else if (dy < dx * 0.2) Point2D.Double(to.x, from.y) else to
    }

    private fun resize(p: Placed, handle: Handle.Side, to: Point2D.Double, isEven: Boolean): Placed {
        val resized = when (p.type) {
            FigureType.TEXT -> scaleText(p, handle, to)
            FigureType.CURVE -> scaleCurve(p, handle, to)
            else -> {
                val (a, b) = corners(p, handle, to, isEven)
                val r = FigurePainter.rect(a, b)
                val box = p.copy(a = Point2D.Double(r.x, r.y), b = Point2D.Double(r.maxX, r.maxY))
                if (p.figure.tail == null) box else withTail(box, painter.tail(p))
            }
        }
        if (p.figure.angle == 0.0) return resized
        // The figure turns around its new center, while the opposite side must stay where it was.
        val center = painter.box(resized).let { Point2D.Double(it.centerX, it.centerY) }
        val seen = painter.turned(p, center)
        return resized.move(seen.x - center.x, seen.y - center.y)
    }

    private fun withTail(p: Placed, tip: Point2D.Double): Placed {
        val box = painter.box(p)
        return p.copy(figure = p.figure.copy(tail = Offset((tip.x - box.centerX) / painter.charWidth, (tip.y - box.centerY) / painter.lineHeight)))
    }

    /** The second corner of a new box or the end of a new line. */
    fun even(type: FigureType, from: Point2D.Double, to: Point2D.Double): Point2D.Double {
        if (type.isLinear) return snap(from, to)
        val size = maxOf(abs(to.x - from.x), abs(to.y - from.y))
        return Point2D.Double(from.x + if (to.x < from.x) -size else size, from.y + if (to.y < from.y) -size else size)
    }

    private fun corners(p: Placed, handle: Handle.Side, to: Point2D.Double, isEven: Boolean): Pair<Point2D.Double, Point2D.Double> {
        val r = painter.box(p)
        val fixed = Point2D.Double(if (handle.hx == 0.0) r.maxX else r.x, if (handle.hy == 0.0) r.maxY else r.y)
        val isCorner = handle.hx != 0.5 && handle.hy != 0.5
        val moved = if (isEven && isCorner) even(p.type, fixed, to) else to
        val x = if (handle.hx == 0.5) r.maxX else moved.x
        val y = if (handle.hy == 0.5) r.maxY else moved.y
        return fixed to Point2D.Double(x, y)
    }

    private fun scaleText(p: Placed, handle: Handle.Side, to: Point2D.Double): Placed {
        val label = p.figure.label ?: return p
        val r = painter.box(p)
        val height = if (handle.hy == 0.0) r.maxY - to.y else to.y - r.y
        // By tenths of a line, so that sizes stay round.
        val size = maxOf(0.5, round(label.size * height / r.height * 10) / 10)
        val scale = size / label.size
        return p.copy(
            figure = p.figure.copy(label = label.copy(size = size)),
            a = Point2D.Double(if (handle.hx == 0.0) r.maxX - r.width * scale else r.x, if (handle.hy == 0.0) r.maxY - r.height * scale else r.y),
        )
    }

    private fun scaleCurve(p: Placed, handle: Handle.Side, to: Point2D.Double): Placed {
        val r = painter.box(p)
        val (fixed, moved) = corners(p, handle, to, false)
        val sx = if (r.width < 1) 1.0 else (moved.x - fixed.x) / (if (handle.hx == 0.0) -r.width else r.width)
        val sy = if (r.height < 1) 1.0 else (moved.y - fixed.y) / (if (handle.hy == 0.0) -r.height else r.height)
        return p.copy(
            figure = p.figure.copy(points = p.figure.points.map { Offset(it.dx * sx, it.dy * sy) }),
            a = Point2D.Double(fixed.x + (p.a.x - fixed.x) * sx, fixed.y + (p.a.y - fixed.y) * sy),
        )
    }

    private fun snap(from: Point2D.Double, to: Point2D.Double): Point2D.Double {
        val step = PI / 12
        val angle = round(atan2(to.y - from.y, to.x - from.x) / step) * step
        val length = from.distance(to)
        return Point2D.Double(from.x + cos(angle) * length, from.y + sin(angle) * length)
    }

    companion object {
        /** How far from the figure its frame is. */
        const val FRAME = 4.0
        const val REACH = 7.0
        private const val ROTATION_GAP = 22.0
    }
}
