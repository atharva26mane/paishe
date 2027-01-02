package com.paishe.updater.logic

/**
 * A very small JSON reader in plain Kotlin.
 *
 * Why our own: Android's org.json is not on the JVM where the unit tests run, and latest.json is tiny (at most 64 KB),
 * so a simple reader that the tests fully cover is safer than pulling in a library.
 *
 * Objects become Map<String, Any?>, arrays List<Any?>, whole numbers Long, other numbers Double.
 * Anything broken throws [JsonError].
 */
class JsonError(message: String) : Exception(message)

object Json {
    private const val MAX_DEPTH = 20

    fun parse(text: String): Any? {
        val reader = Reader(text)
        val value = reader.value(0)
        reader.skipSpace()
        if (reader.at != text.length) throw JsonError("extra text after the end")
        return value
    }

    private class Reader(val s: String) {
        var at = 0

        fun skipSpace() {
            while (at < s.length && (s[at] == ' ' || s[at] == '\n' || s[at] == '\r' || s[at] == '\t')) at++
        }

        fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw JsonError("nested too deeply")
            skipSpace()
            if (at >= s.length) throw JsonError("the text stops too early")
            return when (s[at]) {
                '{' -> obj(depth)
                '[' -> list(depth)
                '"' -> text()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> number()
            }
        }

        private fun word(w: String, v: Any?): Any? {
            if (!s.startsWith(w, at)) throw JsonError("unknown word at $at")
            at += w.length
            return v
        }

        private fun obj(depth: Int): Map<String, Any?> {
            at++ // {
            val out = LinkedHashMap<String, Any?>()
            skipSpace()
            if (at < s.length && s[at] == '}') { at++; return out }
            while (true) {
                skipSpace()
                if (at >= s.length || s[at] != '"') throw JsonError("a name was expected at $at")
                val name = text()
                skipSpace()
                if (at >= s.length || s[at] != ':') throw JsonError("a colon was expected at $at")
                at++
                out[name] = value(depth + 1)
                skipSpace()
                if (at >= s.length) throw JsonError("the text stops too early")
                when (s[at++]) {
                    ',' -> continue
                    '}' -> return out
                    else -> throw JsonError("a comma was expected at ${at - 1}")
                }
            }
        }

        private fun list(depth: Int): List<Any?> {
            at++ // [
            val out = ArrayList<Any?>()
            skipSpace()
            if (at < s.length && s[at] == ']') { at++; return out }
            while (true) {
                out.add(value(depth + 1))
                skipSpace()
                if (at >= s.length) throw JsonError("the text stops too early")
                when (s[at++]) {
                    ',' -> continue
                    ']' -> return out
                    else -> throw JsonError("a comma was expected at ${at - 1}")
                }
            }
        }

        private fun text(): String {
            at++ // opening quote
            val out = StringBuilder()
            while (true) {
                if (at >= s.length) throw JsonError("the text stops too early")
                val c = s[at++]
                when {
                    c == '"' -> return out.toString()
                    c == '\\' -> {
                        if (at >= s.length) throw JsonError("the text stops too early")
                        when (val e = s[at++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (at + 4 > s.length) throw JsonError("short \\u escape")
                                val hex = s.substring(at, at + 4)
                                out.append(hex.toIntOrNull(16)?.toChar() ?: throw JsonError("bad \\u escape"))
                                at += 4
                            }
                            else -> throw JsonError("bad escape \\$e")
                        }
                    }
                    c < ' ' -> throw JsonError("control character in text")
                    else -> out.append(c)
                }
            }
        }

        private fun number(): Any {
            val start = at
            if (at < s.length && s[at] == '-') at++
            while (at < s.length && (s[at].isDigit() || s[at] == '.' || s[at] == 'e' || s[at] == 'E' || s[at] == '+' || s[at] == '-')) at++
            val t = s.substring(start, at)
            if (t.isEmpty() || t == "-") throw JsonError("unexpected character at $start")
            val isWhole = t.none { it == '.' || it == 'e' || it == 'E' }
            if (isWhole) return t.toLongOrNull() ?: throw JsonError("number too big: $t")
            return t.toDoubleOrNull() ?: throw JsonError("bad number: $t")
        }
    }
}
