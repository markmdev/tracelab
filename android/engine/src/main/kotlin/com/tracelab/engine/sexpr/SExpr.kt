package com.tracelab.engine.sexpr

sealed class SNode {
    abstract val start: Int
    abstract val end: Int
}

class SAtom(val text: String, val quoted: Boolean, override val start: Int, override val end: Int) : SNode() {
    val double: Double get() = text.toDouble()
    override fun toString() = if (quoted) "\"$text\"" else text
}

class SList(val children: List<SNode>, override val start: Int, override val end: Int) : SNode() {
    val head: String? get() = (children.firstOrNull() as? SAtom)?.text

    fun lists(name: String): List<SList> = children.filterIsInstance<SList>().filter { it.head == name }

    fun list(name: String): SList? = children.firstOrNull { it is SList && it.head == name } as SList?

    fun atom(index: Int): SAtom? = children.getOrNull(index) as? SAtom

    fun string(index: Int): String? = atom(index)?.text

    fun double(index: Int): Double? = atom(index)?.text?.toDoubleOrNull()

    fun value(name: String): String? = list(name)?.string(1)

    fun doubleValue(name: String): Double? = list(name)?.double(1)

    fun atoms(): List<String> = children.drop(1).filterIsInstance<SAtom>().map { it.text }

    override fun toString() = "(${head} …)"
}

class SDocument(val text: String, val root: SList) {
    fun source(node: SNode): String = text.substring(node.start, node.end)

    fun lineStart(node: SNode): Int {
        var i = node.start
        while (i > 0 && text[i - 1] != '\n') i--
        return i
    }

    companion object {
        fun parse(text: String): SDocument = SDocument(text, Parser(text).document())
    }
}

class SExprSyntaxError(message: String, val offset: Int) : IllegalArgumentException("$message at offset $offset")

private class Parser(private val s: String) {
    private var i = 0

    fun document(): SList {
        skipSpace()
        if (i >= s.length || s[i] != '(') throw SExprSyntaxError("expected '('", i)
        val root = list()
        skipSpace()
        if (i != s.length) throw SExprSyntaxError("trailing content", i)
        return root
    }

    private fun skipSpace() {
        while (i < s.length && s[i].isWhitespace()) i++
    }

    private fun list(): SList {
        val start = i
        i++
        val children = ArrayList<SNode>()
        while (true) {
            skipSpace()
            if (i >= s.length) throw SExprSyntaxError("unterminated list", start)
            when (s[i]) {
                ')' -> {
                    i++
                    return SList(children, start, i)
                }
                '(' -> children += list()
                '"' -> children += quoted()
                else -> children += bare()
            }
        }
    }

    private fun quoted(): SAtom {
        val start = i
        i++
        val sb = StringBuilder()
        while (true) {
            if (i >= s.length) throw SExprSyntaxError("unterminated string", start)
            val c = s[i]
            when (c) {
                '\\' -> {
                    if (i + 1 >= s.length) throw SExprSyntaxError("dangling escape", i)
                    sb.append(s[i + 1])
                    i += 2
                }
                '"' -> {
                    i++
                    return SAtom(sb.toString(), true, start, i)
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
    }

    private fun bare(): SAtom {
        val start = i
        while (i < s.length && !s[i].isWhitespace() && s[i] != '(' && s[i] != ')' && s[i] != '"') i++
        return SAtom(s.substring(start, i), false, start, i)
    }
}
