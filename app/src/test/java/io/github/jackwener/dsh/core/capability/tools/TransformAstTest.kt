package io.github.jackwener.dsh.core.capability.tools

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class TransformAstTest {
    private fun json(s: String): JsonElement = Json.parseToJsonElement(s)
    private fun eval(expr: String, input: String): String {
        val out = TransformProgram.compile(json(expr)).eval(json(input))
        return if (out is JsonPrimitive && out.isString) out.content else out.toString()
    }
    private fun failure(block: () -> Unit): TransformException {
        try { block() } catch (e: TransformException) { return e }
        throw AssertionError("expected TransformException")
    }

    @Test fun `path map filter object build a projection`() {
        val input = """{"items":[{"name":"a","qty":2},{"name":"b","qty":0},{"name":"c","qty":3}]}"""
        val expr = """{"object":{"names":{"map":[{"filter":[{"path":["items"]},{"gt":[{"path":["qty"]},0]}]},{"path":["name"]}]},"total":{"sum":[{"map":[{"path":["items"]},{"path":["qty"]}]}]}}}"""
        assertEquals("""{"names":["a","c"],"total":5}""", eval(expr, input))
    }

    @Test fun `dynamic get, index, coalesce, if and logic are pure and lazy`() {
        val input = """{"a":{"b":7},"list":[10,20,30]}"""
        assertEquals("7", eval("""{"get":[{"path":["a"]},"b"]}""", input))
        assertEquals("20", eval("""{"path":["list",1]}""", input))
        assertEquals("30", eval("""{"path":["list",-1]}""", input))
        assertEquals("20", eval("""{"get":[{"path":["list"]},1]}""", input))
        assertEquals("fallback", eval("""{"coalesce":[{"path":["missing"]},{"lit":"fallback"}]}""", input))
        assertEquals("yes", eval("""{"if":[{"eq":[{"path":["a","b"]},7]},"yes",{"path":["missing","boom"]}]}""", input))
        assertEquals("false", eval("""{"and":[{"eq":[1,2]},{"path":["missing","boom"]}]}""", input))
    }

    @Test fun `string, aggregate and sorting operators`() {
        val input = """{"words":["b","a","b"],"text":"  Hello,World  "}"""
        assertEquals("a|b", eval("""{"join":[{"unique":[{"sort":[{"path":["words"]}]}]},"|"]}""", input))
        assertEquals("hello,world", eval("""{"lower":[{"replace":[{"trim":[{"path":["text"]}]},"Hello","hello"]}]}""", input))
        assertEquals("3", eval("""{"length":[{"path":["words"]}]}""", input))
        assertEquals("true", eval("""{"contains":[{"path":["words"]},"a"]}""", input))
        assertEquals("true", eval("""{"startsWith":[{"trim":[{"path":["text"]}]},"Hello"]}""", input))
        assertEquals("""["a","b","b"]""", eval("""{"split":[{"join":[{"sort":[{"path":["words"]}]},","]},","]}""", input))
    }

    @Test fun `added arithmetic, quantifiers, slices and conversions support CSV-style strings`() {
        val input = """{"nums":[1,2,3],"rows":[{"qty":"2"},{"qty":"3"}],"nested":[1,[2,3]],"o":{"x":1}}"""
        assertEquals("true", eval("""{"all":[{"path":["nums"]},{"gt":[{"path":[]},0]}]}""", input))
        assertEquals("true", eval("""{"some":[{"path":["nums"]},{"gt":[{"path":[]},2]}]}""", input))
        assertEquals("1", eval("""{"min":[{"path":["nums"]}]}""", input))
        assertEquals("3", eval("""{"max":[{"path":["nums"]}]}""", input))
        assertEquals("2", eval("""{"avg":[{"path":["nums"]}]}""", input))
        assertEquals("5", eval("""{"sum":[{"map":[{"path":["rows"]},{"to_number":[{"path":["qty"]}]}]}]}""", input))
        assertEquals("6", eval("""{"add":[1,2,3]}""", input))
        assertEquals("3", eval("""{"sub":[5,2]}""", input))
        assertEquals("6", eval("""{"mul":[2,3]}""", input))
        assertEquals("2.5", eval("""{"div":[5,2]}""", input))
        assertEquals("1", eval("""{"mod":[5,2]}""", input))
        assertEquals("bcd", eval("""{"slice":["abcdef",1,4]}""", input))
        assertEquals("[3,2,1]", eval("""{"reverse":[{"path":["nums"]}]}""", input))
        assertEquals("[1,2,3]", eval("""{"flatten":[{"path":["nested"]}]}""", input))
        assertEquals("true", eval("""{"has":[{"path":["o"]},"x"]}""", input))
        assertEquals("object", eval("""{"type":[{"path":["o"]}]}""", input))
        assertEquals("12", eval("""{"to_string":[12]}""", input))
        assertEquals("2.5", eval("""{"to_number":["2.5"]}""", input))
        assertEquals("a", eval("""{"min":[{"array":["b","a"]}]}""", input))
        assertEquals("b", eval("""{"max":[{"array":["b","a"]}]}""", input))
        assertEquals("true", eval("""{"lt":["a","b"]}""", input))
    }

    @Test fun `unknown operator, wrong arity and type errors fail closed`() {
        val e1 = failure { TransformProgram.compile(json("""{"exec":"ls"}""")) }
        assertEquals("transform_unknown_op", e1.code)
        val e2 = failure { TransformProgram.compile(json("""{"map":[{"path":["a"]}]}""")) }
        assertEquals("transform_syntax", e2.code)
        val e3 = failure {
            TransformProgram.compile(json("""{"gt":[{"path":["a"]},1]}""")).eval(json("""{"a":"x"}"""))
        }
        assertEquals("transform_type", e3.code)
        val e4 = failure {
            TransformProgram.compile(json("""{"div":[1,0]}""")).eval(json("{}"))
        }
        assertEquals("transform_value", e4.code)
    }

    @Test fun `node depth and collection limits are enforced`() {
        val deep = "{\"not\":[".repeat(TransformProgram.MAX_DEPTH + 1) + "true" + "]}".repeat(TransformProgram.MAX_DEPTH + 1)
        val e = failure { TransformProgram.compile(json(deep)) }
        assertEquals("transform_limit", e.code)
        val big = (0..TransformProgram.MAX_COLLECTION).joinToString(",", "[", "]")
        val e2 = failure {
            TransformProgram.compile(json("""{"map":[{"path":[]},1]}""")).eval(json(big))
        }
        assertEquals("transform_limit", e2.code)
    }

    @Test fun `csv parser handles quotes, commas, newlines and headers`() {
        val csv = "name,note\r\n\"a,b\",\"line1\nline2\"\r\nc,\"say \"\"hi\"\"\"\r\n"
        val parsed = StructuredData.decodeCsv(csv)
        assertEquals(
            json("""[{"name":"a,b","note":"line1\nline2"},{"name":"c","note":"say \"hi\""}]"""),
            parsed,
        )
        val bad = failure { StructuredData.decodeCsv("a,b\n\"unterminated") }
        assertEquals("invalid_input", bad.code)
    }

    @Test fun `decode supports json lines and text formats`() {
        assertEquals(json("""{"a":1}"""), StructuredData.decode("""{"a":1}""", "json"))
        assertEquals(json("""["a","b"]"""), StructuredData.decode("a\nb\n", "lines"))
        assertEquals(JsonPrimitive("raw"), StructuredData.decode("raw", "text"))
        val e = failure { StructuredData.decode("{bad", "json") }
        assertEquals("invalid_input", e.code)
    }
}
