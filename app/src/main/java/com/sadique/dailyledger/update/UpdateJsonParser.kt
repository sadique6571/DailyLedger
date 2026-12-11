package com.sadique.dailyledger.update

/**
 * A small, strict JSON reader for the GitHub release response.
 *
 * The rest of the app uses Android's org.json, but that is a stub in JVM
 * unit tests, which would leave the update parsing rules untestable without
 * a device or a new dependency. Input size is capped by the caller and
 * nesting is capped here, so a hostile or broken response cannot exhaust
 * the stack. Objects become maps, arrays lists, whole numbers [Long],
 * fractional numbers [Double].
 */
internal class UpdateJsonParser(private val input: String) {
    private var index = 0

    fun parse(): Any? {
        val value = readValue(depth = 0)
        skipWhitespace()
        require(index == input.length) { "Trailing characters after JSON value." }
        return value
    }

    private fun readValue(depth: Int): Any? {
        require(depth <= MAX_DEPTH) { "JSON is nested too deeply." }
        skipWhitespace()
        return when (val c = peek()) {
            '{' -> readObject(depth)
            '[' -> readArray(depth)
            '"' -> readString()
            't' -> readLiteral("true", true)
            'f' -> readLiteral("false", false)
            'n' -> readLiteral("null", null)
            '-', in '0'..'9' -> readNumber()
            else -> throw IllegalArgumentException("Unexpected character '$c' in JSON.")
        }
    }

    private fun readObject(depth: Int): Map<String, Any?> {
        expect('{')
        val result = LinkedHashMap<String, Any?>()
        skipWhitespace()
        if (consume('}')) return result
        while (true) {
            skipWhitespace()
            val key = readString()
            skipWhitespace()
            expect(':')
            // A duplicated key in a release response is ambiguous; refuse it
            // instead of letting one value silently replace another.
            require(key !in result) { "Duplicate JSON key '$key'." }
            result[key] = readValue(depth + 1)
            skipWhitespace()
            if (consume('}')) return result
            expect(',')
        }
    }

    private fun readArray(depth: Int): List<Any?> {
        expect('[')
        val result = mutableListOf<Any?>()
        skipWhitespace()
        if (consume(']')) return result
        while (true) {
            result += readValue(depth + 1)
            skipWhitespace()
            if (consume(']')) return result
            expect(',')
        }
    }

    private fun readString(): String {
        expect('"')
        val out = StringBuilder()
        while (true) {
            require(index < input.length) { "Unterminated JSON string." }
            when (val c = input[index++]) {
                '"' -> return out.toString()
                '\\' -> out.append(readEscape())
                else -> {
                    require(c >= ' ') { "Control character in JSON string." }
                    out.append(c)
                }
            }
        }
    }

    private fun readEscape(): Char {
        require(index < input.length) { "Unterminated JSON escape." }
        return when (val c = input[index++]) {
            '"' -> '"'
            '\\' -> '\\'
            '/' -> '/'
            'b' -> '\b'
            'f' -> '\u000C'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> {
                require(index + 4 <= input.length) { "Truncated unicode escape." }
                val hex = input.substring(index, index + 4)
                index += 4
                // Surrogate halves are appended as-is; a valid pair in the
                // input becomes the same pair in the resulting string.
                hex.toIntOrNull(16)?.toChar()
                    ?: throw IllegalArgumentException("Invalid unicode escape '$hex'.")
            }
            else -> throw IllegalArgumentException("Invalid JSON escape '\\$c'.")
        }
    }

    private fun readNumber(): Number {
        val start = index
        if (peek() == '-') index++
        require(index < input.length && input[index].isDigit()) { "Invalid JSON number." }
        if (input[index] == '0') {
            index++
        } else {
            while (index < input.length && input[index].isDigit()) index++
        }
        var fractional = false
        if (index < input.length && input[index] == '.') {
            fractional = true
            index++
            require(index < input.length && input[index].isDigit()) { "Invalid JSON fraction." }
            while (index < input.length && input[index].isDigit()) index++
        }
        if (index < input.length && (input[index] == 'e' || input[index] == 'E')) {
            fractional = true
            index++
            if (index < input.length && (input[index] == '+' || input[index] == '-')) index++
            require(index < input.length && input[index].isDigit()) { "Invalid JSON exponent." }
            while (index < input.length && input[index].isDigit()) index++
        }
        val text = input.substring(start, index)
        return if (fractional) {
            text.toDoubleOrNull() ?: throw IllegalArgumentException("Invalid JSON number '$text'.")
        } else {
            text.toLongOrNull() ?: throw IllegalArgumentException("JSON number out of range '$text'.")
        }
    }

    private fun readLiteral(literal: String, value: Any?): Any? {
        require(input.startsWith(literal, index)) { "Invalid JSON literal." }
        index += literal.length
        return value
    }

    private fun peek(): Char {
        require(index < input.length) { "Unexpected end of JSON." }
        return input[index]
    }

    private fun consume(c: Char): Boolean {
        if (index < input.length && input[index] == c) {
            index++
            return true
        }
        return false
    }

    private fun expect(c: Char) {
        require(consume(c)) { "Expected '$c' in JSON." }
    }

    private fun skipWhitespace() {
        while (index < input.length && input[index] in " \t\n\r") index++
    }

    private companion object {
        const val MAX_DEPTH = 32
    }
}
