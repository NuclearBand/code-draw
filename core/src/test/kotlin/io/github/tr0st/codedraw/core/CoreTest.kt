package io.github.tr0st.codedraw.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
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
                link = Link("../a b.cs", 4), linkCode = mapOf(Link("../a b.cs", 4) to "x = \"y\";"),
            ),
            Figure("b", FigureType.BUBBLE, cell(1, 1), cell(2, 9), tail = Offset(-5.5, 3.0), angle = 12.5, style = style),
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
        assertThrows(IllegalArgumentException::class.java) { DrawFormat.read("""{"version":4,"shapes":[]}""") }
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

    @Test fun `links in a text`() {
        fun shown(line: String) = Link.read(line).let { read -> read.text to read.links.map { (range, link) -> read.text.substring(range) to link.toString() } }
        assertEquals("see checks and b" to listOf("checks" to "../My Dir/A.cs:4", "b" to ":12"), shown("see [checks](../My Dir/A.cs:4) and [b](:12)"))
        assertEquals("(../a/Заказ.cs:42), b.py:1." to listOf("../a/Заказ.cs:42" to "../a/Заказ.cs:42", "b.py:1" to "b.py:1"), shown("(../a/Заказ.cs:42), b.py:1."))
        for (text in listOf("handlers[i](x)", "at 12:30", "ratio 1.5:2", "http://site.com:80/a", "a.cs", "[x](a.cs:0)")) assertEquals(text to emptyList<Any>(), shown(text))
        assertEquals("[t](x/a.cs:1) x/b.cs:2", Link.replace("[t](a.cs:1) b.cs:2") { it.copy(path = "x/${it.path}") })
    }

    @Test fun `link finds its line after edits`() {
        val figure = Figure("a", FigureType.TEXT, cell(1, 1), style = style, label = Label("a.cs:2", "Dialog", 1.0, Color.RED), link = Link("a.cs", 1))
        val lines = listOf("{", "  foo();", "}")
        val linked = figure.withLinks({ it }) { lines[it.line - 1] }
        assertEquals(mapOf(Link("a.cs", 2) to "foo();"), linked.linkCode)
        assertEquals("foo();", linked.withLinks({ it }) { "changed();" }.linkCode[Link("a.cs", 2)])
        assertEquals(4, Link("a.cs", 2).locate(listOf("", "") + lines, "foo();"))
        assertEquals(2, Link("a.cs", 2).locate(listOf("{", "bar();"), "foo();"))
    }

    @Test fun `figures without new features can be read by the previous version`() {
        val plain = Figure("a", FigureType.BRACE, cell(1, 1), cell(2, 1), style = style)
        assertTrue("\"version\": 2" in DrawFormat.write(listOf(plain)))
        assertTrue("\"version\": 3" in DrawFormat.write(listOf(plain.copy(type = FigureType.RECT, angle = 5.0))))
        assertTrue("\"version\": 3" in DrawFormat.write(listOf(plain.copy(link = Link("a.cs", 1)))))
    }

    @Test fun `turning keeps distances`() {
        val box = placed(FigureType.RECT, 100.0, 100.0, 200.0, 140.0, "l")
        val line = placed(FigureType.LINE, 200.0, 120.0, 300.0, 120.0, "w") { copy(bend = Offset(0.0, 2.0)) }
        val pivot = Point2D.Double(200.0, 120.0)
        val (turnedBox, turnedLine) = listOf(box, line).map { painter.rotate(it, pivot, 90.0) }
        assertEquals(90.0, turnedBox.figure.angle, 0.0)
        assertBox(180.0, 20.0, 220.0, 120.0, painter.bounds(turnedBox))
        assertEquals(0.0, turnedLine.b!!.distance(200.0, 220.0), 1e-6)
        assertEquals(0.0, painter.middle(turnedLine).distance(160.0, 170.0), 1e-6)
        val back = painter.rotate(turnedBox, pivot, -90.0)
        assertEquals(0.0, back.figure.angle, 0.0)
        assertEquals(0.0, back.a.distance(box.a), 1e-6)
        assertTrue(painter.hits(turnedBox, Point2D.Double(180.0, 30.0)))
        assertTrue(!painter.hits(turnedBox, Point2D.Double(100.0, 100.0)))
    }

    private fun assertBox(x: Double, y: Double, right: Double, bottom: Double, r: Rectangle2D) =
        listOf(x to r.x, y to r.y, right to r.maxX, bottom to r.maxY).forEach { (expected, actual) -> assertEquals("$r", expected, actual, 1e-6) }

    @Test fun `brace points aside and its caption is beyond the tip`() {
        val down = placed(FigureType.BRACE, 100.0, 0.0, 100.0, 200.0) { copy(label = Label("caption", "Dialog", 1.0, Color.RED)) }
        assertEquals(0.0, painter.middle(down).distance(112.0, 100.0), 1e-6)
        assertTrue(painter.hits(down, Point2D.Double(130.0, 100.0)))
        val up = down.copy(a = down.b!!, b = down.a)
        assertEquals(0.0, painter.middle(up).distance(88.0, 100.0), 1e-6)
        assertTrue(painter.hits(up, Point2D.Double(70.0, 100.0)))
        val moved = placed(FigureType.BRACE, 100.0, 0.0, 100.0, 200.0) { copy(bend = Offset(-3.0, 2.5)) }
        assertEquals(0.0, painter.middle(moved).distance(70.0, 150.0), 1e-6)
        // An arrow goes to the caption or, without it, to the tip.
        val arrow = placed(FigureType.ARROW, 400.0, 100.0, 0.0, 0.0, "w") { copy(toShape = "a") }
        val label = down.copy(figure = down.figure.copy(label = null))
        assertEquals(116.0, painter.connect(listOf(label, arrow)).last().b!!.x, 0.5)
        assertTrue(painter.connect(listOf(down, arrow)).last().b!!.x > 130)
    }

    @Test fun `tail of a bubble reaches its point from every side`() {
        for ((dx, dy) in listOf(-20.0 to 0.0, 20.0 to 3.0, 0.0 to -8.0, 4.0 to 8.0, -20.0 to -8.0)) {
            val bubble = placed(FigureType.BUBBLE, 200.0, 200.0, 300.0, 240.0) { copy(tail = Offset(dx, dy)) }
            val tip = Point2D.Double(250 + dx * 10, 220 + dy * 20)
            assertEquals(0.0, painter.tail(bubble).distance(tip), 1e-6)
            assertTrue("$dx $dy", painter.hits(bubble, tip))
        }
        val inside = placed(FigureType.BUBBLE, 200.0, 200.0, 300.0, 240.0) { copy(tail = Offset(0.0, 0.0)) }
        assertBox(200.0, 200.0, 300.0, 240.0, painter.bounds(inside))
    }

    @Test fun `links are found under the point`() {
        fun FigurePainter.linkAt(p: Placed, point: Point2D) = linkAreas(p).firstOrNull { it.first.contains(point) }?.second
        val label = Label("go [there](a.cs:3) now", "Monospaced", 1.0, Color.RED)
        val text = placed(FigureType.TEXT, 0.0, 0.0, 0.0, 0.0) { copy(label = label) }
        val symbol = painter.measure(label).dx * 10 / 12
        assertEquals(null, painter.linkAt(text, Point2D.Double(symbol, 10.0)))
        assertEquals(Link("a.cs", 3), painter.linkAt(text, Point2D.Double(symbol * 5, 10.0)))
        assertEquals(null, painter.linkAt(text, Point2D.Double(symbol * 10, 10.0)))
        val whole = text.copy(figure = text.figure.copy(link = Link("b.cs", 1)))
        assertEquals(Link("b.cs", 1), painter.linkAt(whole, Point2D.Double(symbol, 10.0)))
        val box = placed(FigureType.RECT, 0.0, 0.0, 100.0, 40.0) { copy(link = Link("b.cs", 1), angle = 180.0) }
        assertEquals(null, painter.linkAt(box, Point2D.Double(50.0, 20.0)))
        assertEquals(Link("b.cs", 1), painter.linkAt(box, Point2D.Double(-10.0, 34.0)))
    }

    @Test fun `long words are broken to stay in the box`() {
        val painter = FigurePainter(20.0, 10.0)
        val text = "is not idempotent, v2"
        val box = placed(FigureType.RECT, 0.0, 0.0, 80.0, 400.0) { copy(label = Label(text, "Monospaced", 1.0, Color.RED)) }
        val places = painter.textPlaces(box)!!
        assertTrue(places.bounds.width <= 70.0)
        assertTrue(places.rows.size > 3)
        val shown = places.rows.joinToString("") { it.text }
        assertEquals(text.replace(" ", ""), shown.replace(" ", ""))
        assertEquals(places.rows.map { it.text }, places.rows.map { text.substring(it.start, it.start + it.text.length) })
        // A box narrower than a symbol has a symbol in a row.
        val narrow = painter.textPlaces(box.copy(b = Point2D.Double(11.0, 400.0)))!!
        assertEquals(text.count { it != ' ' }, narrow.rows.size)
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
        for (type in FigureType.entries) for (rough in 0..2) for (dash in Dash.entries) for (head in Head.entries) for (angle in listOf(0.0, 33.0)) {
            val p = placed(type, 150.0, 120.0, 230.0, 170.0) {
                copy(
                    points = listOf(Offset(0.0, 0.0), Offset(5.0, 3.0), Offset(9.0, -2.0)), label = label, angle = angle, link = Link("a.cs", 1),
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
