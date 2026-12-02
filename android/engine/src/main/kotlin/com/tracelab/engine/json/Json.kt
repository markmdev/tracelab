package com.tracelab.engine.json

import java.util.Locale

object Json {
    fun parse(text: String): Any? = Reader(text).run {
        val v = value()
        skip()
        if (i != text.length) throw IllegalArgumentException("trailing JSON at $i")
        v
    }

    @Suppress("UNCHECKED_CAST")
    fun obj(text: String): Map<String, Any?> = parse(text) as Map<String, Any?>

    fun write(v: Any?, indent: String? = null): String = StringBuilder().also { write(it, v, indent, "") }.toString()

    private fun write(sb: StringBuilder, v: Any?, indent: String?, pad: String) {
        val nl = if (indent != null) "\n" else ""
        val inner = if (indent != null) pad + indent else ""
        when (v) {
            null -> sb.append("null")
            is String -> quote(sb, v)
            is Boolean -> sb.append(v)
            is Int, is Long -> sb.append(v)
            is Number -> {
                val d = v.toDouble()
                require(d.isFinite()) { "non-finite number in JSON" }
                sb.append(if (d == Math.rint(d) && kotlin.math.abs(d) < 1e15) d.toLong().toString() else String.format(Locale.US, "%.6g", d).let(::trimNumber))
            }
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, value) in v) {
                    if (!first) sb.append(',')
                    first = false
                    sb.append(nl).append(inner)
                    quote(sb, k.toString())
                    sb.append(if (indent != null) ": " else ":")
                    write(sb, value, indent, inner)
                }
                if (!first) sb.append(nl).append(pad)
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (item in v) {
                    if (!first) sb.append(',')
                    first = false
                    sb.append(nl).append(inner)
                    write(sb, item, indent, inner)
                }
                if (!first) sb.append(nl).append(pad)
                sb.append(']')
            }
            else -> throw IllegalArgumentException("cannot write ${v::class.java.simpleName} as JSON")
        }
    }

    private fun trimNumber(s: String): String {
        if (s.contains('e') || s.contains('E')) return s.replace("e+", "e")
        return if (s.contains('.')) s.trimEnd('0').trimEnd('.') else s
    }

    private fun quote(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append(String.format(Locale.US, "\\u%04x", c.code)) else sb.append(c)
            }
        }
        sb.append('"')
    }

    private class Reader(val s: String) {
        var i = 0

        fun skip() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun value(): Any? {
            skip()
            if (i >= s.length) throw IllegalArgumentException("unexpected end of JSON")
            return when (val c = s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c.isDigit()) num() else throw IllegalArgumentException("bad JSON at $i")
            }
        }

        private fun literal(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) throw IllegalArgumentException("bad literal at $i")
            i += word.length
            return v
        }

        private fun num(): Number {
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
            val t = s.substring(start, i)
            return if (t.any { it in ".eE" }) t.toDouble() else t.toLongOrNull() ?: t.toDouble()
        }

        private fun str(): String {
            i++
            val sb = StringBuilder()
            while (true) {
                if (i >= s.length) throw IllegalArgumentException("unterminated JSON string")
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        when (val e = s[i++]) {
                            'n' -> sb.append('\n')
                            't' -> sb.append('\t')
                            'r' -> sb.append('\r')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000c')
                            'u' -> {
                                sb.append(s.substring(i, i + 4).toInt(16).toChar())
                                i += 4
                            }
                            else -> sb.append(e)
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        private fun obj(): Map<String, Any?> {
            i++
            val m = LinkedHashMap<String, Any?>()
            skip()
            if (s[i] == '}') {
                i++
                return m
            }
            while (true) {
                skip()
                val k = str()
                skip()
                if (s[i++] != ':') throw IllegalArgumentException("expected ':' at ${i - 1}")
                m[k] = value()
                skip()
                when (s[i++]) {
                    ',' -> continue
                    '}' -> return m
                    else -> throw IllegalArgumentException("expected ',' or '}' at ${i - 1}")
                }
            }
        }

        private fun arr(): List<Any?> {
            i++
            val l = ArrayList<Any?>()
            skip()
            if (s[i] == ']') {
                i++
                return l
            }
            while (true) {
                l += value()
                skip()
                when (s[i++]) {
                    ',' -> continue
                    ']' -> return l
                    else -> throw IllegalArgumentException("expected ',' or ']' at ${i - 1}")
                }
            }
        }
    }
}
