package io.github.jackwener.dsh.core.capability.tools

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/** Stable error thrown by the pure file-data parser/evaluator; tools map it to ToolResult.error. */
internal class TransformException(val code: String, message: String) : Exception(message)

/**
 * Parses text as JSON, CSV (RFC 4180, first row as headers), lines, or raw text, with hard size
 * caps so an untrusted file cannot make the transform arena allocate unbounded structures.
 */
internal object StructuredData {
    const val MAX_ROWS = 20_000
    const val MAX_COLUMNS = 200
    const val MAX_CELL_CHARS = 100_000

    fun decode(text: String, format: String): JsonElement = when (format) {
        "json" -> try {
            Json.parseToJsonElement(text)
        } catch (e: Exception) {
            throw TransformException("invalid_input", "Input is not valid JSON: ${e.message?.take(200) ?: "parse error"}")
        }
        "csv" -> decodeCsv(text)
        "lines" -> buildJsonArray {
            var start = 0
            var count = 0
            while (start < text.length) {
                val nl = text.indexOf('\n', start)
                val end = if (nl < 0) text.length else nl
                val line = text.substring(start, end).removeSuffix("\r")
                if (++count > MAX_ROWS) throw TransformException("transform_limit", "lines input has more than $MAX_ROWS lines.")
                add(JsonPrimitive(line))
                if (nl < 0) break
                start = nl + 1
            }
        }
        "text" -> JsonPrimitive(text)
        else -> throw TransformException("invalid_input", "Unknown input format '$format'; use json, csv, lines or text.")
    }

    /** RFC 4180 CSV with a header row; returns an array of objects keyed by the header names. */
    fun decodeCsv(raw: String): JsonArray {
        val text = raw.removePrefix("\uFEFF")
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var fieldStarted = false
        var i = 0
        fun pushCell() {
            if (cell.length > MAX_CELL_CHARS) {
                throw TransformException("invalid_input", "CSV cell exceeds $MAX_CELL_CHARS characters.")
            }
            if (row.size >= MAX_COLUMNS) {
                throw TransformException("invalid_input", "CSV has more than $MAX_COLUMNS columns.")
            }
            row.add(cell.toString())
            cell.setLength(0)
            fieldStarted = false
        }
        fun pushRow() {
            if (inQuotes) throw TransformException("invalid_input", "CSV has an unterminated quoted field.")
            pushCell()
            if (row.size == 1 && row[0].isEmpty()) {
                row = ArrayList()
                return
            }
            if (rows.size >= MAX_ROWS + 1) {
                throw TransformException("invalid_input", "CSV has more than $MAX_ROWS data rows.")
            }
            rows.add(row)
            row = ArrayList()
        }
        while (i < text.length) {
            val ch = text[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        cell.append('"'); i += 2; continue
                    }
                    inQuotes = false; i++; continue
                }
                cell.append(ch); i++; continue
            }
            when (ch) {
                '"' -> {
                    if (!fieldStarted && cell.isEmpty()) {
                        inQuotes = true; fieldStarted = true; i++; continue
                    }
                    throw TransformException("invalid_input", "CSV has a quote inside an unquoted field.")
                }
                ',' -> { pushCell(); i++; continue }
                '\r' -> {
                    if (i + 1 < text.length && text[i + 1] == '\n') i++
                    pushRow(); i++; continue
                }
                '\n' -> { pushRow(); i++; continue }
                else -> { cell.append(ch); fieldStarted = true; i++; continue }
            }
        }
        if (inQuotes) throw TransformException("invalid_input", "CSV has an unterminated quoted field.")
        if (cell.isNotEmpty() || row.isNotEmpty() || fieldStarted) pushRow()
        if (rows.isEmpty()) return JsonArray(emptyList())
        val header = rows.first()
        if (header.any { it.isEmpty() }) throw TransformException("invalid_input", "CSV header contains an empty column name.")
        if (header.size != header.toSet().size) throw TransformException("invalid_input", "CSV header contains duplicate column names.")
        return buildJsonArray {
            for (r in rows.drop(1)) {
                add(buildJsonObject {
                    for (c in header.indices) {
                        val v = r.getOrNull(c)
                        if (v == null) put(header[c], JsonNull) else put(header[c], JsonPrimitive(v))
                    }
                })
            }
        }
    }
}
