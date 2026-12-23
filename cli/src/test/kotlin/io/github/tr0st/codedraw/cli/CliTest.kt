package io.github.tr0st.codedraw.cli

import io.github.tr0st.codedraw.core.DrawFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.imageio.ImageIO

class CliTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var code: File
    private val draw get() = File(code.path + ".draw")

    @Before fun setUp() {
        code = folder.newFile("A.cs")
        code.writeText("class A\n{\n\tint first;\n    int second = first;\n}\n")
    }

    private fun cli(command: String, vararg args: String) = run(listOf(command, code.path) + args)
    private fun figures() = DrawFormat.read(draw.readText())
    private fun fails(text: String, action: () -> Unit) {
        val message = assertThrows(Exception::class.java) { action() }.message!!
        assertTrue(message, text in message)
    }

    @Test fun `points are found by text`() {
        cli("add", "line", "--id", "a", "--from", "4:/second/", "--to", "4:/second/>@0,1")
        cli("add", "line", "--id", "b", "--from", "4:end+3", "--to", "1:80@0.25,0.75")
        val (a, b) = figures()
        assertEquals(listOf(9, 15), listOf(a.from.col, a.to!!.col))
        assertEquals(1.0, a.to!!.y, 0.0)
        assertEquals(27, b.from.col)
        assertEquals(80 to 0.25, b.to!!.col to b.to!!.x)
        fails("more than once") { cli("add", "line", "--from", "4:/i/", "--to", "1:1") }
        fails("does not contain") { cli("add", "line", "--from", "4:/zzz/", "--to", "1:1") }
        fails("6 lines") { cli("add", "line", "--from", "40:1", "--to", "1:1") }
    }

    @Test fun `box around lines takes tabs into account`() {
        cli("add", "rect", "--around", "3-4")
        val grid = TextGrid(code.readText().lines(), 1.0, 1.0)
        val figure = figures().single()
        val from = grid.toPixels(figure.from)
        val to = grid.toPixels(figure.to!!)
        assertEquals(listOf(3.5, 2.0, 23.5, 4.0), listOf(from.x, from.y, to.x, to.y))
    }

    @Test fun `box fits its text`() {
        cli("add", "rect", "--at", "2:40", "--text", "hello world", "--font-size", "2")
        val figure = figures().single()
        assertEquals(2 to 40, figure.from.line to figure.from.col)
        assertEquals(3 to 1.0, figure.to!!.line to figure.to!!.y)
        assertTrue(figure.to!!.col > 60)
    }

    @Test fun `edit changes only what is given`() {
        cli("add", "rect", "--id", "r", "--around", "1", "--text", "x", "--color", "blue", "--dash", "dotted")
        val before = figures().single()
        cli("edit", "r", "--text", "y", "--width", "0.3")
        val after = figures().single()
        assertEquals(before.copy(style = before.style.copy(width = 0.3), label = before.label!!.copy(text = "y")), after)
        cli("move", "r", "--lines", "2", "--cols", "1")
        assertEquals(before.from.line + 2 to before.from.col + 1, figures().single().from.let { it.line to it.col })
    }

    @Test fun `edit --at keeps the size`() {
        cli("add", "rect", "--id", "r", "--at", "1:30", "--size", "20,3")
        cli("edit", "r", "--at", "2:50")
        val f = figures().single()
        assertEquals(listOf(2, 50, 4, 70), listOf(f.from.line, f.from.col, f.to!!.line, f.to!!.col))
    }

    @Test fun `batch is all or nothing`() {
        val answer = run(listOf("batch", code.path)) {
            "# comment\nadd rect --id a --around 1\nadd text --id t --at 1:30 --text \"two words\"\nadd arrow --id w --from-shape t --to-shape a\n"
        }
        assertEquals(3, answer.lines().size)
        val saved = draw.readText()
        fails("line 2") { run(listOf("batch", code.path)) { "delete a\nedit zzz --color red\n" } }
        assertEquals(saved, draw.readText())
        cli("delete", "a")
        assertEquals(null, figures().single { it.id == "w" }.toShape)
        cli("delete", "--all")
        assertFalse(draw.exists())
    }

    @Test fun `brace stands next to the lines`() {
        fun ends(side: String, around: String): List<Double> {
            cli("add", "brace", "--around", around, "--side", side)
            val grid = TextGrid(code.readText().lines(), 1.0, 1.0)
            return figures().last().let { f -> listOf(grid.toPixels(f.from), grid.toPixels(f.to!!)) }.flatMap { listOf(it.x, it.y) }
        }
        assertEquals(listOf(24.0, 2.0, 24.0, 4.0), ends("right", "3-4"))
        assertEquals(listOf(3.0, 4.0, 3.0, 2.0), ends("left", "3-4"))
        assertEquals(listOf(8.0, 3.0, 14.0, 3.0), ends("top", "4:/second/"))
        assertEquals(listOf(14.0, 4.0, 8.0, 4.0), ends("bottom", "4:/second/"))
        fails("--side is for") { cli("add", "rect", "--around", "3", "--side", "left") }
    }

    @Test fun `figures are turned`() {
        cli("add", "rect", "--id", "r", "--at", "2:30", "--size", "10,2", "--angle", "-30")
        val before = figures().single()
        assertEquals(330.0, before.angle, 0.0)
        cli("rotate", "r", "--by", "45")
        assertEquals(before.copy(angle = 15.0), figures().single())
        cli("add", "line", "--id", "l", "--from", "3:40", "--to", "3:62")
        cli("rotate", "l", "--by", "90")
        // 22 columns are 8 lines high.
        val grid = TextGrid(code.readText().lines(), 1.0, 1.0)
        val (from, to) = figures().last().let { grid.toPixels(it.from) to grid.toPixels(it.to!!) }
        assertEquals(from.x, to.x, 0.01)
        assertEquals(from.y + 8, to.y, 0.01)
        fails("no --angle") { cli("edit", "l", "--angle", "5") }
        fails("--by") { cli("rotate", "r") }
    }

    @Test fun `tail of a bubble points to the code`() {
        cli("add", "bubble", "--id", "b", "--at", "2:40", "--size", "10,2", "--tail", "4:/second/")
        // The center is at column 44 and line 2, the tail is in the middle of the first symbol.
        assertEquals(-35.5 to 1.5, figures().single().tail!!.let { it.dx to it.dy })
        cli("edit", "b", "--tail", "none")
        assertEquals(null, figures().single().tail)
        fails("--tail is for") { cli("add", "rect", "--around", "1", "--tail", "1:1") }
    }

    @Test fun `links are checked and found after edits`() {
        val other = File(folder.newFolder("lib"), "B.cs").apply { writeText("one();\ntwo();\n") }
        cli("add", "rect", "--id", "r", "--around", "1", "--link", "lib/B.cs:2", "--text", "[t](:4) log.txt:900")
        assertEquals(mapOf("lib/B.cs:2" to "two();", ":4" to "int second = first;"), figures().single().linkCode.mapKeys { it.key.toString() })
        assertFalse("now line" in cli("show"))
        other.writeText("zero();\none();\ntwo();\n")
        assertTrue(cli("show"), "lib/B.cs:2 is now line 3" in cli("show"))
        fails("no such file: C.cs") { cli("edit", "r", "--link", "C.cs:1") }
        fails("no such file: C.cs") { cli("edit", "r", "--text", "see [this](C.cs:1)") }
        fails("only 4 lines") { cli("edit", "r", "--link", "lib/B.cs:9") }
        fails("bad link") { cli("edit", "r", "--link", "lib/B.cs") }
        other.delete()
        cli("edit", "r", "--color", "red")
        cli("edit", "r", "--link", "none", "--text", "x")
        assertEquals(null to emptyMap<Any, Any>(), figures().single().let { it.link to it.linkCode })
    }

    @Test fun `drawings follow the code edited later`() {
        cli("add", "rect", "--id", "r", "--around", "4:/second/")
        code.writeText("using X;\n\n" + code.readText())
        assertTrue(cli("show"), "6:8 -> 6:15" in cli("show"))
    }

    @Test fun `render shows figures`() {
        val out = File(folder.root, "p.png")
        cli("render", "--out", out.path)
        val plain = ImageIO.read(out)
        cli("add", "ellipse", "--around", "4", "--color", "#00ff00")
        cli("render", "--out", out.path, "--lines", "2-5")
        val image = ImageIO.read(out)
        assertTrue(image.height < plain.height)
        assertTrue((0 until image.height).any { y -> (0 until image.width).any { x -> image.getRGB(x, y) and 0xFFFFFF == 0x00FF00 } })
    }

    @Test fun `mistakes are explained and broken files are kept`() {
        fails("unknown option") { cli("add", "rect", "--around", "1", "--colour", "red") }
        fails("say where") { cli("add", "rect") }
        fails("needs --text") { cli("add", "text", "--at", "1:1") }
        fails("bad color") { cli("add", "rect", "--around", "1", "--color", "reddish") }
        fails("expected one of") { cli("add", "rect", "--around", "1", "--dash", "wavy") }
        assertFalse(draw.exists())
        draw.writeText("<<<<<<< conflict")
        fails("cannot read") { cli("add", "rect", "--around", "1") }
        assertEquals("<<<<<<< conflict", draw.readText())
    }

    @Test fun `batch words are split like in a shell`() {
        assertEquals(listOf("a", "b c", "d\"e", "", "f\\n"), Options.split("""a "b c" d\"e '' "f\n" """))
    }
}
