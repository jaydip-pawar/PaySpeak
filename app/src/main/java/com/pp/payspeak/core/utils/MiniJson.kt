package com.pp.payspeak.core.utils

/**
 * Zero-dependency RFC 8259 JSON parser & string escaper in pure Kotlin.
 * Works identically on Android devices and pure JVM unit tests (where Android's `org.json` is stubbed).
 */
object MiniJson {

    @Suppress("UNCHECKED_CAST")
    fun parseObject(input: String): Map<String, Any?>? = parse(input) as? Map<String, Any?>

    fun parse(input: String): Any? {
        val p = Parser(input)
        p.skipWs()
        if (p.eof()) return null
        val value = p.parseValue()
        p.skipWs()
        return if (p.eof()) value else null
    }

    fun escape(raw: String): String {
        val sb = StringBuilder(raw.length + 4)
        for (ch in raw) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append("\\u%04x".format(ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        return sb.toString()
    }

    private class Parser(private val s: String) {
        private var pos = 0
        private var depth = 0
        private val maxDepth = 32

        fun eof(): Boolean = pos >= s.length

        fun skipWs() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }

        fun parseValue(): Any? {
            skipWs()
            if (eof()) throw IllegalArgumentException("Unexpected EOF")
            return when (s[pos]) {
                '{' -> parseObj()
                '[' -> parseArr()
                '"' -> parseStr()
                't' -> expectLiteral("true", true)
                'f' -> expectLiteral("false", false)
                'n' -> expectLiteral("null", null)
                '-', in '0'..'9' -> parseNum()
                else -> throw IllegalArgumentException("Unexpected char '${s[pos]}' at $pos")
            }
        }

        private fun parseObj(): Map<String, Any?> {
            if (++depth > maxDepth) throw IllegalArgumentException("JSON nesting depth exceeded")
            try {
                pos++ // '{'
                val map = LinkedHashMap<String, Any?>()
                skipWs()
                if (!eof() && s[pos] == '}') {
                    pos++
                    return map
                }
                while (true) {
                    skipWs()
                    if (eof() || s[pos] != '"') throw IllegalArgumentException("Expected key at $pos")
                    val key = parseStr()
                    skipWs()
                    if (eof() || s[pos] != ':') throw IllegalArgumentException("Expected ':' at $pos")
                    pos++
                    val value = parseValue()
                    map[key] = value
                    skipWs()
                    if (eof()) throw IllegalArgumentException("Unterminated object")
                    when (s[pos]) {
                        ',' -> pos++
                        '}' -> {
                            pos++
                            return map
                        }
                        else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
                    }
                }
            } finally {
                depth--
            }
        }

        private fun parseArr(): List<Any?> {
            if (++depth > maxDepth) throw IllegalArgumentException("JSON nesting depth exceeded")
            try {
                pos++ // '['
                val list = ArrayList<Any?>()
                skipWs()
                if (!eof() && s[pos] == ']') {
                    pos++
                    return list
                }
                while (true) {
                    list.add(parseValue())
                    skipWs()
                    if (eof()) throw IllegalArgumentException("Unterminated array")
                    when (s[pos]) {
                        ',' -> pos++
                        ']' -> {
                            pos++
                            return list
                        }
                        else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
                    }
                }
            } finally {
                depth--
            }
        }

        private fun parseStr(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < s.length) {
                val c = s[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= s.length) throw IllegalArgumentException("Unterminated escape")
                        when (val e = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) throw IllegalArgumentException("Invalid unicode escape")
                                val hex = s.substring(pos, pos + 4)
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> sb.append(e)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun parseNum(): Number {
            val start = pos
            if (s[pos] == '-') pos++
            while (pos < s.length && s[pos] in '0'..'9') pos++
            var isFloat = false
            if (pos < s.length && s[pos] == '.') {
                isFloat = true
                pos++
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            val token = s.substring(start, pos)
            return if (isFloat) token.toDouble() else token.toLong()
        }

        private fun <T> expectLiteral(lit: String, value: T): T {
            if (!s.startsWith(lit, pos)) throw IllegalArgumentException("Expected $lit at $pos")
            pos += lit.length
            return value
        }
    }
}
