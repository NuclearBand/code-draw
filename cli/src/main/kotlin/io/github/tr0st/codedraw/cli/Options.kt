package io.github.tr0st.codedraw.cli

/** An error in the user input: only the message is shown. */
class UsageError(message: String) : Exception(message)

/** Command line split into values and `--name value` options. Every option must be read, unknown ones are errors. */
class Options(args: List<String>) {
    val values = ArrayList<String>()
    private val options = LinkedHashMap<String, String>()

    init {
        var i = 0
        while (i < args.size) {
            val arg = args[i++]
            if (!arg.startsWith("--")) {
                values.add(arg)
                continue
            }
            val name = arg.substringBefore('=').removePrefix("--")
            val value = when {
                name in FLAGS -> "true"
                '=' in arg -> arg.substringAfter('=')
                i < args.size -> args[i++]
                else -> throw UsageError("--$name needs a value")
            }
            if (options.put(name, value) != null) throw UsageError("--$name is given twice")
        }
    }

    fun take(name: String): String? = options.remove(name)
    fun flag(name: String) = take(name) != null
    fun number(name: String): Double? = take(name)?.let { it.toDoubleOrNull() ?: throw UsageError("--$name must be a number, not '$it'") }
    fun int(name: String): Int? = take(name)?.let { it.toIntOrNull() ?: throw UsageError("--$name must be a whole number, not '$it'") }

    /** Two numbers: `3,1.5`. */
    fun pair(name: String): Pair<Double, Double>? = take(name)?.let { parsePair(it, "--$name") }

    fun finish(command: String) {
        if (options.isNotEmpty()) throw UsageError("unknown option for $command: ${options.keys.joinToString { "--$it" }}")
    }

    companion object {
        private val FLAGS = setOf("json", "all", "round", "sharp", "front", "back", "unbind")

        fun parsePair(text: String, name: String): Pair<Double, Double> {
            val numbers = text.split(',').map { it.trim().toDoubleOrNull() }
            if (numbers.size != 2 || null in numbers) throw UsageError("$name must be two numbers like 3,1.5, not '$text'")
            return numbers[0]!! to numbers[1]!!
        }

        /** Splits a line of a batch the way a shell does, with quotes and backslashes. */
        fun split(line: String): List<String> {
            val result = ArrayList<String>()
            val word = StringBuilder()
            var quote: Char? = null
            var isWord = false
            var i = 0
            while (i < line.length) {
                val c = line[i++]
                when {
                    c == '\\' && quote != '\'' && i < line.length -> {
                        val next = line[i++]
                        if (quote == '"' && next !in "\"\\") word.append('\\')
                        word.append(next)
                        isWord = true
                    }
                    quote != null -> if (c == quote) quote = null else word.append(c)
                    c == '"' || c == '\'' -> {
                        quote = c
                        isWord = true
                    }
                    c.isWhitespace() -> {
                        if (isWord) result.add(word.toString())
                        word.clear()
                        isWord = false
                    }
                    else -> {
                        word.append(c)
                        isWord = true
                    }
                }
            }
            if (quote != null) throw UsageError("quote is not closed: $line")
            if (isWord) result.add(word.toString())
            return result
        }
    }
}
