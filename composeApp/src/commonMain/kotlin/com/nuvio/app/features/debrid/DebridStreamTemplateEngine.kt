package com.nuvio.app.features.debrid

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToLong

/** `{tools.newLine}`: a line break that survives the blank-line pass, as in AIOStreams. */
internal const val TEMPLATE_NEW_LINE = '\u0011'

/** `{tools.removeLine}`: the line holding it is dropped. */
internal const val TEMPLATE_REMOVE_LINE = '\u0012'

/**
 * The stream name/description template language, following AIOStreams' custom formatter
 * (packages/core/src/formatters, read 2026-12-08) so a template written there works here unchanged.
 *
 * - `{section.field}` with `::modifier` chains, read case-insensitively; a field this app does not
 *   fill (track lists, SeaDex, scores) is absent rather than an error.
 * - Conditions `{a::exists::and::b::=x["yes"||"no"||"absent"]}`, comparators and/or/xor/neq/equal/
 *   left/right read left to right, branches nested up to five levels.
 * - Groups `{? ... ?}` that vanish when a plain field inside them is absent.
 * - `{tools.newLine}` and `{tools.removeLine}`, then blank lines dropped.
 *
 * Deliberate leniencies, where AIOStreams prints an error instead: a bare non-boolean value in a check
 * takes the true branch, and string modifiers also work on numbers and on each item of a list.
 */
class DebridStreamTemplateEngine {
    fun render(template: String, values: Map<String, Any?>): String {
        if (template.isEmpty()) return ""
        val rendered = TemplateRun(values).renderSegment(template, depth = 0).text
            .let { if (it.length > MAX_RENDER_LENGTH) it.take(MAX_RENDER_LENGTH) else it }
        return rendered.split('\n')
            .filter { line -> line.isNotBlank() && TEMPLATE_REMOVE_LINE !in line }
            .joinToString("\n")
            .replace(TEMPLATE_NEW_LINE, '\n')
    }

    internal companion object {
        const val MAX_RENDER_LENGTH = 8000
        const val MAX_DEPTH = 5
    }
}

private class TemplateError(val text: String) : RuntimeException(text)

private sealed interface TemplateArg {
    data class Text(val value: String) : TemplateArg
    data class Ref(val field: String) : TemplateArg
}

private data class TemplateModifier(
    val name: String,
    val op: String? = null,
    val opArg: String? = null,
    val args: List<TemplateArg>? = null,
)

private data class TemplateOperand(
    val literal: String?,
    val field: String?,
    val modifiers: List<TemplateModifier>,
)

private data class TemplateExpression(
    val tool: Char? = null,
    val operands: List<TemplateOperand> = emptyList(),
    val comparators: List<String> = emptyList(),
    val branches: List<String>? = null,
)

private data class Rendered(val text: String, val allPresent: Boolean)

private data class Evaluated(val text: String, val present: Boolean, val countsForGroup: Boolean)

private data class Resolved(val value: Any?, val present: Boolean)

private class TemplateRun(raw: Map<String, Any?>) {
    private val values: Map<String, Any?> = buildMap {
        raw.forEach { (key, value) -> put(key.lowercase(), normalize(value)) }
    }

    fun renderSegment(template: String, depth: Int): Rendered {
        val out = StringBuilder()
        var allPresent = true
        var index = 0
        while (index < template.length) {
            val char = template[index]
            when {
                char == '{' && template.startsWith("{?", index) -> {
                    val end = TemplateScan.groupEnd(template, index + 2)
                    if (end < 0) {
                        out.append(char)
                        index++
                    } else {
                        val inner = renderSegment(template.substring(index + 2, end), depth)
                        if (inner.allPresent) out.append(inner.text)
                        index = end + 2
                    }
                }
                char == '{' -> {
                    val end = TemplateScan.expressionEnd(template, index + 1)
                    val expression = if (end < 0) null else TemplateParser.parse(template.substring(index + 1, end))
                    if (expression == null) {
                        out.append(char)
                        index++
                    } else {
                        val result = evaluate(expression, depth)
                        out.append(result.text)
                        if (result.countsForGroup && !result.present) allPresent = false
                        index = end + 1
                    }
                }
                char == '\\' && template.getOrNull(index + 1) == 'n' -> {
                    out.append('\n')
                    index += 2
                }
                else -> {
                    out.append(char)
                    index++
                }
            }
        }
        return Rendered(out.toString(), allPresent)
    }

    private fun evaluate(expression: TemplateExpression, depth: Int): Evaluated {
        expression.tool?.let { return Evaluated(it.toString(), present = true, countsForGroup = false) }
        return try {
            val resolved = expression.operands.map(::resolveOperand)
            var value = resolved.first().value
            var present = resolved.first().present
            expression.comparators.forEachIndexed { index, comparator ->
                val right = resolved[index + 1]
                value = combine(comparator, value, right.value)
                present = if (comparator == "or") present || right.present else present && right.present
            }
            val branches = expression.branches
            if (branches == null) {
                Evaluated(TemplateValues.toText(value), present, countsForGroup = true)
            } else {
                val branch = when {
                    !TemplateValues.exists(value) -> branches.getOrNull(2).orEmpty()
                    value is Boolean -> if (value) branches[0] else branches.getOrNull(1).orEmpty()
                    else -> branches[0]
                }
                val text = if (depth >= DebridStreamTemplateEngine.MAX_DEPTH) {
                    branch
                } else {
                    renderSegment(branch, depth + 1).text
                }
                Evaluated(text, present = true, countsForGroup = false)
            }
        } catch (error: TemplateError) {
            Evaluated(error.text, present = true, countsForGroup = false)
        }
    }

    private fun resolveOperand(operand: TemplateOperand): Resolved {
        val raw = operand.literal ?: lookup(operand.field.orEmpty())
        val present = operand.literal != null ||
            TemplateValues.exists(raw) ||
            operand.modifiers.any { it.name == "default" }
        var value = raw
        operand.modifiers.forEach { modifier -> value = applyModifier(value, modifier) }
        return Resolved(value, present)
    }

    private fun lookup(field: String): Any? {
        val key = field.lowercase()
        return when (key) {
            "debug.json" -> TemplateValues.toJson(values, pretty = false)
            "debug.jsonf" -> TemplateValues.toJson(values, pretty = true)
            else -> values[key]
        }
    }

    private fun combine(comparator: String, left: Any?, right: Any?): Any? =
        when (comparator) {
            "and" -> if (left == null || right == null) null else truthy(left) && truthy(right)
            "or" -> when {
                left == null -> right
                right == null -> left
                else -> truthy(left) || truthy(right)
            }
            "xor" -> when {
                left == null -> right
                right == null -> left
                else -> truthy(left) xor truthy(right)
            }
            "neq" -> !looseEquals(left, right)
            "equal" -> looseEquals(left, right)
            "left" -> left
            "right" -> right
            else -> null
        }

    private fun truthy(value: Any?): Boolean = if (value is Boolean) value else TemplateValues.exists(value)

    private fun looseEquals(left: Any?, right: Any?): Boolean {
        if (left == null || right == null) return left == null && right == null
        val leftNumber = TemplateValues.asNumber(left)
        val rightNumber = TemplateValues.asNumber(right)
        if (leftNumber != null && rightNumber != null) return leftNumber == rightNumber
        return TemplateValues.toText(left).equals(TemplateValues.toText(right), ignoreCase = true)
    }

    private fun applyModifier(value: Any?, modifier: TemplateModifier): Any? {
        modifier.op?.let { return compare(value, it, modifier.opArg.orEmpty()) }
        when (modifier.name) {
            "exists" -> return TemplateValues.exists(value)
            "istrue" -> return TemplateValues.exists(value) && value == true
            "isfalse" -> return TemplateValues.exists(value) && value == false
            "default" -> return if (TemplateValues.exists(value)) value else textArg(modifier, 0).orEmpty()
            "in" -> {
                if (value == null) return false
                val wanted = argTexts(modifier).map { it.lowercase() }.toSet()
                return if (value is List<*>) {
                    value.any { TemplateValues.toText(it).lowercase() in wanted }
                } else {
                    TemplateValues.toText(value).lowercase() in wanted
                }
            }
        }
        if (value == null) return null
        return when (value) {
            is List<*> -> listModifier(value, modifier)
            is Boolean -> when (modifier.name) {
                "string" -> value.toString()
                else -> stringModifier(value.toString(), modifier, typeName = "boolean")
            }
            is Long, is Double -> numberModifier(value as Number, modifier)
            else -> stringModifier(value.toString(), modifier, typeName = "string")
        }
    }

    private fun compare(value: Any?, op: String, rawArg: String): Boolean {
        if (!TemplateValues.exists(value)) return false
        val valueText = TemplateValues.toText(value)
        val arg = if (valueText.any { it.isWhitespace() }) rawArg.trim() else rawArg.filterNot { it.isWhitespace() }
        if (value is List<*>) {
            val items = value.map { TemplateValues.toText(it) }
            return when (op) {
                "$" -> items.firstOrNull()?.equals(arg, ignoreCase = true) == true
                "^" -> items.lastOrNull()?.equals(arg, ignoreCase = true) == true
                "~", "=" -> items.any { it.equals(arg, ignoreCase = true) }
                else -> compareOrdered(value.size.toDouble().toString(), arg, op)
            }
        }
        return when (op) {
            "$" -> valueText.startsWith(arg, ignoreCase = true)
            "^" -> valueText.endsWith(arg, ignoreCase = true)
            "~" -> valueText.contains(arg, ignoreCase = true)
            "=" -> {
                val left = TemplateValues.asNumber(value)
                val right = arg.toDoubleOrNull()
                if (left != null && right != null) left == right else valueText.equals(arg, ignoreCase = true)
            }
            else -> compareOrdered(TemplateValues.asNumber(value)?.toString() ?: valueText, arg, op)
        }
    }

    private fun compareOrdered(left: String, right: String, op: String): Boolean {
        val leftNumber = left.toDoubleOrNull()
        val rightNumber = right.toDoubleOrNull()
        val order = if (leftNumber != null && rightNumber != null) {
            leftNumber.compareTo(rightNumber)
        } else {
            left.lowercase().compareTo(right.lowercase())
        }
        return when (op) {
            ">" -> order > 0
            ">=" -> order >= 0
            "<" -> order < 0
            "<=" -> order <= 0
            else -> false
        }
    }

    private fun stringModifier(text: String, modifier: TemplateModifier, typeName: String): Any? =
        when (modifier.name) {
            "upper" -> text.uppercase()
            "lower" -> text.lowercase()
            "trim" -> {
                val chars = textArg(modifier, 0)
                if (chars == null) text.trim() else text.trim { it in chars }
            }
            "title" -> text.split(' ').joinToString(" ") { word ->
                word.lowercase().replaceFirstChar { it.uppercaseChar() }
            }
            "length" -> text.length.toLong()
            "reverse" -> TemplateValues.codePoints(text).asReversed().joinToString("")
            "base64" -> base64(text)
            "string" -> text
            "smallcaps" -> text.map { char -> SMALL_CAPS[char.uppercaseChar()] ?: char }.joinToString("")
            "subscript" -> text.map { char -> SUBSCRIPT[char] ?: char }.joinToString("")
            "superscript" -> text.map { char -> SUPERSCRIPT[char] ?: char }.joinToString("")
            "languagecode" -> TemplateLanguages.code(text)
            "languageemoji" -> TemplateLanguages.emoji(text).orEmpty()
            "replace" -> replaceInText(text, modifier)
            "remove" -> {
                if (modifier.args.isNullOrEmpty()) throw TemplateError("{unknown_${typeName}_modifier(remove)}")
                // A field this stream lacks leaves nothing to remove.
                argTexts(modifier).filter { it.isNotEmpty() }.fold(text) { acc, target -> acc.replace(target, "") }
            }
            "truncate" -> {
                val limit = textArg(modifier, 0)?.toIntOrNull()?.takeIf { it >= 0 }
                    ?: throw TemplateError("{invalid_expression(truncate)}")
                val points = TemplateValues.codePoints(text)
                if (points.size <= limit) text else points.take(limit).joinToString("").trimEnd() + "…"
            }
            "translate" -> {
                val from = TemplateValues.codePoints(textArg(modifier, 0).orEmpty())
                val to = TemplateValues.codePoints(textArg(modifier, 1).orEmpty())
                val map = buildMap { from.forEachIndexed { index, point -> to.getOrNull(index)?.let { put(point, it) } } }
                TemplateValues.codePoints(text).joinToString("") { map[it] ?: it }
            }
            "date" -> TemplatePatterns.date(text, textArg(modifier, 0).orEmpty())
            else -> throw TemplateError("{unknown_${typeName}_modifier(${modifier.name})}")
        }

    private fun replaceInText(text: String, modifier: TemplateModifier): String {
        val args = modifier.args.orEmpty()
        if (args.size != 2) return text
        val find = when (val first = args[0]) {
            is TemplateArg.Text -> first.value
            is TemplateArg.Ref -> TemplateValues.toText(lookup(first.field))
        }
        if (find.isEmpty()) return text
        return text.replace(find, textArg(modifier, 1).orEmpty())
    }

    private fun listModifier(list: List<*>, modifier: TemplateModifier): Any? =
        when (modifier.name) {
            "join" -> list.joinToString(textArg(modifier, 0) ?: ", ") { TemplateValues.toText(it) }
            "string" -> list.joinToString(", ") { TemplateValues.toText(it) }
            "length" -> list.size.toLong()
            "first" -> list.firstOrNull()
            "last" -> list.lastOrNull()
            "random" -> list.randomOrNull() ?: ""
            "sort" -> sortList(list)
            "rsort" -> sortList(list).asReversed()
            "lsort" -> list.sortedBy { TemplateValues.toText(it) }
            "reverse" -> list.asReversed()
            "unique" -> list.distinctBy { TemplateValues.toText(it).lowercase() }
            "languagecode" -> list.map { TemplateLanguages.code(TemplateValues.toText(it)) }
            "languageemoji" -> list.mapNotNull { TemplateLanguages.emoji(TemplateValues.toText(it)) }
            "slice" -> {
                val start = textArg(modifier, 0)?.toIntOrNull() ?: throw TemplateError("{invalid_expression(slice)}")
                val end = textArg(modifier, 1)?.toIntOrNull() ?: list.size
                // JavaScript's slice: a negative index counts from the end.
                fun position(index: Int) = (if (index < 0) list.size + index else index).coerceIn(0, list.size)
                if (position(start) >= position(end)) emptyList<Any?>() else list.subList(position(start), position(end))
            }
            "replace" -> {
                val args = modifier.args.orEmpty()
                if (args.size != 2) {
                    list
                } else {
                    val find = when (val first = args[0]) {
                        is TemplateArg.Text -> first.value
                        is TemplateArg.Ref -> TemplateValues.toText(lookup(first.field))
                    }
                    val with = textArg(modifier, 1).orEmpty()
                    list.map { if (TemplateValues.toText(it).equals(find, ignoreCase = true)) with else it }
                }
            }
            "remove" -> {
                val targets = argTexts(modifier).map { it.lowercase() }.toSet()
                list.filterNot { TemplateValues.toText(it).lowercase() in targets }
            }
            "keep" -> {
                val targets = argTexts(modifier).map { it.lowercase() }.toSet()
                list.filter { TemplateValues.toText(it).lowercase() in targets }
            }
            in STRING_MODIFIERS -> list.map { item ->
                if (item == null) null else stringModifier(TemplateValues.toText(item), modifier, typeName = "array")
            }
            else -> throw TemplateError("{unknown_array_modifier(${modifier.name})}")
        }

    private fun sortList(list: List<*>): List<Any?> =
        if (list.all { it is Long || it is Double }) {
            list.sortedBy { (it as Number).toDouble() }
        } else {
            list.sortedWith { left, right -> TemplateValues.naturalCompare(TemplateValues.toText(left), TemplateValues.toText(right)) }
        }

    private fun numberModifier(number: Number, modifier: TemplateModifier): Any? {
        val value = number.toDouble()
        return when (modifier.name) {
            "string" -> TemplateValues.toText(number)
            "comma" -> TemplateNumbers.comma(value)
            "hex" -> value.toLong().toString(16)
            "octal" -> value.toLong().toString(8)
            "binary" -> value.toLong().toString(2)
            "bytes", "bytes10" -> TemplateNumbers.bytes(value, 1000.0, round = false)
            "bytes2" -> TemplateNumbers.bytes(value, 1024.0, round = false)
            "rbytes", "rbytes10" -> TemplateNumbers.bytes(value, 1000.0, round = true)
            "rbytes2" -> TemplateNumbers.bytes(value, 1024.0, round = true)
            "sbytes", "sbytes10" -> TemplateNumbers.smartBytes(value, 1000.0)
            "sbytes2" -> TemplateNumbers.smartBytes(value, 1024.0)
            "bitrate" -> TemplateNumbers.bitrate(value, mode = TemplateNumbers.Rounding.TWO_DECIMALS)
            "rbitrate" -> TemplateNumbers.bitrate(value, mode = TemplateNumbers.Rounding.INTEGER)
            "sbitrate" -> TemplateNumbers.bitrate(value, mode = TemplateNumbers.Rounding.SMART)
            "time" -> textArg(modifier, 0)?.let { TemplatePatterns.duration(value, it) } ?: TemplateNumbers.duration(value)
            "star" -> TemplateNumbers.stars(value, padded = false)
            "pstar" -> TemplateNumbers.stars(value, padded = true)
            in STRING_MODIFIERS -> stringModifier(TemplateValues.toText(number), modifier, typeName = "number")
            else -> throw TemplateError("{unknown_number_modifier(${modifier.name})}")
        }
    }

    private fun textArg(modifier: TemplateModifier, index: Int): String? =
        when (val arg = modifier.args?.getOrNull(index)) {
            null -> null
            is TemplateArg.Text -> arg.value
            is TemplateArg.Ref -> TemplateValues.toText(lookup(arg.field))
        }

    /** Every argument as text, a referenced list contributing each item and an absent one nothing. */
    private fun argTexts(modifier: TemplateModifier): List<String> =
        modifier.args.orEmpty().flatMap { arg ->
            when (arg) {
                is TemplateArg.Text -> listOf(arg.value)
                is TemplateArg.Ref -> when (val value = lookup(arg.field)) {
                    null -> emptyList()
                    is List<*> -> value.map { TemplateValues.toText(it) }
                    else -> listOf(TemplateValues.toText(value)).filter { it.isNotBlank() }
                }
            }
        }

    @OptIn(ExperimentalEncodingApi::class)
    private fun base64(text: String): String = Base64.Default.encode(text.encodeToByteArray())

    private fun normalize(value: Any?): Any? =
        when (value) {
            null -> null
            is String -> value.filterNot { it == TEMPLATE_NEW_LINE || it == TEMPLATE_REMOVE_LINE }
            is Int -> value.toLong()
            is Short -> value.toLong()
            is Float -> value.toDouble()
            is Iterable<*> -> value.map(::normalize)
            is Array<*> -> value.map(::normalize)
            else -> value
        }

    private companion object {
        val STRING_MODIFIERS = setOf(
            "upper", "lower", "trim", "title", "reverse", "base64", "smallcaps", "subscript",
            "superscript", "truncate", "translate", "date",
        )
        val SMALL_CAPS: Map<Char, Char> = "ABCDEFGHIJKLMNOPQRSTUVWXYZ".zip("ᴀʙᴄᴅᴇғɢʜɪᴊᴋʟᴍɴᴏᴘǫʀꜱᴛᴜᴠᴡxʏᴢ").toMap()
        val SUBSCRIPT: Map<Char, Char> = "0123456789+-=()".zip("₀₁₂₃₄₅₆₇₈₉₊₋₌₍₎").toMap()
        val SUPERSCRIPT: Map<Char, Char> = "0123456789+-=()".zip("⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁼⁽⁾").toMap()
    }
}

/** Finding where an expression or group ends, quotes and nested braces respected. */
private object TemplateScan {
    fun expressionEnd(text: String, start: Int): Int {
        var index = start
        while (index < text.length) {
            when (text[index]) {
                '\\' -> index += 2
                '"', '\'' -> if (text[index - 1].isLetterOrDigit()) {
                    // Inside a word it is an apostrophe ("::=Director's Cut"): nothing quoted starts there.
                    index++
                } else {
                    val end = quotedEnd(text, index)
                    if (end < 0) return -1
                    index = end + 1
                }
                '{' -> {
                    val end = expressionEnd(text, index + 1)
                    if (end < 0) return -1
                    index = end + 1
                }
                '}' -> return index
                else -> index++
            }
        }
        return -1
    }

    fun quotedEnd(text: String, open: Int): Int {
        val quote = text[open]
        var index = open + 1
        while (index < text.length) {
            val char = text[index]
            when {
                char == '\\' -> index += 2
                char == '{' -> {
                    val end = expressionEnd(text, index + 1)
                    index = if (end < 0) index + 1 else end + 1
                }
                char == quote -> return index
                else -> index++
            }
        }
        return -1
    }

    fun groupEnd(text: String, start: Int): Int {
        var depth = 1
        var index = start
        while (index < text.length) {
            when {
                text.startsWith("{?", index) -> {
                    depth++
                    index += 2
                }
                text.startsWith("?}", index) -> {
                    depth--
                    if (depth == 0) return index
                    index += 2
                }
                text[index] == '{' -> {
                    val end = expressionEnd(text, index + 1)
                    index = if (end < 0) index + 1 else end + 1
                }
                else -> index++
            }
        }
        return -1
    }
}

private object TemplateParser {
    private val COMPARATORS = setOf("and", "or", "xor", "neq", "equal", "left", "right")
    private const val OPERATOR_CHARS = "<>=~$^"

    fun parse(source: String): TemplateExpression? {
        val text = source.trim()
        when (text.lowercase()) {
            "tools.newline" -> return TemplateExpression(tool = TEMPLATE_NEW_LINE)
            "tools.removeline" -> return TemplateExpression(tool = TEMPLATE_REMOVE_LINE)
        }
        val cursor = Cursor(text)
        val operands = mutableListOf(parseOperand(cursor) ?: return null)
        val comparators = mutableListOf<String>()
        while (true) {
            cursor.skipSpaces()
            val comparator = cursor.comparatorAhead() ?: break
            cursor.index += comparator.length + 4
            comparators += comparator
            operands += parseOperand(cursor) ?: return null
        }
        cursor.skipSpaces()
        val branches = if (cursor.peek() == '[') parseBranches(cursor) ?: return null else null
        cursor.skipSpaces()
        if (!cursor.atEnd) return null
        return TemplateExpression(operands = operands, comparators = comparators, branches = branches)
    }

    private fun parseOperand(cursor: Cursor): TemplateOperand? {
        cursor.skipSpaces()
        var literal: String? = null
        var field: String? = null
        val first = cursor.peek() ?: return null
        if (first == '"' || first == '\'') {
            val end = TemplateScan.quotedEnd(cursor.text, cursor.index)
            if (end < 0) return null
            literal = unescape(cursor.text.substring(cursor.index + 1, end))
            cursor.index = end + 1
        } else {
            field = cursor.readFieldPath() ?: return null
        }
        val modifiers = mutableListOf<TemplateModifier>()
        while (cursor.startsWith("::") && cursor.comparatorAhead() == null) {
            cursor.index += 2
            modifiers += parseModifier(cursor) ?: return null
        }
        return TemplateOperand(literal, field, modifiers)
    }

    private fun parseModifier(cursor: Cursor): TemplateModifier? {
        val first = cursor.peek() ?: return null
        if (first in OPERATOR_CHARS) {
            val op = when {
                cursor.startsWith(">=") -> ">="
                cursor.startsWith("<=") -> "<="
                // The upstream engine's "contains" spelling, kept so older templates still work.
                cursor.startsWith("~=") -> "~="
                else -> first.toString()
            }
            cursor.index += op.length
            val start = cursor.index
            while (!cursor.atEnd && !cursor.startsWith("::") && cursor.peek() != '[') cursor.index++
            return TemplateModifier(name = op, op = op.take(1).takeIf { op == "~=" } ?: op, opArg = cursor.text.substring(start, cursor.index))
        }
        val name = cursor.readIdentifier() ?: return null
        if (cursor.peek() != '(') return TemplateModifier(name = name.lowercase())
        cursor.index++
        val args = mutableListOf<TemplateArg>()
        while (true) {
            cursor.skipSpaces()
            val char = cursor.peek() ?: return null
            when {
                char == ')' -> {
                    cursor.index++
                    return TemplateModifier(name = name.lowercase(), args = args)
                }
                char == '"' || char == '\'' -> {
                    val end = TemplateScan.quotedEnd(cursor.text, cursor.index)
                    if (end < 0) return null
                    args += TemplateArg.Text(withTools(unescape(cursor.text.substring(cursor.index + 1, end))))
                    cursor.index = end + 1
                }
                char == '{' -> {
                    val end = cursor.text.indexOf('}', cursor.index)
                    if (end < 0) return null
                    args += TemplateArg.Ref(cursor.text.substring(cursor.index + 1, end).trim())
                    cursor.index = end + 1
                }
                else -> {
                    val start = cursor.index
                    while (!cursor.atEnd && cursor.peek() != ',' && cursor.peek() != ')') cursor.index++
                    args += TemplateArg.Text(cursor.text.substring(start, cursor.index).trim())
                }
            }
            cursor.skipSpaces()
            if (cursor.peek() == ',') cursor.index++
        }
    }

    private fun parseBranches(cursor: Cursor): List<String>? {
        cursor.index++
        val branches = mutableListOf<String>()
        while (branches.size < 3) {
            cursor.skipSpaces()
            val quote = cursor.peek()
            if (quote != '"' && quote != '\'') return null
            val end = TemplateScan.quotedEnd(cursor.text, cursor.index)
            if (end < 0) return null
            branches += unescape(cursor.text.substring(cursor.index + 1, end))
            cursor.index = end + 1
            cursor.skipSpaces()
            if (cursor.startsWith("||")) {
                cursor.index += 2
            } else {
                break
            }
        }
        cursor.skipSpaces()
        if (cursor.peek() != ']') return null
        cursor.index++
        return branches
    }

    /** One level of `\"`, `\'` and `\\`; `\n` is left for the text it lands in. */
    private fun unescape(text: String): String {
        if ('\\' !in text) return text
        val out = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val char = text[index]
            val next = text.getOrNull(index + 1)
            if (char == '\\' && (next == '"' || next == '\'' || next == '\\')) {
                out.append(next)
                index += 2
            } else {
                out.append(char)
                index++
            }
        }
        return out.toString()
    }

    private fun withTools(text: String): String =
        text.replace("{tools.newLine}", TEMPLATE_NEW_LINE.toString(), ignoreCase = true)
            .replace("{tools.removeLine}", TEMPLATE_REMOVE_LINE.toString(), ignoreCase = true)
            .replace("\\n", "\n")

    private class Cursor(val text: String) {
        var index = 0
        val atEnd: Boolean get() = index >= text.length
        fun peek(): Char? = text.getOrNull(index)
        fun startsWith(prefix: String): Boolean = text.startsWith(prefix, index)
        fun skipSpaces() {
            while (!atEnd && text[index] == ' ') index++
        }

        fun readIdentifier(): String? {
            val start = index
            while (!atEnd && (text[index].isLetterOrDigit() || text[index] == '_')) index++
            return if (index > start) text.substring(start, index) else null
        }

        fun readFieldPath(): String? {
            val start = index
            readIdentifier() ?: return null
            if (peek() != '.') {
                index = start
                return null
            }
            index++
            if (readIdentifier() == null) {
                index = start
                return null
            }
            return text.substring(start, index)
        }

        /** `::and::` and the like at the cursor, returning the comparator's name. */
        fun comparatorAhead(): String? {
            if (!startsWith("::")) return null
            val start = index + 2
            var end = start
            while (end < text.length && text[end].isLetter()) end++
            val word = text.substring(start, end).lowercase()
            return word.takeIf { it in COMPARATORS && text.startsWith("::", end) }
        }
    }
}

internal object TemplateValues {
    private val DIGIT_RUNS = Regex("\\d+|\\D+")

    fun exists(value: Any?): Boolean =
        when (value) {
            null -> false
            is String -> value.isNotBlank()
            is Collection<*> -> value.isNotEmpty()
            else -> true
        }

    fun asNumber(value: Any?): Double? =
        when (value) {
            is Long -> value.toDouble()
            is Double -> value
            is Number -> value.toDouble()
            is String -> value.trim().toDoubleOrNull()
            else -> null
        }

    fun toText(value: Any?): String =
        when (value) {
            null -> ""
            is String -> value
            is Double -> TemplateNumbers.plain(value)
            is List<*> -> value.joinToString(",") { toText(it) }
            else -> value.toString()
        }

    fun codePoints(text: String): List<String> {
        val points = ArrayList<String>(text.length)
        var index = 0
        while (index < text.length) {
            val char = text[index]
            if (char.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()) {
                points += text.substring(index, index + 2)
                index += 2
            } else {
                points += char.toString()
                index++
            }
        }
        return points
    }

    /** Case-insensitive, with runs of digits compared as numbers ("E2" before "E10"). */
    fun naturalCompare(left: String, right: String): Int {
        val leftParts = DIGIT_RUNS.findAll(left.lowercase()).map { it.value }.toList()
        val rightParts = DIGIT_RUNS.findAll(right.lowercase()).map { it.value }.toList()
        for (index in 0 until minOf(leftParts.size, rightParts.size)) {
            val a = leftParts[index]
            val b = rightParts[index]
            val order = if (a[0].isDigit() && b[0].isDigit()) {
                (a.toBigIntegerOrNullSafe()).compareTo(b.toBigIntegerOrNullSafe())
            } else {
                a.compareTo(b)
            }
            if (order != 0) return order
        }
        return leftParts.size.compareTo(rightParts.size)
    }

    private fun String.toBigIntegerOrNullSafe(): Double = toDoubleOrNull() ?: 0.0

    fun toJson(values: Map<String, Any?>, pretty: Boolean): String {
        val separator = if (pretty) ",\n  " else ","
        val body = values.entries
            .filter { it.value != null }
            .sortedBy { it.key }
            .joinToString(separator) { (key, value) -> "\"${escapeJson(key)}\":${if (pretty) " " else ""}${jsonValue(value)}" }
        return if (pretty) "{\n  $body\n}" else "{$body}"
    }

    private fun jsonValue(value: Any?): String =
        when (value) {
            null -> "null"
            is Boolean, is Long -> value.toString()
            is Double -> TemplateNumbers.plain(value)
            is List<*> -> value.joinToString(",", "[", "]") { jsonValue(it) }
            else -> "\"${escapeJson(value.toString())}\""
        }

    private fun escapeJson(text: String): String =
        buildString {
            text.forEach { char ->
                when (char) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(char)
                }
            }
        }
}

/** Number output as AIOStreams prints it (JavaScript's number formatting). */
internal object TemplateNumbers {
    enum class Rounding { TWO_DECIMALS, INTEGER, SMART }

    private val BYTE_UNITS_10 = listOf("B", "KB", "MB", "GB", "TB")
    private val BYTE_UNITS_2 = listOf("B", "KiB", "MiB", "GiB", "TiB")
    private val BIT_UNITS = listOf("bps", "Kbps", "Mbps", "Gbps", "Tbps")

    /** A double as JavaScript prints it: no ".0" on whole numbers. */
    fun plain(value: Double): String {
        if (value.isNaN() || value.isInfinite()) return value.toString()
        if (value == floor(value) && abs(value) < 1e15) return value.toLong().toString()
        val text = value.toString()
        return if ('E' in text) text else text
    }

    private fun roundTo(value: Double, decimals: Int): Double {
        val factor = 10.0.pow(decimals)
        return (value * factor).roundToLong() / factor
    }

    private fun unitIndex(value: Double, base: Double, max: Int): Int =
        floor(ln(value) / ln(base)).toInt().coerceIn(0, max)

    fun bytes(value: Double, base: Double, round: Boolean): String {
        if (value.isNaN() || value.isInfinite() || value <= 0.0) return "0 B"
        val units = if (base == 1024.0) BYTE_UNITS_2 else BYTE_UNITS_10
        val index = unitIndex(value, base, units.lastIndex)
        val scaled = value / base.pow(index)
        val shown = if (round) scaled.roundToLong().toDouble() else roundTo(scaled, 2)
        return "${plain(shown)} ${units[index]}"
    }

    fun smartBytes(value: Double, base: Double): String {
        if (value.isNaN() || value.isInfinite() || value <= 0.0) return "0 B"
        val units = if (base == 1024.0) BYTE_UNITS_2 else BYTE_UNITS_10
        val index = unitIndex(value, base, units.lastIndex)
        return "${plain(smart(value / base.pow(index)))} ${units[index]}"
    }

    fun bitrate(value: Double, mode: Rounding): String {
        if (value.isNaN() || value.isInfinite() || value <= 0.0) return "0 bps"
        val index = unitIndex(value, 1000.0, BIT_UNITS.lastIndex)
        val scaled = value / 1000.0.pow(index)
        val shown = when (mode) {
            Rounding.TWO_DECIMALS -> roundTo(scaled, 2)
            Rounding.INTEGER -> scaled.roundToLong().toDouble()
            Rounding.SMART -> smart(scaled)
        }
        return "${plain(shown)} ${BIT_UNITS[index]}"
    }

    private fun smart(value: Double): Double {
        val integerPart = floor(value)
        return when {
            integerPart >= 100 -> value.roundToLong().toDouble()
            integerPart >= 10 -> roundTo(value, 1)
            else -> roundTo(value, 2)
        }
    }

    /** `toLocaleString()` in en-US: thousands grouped with commas, up to three decimals. */
    fun comma(value: Double): String {
        if (value.isNaN() || value.isInfinite()) return plain(value)
        val size = abs(value)
        // In whole thousandths: subtracting the whole part as a double turned 1234.56 into 1,234.559.
        // Past 1e15 a double has no three decimals left to show.
        val thousandths = if (size < 1e15) (size * 1000).roundToLong() else 0L
        val whole = if (size < 1e15) thousandths / 1000 else size.toLong()
        val fraction = (thousandths % 1000).toString().padStart(3, '0').trimEnd('0')
        val grouped = whole.toString().reversed().chunked(3).joinToString(",").reversed()
        return (if (value < 0) "-" else "") + grouped + if (fraction.isEmpty()) "" else ".$fraction"
    }

    /** `::time` with no pattern: under 1000 is minutes, otherwise milliseconds. */
    fun duration(value: Double): String {
        val millis = when {
            value < 0 -> 0.0
            value < 1000 -> value * 60_000
            else -> value
        }
        val totalSeconds = (millis / 1000).toLong()
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return when {
            hours > 0 -> "${hours}h:${minutes}m:${seconds}s"
            seconds > 0 -> "${minutes}m:${seconds}s"
            else -> "${minutes}m"
        }
    }

    fun stars(value: Double, padded: Boolean): String {
        val full = floor(value / 20).toInt().coerceIn(0, 5)
        val half = if (value % 20 >= 10 && full < 5) 1 else 0
        val base = "★".repeat(full) + if (half == 1) "⯪" else ""
        return if (padded) base + "☆".repeat((5 - full - half).coerceAtLeast(0)) else base
    }
}

/** `::time('pattern')` and `::date('pattern')`. */
internal object TemplatePatterns {
    private val MONTHS = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December",
    )
    private val ISO_DATE = Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})")
    private val WEEKDAYS = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")

    fun duration(value: Double, pattern: String): String {
        val millis = when {
            value < 0 -> 0.0
            value < 1000 -> value * 60_000
            else -> value
        }
        val totalSeconds = (millis / 1000).toLong()
        val hasHours = "%H" in pattern || "%-H" in pattern
        val hasMinutes = "%M" in pattern || "%-M" in pattern
        val hours = totalSeconds / 3600
        val minutes = if (hasHours) (totalSeconds / 60) % 60 else totalSeconds / 60
        val seconds = if (hasHours || hasMinutes) totalSeconds % 60 else totalSeconds
        return render(pattern) { token ->
            when (token) {
                "H" -> hours.toString().padStart(2, '0') to hours
                "-H" -> hours.toString() to hours
                "M" -> minutes.toString().padStart(2, '0') to minutes
                "-M" -> minutes.toString() to minutes
                "S" -> seconds.toString().padStart(2, '0') to seconds
                "-S" -> seconds.toString() to seconds
                else -> null
            }
        }
    }

    fun date(value: String, pattern: String): String {
        val match = ISO_DATE.find(value) ?: return value
        val year = match.groupValues[1].toInt()
        val month = match.groupValues[2].toInt()
        val day = match.groupValues[3].toInt()
        if (month !in 1..12 || day < 1 || day > daysInMonth(year, month)) return value
        val weekday = dayOfWeek(year, month, day)
        return render(pattern) { token ->
            val text = when (token) {
                "Y" -> year.toString()
                "y" -> (year % 100).toString().padStart(2, '0')
                "m" -> month.toString().padStart(2, '0')
                "-m" -> month.toString()
                "d" -> day.toString().padStart(2, '0')
                "-d" -> day.toString()
                "o" -> "$day${ordinal(day)}"
                "B" -> MONTHS[month - 1]
                "b" -> MONTHS[month - 1].take(3)
                "A" -> WEEKDAYS[weekday]
                "a" -> WEEKDAYS[weekday].take(3)
                else -> null
            }
            text?.let { it to 1L }
        }
    }

    /**
     * `%X` and `%-X` tokens, `%%`, `%[`, `%]`, and `[...]` groups dropped when every token in them is
     * zero. [token] gives a token's text and its numeric value, or null when it is not a token.
     */
    private fun render(pattern: String, token: (String) -> Pair<String, Long>?): String {
        val stack = ArrayDeque<Pair<StringBuilder, Boolean>>()
        var out = StringBuilder()
        var anyNonZero = false
        var index = 0
        while (index < pattern.length) {
            val char = pattern[index]
            when {
                char == '%' && index + 1 < pattern.length -> {
                    val next = pattern[index + 1]
                    when (next) {
                        '%', '[', ']' -> {
                            out.append(next)
                            index += 2
                        }
                        else -> {
                            val name = if (next == '-' && index + 2 < pattern.length) "-${pattern[index + 2]}" else next.toString()
                            val result = token(name)
                            if (result == null) {
                                out.append('%').append(name)
                            } else {
                                out.append(result.first)
                                if (result.second != 0L) anyNonZero = true
                            }
                            index += 1 + name.length
                        }
                    }
                }
                char == '[' -> {
                    stack.addLast(out to anyNonZero)
                    out = StringBuilder()
                    anyNonZero = false
                    index++
                }
                char == ']' && stack.isNotEmpty() -> {
                    val (outer, outerNonZero) = stack.removeLast()
                    if (anyNonZero) outer.append(out)
                    out = outer
                    anyNonZero = outerNonZero || anyNonZero
                    index++
                }
                else -> {
                    out.append(char)
                    index++
                }
            }
        }
        while (stack.isNotEmpty()) {
            val (outer, outerNonZero) = stack.removeLast()
            outer.append('[').append(out)
            out = outer
            anyNonZero = outerNonZero || anyNonZero
        }
        return out.toString()
    }

    private fun ordinal(day: Int): String =
        when {
            day % 100 in 11..13 -> "th"
            day % 10 == 1 -> "st"
            day % 10 == 2 -> "nd"
            day % 10 == 3 -> "rd"
            else -> "th"
        }

    private fun daysInMonth(year: Int, month: Int): Int =
        when (month) {
            2 -> if ((year % 4 == 0 && year % 100 != 0) || year % 400 == 0) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }

    /** 0 = Sunday (Sakamoto's method). */
    private fun dayOfWeek(year: Int, month: Int, day: Int): Int {
        val offsets = intArrayOf(0, 3, 2, 5, 0, 3, 5, 1, 4, 6, 2, 4)
        val y = if (month < 3) year - 1 else year
        return (y + y / 4 - y / 100 + y / 400 + offsets[month - 1] + day) % 7
    }
}
