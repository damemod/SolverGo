package io.github.jackwener.dsh.core.capability

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.data.SettingsRepository
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Learning for the App 经验库: short UI notes from the engine's post-turn reflection and explicit
 * `app_note` entries. A route from a turn's own successful steps is persisted when every step is a
 * canonical navigation label ([RouteTracker.NAV_WORDS]), or when the model explicitly records or
 * confirms an entry. Only turns that ended normally, without a loop-guard stop, teach anything.
 */
@Singleton
class AppExperience internal constructor(
    private val notes: AppNotes,
    private val reflectOn: suspend () -> Boolean,
    private val labelOf: (String) -> String,
) {
    @Inject constructor(@ApplicationContext context: Context, notes: AppNotes, settings: SettingsRepository) : this(notes,
        { settings.current().reflectExperience },
        { pkg -> runCatching { context.packageManager.let { pm -> pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } }.getOrDefault(pkg) })

    val tracker = RouteTracker()

    fun newTurn(sessionId: String, prompt: String) = tracker.newTurn(sessionId, prompt)

    fun observe(sessionId: String, tool: String, args: JsonObject, result: ToolResult) =
        tracker.observe(sessionId, tool, args, result.ok, result.content.filterIsInstance<Content.Text>().joinToString("\n") { it.text }, result.outcome, result.errorCode)

    /** The model added an entry or confirmed a note in [pkg]: the path that got it there is worth keeping. */
    fun noteUsed(sessionId: String, pkg: String) {
        val (p, steps) = tracker.route(sessionId) ?: return
        if (p == pkg && notes.addRoute(pkg, steps) is AppNotes.Outcome.Saved) tracker.recorded(sessionId, steps)
    }

    /** `experience/turn {sessionId, ok}`: persists canonical routes and tells the engine whether to reflect. */
    suspend fun turnEnded(params: JsonObject): JsonObject {
        val sessionId = params["sessionId"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val ok = params["ok"]?.jsonPrimitive?.contentOrNull == "true"
        val end = tracker.finish(sessionId, ok)
        if (end.success) end.route?.let { (pkg, steps) ->
            if (steps.all(RouteTracker::autoPersistable)) notes.addRoute(pkg, steps)
        }
        val pkg = end.pkg
        val reflect = end.success && pkg != null && reflectOn()
        return buildJsonObject {
            put("reflect", reflect)
            if (pkg != null) { put("package", pkg); put("label", labelOf(pkg)) }
        }
    }

    /** `experience/notes {sessionId, package, notes: [{text, kind}]}`: the reflection's findings (filtered like app_note). */
    fun reflected(params: JsonObject): Int {
        val pkg = params["package"]?.jsonPrimitive?.contentOrNull ?: return 0
        if (!notes.isInstalled(pkg)) return 0
        return (params["notes"] as? JsonArray).orEmpty().take(MAX_REFLECTED).count { e ->
            val o = e as? JsonObject ?: return@count false
            val text = o["text"]?.jsonPrimitive?.contentOrNull ?: return@count false
            val kind = AppNotes.TOOL_KINDS.firstOrNull { it.name == o["kind"]?.jsonPrimitive?.contentOrNull } ?: AppNotes.Kind.fact
            notes.add(pkg, text, kind) is AppNotes.Outcome.Saved
        }
    }

    companion object { const val MAX_REFLECTED = 3 }
}

/**
 * Per conversation: the labelled taps since the last `app_launch` in this turn, as a route from the
 * app's start page. Canonical navigation labels ([NAV_WORDS]) are persisted automatically after a
 * successful turn; any other safe label stays ephemeral until the model explicitly records or
 * confirms an entry ([AppExperience.noteUsed]), so no vocabulary can be exhaustive and arbitrary UI
 * labels still work. Conservative: typing, coordinate-only or long taps, other keys, leaving the
 * app, a label that is long, has digits, looks like personal data or names something from the user's
 * request end the route. Pure.
 */
class RouteTracker {
    class End(val pkg: String?, val success: Boolean, val route: Pair<String, List<String>>?)

    private class Turn {
        var prompt = ""
        /** The app this turn last worked in. */
        var pkg: String? = null
        /** Route since app_launch of [pkg]; null = none or broken. */
        var steps: MutableList<String>? = null
        var failed = false
        val recorded = HashSet<List<String>>()
    }

    private val turns = HashMap<String, Turn>()
    private fun turn(sessionId: String) = turns.getOrPut(sessionId.substringBefore('/')) { Turn() }

    fun newTurn(sessionId: String, prompt: String) = synchronized(turns) {
        turns[sessionId.substringBefore('/')] = Turn().also { it.prompt = prompt }
    }

    fun observe(sessionId: String, tool: String, args: JsonObject, ok: Boolean, text: String, outcome: ActionOutcome?, errorCode: String?) = synchronized(turns) {
        val t = turn(sessionId)
        if (errorCode == "loop_guard" || text.contains(LOOP_STOP)) { t.failed = true; t.steps = null; return }
        if (errorCode == "user_took_over") { t.steps = null; return }
        SWITCHED.find(text)?.groupValues?.get(1)?.let { p -> if (p != t.pkg) { t.pkg = p; t.steps = null } }
        SCREEN_APP.find(text)?.groupValues?.get(1)?.let { p -> if (p != t.pkg) { t.pkg = p; t.steps = null } }
        val steps = t.steps
        when (tool) {
            "app_launch" -> if (ok) {
                t.pkg = args.str("package")
                t.steps = if (args.str("activity") == null) mutableListOf() else null
            }
            "app_open_link", "app_send_intent", "share_to_app" -> if (ok) { t.pkg = args.str("package") ?: t.pkg; t.steps = null }
            "screen_tap" -> {
                if (steps == null || !ok || outcome != ActionOutcome.Effective) return
                val label = TAPPED.find(text)?.groupValues?.get(1)?.trim()
                when {
                    args.str("kind") == "long" || (args.str("node") == null && args.str("text") == null) -> t.steps = null
                    label != null && label in BACK -> steps.removeLastOrNull()
                    label == null || !usable(label, t.prompt) -> t.steps = null
                    else -> { steps += label; if (steps.size > MAX_STEPS) t.steps = null }
                }
            }
            "screen_key" -> if (steps != null && ok) { if (args.str("key") == "back") steps.removeLastOrNull() else t.steps = null }
            "screen_type", "browser_type" -> if (steps != null) t.steps = null
        }
    }

    /** The current route when it is worth keeping (two steps or more) and not recorded yet. */
    fun route(sessionId: String): Pair<String, List<String>>? = synchronized(turns) {
        val t = turns[sessionId.substringBefore('/')] ?: return null
        val pkg = t.pkg ?: return null
        val steps = t.steps?.toList()?.takeIf { it.size >= 2 && it !in t.recorded } ?: return null
        pkg to steps
    }

    fun recorded(sessionId: String, steps: List<String>) = synchronized(turns) { turn(sessionId).recorded += steps }

    /** The turn is over ([ok]: it ended normally); a later turn starts without a route. */
    fun finish(sessionId: String, ok: Boolean): End = synchronized(turns) {
        val t = turn(sessionId)
        val success = ok && !t.failed
        val end = End(t.pkg, success, if (success) route(sessionId) else null)
        turns[sessionId.substringBefore('/')] = Turn().also { it.pkg = t.pkg }
        end
    }

    companion object {
        const val MAX_STEPS = 6
        const val MAX_LABEL = 10
        private const val LOOP_STOP = "[Loop guard] Stopped"
        private val TAPPED = Regex("Tapped(?: at -?\\d+,-?\\d+)? \\[([^\\]\\n]+)]")
        private val SWITCHED = Regex("Effect: switched to .* \\(([\\w.]+)\\)\\.")
        private val SCREEN_APP = Regex("^App: ([\\w.]+) ·", RegexOption.MULTILINE)
        private val BACK = setOf("返回", "Back", "back", "Navigate up", "向上导航")
        /**
         * Preset canonical navigation destinations, exact match only (never substring). Safe to
         * persist automatically because they are app/system sections, not names or content items.
         * Everything outside this set is learned only on explicit model confirmation.
         */
        private val NAV_WORDS = setOf(
            "我", "设置", "首页", "消息", "通知", "发现", "我的", "个人中心", "账号", "账号与安全", "账户", "通用", "隐私", "安全",
            "蓝牙", "移动网络", "显示", "亮度", "声音", "振动", "电池", "存储", "应用", "权限",
            "位置", "语言", "时间", "日期和时间", "字体", "主题", "无障碍", "系统", "关于", "关于手机", "帮助", "反馈", "客服",
            "搜索", "历史记录", "浏览记录", "下载", "管理", "全部", "更多", "分类", "筛选", "排序", "分享",
            "收藏", "关注", "粉丝", "推荐", "钱包", "支付", "账单", "余额", "购物车", "会员", "积分",
            "优惠券", "订单", "全部订单", "物流", "退款", "售后", "评价", "地址", "资料", "头像", "密码",
            "登录", "退出", "缓存", "更新", "版本", "通讯录", "联系人", "聊天", "会话", "服务", "设备", "连接",
            "Settings", "Home", "Messages", "Notifications", "Discover", "Profile", "Account", "Privacy", "Security",
            "General", "About", "Help", "Support", "Storage", "Apps", "Permissions", "Network", "Display", "Sound",
            "Battery", "Language", "System", "Search", "History", "Downloads", "Manage", "More", "Share",
            "Orders", "Cart", "Wallet", "Payment", "Billing", "Products", "Shop", "Member", "Points", "Logistics",
            "Refund", "Address", "Login", "Logout",
        )

        /** Whether a step is a canonical destination safe to persist without explicit confirmation. */
        fun autoPersistable(label: String): Boolean = label in NAV_WORDS

        /** A UI label fit for an ephemeral route: short, no digits/personal-data patterns, not named in the user's request. */
        fun usable(label: String, prompt: String): Boolean =
            label.isNotEmpty() && label.length <= MAX_LABEL && label != "element" && label.none { it.isDigit() || it == '→' || it == '\n' } &&
                AppNotes.problem(label) == null && (label in NAV_WORDS || !prompt.contains(label, ignoreCase = true))
    }
}
