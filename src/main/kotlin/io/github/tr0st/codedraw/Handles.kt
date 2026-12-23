package io.github.tr0st.codedraw

import io.github.tr0st.codedraw.core.FigurePainter
import io.github.tr0st.codedraw.core.FigureType
import io.github.tr0st.codedraw.core.Offset
import io.github.tr0st.codedraw.core.Placed
import java.awt.geom.Point2D
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.round
import kotlin.math.sin

/** Points by which a selected figure is changed. */
sealed class Handle(val point: Point2D.Double) {
    class Start(point: Point2D.Double) : Handle(point)
    class End(point: Point2D.Double) : Handle(point)
    class Middle(point: Point2D.Double) : Handle(point)
    class Tail(point: Point2D.Double) : Handle(point)

    /** [hx] and [hy] are 0, 0.5 or 1: the place on the border from the top left corner. */
    class Side(point: Point2D.Double, val hx: Double, val hy: Double) : Handle(point)
}

/** Changes of placed figures, in pixels. */
class FigureEditor(private val painter: FigurePainter) {
    fun handles(p: Placed): List<Handle> {
        if (p.type.isLinear) return listOf(Handle.Start(p.a), Handle.Middle(painter.middle(p)), Handle.End(p.b ?: p.a))
        val b = painter.box(p)
        val places = listOf(0.0, 0.5, 1.0)
        return places.flatMap { hx -> places.map { hy -> hx to hy } }
            .filter { (hx, hy) -> if (p.type == FigureType.TEXT) hx != 0.5 && hy != 0.5 else hx != 0.5 || hy != 0.5 }
            .map { (hx, hy) -> Handle.Side(painter.turned(p, Point2D.Double(b.x + b.width * hx, b.y + b.height * hy)), hx, hy) } +
            if (p.type == FigureType.BUBBLE) listOf(Handle.Tail(painter.turned(p, painter.tail(p)))) else emptyList()
    }

    /** The point by which the figures are turned: above them or, if there is no room, below. */
    fun rotationHandle(figures: List<Placed>): Point2D.Double {
        val single = figures.singleOrNull()
        val places = if (single?.type?.isLinear == true) {
            val pivot = painter.pivot(figures)
            val b = single.b ?: single.a
            val length = maxOf(1.0, single.a.distance(b))
            val nx = (b.y - single.a.y) / length * ROTATION_GAP
            val ny = (single.a.x - b.x) / length * ROTATION_GAP
            val sides = listOf(Point2D.Double(pivot.x + nx, pivot.y + ny), Point2D.Double(pivot.x - nx, pivot.y - ny))
            // Away from the bend and from the tip of a brace.
            sides.sortedByDescending { it.distance(painter.middle(single)) }
        } else {
            val area = if (single != null) painter.box(single) else figures.map(painter::bounds).reduce { a, b -> a.createUnion(b) }
            listOf(area.y - ROTATION_GAP, area.maxY + ROTATION_GAP).map { y ->
                Point2D.Double(area.centerX, y).let { if (single != null) painter.turned(single, it) else it }
            }
        }
        return places.firstOrNull { it.x > 4 && it.y > 4 } ?: places.first()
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

    private companion object {
        const val ROTATION_GAP = 22.0
    }
}
