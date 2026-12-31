package io.github.playertwo1.bookconverter.core.provider

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType
import okhttp3.RequestBody
import okio.BufferedSink
import okio.BufferedSource
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.Reader

/**
 * Lightweight streaming JSON writer over OkHttp's [BufferedSink].
 * Writes RFC 8259-escaped strings directly into the sink without allocating intermediate full-payload
 * Strings, ByteArrays, or JsonObject trees.
 */
internal class JsonSinkWriter(private val sink: BufferedSink) {

    fun writeRaw(text: String) {
        sink.writeUtf8(text)
    }

    fun writeByte(b: Int) {
        sink.writeByte(b)
    }

    fun writeLong(value: Long) {
        sink.writeUtf8(value.toString())
    }

    fun writeDouble(value: Double) {
        require(value.isFinite()) { "JSON does not support non-finite double: $value" }
        sink.writeUtf8(value.toString())
    }

    fun writeString(value: String) {
        sink.writeByte('"'.code)
        var start = 0
        val len = value.length
        for (i in 0 until len) {
            val ch = value[i]
            val escape = when (ch) {
                '"' -> "\\\""
                '\\' -> "\\\\"
                '\b' -> "\\b"
                '\u000C' -> "\\f"
                '\n' -> "\\n"
                '\r' -> "\\r"
                '\t' -> "\\t"
                else -> if (ch.code < 0x20) {
                    val hex = ch.code.toString(16).padStart(4, '0')
                    "\\u$hex"
                } else {
                    null
                }
            }
            if (escape != null) {
                if (i > start) {
                    sink.writeUtf8(value, start, i)
                }
                sink.writeUtf8(escape)
                start = i + 1
            }
        }
        if (start < len) {
            sink.writeUtf8(value, start, len)
        }
        sink.writeByte('"'.code)
    }

    fun writeKey(key: String) {
        writeString(key)
        sink.writeByte(':'.code)
    }

    fun writeStringField(key: String, value: String, leadingComma: Boolean = false) {
        if (leadingComma) sink.writeByte(','.code)
        writeKey(key)
        writeString(value)
    }

    fun writeLongField(key: String, value: Long, leadingComma: Boolean = false) {
        if (leadingComma) sink.writeByte(','.code)
        writeKey(key)
        writeLong(value)
    }

    fun writeDoubleField(key: String, value: Double, leadingComma: Boolean = false) {
        if (leadingComma) sink.writeByte(','.code)
        writeKey(key)
        writeDouble(value)
    }
}

/**
 * Creates a one-shot streaming [RequestBody] whose [RequestBody.contentLength] is unknown (-1)
 * so OkHttp streams directly from [writer] without buffering the full payload in memory.
 */
internal fun streamingRequestBody(
    mediaType: MediaType,
    writer: (BufferedSink) -> Unit,
): RequestBody = object : RequestBody() {
    override fun contentType(): MediaType = mediaType
    override fun isOneShot(): Boolean = true
    override fun writeTo(sink: BufferedSink) {
        writer(sink)
    }
}

/** Wraps an existing [RequestBody] (e.g. [okhttp3.MultipartBody]) so OkHttp treats it as one-shot. */
internal fun RequestBody.asOneShot(): RequestBody = object : RequestBody() {
    override fun contentType(): MediaType? = this@asOneShot.contentType()
    override fun contentLength(): Long = -1L
    override fun isOneShot(): Boolean = true
    override fun writeTo(sink: BufferedSink) {
        this@asOneShot.writeTo(sink)
    }
}

/**
 * Incrementally streams elements of Gemini's `inlinedResponses` array from [source] without
 * materializing the entire JSON response string or root JsonObject DOM in heap memory.
 *
 * Supports all four Gemini response shapes:
 * - `response.inlinedResponses.inlinedResponses`
 * - `output.inlinedResponses.inlinedResponses`
 * - `inlinedResponses.inlinedResponses`
 * - `inlinedResponses`
 */
internal suspend fun streamGeminiInlinedResponses(
    source: BufferedSource,
    status: Int,
    onElement: suspend (JsonElement) -> Unit,
) {
    val reader = BufferedReader(InputStreamReader(source.inputStream(), Charsets.UTF_8))
    val scanner = StreamingJsonScanner(reader, status)
    val first = scanner.peekNonWhitespace()
    if (first == -1) return // Blank body treated as empty response (matches allowBlank = true)
    if (first != '{'.code) {
        val snippet = scanner.readSnippet(first)
        throw ProviderError(status, "JSON não é um objeto: $snippet", ErrorKind.BAD_OUTPUT)
    }

    var streamedArray = false
    scanner.consumeObject { key ->
        if (!streamedArray && (key == "response" || key == "output")) {
            streamedArray = scanner.tryStreamNestedInlinedResponses(onElement)
        } else if (!streamedArray && key == "inlinedResponses") {
            streamedArray = scanner.tryStreamDirectOrWrappedInlinedResponses(onElement)
        } else {
            scanner.skipValue()
        }
    }

    val trailing = scanner.peekNonWhitespace()
    if (trailing != -1) {
        throw ProviderError(status, "JSON inválido: conteúdo inesperado após objeto raiz", ErrorKind.BAD_OUTPUT)
    }
}

private val GEMINI_POLL_FIELDS = setOf("state", "done", "metadata", "error")

/**
 * Streams a Gemini batch operation response from [source] and materializes only the small top-level
 * status fields (`state`, `done`, `metadata`, `error`) into a [JsonObject]. Large payload fields
 * such as `response`, `output`, and `inlinedResponses` are skipped without allocating strings or
 * DOM nodes in heap memory.
 */
internal suspend fun readGeminiPollObject(
    source: BufferedSource,
    status: Int,
): JsonObject {
    val reader = BufferedReader(InputStreamReader(source.inputStream(), Charsets.UTF_8))
    val scanner = StreamingJsonScanner(reader, status)
    val first = scanner.peekNonWhitespace()
    if (first == -1) return JsonObject(emptyMap()) // Blank body matches executeJson(allowBlank = true)
    if (first != '{'.code) {
        val snippet = scanner.readSnippet(first)
        throw ProviderError(status, "JSON não é um objeto: $snippet", ErrorKind.BAD_OUTPUT)
    }

    val fields = LinkedHashMap<String, JsonElement>(GEMINI_POLL_FIELDS.size)
    scanner.consumeObject { key ->
        if (key in GEMINI_POLL_FIELDS) {
            fields[key] = scanner.readJsonElement()
        } else {
            scanner.skipValue()
        }
    }

    val trailing = scanner.peekNonWhitespace()
    if (trailing != -1) {
        throw ProviderError(status, "JSON inválido: conteúdo inesperado após objeto raiz", ErrorKind.BAD_OUTPUT)
    }

    return JsonObject(fields)
}

private class StreamingJsonScanner(
    private val reader: Reader,
    private val status: Int,
) {
    private var hasPushback = false
    private var pushbackChar = -1

    private fun readChar(): Int {
        if (hasPushback) {
            hasPushback = false
            return pushbackChar
        }
        return reader.read()
    }

    private fun unreadChar(ch: Int) {
        if (ch != -1) {
            hasPushback = true
            pushbackChar = ch
        }
    }

    fun peekNonWhitespace(): Int {
        while (true) {
            val ch = readChar()
            if (ch == -1) return -1
            if (!isJsonWhitespace(ch)) {
                unreadChar(ch)
                return ch
            }
        }
    }

    fun readSnippet(firstChar: Int, maxChars: Int = 80): String {
        val sb = StringBuilder()
        var ch = readChar()
        if (ch == -1 && firstChar != -1) ch = firstChar
        while (ch != -1 && sb.length < maxChars) {
            sb.append(ch.toChar())
            ch = readChar()
        }
        return sb.toString()
    }

    suspend fun consumeObject(onField: suspend (key: String) -> Unit) {
        expectChar('{'.code)
        var next = peekNonWhitespace()
        if (next == '}'.code) {
            readChar()
            return
        }
        while (true) {
            if (next != '"'.code) {
                badJson("Esperava chave de string no objeto JSON")
            }
            val key = readStringValue()
            expectChar(':'.code)
            onField(key)
            next = peekNonWhitespace()
            when (next) {
                ','.code -> {
                    readChar()
                    next = peekNonWhitespace()
                }
                '}'.code -> {
                    readChar()
                    return
                }
                else -> badJson("Esperava ',' ou '}' no objeto JSON")
            }
        }
    }

    suspend fun tryStreamNestedInlinedResponses(onElement: suspend (JsonElement) -> Unit): Boolean {
        val next = peekNonWhitespace()
        if (next != '{'.code) {
            skipValue()
            return false
        }
        var streamed = false
        consumeObject { key ->
            if (!streamed && key == "inlinedResponses") {
                streamed = tryStreamDirectOrWrappedInlinedResponses(onElement)
            } else {
                skipValue()
            }
        }
        return streamed
    }

    suspend fun tryStreamDirectOrWrappedInlinedResponses(onElement: suspend (JsonElement) -> Unit): Boolean {
        val next = peekNonWhitespace()
        return when (next) {
            '['.code -> {
                streamArrayElements(onElement)
                true
            }
            '{'.code -> {
                var streamed = false
                consumeObject { key ->
                    if (!streamed && key == "inlinedResponses" && peekNonWhitespace() == '['.code) {
                        streamArrayElements(onElement)
                        streamed = true
                    } else {
                        skipValue()
                    }
                }
                streamed
            }
            else -> {
                skipValue()
                false
            }
        }
    }

    private suspend fun streamArrayElements(onElement: suspend (JsonElement) -> Unit) {
        expectChar('['.code)
        var next = peekNonWhitespace()
        if (next == ']'.code) {
            readChar()
            return
        }
        val buffer = StringBuilder(1024)
        while (true) {
            buffer.setLength(0)
            readRawValue(buffer)
            val elem = parseSingleElement(buffer.toString())
            onElement(elem)
            next = peekNonWhitespace()
            when (next) {
                ','.code -> {
                    readChar()
                    next = peekNonWhitespace()
                }
                ']'.code -> {
                    readChar()
                    return
                }
                else -> badJson("Esperava ',' ou ']' no array JSON")
            }
        }
    }

    fun readJsonElement(): JsonElement {
        val buffer = StringBuilder(128)
        readRawValue(buffer)
        return parseSingleElement(buffer.toString())
    }

    private fun parseSingleElement(raw: String): JsonElement = try {
        json.parseToJsonElement(raw)
    } catch (e: SerializationException) {
        throw ProviderError(status, "JSON inválido: ${raw.take(160)}", ErrorKind.BAD_OUTPUT)
    } catch (e: IllegalArgumentException) {
        throw ProviderError(status, "JSON inválido: ${raw.take(160)}", ErrorKind.BAD_OUTPUT)
    }

    fun skipValue() {
        when (val ch = peekNonWhitespace()) {
            '{'.code -> skipObject()
            '['.code -> skipArray()
            '"'.code -> skipString()
            't'.code -> expectLiteral("true")
            'f'.code -> expectLiteral("false")
            'n'.code -> expectLiteral("null")
            '-'.code, in '0'.code..'9'.code -> skipNumber()
            else -> badJson("Valor JSON inesperado: ${if (ch == -1) "EOF" else ch.toChar()}")
        }
    }

    private fun skipObject() {
        expectChar('{'.code)
        var next = peekNonWhitespace()
        if (next == '}'.code) {
            readChar()
            return
        }
        while (true) {
            if (next != '"'.code) badJson("Esperava chave de string no objeto JSON")
            skipString()
            expectChar(':'.code)
            skipValue()
            next = peekNonWhitespace()
            when (next) {
                ','.code -> {
                    readChar()
                    next = peekNonWhitespace()
                }
                '}'.code -> {
                    readChar()
                    return
                }
                else -> badJson("Esperava ',' ou '}' no objeto JSON")
            }
        }
    }

    private fun skipArray() {
        expectChar('['.code)
        var next = peekNonWhitespace()
        if (next == ']'.code) {
            readChar()
            return
        }
        while (true) {
            skipValue()
            next = peekNonWhitespace()
            when (next) {
                ','.code -> {
                    readChar()
                    next = peekNonWhitespace()
                }
                ']'.code -> {
                    readChar()
                    return
                }
                else -> badJson("Esperava ',' ou ']' no array JSON")
            }
        }
    }

    private fun skipString() {
        expectChar('"'.code)
        while (true) {
            val ch = readChar()
            when {
                ch == -1 -> badJson("String JSON não terminada")
                ch == '"'.code -> return
                ch == '\\'.code -> skipEscape()
                ch < 0x20 -> badJson("Caractere de controle não escapado em string JSON")
            }
        }
    }

    private fun skipEscape() {
        val esc = readChar()
        when (esc) {
            '"'.code, '\\'.code, '/'.code, 'b'.code, 'f'.code, 'n'.code, 'r'.code, 't'.code -> Unit
            'u'.code -> repeat(4) {
                val hex = readChar()
                if (!isHexDigit(hex)) badJson("Escape unicode inválido em string JSON")
            }
            else -> badJson("Sequência de escape inválida em string JSON")
        }
    }

    private fun readStringValue(): String {
        expectChar('"'.code)
        val sb = StringBuilder()
        while (true) {
            val ch = readChar()
            when {
                ch == -1 -> badJson("String JSON não terminada")
                ch == '"'.code -> return sb.toString()
                ch == '\\'.code -> sb.append(readEscapeChar())
                ch < 0x20 -> badJson("Caractere de controle não escapado em string JSON")
                else -> sb.append(ch.toChar())
            }
        }
    }

    private fun readEscapeChar(): Char = when (val esc = readChar()) {
        '"'.code -> '"'
        '\\'.code -> '\\'
        '/'.code -> '/'
        'b'.code -> '\b'
        'f'.code -> '\u000C'
        'n'.code -> '\n'
        'r'.code -> '\r'
        't'.code -> '\t'
        'u'.code -> {
            var code = 0
            repeat(4) {
                val hex = readChar()
                val digit = hexValue(hex)
                if (digit < 0) badJson("Escape unicode inválido em string JSON")
                code = (code shl 4) or digit
            }
            code.toChar()
        }
        else -> badJson("Sequência de escape inválida em string JSON")
    }

    private fun skipNumber() {
        readRawNumber(null)
    }

    private fun readRawValue(out: StringBuilder) {
        when (val ch = peekNonWhitespace()) {
            '{'.code -> readRawObject(out)
            '['.code -> readRawArray(out)
            '"'.code -> readRawString(out)
            't'.code -> {
                expectLiteral("true")
                out.append("true")
            }
            'f'.code -> {
                expectLiteral("false")
                out.append("false")
            }
            'n'.code -> {
                expectLiteral("null")
                out.append("null")
            }
            '-'.code, in '0'.code..'9'.code -> readRawNumber(out)
            else -> badJson("Valor JSON inesperado: ${if (ch == -1) "EOF" else ch.toChar()}")
        }
    }

    private fun readRawObject(out: StringBuilder) {
        expectChar('{'.code)
        out.append('{')
        var next = peekNonWhitespace()
        if (next == '}'.code) {
            readChar()
            out.append('}')
            return
        }
        while (true) {
            if (next != '"'.code) badJson("Esperava chave de string no objeto JSON")
            readRawString(out)
            expectChar(':'.code)
            out.append(':')
            readRawValue(out)
            next = peekNonWhitespace()
            when (next) {
                ','.code -> {
                    readChar()
                    out.append(',')
                    next = peekNonWhitespace()
                }
                '}'.code -> {
                    readChar()
                    out.append('}')
                    return
                }
                else -> badJson("Esperava ',' ou '}' no objeto JSON")
            }
        }
    }

    private fun readRawArray(out: StringBuilder) {
        expectChar('['.code)
        out.append('[')
        var next = peekNonWhitespace()
        if (next == ']'.code) {
            readChar()
            out.append(']')
            return
        }
        while (true) {
            readRawValue(out)
            next = peekNonWhitespace()
            when (next) {
                ','.code -> {
                    readChar()
                    out.append(',')
                    next = peekNonWhitespace()
                }
                ']'.code -> {
                    readChar()
                    out.append(']')
                    return
                }
                else -> badJson("Esperava ',' ou ']' no array JSON")
            }
        }
    }

    private fun readRawString(out: StringBuilder) {
        expectChar('"'.code)
        out.append('"')
        while (true) {
            val ch = readChar()
            when {
                ch == -1 -> badJson("String JSON não terminada")
                ch == '"'.code -> {
                    out.append('"')
                    return
                }
                ch == '\\'.code -> {
                    out.append('\\')
                    val esc = readChar()
                    when (esc) {
                        '"'.code, '\\'.code, '/'.code, 'b'.code, 'f'.code, 'n'.code, 'r'.code, 't'.code -> out.append(esc.toChar())
                        'u'.code -> {
                            out.append('u')
                            repeat(4) {
                                val hex = readChar()
                                if (!isHexDigit(hex)) badJson("Escape unicode inválido em string JSON")
                                out.append(hex.toChar())
                            }
                        }
                        else -> badJson("Sequência de escape inválida em string JSON")
                    }
                }
                ch < 0x20 -> badJson("Caractere de controle não escapado em string JSON")
                else -> out.append(ch.toChar())
            }
        }
    }

    private fun readRawNumber(out: StringBuilder?) {
        var ch = readChar()
        if (ch == '-'.code) {
            out?.append('-')
            ch = readChar()
        }
        if (ch == '0'.code) {
            out?.append('0')
            ch = readChar()
        } else if (ch in '1'.code..'9'.code) {
            out?.append(ch.toChar())
            ch = readChar()
            while (ch in '0'.code..'9'.code) {
                out?.append(ch.toChar())
                ch = readChar()
            }
        } else {
            badJson("Número JSON inválido")
        }
        if (ch == '.'.code) {
            out?.append('.')
            ch = readChar()
            if (ch !in '0'.code..'9'.code) badJson("Número JSON inválido após ponto decimal")
            while (ch in '0'.code..'9'.code) {
                out?.append(ch.toChar())
                ch = readChar()
            }
        }
        if (ch == 'e'.code || ch == 'E'.code) {
            out?.append(ch.toChar())
            ch = readChar()
            if (ch == '+'.code || ch == '-'.code) {
                out?.append(ch.toChar())
                ch = readChar()
            }
            if (ch !in '0'.code..'9'.code) badJson("Expoente JSON inválido")
            while (ch in '0'.code..'9'.code) {
                out?.append(ch.toChar())
                ch = readChar()
            }
        }
        unreadChar(ch)
    }

    private fun expectChar(expected: Int) {
        val actual = peekNonWhitespace()
        if (actual != expected) {
            badJson("Esperava '${expected.toChar()}' mas encontrou ${if (actual == -1) "EOF" else "'${actual.toChar()}'"}")
        }
        readChar()
    }

    private fun expectLiteral(literal: String) {
        for (c in literal) {
            val ch = readChar()
            if (ch != c.code) badJson("Literal JSON inválido (esperava '$literal')")
        }
    }

    private fun badJson(message: String): Nothing = throw ProviderError(status, "JSON inválido: $message", ErrorKind.BAD_OUTPUT)

    private fun isJsonWhitespace(ch: Int): Boolean = ch == ' '.code || ch == '\n'.code || ch == '\r'.code || ch == '\t'.code

    private fun isHexDigit(ch: Int): Boolean = hexValue(ch) >= 0

    private fun hexValue(ch: Int): Int = when (ch) {
        in '0'.code..'9'.code -> ch - '0'.code
        in 'a'.code..'f'.code -> ch - 'a'.code + 10
        in 'A'.code..'F'.code -> ch - 'A'.code + 10
        else -> -1
    }
}
