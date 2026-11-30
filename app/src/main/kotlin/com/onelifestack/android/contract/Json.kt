package com.onelifestack.android.contract

/**
 * The JSON the contract seals: ECMAScript `JSON.stringify` output, byte for byte (contract/README.md, "JSON rules").
 * Objects keep insertion order; numbers are integers only. Pure Kotlin so it runs the same in JVM tests and on device.
 */
sealed interface JsonValue

data object JsonNull : JsonValue
data class JsonBool(val value: Boolean) : JsonValue
data class JsonNumber(val value: Long) : JsonValue
data class JsonString(val value: String) : JsonValue
data class JsonArray(val items: List<JsonValue>) : JsonValue
data class JsonObject(val fields: LinkedHashMap<String, JsonValue>) : JsonValue {
    operator fun get(key: String): JsonValue? = fields[key]

    companion object {
        fun of(vararg pairs: Pair<String, JsonValue>) = JsonObject(linkedMapOf(*pairs))
    }
}

class JsonException(message: String) : Exception(message)

object Json {
    /** Deepest array/object nesting [parse] accepts; deeper input is a [JsonException], never a stack overflow. */
    const val MAX_DEPTH = 64

    fun stringify(v: JsonValue): String = StringBuilder().also { write(it, v) }.toString()

    /** Parses JSON text. Floats, exponents and integers outside Long are rejected: the contract has none. */
    fun parse(text: String): JsonValue {
        val p = Parser(text)
        p.ws()
        val v = p.value()
        p.ws()
        if (p.i != text.length) throw JsonException("trailing text at ${p.i}")
        return v
    }

    private fun write(sb: StringBuilder, v: JsonValue) {
        when (v) {
            JsonNull -> sb.append("null")
            is JsonBool -> sb.append(v.value)
            is JsonNumber -> sb.append(v.value)
            is JsonString -> writeString(sb, v.value)
            is JsonArray -> {
                sb.append('[')
                v.items.forEachIndexed { i, item -> if (i > 0) sb.append(','); write(sb, item) }
                sb.append(']')
            }
            is JsonObject -> {
                sb.append('{')
                var first = true
                for ((k, item) in v.fields) {
                    if (!first) sb.append(',')
                    first = false
                    writeString(sb, k)
                    sb.append(':')
                    write(sb, item)
                }
                sb.append('}')
            }
        }
    }

    private fun writeString(sb: StringBuilder, s: String) {
        sb.append('"')
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\b' -> sb.append("\\b")
                c == '\u000c' -> sb.append("\\f")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' -> sb.append(escape(c))
                c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate() -> {
                    sb.append(c).append(s[i + 1])
                    i++
                }
                c.isSurrogate() -> sb.append(escape(c)) // a lone surrogate, as JSON.stringify writes it
                else -> sb.append(c)
            }
            i++
        }
        sb.append('"')
    }

    private fun escape(c: Char) = "\\u" + c.code.toString(16).padStart(4, '0')

    private class Parser(val s: String) {
        var i = 0
        private var depth = 0

        private fun enter() {
            if (++depth > MAX_DEPTH) fail("nested too deep")
        }

        fun ws() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n' || s[i] == '\r')) i++
        }

        fun fail(what: String): Nothing = throw JsonException("$what at $i")

        fun value(): JsonValue {
            if (i >= s.length) fail("unexpected end")
            return when (val c = s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> JsonString(str())
                't' -> literal("true", JsonBool(true))
                'f' -> literal("false", JsonBool(false))
                'n' -> literal("null", JsonNull)
                else -> if (c == '-' || c in '0'..'9') num() else fail("unexpected '$c'")
            }
        }

        fun literal(word: String, v: JsonValue): JsonValue {
            if (!s.startsWith(word, i)) fail("bad literal")
            i += word.length
            return v
        }

        fun obj(): JsonObject {
            enter()
            i++
            val fields = LinkedHashMap<String, JsonValue>()
            ws()
            if (i < s.length && s[i] == '}') { i++; depth--; return JsonObject(fields) }
            while (true) {
                ws()
                if (i >= s.length || s[i] != '"') fail("expected key")
                val k = str()
                ws()
                if (i >= s.length || s[i] != ':') fail("expected ':'")
                i++
                ws()
                fields[k] = value() // a repeated key keeps its first position and takes the last value, as in JS
                ws()
                if (i >= s.length) fail("unexpected end")
                when (s[i++]) {
                    ',' -> continue
                    '}' -> { depth--; return JsonObject(fields) }
                    else -> { i--; fail("expected ',' or '}'") }
                }
            }
        }

        fun arr(): JsonArray {
            enter()
            i++
            val items = ArrayList<JsonValue>()
            ws()
            if (i < s.length && s[i] == ']') { i++; depth--; return JsonArray(items) }
            while (true) {
                ws()
                items.add(value())
                ws()
                if (i >= s.length) fail("unexpected end")
                when (s[i++]) {
                    ',' -> continue
                    ']' -> { depth--; return JsonArray(items) }
                    else -> { i--; fail("expected ',' or ']'") }
                }
            }
        }

        fun num(): JsonNumber {
            val start = i
            if (s[i] == '-') i++
            if (i >= s.length || s[i] !in '0'..'9') fail("bad number")
            if (s[i] == '0') i++ else while (i < s.length && s[i] in '0'..'9') i++
            if (i < s.length && (s[i] == '.' || s[i] == 'e' || s[i] == 'E')) fail("non-integer number")
            return JsonNumber(s.substring(start, i).toLongOrNull() ?: fail("number out of range"))
        }

        fun str(): String {
            i++
            val sb = StringBuilder()
            while (true) {
                if (i >= s.length) fail("unterminated string")
                val c = s[i++]
                when {
                    c == '"' -> return sb.toString()
                    c < ' ' -> fail("control character in string")
                    c == '\\' -> {
                        if (i >= s.length) fail("unterminated escape")
                        when (val e = s[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000c')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) fail("short \\u escape")
                                val hex = s.substring(i, i + 4)
                                // ASCII hex only: toInt(16) alone would also take fullwidth or Arabic-Indic digits.
                                if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) fail("bad \\u escape")
                                sb.append(hex.toInt(16).toChar())
                                i += 4
                            }
                            else -> fail("bad escape '\\$e'")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }
    }
}
