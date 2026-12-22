package io.github.jackwener.dsh.core.capability.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

/**
 * Pure, bounded data-transform AST for file_read's and file_write's `expr` mode.
 *
 * Design follows mature safe-expression paradigms: JSON is the AST (JsonLogic/JMESPath style),
 * compile once then evaluate (CEL style), no I/O, no variables/assignment, no user functions,
 * no recursion beyond the expression depth, no mutable state, and hard node/step/size limits.
 * Unknown operators, wrong arity and type errors fail closed with stable error codes.
 */
internal class TransformProgram private constructor(private val root: Expr) {
    fun eval(input: JsonElement): JsonElement = root.eval(EvalCtx(), input)

    companion object {
        const val MAX_NODES = 200
        const val MAX_DEPTH = 32
        const val MAX_STEPS = 100_000
        const val MAX_COLLECTION = 20_000
        const val MAX_STRING = 200_000
        const val MAX_INPUT_BYTES = 8L shl 20

        fun compile(json: JsonElement): TransformProgram {
            val state = CompileState()
            val root = compileExpr(json, 0, state)
            if (state.nodes > MAX_NODES) fail("transform_limit", "expression has more than $MAX_NODES nodes")
            return TransformProgram(root)
        }

        private fun compileExpr(el: JsonElement, depth: Int, state: CompileState): Expr {
            if (depth > MAX_DEPTH) fail("transform_limit", "expression nesting exceeds $MAX_DEPTH")
            state.nodes++
            if (state.nodes > MAX_NODES) fail("transform_limit", "expression has more than $MAX_NODES nodes")
            if (el !is JsonObject) {
                validateLiteral(el, 0)
                return Lit(el)
            }
            if (el.size != 1) fail("transform_syntax", "an expression object must contain exactly one operator key")
            val (op, arg) = el.entries.single()
            fun args(vararg arities: Int): JsonArray {
                val a = arg as? JsonArray ?: fail("transform_syntax", "'$op' expects an array of arguments")
                if (arities.isEmpty() || a.size !in arities) {
                    fail("transform_syntax", "'$op' expects ${arities.joinToString(" or ")} argument(s), got ${a.size}")
                }
                return a
            }
            fun sub(e: JsonElement) = compileExpr(e, depth + 1, state)
            return when (op) {
                "lit" -> { validateLiteral(arg, 0); Lit(arg) }
                "path" -> {
                    val a = arg as? JsonArray ?: fail("transform_syntax", "'path' expects an array of keys/indices")
                    if (a.size > MAX_DEPTH) fail("transform_limit", "'path' has more than $MAX_DEPTH keys")
                    val keys = a.map { k ->
                        val p = k as? JsonPrimitive ?: fail("transform_syntax", "'path' keys must be strings or integers")
                        when {
                            p.isString -> {
                                if (p.content.length > MAX_STRING) fail("transform_limit", "'path' key exceeds $MAX_STRING characters")
                                PathKey.Str(p.content)
                            }
                            p.intOrNull != null -> PathKey.Idx(p.intOrNull!!)
                            else -> fail("transform_syntax", "'path' indices must be integers or string keys")
                        }
                    }
                    PathExpr(keys)
                }
                "get" -> {
                    val a = args(2)
                    GetExpr(sub(a[0]), sub(a[1]))
                }
                "map" -> {
                    val a = args(2)
                    MapExpr(sub(a[0]), sub(a[1]))
                }
                "filter" -> {
                    val a = args(2)
                    FilterExpr(sub(a[0]), sub(a[1]))
                }
                "all", "some" -> {
                    val a = args(2)
                    QuantifierExpr(op == "all", sub(a[0]), sub(a[1]))
                }
                "slice" -> {
                    val a = args(2, 3)
                    SliceExpr(sub(a[0]), sub(a[1]), if (a.size == 3) sub(a[2]) else null)
                }
                "object" -> {
                    val o = arg as? JsonObject ?: fail("transform_syntax", "'object' expects an object of key -> expression")
                    if (o.size > MAX_COLLECTION) fail("transform_limit", "'object' has too many entries")
                    ObjectExpr(o.mapValues { (_, v) -> sub(v) })
                }
                "array" -> {
                    val a = arg as? JsonArray ?: fail("transform_syntax", "'array' expects an array of expressions")
                    if (a.size > MAX_COLLECTION) fail("transform_limit", "'array' has too many entries")
                    ArrayExpr(a.map(::sub))
                }
                "if" -> {
                    val a = args(3)
                    IfExpr(sub(a[0]), sub(a[1]), sub(a[2]))
                }
                "coalesce" -> {
                    val a = arg as? JsonArray ?: fail("transform_syntax", "'coalesce' expects a non-empty array")
                    if (a.isEmpty()) fail("transform_syntax", "'coalesce' expects at least one argument")
                    CoalesceExpr(a.map(::sub))
                }
                "and", "or" -> {
                    val a = arg as? JsonArray ?: fail("transform_syntax", "'$op' expects an array of boolean expressions")
                    if (a.isEmpty()) fail("transform_syntax", "'$op' expects at least one argument")
                    LogicExpr(op == "and", a.map(::sub))
                }
                "not", "lower", "upper", "trim", "length", "keys", "values", "sum", "unique", "min", "max", "avg",
                "type", "to_number", "to_string", "reverse", "flatten" -> {
                    val a = args(1)
                    UnaryExpr(op, sub(a[0]))
                }
                "add", "mul" -> {
                    val a = arg as? JsonArray ?: fail("transform_syntax", "'$op' expects an array of numbers")
                    if (a.size < 2) fail("transform_syntax", "'$op' expects at least two arguments")
                    ArithExpr(op, a.map(::sub))
                }
                "sub", "div", "mod" -> {
                    val a = args(2)
                    ArithExpr(op, a.map(::sub))
                }
                "sort" -> {
                    val a = args(1, 1, 2)
                    SortExpr(sub(a[0]), if (a.size == 2) sub(a[1]) else null)
                }
                "concat" -> {
                    val a = arg as? JsonArray ?: fail("transform_syntax", "'concat' expects an array of strings")
                    if (a.size < 2) fail("transform_syntax", "'concat' expects at least two arguments")
                    BinaryNStrExpr(op, a.map(::sub))
                }
                "replace" -> {
                    val a = args(3)
                    ReplaceExpr(sub(a[0]), sub(a[1]), sub(a[2]))
                }
                "split", "join", "contains", "startsWith", "endsWith", "eq", "ne", "lt", "le", "gt", "ge", "has" -> {
                    val a = args(2)
                    BinaryExpr(op, sub(a[0]), sub(a[1]))
                }
                else -> fail("transform_unknown_op", "unknown transform operator '$op'")
            }
        }

        private fun validateLiteral(el: JsonElement, depth: Int) {
            if (depth > MAX_DEPTH) fail("transform_limit", "literal nesting exceeds $MAX_DEPTH")
            when (el) {
                is JsonPrimitive -> if (el.isString && el.content.length > MAX_STRING) {
                    fail("transform_limit", "string literal exceeds $MAX_STRING characters")
                }
                is JsonArray -> {
                    if (el.size > MAX_COLLECTION) fail("transform_limit", "literal array exceeds $MAX_COLLECTION items")
                    el.forEach { validateLiteral(it, depth + 1) }
                }
                is JsonObject -> {
                    if (el.size > MAX_COLLECTION) fail("transform_limit", "literal object exceeds $MAX_COLLECTION entries")
                    el.values.forEach { validateLiteral(it, depth + 1) }
                }
                else -> {}
            }
        }
    }
}

private class CompileState(var nodes: Int = 0)

private fun fail(code: String, message: String): Nothing = throw TransformException(code, message)

private class EvalCtx {
    private var steps = 0
    fun tick() {
        if (++steps > TransformProgram.MAX_STEPS) fail("transform_limit", "expression exceeded ${TransformProgram.MAX_STEPS} evaluation steps")
    }
}

private sealed interface PathKey {
    data class Str(val key: String) : PathKey
    data class Idx(val index: Int) : PathKey
}

private sealed interface Expr {
    fun eval(ctx: EvalCtx, current: JsonElement): JsonElement
}

private data class Lit(val value: JsonElement) : Expr {
    override fun eval(ctx: EvalCtx, current: JsonElement): JsonElement {
        ctx.tick()
        return value
    }
}

private data class PathExpr(val keys: List<PathKey>) : Expr {
    override fun eval(ctx: EvalCtx, current: JsonElement): JsonElement {
        ctx.tick()
        var cur = current
        for (k in keys) {
            ctx.tick()
            cur = step(cur, k) ?: return JsonNull
        }
        return cur
    }
}

private data class GetExpr(val target: Expr, val key: Expr) : Expr {
    override fun eval(ctx: EvalCtx, current: JsonElement): JsonElement {
        ctx.tick()
        val t = target.eval(ctx, current)
        val k = key.eval(ctx, current)
        val p = k as? JsonPrimitive ?: fail("transform_type", "get key must be a string or integer")
        val pathKey = when {
            p.isString -> PathKey.Str(p.content)
            p.intOrNull != null -> {
                val n = p.intOrNull!!
                if (n < 0) {
                    val arr = t as? JsonArray ?: return JsonNull
                    return arr.getOrNull(arr.size + n) ?: JsonNull
                }
                PathKey.Idx(n)
            }
            else -> fail("transform_type", "get key must be a string or integer")
        }
        return step(t, pathKey) ?: JsonNull
    }
}

private fun step(value: JsonElement, key: PathKey): JsonElement? = when (key) {
    is PathKey.Str -> (value as? JsonObject)?.get(key.key)
    is PathKey.Idx -> (value as? JsonArray)?.let { arr ->
        val i = if (key.index < 0) arr.size + key.index else key.index
        arr.getOrNull(i)
    }
}

private data class MapExpr(val source: Expr, val item: Expr) : Expr {
    override fun eval(ctx: EvalCtx, current: JsonElement): JsonElement {
        ctx.tick()
        val arr = source.eval(ctx, current) as? JsonArray ?: fail("transform_type", "map source must be an array")
        if (arr.size > TransformProgram.MAX_COLLECTION) fail("transform_limit", "map source has more than ${TransformProgram.MAX_COLLECTION} items")
        return buildJsonArray {
            for (item in arr) {
                ctx.tick()
                add(this@MapExpr.item.eval(ctx, item))
            }
        }
    }
}

private data class FilterExpr(val source: Expr, val cond: Expr) : Expr {
    override fun eval(ctx: EvalCtx, current: JsonElement): JsonElement {
        ctx.tick()
        val arr = source.eval(ctx, current) as? JsonArray ?: fail("transform_type", "filter source must be an array")
        if (arr.size > TransformProgram.MAX_COLLECTION) fail("transform_limit", "filter source has more than ${TransformProgram.MAX_COLLECTION} items")
        return buildJsonArray {
            for (item in arr) {
                ctx.tick()
                if (boolOf(cond.eval(ctx, item))) add(item)
            }
        }
    }
}

private data class QuantifierExpr(val all: Boolean, val source: Expr, val cond: Expr) : Expr {
    override fun eval(ctx: EvalCtx, current: JsonElement): JsonElement {
        ctx.tick()
        val arr = source.eval(ctx, current) as? JsonArray ?: fail("transform_type", "all/some source must be an array")
        if (arr.size > TransformProgram.MAX_COLLECTION) fail("transform_limit", "all/some source too large")
        for (item in arr) {
            ctx.tick()
            val ok = boolOf(cond.eval(ctx, item))
            if (all && !ok) return JsonPrimitive(false)
            if (!all && ok) return JsonPrimitive(true)
        }
        return JsonPrimitive(all)
    }
}

private data class SliceExpr(val value: Expr, val start: Expr, val end: Expr?) : Expr {
    override fun eval(ctx: EvalCtx, current: JsonElement): JsonElement {
        ctx.tick()
        val v = value.eval(ctx, current)
        val size = when (v) {
            is JsonArray -> {
                if (v.size > TransformProgram.MAX_COLLECTION) fail("transform_limit", "slice input too large")
                v.size
            }
            is JsonPrimitive -> if (v.isString) boundedStr(v).length else fail("transform_type", "slice expects a string or array")
            else -> fail("transform_type", "slice expects a string or array")
        }
        var a = intOf(start.eval(ctx, current))
        var b = intOf(end?.eval(ctx, current) ?: JsonPrimitive(size))
        if (a < 0) a += size
        if (b < 0) b += size
        a = a.coerceIn(0, size)
        b = b.coerceIn(0, size)
        if (b < a) b = a
        return when (v) {
            is JsonArray -> JsonArray(v.subList(a, b))
            is JsonPrimitive -> JsonPrimitive(boundedStr(v).substring(a, b))
            else -> fail("transform_type", "slice expects a string or array")
        }
    }
}

private data class ArithExpr(val op: String, val args: List<Expr>) : Expr {
    override fun eval(ctx: EvalCtx, current: JsonElement): JsonElement {
        ctx.tick()
        val nums = args.map { ctx.tick(); numOf(it.eval(ctx, current)) }
        val out = when (op) {
            "add" -> nums.sum()
            "mul" -> nums.reduce { a, b -> a * b }
            "sub" -> nums[0] - nums[1]
            "div" -> {
                if (nums[1] == 0.0) fail("transform_value", "division by zero")
                nums[0] / nums[1]
            }
            "mod" -> {
                if (nums[1] == 0.0) fail("transform_value", "modulo by zero")
                nums[0] % nums[1]
            }
            else -> fail("transform_unknown_op", "unknown arithmetic operator '$op'")
        }
        if (!out.isFinite()) fail("transform_value", "numeric result is not finite")
        return JsonPrimitive(number(out))
    }
}

private data class ObjectExpr(val fields: Map<String, Expr>) : Expr {
    override fun eval(ctx: EvalCtx, current: JsonElement): JsonElement {
        ctx.tick()
        return buildJsonObject {
            for ((k, v) in fields) {
                ctx.tick()
                put(k, v.eval(ctx, current))
            }
        }
    }
}

private data class ArrayExpr(val items: List<Expr>) : Expr {
    override fun eval(ctx: EvalCtx, current: JsonElement): JsonElement {
        ctx.tick()
        return buildJsonArray {
            for (e in items) {
                ctx.tick()
                add(e.eval(ctx, current))
            }
        }
    }
}

private data class IfExpr(val cond: Expr, val yes: Expr, val no: Expr) : Expr {
    override fun eval(ctx: EvalCtx, current: JsonElement): JsonElement {
        ctx.tick()
        return if (boolOf(cond.eval(ctx, current))) yes.eval(ctx, current) else no.eval(ctx, current)
    }
}

private data class CoalesceExpr(val args: List<Expr>) : Expr {
    override fun eval(ctx: EvalCtx, current: JsonElement): JsonElement {
        ctx.tick()
        for (e in args) {
            val v = e.eval(ctx, current)
            if (v !is JsonNull) return v
        }
        return JsonNull
    }
}

private data class LogicExpr(val and: Boolean, val args: List<Expr>) : Expr {
    override fun eval(ctx: EvalCtx, current: JsonElement): JsonElement {
        ctx.tick()
        if (and) {
            for (e in args) if (!boolOf(e.eval(ctx, current))) return JsonPrimitive(false)
            return JsonPrimitive(true)
        }
        for (e in args) if (boolOf(e.eval(ctx, current))) return JsonPrimitive(true)
        return JsonPrimitive(false)
    }
}

private data class UnaryExpr(val op: String, val arg: Expr) : Expr {
    override fun eval(ctx: EvalCtx, current: JsonElement): JsonElement {
        ctx.tick()
        val v = arg.eval(ctx, current)
        return when (op) {
            "not" -> JsonPrimitive(!boolOf(v))
            "lower" -> JsonPrimitive(boundedStr(v).lowercase(Locale.ROOT))
            "upper" -> JsonPrimitive(boundedStr(v).uppercase(Locale.ROOT))
            "trim" -> JsonPrimitive(boundedStr(v).trim())
            "length" -> JsonPrimitive(lengthOf(v))
            "keys" -> {
                val o = v as? JsonObject ?: fail("transform_type", "keys expects an object")
                JsonArray(o.keys.map { JsonPrimitive(it) })
            }
            "values" -> {
                val o = v as? JsonObject ?: fail("transform_type", "values expects an object")
                JsonArray(o.values.toList())
            }
            "sum" -> {
                val a = v as? JsonArray ?: fail("transform_type", "sum expects an array")
                if (a.size > TransformProgram.MAX_COLLECTION) fail("transform_limit", "sum input too large")
                var total = 0.0
                for (el in a) { ctx.tick(); total += numOf(el) }
                if (!total.isFinite()) fail("transform_type", "sum result is not finite")
                JsonPrimitive(number(total))
            }
            "min", "max", "avg" -> {
                val a = v as? JsonArray ?: fail("transform_type", "$op expects an array")
                if (a.size > TransformProgram.MAX_COLLECTION) fail("transform_limit", "$op input too large")
                if (a.isEmpty()) return JsonNull
                val allNumbers = a.all { it is JsonPrimitive && !it.isString && it.doubleOrNull != null }
                if (op == "avg" || allNumbers) {
                    val nums = ArrayList<Double>(a.size)
                    for (el in a) { ctx.tick(); nums += numOf(el) }
                    val out = when (op) {
                        "avg" -> nums.sum() / nums.size
                        "max" -> nums.maxOrNull()!!
                        else -> nums.minOrNull()!!
                    }
                    if (!out.isFinite()) fail("transform_value", "$op result is not finite")
                    return JsonPrimitive(number(out))
                }
                val strings = a.map { ctx.tick(); boundedStr(it) }
                JsonPrimitive(if (op == "max") strings.maxOrNull()!! else strings.minOrNull()!!)
            }
            "type" -> JsonPrimitive(typeName(v))
            "to_number" -> {
                val d = when {
                    v is JsonPrimitive && !v.isString -> numOf(v)
                    v is JsonPrimitive && v.isString -> v.content.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
                        ?: fail("transform_type", "'${v.content.take(40)}' is not a number")
                    else -> fail("transform_type", "to_number expects a number or numeric string")
                }
                JsonPrimitive(number(d))
            }
            "to_string" -> {
                val s = if (v is JsonNull) "null" else if (v is JsonPrimitive) v.content else v.toString()
                if (s.length > TransformProgram.MAX_STRING) fail("transform_limit", "string result exceeds ${TransformProgram.MAX_STRING} characters")
                JsonPrimitive(s)
            }
            "reverse" -> when (v) {
                is JsonArray -> JsonArray(v.reversed())
                is JsonPrimitive -> if (v.isString) JsonPrimitive(boundedStr(v).reversed())
                else fail("transform_type", "reverse expects a string or array")
                else -> fail("transform_type", "reverse expects a string or array")
            }
            "flatten" -> {
                val a = v as? JsonArray ?: fail("transform_type", "flatten expects an array")
                if (a.size > TransformProgram.MAX_COLLECTION) fail("transform_limit", "flatten input too large")
                val out = ArrayList<JsonElement>()
                for (el in a) {
                    ctx.tick()
                    if (el is JsonArray) {
                        if (out.size + el.size > TransformProgram.MAX_COLLECTION) fail("transform_limit", "flatten result too large")
                        out.addAll(el)
                    } else out.add(el)
                }
                JsonArray(out)
            }
            "unique" -> {
                val a = v as? JsonArray ?: fail("transform_type", "unique expects an array")
                if (a.size > TransformProgram.MAX_COLLECTION) fail("transform_limit", "unique input too large")
                val seen = LinkedHashMap<String, JsonElement>()
                for (el in a) {
                    ctx.tick()
                    val k = canonicalJson(el)
                    if (k !in seen) seen[k] = el
                }
                JsonArray(seen.values.toList())
            }
            else -> fail("transform_unknown_op", "unknown transform operator '$op'")
        }
    }
}

private data class SortExpr(val source: Expr, val key: Expr?) : Expr {
    override fun eval(ctx: EvalCtx, current: JsonElement): JsonElement {
        ctx.tick()
        val a = source.eval(ctx, current) as? JsonArray ?: fail("transform_type", "sort expects an array")
        if (a.size > TransformProgram.MAX_COLLECTION) fail("transform_limit", "sort input too large")
        val keyed = a.map { item ->
            ctx.tick()
            item to (if (key == null) item else key.eval(ctx, item))
        }
        val sorted = keyed.sortedWith(Comparator { x, y -> compareJson(x.second, y.second) })
        return JsonArray(sorted.map { it.first })
    }
}

private data class BinaryNStrExpr(val op: String, val args: List<Expr>) : Expr {
    override fun eval(ctx: EvalCtx, current: JsonElement): JsonElement {
        ctx.tick()
        val sb = StringBuilder()
        for (e in args) {
            val s = boundedStr(e.eval(ctx, current))
            if (sb.length + s.length > TransformProgram.MAX_STRING) fail("transform_limit", "string result exceeds ${TransformProgram.MAX_STRING} characters")
            sb.append(s)
        }
        return JsonPrimitive(sb.toString())
    }
}

private data class ReplaceExpr(val text: Expr, val old: Expr, val new: Expr) : Expr {
    override fun eval(ctx: EvalCtx, current: JsonElement): JsonElement {
        ctx.tick()
        val s = boundedStr(text.eval(ctx, current))
        val o = strOf(old.eval(ctx, current))
        if (o.isEmpty()) fail("transform_type", "replace old text must not be empty")
        val n = boundedStr(new.eval(ctx, current))
        var count = 0
        var from = 0
        while (true) {
            val i = s.indexOf(o, from)
            if (i < 0) break
            count++
            from = i + o.length
        }
        val projected = s.length.toLong() + count.toLong() * (n.length - o.length)
        if (projected > TransformProgram.MAX_STRING) fail("transform_limit", "string result exceeds ${TransformProgram.MAX_STRING} characters")
        val out = s.replace(o, n)
        return JsonPrimitive(out)
    }
}

private data class BinaryExpr(val op: String, val a: Expr, val b: Expr) : Expr {
    override fun eval(ctx: EvalCtx, current: JsonElement): JsonElement {
        ctx.tick()
        val x = a.eval(ctx, current)
        val y = b.eval(ctx, current)
        return when (op) {
            "eq" -> JsonPrimitive(jsonEquals(x, y))
            "ne" -> JsonPrimitive(!jsonEquals(x, y))
            "lt" -> JsonPrimitive(compareScalar(x, y) < 0)
            "le" -> JsonPrimitive(compareScalar(x, y) <= 0)
            "gt" -> JsonPrimitive(compareScalar(x, y) > 0)
            "ge" -> JsonPrimitive(compareScalar(x, y) >= 0)
            "has" -> {
                val o = x as? JsonObject ?: fail("transform_type", "has expects an object")
                val k = strOf(y)
                JsonPrimitive(o.containsKey(k))
            }
            "split" -> {
                val sep = boundedStr(y)
                if (sep.isEmpty()) fail("transform_type", "split separator must not be empty")
                val parts = boundedStr(x).split(sep)
                if (parts.size > TransformProgram.MAX_COLLECTION) fail("transform_limit", "split produced too many items")
                JsonArray(parts.map { JsonPrimitive(it) })
            }
            "join" -> {
                val arr = x as? JsonArray ?: fail("transform_type", "join expects an array")
                if (arr.size > TransformProgram.MAX_COLLECTION) fail("transform_limit", "join input too large")
                val sep = boundedStr(y)
                val sb = StringBuilder()
                for ((i, el) in arr.withIndex()) {
                    ctx.tick()
                    if (i > 0) sb.append(sep)
                    sb.append(boundedStr(el))
                    if (sb.length > TransformProgram.MAX_STRING) fail("transform_limit", "string result exceeds ${TransformProgram.MAX_STRING} characters")
                }
                JsonPrimitive(sb.toString())
            }
            "contains" -> {
                when (x) {
                    is JsonPrimitive -> if (x.isString) JsonPrimitive(boundedStr(x).contains(boundedStr(y)))
                    else fail("transform_type", "contains expects a string or array")
                    is JsonArray -> JsonPrimitive(x.any { jsonEquals(it, y) })
                    else -> fail("transform_type", "contains expects a string or array")
                }
            }
            "startsWith" -> JsonPrimitive(boundedStr(x).startsWith(boundedStr(y)))
            "endsWith" -> JsonPrimitive(boundedStr(x).endsWith(boundedStr(y)))
            else -> fail("transform_unknown_op", "unknown transform operator '$op'")
        }
    }
}

private fun boolOf(v: JsonElement): Boolean {
    if (v is JsonPrimitive && !v.isString) return v.booleanOrNull ?: fail("transform_type", "expected boolean, got '${v.content}'")
    fail("transform_type", "expected boolean, got ${typeName(v)}")
}

private fun strOf(v: JsonElement): String =
    if (v is JsonPrimitive && v.isString) v.content else fail("transform_type", "expected string, got ${typeName(v)}")

private fun boundedStr(v: JsonElement): String {
    val s = strOf(v)
    if (s.length > TransformProgram.MAX_STRING) fail("transform_limit", "string input exceeds ${TransformProgram.MAX_STRING} characters")
    return s
}

private fun numOf(v: JsonElement): Double {
    if (v is JsonPrimitive && !v.isString) {
        val d = v.doubleOrNull
        if (d != null && d.isFinite()) return d
    }
    fail("transform_type", "expected finite number, got ${typeName(v)}")
}

private fun intOf(v: JsonElement): Int {
    val d = numOf(v)
    if (abs(d) > Int.MAX_VALUE.toDouble() || d != floor(d)) fail("transform_type", "expected integer, got $d")
    return d.toInt()
}

private fun number(d: Double): Number = if (abs(d) <= 9_007_199_254_740_992.0 && d == floor(d)) d.toLong() else d

private fun lengthOf(v: JsonElement): Int = when (v) {
    is JsonPrimitive -> if (v.isString) v.content.length else fail("transform_type", "length expects a string, array or object")
    is JsonArray -> v.size
    is JsonObject -> v.size
    else -> fail("transform_type", "length expects a string, array or object")
}

private fun typeName(v: JsonElement): String = when (v) {
    is JsonNull -> "null"
    is JsonArray -> "array"
    is JsonObject -> "object"
    is JsonPrimitive -> if (v.isString) "string" else if (v.booleanOrNull != null) "boolean" else "number"
}

private fun jsonEquals(a: JsonElement, b: JsonElement): Boolean {
    if (a is JsonNull || b is JsonNull) return a is JsonNull && b is JsonNull
    if (a is JsonArray && b is JsonArray) return a.size == b.size && a.indices.all { jsonEquals(a[it], b[it]) }
    if (a is JsonObject && b is JsonObject) return a.keys == b.keys && a.keys.all { jsonEquals(a[it]!!, b[it]!!) }
    if (a is JsonPrimitive && b is JsonPrimitive) {
        if (a.isString || b.isString) return a.isString && b.isString && a.content == b.content
        val an = a.content.toBigDecimalOrNull()
        val bn = b.content.toBigDecimalOrNull()
        if (an != null && bn != null) return an.compareTo(bn) == 0
        return a.content == b.content
    }
    return false
}

private fun compareScalar(a: JsonElement, b: JsonElement): Int {
    if (a is JsonPrimitive && !a.isString && b is JsonPrimitive && !b.isString) {
        val an = a.content.toBigDecimalOrNull()
        val bn = b.content.toBigDecimalOrNull()
        if (an != null && bn != null) return an.compareTo(bn)
    }
    if (a is JsonPrimitive && a.isString && b is JsonPrimitive && b.isString) {
        return a.content.compareTo(b.content)
    }
    fail("transform_type", "comparison expects two numbers or two strings")
}

private fun canonicalJson(v: JsonElement): String = when (v) {
    is JsonNull -> "null"
    is JsonPrimitive -> if (v.isString) "s${v.content.length}:${v.content}"
        else "n${v.content.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString() ?: v.content}"
    is JsonArray -> "a${v.size}:" + v.joinToString(",") { canonicalJson(it) }
    is JsonObject -> "o${v.size}:" + v.keys.sorted().joinToString(",") { k -> "${k.length}:$k=${canonicalJson(v[k]!!)}" }
}

private fun compareJson(a: JsonElement, b: JsonElement): Int {
    fun rank(v: JsonElement): Int = when (v) {
        is JsonNull -> 0
        is JsonPrimitive -> when {
            v.isString -> 3
            v.booleanOrNull != null -> 1
            else -> 2
        }
        else -> fail("transform_type", "sort keys must be null, boolean, number or string")
    }
    val ra = rank(a); val rb = rank(b)
    if (ra != rb) return ra.compareTo(rb)
    return when (ra) {
        0 -> 0
        1 -> boolOf(a).compareTo(boolOf(b))
        2 -> numOf(a).compareTo(numOf(b))
        3 -> strOf(a).compareTo(strOf(b))
        else -> 0
    }
}
