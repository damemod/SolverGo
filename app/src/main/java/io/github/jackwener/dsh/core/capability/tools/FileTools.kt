package io.github.jackwener.dsh.core.capability.tools

import android.content.Context
import android.util.Base64
import android.webkit.MimeTypeMap
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.capability.CallContext
import io.github.jackwener.dsh.core.capability.Card
import io.github.jackwener.dsh.core.capability.CardAction
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.InvalidArgsException
import io.github.jackwener.dsh.core.capability.Tool
import io.github.jackwener.dsh.core.capability.ToolResult
import io.github.jackwener.dsh.core.capability.ToolSet
import io.github.jackwener.dsh.core.capability.bool
import io.github.jackwener.dsh.core.capability.int
import io.github.jackwener.dsh.core.capability.reqStr
import io.github.jackwener.dsh.core.capability.str
import io.github.jackwener.dsh.core.capability.strs
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.core.platform.ShellFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 文件工具（SAF 路线 B）：**只**访问用户授予的 SAF 根（[SafRootsStore] 注册表）内的路径。
 * 没有全文件访问权限：系统对未授予的路径直接拒绝，本类的 [resolve] 先按注册表给出可解释的
 * `saf_not_granted` / `saf_expired` 错误码，再走 [SafFs] 的 DocumentsContract I/O。
 *
 * 天花板：本类只约束 file_* / archive_*。shell 通道（adb_shell / termux_run / 引擎 bash）由用户
 * 自决，其可达范围不受本表限制（见 SafRootRegistry 注释）。
 *
 */
@Singleton
class FileTools @Inject constructor(
    @ApplicationContext private val context: Context,
    private val safRoots: SafRootsStore,
) : ToolSet {
    private val registry get() = safRoots.registry
    private val saf get() = SafFs(context, registry)

    /** Session-scoped one-shot deletion tokens (SAF two-stage confirm); survives across invokes. */
    private val deletions = DeleteConfirmation()

    companion object {
        const val MAX_CHARS = 100_000
        const val MAX_COPY = 64L shl 20
        const val MAX_SEARCH_BYTES = 32L shl 20
        const val MAX_EDIT_BYTES = 8L shl 20
        const val DIR_MIME = "inode/directory"
    }

    /** A resolved target: canonical path + the backend it lives in (SAF root or local home). */
    private class Target(val path: String, val fs: BoundFs)

    /** App 私有工作目录（引擎 cwd），file_* 第二个可达后端。 */
    private val homeBase: String get() = io.github.jackwener.dsh.core.platform.Workspace.home(context).path
    /** 缓存实例：allowed() 在搜索里对每条 entry 调用，不能每次重建 + canonicalPath。 */
    private val localFs: LocalFs by lazy { LocalFs(homeBase) }

    /** 归一化 + SAF 白名单判定；命中本地 home 时走 [LocalFs]。拒绝抛 [SafDeniedException]。 */
    private fun resolve(path: String?, sessionId: String? = null): Target {
        // 未给路径：优先 SAF 根（历史行为），没有授权根时用本地 home。
        val p = path?.takeIf { it.isNotBlank() }
        if (p == null) {
            val root = registry.active(System.currentTimeMillis()).firstOrNull()
                ?: return Target(localFs.resolve("~")?.path ?: homeBase, localFs)
            return Target(root.path, SafFsBackend(saf, root))
        }
        // 方向 A：只有 home 绝对路径或 `~`/`~/...` 才走本地后端。
        // 普通相对路径历史上是相对共享存储根（externalRoot）解析的，不能被本地后端遮蔽——
        // 否则 `DCIM/a.jpg` 会被误解析成 `<home>/DCIM/a.jpg`，掩盖真正的 SAF 路径。
        if (p == "~" || p.startsWith("~/") || p.startsWith("/")) {
            localFs.resolve(p)?.let { f -> return Target(f.path, localFs) }
        }
        // 其余路径（含相对共享存储路径）走 SAF 白名单。
        val canonical = registry.canonical(p)
        return when (val d = registry.decide(canonical, System.currentTimeMillis(), sessionId)) {
            is SafDecision.Allowed -> Target(canonical, SafFsBackend(saf, d.root))
            is SafDecision.Denied -> throw SafDeniedException(d.code, d.message, canonical)
        }
    }

    /**
     * 子项判定：SAF 或本地 home 内的子项才返回，不泄露未授予路径的存在。
     * 热路径优化：[localFs.resolve] 内部走 canonicalFile（磁盘 I/O）。file_search 遍历共享存储时
     * 每条都做一次纯属浪费 —— 先用字符串前缀快筛，只有可能落在 home 内的路径才付 canonical 代价。
     * 前缀误判（如 home 的兄弟目录）最多多算一次、结果仍正确，不影响安全性。
     */
    private fun allowed(path: String, sessionId: String? = null): Boolean {
        if (path == "~" || path.startsWith("~/") || path.startsWith(homeBase)) {
            if (localFs.resolve(path) != null) return true
        }
        return registry.isAllowed(path, System.currentTimeMillis(), sessionId)
    }

    // SimpleDateFormat 构造 + 模式解析很贵，而 line() 对每条结果都调用。
    // 它不是线程安全的（tools 在 Dispatchers.IO 上并发），用 ThreadLocal 复用。
    private val dateFormat: ThreadLocal<SimpleDateFormat> = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    }

    /**
     * 所有 SAF/本地遍历的统一入口：快照可用时走快照，否则走实时后端并后台补扫。
     * [allowed] 在此统一过滤：被拒的条目不会交给 [sink]（快照路径还不会下降进被拒目录）。
     */
    private fun forEachEntry(
        t: Target,
        recursive: Boolean,
        sorted: Boolean,
        sessionId: String?,
        sink: (String, SafEntry) -> Boolean,
    ) {
        if (t.fs is SafFsBackend) {
            val root = (t.fs as SafFsBackend).root
            val rootPath = registry.canonical(root.path)
            val p = registry.canonical(t.path)
            if (p == rootPath || p.startsWith("$rootPath/")) {
                val snap = safRoots.freshSnapshot(root)
                if (snap != null) {
                    SafCatalogQuery.forEachEntry(snap, p, recursive, sorted, { allowed(it, sessionId) }, sink)
                    return
                }
                safRoots.requestScan(root)
            }
        }
        t.fs.forEachEntry(t.path, recursive, sorted) { childPath, e ->
            !allowed(childPath, sessionId) || sink(childPath, e)
        }
    }

    /**
     * 目录下的非目录文件（最多 [limit] 项）：有可用快照时直接从快照汇总，避免为算文件夹大小
     * 重新走一遍 SAF 目录树；否则退回实时遍历。
     */
    private fun filesUnder(t: Target, limit: Int, sessionId: String?): List<SafEntry> {
        if (t.fs is SafFsBackend) {
            val root = (t.fs as SafFsBackend).root
            val snap = safRoots.freshSnapshot(root)
            val rootPath = registry.canonical(root.path)
            val p = registry.canonical(t.path)
            if (snap != null && (p == rootPath || p.startsWith("$rootPath/"))) {
                val out = ArrayList<SafEntry>()
                SafCatalogQuery.forEachEntry(snap, p, recursive = true, sorted = false,
                    allowed = { allowed(it, sessionId) }) { _, e ->
                    if (!e.dir) out += e
                    out.size < limit
                }
                return out
            }
            safRoots.requestScan(root)
        }
        return t.fs.walk(t.path, limit)
    }

    /** 写/删/移动成功后丢掉受影响根的快照（下次查询重扫，不保留半更新清单）。 */
    private fun invalidate(path: String) = safRoots.catalog.invalidate(registry.canonical(path))

    private fun line(dir: Boolean, size: Long, mtime: Long, path: String): String {
        // initialValue 已保证非 null；Java ThreadLocal.get() 被 Kotlin 视作可空，故 !!。
        val date = dateFormat.get()!!.format(Date(mtime))
        return if (dir) "d  ${"-".padStart(9)}  $date  $path/" else "-  ${human(size).padStart(9)}  $date  $path"
    }

    // ---- result cards (docs/RESULT-CARDS.md §5) ----
    private fun item(dir: Boolean, size: Long, mtime: Long, path: String) = Card.Item(path.trimEnd('/').substringAfterLast('/') + if (dir) "/" else "",
        listOfNotNull(if (dir) null else human(size), SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(mtime))).joinToString(" · "), CardAction.Open(path))
    private fun listCard(title: String, items: List<Card.Item>, total: Int) = items.takeIf { it.isNotEmpty() }?.let { Card.Items(title, it, maxOf(total, it.size)) }
    private fun mimeOf(path: String) = MimeTypeMap.getSingleton().getMimeTypeFromExtension(path.substringAfterLast('.').lowercase())
    /** A card for a SAF/home target: the same path the model sees, without exposing any extra backend detail. */
    private fun fileCard(t: Target, created: Boolean, detail: String? = null, size: Long? = t.fs.stat(t.path)?.size): Card.File {
        val dir = t.path.endsWith("/") || t.fs.stat(t.path)?.dir == true
        val name = t.path.trimEnd('/').substringAfterLast('/')
        return Card.File(name, t.path, size, if (dir) DIR_MIME else mimeOf(t.path), created, detail,
            if (dir) listOf(CardAction.Open(t.path)) else listOf(CardAction.Open(t.path), CardAction.Share(path = t.path)))
    }
    private fun searchTitle(args: JsonObject) = context.getString(R.string.card_file_search,
        listOfNotNull(args.str("name"), args.str("content")).joinToString(" · ").ifEmpty { args.str("dir") ?: "" })
    private fun human(n: Long): String = when {
        n >= 1L shl 30 -> "%.1fG".format(n / (1L shl 30).toDouble())
        n >= 1L shl 20 -> "%.1fM".format(n / (1L shl 20).toDouble())
        n >= 1L shl 10 -> "%.1fK".format(n / (1L shl 10).toDouble())
        else -> "${n}B"
    }

    private fun entryLine(path: String, e: SafEntry): String = line(e.dir, e.size, e.mtime, path)

    /** 读入最多 [max] 字节头部（一次打开；短读循环补齐）。 */
    private fun readHead(open: () -> InputStream, max: Int): ByteArray {
        open().use { s ->
            val buf = ByteArray(max)
            var n = 0
            while (n < max) {
                val r = s.read(buf, n, max - n)
                if (r <= 0) break
                n += r
            }
            return buf.copyOf(n)
        }
    }

    /** 文本判定：前 4KB 有 NUL 即按二进制处理。 */
    private fun looksBinary(head: ByteArray): Boolean =
        head.take(minOf(head.size, 4096)).any { it == 0.toByte() }

    /** UTF-8 when the first 64 KB decode cleanly, otherwise GB18030. */
    private fun charsetOf(head: ByteArray): java.nio.charset.Charset {
        fun strict(b: ByteArray): Boolean = runCatching {
            Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(b))
        }.isSuccess
        val ok = strict(head) || (head.size == 65_536 && strict(head.copyOf(head.size - 4)))
        return if (ok) Charsets.UTF_8 else java.nio.charset.Charset.forName("GB18030")
    }

    private fun capChars(text: String, off: Int): String =
        if (text.length <= MAX_CHARS) text
        else text.take(MAX_CHARS) + "\n… (truncated at $MAX_CHARS characters; very long lines — use a smaller limit or offset=${off + text.take(MAX_CHARS).count { it == '\n' } + 1})"

    private fun window(text: String, off: Int, lim: Int): String {
        val lines = text.lines()
        val part = lines.drop(off).take(lim)
        return capChars(part.joinToString("\n"), off) + if (lines.size > off + lim) "\n… (more lines; use offset=${off + lim})" else ""
    }

    private fun pageRange(spec: String?): Pair<Int, Int> {
        val m = spec?.trim()?.let { Regex("^(\\d+)(?:\\s*-\\s*(\\d+))?$").find(it) } ?: return 1 to 10
        val a = m.groupValues[1].toInt().coerceAtLeast(1)
        val b = m.groupValues[2].toIntOrNull() ?: a
        return a to b.coerceIn(a, a + 49)
    }

    /** 把 SAF 文档复制到 cache 临时文件（图片/PDF/Office 解析需要真实 File）。 */
    private fun copyToCache(t: Target, ext: String, size: Long): File {
        if (size > MAX_COPY) throw InvalidArgsException("${t.path} is ${human(size)}; files over ${human(MAX_COPY)} of this type " +
            "cannot be opened. Copy it to a smaller file first.")
        val dir = File(context.cacheDir, "saf-read").apply { mkdirs() }
        val f = File(dir, "${System.nanoTime()}.$ext")
        t.fs.openRead(t.path).use { i -> f.outputStream().use { i.copyTo(it) } }
        return f
    }

    private suspend fun io(block: suspend CoroutineScope.() -> ToolResult): ToolResult = withContext(Dispatchers.IO) { block() }

    private fun transformValue(expr: JsonElement?, text: String, format: String): JsonElement {
        val input = StructuredData.decode(text, format)
        return if (expr == null) input else TransformProgram.compile(expr).eval(input)
    }

    private fun renderTransform(out: JsonElement): String =
        if (out is JsonPrimitive && out.isString) out.content else out.toString()

    private fun transformText(expr: JsonElement?, text: String, format: String): ToolResult = try {
        val rendered = renderTransform(transformValue(expr, text, format))
        if (rendered.length > MAX_CHARS) ToolResult.error("result_too_large",
            "Transformed result is ${rendered.length} characters (limit $MAX_CHARS); narrow the expression or use file_search.")
        else ToolResult.text(rendered)
    } catch (e: TransformException) {
        ToolResult.error(e.code, e.message ?: "invalid transform")
    }

    override val tools = listOf(
        object : Tool("file_search", ToolGroup.Files, Risk.read, false,
            "Find files inside granted storage folders by name pattern and/or text content. " +
                "Paths outside the folders the user granted are refused (saf_not_granted).", {
                string("name", "Glob on file name, e.g. '*.pdf' or '*invoice*'")
                string("content", "Text the file must contain (literal, case-insensitive; text files only)")
                bool("regex", "Treat content as a regular expression")
                string("dir", "Directory to search, default the first granted folder")
                int("limit", "Max results, default 100")
                string("sort", "Order of results", enum = listOf("recent", "largest", "name"))
            }) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = io {
                val t = resolve(args.str("dir"), call.sessionId)
                val limit = (args.int("limit") ?: 100).coerceIn(1, 1000)
                val name = args.str("name")?.takeIf { it.isNotEmpty() }?.let { ShellFiles.globRegex(it) }
                val byPath = args.str("name")?.contains('/') == true
                val text = args.str("content")?.takeIf { it.isNotEmpty() }?.let {
                    if (args.bool("regex") == true) Regex(it, RegexOption.IGNORE_CASE) else Regex(Regex.escape(it), RegexOption.IGNORE_CASE)
                }
                // 性能优化（排期 §3）：流式遍历 + 早过滤 + 有界 top-N。
                // 旧实现先把整棵子树物化到 2 万条再过滤、全表排序；现在边遍历边判定，
                // 内存恒为 O(limit)，不再有 2 万条上限（matchCount 是真实匹配数）。
                // 排序键与原实现一致（不加 path tie-break）：BoundedTopN 用插入序号模拟 stable sort，
                // 保证与旧 `hits.sortedWith(rank).take(limit)` 严格等价（含 tie 边界选中的文件）。
                val rank: Comparator<Pair<String, SafEntry>> = when (args.str("sort")) {
                    "largest" -> compareByDescending<Pair<String, SafEntry>> { it.second.size }
                    "name" -> compareBy<Pair<String, SafEntry>> { it.second.name.lowercase() }
                    else -> compareByDescending<Pair<String, SafEntry>> { it.second.mtime }
                }
                val top = BoundedTopN(limit, rank)
                var matchCount = 0
                // sorted=false：file_search 最后按 rank 排序，遍历期逐目录排序可省。
                forEachEntry(t, recursive = true, sorted = false, sessionId = call.sessionId) { p, e ->
                    if (e.dir || !allowed(p, call.sessionId)) return@forEachEntry true
                    if (name != null) {
                        val subject = if (byPath) p.removePrefix(t.path).trimStart('/') else e.name
                        if (!name.matches(subject)) return@forEachEntry true
                    }
                    if (text != null) {
                        if (e.size > MAX_SEARCH_BYTES) return@forEachEntry true
                        val ok = runCatching {
                            t.fs.openRead(p).use { raw ->
                                // mark/reset 复用同一个流：二进制探测后回退，只读打开一次。
                                val s = java.io.BufferedInputStream(raw)
                                val head = ByteArray(4096); s.mark(4096); val n = s.read(head)
                                if ((0 until maxOf(n, 0)).any { head[it] == 0.toByte() }) return@use false
                                s.reset()
                                s.bufferedReader().lineSequence().any { text.containsMatchIn(it) }
                            }
                        }.getOrDefault(false)
                        if (!ok) return@forEachEntry true
                    }
                    matchCount++
                    top.offer(p to e)
                    true
                }
                val shown = top.sorted()
                ToolResult.text(if (shown.isEmpty()) "No files found." else
                    "$matchCount match(es)${if (matchCount > limit) ", showing $limit" else ""}:\n" +
                        shown.joinToString("\n") { (p, e) -> entryLine(p, e) },
                    listCard(searchTitle(args), shown.map { (p, e) -> item(e.dir, e.size, e.mtime, p) }, matchCount))
            }
        },
        object : Tool("file_list", ToolGroup.Files, Risk.read, false,
            "List a directory inside a granted storage folder (size, modified time).", {
            string("path", "Directory, default the first granted folder")
            bool("recursive", "Include subdirectories")
            int("limit", "Max entries, default 300")
            bool("roots", "List granted storage folders instead of a directory")
        }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = io {
                if (args.bool("roots") == true) {
                    val roots = safRoots.registry.visible(System.currentTimeMillis(), call.sessionId).map { it.path }
                    return@io ToolResult.text(if (roots.isEmpty()) "No storage folders granted." else roots.joinToString("\n"))
                }
                val t = resolve(args.str("path"), call.sessionId)
                val limit = (args.int("limit") ?: 300).coerceIn(1, 2000)
                val shown = ArrayList<Pair<String, SafEntry>>(limit)
                var more = false
                // 流式收集：凑够 limit+1 条允许的条目立即停。旧实现先物化 limit+1 条再过滤，
                // allowed 大量拒绝时结果会不足 limit 却提前截断；现在边过滤边收，结果准确且早停。
                forEachEntry(t, recursive = args.bool("recursive") == true, sorted = true, sessionId = call.sessionId) { p, e ->
                    if (!allowed(p, call.sessionId)) return@forEachEntry true
                    shown += p to e
                    if (shown.size > limit) { more = true; return@forEachEntry false }
                    true
                }
                val page = shown.take(limit)
                val tail = if (more) "\n…(more entries not shown; use file_search or a narrower folder)" else ""
                ToolResult.text(if (page.isEmpty()) "(empty)" else page.joinToString("\n") { (p, e) -> entryLine(p, e) } + tail,
                    listCard(t.path, page.map { (p, e) -> item(e.dir, e.size, e.mtime, p) }, page.size + if (more) 1 else 0))
            }
        },
        object : Tool("file_read", ToolGroup.Files, Risk.read, false,
            "Read a file inside a granted storage folder. Text files return text (use offset/limit lines for big files; GBK/GB18030 is detected); " +
                "images return the image (any size, HEIC included); PDF, Word (docx), Excel (xlsx) and PowerPoint (pptx) return their text. " +
                "With expr: run a pure bounded JSON AST over json/csv/lines/text input: primitives/arrays are literal; {lit:v}; {path:[k,i]}; {get:[e,k]}; " +
                "{map:[a,e]}; {filter:[a,e]}; {object:{k:e}}; {array:[e]}; {op:[...]} with op eq ne lt le gt ge and or not if coalesce concat lower upper " +
                "trim replace split join contains startsWith endsWith length sum min max avg sort unique keys values has type to_number to_string reverse flatten slice all some add sub mul div mod.", {
                string("path", "File path", required = true)
                int("offset", "First line (0-based)")
                int("limit", "Number of lines, default 400")
                string("pages", "PDF only: page range like \"1-5\" (default the first 10 pages)")
                string("as", "With expr: input format", enum = listOf("json", "csv", "lines", "text"))
                obj("expr", "With expr: pure bounded AST evaluated over the parsed file")
            }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = io {
                val t = resolve(args.reqStr("path"), call.sessionId)
                val e = t.fs.stat(t.path) ?: throw InvalidArgsException("Not a file: ${t.path}")
                if (e.dir) throw InvalidArgsException("Not a file: ${t.path}")
                val ext = t.path.substringAfterLast('.', "").lowercase()
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: ""
                val off = (args.int("offset") ?: 0).coerceAtLeast(0)
                val lim = (args.int("limit") ?: 400).coerceIn(1, 4000)
                val described = entryLine(t.path, e)
                val open = { t.fs.openRead(t.path) }
                val expr = args["expr"]?.takeIf { it !is JsonNull }
                if (expr != null) {
                    val format = args.str("as") ?: "json"
                    if (format !in setOf("json", "csv", "lines", "text")) throw InvalidArgsException("as must be json, csv, lines or text")
                    if (e.size > TransformProgram.MAX_INPUT_BYTES) return@io ToolResult.error("file_too_large",
                        "${t.path} is ${human(e.size)}; expr mode supports text/JSON/CSV files up to ${human(TransformProgram.MAX_INPUT_BYTES)}.")
                    val head = readHead(open, 65_536)
                    if (looksBinary(head)) return@io ToolResult.error("not_text",
                        "${t.path} is binary; expr mode supports text, JSON or CSV files.")
                    val cs = charsetOf(head)
                    val text = open().bufferedReader(cs).use { it.readText() }
                    return@io transformText(expr, text, format)
                }
                when {
                    mime.startsWith("image/") || ext in setOf("heic", "heif", "avif") -> {
                        var tmp: File? = null
                        try {
                            val f = copyToCache(t, ext, e.size).also { tmp = it }
                            val img = Images.downscale(f) ?: return@io ToolResult.text(
                                "Image file (${mime.ifEmpty { ext }}), ${human(e.size)}, but Android cannot decode it (unsupported format such as SVG, or a damaged file).")
                            ToolResult.image(Images.MIME, Base64.encodeToString(img.bytes, Base64.NO_WRAP),
                                "$described (shown as ${img.width}x${img.height} JPEG)")
                        } finally { tmp?.delete() }
                    }
                    ext == "pdf" -> {
                        var tmp: File? = null
                        try {
                            val (a, b) = pageRange(args.str("pages"))
                            val f = copyToCache(t, ext, e.size).also { tmp = it }
                            val doc = DocText.pdf(context, f, a, b)
                            ToolResult.text("[${doc.note}]\n" + window(doc.text, off, lim))
                        } finally { tmp?.delete() }
                    }
                    ext in setOf("docx", "xlsx", "pptx") -> {
                        var tmp: File? = null
                        try {
                            val f = copyToCache(t, ext, e.size).also { tmp = it }
                            val doc = runCatching { DocText.office(f) }.getOrNull()
                                ?: return@io ToolResult.text("Cannot read this ${ext.uppercase()} file (damaged or not Office Open XML).")
                            ToolResult.text("[${doc.note}]\n" + window(doc.text, off, lim))
                        } finally { tmp?.delete() }
                    }
                    else -> {
                        // 二进制探测与字符集判定共用一次头部读取（前 64KB），避免多次打开 SAF 流。
                        val head = readHead(open, 65_536)
                        if (looksBinary(head)) {
                            ToolResult.text("Binary file (${mime.ifEmpty { ext }}), ${human(e.size)}. Cannot show content" +
                                (if (ext in setOf("doc", "xls", "ppt")) " (legacy Office format; only docx/xlsx/pptx text can be read)." else "."))
                        } else {
                            val cs = charsetOf(head)
                            val lines = open().bufferedReader(cs).useLines { it.drop(off).take(lim + 1).toList() }
                            val note = if (cs != Charsets.UTF_8) "[decoded as ${cs.name()}]\n" else ""
                            ToolResult.text(note + capChars(lines.take(lim).joinToString("\n"), off) +
                                if (lines.size > lim) "\n… (more lines; use offset=${off + lim})" else "")
                        }
                    }
                }
            }
        },
        object : Tool("file_stat", ToolGroup.Files, Risk.read, false, "Get size/type/modified time of files or folders (folder size is computed).", {
            strings("paths", "Paths", required = true)
        }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = io {
                ToolResult.text(args.strs("paths").map { p ->
                    val t = resolve(p, call.sessionId)
                    val e = t.fs.stat(t.path) ?: return@map "$p: not found"
                    if (e.dir) {
                        val files = filesUnder(t, 5000, call.sessionId)
                        "${t.path}/: folder, ${files.size} files, ${human(files.sumOf { it.size })}"
                    } else entryLine(t.path, e)
                }.joinToString("\n"))
            }
        },
        object : Tool("file_write", ToolGroup.Files, Risk.write, false,
            "Create/overwrite/append a text file; with old, exact-replace text; with from, parse that file (as) and write expr's result to path.", {
            string("path", "File path", required = true)
            string("content", "Text content or replacement; required unless from is given (may be empty)")
            bool("append", "Append instead of overwrite (not with old/from)")
            string("old", "Exact existing text to replace; fails if missing or ambiguous")
            bool("all", "With old: replace every occurrence (default requires exactly one)")
            string("from", "Read this source file, parse it as 'as', apply expr, write result to path")
            string("as", "With from: source format", enum = listOf("json", "csv", "lines", "text"))
            obj("expr", "With from: pure bounded AST evaluated over the parsed source")
        }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = io {
                val t = resolve(args.reqStr("path"), call.sessionId)
                val from = args.str("from")?.takeIf { it.isNotBlank() }
                if (from != null) {
                    if ("old" in args || args.str("content") != null || args.bool("append") == true)
                        throw InvalidArgsException("from cannot be combined with content, old or append")
                    val src = resolve(from, call.sessionId)
                    val e = src.fs.stat(src.path) ?: throw InvalidArgsException("Source not found: ${src.path}")
                    if (e.dir) throw InvalidArgsException("Source is a directory: ${src.path}")
                    if (e.size > TransformProgram.MAX_INPUT_BYTES) return@io ToolResult.error("file_too_large",
                        "${src.path} is ${human(e.size)}; transform supports text/JSON/CSV files up to ${human(TransformProgram.MAX_INPUT_BYTES)}.")
                    val open = { src.fs.openRead(src.path) }
                    val head = readHead(open, 65_536)
                    if (looksBinary(head)) return@io ToolResult.error("not_text",
                        "${src.path} is binary; transform supports text, JSON or CSV files.")
                    val format = args.str("as") ?: "json"
                    if (format !in setOf("json", "csv", "lines", "text")) throw InvalidArgsException("as must be json, csv, lines or text")
                    val cs = charsetOf(head)
                    val text = open().bufferedReader(cs).use { it.readText() }
                    val expr = args["expr"]?.takeIf { it !is JsonNull }
                    val rendered = try { renderTransform(transformValue(expr, text, format)) } catch (e: TransformException) {
                        return@io ToolResult.error(e.code, e.message ?: "invalid transform")
                    }
                    if (rendered.length > MAX_CHARS) return@io ToolResult.error("result_too_large",
                        "Transformed result is ${rendered.length} characters (limit $MAX_CHARS); narrow the expression or write a smaller result.")
                    val existed = t.fs.stat(t.path) != null
                    val bytes = rendered.toByteArray(Charsets.UTF_8)
                    t.fs.mkdirs(t.path.substringBeforeLast('/', ""))
                    t.fs.openWrite(t.path, append = false).use { it.write(bytes) }
                    invalidate(t.path)
                    val size = t.fs.stat(t.path)?.size ?: bytes.size.toLong()
                    return@io ToolResult.text("Transformed ${src.path} -> ${t.path} (${human(size)})",
                        fileCard(t, !existed, size = size))
                }
                if ("old" in args) {
                    val old = args.str("old") ?: ""
                    if (old.isEmpty()) throw InvalidArgsException("old must not be empty")
                    if (args.bool("append") == true) throw InvalidArgsException("old cannot be combined with append=true")
                    val replacement = args.str("content")
                        ?: throw InvalidArgsException("content is required with old (use an empty string to delete the match)")
                    val e = t.fs.stat(t.path) ?: return@io ToolResult.error("not_found", "Not found: ${t.path}")
                    if (e.dir) throw InvalidArgsException("Not a file: ${t.path}")
                    if (e.size > MAX_EDIT_BYTES) return@io ToolResult.error("file_too_large",
                        "${t.path} is ${human(e.size)}; exact edit supports text files up to ${human(MAX_EDIT_BYTES)}. " +
                            "Use a smaller file or the engine's edit tool.")
                    val open = { t.fs.openRead(t.path) }
                    val head = readHead(open, 65_536)
                    if (looksBinary(head)) return@io ToolResult.error("not_text",
                        "${t.path} is not a text file; exact edit cannot change it.")
                    val cs = charsetOf(head)
                    val text = open().bufferedReader(cs).use { it.readText() }
                    when (val out = TextEdit.replaceExact(text, old, replacement, args.bool("all") == true)) {
                        EditOutcome.NotFound -> ToolResult.error("old_text_not_found",
                            "The text to replace was not found in ${t.path}; read the file and copy the exact text, then retry.")
                        is EditOutcome.Ambiguous -> ToolResult.error("old_text_ambiguous",
                            "The old text occurs ${out.count} times in ${t.path}; include more context or pass all=true.")
                        is EditOutcome.Replaced -> {
                            val bytes = out.text.toByteArray(cs)
                            t.fs.openWrite(t.path, append = false).use { it.write(bytes) }
                            invalidate(t.path)
                            val size = t.fs.stat(t.path)?.size ?: bytes.size.toLong()
                            ToolResult.text(
                                "Edited ${t.path} (replaced ${out.count} occurrence${if (out.count == 1) "" else "s"})" +
                                    if (cs != Charsets.UTF_8) " [${cs.name()}]" else "",
                                fileCard(t, false, size = size),
                            )
                        }
                    }
                } else {
                    val content = args.str("content")
                        ?: throw InvalidArgsException("missing 'content' (or use from/old)")
                    val existed = t.fs.stat(t.path) != null
                    val bytes = content.toByteArray(Charsets.UTF_8)
                    t.fs.mkdirs(t.path.substringBeforeLast('/', ""))
                    t.fs.openWrite(t.path, append = args.bool("append") == true).use { it.write(bytes) }
                    invalidate(t.path)
                    val size = t.fs.stat(t.path)?.size ?: bytes.size.toLong()
                    ToolResult.text("Wrote ${t.path} (${human(size)})", fileCard(t, !existed, size = size))
                }
            }
        },
        object : Tool("file_mkdir", ToolGroup.Files, Risk.write, false, "Create folders (with parents) inside a granted storage folder.", {
            strings("paths", "Folders to create", required = true)
        }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = io {
                ToolResult.text(args.strs("paths").map { p ->
                    val t = resolve(p, call.sessionId)
                    t.fs.mkdirs(t.path).also { invalidate(t.path) }
                }.joinToString("\n"))
            }
        },
        object : Tool("file_move", ToolGroup.Files, Risk.write, false,
            "Move or rename files/folders inside granted storage folders. Each item is {from,to}; 'to' may be an existing folder.", {
                raw("items", kotlinx.serialization.json.buildJsonObject {
                    put("type", kotlinx.serialization.json.JsonPrimitive("array"))
                    put("items", kotlinx.serialization.json.buildJsonObject {
                        put("type", kotlinx.serialization.json.JsonPrimitive("object"))
                        put("properties", kotlinx.serialization.json.buildJsonObject {
                            put("from", kotlinx.serialization.json.buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("string")) })
                            put("to", kotlinx.serialization.json.buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("string")) })
                        })
                        put("required", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("from"), kotlinx.serialization.json.JsonPrimitive("to"))))
                    })
                }, required = true)
                bool("copy", "Copy instead of move")
            }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = io {
                val copy = args.bool("copy") == true
                val items = (args["items"] as? kotlinx.serialization.json.JsonArray) ?: throw InvalidArgsException("missing items")
                val landed = mutableListOf<String>()
                val text = items.map { el ->
                    runCatching {
                        val o = el as? JsonObject ?: throw InvalidArgsException("item is not {from,to}")
                        val rawTo = o.reqStr("to")
                        val from = resolve(o.reqStr("from"), call.sessionId)
                        val to = resolve(rawTo, call.sessionId)
                        if (from.fs.id != to.fs.id)
                            throw InvalidArgsException("Cannot move between different granted folders; copy inside one folder or grant their parent.")
                        val intoFolder = rawTo.endsWith("/") || to.fs.stat(to.path)?.dir == true
                        val finalPath = if (intoFolder) "${to.path}/${from.path.substringAfterLast('/')}" else to.path
                        if (!allowed(finalPath, call.sessionId)) return@runCatching "refused: $finalPath (outside the granted folders)"
                        val result = from.fs.move(from.path, if (intoFolder) "${to.path}/" else to.path, copy)
                        invalidate(from.path); invalidate(finalPath)
                        landed += finalPath
                        result
                    }.getOrElse { e -> "failed ${(el as? JsonObject)?.str("from")}: ${e.message}" }
                }.joinToString("\n")
                val cardItems = landed.mapNotNull { path -> resolve(path, call.sessionId).let { t -> t.fs.stat(t.path)?.let { item(it.dir, it.size, it.mtime, t.path) } } }
                ToolResult.text(text, listCard(context.getString(if (copy) R.string.card_files_copied else R.string.card_files_moved, cardItems.size), cardItems, cardItems.size))
            }
        },
        // SAF two-stage deletion (port of D's NEEDS_CONFIRM + one-shot token + consume-once).
        object : Tool("file_delete_probe", ToolGroup.Files, Risk.read, false,
            "Probe exact files/folders for deletion. Returns NEEDS_CONFIRM with a one-shot token (valid 60s) and the exact list. Call file_delete_confirm with that token to actually delete.", {
                strings("paths", "Exact paths to delete", required = true)
            }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = io {
                val paths = args.strs("paths")
                if (paths.isEmpty()) throw InvalidArgsException("no paths")
                val canonical = mutableListOf<String>()
                val identity = mutableMapOf<String, DeleteConfirmation.Identity>()
                val effective = DeleteConfirmation.collapseOverlaps(paths.map { resolve(it, call.sessionId).path })
                val lines = effective.map { path ->
                    val t = resolve(path, call.sessionId)
                    val e = t.fs.stat(path) ?: return@map "not found ${t.path}"
                    canonical += path
                    identity[path] = DeleteConfirmation.Identity(e.size, e.mtime, e.dir)
                    entryLine(t.path, e) + "  size=${e.size}"
                }
                if (canonical.isEmpty()) return@io ToolResult.error("nothing_to_confirm",
                    "No deletable paths could be confirmed: ${lines.joinToString("; ")}")
                val token = deletions.issue(call.sessionId, canonical, identity)
                ToolResult.text(buildString {
                    append("NEEDS_CONFIRM\n")
                    append("token=$token\n")
                    append("Confirm with file_delete_confirm(paths, token) within 60s. Exact targets:\n")
                    append(lines.joinToString("\n"))
                })
            }
        },
        object : Tool("file_delete_confirm", ToolGroup.Files, Risk.dangerous, false,
            "Confirm a probed deletion with its one-shot token. Exact paths, session and file identity are re-verified before deleting.", {
                strings("paths", "Exact paths to delete (same as the probe)", required = true)
                string("token", "Token returned by file_delete_probe", required = true)
            }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = io {
                val token = args.reqStr("token")
                val paths = args.strs("paths")
                if (paths.isEmpty()) throw InvalidArgsException("no paths")
                val entry = deletions.consume(token, call.sessionId)
                    ?: return@io ToolResult.error("TOKEN_INVALID", "Confirm token missing, expired (60s), replayed, or issued for another session. Re-run file_delete_probe.")
                val canonical = DeleteConfirmation.collapseOverlaps(paths.map { resolve(it, call.sessionId).path })
                if (canonical.toSet() != entry.paths.toSet())
                    return@io ToolResult.error("PATH_MISMATCH", "Paths differ from the probed list. Re-run file_delete_probe.")
                ToolResult.text(canonical.map { path ->
                    val t = resolve(path, call.sessionId)
                    val snap = entry.identity[path]
                    val now = t.fs.stat(path)
                    if (snap != null && (now == null || now.size != snap.size || now.mtime != snap.modified || now.dir != snap.dir))
                        return@map "refused: ${t.path} (changed since probe: re-run file_delete_probe)"
                    // 任何后端的根都不可删除：SAF 授权根、app-private home 根同理。
                    // 方向 A 之前只判 saf:，会让 home 根被整目录删除，这里补齐。
                    if (t.fs.isRoot(t.path)) return@map "refused: ${t.path} (backend root cannot be deleted)"
                    t.fs.delete(path).also { invalidate(path) }
                }.joinToString("\n"))
            }
        },
        object : Tool("archive_create", ToolGroup.Files, Risk.write, false, "Zip files/folders into an archive inside granted storage folders.", {
            strings("paths", "Inputs", required = true)
            string("output", "Output .zip path", required = true)
        }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = io {
                val out = resolve(args.reqStr("output"), call.sessionId)
                val inputs = args.strs("paths").map { resolve(it, call.sessionId) }
                if (inputs.isEmpty()) throw InvalidArgsException("no paths")
                inputs.firstOrNull { it.fs.stat(it.path) == null }?.let { throw InvalidArgsException("Not found: ${it.path}") }
                out.fs.mkdirs(out.path.substringBeforeLast('/', ""))
                val names = HashSet<String>()
                var files = 0
                out.fs.openWrite(out.path, append = false).use { raw ->
                    ZipOutputStream(raw.buffered()).use { zip ->
                        inputs.forEach { src ->
                            val base = src.path.substringBeforeLast('/', "")
                            // 流式遍历：去掉 2 万条物化上限，边遍历边写 zip。
                            // sorted=true 保持与原 list() 一致的「目录在前+名字升序」条目顺序，
                            // 否则 (2) name 去重命名会分配到不同文件。
                            src.fs.forEachEntry(src.path, recursive = true, sorted = true) { p, e ->
                                if (!allowed(p, call.sessionId) || p == out.path) return@forEachEntry true
                                if (e.dir) return@forEachEntry true
                                var name = p.removePrefix("$base/")
                                var k = 2
                                while (!names.add(name)) name = "(${k++}) $name"
                                zip.putNextEntry(ZipEntry(name))
                                src.fs.openRead(p).use { it.copyTo(zip) }
                                zip.closeEntry(); files++
                                true
                            }
                        }
                    }
                }
                invalidate(out.path)
                ToolResult.text("Created ${out.path} ($files files)", fileCard(out, true, context.getString(R.string.card_files_n, files), size = out.fs.stat(out.path)?.size))
            }
        },
        object : Tool("archive_extract", ToolGroup.Files, Risk.write, false, "Extract a .zip archive inside granted storage folders.", {
            string("archive", "Zip path", required = true)
            string("dest", "Destination folder, default next to the archive")
            bool("overwrite", "Replace files that already exist (default: skip them)")
        }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = io {
                val zip = resolve(args.reqStr("archive"), call.sessionId)
                val zipEntry = zip.fs.stat(zip.path) ?: throw InvalidArgsException("Not found: ${zip.path}")
                if (zipEntry.dir) throw InvalidArgsException("Not a file: ${zip.path}")
                val destPath = args.str("dest") ?: "${zip.path.substringBeforeLast('/', "")}/${zip.path.substringAfterLast('/').substringBeforeLast('.')}"
                val dest = resolve(destPath, call.sessionId)
                val overwrite = args.bool("overwrite") == true
                dest.fs.mkdirs(dest.path)
                var n = 0; var skippedUnsafe = 0; var skippedExisting = 0; var replaced = 0
                fun extract(charset: java.nio.charset.Charset): Boolean {
                    zip.fs.openRead(zip.path).use { raw ->
                        ZipInputStream(raw, charset).use { zis ->
                            while (true) {
                                val e = zis.nextEntry ?: break
                                val name = e.name.trimEnd('/')
                                // zip-slip: entry names must stay inside dest. A startsWith(dest)
                                // check on outPath is useless because outPath is built by prefixing
                                // dest.path, so it always starts with dest regardless of the name.
                                // Reject absolute paths, backslash separators, empty/dot segments
                                // and any parent traversal before joining.
                                val unsafe = name.isEmpty() || name == "." ||
                                    name.startsWith("/") || name.startsWith("\\") ||
                                    name.contains('\\') || name.split('/').any { it == ".." || it.isEmpty() }
                                if (unsafe) { skippedUnsafe++; continue }
                                val outPath = "${dest.path}/$name"
                                if (e.isDirectory) { dest.fs.mkdirs(outPath); continue }
                                if (dest.fs.stat(outPath) != null) {
                                    if (!overwrite) { skippedExisting++; continue }
                                    replaced++
                                }
                                dest.fs.mkdirs(outPath.substringBeforeLast('/', ""))
                                dest.fs.openWrite(outPath, append = false).use { o -> zis.copyTo(o) }
                                n++
                            }
                        }
                    }
                    return false
                }
                val ok = runCatching { extract(Charsets.UTF_8) }.getOrElse { e ->
                    if (e is IllegalArgumentException || e is java.nio.charset.CharacterCodingException) {
                        // Windows tools write GBK names without the UTF-8 flag.
                        n = 0; skippedExisting = 0; replaced = 0
                        extract(java.nio.charset.Charset.forName("GBK"))
                    } else throw e
                }
                invalidate(dest.path)
                ToolResult.text(card = fileCard(dest, false, context.getString(R.string.card_extracted_n, n), size = null), text = buildString {
                    append("Extracted $n files to ${dest.path}")
                    if (replaced > 0) append("; replaced $replaced existing")
                    if (skippedExisting > 0) append("; skipped $skippedExisting that already exist (overwrite=true to replace)")
                    if (skippedUnsafe > 0) append("; skipped $skippedUnsafe unsafe entries pointing outside the folder")
                    if (ok) append("")
                })
            }
        },
    )
}
