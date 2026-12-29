package com.homeintelligence.live

/** JSON mínimo (sin dependencias) para escribir y leer los archivos del proyecto. */
object Json {
    fun write(v: Any?): String = StringBuilder().also { w(it, v) }.toString()

    private fun w(sb: StringBuilder, v: Any?) {
        when (v) {
            null -> sb.append("null")
            is String -> { sb.append('"'); for (c in v) when (c) { '"' -> sb.append("\\\""); '\\' -> sb.append("\\\\"); '\n' -> sb.append("\\n"); '\r' -> sb.append("\\r"); '\t' -> sb.append("\\t"); else -> if (c < ' ') sb.append("\\u%04x".format(c.code)) else sb.append(c) }; sb.append('"') }
            is Float -> sb.append(if (v.isFinite()) "%.4f".format(java.util.Locale.ROOT, v).trimEnd('0').trimEnd('.').ifEmpty { "0" } else "null")
            is Double -> sb.append(if (v.isFinite()) "%.6f".format(java.util.Locale.ROOT, v).trimEnd('0').trimEnd('.').ifEmpty { "0" } else "null")
            is Number, is Boolean -> sb.append(v.toString())
            is Map<*, *> -> { sb.append('{'); var f = true; for ((k, x) in v) { if (!f) sb.append(','); f = false; w(sb, k.toString()); sb.append(':'); w(sb, x) }; sb.append('}') }
            is Iterable<*> -> { sb.append('['); var f = true; for (x in v) { if (!f) sb.append(','); f = false; w(sb, x) }; sb.append(']') }
            is FloatArray -> w(sb, v.toList())
            is IntArray -> w(sb, v.toList())
            is Array<*> -> w(sb, v.toList())
            else -> w(sb, v.toString())
        }
    }

    fun parse(s: String): Any? = P(s).let { p -> p.ws(); p.value() }

    private class P(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun value(): Any? {
            ws()
            return when (s[i]) {
                '{' -> { i++; val m = LinkedHashMap<String, Any?>(); ws(); if (s[i] == '}') { i++; return m }
                    while (true) { ws(); val k = str(); ws(); i++; m[k] = value(); ws(); if (s[i++] == '}') break }; m }
                '[' -> { i++; val l = ArrayList<Any?>(); ws(); if (s[i] == ']') { i++; return l }
                    while (true) { l += value(); ws(); if (s[i++] == ']') break }; l }
                '"' -> str()
                't' -> { i += 4; true }
                'f' -> { i += 5; false }
                'n' -> { i += 4; null }
                else -> { val st = i; while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++; s.substring(st, i).toDouble() }
            }
        }
        fun str(): String {
            val sb = StringBuilder(); i++
            while (s[i] != '"') {
                if (s[i] == '\\') { i++; when (s[i]) { 'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r'); 'u' -> { sb.append(s.substring(i + 1, i + 5).toInt(16).toChar()); i += 4 }; else -> sb.append(s[i]) } }
                else sb.append(s[i])
                i++
            }
            i++; return sb.toString()
        }
    }
}
