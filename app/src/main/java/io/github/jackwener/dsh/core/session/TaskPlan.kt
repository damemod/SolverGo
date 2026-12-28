package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.capability.ToolDescriptor
import io.github.jackwener.dsh.core.capability.tools.ProtectedPaths
import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * A task plan asked for through `task_plan`: a bounded list of "tool + resource" predicates that
 * one card may grant for the rest of the task.
 *
 * A predicate names a class of calls, never a fixed argument blob, and the resource strings are the
 * very strings [ScopeKey.resourceOf] derives from a call's own arguments. So a plan can only cover
 * calls whose real arguments derive a matching scope; the call's own arguments stay bound by
 * argsDigest at execution, and nothing an untrusted text says can widen a scope the user saw.
 *
 * Accepted forms (the same forms [ScopeKey.resourceOf] derives):
 *  - folder family (`file_write`, `file_mkdir`, `archive_create`, `archive_extract`):
 *    an absolute folder path plus a trailing slash and `**` (written below as slash + two stars),
 *    normalised through [ProtectedPaths.normalize];
 *  - `browser_open`: `host:<hostname>` (lower-cased; hosts compare case-insensitively);
 *  - `app_launch`, `app_open_link`: `pkg:<package>`.
 * Everything else — shell/terminal, `adb_op`, `file_move` (its source side can be anywhere),
 * `app_send_intent` (outward depending on its action), dangerous or outward tools,
 * automation-authority writes — is refused here and keeps asking per call.
 *
 * Pure JVM (no Android), so validation is unit-tested.
 */
object TaskPlan {
    const val MAX_ITEMS = 8
    val FOLDER_TOOLS: Set<String> = setOf("file_write", "file_mkdir", "archive_create", "archive_extract")
    val PACKAGE_TOOLS: Set<String> = setOf("app_launch", "app_open_link")
    const val BROWSER_TOOL = "browser_open"
    const val UID = "task_plan"

    private val PACKAGE = Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*")
    private val HOST = Regex("[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?")

    sealed class Parsed {
        data class Plan(val scopes: List<ScopeKey>) : Parsed()
        data class Invalid(val reason: String) : Parsed()
    }

    /**
     * Parses the model's plan items and returns either the scopes a card may grant or a
     * model-facing reason why the plan was refused (nothing is granted on refusal).
     * [descriptor] resolves a tool descriptor; [eligible] is the tool-level grant guard
     * ([ApprovalPolicy.grantableTool]) so a plan can never mint a tool that a card's other grant
     * rungs would refuse either.
     */
    fun parse(
        argsJson: String?,
        externalRoot: String,
        descriptor: (String) -> ToolDescriptor?,
        eligible: (String) -> Boolean,
    ): Parsed {
        val root = runCatching { RpcJson.parseToJsonElement(argsJson.orEmpty()) as? JsonObject }.getOrNull()
            ?: return Parsed.Invalid("missing plan arguments")
        val items = root["items"] as? JsonArray
            ?: return Parsed.Invalid("missing 'items' (an array of {tool, resource})")
        if (items.isEmpty()) return Parsed.Invalid("'items' is empty")
        if (items.size > MAX_ITEMS) return Parsed.Invalid("too many items (${items.size}); at most $MAX_ITEMS")
        val scopes = mutableListOf<ScopeKey>()
        items.forEachIndexed { i, el ->
            val o = el as? JsonObject ?: return Parsed.Invalid("item $i is not an object {tool, resource}")
            val tool = (o["tool"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val resource = (o["resource"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (tool.isEmpty() || resource.isEmpty()) return Parsed.Invalid("item $i needs both 'tool' and 'resource'")
            if (tool == UID) return Parsed.Invalid("item $i: a task plan cannot grant another task plan")
            if (descriptor(tool) == null) return Parsed.Invalid("item $i: unknown tool '$tool'")
            if (!eligible(tool)) return Parsed.Invalid(
                "item $i: '$tool' cannot be covered by a task plan (dangerous, outward, shell, unverifiable or per-call-only); it always asks per call")
            val normalized = when (tool) {
                in FOLDER_TOOLS -> normalizeFolder(resource, externalRoot)
                    ?: return Parsed.Invalid("item $i: '$tool' needs an absolute folder path ending with /** (got '$resource')")
                BROWSER_TOOL -> normalizeHost(resource)
                    ?: return Parsed.Invalid("item $i: browser_open needs 'host:<hostname>' (got '$resource')")
                in PACKAGE_TOOLS -> normalizePackage(resource)
                    ?: return Parsed.Invalid("item $i: '$tool' needs 'pkg:<package>' (got '$resource')")
                else -> return Parsed.Invalid(
                    "item $i: '$tool' has no plan resource form; only folder tools, browser_open and app_launch/app_open_link can be planned")
            }
            scopes += ScopeKey(tool, normalized)
        }
        return Parsed.Plan(scopes.distinct())
    }

    /** Canonical folder scope, or null for anything that is not an absolute folder + slash + `**`. */
    private fun normalizeFolder(resource: String, externalRoot: String): String? {
        if (!resource.startsWith("/") || !resource.endsWith("/**")) return null
        val folder = resource.removeSuffix("/**")
        if (folder.isEmpty() || folder == "/") return null
        if (folder.split('/').any { it == ".." || it == "." }) return null
        val norm = ProtectedPaths.normalize(folder, externalRoot).trimEnd('/')
        if (norm.isEmpty()) return null
        return "$norm/**"
    }

    /** `host:<hostname>` in the same lower-cased form [ScopeKey.resourceOf] derives. */
    private fun normalizeHost(resource: String): String? {
        val host = resource.removePrefix("host:").lowercase()
        if (!resource.startsWith("host:") || !HOST.matches(host)) return null
        return "host:$host"
    }

    /** `pkg:<package>`. */
    private fun normalizePackage(resource: String): String? {
        val pkg = resource.removePrefix("pkg:")
        if (!resource.startsWith("pkg:") || !PACKAGE.matches(pkg)) return null
        return "pkg:$pkg"
    }
}
