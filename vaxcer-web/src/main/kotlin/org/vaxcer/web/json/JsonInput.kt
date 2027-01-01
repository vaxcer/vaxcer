package org.vaxcer.web.json

/**
 * A cursor over one JSON value in UTF-8. Each function checks the syntax of the bytes that it reads.
 *
 * The cursor also tracks whether a value must come next. A serializer that skips a value or reads two values
 * therefore cannot hide invalid syntax.
 */
internal class JsonInput(private val bytes: ByteArray) {
    private enum class State { VALUE_EXPECTED, VALUE_READ, FAILED }

    private var index = 0
    private var state = State.VALUE_EXPECTED

    val hasFailed: Boolean get() = state == State.FAILED

    /** Returns true if the bytes are exactly one valid value and nothing failed. */
    fun isComplete(): Boolean = peek() == END && index == bytes.size && state == State.VALUE_READ

    fun fail() {
        state = State.FAILED
    }

    fun giveUp(): Nothing {
        fail()
        throw GaveUp
    }

    /** Reads the bracket that starts an array or object. */
    fun open(bracket: Char) {
        if (startValue() != bracket.code) giveUp()
        index++
    }

    /** Reads a separator or a closing bracket. */
    fun expect(char: Char) {
        if (state != State.VALUE_READ || peek() != char.code) giveUp()
        index++
    }

    /** Reads the comma before the next element. Returns false at the [close] bracket. */
    fun hasNext(close: Char, isFirst: Boolean): Boolean {
        if (peek() == close.code) return false
        if (!isFirst) expect(',')
        return true
    }

    fun expectValue() {
        state = State.VALUE_EXPECTED
    }

    fun isAtString(): Boolean = peek() == QUOTE

    /** Reads the key if it is exactly [name] and contains no escape sequences. */
    fun skipKey(name: String): Boolean {
        if (!isAtString()) giveUp()
        val start = index + 1
        val end = start + name.length
        if (end >= bytes.size || bytes[end].toInt() != QUOTE) return false
        for (i in name.indices) {
            val char = bytes[start + i].toInt()
            if (char != name[i].code || char < ' '.code || char == QUOTE || char == BACKSLASH) return false
        }
        index = end + 1
        return true
    }

    fun key(): String = text()

    /** Checks a value that the type does not use. */
    fun skipValue(depth: Int, maxDepth: Int) {
        when (peek()) {
            QUOTE -> text()
            '{'.code -> skipElements('}', depth, maxDepth)
            '['.code -> skipElements(']', depth, maxDepth)
            't'.code -> literal("true")
            'f'.code -> literal("false")
            'n'.code -> literal("null")
            else -> numberText()
        }
    }

    private fun skipElements(close: Char, depth: Int, maxDepth: Int) {
        if (depth >= maxDepth) giveUp()
        index++
        var isFirst = true
        while (hasNext(close, isFirst)) {
            isFirst = false
            if (close == '}') {
                text()
                expect(':')
            }
            skipValue(depth + 1, maxDepth)
        }
        expect(close)
    }

    /** Reads `null`. Returns false at any other value. */
    fun skipNull(): Boolean {
        if (state != State.VALUE_EXPECTED) giveUp()
        if (peek() != 'n'.code) return false
        literal("null")
        state = State.VALUE_READ
        return true
    }

    fun string(): String {
        startValue()
        return text()
    }

    fun boolean(): Boolean = scalar {
        val isTrue = current() == 't'.code
        literal(if (isTrue) "true" else "false")
        isTrue
    }

    /** Reads an integer from -[max] - 1 to [max]. Gives up on a fraction or an exponent. */
    fun integer(max: Long): Long = scalar {
        val isNegative = current() == '-'.code
        if (isNegative) index++
        val start = index
        // Accumulate a negative value because Long.MIN_VALUE has no positive counterpart.
        var value = 0L
        while (isAtDigit()) {
            if (value < Long.MIN_VALUE / 10) giveUp()
            value = value * 10 - (current() - '0'.code)
            if (value > 0) giveUp()
            index++
        }
        if (index == start || index > start + 1 && bytes[start].toInt() == '0'.code) giveUp()
        if (value < if (isNegative) -max - 1 else -max) giveUp()
        if (isNegative) value else -value
    }

    /** Reads a number and returns its text. */
    fun number(): String = scalar { numberText() }

    /** Also accepts the value in quotes, as the JSON decoder does. Map keys always have quotes. */
    private inline fun <T> scalar(read: () -> T): T {
        if (startValue() != QUOTE) return read()
        index++
        val value = read()
        if (current() != QUOTE) giveUp()
        index++
        return value
    }

    private fun startValue(): Int {
        if (state != State.VALUE_EXPECTED) giveUp()
        state = State.VALUE_READ
        return peek()
    }

    private fun numberText(): String {
        val start = index
        if (current() == '-'.code) index++
        if (current() == '0'.code) index++ else digits()
        if (current() == '.'.code) {
            index++
            digits()
        }
        if (current() == 'e'.code || current() == 'E'.code) {
            index++
            if (current() == '+'.code || current() == '-'.code) index++
            digits()
        }
        return String(bytes, start, index - start, Charsets.ISO_8859_1)
    }

    private fun digits() {
        if (!isAtDigit()) giveUp()
        while (isAtDigit()) index++
    }

    private fun literal(text: String) {
        for (char in text) {
            if (current() != char.code) giveUp()
            index++
        }
    }

    private fun text(): String {
        if (!isAtString()) giveUp()
        index++
        val start = segment()
        if (current() == QUOTE) {
            index++
            return start
        }
        val text = StringBuilder(start)
        while (current() == BACKSLASH) {
            index++
            text.append(escape()).append(segment())
        }
        index++
        return text.toString()
    }

    /** Reads the characters before the next quotation mark or backslash. */
    private fun segment(): String {
        val start = index
        var end = start
        var bits = 0
        while (end < bytes.size) {
            val char = bytes[end].toInt()
            if (char == QUOTE || char == BACKSLASH) {
                index = end
                // No negative byte means ASCII.
                if (bits >= 0) return String(bytes, start, end - start, Charsets.ISO_8859_1)
                // The replacement character can come from malformed UTF-8.
                return String(bytes, start, end - start, Charsets.UTF_8).also { if ('\uFFFD' in it) giveUp() }
            }
            if (char in 0..<' '.code) giveUp()
            bits = bits or char
            end++
        }
        giveUp()
    }

    private fun escape(): Char {
        val char = current()
        index++
        return when (char) {
            QUOTE, BACKSLASH, '/'.code -> char.toChar()
            'b'.code -> '\b'
            'f'.code -> '\u000C'
            'n'.code -> '\n'
            'r'.code -> '\r'
            't'.code -> '\t'
            'u'.code -> {
                var code = 0
                repeat(4) {
                    val digit = Character.digit(current(), 16)
                    if (digit < 0) giveUp()
                    code = code * 16 + digit
                    index++
                }
                code.toChar()
            }
            else -> giveUp()
        }
    }

    /** Skips whitespace and returns the next byte. */
    private fun peek(): Int {
        while (true) {
            val char = current()
            if (char > ' '.code || char != ' '.code && char != '\n'.code && char != '\r'.code && char != '\t'.code) return char
            index++
        }
    }

    private fun current(): Int = if (index < bytes.size) bytes[index].toInt() else END

    private fun isAtDigit(): Boolean = current() in '0'.code..'9'.code

    /** Has no stack trace because the codec always catches it. */
    private object GaveUp : RuntimeException(null, null, false, false) {
        private fun readResolve(): Any = GaveUp
    }

    private companion object {
        const val QUOTE = '"'.code
        const val BACKSLASH = '\\'.code

        /** No token starts with this byte, so a check at the end of the input fails like any other check. */
        const val END = 0
    }
}
