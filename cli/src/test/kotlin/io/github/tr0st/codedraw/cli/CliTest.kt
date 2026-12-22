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
