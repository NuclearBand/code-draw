package io.github.tr0st.codedraw.core

import kotlin.math.abs

/** A place in a file. [path] is relative to the folder of the file with the drawing, empty for that file itself. */
data class Link(val path: String, val line: Int) {
    override fun toString() = "$path:$line"

    /** Where the line is now, if the file was edited after the link had been made. */
    fun locate(lines: List<String>, code: String?): Int =
        if (code == null) line
        else lines.indices.filter { Relocator.codeOf(lines[it]) == code }.minByOrNull { abs(it + 1 - line) }?.plus(1) ?: line

    companion object {
        /** `[title](path:line)` or just `path/File.ext:line`. */
        private val IN_TEXT = Regex("""(?U)\[([^\[\]\n]+)]\(([^()\n]*:\d+)\)|(?<![\w/\\:.-])[\w./\\-]*\w\.[A-Za-z]\w*:\d+\b""")
        private val PLACE = Regex("""(.*):(\d+)""")

        /** Null if the text is not `path:line`. */
        fun parse(text: String): Link? {
            val (path, line) = PLACE.matchEntire(text.trim())?.destructured ?: return null
            return Link(path.trim().replace('\\', '/'), line.toIntOrNull()?.takeIf { it > 0 } ?: return null)
        }

        /** Changes the links in the text. */
        fun replace(text: String, change: (Link) -> Link): String = IN_TEXT.replace(text) { match ->
            val title = match.groupValues[1]
            val link = parse(if (title.isEmpty()) match.value else match.groupValues[2])
            if (link == null) match.value else if (title.isEmpty()) change(link).toString() else "[$title](${change(link)})"
        }

        /** A line of text the way it is shown. */
        fun read(line: String): LinkedText {
            val links = ArrayList<Pair<IntRange, Link>>()
            var end = 0
            val text = buildString {
                for (match in IN_TEXT.findAll(line)) {
                    val title = match.groupValues[1].ifEmpty { match.value }
                    val link = parse(match.groupValues[2].ifEmpty { match.value }) ?: continue
                    append(line, end, match.range.first)
                    links.add(length until length + title.length to link)
                    append(title)
                    end = match.range.last + 1
                }
                append(line, end, line.length)
            }
            return LinkedText(text, links)
        }
    }
}

/** Text without the addresses of its [links], which are given by ranges of the titles. */
class LinkedText(val text: String, val links: List<Pair<IntRange, Link>>)

/** Fixes links with [normalize] and remembers the code they lead to, by which the line is found after edits. */
fun Figure.withLinks(normalize: (Link) -> Link, lineText: (Link) -> String?): Figure {
    val fixed = copy(link = link?.let(normalize), label = label?.let { it.copy(text = Link.replace(it.text, normalize)) })
    val code = fixed.links.distinct().mapNotNull { link -> (linkCode[link] ?: Relocator.codeOf(lineText(link)))?.let { link to it } }
    return fixed.copy(linkCode = code.toMap())
}
