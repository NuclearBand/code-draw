package io.github.tr0st.codedraw.cli

import io.github.tr0st.codedraw.core.Align
import io.github.tr0st.codedraw.core.CellPoint
import io.github.tr0st.codedraw.core.DrawFormat
import io.github.tr0st.codedraw.core.Figure
import io.github.tr0st.codedraw.core.FigurePainter
import io.github.tr0st.codedraw.core.FigureType
import io.github.tr0st.codedraw.core.Head
import io.github.tr0st.codedraw.core.Label
import io.github.tr0st.codedraw.core.Link
import io.github.tr0st.codedraw.core.Offset
import io.github.tr0st.codedraw.core.Placed
import io.github.tr0st.codedraw.core.Relocator
import io.github.tr0st.codedraw.core.Style
import io.github.tr0st.codedraw.core.VAlign
import io.github.tr0st.codedraw.core.withLinks
import java.awt.Color
import java.awt.geom.Point2D
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Drawings of one code file with the commands that change them. */
class Drawing(private val codeFile: Path) {
    val drawFile: Path = codeFile.resolveSibling("${codeFile.name}.${DrawFormat.EXTENSION}")
    val lines: List<String>
    var figures: List<Figure>
        private set

    /** Only the proportions of a cell matter here: with the default line spacing of the editor a line is 2.75 symbols high. */
    private val painter = FigurePainter(CELL_HEIGHT, CELL_WIDTH, Renderer::font)

    init {
        if (codeFile.name.endsWith(".${DrawFormat.EXTENSION}")) throw UsageError("give the code file, not the drawing: $codeFile")
        if (!codeFile.isRegularFile()) throw UsageError("no such file: $codeFile")
        lines = codeFile.readText().removePrefix("\uFEFF").lines()
        figures = if (!drawFile.exists()) emptyList() else try {
            Relocator.relocate(DrawFormat.read(drawFile.readText()), lines)
        } catch (e: Exception) {
            throw UsageError("cannot read $drawFile: ${e.message}")
        }
    }

    fun save() {
        if (figures.isEmpty()) {
            drawFile.deleteIfExists()
            return
        }
        val text = DrawFormat.write(Relocator.withCode(figures) { lines.getOrNull(it - 1) })
        val temporary = Files.createTempFile(drawFile.toAbsolutePath().parent, ".${drawFile.name}", ".tmp")
        try {
            temporary.writeText(text)
            if (drawFile.exists()) Files.setPosixFilePermissions(temporary, Files.getPosixFilePermissions(drawFile))
            else Files.setPosixFilePermissions(temporary, Files.getPosixFilePermissions(codeFile) - EXECUTE)
            Files.move(temporary, drawFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temporary.deleteIfExists()
        }
    }

    /** Runs a changing command and returns its answer. */
    fun change(command: String, options: Options): String {
        val answer = when (command) {
            "add" -> add(options)
            "edit" -> edit(options)
            "move" -> move(options)
            "rotate" -> rotate(options)
            "delete" -> delete(options)
            else -> throw UsageError("unknown command '$command', see code-draw help")
        }
        options.finish(command)
        return answer
    }

    private fun add(o: Options): String {
        val typeName = o.values.singleOrNull() ?: throw UsageError("add needs one figure type: ${types()}")
        val type = FigureType.entries.firstOrNull { DrawFormat.nameOf(it) == typeName }
            ?: throw UsageError("unknown figure '$typeName', expected ${types()}")
        val id = o.take("id") ?: Figure.newId(figures.map { it.id }.toSet())
        if (id.isBlank() || figures.any { it.id == id }) throw UsageError("id '$id' is empty or already used")
        val template = Figure(
            id, type, CellPoint(1, 1, 0.0, 0.0),
            style = Style(Color(0xFF5555), 0.1, endHead = if (type == FigureType.ARROW) Head.ARROW else Head.NONE),
        )
        val styled = applyStyle(template, o, FigureType.TEXT == type)
        val figure = applyPlace(styled, o, isNew = true)
        figures = figures + figure
        reorder(o, figure.id)
        return describe(figure)
    }

    private fun edit(o: Options): String {
        val figure = find(o.values.singleOrNull() ?: throw UsageError("edit needs one id"))
        val changed = applyPlace(applyStyle(figure, o, false), o, isNew = false)
        figures = figures.map { if (it.id == figure.id) changed else it }
        reorder(o, figure.id)
        return describe(changed)
    }

    private fun move(o: Options): String {
        val lineShift = o.int("lines") ?: 0
        val colShift = o.int("cols") ?: 0
        if (o.values.isEmpty() || lineShift == 0 && colShift == 0) throw UsageError("move needs ids and --lines N and/or --cols N")
        val ids = o.values.map { find(it).id }.toSet()
        fun moved(p: CellPoint): CellPoint {
            if (p.line + lineShift < 1 || p.col + colShift < 1) throw UsageError("the figure would leave the file")
            return p.copy(line = p.line + lineShift, col = p.col + colShift)
        }
        figures = figures.map { if (it.id in ids) it.copy(from = moved(it.from), to = it.to?.let(::moved)) else it }
        return figures.filter { it.id in ids }.joinToString("\n", transform = ::describe)
    }

    private fun rotate(o: Options): String {
        val degrees = o.number("by") ?: 0.0
        if (o.values.isEmpty() || degrees == 0.0) throw UsageError("rotate needs ids and --by DEGREES")
        val ids = o.values.map { find(it).also { f -> if (f.type == null) throw UsageError("figure '${f.id}' was made by a newer version") }.id }.toSet()
        // An arrow turned without its figure comes off.
        val placed = connected().filter { it.figure.id in ids }.map { p ->
            p.copy(figure = p.figure.copy(fromShape = p.figure.fromShape.takeIf { it in ids }, toShape = p.figure.toShape.takeIf { it in ids }))
        }
        val pivot = painter.pivot(placed)
        val turned = placed.associate { old ->
            val new = painter.rotate(old, pivot, degrees)
            val isSame = new.a.distance(old.a) < 1e-6
            old.figure.id to if (isSame) new.figure else new.figure.copy(from = cell(new.a), to = new.b?.let(::cell))
        }
        figures = figures.map { turned[it.id] ?: it }
        return figures.filter { it.id in ids }.joinToString("\n", transform = ::describe)
    }

    private fun delete(o: Options): String {
        val ids = if (o.flag("all")) figures.map { it.id }.toSet() else o.values.map { find(it).id }.toSet()
        if (ids.isEmpty() && figures.isNotEmpty()) throw UsageError("delete needs ids or --all")
        figures = figures.filter { it.id !in ids }.map {
            it.copy(fromShape = it.fromShape.takeIf { id -> id !in ids }, toShape = it.toShape.takeIf { id -> id !in ids })
        }
        return "deleted: ${ids.joinToString(" ")}"
    }

    private fun reorder(o: Options, id: String) {
        val figure = find(id)
        if (o.flag("front")) figures = figures - figure + figure
        if (o.flag("back")) figures = listOf(figure) + (figures - figure)
    }

    private fun find(id: String): Figure = figures.firstOrNull { it.id == id }
        ?: throw UsageError("no figure with id '$id', there are: ${figures.joinToString { it.id }.ifEmpty { "none" }}")

    private fun applyStyle(figure: Figure, o: Options, needsText: Boolean): Figure {
        val type = figure.type ?: throw UsageError("figure '${figure.id}' was made by a newer version")
        val old = figure.style
        val color = o.take("color")?.let(::color) ?: old.color
        val style = Style(
            color = color,
            width = positive(o.number("width"), "--width") ?: old.width,
            fill = o.take("fill").let { if (it == null) old.fill else if (it == "none") null else color(it) },
            fillStyle = o.take("fill-style")?.let { DrawFormat.valueOf(it) } ?: old.fillStyle,
            dash = o.take("dash")?.let { DrawFormat.valueOf(it) } ?: old.dash,
            rough = o.int("rough")?.also { if (it !in 0..2) throw UsageError("--rough must be 0, 1 or 2") } ?: old.rough,
            round = if (o.flag("round")) true else if (o.flag("sharp")) false else old.round,
            opacity = o.int("opacity")?.also { if (it !in 1..100) throw UsageError("--opacity must be from 1 to 100") } ?: old.opacity,
            startHead = o.take("start-head")?.let { DrawFormat.valueOf(it) } ?: old.startHead,
            endHead = o.take("end-head")?.let { DrawFormat.valueOf(it) } ?: old.endHead,
        )
        val text = o.take("text")?.replace("\\n", "\n")
        if (needsText && text.isNullOrEmpty()) throw UsageError("a text figure needs --text")
        val isText = type == FigureType.TEXT
        val angle = o.number("angle")
        if (type.isLinear && angle != null) throw UsageError("a ${DrawFormat.nameOf(type)} has no --angle, move its ends or use code-draw rotate")
        val link = o.take("link")
        val base = figure.label ?: if (text == null) null else Label(
            text, "JetBrains Mono", 1.0, color,
            if (isText || type == FigureType.BRACE) Align.LEFT else Align.CENTER, if (isText) VAlign.TOP else VAlign.MIDDLE,
        )
        val font = o.take("font")
        val size = positive(o.number("font-size"), "--font-size")
        val textColor = o.take("text-color")?.let(::color)
        val align = o.take("align")?.let { DrawFormat.valueOf<Align>(it) }
        val valign = o.take("valign")?.let { DrawFormat.valueOf<VAlign>(it) }
        if (base == null && (font != null || size != null || textColor != null || align != null || valign != null)) {
            throw UsageError("the figure has no text, add --text")
        }
        val label = base?.copy(
            text = text ?: base.text, font = font ?: base.font, size = size ?: base.size, color = textColor ?: base.color,
            align = align ?: base.align, valign = valign ?: base.valign,
        )
        val changed = figure.copy(
            style = style, label = label, angle = angle?.let { (it % 360 + 360) % 360 } ?: figure.angle,
            link = if (link == null) figure.link else if (link == "none") null
            else Link.parse(link) ?: throw UsageError("bad link '$link', expected PATH:LINE, for example ../Order.cs:42"),
        )
        return if (text == null && link == null) changed else prepareLinks(changed)
    }

    /** Paths in links are relative to the folder of the code. Those from the current directory are fixed. */
    private fun prepareLinks(figure: Figure): Figure {
        val folder = codeFile.toAbsolutePath().normalize().parent
        val prepared = figure.withLinks(
            normalize = { link ->
                val here = Path.of(link.path).toAbsolutePath().normalize()
                if (link.path.isEmpty() || folder.resolve(link.path).isRegularFile() || !here.isRegularFile()) link
                else Link(folder.relativize(here).joinToString("/"), link.line)
            },
            lineText = { linesOf(it)?.getOrNull(it.line - 1) },
        )
        // What only looks like a link may be anything, for example a piece of a log.
        val titled = prepared.label?.text?.lines().orEmpty().map(Link::read)
            .flatMap { line -> line.links.filter { (range, link) -> line.text.substring(range) != link.toString() }.map { it.second } }
        for (link in listOfNotNull(prepared.link) + titled) {
            val target = linesOf(link) ?: throw UsageError("no such file: ${link.path}, paths of links are relative to $folder")
            if (link.line > target.size) throw UsageError("${link.path} has only ${target.size} lines")
        }
        return prepared
    }

    private fun linesOf(link: Link): List<String>? = if (link.path.isEmpty()) lines else
        codeFile.toAbsolutePath().normalize().parent.resolve(link.path).takeIf { it.isRegularFile() }?.let {
            // Not readText, which fails on binary files.
            String(Files.readAllBytes(it), Charsets.UTF_8).removePrefix("\uFEFF").lines()
        }

    private fun applyPlace(figure: Figure, o: Options, isNew: Boolean): Figure {
        val type = figure.type!!
        val around = o.take("around")
        val at = o.take("at")
        val size = o.pair("size")
        val from = o.take("from")
        val to = o.take("to")
        val points = o.take("points")?.trim()?.split(Regex("\\s+"))?.map { Options.parsePair(it, "--points").let { p -> Offset(p.first, p.second) } }
        val bend = o.take("bend")?.let { if (it == "none") null else Options.parsePair(it, "--bend").let { p -> Offset(p.first, p.second) } }
        val fromShape = o.take("from-shape")?.let { target(it, figure.id) }
        val toShape = o.take("to-shape")?.let { target(it, figure.id) }
        val unbind = o.flag("unbind")
        val tail = o.take("tail")
        val side = o.take("side")
        if (!type.isConnector && (fromShape != null || toShape != null || unbind)) {
            throw UsageError("--from-shape, --to-shape and --unbind are for lines and arrows")
        }
        if (!type.isLinear && bend != null) throw UsageError("--bend is for lines, arrows and braces")
        if (type != FigureType.CURVE && points != null) throw UsageError("--points is for curves")
        if (type != FigureType.BUBBLE && tail != null) throw UsageError("--tail is for bubbles")
        if (side != null && (type != FigureType.BRACE || around == null)) throw UsageError("--side is for braces with --around")
        if (!type.isBox && size != null) throw UsageError("--size is for rect, ellipse, diamond and bubble")
        if (!type.isBox && type != FigureType.BRACE && around != null) throw UsageError("--around is not for ${DrawFormat.nameOf(type)}")
        if (!type.hasEnd && to != null) throw UsageError("${DrawFormat.nameOf(type)} has no --to")

        var result = figure.copy(
            points = points ?: figure.points,
            fromShape = fromShape ?: figure.fromShape.takeIf { !unbind && from == null },
            toShape = toShape ?: figure.toShape.takeIf { !unbind && to == null },
            bend = bend ?: figure.bend,
        )
        when {
            around != null -> {
                if (listOfNotNull(at, size, from, to).isNotEmpty()) throw UsageError("--around cannot be used with --at, --size, --from and --to")
                (if (type == FigureType.BRACE) beside(around, side ?: "right") else around(around, type)).let { (a, b) -> result = result.copy(from = a, to = b) }
            }
            at != null || size != null -> {
                if (from != null || to != null) throw UsageError("--at and --size cannot be used with --from and --to")
                val start = at?.let { point(it, 0.0, 0.0) } ?: if (isNew) throw UsageError("--size needs --at") else figure.from
                result = result.copy(from = start)
                if (type.isBox) {
                    val (cols, rows) = size ?: figure.label?.takeIf { isNew }?.let(::boxSize) ?: figure.to?.takeIf { !isNew }?.let { sizeOf(figure) }
                        ?: throw UsageError("--at needs --size COLS,LINES or --text to take the size from")
                    result = result.copy(to = shifted(start, cols, rows))
                } else if (type.isLinear) {
                    throw UsageError("a ${DrawFormat.nameOf(type)} is placed with --from and --to")
                }
            }
            else -> {
                // Boxes and braces take the lines of their ends as a whole.
                val isWhole = type.isBox || type == FigureType.BRACE || type == FigureType.TEXT
                val x = if (type.isBox || type == FigureType.TEXT) 0.0 to 1.0 else 0.5 to 0.5
                val y = if (isWhole) 0.0 to 1.0 else 0.5 to 0.5
                val start = from?.let { point(it, x.first, y.first) } ?: fromShape?.let { middleOf(it) }
                val end = to?.let { point(it, x.second, y.second) } ?: toShape?.let { middleOf(it) }
                if (isNew && start == null) throw UsageError(placeHelp(type))
                if (isNew && type.hasEnd && end == null) throw UsageError(placeHelp(type))
                result = result.copy(from = start ?: figure.from, to = end ?: figure.to)
            }
        }
        if (tail != null) {
            val p = place(result)
            val box = painter.box(p)
            result = result.copy(tail = if (tail == "none") null else painter.unturned(p, place(result.copy(from = point(tail, 0.5, 0.5))).a).let {
                Offset((it.x - box.centerX) / CELL_WIDTH, (it.y - box.centerY) / CELL_HEIGHT)
            })
        }
        if (type == FigureType.CURVE && result.points.size < 2) throw UsageError("a curve needs --points \"0,0 3,1 6,0\"")
        return result
    }

    private fun placeHelp(type: FigureType) = when {
        type == FigureType.BRACE -> "say where: --around LINES or --from POINT --to POINT"
        type.isBox -> "say where: --around LINES, --at POINT or --from POINT --to POINT"
        type.isLinear -> "say where: --from POINT or --from-shape ID, and --to POINT or --to-shape ID"
        else -> "say where: --at POINT"
    }

    private fun target(id: String, own: String): String {
        val type = find(id).type
        if (id == own || type?.isTarget != true) throw UsageError("'$id' is not a figure an arrow can be attached to")
        return id
    }

    private fun middleOf(id: String): CellPoint = cell(painter.pivot(listOf(place(find(id)))))

    private fun place(figure: Figure): Placed = TextGrid(lines, CELL_WIDTH, CELL_HEIGHT).place(listOf(figure)).single()
    private fun connected(): List<Placed> = painter.connect(TextGrid(lines, CELL_WIDTH, CELL_HEIGHT).place(figures))
    private fun cell(point: Point2D): CellPoint = shifted(CellPoint(1, 1, 0.0, 0.0), point.x / CELL_WIDTH, point.y / CELL_HEIGHT)

    /** Columns and lines the figure takes. */
    private fun sizeOf(figure: Figure): Pair<Double, Double> {
        val b = painter.box(place(figure))
        return b.width / CELL_WIDTH to b.height / CELL_HEIGHT
    }

    /** With a reserve, since the height of lines, which the text depends on, varies between editors. */
    private fun boxSize(label: Label): Pair<Double, Double> = painter.measure(label).let { it.dx * 1.15 + 2 to it.dy }

    /** Works in screen columns, so that boxes keep the width even if lines have tabs. */
    private fun shifted(p: CellPoint, cols: Double, rows: Double): CellPoint {
        val grid = TextGrid(lines, 1.0, 1.0)
        val start = grid.toPixels(p)
        val y = start.y + rows
        // A border on the edge of a line belongs to the line above it.
        val line = maxOf(1, ceil(y).toInt())
        return cellAt(grid, line, start.x + cols, y - (line - 1))
    }

    private fun cellAt(grid: TextGrid, line: Int, x: Double, y: Double): CellPoint {
        val text = lines.getOrElse(line - 1) { "" }
        var index = 0
        while (index < text.length && grid.visualColumn(line, index + 1) <= x) index++
        val start = grid.visualColumn(line, index)
        if (index == text.length) return floor(x - start).coerceAtLeast(0.0).let { CellPoint(line, index + it.toInt() + 1, x - start - it, y) }
        return CellPoint(line, index + 1, (x - start) / (grid.visualColumn(line, index + 1) - start), y)
    }

    /** Lines and screen columns, 0-based and without the last one, taken by `12-15` or `12:/text/`. */
    private class Area(val first: Int, val last: Int, val left: Int, val right: Int)

    private fun area(text: String): Area {
        val grid = TextGrid(lines, 1.0, 1.0)
        val needle = Regex("(\\d+):/(.+)/").matchEntire(text)
        val first: Int
        val last: Int
        val left: Int
        val right: Int
        if (needle != null) {
            first = existingLine(needle.groupValues[1])
            last = first
            val index = indexOf(first, needle.groupValues[2])
            left = grid.visualColumn(first, index)
            right = grid.visualColumn(first, index + needle.groupValues[2].length)
        } else {
            val range = parseLines(text)
            first = range.first
            last = range.last
            if (last > lines.size) throw UsageError("the file has only ${lines.size} lines")
            val used = (first..last).filter { lines[it - 1].isNotBlank() }
            if (used.isEmpty()) throw UsageError("lines $text are empty")
            left = used.minOf { line -> grid.visualColumn(line, lines[line - 1].indexOfFirst { !it.isWhitespace() }) }
            right = used.maxOf { line -> grid.visualColumn(line, lines[line - 1].trimEnd().length) }
        }
        return Area(first, last, left, right)
    }

    /** Ends of a brace that points away from the lines. */
    private fun beside(text: String, side: String): Pair<CellPoint, CellPoint> {
        val area = area(text)
        val grid = TextGrid(lines, 1.0, 1.0)
        fun top(column: Double) = cellAt(grid, area.first, maxOf(0.0, column), 0.0)
        fun bottom(column: Double) = cellAt(grid, area.last, maxOf(0.0, column), 1.0)
        return when (side) {
            "right" -> top(area.right + 1.0) to bottom(area.right + 1.0)
            "left" -> bottom(area.left - 1.0) to top(area.left - 1.0)
            "top" -> top(area.left.toDouble()) to top(area.right.toDouble())
            "bottom" -> bottom(area.right.toDouble()) to bottom(area.left.toDouble())
            else -> throw UsageError("unknown value '$side', expected one of: right, left, top, bottom")
        }
    }

    private fun around(text: String, type: FigureType): Pair<CellPoint, CellPoint> {
        val area = area(text)
        val (first, last) = area.first to area.last
        val (left, right) = area.left to area.right
        val grid = TextGrid(lines, 1.0, 1.0)
        // An ellipse and a diamond must be bigger for the corners of the text to stay inside.
        val extra = when (type) {
            FigureType.ELLIPSE -> 0.21
            FigureType.DIAMOND -> 0.5
            else -> 0.0
        }
        val dx = 0.5 + (right - left) * extra
        val dy = (last - first + 1) * extra
        val fromLine = maxOf(1, floor(first - dy).toInt())
        val toLine = ceil(last + dy).toInt()
        return cellAt(grid, fromLine, maxOf(0.0, left - dx), maxOf(0.0, first - dy - fromLine)) to
            cellAt(grid, toLine, right + dx, last + dy - toLine + 1)
    }

    /** `LINE:COL`, `LINE:end+N`, `LINE:/text/`, `LINE:/text/>`, each may be followed by `@x,y`. */
    private fun point(text: String, x: Double, y: Double): CellPoint {
        val match = Regex("(\\d+):(?:(\\d+)|end(?:\\+(\\d+))?|/(.+)/(>?))(?:@([-0-9.]+,[-0-9.]+))?").matchEntire(text)
            ?: throw UsageError("bad point '$text', expected LINE:COL, LINE:end+N or LINE:/text/, see code-draw help")
        val (lineText, col, afterEnd, needle, after, inCell) = match.destructured
        val line = existingLine(lineText)
        val index = when {
            col.isNotEmpty() -> (col.toInt() - 1).also { if (it < 0) throw UsageError("columns start with 1: $text") }
            needle.isNotEmpty() -> indexOf(line, needle) + if (after.isEmpty()) 0 else needle.length
            else -> lines[line - 1].length + (afterEnd.toIntOrNull() ?: 0)
        }
        val (px, py) = if (inCell.isEmpty()) x to y else Options.parsePair(inCell, "position in '$text'")
        return CellPoint(line, index + 1, px, py)
    }

    private fun existingLine(text: String): Int {
        val line = text.toIntOrNull() ?: 0
        if (line !in 1..lines.size) throw UsageError("line $text is outside of the file, which has ${lines.size} lines")
        return line
    }

    private fun indexOf(line: Int, needle: String): Int {
        val text = lines[line - 1]
        val index = text.indexOf(needle)
        if (index < 0) throw UsageError("line $line does not contain '$needle', it is: ${text.trim()}")
        if (text.indexOf(needle, index + 1) >= 0) throw UsageError("'$needle' is met in line $line more than once, use a longer piece or LINE:COL")
        return index
    }

    fun describe(figure: Figure): String {
        if (figure.type == null) return "${figure.id}  made by a newer version"
        fun at(p: CellPoint) = "${p.line}:${p.col}"
        return buildString {
            append("${figure.id}  ${DrawFormat.nameOf(figure.type!!)}  ")
            append(figure.fromShape?.let { "[$it]" } ?: at(figure.from))
            figure.to?.let { to -> append(" -> ").append(figure.toShape?.let { "[$it]" } ?: at(to)) }
            append("  ${DrawFormat.colorToHex(figure.style.color)}")
            if (figure.angle != 0.0) append("  turned by ${figure.angle.roundToInt()}")
            figure.label?.text?.takeIf { it.isNotEmpty() }?.let { append("  \"${it.replace("\n", "\\n")}\"") }
            figure.link?.let { append("  link $it") }
            for (link in figure.links) {
                val line = linesOf(link)?.let { link.locate(it, figure.linkCode[link]) } ?: continue
                if (line != link.line) append("  ($link is now line $line)")
            }
        }
    }

    companion object {
        private const val CELL_WIDTH = 8.0
        private const val CELL_HEIGHT = 22.0
        private val EXECUTE = java.nio.file.attribute.PosixFilePermissions.fromString("--x--x--x")
        private val NAMED_COLORS = mapOf(
            "red" to 0xFF5555, "orange" to 0xFF9F40, "yellow" to 0xF2C94C, "green" to 0x4CBB6C,
            "blue" to 0x4A90E2, "purple" to 0xA675E0, "gray" to 0x909090, "white" to 0xFFFFFF, "black" to 0x000000,
        )

        private fun types() = FigureType.entries.joinToString { DrawFormat.nameOf(it) }
        private fun color(text: String): Color = NAMED_COLORS[text]?.let { Color(it) } ?: DrawFormat.colorFromHex(text)
        private fun positive(value: Double?, name: String) = value?.also { if (it <= 0) throw UsageError("$name must be positive") }

        fun parseLines(text: String): IntRange {
            val match = Regex("(\\d+)(?:-(\\d+))?").matchEntire(text) ?: throw UsageError("bad lines '$text', expected 12 or 12-15")
            val first = match.groupValues[1].toInt()
            val last = match.groupValues[2].ifEmpty { match.groupValues[1] }.toInt()
            if (first < 1 || last < first) throw UsageError("bad lines '$text'")
            return first..last
        }
    }
}
