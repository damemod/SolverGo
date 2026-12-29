package io.github.jackwener.dsh.feature.document

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.tools.DocText
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DshSize
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.IconBtn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** Routing and pure reader helpers; shared by the UI and unit tests. No new parsing dependency. */
object DocRouting {
    enum class Route { BuiltIn, SystemViewer, Remote }

    val TEXT_EXT = setOf(
        "txt", "md", "markdown", "log", "json", "csv", "kt", "kts", "java", "py", "js", "ts", "tsx",
        "jsx", "sh", "xml", "yaml", "yml", "ini", "toml", "html", "css", "sql", "gradle", "properties",
    )
    val RICH_EXT = setOf("pdf", "docx", "xlsx", "pptx")
    private const val MAX_READ_BYTES = 8 * 1024 * 1024

    /** Remote paths never pretend to be locally readable; unknown/binary formats go to the system viewer. */
    fun route(path: String, isRemote: Boolean = false, mime: String? = null): Route {
        if (isRemote) return Route.Remote
        val ext = File(path).extension.lowercase()
        if (ext in TEXT_EXT || ext in RICH_EXT) return Route.BuiltIn
        if (mime?.startsWith("text/") == true) return Route.BuiltIn
        return Route.SystemViewer
    }

    /** Maps DocText's bounded budget notes to stable, localized status kinds. */
    enum class Notice { None, MorePages, NoTextLayer, Encrypted, TextLimit }
    fun notice(note: String): Notice = when {
        note.contains("password-protected", true) || note.contains("encrypted", true) -> Notice.Encrypted
        note.contains("no text layer", true) -> Notice.NoTextLayer
        note.contains("more pages:", true) -> Notice.MorePages
        note.contains("200000") || note.contains("text limit", true) -> Notice.TextLimit
        else -> Notice.None
    }

    data class OutlineItem(val label: String, val line: Int)

    /** Lightweight outline: Markdown headings, code declarations, or fixed 80-line blocks. */
    fun outline(lines: List<String>): List<OutlineItem> {
        val found = mutableListOf<OutlineItem>()
        val headings = lines.any { it.matches(Regex("""\s{0,3}#{1,6}\s+.*""")) }
        val decls = lines.any { Regex("""^\s*(fun|class|object|interface|def|function|const|struct|type)\s+""").containsMatchIn(it) }
        lines.forEachIndexed { i, raw ->
            val s = raw.trim()
            when {
                headings && s.matches(Regex("""#{1,6}\s+.*""")) -> found += OutlineItem(s.trimStart('#').trim(), i)
                !headings && decls && Regex("""^(fun|class|object|interface|def|function|const|struct|type)\s+""").containsMatchIn(s) ->
                    found += OutlineItem(s.take(64), i)
            }
        }
        if (found.isEmpty() && lines.size > 80) {
            for (i in lines.indices step 80) found += OutlineItem("${i + 1}–${minOf(lines.size, i + 80)}", i)
        }
        return found.take(200)
    }

    /** 1-based line numbers containing [query], case-insensitive. */
    fun search(lines: List<String>, query: String): List<Int> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        // ignoreCase avoids allocating a lowercased copy of every line while the user types.
        return lines.indices.filter { lines[it].contains(q, ignoreCase = true) }.map { it + 1 }
    }

    /** Reads a bounded text slice without loading the whole file into memory. */
    fun readText(file: File): Pair<String, String> {
        val buf = ByteArray(MAX_READ_BYTES)
        var read = 0
        file.inputStream().use { stream ->
            while (read < MAX_READ_BYTES) {
                val n = stream.read(buf, read, MAX_READ_BYTES - read)
                if (n < 0) break
                read += n
            }
        }
        return String(buf, 0, read, Charsets.UTF_8) to
            if (file.length() > MAX_READ_BYTES) "text limit" else ""
    }

    /** PDF page window (1-based inclusive batch of 20) with explicit next-batch state. */
    fun pdfWindow(page: Int, totalPages: Int, batch: Int = 20): Pair<Int, Int> {
        val a = ((page - 1) / batch) * batch + 1
        return a to minOf(a + batch - 1, maxOf(totalPages, 1))
    }
}

data class DocContent(val text: String, val note: String, val title: String, val pages: Int = 0)

private fun loadDocument(context: Context, file: File, page: Int): DocContent {
    val ext = file.extension.lowercase()
    return when {
        ext == "pdf" -> DocText.pdf(context, file, page, page + 19).let {
            DocContent(it.text, it.note, file.name, Regex("""PDF, (\d+) page""").find(it.note)?.groupValues?.get(1)?.toIntOrNull() ?: 0)
        }
        ext in DocRouting.RICH_EXT -> DocText.office(file)?.let {
            DocContent(it.text, it.note, file.name)
        } ?: DocContent("", "unsupported", file.name)
        else -> DocRouting.readText(file).let { DocContent(it.first, it.second, file.name) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocReaderScreen(
    file: File,
    isRemote: Boolean,
    settings: SettingsRepository,
    onBack: () -> Unit,
    onShare: (File) -> Unit,
    onExternalOpen: (File) -> Unit,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val clipboard = LocalClipboardManager.current
    val route = remember(file, isRemote) { DocRouting.route(file.absolutePath, isRemote) }
    var page by remember(file) { mutableIntStateOf(1) }
    val content by produceState<DocContent?>(null, file, page, route) {
        if (route != DocRouting.Route.BuiltIn) return@produceState
        value = withContext(Dispatchers.IO) { runCatching { loadDocument(context, file, page) }.getOrNull() }
    }
    val lines = remember(content) { content?.text?.lineSequence()?.toList().orEmpty() }
    val outline = remember(lines) { DocRouting.outline(lines) }
    var query by remember { mutableStateOf("") }
    var hitIndex by remember { mutableIntStateOf(0) }
    val hits = remember(lines, query) { DocRouting.search(lines, query) }
    var showOutline by remember { mutableStateOf(false) }
    var confirmShare by remember { mutableStateOf(false) }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val list = rememberLazyListState()
    var savedLine by remember(file) { mutableIntStateOf(0) }

    LaunchedEffect(file, route) {
        if (route != DocRouting.Route.BuiltIn) return@LaunchedEffect
        val target = settings.docPosition(file.absolutePath)
        savedLine = target
        // Restoring scroll emits intermediate visible-index values; don't persist those over the saved line.
        if (target in lines.indices) list.requestScrollToItem(target)
    }
    LaunchedEffect(file, route, lines) {
        if (route != DocRouting.Route.BuiltIn || lines.isEmpty()) return@LaunchedEffect
        delay(400)
        snapshotFlow { list.firstVisibleItemIndex }.distinctUntilChanged().debounce(500).collect { idx ->
            if (idx != savedLine) {
                savedLine = idx
                settings.saveDocPosition(file.absolutePath, idx)
            }
        }
    }

    Column(Modifier.fillMaxSize().background(c.bgBase).statusBarsPadding().imePadding()) {
        // Header keeps actions reachable even with a long file name (§16.2).
        Row(
            Modifier.fillMaxWidth().heightIn(min = DshSize.TopBar).background(c.bgLayer1).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBtn(R.drawable.dsw_chevron_left_outline, onBack, size = DshSize.Touch, contentDescription = stringResource(R.string.back))
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = DshType.s14m, color = c.labelPrimary)
                val meta = when (route) {
                    DocRouting.Route.Remote -> stringResource(R.string.reader_on_computer)
                    DocRouting.Route.SystemViewer -> stringResource(R.string.reader_system_only)
                    DocRouting.Route.BuiltIn -> listOfNotNull(
                        file.extension.uppercase(Locale.ROOT).takeIf { it.isNotBlank() },
                        "${lines.size} " + stringResource(R.string.reader_lines),
                        content?.pages?.takeIf { it > 0 }?.let { "${it}p" },
                    ).joinToString(" · ")
                }
                Text(meta, maxLines = 1, overflow = TextOverflow.Ellipsis, style = DshType.xxxs11, color = c.labelSecondary)
            }
            if (route == DocRouting.Route.BuiltIn && outline.isNotEmpty())
                IconBtn(R.drawable.dsw_flat_list_outline, { showOutline = true }, size = DshSize.Touch, contentDescription = stringResource(R.string.reader_outline))
            IconBtn(R.drawable.dsw_share_outline, { confirmShare = true }, size = DshSize.Touch, contentDescription = stringResource(R.string.share))
            IconBtn(R.drawable.dsw_right_up_outline, { onExternalOpen(file) }, size = DshSize.Touch, contentDescription = stringResource(R.string.reader_open_external))
        }

        when (route) {
            DocRouting.Route.Remote -> ReaderState(stringResource(R.string.reader_remote_hint))
            DocRouting.Route.SystemViewer -> {
                ReaderState(stringResource(R.string.reader_system_hint))
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DButton(stringResource(R.string.reader_open_external), { onExternalOpen(file) }, modifier = Modifier.weight(1f))
                    DButton(stringResource(R.string.copy_path), { clipboard.setText(AnnotatedString(file.absolutePath)) }, modifier = Modifier.weight(1f))
                }
            }
            DocRouting.Route.BuiltIn -> {
                if (content == null) ReaderState(stringResource(R.string.reader_loading))
                else {
                    var searchOpen by remember { mutableStateOf(false) }
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = DshSize.Touch).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        IconBtn(R.drawable.dsw_search_outline, { searchOpen = !searchOpen }, size = DshSize.Touch,
                            contentDescription = stringResource(R.string.search))
                        if (searchOpen) {
                            TextField(query, { query = it; hitIndex = 0 }, modifier = Modifier.weight(1f),
                                placeholder = { Text(stringResource(R.string.reader_search_hint), style = DshType.xs13) },
                                singleLine = true, colors = TextFieldDefaults.colors(
                                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                                ))
                            if (hits.isNotEmpty()) Text(
                                "${(hitIndex % hits.size) + 1}/${hits.size}", style = DshType.xxs12, color = c.labelSecondary,
                                modifier = Modifier.clickable {
                                    hitIndex = (hitIndex + 1) % hits.size
                                    list.requestScrollToItem((hits[hitIndex] - 1).coerceIn(0, lines.lastIndex))
                                },
                            ) else Text(stringResource(R.string.reader_no_hits), style = DshType.xxs12, color = c.labelTertiary)
                        } else Text(
                            stringResource(R.string.reader_progress, (list.firstVisibleItemIndex + 1).coerceIn(1, lines.size.coerceAtLeast(1)), lines.size.coerceAtLeast(1)),
                            Modifier.weight(1f), style = DshType.xxs12, color = c.labelSecondary,
                        )
                    }
                    val notice = DocRouting.notice(content?.note.orEmpty())
                    val noticeText = when (notice) {
                        DocRouting.Notice.MorePages -> R.string.reader_more_pages
                        DocRouting.Notice.NoTextLayer -> R.string.reader_no_text_layer
                        DocRouting.Notice.Encrypted -> R.string.reader_encrypted
                        DocRouting.Notice.TextLimit -> R.string.reader_text_limit
                        DocRouting.Notice.None -> null
                    }
                    if (noticeText != null) Row(
                        Modifier.fillMaxWidth().background(c.bgLayer1).padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(stringResource(noticeText), Modifier.weight(1f), style = DshType.xxs12, color = c.labelSecondary)
                        if (notice == DocRouting.Notice.MorePages)
                            DButton(stringResource(R.string.reader_continue), { page += 20 }, size = BtnSize.Sm)
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
                            itemsIndexed(lines) { i, line ->
                                val hit = query.isNotBlank() && (i + 1) in hits
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                                        .background(if (hit) c.warnTertiary else Color.Transparent)
                                        .padding(horizontal = 12.dp, vertical = 2.dp),
                                ) {
                                    Text("${i + 1}".padStart(4) + "  ", style = DshType.mono11, color = c.labelTertiary)
                                    Text(line, style = DshType.mono12, color = c.labelPrimary, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                    }
                    if (confirmShare) Row(
                        Modifier.fillMaxWidth().heightIn(min = DshSize.Touch).background(c.bgLayer1).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(stringResource(R.string.reader_share_confirm), Modifier.weight(1f), style = DshType.xxs12, color = c.labelSecondary)
                        DButton(stringResource(R.string.share), { confirmShare = false; onShare(file) }, size = BtnSize.Sm)
                        DButton(stringResource(R.string.cancel), { confirmShare = false }, size = BtnSize.Sm)
                    }
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = DshSize.Touch).background(c.bgLayer1).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(stringResource(R.string.reader_progress, (list.firstVisibleItemIndex + 1).coerceIn(1, lines.size.coerceAtLeast(1)), lines.size.coerceAtLeast(1)),
                            Modifier.weight(1f), style = DshType.xxs12, color = c.labelSecondary)
                        DButton(stringResource(R.string.copy), { clipboard.setText(AnnotatedString(content?.text.orEmpty())) }, size = BtnSize.Sm)
                    }
                }
            }
        }
    }
    if (showOutline) ModalBottomSheet(sheetState = sheet, onDismissRequest = { showOutline = false }, containerColor = c.bgLayer1) {
        Column(Modifier.fillMaxWidth().widthIn(max = 720.dp).padding(16.dp)) {
            Text(stringResource(R.string.reader_outline), style = DshType.s14m, color = c.labelPrimary)
            Spacer(Modifier.height(8.dp))
            LazyColumn {
                itemsIndexed(outline) { _, item ->
                    Row(Modifier.fillMaxWidth().heightIn(min = DshSize.Touch).clickable {
                        showOutline = false
                        list.requestScrollToItem(item.line.coerceIn(0, lines.lastIndex.coerceAtLeast(0)))
                    }, verticalAlignment = Alignment.CenterVertically) {
                        Text(item.label, maxLines = 2, overflow = TextOverflow.Ellipsis, style = DshType.xs13, color = c.labelPrimary)
                    }
                }
            }
        }
    }
}

@Composable private fun ReaderState(text: String) {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, style = DshType.xs13, color = Dsh.colors.labelSecondary)
    }
}
