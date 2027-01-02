package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.nav.EngineRoute
import io.github.jackwener.dsh.nav.EngineTabs
import io.github.jackwener.dsh.nav.Route
import io.github.jackwener.dsh.nav.SectionRoute

/** Where an entry that targets the engine page lands: the engine tab, or the permissions & grants tab. */
enum class EngineTabTarget { Engine, Permissions }

/** A nested settings row worth finding from the index search: its section and the title/description it renders. */
data class SettingsEntry(
    val section: SettingsSection,
    val title: Int,
    val desc: Int? = null,
    val keywords: Int? = null,
    /** Non-null: the row lives on the engine page's tabs instead of a settings section (v0.3 folded the phone page away). */
    val engineTab: EngineTabTarget? = null,
    /** Overrides the section label shown under a search result (the engine rows have no settings section of their own). */
    val label: Int? = null,
    /** Overrides the search-result icon (the [section]'s icon by default). */
    val icon: Int? = null,
) {
    /** The route this entry opens: its engine page tab, else its settings section. */
    fun target(): Route = when (engineTab) {
        EngineTabTarget.Engine -> EngineRoute()
        EngineTabTarget.Permissions -> EngineRoute(EngineTabs.PERMISSIONS)
        null -> SectionRoute(section)
    }
}

/**
 * Curated nested rows, not an exhaustive mirror of every row: the settings people search for most
 * instead of only the section names. Title and description resources must match the row itself.
 */
val settingsEntries: List<SettingsEntry> = listOf(
    SettingsEntry(SettingsSection.Capability, R.string.capability_title, R.string.capability_entry_desc, R.string.capability_keywords,
        label = R.string.settings_group_device),
    SettingsEntry(SettingsSection.General, R.string.set_permission, R.string.set_permission_desc),
    SettingsEntry(SettingsSection.General, R.string.set_appearance),
    SettingsEntry(SettingsSection.General, R.string.theme_pack),
    SettingsEntry(SettingsSection.General, R.string.set_font_size, R.string.set_font_size_desc),
    SettingsEntry(SettingsSection.General, R.string.ball_status_setting, R.string.ball_status_setting_desc),
    SettingsEntry(SettingsSection.General, R.string.ball_mini_setting, R.string.ball_mini_setting_desc),
    SettingsEntry(SettingsSection.General, R.string.ball_size_setting, R.string.ball_size_setting_desc),
    SettingsEntry(SettingsSection.General, R.string.ball_opacity_setting, R.string.ball_opacity_setting_desc),
    SettingsEntry(SettingsSection.General, R.string.auto_fold_process, R.string.auto_fold_process_desc),
    SettingsEntry(SettingsSection.General, R.string.feedback_sound, R.string.feedback_sound_desc),
    SettingsEntry(SettingsSection.General, R.string.feedback_haptic, R.string.feedback_haptic_desc),
    SettingsEntry(SettingsSection.General, R.string.set_language, R.string.set_language_desc),
    SettingsEntry(SettingsSection.General, R.string.set_work_details, R.string.set_work_details_desc),
    SettingsEntry(SettingsSection.General, R.string.turn_rail_style, R.string.turn_rail_style_desc),
    SettingsEntry(SettingsSection.General, R.string.set_busy_send, R.string.set_busy_send_desc),
    SettingsEntry(SettingsSection.General, R.string.plain_approvals, R.string.plain_approvals_desc),
    SettingsEntry(SettingsSection.General, R.string.floating_ball, R.string.floating_ball_desc),
    SettingsEntry(SettingsSection.General, R.string.default_assistant, R.string.default_assistant_desc),
    SettingsEntry(SettingsSection.General, R.string.voice_on_assist, R.string.voice_on_assist_desc),
    SettingsEntry(SettingsSection.General, R.string.voice_service),
    SettingsEntry(SettingsSection.General, R.string.allow_external_apps, R.string.allow_external_apps_desc),
    SettingsEntry(SettingsSection.Model, R.string.api_key_label),
    SettingsEntry(SettingsSection.Model, R.string.prov_add),
    SettingsEntry(SettingsSection.Model, R.string.title_auto, R.string.title_auto_desc),
    SettingsEntry(SettingsSection.Model, R.string.title_model),
    SettingsEntry(SettingsSection.Model, R.string.title_effort),
    SettingsEntry(SettingsSection.Agent, R.string.grp_files, R.string.grp_files_desc),
    SettingsEntry(SettingsSection.Agent, R.string.grp_apps, R.string.grp_apps_desc),
    SettingsEntry(SettingsSection.Agent, R.string.grp_screen, R.string.grp_screen_desc),
    SettingsEntry(SettingsSection.Agent, R.string.grp_system, R.string.grp_system_desc),
    SettingsEntry(SettingsSection.Agent, R.string.grp_notif, R.string.grp_notif_desc),
    SettingsEntry(SettingsSection.Agent, R.string.grp_comms, R.string.grp_comms_desc),
    SettingsEntry(SettingsSection.Agent, R.string.grp_media, R.string.grp_media_desc),
    SettingsEntry(SettingsSection.Agent, R.string.grp_clip, R.string.grp_clip_desc),
    SettingsEntry(SettingsSection.Agent, R.string.grp_browser, R.string.grp_browser_desc),
    SettingsEntry(SettingsSection.Agent, R.string.grp_rules, R.string.grp_rules_desc),
    SettingsEntry(SettingsSection.Agent, R.string.default_full_capability, R.string.default_full_capability_desc),
    SettingsEntry(SettingsSection.Agent, R.string.workspace_open, R.string.workspace_open_desc),
    SettingsEntry(SettingsSection.Agent, R.string.session_limit),
    SettingsEntry(SettingsSection.Agent, R.string.daily_limit),
    SettingsEntry(SettingsSection.Agent, R.string.web_search_title),
    SettingsEntry(SettingsSection.Agent, R.string.web_fetch_title),
    SettingsEntry(SettingsSection.Control, R.string.control_channel_shell),
    SettingsEntry(SettingsSection.Control, R.string.control_channel_structure),
    SettingsEntry(SettingsSection.Control, R.string.control_channel_background),
    SettingsEntry(SettingsSection.Control, R.string.shz_group),
    SettingsEntry(SettingsSection.Control, R.string.adb_card_title),
    SettingsEntry(SettingsSection.Control, R.string.control_background, R.string.agent_screen_setting_desc),
    SettingsEntry(SettingsSection.Control, R.string.agent_screen_setting, R.string.agent_screen_setting_desc),
    // v0.3: the phone page folded into the engine page's permissions tab — 手机权限 and the rows below all land there.
    SettingsEntry(SettingsSection.Capability, R.string.set_phone, R.string.set_phone_desc, R.string.capability_keywords,
        engineTab = EngineTabTarget.Permissions, label = R.string.engine_and_perms, icon = R.drawable.dsw_perm_workspace_write),
    SettingsEntry(SettingsSection.Capability, R.string.granted, R.string.set_phone_desc,
        engineTab = EngineTabTarget.Permissions, label = R.string.engine_and_perms, icon = R.drawable.dsw_perm_workspace_write),
    SettingsEntry(SettingsSection.Capability, R.string.set_storage_access, R.string.set_storage_access_desc,
        engineTab = EngineTabTarget.Permissions, label = R.string.engine_and_perms, icon = R.drawable.dsw_perm_workspace_write),
    SettingsEntry(SettingsSection.Capability, R.string.set_storage_add,
        engineTab = EngineTabTarget.Permissions, label = R.string.engine_and_perms, icon = R.drawable.dsw_perm_workspace_write),
    SettingsEntry(SettingsSection.Capability, R.string.keep_alive,
        engineTab = EngineTabTarget.Permissions, label = R.string.engine_and_perms, icon = R.drawable.dsw_perm_workspace_write),
    SettingsEntry(SettingsSection.Capability, R.string.engine_and_perms, R.string.engine_page_desc, R.string.engine_keywords,
        engineTab = EngineTabTarget.Engine, label = R.string.engine_and_perms, icon = R.drawable.dsw_gauge_outline),
    SettingsEntry(SettingsSection.Privacy, R.string.dual_llm_isolation, R.string.dual_llm_isolation_desc),
    SettingsEntry(SettingsSection.Privacy, R.string.quarantine_model),
    SettingsEntry(SettingsSection.Privacy, R.string.quarantine_effort, R.string.quarantine_effort_desc),
    SettingsEntry(SettingsSection.Privacy, R.string.privacy_per_app, R.string.privacy_per_app_desc),
    SettingsEntry(SettingsSection.Privacy, R.string.settings_proactive, R.string.settings_proactive_desc, R.string.proactive_keywords),
    SettingsEntry(SettingsSection.Privacy, R.string.proactive_recover),
    SettingsEntry(SettingsSection.Privacy, R.string.im_connectors, R.string.im_connectors_desc),
    SettingsEntry(SettingsSection.Memory, R.string.memory_enabled, R.string.memory_enabled_desc),
    SettingsEntry(SettingsSection.Modes, R.string.mode_new),
    SettingsEntry(SettingsSection.Modes, R.string.mode_name),
    SettingsEntry(SettingsSection.Modes, R.string.mode_prompt),
    SettingsEntry(SettingsSection.Modes, R.string.mode_skills),
    SettingsEntry(SettingsSection.Remote, R.string.remote_add),
    SettingsEntry(SettingsSection.Remote, R.string.remote_name),
    SettingsEntry(SettingsSection.Remote, R.string.remote_host),
    SettingsEntry(SettingsSection.Remote, R.string.remote_port),
    SettingsEntry(SettingsSection.Remote, R.string.remote_workdir),
    SettingsEntry(SettingsSection.Remote, R.string.remote_model),
    SettingsEntry(SettingsSection.About, R.string.about_disclaimer_title, R.string.about_disclaimer),
    SettingsEntry(SettingsSection.About, R.string.about_oss_title),
)
