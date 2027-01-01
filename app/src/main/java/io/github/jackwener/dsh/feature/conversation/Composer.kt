package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.BusySend
import io.github.jackwener.dsh.core.data.Effort
import io.github.jackwener.dsh.core.provider.DEEPSEEK_MODELS
import io.github.jackwener.dsh.core.provider.EngineCatalog
import io.github.jackwener.dsh.core.provider.ModelChoice
import io.github.jackwener.dsh.core.provider.ModelSearch
import io.github.jackwener.dsh.core.provider.ModelSources
import io.github.jackwener.dsh.core.session.TodoDockMode
import io.github.jackwener.dsh.core.session.todoDockMode
import io.github.jackwener.dsh.core.provider.ModelReasoning
import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.provider.ReasoningLevels
import io.github.jackwener.dsh.core.designsystem.Chevron
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.MenuDivider
import io.github.jackwener.dsh.core.designsystem.ModelSourceTabs
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.MenuSectionTitle
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.RiskConfirmDialog
import io.github.jackwener.dsh.core.designsystem.elevated
import io.github.jackwener.dsh.core.designsystem.glow
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.model.SessionMode
import io.github.jackwener.dsh.core.session.QueuedMessage
import io.github.jackwener.dsh.core.session.TodoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

data class ImageAttachment(val mime: String, val base64: String, val thumb: Bitmap)

/** A document copied into the agent's home (`home/attachments`); referenced by path when sent. */
data class FileAttachment(val name: String, val path: String, val size: Long)

const val MAX_IMAGES = 4

/**
 * 编辑 (#2): the message being edited, by its dsh id; its text is the draft. [attachments]: the original's
 * images and files (dsh's content blocks), sent again unless the user drops them.
 */
data class EditTarget(val messageId: String, val attachments: List<kotlinx.serialization.json.JsonObject>)

@Stable
class ComposerState {
    /**
     * The draft with its caret and selection, owned by the editor (#90). The legacy String/TextFieldValue
     * BasicTextField turns hardware-keyboard arrows into focus moves (its D-pad handling); this one edits.
     */
    val editor = TextFieldState()
    /** The draft's text; setting it (a pick, voice, a queued message) puts the caret at the end. */
    var text: String
        get() = editor.text.toString()
        set(v) { if (!editor.text.contentEquals(v)) editor.setTextAndPlaceCursorAtEnd(v) }
    val images = mutableStateListOf<ImageAttachment>()
    val files = mutableStateListOf<FileAttachment>()
    /** Picked attachments still decoding / copying; Send waits for them. */
    var pending by mutableStateOf(0)
    /** Editing a sent message (#2): Send makes a new version of the conversation instead of a new message. */
    var editing by mutableStateOf<EditTarget?>(null)
    /** Bumped to put the cursor in the editor with the keyboard up (编辑). */
    var focusRequest by mutableStateOf(0)
    val isEmpty get() = text.isBlank() && images.isEmpty() && files.isEmpty() && editing?.attachments.isNullOrEmpty()
    fun clear() { text = ""; images.clear(); files.clear(); editing = null }

    /** 编辑 on a sent message: its text in the editor, its attachments kept. */
    fun edit(target: EditTarget, text: String) {
        this.text = text
        editing = target
        focusRequest++
    }

    /** The text to send: the draft plus a reference line per attached file. */
    fun outgoingText(context: Context): String = buildString {
        append(text.trim())
        files.forEach { f -> if (isNotEmpty()) append('\n'); append(context.getString(R.string.attached_file, f.path)) }
    }
}

/**
 * Drafts per session: memory for instant switching, plus a local SharedPreferences copy so a draft
 * survives a cold start. Only the text is persisted (attachments are process-local).
 */
private object Drafts {
    private const val PREFS = "composer_drafts"
    private const val PREFIX = "draft:"
    private val map = HashMap<String, ComposerState>()
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun of(key: String, context: Context? = null) = map.getOrPut(key) {
        ComposerState().also { s ->
            val stored = context?.let { prefs(it).getString(PREFIX + key, null) }
            if (!stored.isNullOrEmpty()) s.text = stored
        }
    }
    fun persist(context: Context, key: String, text: String) {
        val p = prefs(context).edit()
        if (text.isEmpty()) p.remove(PREFIX + key) else p.putString(PREFIX + key, text)
        p.apply()
    }
}

/** The composer draft for [key] (a session id); text survives process death and cold start. */
@Composable
fun rememberComposerState(key: String): ComposerState {
    val context = LocalContext.current.applicationContext
    val state = remember(key) { Drafts.of(key, context) }
    var saved by androidx.compose.runtime.saveable.rememberSaveable(key) { mutableStateOf(state.text) }
    androidx.compose.runtime.LaunchedEffect(state, context) {
        if (state.text.isEmpty() && saved.isNotEmpty()) state.text = saved
        androidx.compose.runtime.snapshotFlow { state.text }.collectLatest { text ->
            saved = text
            kotlinx.coroutines.delay(250)
            Drafts.persist(context, key, text)
        }
    }
    androidx.compose.runtime.DisposableEffect(state, context) {
        onDispose { Drafts.persist(context, key, state.text) }
    }
    return state
}

/**
 * True once [ms] have passed since this composable appeared. The composer slot swaps cards for
 * the composer in place, so a tap aimed at a card button (允许一次 …) can land on whatever moved
 * under the finger; controls ignore taps until the slot has settled.
 */
@Composable
fun rememberSettled(ms: Long = 600): () -> Boolean {
    val since = remember { android.os.SystemClock.uptimeMillis() }
    return { android.os.SystemClock.uptimeMillis() - since >= ms }
}

/** DeepSeek models shown by the model chip (dsh ui-model-selection); third-party ones come from Settings.providers. */
val Models = DEEPSEEK_MODELS
fun modelLabel(id: String) = Models.firstOrNull { it.first == id }?.second ?: id

object PresetUi {
    @DrawableRes fun icon(p: PermissionPreset) = when (p) {
        PermissionPreset.ReadOnly -> R.drawable.dsw_perm_read_only
        PermissionPreset.Ask -> R.drawable.dsw_perm_workspace_write
        PermissionPreset.Full -> R.drawable.dsw_perm_full_access
    }
    fun label(p: PermissionPreset) = when (p) {
        PermissionPreset.ReadOnly -> R.string.preset_read_only
        PermissionPreset.Ask -> R.string.preset_ask
        PermissionPreset.Full -> R.string.preset_full
    }
    fun desc(p: PermissionPreset) = when (p) {
        PermissionPreset.ReadOnly -> R.string.preset_read_only_desc
        PermissionPreset.Ask -> R.string.preset_ask_desc
        PermissionPreset.Full -> R.string.preset_full_desc
    }
}

/** One entry of the "+" menu / "/" commands; [add]: attaches something (the menu's first section). */
data class ComposerCommand(val id: String, val label: String, @DrawableRes val icon: Int, val description: String? = null, val add: Boolean = false, val run: () -> Unit)

/** "/" commands in the composer: the draft is "/" plus at most one word; any other text is just text. */
object SlashCommands {
    /** The word after a leading "/", or null when the draft is not a command being typed. */
    fun query(text: String): String? = if (text.startsWith("/") && text.drop(1).none { it.isWhitespace() || it == '/' }) text.drop(1) else null

    /** [id] (English) starts with [query], or the shown [label] contains it. */
    fun matches(query: String, id: String, label: String): Boolean =
        query.isEmpty() || id.startsWith(query, ignoreCase = true) || label.contains(query, ignoreCase = true)
}

/** Actions reachable from "/" commands and the "+" panel (the panel shows the attachment + session subset). */
data class ComposerActions(
    val onNewSession: (() -> Unit)? = null,
    val onTrajectory: (() -> Unit)? = null,
    val onAutomation: (() -> Unit)? = null,
    /** 工作目录 (#76): picks the conversation's folder; [workingDirectory] is the current one as shown. */
    val onWorkingDirectory: (() -> Unit)? = null,
    val workingDirectory: String? = null,
    /** 用量 (#91): opens the conversation's usage sheet; [usageSummary] is its line in the menu. */
    val onUsage: (() -> Unit)? = null,
    val usageSummary: String? = null,
    /** #15: toggle automatic translation of expanded thinking. */
    val autoTranslate: Boolean = false,
    val onAutoTranslate: (() -> Unit)? = null,
    /** F-02: let the user pick read-only device facts to attach (local conversations only). */
    val onStatusBundle: (() -> Unit)? = null,
)

/**
 * dsh InputBar: R28 card on the input-major fill with the soft elevation; editor on top,
 * toolbar below: [+] [permission chip] [mode chip] … [context ring] [model chip] [send/stop 34].
 */
@Composable
fun Composer(
    state: ComposerState,
    running: Boolean,
    preset: PermissionPreset,
    onPreset: (PermissionPreset) -> Unit,
    model: ModelChoice,
    /** Third-party providers; their enabled models are listed under the provider's name. */
    providers: List<ProviderConfig>,
    /** Per-conversation full capability override (null = follow [defaultFullCapability]); runtime only. */
    fullCapability: Boolean? = null,
    defaultFullCapability: Boolean = false,
    onFullCapability: (Boolean?) -> Unit = {},
    /**
     * Models the engine's own directory lists and the app has no provider entry for (a plugin's adapters,
     * `android/models/list`): one read-only section each, after the app's providers. The app keeps no list of
     * them — they are whatever the engine answers now.
     */
    engineProviders: List<EngineCatalog.EngineProvider> = emptyList(),
    /** The model menu opened: ask the engine for its current directory (a plugin's catalog changes daily). */
    onRefreshModels: () -> Unit = {},
    effort: Effort,
    /** (provider route id or "" for DeepSeek, model id). */
    onModel: (String, String) -> Unit,
    onEffort: (Effort) -> Unit,
    contextTokens: Long,
    onSend: () -> Unit,
    onStop: () -> Unit,
    /** 暂停/持有当前回合（保留部分输出，区别于放弃式的 stop）。 */
    held: Boolean = false,
    onHold: () -> Unit = {},
    /** 继续被持有的会话（保留部分输出重开回合）。 */
    onResume: () -> Unit = {},
    /** Selected send行为 while a turn runs; long-pressing Send offers the other two. */
    busySend: BusySend = BusySend.Steer,
    onSendWith: (BusySend) -> Unit = {},
    modifier: Modifier = Modifier,
    hero: Boolean = false,
    actions: ComposerActions = ComposerActions(),
    placeholder: String = stringResource(R.string.composer_hint_short),
    showChips: Boolean = true,
    /** Send is allowed with an empty draft (e.g. the quick panel carries shared content). */
    canSendEmpty: Boolean = false,
    /** The conversation runs: a model/effort change applies from its next step (ConversationController.modelChangePending). */
    modelChangePending: Boolean = running,
    /** The conversation's session mode (null hides the mode chip) and the modes it can switch to. */
    mode: SessionMode? = null,
    modes: List<SessionMode> = emptyList(),
    /** The conversation has started: the mode is shown but cannot change. */
    modeLocked: Boolean = false,
    onMode: (String) -> Unit = {},
    onManageModes: (() -> Unit)? = null,
    /** Speech input (mic button + status line); null hides it. */
    voice: io.github.jackwener.dsh.feature.voice.VoiceInput? = null,
    /** The selected third-party model's levels as the engine reported them (null / empty: no 推理强度 section). */
    reasoning: ModelReasoning? = null,
    /** Its saved level (null = the model's default); a level it no longer offers shows as 默认. */
    reasoningChoice: String? = null,
    onReasoning: (String?) -> Unit = {},
    /** A line about the conversation's model shown above the editor (its own model is gone, #53); null = none. */
    modelNotice: String? = null,
    /**
     * Remote mode (#51): the conversation runs on a computer's dsh, named by this label (host · model). Its model
     * is the host's, so the chip only shows it; files on the phone cannot be referenced there (images are sent).
     */
    remoteLabel: String? = null,
    /** Third-party plugins' "/" commands (#100): listed after the app's; picking one starts the line in the draft. */
    pluginCommands: List<io.github.jackwener.dsh.core.extensions.PluginCommand> = emptyList(),
    /** The "/" list opened: a plugin's commands come and go, so ask again. */
    onSlash: () -> Unit = {},
    /** Editor focus changed; the bottom dock uses it to expand the narrow composer on demand. */
    onFocusChange: (Boolean) -> Unit = {},
    /** Show the extra setting chips; the bottom dock reveals them only while preparing input. */
    expanded: Boolean = true,
) {
    val c = Dsh.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var plusOpen by remember { mutableStateOf(false) }
    var presetOpen by remember { mutableStateOf(false) }
    var modelOpen by remember { mutableStateOf(false) }
    var modelQuery by remember { mutableStateOf("") }
    var modelSource by remember(modelOpen) { mutableStateOf(ModelSources.sourceIdOf(model)) }
    androidx.compose.runtime.LaunchedEffect(modelOpen) { if (!modelOpen) modelQuery = "" }
    // A plugin's catalog changes from day to day: the list is the engine's, fetched again each time it opens.
    androidx.compose.runtime.LaunchedEffect(modelOpen) { if (modelOpen) onRefreshModels() }
    var modeOpen by remember { mutableStateOf(false) }
    var sendModesOpen by remember { mutableStateOf(false) }
    var confirmFull by remember { mutableStateOf(false) }
    var confirmFullCapability by remember { mutableStateOf(false) }
    val settled = rememberSettled()
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val toKeyboard = { runCatching { focus.requestFocus() }; keyboard?.show(); Unit }
    // At rest the editor is not composed; tapping the placeholder expands first, then focuses it.
    var focusPending by remember { mutableStateOf(false) }
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var editorOrigin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    var columnOrigin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val touchSlop = LocalViewConfiguration.current.touchSlop
    androidx.compose.runtime.LaunchedEffect(expanded, focusPending) {
        if (expanded && focusPending) { focusPending = false; toKeyboard() }
    }
    // Speech found no recognizer: fall back to typing.
    val noRecognizer = (voice?.state as? io.github.jackwener.dsh.feature.voice.VoiceState.Failed)?.error == io.github.jackwener.dsh.feature.voice.VoiceError.NoRecognizer
    androidx.compose.runtime.LaunchedEffect(noRecognizer) { if (noRecognizer) toKeyboard() }
    androidx.compose.runtime.LaunchedEffect(state.focusRequest) { if (state.focusRequest > 0) toKeyboard() }
    androidx.compose.runtime.LaunchedEffect(state.editing) { if (state.editing != null) voice?.cancel() }
    androidx.compose.runtime.DisposableEffect(voice) { onDispose { voice?.cancel() } }
    // A preset change from elsewhere (session switch, approval) drops any half-finished choice.
    androidx.compose.runtime.LaunchedEffect(preset) { presetOpen = false; confirmFull = false; confirmFullCapability = false }

    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_IMAGES)) { uris ->
        scope.launch { addImages(context, state, uris) }
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { addFile(context, state, uri) }
    }
    // 拍照 (#96): the camera app writes into our cache through FileProvider; the path is saved in case it outlives us.
    var photoPath by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { _ ->
        // Not the result code: some camera apps report it wrongly; a written file is the photo.
        val f = photoPath?.let(::File)
        photoPath = null
        if (f != null) scope.launch { try { if (f.length() > 0) addImages(context, state, listOf(Uri.fromFile(f))) } finally { f.delete() } }
    }

    val launchImages = { pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    val launchFile = { pickFile.launch(arrayOf("*/*")) }
    val launchCamera = {
        if (state.images.size + state.pending >= MAX_IMAGES) {
            android.widget.Toast.makeText(context, context.getString(R.string.images_limit, MAX_IMAGES), android.widget.Toast.LENGTH_SHORT).show()
        } else {
            val f = newPhotoFile(context)
            photoPath = f.path
            runCatching { takePhoto.launch(androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", f)) }.onFailure {
                photoPath = null
                android.widget.Toast.makeText(context, R.string.camera_unavailable, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
    // "/" commands: the full command list for typing; the "+" panel below curates the common entries.
    val commands = buildList {
        add(ComposerCommand("image", stringResource(R.string.menu_image), R.drawable.dsw_fullscreen_outline, add = true) {
            launchImages()
        })
        add(ComposerCommand("camera", stringResource(R.string.menu_camera), R.drawable.dsw_camera_outline, add = true) {
            launchCamera()
        })
        if (remoteLabel == null) add(ComposerCommand("file", stringResource(R.string.menu_file), R.drawable.dsw_paperclip_outline, add = true) { launchFile() })
        if (showChips) {
            add(ComposerCommand("permission", stringResource(R.string.cmd_permission), R.drawable.dsw_shield_outline, stringResource(R.string.cmd_permission_desc)) { presetOpen = true })
            if (mode != null) add(ComposerCommand("mode", stringResource(R.string.mode_menu_title), ModeUi.icon(mode),
                if (modeLocked) stringResource(R.string.mode_locked) else stringResource(R.string.mode_menu_hint)) { modeOpen = true })
        }
        actions.onNewSession?.let { add(ComposerCommand("new", stringResource(R.string.new_session), R.drawable.dsw_new_chat_outline, run = it)) }
        actions.onTrajectory?.let { add(ComposerCommand("trajectory", stringResource(R.string.view_trajectory), R.drawable.dsw_inspect_outline, stringResource(R.string.cmd_trajectory_desc), run = it)) }
        actions.onUsage?.let { add(ComposerCommand("usage", stringResource(R.string.usage_cmd), R.drawable.dsw_gauge_outline, actions.usageSummary, run = it)) }
        actions.onWorkingDirectory?.let { add(ComposerCommand("cwd", stringResource(R.string.workdir_cmd), R.drawable.dsw_folder_open_outline,
            stringResource(R.string.workdir_cmd_desc, actions.workingDirectory ?: "~"), run = it)) }
        actions.onAutomation?.let { add(ComposerCommand("automation", stringResource(R.string.automation), R.drawable.dsw_clock_outline, run = it)) }
        actions.onAutoTranslate?.let { on ->
            add(ComposerCommand("auto_translate", stringResource(R.string.auto_translate_thinking), R.drawable.dsw_think_outline,
                stringResource(if (actions.autoTranslate) R.string.on else R.string.off), run = on))
        }
    }
    // "/" + a word: the matching commands, listed in the card above the editor (#76). Not a popup: a popup
    // takes the keyboard's taps as taps outside it and closed (and cleared the "/") on the next key.
    val slashQuery = if (state.editing != null) null else SlashCommands.query(state.text)
    androidx.compose.runtime.LaunchedEffect(slashQuery != null) { if (slashQuery != null) onSlash() }
    // A plugin's command runs once sent (with its input after it), so picking one writes "/name " (dismissing the "/" list).
    val pluginEntries = pluginCommands.map { p ->
        ComposerCommand(p.name, "/${p.name}", R.drawable.dsw_cordis_plugin_outline,
            listOfNotNull(p.description.takeIf { it.isNotBlank() }, p.hint, stringResource(R.string.slash_plugin_command, p.plugin)).joinToString(" · ")) {
            state.text = "/${p.name} "
        }
    }
    val slash = slashQuery?.let { q -> (commands + pluginEntries).filter { SlashCommands.matches(q, it.id, it.label) } }.orEmpty()

    Column(
        modifier.fillMaxWidth().elevated(Radius.panel, c.borderL2, 8.dp).clip(Radius.panel).background(c.inputMajor)
            .padding(top = if (expanded) 8.dp else 0.dp)
            .onGloballyPositioned { columnOrigin = it.positionInRoot() }
            // The whole composer surface is tappable, not just the placeholder text or the button row.
            // Main pass: children (send, chips, plus, editor) consume their own taps first, so this
            // only sees taps on blank padding/space and places the caret at the tapped character.
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true)
                    val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                    if ((up.position - down.position).getDistance() > touchSlop) return@awaitEachGesture
                    if (!settled()) return@awaitEachGesture
                    val layout = textLayout
                    if (expanded && layout != null) {
                        val x = (up.position.x - editorOrigin.x).coerceAtLeast(0f)
                        val y = (up.position.y - editorOrigin.y).coerceAtLeast(0f)
                        val offset = layout.getOffsetForPosition(androidx.compose.ui.geometry.Offset(x, y))
                            .coerceIn(0, state.editor.text.length)
                        // Never write back state.text: that replaces the editor and resets the caret.
                        state.editor.edit { placeCursorBeforeCharAt(offset) }
                        toKeyboard()
                    } else {
                        focusPending = true
                        onFocusChange(true)
                    }
                }
            },
    ) {
        if (slash.isNotEmpty()) Column(Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 2.dp)) {
            slash.forEach { cmd -> MenuItem(cmd.label, { voice?.cancel(); state.text = ""; cmd.run() }, cmd.icon, cmd.description) }
        }
        state.editing?.let { e -> EditStrip(e, onCancel = { state.clear() }, onDropAttachments = { state.editing = e.copy(attachments = emptyList()) }) }
        if (state.images.isNotEmpty() || state.files.isNotEmpty() || state.pending > 0) Row(Modifier.padding(horizontal = 10.dp, vertical = 2.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val removeLabel = stringResource(R.string.remove_attachment)
            state.images.forEach { img ->
                Box(Modifier.size(64.dp)) {
                    androidx.compose.foundation.Image(img.thumb.asImageBitmap(), null, Modifier.size(64.dp).clip(Radius.xl), contentScale = ContentScale.Crop)
                    Box(Modifier.align(Alignment.TopEnd).padding(2.dp).size(18.dp).clip(CircleShape).background(Color(0x99000000)).pressable({ state.images.remove(img) }, CircleShape),
                        contentAlignment = Alignment.Center) { DIcon(R.drawable.dsw_close_outline, size = 10.dp, tint = Color.White, contentDescription = removeLabel) }
                }
            }
            repeat(state.pending) {
                Box(Modifier.size(64.dp).clip(Radius.xl).background(c.selector), contentAlignment = Alignment.Center) { io.github.jackwener.dsh.core.designsystem.Spinner(16.dp) }
            }
            // dsh file chip: name + size, removable.
            state.files.forEach { f ->
                Row(Modifier.height(40.dp).widthIn(max = 220.dp).clip(Radius.md).background(c.selector).padding(start = 10.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    DIcon(R.drawable.dsw_paperclip_outline, size = 14.dp, tint = c.labelSecondary)
                    Spacer(Modifier.width(6.dp))
                    Column(Modifier.weight(1f, fill = false)) {
                        Text(f.name, style = DshType.xxs12m, color = c.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(android.text.format.Formatter.formatShortFileSize(context, f.size), style = DshType.tiny10, color = c.labelTertiary, maxLines = 1)
                    }
                    IconBtn(R.drawable.dsw_close_outline, { state.files.remove(f) }, size = 32.dp, iconSize = 12.dp, contentDescription = removeLabel)
                }
            }
        }
        if (modelNotice != null) Text(modelNotice, Modifier.padding(horizontal = 14.dp, vertical = 4.dp), style = DshType.xxs12, color = c.amber)
        // #39: a text-only model gets "[image omitted …]" instead of the picture; say so before it is sent.
        if ((state.images.isNotEmpty() || state.pending > 0) && !model.acceptsImages) Text(
            stringResource(if (model.isDeepSeek) R.string.images_text_only_deepseek else R.string.images_text_only,
                if (model.isDeepSeek) modelLabel(model.model) else model.label),
            Modifier.padding(horizontal = 14.dp, vertical = 4.dp), style = DshType.xxs12, color = c.amber)
        // At rest the composer is a single compact pill (README); focusing or carrying a draft
        // reveals the editor row and the extra setting chips.
        if (expanded) {
            BasicTextField(
                state.editor,
                Modifier.fillMaxWidth().heightIn(min = 52.dp, max = 216.dp)
                    .padding(start = 14.dp, end = 8.dp, top = 4.dp).focusRequester(focus)
                    .onFocusChanged { onFocusChange(it.isFocused) },
                textStyle = DshType.base16.copy(color = c.labelPrimary),
                cursorBrush = SolidColor(c.business),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                onTextLayout = { getLayout -> textLayout = getLayout() },
                // Programmatic edits don't pass here: this marks real keystrokes so a pending card can
                // wait for the user to finish the draft instead of stealing the composer mid-typing.
                inputTransformation = InputTransformation {
                    io.github.jackwener.dsh.core.platform.DshUi.noteTyping("composer@${System.identityHashCode(state)}")
                    if (voice != null && voice.active && !asCharSequence().contentEquals(originalText)) voice.onUserEdit()
                },
                decorator = { inner ->
                    Box(Modifier.onGloballyPositioned { editorOrigin = it.positionInRoot() - columnOrigin }) {
                        if (state.editor.text.isEmpty()) Text(placeholder, style = DshType.base16, color = c.labelCaption, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        inner()
                    }
                },
            )
            if (voice != null) io.github.jackwener.dsh.feature.voice.VoiceStrip(voice, toKeyboard)
            Spacer(Modifier.height(10.dp))
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
        // dsh control-row layout: labels only appear when the expanded composer is wide enough to
        // hold them without squeezing the model chip or the trailing actions.
        val narrow = maxWidth < 500.dp
        val compactRing = maxWidth < 360.dp
        val compactModel = maxWidth < 420.dp
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 8.dp, end = 8.dp, bottom = if (expanded) 8.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (narrow) 4.dp else 6.dp)) {
            Box {
                Box(Modifier.size(32.dp).clip(CircleShape).background(c.hoverSolid)
                    .border(io.github.jackwener.dsh.core.designsystem.Hairline, c.borderL1, CircleShape)
                    .pressable({ if (settled()) plusOpen = true }, CircleShape), contentAlignment = Alignment.Center) {
                    DIcon(R.drawable.dsw_plus_outline, size = 15.dp, tint = c.labelPrimary, contentDescription = stringResource(R.string.plus_hint))
                }
                // Compact "+" panel: three attachment tiles, then only the session tools that belong here.
                DMenu(plusOpen, { plusOpen = false }, Modifier.width(268.dp)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        PlusTile(R.drawable.dsw_fullscreen_outline, stringResource(R.string.menu_image), Modifier.weight(1f)) { plusOpen = false; launchImages() }
                        PlusTile(R.drawable.dsw_camera_outline, stringResource(R.string.menu_camera), Modifier.weight(1f)) { plusOpen = false; launchCamera() }
                        if (remoteLabel == null) PlusTile(R.drawable.dsw_paperclip_outline, stringResource(R.string.menu_file), Modifier.weight(1f)) { plusOpen = false; launchFile() }
                    }
                    val onStatus = actions.onStatusBundle
                    if (remoteLabel == null && onStatus != null) {
                        MenuDivider()
                        MenuItem(stringResource(R.string.status_bundle_title), { plusOpen = false; onStatus() }, R.drawable.dsw_gauge_outline)
                    }
                    if (actions.onUsage != null || actions.onAutoTranslate != null) {
                        MenuDivider()
                        MenuSectionTitle(stringResource(R.string.sessions))
                        actions.onUsage?.let { onUsage ->
                            MenuItem(stringResource(R.string.usage_cmd), { plusOpen = false; onUsage() }, R.drawable.dsw_gauge_outline, actions.usageSummary)
                        }
                        actions.onAutoTranslate?.let { onTranslate ->
                            MenuItem(stringResource(R.string.auto_translate_thinking), { plusOpen = false; onTranslate() }, R.drawable.dsw_think_outline,
                                stringResource(if (actions.autoTranslate) R.string.on else R.string.off))
                        }
                    }
                }
            }
            if (!expanded) {
                // The thin capsule keeps the draft visible; an overlong draft is ellipsized on one
                // line and expands to the full editor when tapped.
                Text(state.editor.text.toString().ifBlank { placeholder }, Modifier.weight(1f).padding(horizontal = 4.dp)
                    .pressable({ focusPending = true; onFocusChange(true) }),
                    style = DshType.base16, color = c.labelCaption, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (showChips && expanded) Box {
                // Full access is marked by the warn tone; on narrow screens every mode is icon-only.
                val full = preset == PermissionPreset.Full
                Chip(PresetUi.icon(preset), if (narrow) null else stringResource(PresetUi.label(preset)), { if (settled()) presetOpen = true },
                    description = stringResource(R.string.permission_chip_desc, stringResource(PresetUi.label(preset))) +
                        if (fullCapability ?: defaultFullCapability) " · " + stringResource(R.string.full_capability) else "",
                    tint = if (full) c.warnLabel else c.labelSecondary, background = if (full) c.warnTertiary else Color.Transparent)
                DMenu(presetOpen, { presetOpen = false }, Modifier.widthIn(max = 220.dp), maxHeight = 280.dp) {
                    PermissionPreset.entries.forEach { p ->
                        MenuItem(stringResource(PresetUi.label(p)), {
                            presetOpen = false
                            if (p == PermissionPreset.Full && preset != PermissionPreset.Full) confirmFull = true else onPreset(p)
                        }, PresetUi.icon(p), selected = p == preset)
                    }
                    MenuDivider()
                    MenuSectionTitle(stringResource(R.string.full_capability))
                    MenuItem(stringResource(R.string.full_capability_inherit, stringResource(if (defaultFullCapability) R.string.on else R.string.off)),
                        { presetOpen = false; onFullCapability(null) }, null, selected = fullCapability == null)
                    MenuItem(stringResource(R.string.full_capability_on), {
                        presetOpen = false
                        if (fullCapability != true) confirmFullCapability = true
                    }, R.drawable.dsw_perm_full_access, selected = fullCapability == true)
                    MenuItem(stringResource(R.string.full_capability_off), { presetOpen = false; onFullCapability(false) },
                        null, selected = fullCapability == false)
                }
            }
            if (showChips && expanded && mode != null) ModeChip(mode, modes, modeLocked, narrow, onMode, onManageModes, modeOpen, { modeOpen = it }, settled)
            // The model chip takes only the space left, so Send always stays on screen.
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)) {
            if (showChips && expanded && remoteLabel != null) Text(remoteLabel, Modifier.weight(1f, fill = false).padding(horizontal = 6.dp), style = DshType.xs13m,
                color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (showChips && remoteLabel == null) Box(Modifier.weight(1f, fill = false)) {
                // Third-party models: the levels the engine reports for them (#46); the chip names the level in effect.
                val defaultLabel = stringResource(R.string.effort_default)
                val reasoningMenu = if (model.isDeepSeek) null else ReasoningLevels.menu(reasoning, reasoningChoice, defaultLabel)
                val effortLabel = if (model.isDeepSeek) effort.label
                    else reasoning?.let { r -> r.level(ReasoningLevels.effective(r, reasoningChoice) ?: r.default)?.name }.orEmpty()
                // A DeepSeek model shows its dsh name; anything else the name the engine or the provider gives it.
                val chipLabel = if (model.isDeepSeek) modelLabel(model.model) else model.label
                val modelDesc = stringResource(R.string.model_chip_desc, chipLabel, effortLabel)
                if (!expanded || compactModel) {
                    // At rest the model control converges to a single icon; the long model/effort
                    // label appears only when the expanded composer has room for it.
                    Box(Modifier.size(32.dp).clip(CircleShape).background(c.hoverSolid)
                        .border(io.github.jackwener.dsh.core.designsystem.Hairline, c.borderL1, CircleShape)
                        .pressable({ if (settled()) modelOpen = true }, CircleShape)
                        .semantics { contentDescription = modelDesc }, contentAlignment = Alignment.Center) {
                        DIcon(R.drawable.dsw_data_outline, size = 15.dp, tint = c.labelSecondary,
                            contentDescription = null)
                    }
                } else {
                    Row(Modifier.heightIn(min = 32.dp).widthIn(max = 200.dp).clip(CircleShape)
                        .background(c.hoverSolid).border(io.github.jackwener.dsh.core.designsystem.Hairline, c.borderL1, CircleShape)
                        .pressable({ if (settled()) modelOpen = true }, CircleShape)
                        .semantics(mergeDescendants = true) { contentDescription = modelDesc }.padding(start = 10.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        DIcon(R.drawable.dsw_data_outline, size = 14.dp, tint = c.labelSecondary)
                        Spacer(Modifier.width(4.dp))
                        Text(chipLabel.removePrefix("DeepSeek-"), Modifier.weight(1f, fill = false), style = DshType.xs13m, color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (effortLabel.isNotEmpty()) {
                            Spacer(Modifier.width(4.dp))
                            Text(effortLabel, style = DshType.xs13m, color = c.labelCaption, maxLines = 1)
                        }
                        Chevron(Modifier.padding(start = 2.dp), size = 12.dp)
                    }
                }
                // N-9: cap the picker by the height this window actually has left (minus IME/navigation
                // occlusion) instead of a fixed half-screen. The search bar stays fixed; only the list
                // below scrolls, and its cap leaves room for the search bar and menu padding so the
                // whole popup fits inside DMenu's cap.
                val density = LocalDensity.current
                val windowHeightPx = LocalWindowInfo.current.containerSize.height
                // adjustResize 下 containerSize 已随 IME/导航栏收缩；再减一次 inset 会双重扣减，
                // 且 IME 动画期间每帧变化导致菜单高度抖动。只有容器尺寸尚未上报时才用 inset 兜底。
                val fallback = windowHeightPx <= 0
                val windowHeightDp = if (!fallback) with(density) { windowHeightPx.toDp().value }
                    else LocalConfiguration.current.screenHeightDp.toFloat()
                val imeBottomDp = if (fallback) with(density) { WindowInsets.ime.getBottom(density).toDp().value } else 0f
                val navBottomDp = if (fallback) with(density) { WindowInsets.navigationBars.getBottom(density).toDp().value } else 0f
                val menuMaxHeight = ModelPickerMetrics.menuMaxHeightDp(windowHeightDp, imeBottomDp, navBottomDp).dp
                DMenu(modelOpen, { modelOpen = false }, maxHeight = menuMaxHeight) {
                    val sources = ModelSources.build(providers, engineProviders, model)
                    val active = sources.firstOrNull { it.id == modelSource } ?: sources.first()
                    val searchable = ModelSearch.shown(sources.sumOf { it.models.size })
                    if (searchable) DInput(modelQuery, { modelQuery = it }, Modifier.padding(horizontal = 8.dp, vertical = 4.dp).width(232.dp),
                        placeholder = stringResource(R.string.search_models), minHeight = 34.dp)
                    val q = if (searchable) modelQuery else ""
                    ModelSourceTabs(sources.map { it.id to it.label }, active.id, onSelect = { modelSource = it; modelQuery = "" })
                    val visible = active.models.filter { m -> ModelSearch.matches(q, m.id, m.label, m.description, active.label) }
                    // DropdownMenu already wraps its content Column in a verticalScroll; nesting an
                    // unconstrained scroll inside it would fight over drags. Constrain the content to the
                    // popup's cap and keep a single scrolling region for the list, so the outer scroll has
                    // no range left and only this list moves. Effort sections stay inside the list and
                    // remain reachable by scrolling.
                    Column(
                        Modifier.heightIn(max = ModelPickerMetrics.listMaxHeightDp(menuMaxHeight.value, searchable).dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        visible.forEach { m ->
                            MenuItem(m.label, { modelOpen = false; onModel(m.routeProvider, m.id) },
                                R.drawable.dsw_data_outline, m.description,
                                selected = ModelSources.matches(m, model))
                        }
                        if (visible.isEmpty()) MenuItem(stringResource(R.string.search_models_none), {}, enabled = false)
                        if (model.isDeepSeek) {
                            MenuDivider()
                            MenuSectionTitle(stringResource(R.string.effort))
                            Effort.entries.forEach { e -> MenuItem(e.label, { modelOpen = false; onEffort(e) }, null, stringResource(effortDesc(e)), selected = e == effort) }
                        }
                        if (reasoningMenu != null) {
                            MenuDivider()
                            MenuSectionTitle(stringResource(R.string.effort))
                            reasoningMenu.forEach { e ->
                                val desc = when {
                                    e.id == null -> stringResource(R.string.effort_default_desc)
                                    e.isDefault -> stringResource(R.string.effort_is_default)
                                    else -> null
                                }
                                MenuItem(e.name, { modelOpen = false; onReasoning(e.id) }, null, desc, selected = e.selected)
                            }
                        }
                        // #53: the chip is this conversation's; the default lives in 设置 → 模型服务.
                        Text(stringResource(if (modelChangePending) R.string.model_applies_next else R.string.model_this_session), Modifier.padding(8.dp).widthIn(max = 240.dp),
                            style = DshType.xxs12, color = c.labelCaption)
                    }
                }
            }
            }
            if (voice != null) io.github.jackwener.dsh.feature.voice.MicButton(voice)
            // The O usage ring sits immediately left of Send, never left of the model chip.
            if (showChips && remoteLabel == null && contextTokens > 0) ContextRing(contextTokens, model.contextWindow, model.contextSource, compact = compactRing)
            if (running) HoldButton(onHold)
            SendButton(running, state.isEmpty && !canSendEmpty, {
                if (state.pending > 0) android.widget.Toast.makeText(context, R.string.attachments_loading, android.widget.Toast.LENGTH_SHORT).show()
                else onSend()
            }, onStop, onLongSend = if (running && (!state.isEmpty || canSendEmpty)) { { sendModesOpen = true } } else null,
                held = held, onResume = onResume)
            if (sendModesOpen) DMenu(sendModesOpen, { sendModesOpen = false }, offset = DpOffset((-176).dp, (-4).dp)) {
                BusySend.entries.filter { it != busySend }.forEach { mode ->
                    MenuItem(stringResource(mode.label()), onClick = { sendModesOpen = false; onSendWith(mode) })
                }
            }
        }
        }
    }
    if (confirmFull) RiskConfirmDialog(
        stringResource(R.string.full_confirm_title), stringResource(R.string.full_confirm_body_session), stringResource(R.string.full_confirm_check),
        stringResource(R.string.full_confirm_ok), stringResource(R.string.cancel),
        onConfirm = { confirmFull = false; onPreset(PermissionPreset.Full) }, onDismiss = { confirmFull = false },
    )
    if (confirmFullCapability) RiskConfirmDialog(
        stringResource(R.string.full_capability_confirm_title), stringResource(R.string.full_capability_confirm_body),
        stringResource(R.string.full_capability_confirm_check), stringResource(R.string.full_capability_confirm_ok),
        stringResource(R.string.cancel),
        onConfirm = { confirmFullCapability = false; onFullCapability(true) }, onDismiss = { confirmFullCapability = false },
    )
}

/** Above the editor while a sent message is edited (#2): what Send does now, cancel, and the original's attachments. */
@Composable
private fun EditStrip(e: EditTarget, onCancel: () -> Unit, onDropAttachments: () -> Unit) {
    val c = Dsh.colors
    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        DIcon(R.drawable.dsw_edit_outline, size = 14.dp, tint = c.labelSecondary)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.edit_banner), style = DshType.xs13m, color = c.labelPrimary, maxLines = 1)
            Text(stringResource(R.string.edit_banner_hint), style = DshType.xxs12, color = c.labelTertiary, maxLines = 2)
        }
        IconBtn(R.drawable.dsw_close_outline, onCancel, size = 36.dp, iconSize = 12.dp, contentDescription = stringResource(R.string.edit_cancel))
    }
    if (e.attachments.isNotEmpty()) Row(Modifier.padding(start = 10.dp, top = 4.dp, bottom = 2.dp).height(32.dp).clip(Radius.md).background(c.selector).padding(start = 10.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        DIcon(R.drawable.dsw_paperclip_outline, size = 14.dp, tint = c.labelSecondary)
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.edit_kept, e.attachments.size), style = DshType.xxs12m, color = c.labelPrimary, maxLines = 1)
        IconBtn(R.drawable.dsw_close_outline, onDropAttachments, size = 28.dp, iconSize = 10.dp, contentDescription = stringResource(R.string.remove_attachment))
    }
}

private fun effortDesc(e: Effort) = when (e) {
    Effort.Off -> R.string.effort_off_desc; Effort.Low -> R.string.effort_low_desc
    Effort.High -> R.string.effort_high_desc; Effort.Max -> R.string.effort_max_desc
}

/** Composer chip: height 32, R8, 13/20 weight 500 secondary, 14 dp icon + chevron. */
@Composable
private fun Chip(@DrawableRes icon: Int, label: String?, onClick: () -> Unit, description: String, tint: Color, background: Color) {
    val c = Dsh.colors
    Row(Modifier.heightIn(min = 32.dp).clip(CircleShape)
        .background(if (background == Color.Transparent) c.hoverSolid else background)
        .border(io.github.jackwener.dsh.core.designsystem.Hairline, c.borderL1, CircleShape)
        .pressable(onClick, CircleShape)
        .semantics(mergeDescendants = true) { contentDescription = description }.padding(start = 10.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        DIcon(icon, size = 14.dp, tint = tint)
        if (label != null) {
            Spacer(Modifier.width(4.dp))
            Text(label, style = DshType.xs13m, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Chevron(Modifier.padding(start = 2.dp), size = 12.dp)
    }
}

/** One attachment tile in the "+" panel: icon over label, equal width with its siblings. */
@Composable
private fun PlusTile(@DrawableRes icon: Int, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = Dsh.colors
    Column(modifier.heightIn(min = 64.dp).clip(Radius.md).background(c.selector).pressable(onClick, Radius.md).padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DIcon(icon, size = 18.dp, tint = c.labelSecondary)
        Text(label, style = DshType.xxs12m, color = c.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** 34 dp blue circle: up arrow to send, rounded square to stop (dsh Send/Stop). */
private fun BusySend.label() = when (this) {
    BusySend.Steer -> R.string.busy_steer
    BusySend.Queue -> R.string.busy_queue
    BusySend.StopThenSend -> R.string.busy_immediate
}

@Composable
private fun HoldButton(onHold: () -> Unit) {
    val c = Dsh.colors
    val holdLabel = stringResource(R.string.hold_turn)
    Box(Modifier.size(36.dp).glow(CircleShape, c.glow).clip(CircleShape).background(c.selector)
        .pressable(onHold, CircleShape)
        .semantics { contentDescription = holdLabel }, contentAlignment = Alignment.Center) {
        DIcon(R.drawable.dsw_pause_outline, size = 16.dp, tint = c.labelSecondary)
    }
}

@Composable
fun SendButton(running: Boolean, empty: Boolean, onSend: () -> Unit, onStop: () -> Unit, onLongSend: (() -> Unit)? = null,
               held: Boolean = false, onResume: () -> Unit = {}) {
    val c = Dsh.colors
    val stop = running && empty
    // A held turn resumes whether or not there is a draft: the control must not hide behind text input.
    val resume = held
    val enabled = stop || resume || !empty
    val label = stringResource(if (stop) R.string.stop_generating else if (resume) R.string.continue_task else R.string.send_message)
    val fg = io.github.jackwener.dsh.core.designsystem.ThemePacks.onAccent(c.info)
    Box(Modifier.size(36.dp).alpha(if (enabled) 1f else 0.4f).glow(CircleShape, c.glow).clip(CircleShape).background(c.glow)
        .pressable({ when { stop -> onStop(); resume -> onResume(); !empty -> onSend() } }, CircleShape, enabled, onLongClick = onLongSend)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        if (resume) {
            DIcon(R.drawable.dsw_play_outline, size = 16.dp, tint = fg)
        } else Canvas(Modifier.size(16.dp)) {
            if (stop) {
                drawRoundRect(fg, topLeft = Offset(3.dp.toPx(), 3.dp.toPx()), size = Size(10.dp.toPx(), 10.dp.toPx()), cornerRadius = CornerRadius(3.dp.toPx()))
            } else {
                val w = 1.6.dp.toPx(); val cx = size.width / 2; val top = 1.5.dp.toPx(); val bottom = size.height - 1.5.dp.toPx()
                drawLine(fg, Offset(cx, top + w / 2), Offset(cx, bottom), w, StrokeCap.Round)
                drawLine(fg, Offset(cx, top), Offset(cx - 5.dp.toPx(), top + 5.dp.toPx()), w, StrokeCap.Round)
                drawLine(fg, Offset(cx, top), Offset(cx + 5.dp.toPx(), top + 5.dp.toPx()), w, StrokeCap.Round)
            }
        }
    }
}

/** dsh ContextMeter: layered ring (outer halo · track · soft fill · progress arc) with no chip background. */
@Composable
fun ContextRing(tokens: Long, window: Long, source: io.github.jackwener.dsh.core.provider.LimitSource? = null, compact: Boolean = false) {
    val c = Dsh.colors
    var open by remember { mutableStateOf(false) }
    val frac = (tokens.toFloat() / window).coerceIn(0f, 1f)
    val pct = (frac * 100).toInt().coerceAtLeast(if (tokens > 0) 1 else 0)
    Box {
        Row(Modifier.heightIn(min = 32.dp).pressable({ open = true }, CircleShape).padding(horizontal = if (compact) 2.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Canvas(Modifier.size(14.dp)) {
                val sw = 1.8.dp.toPx()
                val r = 5.3.dp.toPx()
                val tl = Offset(center.x - r, center.y - r); val sz = Size(r * 2, r * 2)
                drawCircle(c.glow.copy(alpha = 0.10f), radius = 6.9.dp.toPx(), style = Stroke(0.5.dp.toPx()))
                drawCircle(c.glow.copy(alpha = 0.06f), radius = 4.4.dp.toPx())
                drawArc(c.borderL3, 0f, 360f, false, tl, sz, style = Stroke(sw))
                drawArc(c.glow, -90f, (360f * frac).coerceAtLeast(2f), false, tl, sz, style = Stroke(sw, cap = StrokeCap.Round))
            }
            Text("$pct%", style = DshType.xxs12, color = c.labelTertiary)
        }
        DMenu(open, { open = false }) {
            Column(Modifier.widthIn(min = 220.dp, max = 280.dp).padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.context_used), style = DshType.xs13, color = c.labelSecondary)
                    Text(" $pct%", style = DshType.xs13.copy(fontWeight = FontWeight(600)), color = c.labelPrimary)
                    Spacer(Modifier.weight(1f))
                    Text("~${Fmt.tokens(tokens)} / ${Fmt.tokens(window)}", style = DshType.xxs12, color = c.labelTertiary)
                }
                Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(c.borderL2)) {
                    Box(Modifier.fillMaxWidth(frac).height(4.dp).clip(CircleShape).background(c.kindMessages))
                }
                // Third-party windows come from /models, the user, or the default: say which.
                if (source != null) Text(stringResource(R.string.context_window_src, Fmt.tokens(window),
                    stringResource(io.github.jackwener.dsh.feature.settings.limitSourceLabel(source))), style = DshType.xxs12, color = c.labelTertiary)
            }
        }
    }
}

/** Queue dock (dsh QueueDock): tucked above the composer; edit pulls a message back into the draft. */
@Composable
fun QueueDock(queue: List<QueuedMessage>, onEdit: (QueuedMessage) -> Unit, onDelete: (QueuedMessage) -> Unit, onSendNow: (QueuedMessage) -> Unit) {
    if (queue.isEmpty()) return
    val c = Dsh.colors
    var open by remember { mutableStateOf(queue.size == 1) }
    Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(Radius.lg).background(c.menuFill)
        .then(Modifier.padding(bottom = 4.dp))) {
        if (queue.size > 1) Row(Modifier.fillMaxWidth().height(36.dp).pressable({ open = !open }, Radius.md).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            DIcon(R.drawable.dsw_queue_outline, size = 14.dp, tint = c.labelTertiary)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.queued_n, queue.size), Modifier.weight(1f), style = DshType.xs13m, color = c.labelSecondary)
            Chevron(open = open)
        }
        if (open || queue.size == 1) queue.forEach { q ->
            Row(Modifier.fillMaxWidth().heightIn(min = 36.dp).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (queue.size == 1) { DIcon(R.drawable.dsw_queue_outline, size = 14.dp, tint = c.labelTertiary); Spacer(Modifier.width(6.dp)) }
                Text(q.text, Modifier.weight(1f), style = DshType.xs13, color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconBtn(R.drawable.dsw_edit_outline, { onEdit(q) }, size = 40.dp, iconSize = 14.dp, contentDescription = stringResource(R.string.queue_edit))
                IconBtn(R.drawable.dsw_trash_outline, { onDelete(q) }, size = 40.dp, iconSize = 14.dp, contentDescription = stringResource(R.string.queue_delete))
                IconBtn(R.drawable.dsw_paper_plane_outline, { onSendNow(q) }, size = 40.dp, iconSize = 14.dp, contentDescription = stringResource(R.string.queue_steer))
            }
        }
    }
}

/**
 * Todo dock (dsh TodoPanel): collapsed header with progress, expands to the checklist. A finished
 * list is one 全部完成 line, and gone once a later turn runs ([todoDockMode]).
 */
@Composable
fun TodoDock(todos: List<TodoItem>?, writtenThisTurn: Boolean) {
    val mode = todoDockMode(todos, writtenThisTurn)
    if (todos == null || mode == TodoDockMode.Hidden) return
    val c = Dsh.colors
    if (mode == TodoDockMode.AllDone) {
        Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(Radius.lg).background(c.menuFill).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            DIcon(R.drawable.dsw_checklist_outline, size = 14.dp, tint = c.labelSecondary)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.todos), style = DshType.xs13m, color = c.labelPrimary)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.todos_all_done) + " · ${todos.size}/${todos.size}", Modifier.weight(1f), style = DshType.xxs12, color = c.labelTertiary, maxLines = 1)
        }
        return
    }
    var open by remember { mutableStateOf(false) }
    val done = todos.count { it.status == "completed" }
    val active = todos.count { it.status == "in_progress" }
    val pending = todos.size - done - active
    Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(Radius.lg).background(c.menuFill).border0().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth().pressable({ open = !open }, Radius.sm).padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            DIcon(R.drawable.dsw_checklist_outline, size = 14.dp, tint = c.labelSecondary)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.todos), style = DshType.xs13m.copy(lineHeight = 24.sp), color = c.labelPrimary)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.todo_progress, done, active, pending), Modifier.weight(1f), style = DshType.xxs12, color = c.labelTertiary, maxLines = 1)
            Chevron(open = open)
        }
        if (open) Box(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
            TodoList(todos.map { it.content to it.status })
        }
    }
}

private fun Modifier.border0() = this

/** Adds picked/shared images (up to [MAX_IMAGES]) with a placeholder while each decodes. */
suspend fun addImages(context: Context, state: ComposerState, uris: List<Uri>) {
    val room = MAX_IMAGES - state.images.size - state.pending
    if (uris.size > room) android.widget.Toast.makeText(context, context.getString(R.string.images_limit, MAX_IMAGES), android.widget.Toast.LENGTH_SHORT).show()
    val take = uris.take(room.coerceAtLeast(0))
    var remaining = take.size
    state.pending += remaining
    try {
        take.forEach { u ->
            val img = loadImage(context, u)
            state.pending = (state.pending - 1).coerceAtLeast(0)
            remaining -= 1
            if (img != null) state.images += img
            else android.widget.Toast.makeText(context, R.string.file_import_failed, android.widget.Toast.LENGTH_SHORT).show()
        }
    } finally {
        if (remaining > 0) state.pending = (state.pending - remaining).coerceAtLeast(0)
    }
}

/** Copies a picked/shared document into the agent's home and adds it as a file chip. */
suspend fun addFile(context: Context, state: ComposerState, uri: Uri) {
    state.pending += 1
    val f = try {
        withContext(Dispatchers.IO) { importFile(context, uri) }
    } finally {
        state.pending = (state.pending - 1).coerceAtLeast(0)
    }
    if (f != null) state.files += f
    else android.widget.Toast.makeText(context, R.string.file_import_failed, android.widget.Toast.LENGTH_SHORT).show()
}

private suspend fun loadImage(context: Context, uri: Uri): ImageAttachment? = withContext(Dispatchers.IO) {
    runCatching {
        // One provider read for bounds, pixels and EXIF: re-opening a cloud/gallery document three
        // times made taking a photo feel slow.
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@runCatching null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return@runCatching null
        var sample = 1
        while (maxOf(opts.outWidth, opts.outHeight) / sample > 1600) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return@runCatching null
        val orientation = runCatching { ExifInterface(java.io.ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }.getOrNull()
        val oriented = upright(bmp, orientation ?: ExifInterface.ORIENTATION_NORMAL)
        if (oriented !== bmp) bmp.recycle()
        try { encodeImage(oriented) } finally { oriented.recycle() }
    }.getOrNull()
}

/** Camera photos are stored sensor-side up with an EXIF orientation BitmapFactory ignores; the model gets them upright. */
internal fun upright(bmp: Bitmap, orientation: Int): Bitmap {
    val m = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> m.setRotate(90f)
        ExifInterface.ORIENTATION_ROTATE_180 -> m.setRotate(180f)
        ExifInterface.ORIENTATION_ROTATE_270 -> m.setRotate(270f)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> { m.setRotate(90f); m.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_TRANSVERSE -> { m.setRotate(270f); m.postScale(-1f, 1f) }
        else -> return bmp
    }
    return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
}

/** A new file in the cache for the camera app to write (#96); photos of earlier shots are dropped. */
private fun newPhotoFile(context: Context): File {
    // Do not wipe the folder here: a previous photo may still be loading when the next shot starts.
    val dir = File(context.cacheDir, "camera").apply { mkdirs() }
    return File(dir, "photo_${System.currentTimeMillis()}.jpg")
}

private fun encodeImage(bmp: Bitmap): ImageAttachment {
    val out = ByteArrayOutputStream()
    bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
    val thumb = Bitmap.createScaledBitmap(bmp, 128, (128f * bmp.height / bmp.width).toInt().coerceAtLeast(1), true)
    return ImageAttachment("image/jpeg", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP), thumb)
}

/** Adds an in-memory image (a screenshot), scaled down like picked images. */
suspend fun addBitmap(state: ComposerState, bmp: Bitmap) {
    if (state.images.size + state.pending >= MAX_IMAGES) return
    state.pending += 1
    val img = try {
        withContext(Dispatchers.Default) {
            runCatching {
                val scale = 1600f / maxOf(bmp.width, bmp.height)
                val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
                try { encodeImage(scaled) } finally { if (scaled !== bmp) scaled.recycle() }
            }.getOrNull()
        }
    } finally {
        state.pending = (state.pending - 1).coerceAtLeast(0)
    }
    if (img != null) state.images += img
}

/** Copies a picked document into the agent's home so dsh's file tools can read it (one already there is used as is). */
private fun importFile(context: Context, uri: Uri): FileAttachment? = runCatching {
    // Picked from the agent's own folder (the DSH root, #76): referenced in place, no copy to go stale.
    io.github.jackwener.dsh.core.platform.Workspace.fileOfUri(context, uri)?.takeIf { it.isFile }?.let { return@runCatching FileAttachment(it.name, it.path, it.length()) }
    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        ?: "file_${System.currentTimeMillis()}"
    val dir = File(context.filesDir, "home/attachments").apply { mkdirs() }
    val safe = name.replace('/', '_')
    // Never overwrite an earlier attachment with the same name: report.pdf, report (1).pdf, …
    var dest = File(dir, safe)
    var n = 1
    while (dest.exists()) {
        val dot = safe.lastIndexOf('.').takeIf { it > 0 } ?: safe.length
        dest = File(dir, safe.substring(0, dot) + " ($n)" + safe.substring(dot)); n++
    }
    val input = context.contentResolver.openInputStream(uri) ?: return@runCatching null
    input.use { i -> dest.outputStream().use { i.copyTo(it) } }
    FileAttachment(name, dest.path, dest.length())
}.getOrNull()

/** Swallows taps until [settled] (see [rememberSettled]) so a card that just slid into place can't be hit by accident. */
fun Modifier.ignoreTapsUntil(settled: () -> Boolean): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
            if (!settled()) e.changes.forEach { it.consume() }
        }
    }
}

/** The draft of [sessionId] outside composition (e.g. the quick panel filling in shared content). */
fun draftFor(sessionId: String, context: Context): ComposerState = Drafts.of(sessionId, context)
