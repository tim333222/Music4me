package app.mymusic.core.json

/**
 * A small, strict JSON reader for the core module (which has no Android or library dependencies).
 * Objects become [Map], arrays [List], numbers [Double] or [Long], plus String, Boolean and null.
 * The helpers below read fields the forgiving way (missing or wrong type → empty/null), like org.json's opt….
 */
object Json {
    class Error(msg: String) : IllegalArgumentException(msg)

    fun parse(text: String): Any? {
        val p = Parser(text)
        p.ws()
        val v = p.value()
        p.ws()
        if (p.i != text.length) throw Error("Zeichen nach dem Ende bei ${p.i}")
        return v
    }

    fun obj(text: String?): Map<String, Any?>? = text?.let { runCatching { parse(it) }.getOrNull() } as? Map<String, Any?>

    private class Parser(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun value(): Any? {
            if (i >= s.length) throw Error("Unerwartetes Ende")
            return when (val c = s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> if (c == '-' || c.isDigit()) num() else throw Error("Unerwartetes Zeichen '$c' bei $i")
            }
        }
        fun word(w: String, v: Any?): Any? { if (!s.startsWith(w, i)) throw Error("Erwartet $w bei $i"); i += w.length; return v }
        fun obj(): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>()
            i++; ws()
            if (s.getOrNull(i) == '}') { i++; return m }
            while (true) {
                ws(); if (s.getOrNull(i) != '"') throw Error("Schlüssel erwartet bei $i")
                val k = str(); ws()
                if (s.getOrNull(i) != ':') throw Error(": erwartet bei $i")
                i++; ws()
                m[k] = value(); ws()
                when (s.getOrNull(i)) { ',' -> i++; '}' -> { i++; return m }; else -> throw Error(", oder } erwartet bei $i") }
            }
        }
        fun arr(): List<Any?> {
            val l = ArrayList<Any?>()
            i++; ws()
            if (s.getOrNull(i) == ']') { i++; return l }
            while (true) {
                ws(); l += value(); ws()
                when (s.getOrNull(i)) { ',' -> i++; ']' -> { i++; return l }; else -> throw Error(", oder ] erwartet bei $i") }
            }
        }
        fun str(): String {
            val b = StringBuilder()
            i++
            while (true) {
                if (i >= s.length) throw Error("Text ohne Ende")
                val c = s[i++]
                when (c) {
                    '"' -> return b.toString()
                    '\\' -> {
                        when (val e = s.getOrNull(i++)) {
                            '"' -> b.append('"'); '\\' -> b.append('\\'); '/' -> b.append('/')
                            'b' -> b.append('\b'); 'f' -> b.append('\u000C'); 'n' -> b.append('\n'); 'r' -> b.append('\r'); 't' -> b.append('\t')
                            'u' -> { if (i + 4 > s.length) throw Error("\\u ohne Zahl"); b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                            else -> throw Error("Unbekanntes Escape \\$e")
                        }
                    }
                    else -> b.append(c)
                }
            }
        }
        fun num(): Any {
            val start = i
            if (s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
            val t = s.substring(start, i)
            return if (t.any { it in ".eE" }) t.toDouble() else t.toLongOrNull() ?: t.toDouble()
        }
    }
}

// ---- forgiving field access (like org.json's opt…)
@Suppress("UNCHECKED_CAST")
fun Map<String, Any?>.obj(k: String): Map<String, Any?>? = this[k] as? Map<String, Any?>
@Suppress("UNCHECKED_CAST")
fun Map<String, Any?>.arr(k: String): List<Map<String, Any?>> = (this[k] as? List<Any?>)?.mapNotNull { it as? Map<String, Any?> }.orEmpty()
fun Map<String, Any?>.str(k: String): String = when (val v = this[k]) { null -> ""; is String -> v; is Double -> if (v % 1.0 == 0.0) v.toLong().toString() else v.toString(); else -> v.toString() }
fun Map<String, Any?>.long(k: String): Long = when (val v = this[k]) { is Long -> v; is Double -> v.toLong(); is String -> v.toLongOrNull() ?: 0L; else -> 0L }
fun Map<String, Any?>.int(k: String): Int = long(k).toInt()
fun Map<String, Any?>.bool(k: String): Boolean = this[k] == true
