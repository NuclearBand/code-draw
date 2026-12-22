package io.github.tr0st.codedraw.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.geom.Point2D
import java.awt.image.BufferedImage

class CoreTest {
    private val style = Style(Color.RED, 0.1)
    private val painter = FigurePainter(20.0, 10.0)
    private fun cell(line: Int, col: Int, code: String? = null) = CellPoint(line, col, 0.5, 0.5, code)
    private fun placed(type: FigureType, ax: Double, ay: Double, bx: Double, by: Double, id: String = "a", change: Figure.() -> Figure = { this }) =
        Placed(Figure(id, type, cell(1, 1), cell(1, 1), style = style).change(), Point2D.Double(ax, ay), Point2D.Double(bx, by))

    @Test fun `every field survives writing`() {
        val full = Style(Color(1, 2, 3, 4), 0.25, Color.GREEN, FillStyle.CROSS, Dash.DOTTED, 2, true, 40, Head.BAR, Head.TRIANGLE)
        val figures = listOf(
            Figure(
                "x", FigureType.ARROW, cell(1, 80, "foo \"bar\""), cell(3, 1), bend = Offset(-2.5, 1.0), fromShape = "y", toShape = "z",
                style = full, label = Label("Привет\n\"мир\"", "Arial", 2.5, Color.BLUE, Align.RIGHT, VAlign.BOTTOM),
            ),
            Figure("y", FigureType.CURVE, cell(2, 2), points = listOf(Offset(0.0, 0.0), Offset(100.0, -0.333)), style = style),
            Figure("z", FigureType.TEXT, cell(2, 2), style = style, label = Label("t", "Arial", 1.0, Color.RED)),
        )
        assertEquals(figures, DrawFormat.read(DrawFormat.write(figures)))
    }

    @Test fun `version 1 and unknown figures are read`() {
        val star = """{"type":"star","future":[1,{"a":null}]}"""
        val figures = DrawFormat.read(
            """{"version":1,"shapes":[
            {"type":"curve","start":{"line":2,"col":1,"x":0.25,"y":0.1},"points":[[0,0],[1,1]],"color":"#ff5555","width":0.1}, $star]}""",
        )
        assertEquals(listOf("s1", "s2"), figures.map { it.id })
        assertEquals(FigureType.CURVE, figures[0].type)
        assertTrue(star in DrawFormat.write(figures))
        assertThrows(IllegalArgumentException::class.java) { DrawFormat.read("""{"version":3,"shapes":[]}""") }
    }

    @Test fun `figures follow lines edited without them`() {
        val old = listOf("void A()", "{", "    foo();", "", "}", "void B()", "{", "}")
        fun figure(id: String, a: Int, b: Int) = Figure(id, FigureType.RECT, cell(a, 1), cell(b, 90), style = style)
        val saved = Relocator.withCode(listOf(figure("a", 3, 4), figure("b", 6, 7))) { old[it - 1] }
        val new = listOf("using X;", "") + old.take(3) + listOf("    bar();") + old.drop(3)
        assertEquals(listOf(5 to 6, 9 to 10), Relocator.relocate(saved, new).map { it.from.line to it.to!!.line })
        assertEquals(saved, Relocator.relocate(saved, old))
    }

    @Test fun `arrows stop at the borders of attached figures`() {
        for (type in listOf(FigureType.RECT, FigureType.ELLIPSE, FigureType.DIAMOND)) {
            val left = placed(type, 0.0, 0.0, 100.0, 100.0, "l")
            val right = placed(type, 300.0, 0.0, 400.0, 100.0, "r")
            val arrow = placed(FigureType.ARROW, 0.0, 0.0, 1.0, 1.0, "w") { copy(fromShape = "l", toShape = "r") }
            val connected = painter.connect(listOf(left, right, arrow)).last()
            assertEquals(104.0, connected.a.x, 0.5)
            assertEquals(50.0, connected.a.y, 0.5)
            assertEquals(296.0, connected.b!!.x, 0.5)
        }
    }

    @Test fun `bent line passes its middle point`() {
        val line = placed(FigureType.LINE, 0.0, 0.0, 200.0, 0.0) { copy(bend = Offset(0.0, 3.0)) }
        assertEquals(Point2D.Double(100.0, 60.0), painter.middle(line))
        assertTrue(painter.hits(line, painter.middle(line)))
    }

    @Test fun `line of a big figure does not hide small ones inside`() {
        val big = placed(FigureType.RECT, 0.0, 0.0, 400.0, 400.0, "big")
        val small = placed(FigureType.RECT, 100.0, 100.0, 200.0, 200.0, "small")
        assertEquals("small", painter.find(listOf(small, big), Point2D.Double(150.0, 150.0))!!.figure.id)
        assertEquals("big", painter.find(listOf(small, big), Point2D.Double(300.0, 300.0))!!.figure.id)
        assertEquals(null, painter.find(listOf(small, big), Point2D.Double(500.0, 300.0)))
    }

    @Test fun `label size is in code lines`() {
        for (name in listOf("Dialog", "Serif", "Monospaced")) {
            assertEquals(2.0, painter.measure(Label("Ag", name, 2.0, Color.RED)).dy, 0.0)
        }
    }

    @Test fun `simplify keeps corners`() {
        val points = (0..10).map { Point2D.Double(it.toDouble(), 0.0) } + (1..10).map { Point2D.Double(10.0, it.toDouble()) }
        assertEquals(3, FigurePainter.simplify(points, 0.5).size)
    }

    @Test fun `nothing is painted outside of the declared bounds`() {
        val label = Label("some label", "Dialog", 1.5, Color.RED, Align.CENTER, VAlign.MIDDLE)
        for (type in FigureType.entries) for (rough in 0..2) for (dash in Dash.entries) for (head in Head.entries) {
            val p = placed(type, 150.0, 120.0, 260.0, 190.0) {
                copy(
                    points = listOf(Offset(0.0, 0.0), Offset(5.0, 3.0), Offset(9.0, -2.0)), label = label,
                    style = Style(Color.RED, 0.3, Color.BLUE, FillStyle.CROSS, dash, rough, true, 50, head, head),
                )
            }
            val image = BufferedImage(400, 300, BufferedImage.TYPE_INT_ARGB)
            val g = image.createGraphics()
            painter.paint(g, p)
            val b = painter.paintedBounds(p)
            var painted = 0
            for (y in 0 until 300) for (x in 0 until 400) if (image.getRGB(x, y) != 0) {
                painted++
                assertTrue("$type $rough $dash $head at $x,$y of $b", b.intersects(x.toDouble(), y.toDouble(), 1.0, 1.0))
            }
            assertTrue(painted > 0)
        }
    }
}
