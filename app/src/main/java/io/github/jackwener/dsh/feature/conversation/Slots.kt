package io.github.jackwener.dsh.feature.conversation

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DCheckbox
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.designsystem.elevated
import io.github.jackwener.dsh.core.designsystem.glow
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.session.ApprovalOutcome
import io.github.jackwener.dsh.core.session.ApprovalExplanation
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.FileMovePlan
import io.github.jackwener.dsh.core.session.InvisibleText
import io.github.jackwener.dsh.core.session.PendingApproval
import io.github.jackwener.dsh.core.session.PendingPermission
import io.github.jackwener.dsh.core.session.PendingTakeover
import io.github.jackwener.dsh.core.session.TakeoverAnswer
import io.github.jackwener.dsh.core.session.PendingQuestion
import io.github.jackwener.dsh.core.session.ToolState
import io.github.jackwener.dsh.core.session.parseArgs
import io.github.jackwener.dsh.core.platform.SHIZUKU_WHAT
import io.github.jackwener.dsh.feature.settings.PermissionCatalog
import io.github.jackwener.dsh.feature.settings.ShellGuideActions
import io.github.jackwener.dsh.feature.settings.ShellGuideBody
import io.github.jackwener.dsh.feature.settings.rememberShellGuideFlow
import io.github.jackwener.dsh.feature.settings.rememberShellState
import io.github.jackwener.dsh.feature.settings.localAdbOf
import io.github.jackwener.dsh.feature.settings.localAdbStateLabel
import io.github.jackwener.dsh.feature.settings.wirelessDebuggingIntent
import io.github.jackwener.dsh.core.platform.ShellState
import io.github.jackwener.dsh.core.platform.adb.LocalAdbState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import io.github.jackwener.dsh.feature.settings.isZh

/** The approval-style card frame: a comfortable luminous blue hairline border, neutral header, separated actions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AttentionCard(strip: String, answered: Boolean, body: @Composable ColumnScope.() -> Unit, actions: @Composable () -> Unit) {
    val c = Dsh.colors
    val settled = rememberSettled(400)
    val border = c.glow.copy(alpha = if (c.isDark) 0.55f else 0.65f)
    Column(
        Modifier.fillMaxWidth().ignoreTapsUntil(settled)
            .glow(Radius.xl, c.glow.copy(alpha = 0.22f))
            .border(1.dp, border, Radius.xl).clip(Radius.xl).background(c.inputMajor),
    ) {
        Row(Modifier.fillMaxWidth().background(c.hoverSolid).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (answered) Spinner(10.dp, c.warn) else Box(Modifier.size(6.dp).clip(CircleShape).background(c.warnSecondary))
            Spacer(Modifier.width(8.dp))
            Text(strip, style = DshType.xs13.copy(lineHeight = DshType.xxs12.lineHeight), color = c.labelSecondary)
        }
        Column(Modifier.weight(1f, fill = false).heightIn(max = 336.dp).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = body)
        FlowRow(Modifier.fillMaxWidth().border(io.github.jackwener.dsh.core.designsystem.Hairline, c.borderL1).padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(6.dp)) { actions() }
    }
}

/** Raw arguments are one explicit disclosure: collapsed in plain mode, expanded by default otherwise. */
@Composable
private fun ApprovalArguments(fullArgs: String?, expanded: Boolean, onToggle: () -> Unit) {
    if (fullArgs.isNullOrBlank()) return
    val c = Dsh.colors
    val truncated = fullArgs.length > 1500
    Row(Modifier.fillMaxWidth().clip(Radius.sm).pressable(onToggle, Radius.sm).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.approval_raw_params), Modifier.weight(1f), style = DshType.xs13m, color = c.labelSecondary)
        Text(stringResource(if (expanded) R.string.approval_args_collapse else R.string.approval_args_expand),
            style = DshType.xs13, color = c.link)
    }
    if (truncated && !expanded) Text(stringResource(R.string.approval_args_truncated), style = DshType.xxs12, color = c.labelTertiary)
    // The surrounding attention card already scrolls; expanding shows the full text inline (no nested scroll).
    if (expanded) Text(fullArgs, style = DshType.mono13, color = c.labelTertiary)
}

/** Fine-grained structured semantic description; clickable in plain mode to reveal raw arguments. */
@Composable
private fun ApprovalIntentRows(
    intent: io.github.jackwener.dsh.core.session.ApprovalIntent.Data,
    clickable: Boolean,
    onToggle: (() -> Unit)?,
) {
    val c = Dsh.colors
    val mod = if (clickable && onToggle != null) Modifier.fillMaxWidth().pressable(onToggle) else Modifier.fillMaxWidth()
    Column(mod, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        intent.fields.forEach { field ->
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(field.key.labelRes()) + "：", style = DshType.xs13m, color = c.labelSecondary)
                Text(field.value, style = if (field.key == io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.COMMAND ||
                    field.key == io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.PATH) DshType.mono13 else DshType.xs13,
                    color = c.labelPrimary, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
        }
        if (clickable) Text(stringResource(R.string.intent_expand_hint), style = DshType.tiny10, color = c.labelCaption)
        if (intent.truncated) Text(stringResource(R.string.approval_args_truncated), style = DshType.xxs12, color = c.labelTertiary)
    }
}

@androidx.annotation.StringRes
private fun io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.labelRes(): Int = when (this) {
    io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.ACTION -> R.string.intent_action
    io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.TARGET -> R.string.intent_target
    io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.PATH -> R.string.intent_path
    io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.DESTINATION -> R.string.intent_destination
    io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.CONTENT -> R.string.intent_content
    io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.COMMAND -> R.string.intent_command
    io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.RECIPIENT -> R.string.intent_recipient
    io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.PACKAGE -> R.string.intent_package
    io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.URL -> R.string.intent_url
    io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.KEY -> R.string.intent_key
    io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.VALUE -> R.string.intent_value
    io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.MODE -> R.string.intent_mode
    io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.QUERY -> R.string.intent_query
    io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.TEXT -> R.string.intent_text
    io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.DIRECTION -> R.string.intent_direction
    io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.WHEN -> R.string.intent_when
    io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.SCOPE -> R.string.intent_scope
    io.github.jackwener.dsh.core.session.ApprovalIntent.FieldKey.NOTE -> R.string.intent_note
}

/** dsh ApprovalCard — replaces the composer: 拒绝 / 允许一次 / 始终允许. */
@Composable
fun ApprovalCard(
    a: PendingApproval,
    onAnswer: (ApprovalOutcome) -> Unit,
    plain: Boolean = false,
    onTrustTurn: () -> Unit = {},
    onTrustScreenTarget: (String) -> Unit = {},
) {
    val c = Dsh.colors
    val context = LocalContext.current
    var answered by remember(a.requestKey) { mutableStateOf(false) }
    var rejecting by remember(a.requestKey) { mutableStateOf(false) }
    ReenableAfter(answered) { answered = false }
    val info = ToolPresentation.info(a.toolName)
    // A3：审批卡是人类审批人的唯一依据。参数里的 U+202E 等双向覆盖符会把"收件人 / 路径 / URL"
    // 在眼前重排，零宽字符可把关键字藏成看似无害的一串；展示前按码点表统一剥离，判定用的原文不动。
    val shownReason = a.reason?.let(InvisibleText::strip)
    val shownArgs = a.arguments?.let(InvisibleText::strip)
    // C5: render the same semantic projection the store bound to displayedIntentDigest.
    val intent = a.intent ?: io.github.jackwener.dsh.core.session.ApprovalIntent.project(a.toolName, shownArgs)
    val fullArgs = remember(shownArgs) { shownArgs?.takeIf { it.isNotBlank() && it != "{}" }?.let(::prettyJson) }
    // F-19: a multi-row file_move is a plan table, not an all-or-nothing blob. Only the rows
    // the user checks run; the checked subset is dispatched as a new, narrower call.
    val plan = remember(shownArgs) {
        runCatching {
            val obj = io.github.jackwener.dsh.core.engine.RpcJson.parseToJsonElement(shownArgs.orEmpty()) as? JsonObject
            obj?.let(FileMovePlan::parse)
        }.getOrNull()
    }
    var checked by remember(a.requestKey) { mutableStateOf(setOf<Int>()) }
    // Plain mode keeps raw arguments folded; standard mode opens short arguments directly. Unparseable
    // intents always open the raw arguments (they are the only reliable description then).
    var expanded by remember(a.requestKey) {
        mutableStateOf(!intent.confidence || (!plain && (fullArgs?.length ?: 0) <= 1500))
    }
    AttentionCard(stringResource(R.string.waiting_approval), answered, body = {
        Text(shownReason?.takeIf { it.isNotBlank() } ?: stringResource(R.string.approval_headline, stringResource(info.title)),
            style = DshType.s14m.copy(fontSize = DshType.base16.fontSize * 0.94f, lineHeight = DshType.base16.lineHeight), color = c.labelPrimary)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Tag(a.toolName, mono = true)
            if (a.risk == Risk.dangerous) Tag(stringResource(R.string.risk_dangerous), Tone.Error)
            else if (a.risk == Risk.sensitive) Tag(stringResource(R.string.risk_sensitive), Tone.Warn)
        }
        // Both modes share one structure: semantic summary first, raw arguments behind one disclosure.
        if (intent.confidence) ApprovalIntentRows(intent, clickable = false, onToggle = null)
        else Text(stringResource(R.string.intent_unparsed), style = DshType.xs13, color = c.error)
        if (a.toolName == io.github.jackwener.dsh.core.session.TaskPlan.UID) {
            Text(stringResource(R.string.approval_plan_note), style = DshType.xs13, color = c.labelSecondary)
        }
        val reasons = remember(a.requestKey) { ApprovalExplanation.reasons(a) }
        if (reasons.isNotEmpty()) {
            var showWhy by remember(a.requestKey) { mutableStateOf(false) }
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().clip(Radius.sm).clickable { showWhy = !showWhy }
                    .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.why_ask), Modifier.weight(1f), style = DshType.xxs12, color = c.labelSecondary)
                    DIcon(if (showWhy) R.drawable.dsw_chevron_up_outline else R.drawable.dsw_chevron_down_outline,
                        size = 12.dp, tint = c.labelTertiary)
                }
                if (showWhy) Column(Modifier.padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    reasons.forEach { r ->
                        Text("· " + whyReason(r), style = DshType.xxs12, color = c.labelTertiary)
                    }
                    Text("· " + privacyFlow(context, a.toolName, a.outward), style = DshType.xxs12, color = c.labelTertiary)
                }
            }
        }
        if (plan != null && plan.items.size >= 2) FilePlanRows(plan, checked, { checked = it })
        ApprovalArguments(fullArgs, expanded) { expanded = !expanded }
        // say what "始终允许" would cover here, so the grant is never a blind whole-tool switch.
        a.scope?.let { scope ->
            val label = if (scope.resource == io.github.jackwener.dsh.core.session.ScopeKey.ANY)
                stringResource(R.string.grants_scope_any) else scope.resource
            Text(stringResource(R.string.approval_scope_note, label, a.scopeTtlMinutes), style = DshType.xs13, color = c.labelSecondary)
        }
        // Same idea one rung wider/stricter: task-scoped siblings, shown only when it covers more
        // than the anchor itself, with the exact tool list and resource printed before choosing it.
        if (a.intentScopes.size > 1) {
            val resource = a.intentScopes.first().resource
            val label = if (resource == io.github.jackwener.dsh.core.session.ScopeKey.ANY)
                stringResource(R.string.grants_scope_any) else resource
            Text(
                // The TTL is the real IntentGrants TTL carried on the card, never a hardcoded 30.
                stringResource(R.string.approval_intent_note, a.intentScopes.joinToString(", ") { it.tool }, label, a.intentTtlMinutes),
                style = DshType.xs13, color = c.labelSecondary,
            )
        }
        a.hint?.let { Text(stringResource(R.string.approval_denial_hint, it), style = DshType.xs13, color = c.labelSecondary) }
        if (a.crossAppRatified) Text(stringResource(R.string.approval_cross_app_hint), style = DshType.xs13, color = c.labelSecondary)
        // Ratification binds one exact call globally for 30 days (button says the duration); this
        // one line says the real scope. Only shown when the option is actually offered.
        if (a.canRatify) Text(stringResource(R.string.approval_ratify_note), style = DshType.xs13, color = c.labelSecondary)
    }) {
        if (plan != null && plan.items.size >= 2 && checked.isNotEmpty()) {
            DButton(stringResource(R.string.plan_run_selected, checked.size),
                { answered = true; onAnswer(ApprovalOutcome.SelectedPlan(checked)) },
                variant = BtnVariant.Primary, enabled = !answered)
        }
        if (!rejecting) {
            DButton(stringResource(R.string.reject), { rejecting = true }, variant = BtnVariant.Outline, enabled = !answered)
        } else {
            DButton(stringResource(R.string.reject_reason_not_needed),
                { answered = true; onAnswer(ApprovalOutcome.RejectReason("not_needed")) }, variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !answered)
            DButton(stringResource(R.string.reject_reason_risky),
                { answered = true; onAnswer(ApprovalOutcome.RejectReason("too_risky")) }, variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !answered)
            DButton(stringResource(R.string.reject_reason_wrong),
                { answered = true; onAnswer(ApprovalOutcome.RejectReason("wrong_arguments")) }, variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !answered)
            DButton(stringResource(R.string.reject), { answered = true; onAnswer(ApprovalOutcome.Reject) },
                variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !answered)
        }
        DButton(stringResource(R.string.allow_once), { answered = true; onAnswer(ApprovalOutcome.AllowOnce) },
            variant = if (a.canAlwaysAllow || (plan != null && plan.items.size >= 2)) BtnVariant.Outline else BtnVariant.Primary,
            enabled = !answered)
        if (a.canAlwaysAllow) DButton(stringResource(R.string.always_allow), { answered = true; onAnswer(ApprovalOutcome.AllowSession) }, enabled = !answered)
        if (a.intentScopes.size > 1) DButton(stringResource(R.string.approval_allow_intent),
            { answered = true; onAnswer(ApprovalOutcome.IntentGrant) },
            variant = BtnVariant.Outline, enabled = !answered)
        // Exact-call ratification (tool + both digests + foreground app) skips identical cards.
        if (a.canRatify) DButton(stringResource(R.string.approval_ratify),
            { answered = true; onAnswer(ApprovalOutcome.RatifyAndAllowOnce) },
            variant = BtnVariant.Ghost, size = BtnSize.Sm, enabled = !answered)
        if (a.untrustedSources.isNotEmpty()) {
            // Short label on the button; TalkBack reads the full truth: this run is re-reviewed,
            // the decision itself and later risk grading stay unchanged (B02 P-A1-10, D-02).
            val trustTurnDesc = stringResource(R.string.approval_trust_turn_desc)
            DButton(stringResource(R.string.approval_trust_turn),
                { answered = true; onTrustTurn(); onAnswer(ApprovalOutcome.Reject) },
                variant = BtnVariant.Ghost, size = BtnSize.Sm, enabled = !answered,
                modifier = Modifier.semantics { contentDescription = trustTurnDesc })
        }
        if (a.canTrustScreenTarget && a.screenTrustKey != null) DButton(stringResource(R.string.approval_trust_target),
            { answered = true; onTrustScreenTarget(a.screenTrustKey); onAnswer(ApprovalOutcome.AllowOnce) },
            variant = BtnVariant.Ghost, size = BtnSize.Sm, enabled = !answered)
    }
}

/** F-19 checklist for a bulk file_move plan: default none checked, explicit selection required. */
@Composable
private fun FilePlanRows(
    plan: FileMovePlan.Plan,
    checked: Set<Int>,
    onChange: (Set<Int>) -> Unit,
) {
    val c = Dsh.colors
    Column(Modifier.fillMaxWidth().clip(Radius.md).background(c.selector).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.plan_select_rows, plan.items.size),
                Modifier.weight(1f), style = DshType.xs13m, color = c.labelSecondary)
            Text(stringResource(if (checked.size == plan.items.size) R.string.plan_clear_all else R.string.plan_select_all),
                Modifier.pressable({
                    onChange(if (checked.size == plan.items.size) emptySet() else plan.items.indices.toSet())
                }, Radius.xs).padding(horizontal = 6.dp, vertical = 2.dp),
                style = DshType.xxs12, color = c.brandPrimary)
        }
        Column(Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            plan.items.forEachIndexed { i, item ->
                val on = i in checked
                Row(Modifier.fillMaxWidth().pressable({ onChange(if (on) checked - i else checked + i) }, Radius.xs)
                    .padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DCheckbox(on, null)
                    Text("${InvisibleText.strip(item.from)}  →  ${InvisibleText.strip(item.to)}",
                        style = DshType.xxs12, color = if (on) c.labelPrimary else c.labelSecondary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The composer slot's permission wait: the Shizuku guide for shell steps, else the Android permission card. */
@Composable
fun PermissionCard(
    p: PendingPermission,
    onAnswer: (Boolean) -> Unit,
    onStorageGrant: (String, io.github.jackwener.dsh.core.capability.tools.SafScope?, android.net.Uri?) -> Boolean = { _, _, _ -> true },
) {
    if (p.safPath != null) {
        StorageGrantCard(p, onGrant = { scope, uri -> onStorageGrant(p.requestKey, scope, uri) })
    } else if (p.what == SHIZUKU_WHAT) ShizukuCard(p, onAnswer) else SystemPermissionCard(p, onAnswer)
}

/** SAF 三档授权卡：本轮 / 本会话 / 全局 + 拒绝。选中档后拉起系统目录选择器，拿到 uri 再兑现。 */
@Composable
private fun StorageGrantCard(p: PendingPermission, onGrant: (io.github.jackwener.dsh.core.capability.tools.SafScope?, android.net.Uri?) -> Boolean) {
    val c = Dsh.colors
    val context = LocalContext.current
    var answered by remember(p.requestKey) { mutableStateOf(false) }
    /** 记录用户选中的档：选择器返回后才知道用哪个 scope 兑现。null 档 = 用户先点了档但还没选目录。 */
    var pendingScope by remember(p.requestKey) { mutableStateOf<io.github.jackwener.dsh.core.capability.tools.SafScope?>(null) }
    var mismatch by remember(p.requestKey) { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        // OpenDocumentTree returns one result per launch; null means the user cancelled.
        mismatch = !onGrant(pendingScope, uri)
        answered = !mismatch
    }
    fun decline() { answered = true; onGrant(null, null) }
    AttentionCard(stringResource(R.string.saf_grant_strip), answered, body = {
        val title = stringResource(ToolPresentation.info(p.toolName).title)
        val path = p.safPath
        Text(if (path.isNullOrBlank()) stringResource(R.string.saf_grant_any_body, title)
            else stringResource(R.string.saf_grant_body, title, path),
            style = DshType.s14m.copy(lineHeight = DshType.base16.lineHeight), color = c.labelPrimary)
        Text(stringResource(R.string.saf_grant_turn), style = DshType.xxs12, color = c.labelTertiary)
        if (mismatch) Text(stringResource(R.string.saf_grant_mismatch), style = DshType.xxs12, color = c.error)
    }) {
        DButton(stringResource(R.string.reject), ::decline, variant = BtnVariant.Outline, enabled = !answered)
        DButton(stringResource(R.string.saf_grant_turn), {
            pendingScope = io.github.jackwener.dsh.core.capability.tools.SafScope.Turn; pick.launch(null)
        }, variant = BtnVariant.Outline, enabled = !answered)
        DButton(stringResource(R.string.saf_grant_session), {
            pendingScope = io.github.jackwener.dsh.core.capability.tools.SafScope.Session; pick.launch(null)
        }, variant = BtnVariant.Outline, enabled = !answered)
        DButton(stringResource(R.string.saf_grant_global), {
            pendingScope = io.github.jackwener.dsh.core.capability.tools.SafScope.Global; pick.launch(null)
        }, enabled = !answered)
    }
}

/**
 * Just-in-time shell card: the Shizuku guide for the current state (install / open / authorize), or,
 * when DSH's own ADB channel is set up but cannot connect right now (#71), how to bring that back.
 * The waiting call resumes on its own once either is ready (ShellGate watches both); 不用了 lets
 * the tool take its non-shell path or tell the model, and is remembered for the session.
 */
@Composable
private fun ShizukuCard(p: PendingPermission, onAnswer: (Boolean) -> Unit) {
    val (access, s) = rememberShellState()
    val flow = rememberShellGuideFlow(access, s)
    val context = LocalContext.current
    val adb = remember { localAdbOf(context) }
    val a by adb.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var answered by remember(p.requestKey) { mutableStateOf(false) }
    // Someone who chose the ADB channel over Shizuku gets its guide, not "install Shizuku".
    val viaAdb = a.pairedOn && !a.ready && !s.ready && s == ShellState.NotInstalled
    AttentionCard(stringResource(R.string.shz_strip), answered || s.ready || a.ready, body = {
        if (viaAdb) {
            Text(stringResource(R.string.adb_jit_title), style = DshType.s14m.copy(lineHeight = DshType.base16.lineHeight), color = Dsh.colors.labelPrimary)
            Text(stringResource(R.string.adb_jit_body, stringResource(ToolPresentation.info(p.toolName).title)), style = DshType.xs13, color = Dsh.colors.labelSecondary)
            Text(localAdbStateLabel(context, a), style = DshType.xxs12, color = Dsh.colors.labelTertiary)
        } else {
            ShellGuideBody(s, stringResource(ToolPresentation.info(p.toolName).title), flow)
            if (adb.supported && a == LocalAdbState.NotPaired && !s.ready) Text(stringResource(R.string.adb_jit_alt), style = DshType.xxs12, color = Dsh.colors.labelTertiary)
        }
    }) {
        if (viaAdb) {
            DButton(stringResource(R.string.shz_decline), { answered = true; onAnswer(false) }, variant = BtnVariant.Outline, enabled = !answered)
            DButton(stringResource(R.string.shz_dev_options), { runCatching { context.startActivity(wirelessDebuggingIntent()) } }, variant = BtnVariant.Outline, enabled = !answered)
            DButton(stringResource(R.string.adb_retry), { scope.launch { adb.connect(userInitiated = true) } }, enabled = !answered && a != LocalAdbState.Connecting)
        } else ShellGuideActions(s, flow, onDecline = { answered = true; onAnswer(false) }, enabled = !answered)
    }
}

/**
 * Just-in-time Android permission card in the composer slot: 拒绝 / 去授权, then 继续 after the
 * user comes back from the system page (auto-continues when the permission is now granted).
 */
@Composable
private fun SystemPermissionCard(p: PendingPermission, onAnswer: (Boolean) -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    val zh = isZh()
    val item = remember(p.permissionId) { p.permissionId?.let { PermissionCatalog.byId(it) } }
    var launched by remember(p.requestKey) { mutableStateOf(false) }
    var answered by remember(p.requestKey) { mutableStateOf(false) }
    ReenableAfter(answered) { answered = false }
    /** "Don't ask again": the system dialog no longer shows, so 去授权 opens the app's settings page. */
    var blocked by remember(p.requestKey) { mutableStateOf(false) }
    val runtime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.values.any { it }) { answered = true; onAnswer(true) }
        else { launched = true; blocked = PermissionCatalog.permanentlyDenied(context, res.keys) }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, item, launched) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME && launched && !answered && item?.check?.invoke(context) == true) { answered = true; onAnswer(true) }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    AttentionCard(stringResource(R.string.perm_card_strip), answered, body = {
        Text(item?.title(zh) ?: p.what, style = DshType.s14m.copy(lineHeight = DshType.base16.lineHeight), color = c.labelPrimary)
        Text(stringResource(R.string.perm_card_body, stringResource(ToolPresentation.info(p.toolName).title)), style = DshType.xs13, color = c.labelSecondary)
        item?.why(zh)?.let { Text(it, style = DshType.xs13, color = c.labelTertiary) }
        if (blocked) Text(stringResource(R.string.perm_denied_forever), style = DshType.xxs12, color = c.labelSecondary)
        if (item?.restrictedSetting == true) Text(stringResource(R.string.restricted_hint), style = DshType.xxs12, color = c.labelSecondary)
        if (item == null) Text(stringResource(R.string.perm_card_manual), style = DshType.xxs12, color = c.labelSecondary)
    }) {
        DButton(stringResource(R.string.reject), { answered = true; onAnswer(false) }, variant = BtnVariant.Outline, enabled = !answered)
        if (item != null) DButton(stringResource(if (blocked) R.string.open_system_settings else R.string.go_grant), {
            val rt = item.runtime
            if (rt != null && !blocked) runtime.launch(rt.toTypedArray())
            else if (rt != null) runCatching { context.startActivity(PermissionCatalog.appDetails(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            else (item.intent(context) ?: PermissionCatalog.appDetails(context)).let { i ->
                runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { context.startActivity(PermissionCatalog.appDetails(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                launched = true
            }
        }, variant = if (launched) BtnVariant.Outline else BtnVariant.Primary, enabled = !answered)
        if (launched || item == null) DButton(stringResource(R.string.continue_), { answered = true; onAnswer(true) }, enabled = !answered)
    }
}

/**
 * Takeover card (docs/AGENT-SCREEN-V2.md §2): 跳过 / 我来处理, then — with the app on the user's
 * screen — 不做了 / 我自己做完了 / 处理好了.
 */
@Composable
fun TakeoverCard(t: PendingTakeover, onAnswer: (TakeoverAnswer) -> Unit) {
    val c = Dsh.colors
    var answered by remember(t.requestKey, t.stage) { mutableStateOf(false) }
    ReenableAfter(answered) { answered = false }
    fun answer(a: TakeoverAnswer) { answered = true; onAnswer(a) }
    AttentionCard(stringResource(R.string.takeover_title), answered, body = {
        Text(t.reason, style = DshType.s14m.copy(lineHeight = DshType.base16.lineHeight), color = c.labelPrimary)
        Tag(stringResource(takeoverKind(t.kind)), Tone.Warn)
        if (t.stage == PendingTakeover.Stage.HandedOver)
            Text(stringResource(if (t.moved) R.string.takeover_moved else R.string.takeover_here), style = DshType.xs13, color = c.labelSecondary)
    }) {
        if (t.stage == PendingTakeover.Stage.Asking) {
            DButton(stringResource(R.string.takeover_skip), { answer(TakeoverAnswer.Skip) }, variant = BtnVariant.Outline, enabled = !answered)
            DButton(stringResource(R.string.takeover_start), { answer(TakeoverAnswer.Start) }, enabled = !answered)
        } else {
            DButton(stringResource(R.string.takeover_abort), { answer(TakeoverAnswer.Abort) }, variant = BtnVariant.Outline, enabled = !answered)
            DButton(stringResource(R.string.takeover_done_by_user), { answer(TakeoverAnswer.DoneByUser) }, variant = BtnVariant.Outline, enabled = !answered)
            DButton(stringResource(R.string.takeover_handled), { answer(TakeoverAnswer.Handled) }, enabled = !answered)
        }
    }
}

private fun takeoverKind(kind: String) = when (kind) {
    "login" -> R.string.takeover_kind_login
    "captcha" -> R.string.takeover_kind_captcha
    "payment" -> R.string.takeover_kind_payment
    "secure_page" -> R.string.takeover_kind_secure_page
    "choose" -> R.string.takeover_kind_choose
    else -> R.string.takeover_kind_other
}

/** dsh QuestionComposer — replaces the composer: options with index badges, custom answer, pager. */
@Composable
fun QuestionCard(q: PendingQuestion, onSubmit: (Map<String, Pair<List<String>, String?>>) -> Unit, onSkip: () -> Unit) {
    val c = Dsh.colors
    // Drafts survive Activity recreation (rotation, background kill) without any store or migration.
    var page by rememberSaveable(q.requestKey) { mutableStateOf(0) }
    var selected by rememberSaveable(q.requestKey) { mutableStateOf(emptyMap<String, Set<String>>()) }
    var custom by rememberSaveable(q.requestKey) { mutableStateOf(emptyMap<String, String>()) }
    var submitting by remember(q.requestKey) { mutableStateOf(false) }
    var invalid by remember(q.requestKey) { mutableStateOf(false) }
    val question = q.questions.getOrNull(page) ?: return
    val settled = rememberSettled(400)
    LaunchedEffect(submitting) { if (submitting) { delay(15_000); submitting = false } }
    Column(Modifier.fillMaxWidth().ignoreTapsUntil(settled).elevated(Radius.xl, c.borderL2, 6.dp).clip(Radius.xl).background(c.inputMajor)) {
        Column(Modifier.weight(1f, fill = false).heightIn(max = 460.dp).verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 12.dp, top = 12.dp)) {
            question.header?.let { Text(it, style = DshType.xxxs11, color = c.labelTertiary) }
            Text(question.text, style = DshType.base16m.copy(fontSize = DshType.base16.fontSize * 0.94f, lineHeight = DshType.base16.lineHeight), color = c.labelPrimary)
            question.detail?.let { Text(it, Modifier.padding(top = 4.dp), style = DshType.xs13, color = c.labelSecondary) }
            Spacer(Modifier.size(8.dp))
            question.options.forEachIndexed { i, opt ->
                val on = opt.label in (selected[question.id] ?: emptySet())
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(Radius.md)
                    .then(if (on) Modifier.background(c.hover).border(Hairline, c.borderL2, Radius.md) else Modifier)
                    .pressable({
                        invalid = false
                        val cur = selected[question.id] ?: emptySet()
                        selected = selected + (question.id to if (question.multi) (if (on) cur - opt.label else cur + opt.label) else setOf(opt.label))
                    }, Radius.md).padding(6.dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (question.multi) Box(Modifier.padding(top = 4.dp)) { DCheckbox(on, null) }
                    else Box(Modifier.padding(top = 2.dp).size(20.dp).clip(Radius.xs).background(if (on) c.brandPrimary else c.selector), contentAlignment = Alignment.Center) {
                        Text("${i + 1}", style = DshType.xxs12m, color = if (on) c.labelOnPrimary else c.labelSecondary)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(opt.label, style = DshType.s14m.copy(lineHeight = DshType.body.lineHeight), color = c.labelPrimary)
                        opt.description?.let { Text(it, style = DshType.xs13, color = c.labelTertiary, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
                    }
                }
            }
            Box(Modifier.padding(vertical = 6.dp)) {
                DInput(custom[question.id] ?: "", { custom = custom + (question.id to it); invalid = false }, placeholder = stringResource(R.string.q_custom), singleLine = false)
            }
            if (invalid) Text(stringResource(R.string.q_invalid), style = DshType.xxs12, color = c.error)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (q.questions.size > 1) {
                IconBtn(R.drawable.dsw_chevron_left_outline, { page-- }, enabled = page > 0, contentDescription = stringResource(R.string.prev_question))
                Text("${page + 1} / ${q.questions.size}", style = DshType.xxs12, color = c.labelTertiary)
                IconBtn(R.drawable.dsw_chevron_right_outline, { page++ }, enabled = page < q.questions.lastIndex, contentDescription = stringResource(R.string.next))
            }
            Spacer(Modifier.weight(1f))
            DButton(stringResource(R.string.skip), onSkip, variant = BtnVariant.Outline, enabled = !submitting)
            Spacer(Modifier.width(8.dp))
            val last = page == q.questions.lastIndex
            DButton(stringResource(if (submitting) R.string.submitting else if (last) R.string.submit else R.string.next), {
                val has = !selected[question.id].isNullOrEmpty() || !custom[question.id].isNullOrBlank()
                if (!has) { invalid = true; return@DButton }
                if (!last) { page++; return@DButton }
                submitting = true
                onSubmit(q.questions.associate { it.id to ((selected[it.id]?.toList() ?: emptyList()) to custom[it.id]) })
            }, enabled = !submitting)
        }
    }
}

@Composable
fun FieldLabel(text: String) = Text(text, style = DshType.xs13.copy(fontWeight = FontWeight(500)), color = Dsh.colors.labelSecondary)

/** A card stays answered (buttons disabled) while the reply is in flight; re-enable if it is still here after a while. */
@Composable
private fun ReenableAfter(answered: Boolean, ms: Long = 15_000, reset: () -> Unit) {
    LaunchedEffect(answered) { if (answered) { delay(ms); reset() } }
}

@Composable
private fun whyReason(r: ApprovalExplanation.Reason): String = when (r.key) {
    "risk" -> stringResource(R.string.why_risk, r.arg.orEmpty())
    "outward" -> stringResource(R.string.why_outward)
    "unrestricted_shell" -> stringResource(R.string.why_unrestricted_shell)
    "no_finality" -> stringResource(R.string.why_no_finality)
    "unrestricted" -> stringResource(R.string.why_unrestricted)
    "untrusted" -> stringResource(R.string.why_untrusted, r.arg.orEmpty())
    "source" -> when (r.arg) {
        "local_structured" -> stringResource(R.string.why_source_local_structured)
        "local_notes" -> stringResource(R.string.why_source_local_notes)
        "external_media" -> stringResource(R.string.why_source_external_media)
        else -> r.key
    }
    "target" -> stringResource(R.string.why_target, r.arg.orEmpty())
    "unverifiable" -> stringResource(R.string.why_unverifiable)
    "rule" -> stringResource(R.string.why_rule, r.arg.orEmpty())
    "no_scope" -> stringResource(R.string.why_no_scope)
    "whole_tool" -> stringResource(R.string.why_whole_tool)
    "undoable" -> stringResource(R.string.approval_undoable_note)
    "irreversible" -> stringResource(R.string.approval_irreversible_note)
    else -> r.key
}

@Composable
private fun privacyFlow(context: android.content.Context, tool: String, outward: Boolean): String =
    when (ApprovalExplanation.privacyFlow(tool, outward)) {
        "outward" -> context.getString(R.string.privacy_flow_outward)
        "shell" -> context.getString(R.string.privacy_flow_shell)
        "local" -> context.getString(R.string.privacy_flow_local)
        "media" -> context.getString(R.string.privacy_flow_media)
        else -> context.getString(R.string.privacy_flow_text)
    }
