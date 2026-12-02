package com.tracelab.engine.sexpr

data class TextEdit(val start: Int, val end: Int, val replacement: String, val reason: String)

class TextPatch(private val doc: SDocument) {
    private val edits = ArrayList<TextEdit>()

    val all: List<TextEdit> get() = edits.sortedBy { it.start }

    fun replace(node: SNode, replacement: String, reason: String) {
        add(TextEdit(node.start, node.end, replacement, reason))
    }

    fun removeLine(node: SList, reason: String) {
        val lineStart = doc.lineStart(node)
        val onlyNodeOnLine = doc.text.substring(lineStart, node.start).isBlank()
        var end = node.end
        if (onlyNodeOnLine && end < doc.text.length && doc.text[end] == '\n') end++
        add(TextEdit(if (onlyNodeOnLine) lineStart else node.start, end, "", reason))
    }

    fun insertAfterLine(node: SList, text: String, reason: String) {
        var at = node.end
        if (at < doc.text.length && doc.text[at] == '\n') at++
        add(TextEdit(at, at, text, reason))
    }

    private fun add(edit: TextEdit) {
        val clash = edits.firstOrNull { it.start < edit.end && edit.start < it.end }
        require(clash == null) { "overlapping edit: ${edit.reason} vs ${clash?.reason}" }
        edits += edit
    }

    fun apply(): String {
        val sorted = edits.sortedWith(compareBy<TextEdit> { it.start }.thenBy { it.end })
        val out = StringBuilder(doc.text.length + 4096)
        var cursor = 0
        for (e in sorted) {
            out.append(doc.text, cursor, e.start)
            out.append(e.replacement)
            cursor = e.end
        }
        out.append(doc.text, cursor, doc.text.length)
        return out.toString()
    }
}
