package io.github.tr0st.codedraw.cli

import java.io.File
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    try {
        println(run(args.toList()))
    } catch (e: UsageError) {
        fail(e.message)
    } catch (e: IllegalArgumentException) {
        fail(e.message)
    } catch (e: java.io.IOException) {
        fail(e.toString())
    }
}

private fun fail(message: String?): Nothing {
    System.err.println("error: $message")
    exitProcess(1)
}

fun run(args: List<String>, input: () -> String = { System.`in`.bufferedReader().readText() }): String {
    val command = args.firstOrNull() ?: "help"
    if (command in setOf("help", "--help", "-h")) return HELP
    if (command !in setOf("show", "render", "batch", "add", "edit", "move", "rotate", "delete")) throw UsageError("unknown command '$command', see code-draw help")
    val file = args.getOrNull(1)?.takeIf { !it.startsWith("--") } ?: throw UsageError("$command needs a code file, see code-draw help")
    val drawing = Drawing(Path.of(file))
    val options = Options(args.drop(2))
    return when (command) {
        "show" -> {
            val isJson = options.flag("json")
            options.finish(command)
            when {
                isJson -> io.github.tr0st.codedraw.core.DrawFormat.write(drawing.figures).trimEnd()
                drawing.figures.isEmpty() -> "no drawings"
                else -> drawing.figures.joinToString("\n", transform = drawing::describe)
            }
        }
        "render" -> {
            val out = File(options.take("out") ?: throw UsageError("render needs --out FILE.png"))
            val range = options.take("lines")?.let(Drawing::parseLines)
            if (range != null && range.first > drawing.lines.size) throw UsageError("the file has only ${drawing.lines.size} lines")
            val size = options.int("font-size") ?: 16
            if (size !in 6..60) throw UsageError("--font-size must be from 6 to 60")
            options.finish(command)
            val image = Renderer.render(drawing.lines, drawing.figures, range, size)
            if (!ImageIO.write(image, "png", out)) throw UsageError("cannot write $out")
            "$out ${image.width}x${image.height}"
        }
        "batch" -> {
            options.finish(command)
            val answers = input().lines().withIndex().filter { it.value.isNotBlank() && !it.value.trimStart().startsWith("#") }.map { (i, line) ->
                try {
                    val words = Options.split(line)
                    drawing.change(words[0], Options(words.drop(1)))
                } catch (e: Exception) {
                    throw UsageError("line ${i + 1}: ${e.message}. Nothing is saved")
                }
            }
            drawing.save()
            answers.joinToString("\n")
        }
        else -> drawing.change(command, options).also { drawing.save() }
    }
}

private val HELP = """
code-draw: vector drawings over code. Drawings of Foo.cs are kept in Foo.cs.draw and shown by the Code Draw IDE plugin.

  code-draw show FILE [--json]                 list figures with their ids
  code-draw render FILE --out P.png [--lines A-B] [--font-size N]
                                               picture of the code with the drawings, look at it to check the result
  code-draw add FILE TYPE PLACE [STYLE]        TYPE: line arrow rect ellipse diamond text curve brace bubble;
                                               prints the id
  code-draw edit FILE ID [PLACE] [STYLE]       change only what is given
  code-draw move FILE ID... [--lines N] [--cols N]
  code-draw rotate FILE ID... --by DEGREES     clockwise around their common center
  code-draw delete FILE ID... | --all
  code-draw batch FILE < COMMANDS              many add/edit/move/rotate/delete at once, a line each, without FILE;
                                               if any fails, nothing is saved

PLACE
  rect ellipse diamond bubble:
                           --around 12-15         around the text of the lines
                           --around 12:/amount/   around a piece of a line
                           --at POINT [--size COLS,LINES]   without --size it fits --text
                           --from POINT --to POINT          opposite corners
  line, arrow:             --from POINT | --from-shape ID,  --to POINT | --to-shape ID
                           an attached end follows the figure; --unbind detaches both
                           --bend COLS,LINES      pull the middle aside, "none" straightens
  bubble:                  --tail POINT           where its tail points to, "none" for the usual place
  brace:                   --around 12-20 [--side right|left|top|bottom]   next to the lines or to a piece of a line
                           --from POINT --to POINT   it points to the right if drawn downwards, --bend moves its tip
  text:                    --at POINT
  curve:                   --at POINT --points "0,0 3,-1 6,0"   offsets from POINT in columns and lines

POINT
  12:5        line 12, symbol 5, both from 1; the column may be past the line end
  12:end+3    3 columns after the end of line 12
  12:/foo/    the beginning of "foo" in line 12,  12:/foo/>  right after it
  ...@x,y     position inside the symbol cell: 0,0 is the top left corner, 1,1 is the bottom right one

STYLE
  --color C  --width 0.1 (in line heights)  --dash solid|dashed|dotted  --rough 0|1|2 (hand-drawn look)
  --fill C|none  --fill-style solid|hachure|cross  --round|--sharp (corners)  --opacity 1..100
  --start-head, --end-head none|arrow|triangle|dot|bar
  --text "a\nb"  --font NAME  --font-size 2 (in code lines: 2 is two lines high)  --text-color C
  --align left|center|right  --valign top|middle|bottom
  --angle DEGREES (clockwise; for lines, arrows and braces use rotate)
  --id NAME (for add)  --front|--back
  C is #rrggbb, #rrggbbaa or red orange yellow green blue purple gray white black

LINKS open a line of a file by a click. Paths are relative to the folder of FILE. If the line moves later, it is found by its text.
  --link ../Order.cs:42 | none      on the whole figure
  --text "see [checks](../Order.cs:42)" or "see ../Order.cs:42"      inside of the text

EXAMPLE
  code-draw batch Player.cs <<'END'
  add rect --id guard --around 12-13 --color orange --round
  add rect --id note --at 12:end+20 --text "Early exit" --font-size 2 --color orange
  add arrow --from-shape note --to-shape guard --color orange
  END
  code-draw render Player.cs --out /tmp/p.png --lines 5-20

Put notes to the right of the code (LINE:end+N) so that they do not cover it. Lines are found again by their text
when the code is edited, so there is no need to move figures after every edit. Save the file in the IDE first.
""".trim()
