package io.github.jackwener.dsh.nav

import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph
import androidx.navigation.toRoute
import io.github.jackwener.dsh.feature.settings.SettingsSection
import kotlinx.serialization.Serializable

/*
 * The page hierarchy lives in one place: the Navigation back stack (Android "Principles of
 * navigation"). Home is the fixed start destination; every full-screen page (own title + back
 * arrow) is a type-safe route; a page opens its sub-pages with a plain navigate, and its toolbar
 * arrow is the same popBackStack system / predictive Back does. Links from outside the page tree
 * (intents, the drawer, error rows, the sign-in dialog) go through [openSettings], which keeps the
 * origin in the back stack: a conversation link opens the section directly over home, while a link
 * opened from inside settings returns to settings.
 */

/** A page of the app (a NavHost destination); feature screens get `open: (Route) -> Unit` to go one level deeper. */
sealed interface Route

@Serializable data object HomeRoute : Route

/** First run without a credential (pushed over home, which it replaces as the root). */
@Serializable data object OnboardingRoute : Route
/** Onboarding's 使用 API Key step (the key card expanded). */
@Serializable data object OnboardingKeyRoute : Route
/** Optional 增强能力 step after onboarding, over home (Back = 跳过). */
@Serializable data object EnhanceRoute : Route

/** Platform pages (sign-in, 充值, 用量) in the in-app WebView, over the current page while AccountRepository.page is set. */
@Serializable data object PlatformWebRoute : Route

@Serializable data object AutomationRoute : Route
/** 使用总览: activity, usage, rules and the global audit trail in one place. */
@Serializable data object OverviewRoute : Route
/** 智能体引擎与权限: engine status & controls, doctor, diagnostics, keep-alive, logs, plus the permission grants tab. [tab] picks the start tab ([EngineTabs.PERMISSIONS] = 权限与授权). */
@Serializable data class EngineRoute(val tab: String? = null) : Route

/** Engine page tab names. A separate object on purpose: a companion on the route class would make the
 *  bare `EngineRoute` resolve to that companion in value position (`navigate(EngineRoute)` crashed the
 *  engine entry exactly this way), so route classes carry no companions at all. */
object EngineTabs { const val PERMISSIONS = "permissions" }
/** A rule; id as a string (AutomationViewModel reads it from the SavedStateHandle). */
@Serializable data class RuleRoute(val id: String) : Route
/** Manual rule editor; id for editing an existing rule, template for starting from a preset. */
@Serializable data class RuleEditorRoute(val id: String? = null, val template: String? = null) : Route

/** The settings graph: its entry scopes the ViewModels the settings pages share. */
@Serializable data object SettingsGraph

/** The settings section index (the settings graph's start). */
@Serializable data object SettingsRoute : Route
/** One section (a [SettingsSection] name). */
@Serializable data class SectionRoute(val section: String) : Route {
    constructor(s: SettingsSection) : this(s.name)
}
/** 模型服务 → an existing provider ([id]), the preset picker (both null), or a new provider from [preset] (opened from the picker). */
@Serializable data class ProviderRoute(val id: String? = null, val preset: String? = null) : Route
/** 会话模式 → a mode, or a new one (null). */
@Serializable data class ModeRoute(val id: String? = null) : Route
/** 远程主机 → a host ([id]) or a new one (null). */
@Serializable data class RemoteHostRoute(val id: String? = null) : Route
/** 扩展 → an installed plugin. */
@Serializable data class PluginRoute(val name: String) : Route
/** 扩展 → a plugin from an index (not installed). */
@Serializable data class MarketEntryRoute(val url: String, val name: String) : Route
/** 扩展 → 管理索引. */
@Serializable data object IndexesRoute : Route
/** 扩展 → 内置插件（引擎随附能力与其应用侧设置入口）. */
@Serializable data object BuiltinPluginsRoute : Route
/** 扩展 → one built-in plugin's own page (status, tools/commands, settings). */
@Serializable data class BuiltinPluginRoute(val module: String) : Route
/** 扩展 → MCP editor: a server ([id]) or a new one (remote, or npm with [npm]). */
@Serializable data class McpRoute(val id: String? = null, val npm: Boolean = false) : Route
/** A plugin's panel page (#103), from the drawer, a plugin's detail page or another panel's link. */
@Serializable data class PanelRoute(val pageId: String) : Route
/** 能力 → App 经验. */
@Serializable data object AppNotesRoute : Route
/** App 经验 → one app's notes. */
@Serializable data class AppNotesGroupRoute(val pkg: String) : Route
/** 分应用隐私 → one app's policy. */
@Serializable data class AppPrivacyDetailRoute(val pkg: String) : Route
@Serializable data object AppPrivacyListRoute : Route
/** 手机操控 → Shizuku 通道配置. */
@Serializable data object ShellGuideRoute : Route
/** 手机操控 → 自连 ADB 通道配置. */
@Serializable data object LocalAdbRoute : Route
/** 手机操控 → 后台屏配置. */
@Serializable data object AgentScreenRoute : Route
/** 手机权限 → 已授予权限清单. */
@Serializable data object GrantedPermissionsRoute : Route
/** 手机权限 → 存储访问（SAF 目录授权）. */
@Serializable data object StorageAccessRoute : Route

/** 设置 at [section] (a SettingsSection name; blank / unknown = the index). Legacy "Phone" links land on the engine page's permissions tab (v0.3 folded the phone page away). */
fun settingsRoute(section: String?): Route = when {
    section.equals("Phone", ignoreCase = true) -> EngineRoute(EngineTabs.PERMISSIONS)
    else -> SettingsSection.of(section)?.let { SectionRoute(it) } ?: SettingsRoute
}

private fun NavController.has(entry: (NavBackStackEntry) -> Boolean) = currentBackStack.value.any(entry)

fun NavController.homeOnStack() = has { it.destination.hasRoute(HomeRoute::class) }
fun NavController.onboardingOnStack() = has { it.destination.hasRoute(OnboardingRoute::class) }

/**
 * Opens 设置 at [section] from anywhere (EXTRA_SECTION intents, share → 扩展, the drawer, error
 * rows, the sign-in dialog). Entry-aware: from a settings page the target is pushed on the settings
 * stack so Back returns to settings; from the conversation a section lands directly over home so
 * one Back returns to the conversation (the blank/unknown link shows the settings index over home).
 * Whatever was above home outside settings is replaced (no stale section survives a link); already
 * there, nothing changes. false during onboarding (home is not on the stack yet), as before.
 */
fun NavController.openSettings(section: String?): Boolean {
    if (!homeOnStack()) return false
    val target = settingsRoute(section)
    val top = currentBackStackEntry
    val here = when (target) {
        is SectionRoute -> top?.destination?.hasRoute(SectionRoute::class) == true && top.toRoute<SectionRoute>() == target
        is EngineRoute -> top?.destination?.hasRoute(EngineRoute::class) == true && top.toRoute<EngineRoute>() == target
        else -> top?.destination?.hasRoute(SettingsRoute::class) == true
    }
    if (here) return true
    // Stay inside settings when the link was opened from a settings page: push the target so Back
    // returns to the exact settings page the user came from.
    val pages = currentBackStack.value.filter { it.destination !is NavGraph }
    val below = pages.getOrNull(pages.size - 2)
    val onIndex = top?.destination?.hasRoute(SettingsRoute::class) == true
    val inSettings = onIndex || below?.destination?.hierarchy?.any { it.hasRoute(SettingsGraph::class) } == true
    if (inSettings) {
        navigate(target)
        return true
    }
    popBackStack(HomeRoute, inclusive = false)
    navigate(target)
    return true
}

/** Back to the conversation (a rule's run, 新建 from automation, a session link); a no-op without home. */
fun NavController.toHome() { popBackStack(HomeRoute, inclusive = false) }

/** Back to the settings section a sub-page belongs to (provider 完成 from picker → editor, the install sheet's MCP button). */
fun NavController.toSection() { popBackStack<SectionRoute>(inclusive = false) }

/** 复制 on a mode page: the copy replaces it (Back still lands on 会话模式). */
fun NavController.replaceMode(id: String) = navigate(ModeRoute(id)) { popUpTo<ModeRoute> { inclusive = true } }

/** Up one level from [entry]: the toolbar arrow and in-page 完成 / 取消; a no-op once [entry] is no longer on top. */
fun NavController.up(entry: NavBackStackEntry) {
    if (currentBackStackEntry?.id == entry.id) popBackStack()
}

/** First run: onboarding replaces home as the root (Back there leaves the app); home stays the graph's start. */
fun NavController.startOnboarding() = navigate(OnboardingRoute) { popUpTo(HomeRoute) { inclusive = true } }

/** Leaves onboarding for home, then 增强能力 or 设置 → 模型服务 over it. No-op once onboarding is gone. */
fun NavController.finishOnboarding(then: Route = HomeRoute) {
    if (!onboardingOnStack()) return
    navigate(HomeRoute) { popUpTo(OnboardingRoute) { inclusive = true } }
    when (then) {
        EnhanceRoute -> navigate(EnhanceRoute)
        is SectionRoute -> openSettings(then.section)
        else -> {}
    }
}
