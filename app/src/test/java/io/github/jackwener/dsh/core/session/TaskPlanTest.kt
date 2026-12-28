package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.capability.ToolDescriptor
import io.github.jackwener.dsh.core.model.Risk
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A task plan is the only rung where one card mints several task-scoped predicates: it never
 * widens the per-tool guard ([ApprovalPolicy.grantableTool]), only accepts the canonical resource
 * forms a call derives, and refuses what always asks per call.
 */
class TaskPlanTest {
    private val root = "/storage/emulated/0"

    private fun tools(): Map<String, ToolDescriptor> = listOf(
        ToolDescriptor("file_write", "files", "", JsonObject(emptyMap()), Risk.write, false, finalitySink = true, preflightVerifiable = true),
        ToolDescriptor("file_mkdir", "files", "", JsonObject(emptyMap()), Risk.write, false, finalitySink = true, preflightVerifiable = true),
        ToolDescriptor("archive_create", "files", "", JsonObject(emptyMap()), Risk.write, false, finalitySink = true, preflightVerifiable = true),
        ToolDescriptor("archive_extract", "files", "", JsonObject(emptyMap()), Risk.write, false, finalitySink = true, preflightVerifiable = true),
        ToolDescriptor("file_move", "files", "", JsonObject(emptyMap()), Risk.write, false, finalitySink = true, preflightVerifiable = true),
        ToolDescriptor("file_delete", "files", "", JsonObject(emptyMap()), Risk.dangerous, false, finalitySink = true),
        ToolDescriptor("browser_open", "web", "", JsonObject(emptyMap()), Risk.read, false, finalitySink = true, preflightVerifiable = true),
        ToolDescriptor("app_launch", "app", "", JsonObject(emptyMap()), Risk.write, false, finalitySink = true, preflightVerifiable = true),
        ToolDescriptor("app_send_intent", "app", "", JsonObject(emptyMap()), Risk.write, false, finalitySink = true, preflightVerifiable = true),
        ToolDescriptor("bash", "shell", "", JsonObject(emptyMap()), Risk.write, false, finalitySink = false),
        ToolDescriptor("rule_create", "rule", "", JsonObject(emptyMap()), Risk.dangerous, false, finalitySink = true),
        ToolDescriptor("task_plan", "system", "", JsonObject(emptyMap()), Risk.write, false, finalitySink = false),
    ).associateBy { it.name }

    private fun parse(items: String): TaskPlan.Parsed {
        val tools = tools()
        return TaskPlan.parse(
            argsJson = """{"items":[$items]}""",
            externalRoot = root,
            descriptor = { tools[it] },
            eligible = { name ->
                tools[name]?.let {
                    ApprovalPolicy.grantableTool(name, it.risk, it.finalitySink, it.preflightVerifiable)
                } ?: false
            },
        )
    }

    private fun scopes(items: String): List<ScopeKey> =
        (parse(items) as? TaskPlan.Parsed.Plan)?.scopes ?: error("expected a plan, got ${parse(items)}")

    private fun refused(items: String): String =
        (parse(items) as? TaskPlan.Parsed.Invalid)?.reason ?: error("expected refusal, got ${parse(items)}")

    @Test fun `canonical folder, host and package forms normalise to what calls derive`() {
        val plan = scopes(
            """{"tool":"file_write","resource":"/sdcard/Download/**"},""" +
                """{"tool":"browser_open","resource":"host:Example.COM"},""" +
                """{"tool":"app_launch","resource":"pkg:com.example.app"}""",
        )
        assertEquals(
            listOf(
                ScopeKey("file_write", "/storage/emulated/0/Download/**"),
                ScopeKey("browser_open", "host:example.com"),
                ScopeKey("app_launch", "pkg:com.example.app"),
            ),
            plan,
        )
        val file = ScopeKey.derive("file_write", """{"path":"/sdcard/Download/sub/a.txt","content":"x"}""", root)
        assertTrue(
            "a granted folder covers a file the call derives inside it",
            plan.any { IntentGrants.matches(it, file) },
        )
        val mkdir = ScopeKey.derive("file_mkdir", """{"paths":["/sdcard/Download/new"]}""", root)
        assertTrue(
            "the same folder covers the sibling writer under the same granted scope",
            IntentGrants.matches(ScopeKey("file_mkdir", "/storage/emulated/0/Download/**"), mkdir),
        )
    }

    @Test fun `resources must be the canonical form a call derives`() {
        assertTrue(refused("""{"tool":"file_write","resource":"/sdcard/Download"}""").contains("/**"))
        assertTrue(refused("""{"tool":"file_write","resource":"Download/**"}""").contains("/**"))
        assertTrue(refused("""{"tool":"file_write","resource":"/sdcard/../**"}""").isNotBlank())
        assertTrue(refused("""{"tool":"file_write","resource":"/**"}""").isNotBlank())
        assertTrue(refused("""{"tool":"browser_open","resource":"https://example.com"}""").contains("host:"))
        assertTrue(refused("""{"tool":"browser_open","resource":"host:"}""").isNotBlank())
        assertTrue(refused("""{"tool":"app_launch","resource":"com.example.app"}""").contains("pkg:"))
    }

    @Test fun `tools that always ask per call are refused instead of silently promised`() {
        for (item in listOf(
            """{"tool":"bash","resource":"/**"}""",
            """{"tool":"file_move","resource":"/sdcard/Download/**"}""",
            """{"tool":"file_delete","resource":"/sdcard/Download/**"}""",
            """{"tool":"app_send_intent","resource":"pkg:com.example.app"}""",
            """{"tool":"rule_create","resource":"/**"}""",
            """{"tool":"nope","resource":"/**"}""",
        )) {
            assertTrue("$item must be refused", parse(item) is TaskPlan.Parsed.Invalid)
        }
    }

    @Test fun `a plan cannot grant itself and stays bounded`() {
        assertTrue(refused("""{"tool":"task_plan","resource":"/**"}""").contains("cannot grant"))
        val tooMany = (1..TaskPlan.MAX_ITEMS + 1).joinToString(",") { """{"tool":"file_write","resource":"/sdcard/D$it/**"}""" }
        assertTrue(refused(tooMany).contains("too many"))
        assertEquals(
            TaskPlan.MAX_ITEMS,
            scopes((1..TaskPlan.MAX_ITEMS).joinToString(",") { """{"tool":"file_write","resource":"/sdcard/D$it/**"}""" }).size,
        )
        assertTrue(refused("""{"tool":"file_write"}""").contains("resource"))
        assertEquals(
            "duplicates collapse into one predicate",
            1,
            scopes(
                """{"tool":"file_write","resource":"/sdcard/D/**"},""" +
                    """{"tool":"file_write","resource":"/sdcard/D/**"}""",
            ).size,
        )
    }

    @Test fun `missing arguments refuse without throwing`() {
        val tools = tools()
        assertEquals(
            TaskPlan.Parsed.Invalid("missing plan arguments"),
            TaskPlan.parse("", root, { tools[it] }, { true }),
        )
        assertEquals(
            TaskPlan.Parsed.Invalid("'items' is empty"),
            TaskPlan.parse("""{"items":[]}""", root, { tools[it] }, { true }),
        )
    }

    @Test fun `a granted task scope dies with its grant and is not matched by another tool`() {
        val grants = IntentGrants(ttlMs = 60_000L, now = { 1_000L })
        val scope = ScopeKey("file_write", "/storage/emulated/0/Download/**")
        val grant = grants.grant("s", listOf(scope))
        assertNotNull(grants.allows("s", ScopeKey.derive("file_write", """{"path":"/sdcard/Download/a.txt"}""", root)))
        assertEquals(null, grants.allows("s", ScopeKey.derive("file_move", """{"from":"/sdcard/Download/a.txt"}""", root)))
        assertTrue(grants.revoke("s", grant.id))
        assertEquals(null, grants.allows("s", scope))
    }
}
