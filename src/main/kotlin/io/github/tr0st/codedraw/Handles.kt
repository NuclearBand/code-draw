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

    /** [hx] and [hy] are 0, 0.5 or 1: the place on the border from the top left corner. */
    class Side(point: Point2D.Double, val hx: Double, val hy: Double) : Handle(point)
}

/** Changes of placed figures, in pixels. */
class FigureEditor(private val painter: FigurePainter) {
    fun handles(p: Placed): List<Handle> {
        if (p.type.isLinear) return listOf(Handle.Start(p.a), Handle.Middle(painter.middle(p)), Handle.End(p.b ?: p.a))
        val b = painter.bounds(p)
        val places = listOf(0.0, 0.5, 1.0)
        return places.flatMap { hx -> places.map { hy -> hx to hy } }
            .filter { (hx, hy) -> if (p.type == FigureType.TEXT) hx != 0.5 && hy != 0.5 else hx != 0.5 || hy != 0.5 }
            .map { (hx, hy) -> Handle.Side(Point2D.Double(b.x + b.width * hx, b.y + b.height * hy), hx, hy) }
    }

    fun move(p: Placed, dx: Double, dy: Double) =
        p.copy(a = Point2D.Double(p.a.x + dx, p.a.y + dy), b = p.b?.let { Point2D.Double(it.x + dx, it.y + dy) })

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
        is Handle.Side -> when (p.type) {
            FigureType.TEXT -> scaleText(p, handle, to)
            FigureType.CURVE -> scaleCurve(p, handle, to)
            else -> {
                val (a, b) = corners(p, handle, to, isEven)
                val r = FigurePainter.rect(a, b)
                p.copy(a = Point2D.Double(r.x, r.y), b = Point2D.Double(r.maxX, r.maxY))
            }
        }
    }

    /** The second corner of a new box or the end of a new line. */
    fun even(type: FigureType, from: Point2D.Double, to: Point2D.Double): Point2D.Double {
        if (type.isLinear) return snap(from, to)
        val size = maxOf(abs(to.x - from.x), abs(to.y - from.y))
        return Point2D.Double(from.x + if (to.x < from.x) -size else size, from.y + if (to.y < from.y) -size else size)
    }

    private fun corners(p: Placed, handle: Handle.Side, to: Point2D.Double, isEven: Boolean): Pair<Point2D.Double, Point2D.Double> {
        val r = painter.bounds(p)
        val fixed = Point2D.Double(if (handle.hx == 0.0) r.maxX else r.x, if (handle.hy == 0.0) r.maxY else r.y)
        val isCorner = handle.hx != 0.5 && handle.hy != 0.5
        val moved = if (isEven && isCorner) even(p.type, fixed, to) else to
        val x = if (handle.hx == 0.5) r.maxX else moved.x
        val y = if (handle.hy == 0.5) r.maxY else moved.y
        return fixed to Point2D.Double(x, y)
    }

    private fun scaleText(p: Placed, handle: Handle.Side, to: Point2D.Double): Placed {
        val label = p.figure.label ?: return p
        val r = painter.bounds(p)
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
        val r = painter.bounds(p)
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
}
