package io.github.tr0st.codedraw.core

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.awt.Color
import java.math.BigDecimal
import java.math.RoundingMode

/** Reads and writes `.draw` files: JSON with one figure per line, so that git diffs stay readable. */
object DrawFormat {
    const val EXTENSION = "draw"
    private const val VERSION = 3
    private val NO_POINT = CellPoint(1, 1, 0.0, 0.0)

    fun write(figures: List<Figure>): String =
        figures.joinToString(",\n", "{\n\"version\": ${versionOf(figures)},\n\"shapes\": [\n", "\n]\n}\n") { "  " + writeFigure(it) }

    /** Version 2 would lose angles and links, but it reads everything else and keeps figures it does not know. */
    private fun versionOf(figures: List<Figure>) = if (figures.any { it.angle != 0.0 || it.links.isNotEmpty() }) VERSION else 2

    /** Throws an exception if the text is not a drawing this version can safely rewrite. */
    fun read(text: String): List<Figure> {
        val root = JsonParser.parseString(text.removePrefix("\uFEFF")).asJsonObject
        val version = root.get("version").asInt
        require(version <= VERSION) { "format version $version is newer than supported ($VERSION)" }
        val figures = root.getAsJsonArray("shapes").mapIndexed { i, json -> readFigure(json.asJsonObject, "s${i + 1}") }
        val repeated = figures.groupBy { it.id }.filter { it.value.size > 1 }.keys
        require(repeated.isEmpty()) { "repeated ids: ${repeated.joinToString()}" }
        return figures
    }

    fun writeFigure(figure: Figure): String {
        if (figure.type == null) return requireNotNull(figure.raw)
        val json = JsonObject()
        json.addProperty("id", figure.id)
        json.addProperty("type", nameOf(figure.type))
        json.add("from", writeCell(figure.from))
        figure.to?.let { json.add("to", writeCell(it)) }
        if (figure.points.isNotEmpty()) json.add("points", JsonArray().apply { figure.points.forEach { add(writeOffset(it)) } })
        figure.bend?.let { json.add("bend", writeOffset(it)) }
        figure.tail?.let { json.add("tail", writeOffset(it)) }
        if (figure.angle != 0.0) json.addProperty("angle", round(figure.angle))
        figure.fromShape?.let { json.addProperty("fromShape", it) }
        figure.toShape?.let { json.addProperty("toShape", it) }
        val s = figure.style
        json.addProperty("color", colorToHex(s.color))
        json.addProperty("width", round(s.width))
        s.fill?.let { json.addProperty("fill", colorToHex(it)) }
        if (s.fillStyle != FillStyle.SOLID) json.addProperty("fillStyle", nameOf(s.fillStyle))
        if (s.dash != Dash.SOLID) json.addProperty("dash", nameOf(s.dash))
        if (s.rough != 0) json.addProperty("rough", s.rough)
        if (s.round) json.addProperty("round", true)
        if (s.opacity != 100) json.addProperty("opacity", s.opacity)
        if (s.startHead != Head.NONE) json.addProperty("startHead", nameOf(s.startHead))
        if (s.endHead != Head.NONE) json.addProperty("endHead", nameOf(s.endHead))
        figure.label?.let {
            json.addProperty("text", it.text)
            json.addProperty("font", it.font)
            json.addProperty("fontSize", round(it.size))
            json.addProperty("textColor", colorToHex(it.color))
            if (it.align != Align.LEFT) json.addProperty("align", nameOf(it.align))
            if (it.valign != VAlign.TOP) json.addProperty("valign", nameOf(it.valign))
        }
        figure.link?.let { json.addProperty("link", it.toString()) }
        if (figure.linkCode.isNotEmpty()) {
            json.add("linkCode", JsonObject().apply { figure.linkCode.forEach { (link, code) -> addProperty(link.toString(), code) } })
        }
        return json.toString()
    }

    fun readFigure(json: JsonObject, defaultId: String): Figure {
        val id = json.get("id")?.asString ?: defaultId
        val typeName = json.get("type").asString
        val type = FigureType.entries.firstOrNull { nameOf(it) == typeName }
            ?: return Figure(id, null, NO_POINT, style = Style(Color.GRAY, 0.1), raw = json.toString())
        // Version 1 called the beginning of a curve "start".
        val from = readCell((json.get("from") ?: json.get("start")).asJsonObject)
        val to = if (type.hasEnd) readCell(json.getAsJsonObject("to")) else null
        return Figure(
            id = id,
            type = type,
            from = from,
            to = to,
            points = json.getAsJsonArray("points")?.map { readOffset(it.asJsonArray) }.orEmpty(),
            bend = json.getAsJsonArray("bend")?.let(::readOffset),
            tail = json.getAsJsonArray("tail")?.let(::readOffset),
            angle = if (type.isLinear) 0.0 else json.get("angle")?.asDouble ?: 0.0,
            fromShape = json.get("fromShape")?.asString,
            toShape = json.get("toShape")?.asString,
            style = Style(
                color = colorFromHex(json.get("color").asString),
                width = json.get("width").asDouble,
                fill = json.get("fill")?.let { colorFromHex(it.asString) },
                fillStyle = json.enum("fillStyle", FillStyle.SOLID),
                dash = json.enum("dash", Dash.SOLID),
                rough = json.get("rough")?.asInt ?: 0,
                round = json.get("round")?.asBoolean ?: false,
                opacity = json.get("opacity")?.asInt ?: 100,
                startHead = json.enum("startHead", Head.NONE),
                endHead = json.enum("endHead", Head.NONE),
            ),
            label = json.get("text")?.let {
                Label(
                    it.asString, json.get("font").asString, json.get("fontSize").asDouble, colorFromHex(json.get("textColor").asString),
                    json.enum("align", Align.LEFT), json.enum("valign", VAlign.TOP),
                )
            },
            link = json.get("link")?.let { readLink(it.asString) },
            linkCode = json.getAsJsonObject("linkCode")?.entrySet()?.associate { readLink(it.key) to it.value.asString }.orEmpty(),
        )
    }

    fun nameOf(value: Enum<*>) = value.name.lowercase()

    inline fun <reified T : Enum<T>> valueOf(name: String): T = requireNotNull(enumValues<T>().firstOrNull { nameOf(it) == name }) {
        "unknown value '$name', expected one of: ${enumValues<T>().joinToString { nameOf(it) }}"
    }

    private inline fun <reified T : Enum<T>> JsonObject.enum(name: String, default: T): T = get(name)?.let { valueOf<T>(it.asString) } ?: default

    private fun writeCell(cell: CellPoint) = JsonObject().apply {
        addProperty("line", cell.line)
        addProperty("col", cell.col)
        addProperty("x", round(cell.x))
        addProperty("y", round(cell.y))
        cell.code?.let { addProperty("code", it) }
    }

    private fun readCell(json: JsonObject) = CellPoint(
        json.get("line").asInt.coerceAtLeast(1), json.get("col").asInt.coerceAtLeast(1),
        json.get("x").asDouble, json.get("y").asDouble, json.get("code")?.asString,
    )

    private fun readLink(text: String) = requireNotNull(Link.parse(text)) { "bad link '$text', expected path:line" }

    private fun writeOffset(offset: Offset) = JsonArray().apply { add(round(offset.dx)); add(round(offset.dy)) }
    private fun readOffset(json: JsonArray) = Offset(json[0].asDouble, json[1].asDouble)

    private fun round(value: Double): BigDecimal {
        val rounded = BigDecimal.valueOf(value).setScale(3, RoundingMode.HALF_UP).stripTrailingZeros()
        return if (rounded.scale() < 0) rounded.setScale(0) else rounded
    }

    fun colorToHex(color: Color): String =
        if (color.alpha == 255) "#%02x%02x%02x".format(color.red, color.green, color.blue)
        else "#%02x%02x%02x%02x".format(color.red, color.green, color.blue, color.alpha)

    fun colorFromHex(hex: String): Color {
        val digits = hex.removePrefix("#")
        val value = digits.takeIf { it.length == 6 || it.length == 8 }?.toLongOrNull(16)
        requireNotNull(value) { "bad color '$hex', expected #rrggbb or #rrggbbaa" }
        return if (digits.length == 6) Color(value.toInt())
        else Color((value shr 24).toInt() and 255, (value shr 16).toInt() and 255, (value shr 8).toInt() and 255, value.toInt() and 255)
    }
}
