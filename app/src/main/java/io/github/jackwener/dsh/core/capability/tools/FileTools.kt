package io.github.jackwener.dsh.core.capability.tools

import android.content.Context
import android.util.Base64
import android.webkit.MimeTypeMap
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.capability.CallContext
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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.serialization.json.JsonObject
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
 * 受保护路径黑名单（[ProtectedPaths]）作为第二层保留：用户授予了 /sdcard 时 DCIM 等仍在清单里。
 */
@Singleton
class FileTools @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    private val safRoots: SafRootsStore,
) : ToolSet {
    private val registry get() = safRoots.registry
    private val saf get() = SafFs(context, registry)

    /** Session-scoped one-shot deletion tokens (SAF two-stage confirm); survives across invokes. */
    private val deletions = DeleteConfirmation()

    /** 归一化的受保护根，随设置变化刷新；@Volatile 供跨线程读。null = 设置尚未加载完成（fail-closed）。 */
    @Volatile private var protectedRoots: List<String>? = null
    private val gateScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        gateScope.launch {
            settings.settings.map { it.protectedPaths }.distinctUntilChanged().collect { paths ->
                protectedRoots = ProtectedPaths.normalizeRoots(paths, externalRoot)
            }
        }
    }

    private val externalRoot: String get() = android.os.Environment.getExternalStorageDirectory().canonicalPath

    private fun isProtected(path: String): Boolean {
        val roots = protectedRoots ?: return true
        return ProtectedPaths.isProtected(path, roots, externalRoot)
    }

    /** 公共兜底门：给出一次 file_* 调用里首个命中的受保护路径（若没有则 null）。 */
    fun protectedHit(tool: String, args: JsonObject): String? {
        val roots = protectedRoots ?: return NOT_READY_HIT
        val targets = ProtectedPaths.targetsOf(tool, args)
        targets.firstOrNull { isProtected(it) }?.let { return it }
        ProtectedPaths.ancestorTargetsOf(tool, args).firstNotNullOfOrNull {
            ProtectedPaths.containsProtected(it, roots, externalRoot)
        }?.let { return it }
        return null
    }

    companion object {
        /** 设置未加载完成时 [protectedHit] 返回的哨兵。 */
        const val NOT_READY_HIT = "<settings-not-loaded>"
        const val MAX_CHARS = 100_000
        const val MAX_COPY = 64L shl 20
        const val MAX_SEARCH_BYTES = 32L shl 20
        const val NO_ROOT =
            "No storage folder is granted to DSH. Ask the user to grant a folder in DSH → Settings → Phone → Storage access; nothing was read or changed."
    }

    /** A resolved target: canonical path inside a granted SAF root. */
    private class Target(val path: String, val root: SafRoot)

    private fun defaultRoot(): SafRoot = registry.active(System.currentTimeMillis()).firstOrNull()
        ?: throw SafDeniedException(SafDenial.NOT_GRANTED, NO_ROOT)

    /** 归一化 + 白名单判定 + 受保护路径判定。拒绝抛 [SafDeniedException] / [ProtectedPathException]。 */
    private fun resolve(path: String?): Target {
        val p = path?.takeIf { it.isNotBlank() } ?: defaultRoot().path
        val canonical = registry.canonical(p)
        if (isProtected(canonical)) throw ProtectedPathException(canonical)
        return when (val d = registry.decide(canonical, System.currentTimeMillis())) {
            is SafDecision.Allowed -> Target(canonical, d.root)
            is SafDecision.Denied -> throw SafDeniedException(d.code, d.message)
        }
    }

    /** 子项判定：未授予根内的子项不返回（不泄露存在），受保护路径不返回。 */
    private fun allowed(path: String): Boolean {
        if (isProtected(path)) return false
        return registry.decide(path, System.currentTimeMillis()) is SafDecision.Allowed
    }

    private fun line(dir: Boolean, size: Long, mtime: Long, path: String): String {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(mtime))
        return if (dir) "d  ${"-".padStart(9)}  $date  $path/" else "-  ${human(size).padStart(9)}  $date  $path"
    }

    private fun human(n: Long): String = when {
        n >= 1L shl 30 -> "%.1fG".format(n / (1L shl 30).toDouble())
        n >= 1L shl 20 -> "%.1fM".format(n / (1L shl 20).toDouble())
        n >= 1L shl 10 -> "%.1fK".format(n / (1L shl 10).toDouble())
        else -> "${n}B"
    }

    private fun entryLine(path: String, e: SafEntry): String = line(e.dir, e.size, e.mtime, path)

    /** 文本判定：前 4KB 有 NUL 即按二进制处理。 */
    private fun looksBinary(open: () -> InputStream): Boolean = open().use { s ->
        val buf = ByteArray(4096); val n = s.read(buf)
        (0 until maxOf(n, 0)).any { buf[it] == 0.toByte() }
    }

    /** UTF-8 when the first 64 KB decode cleanly, otherwise GB18030. */
    private fun charsetOf(open: () -> InputStream): java.nio.charset.Charset {
        val head = open().use { s -> ByteArray(65_536).let { b -> b.copyOf(maxOf(0, s.read(b))) } }
        val ok = runCatching {
            Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(head))
        }.isSuccess || head.size == 65_536 && runCatching {
            Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(head, 0, head.size - 4))
        }.isSuccess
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
        saf.openRead(t.root, t.path).use { i -> f.outputStream().use { i.copyTo(it) } }
        return f
    }

    private suspend fun io(block: suspend CoroutineScope.() -> ToolResult): ToolResult = withContext(Dispatchers.IO) { block() }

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
                val t = resolve(args.str("dir"))
                val limit = (args.int("limit") ?: 100).coerceIn(1, 1000)
                val name = args.str("name")?.takeIf { it.isNotEmpty() }?.let { ShellFiles.globRegex(it) }
                val byPath = args.str("name")?.contains('/') == true
                val text = args.str("content")?.takeIf { it.isNotEmpty() }?.let {
                    if (args.bool("regex") == true) Regex(it, RegexOption.IGNORE_CASE) else Regex(Regex.escape(it), RegexOption.IGNORE_CASE)
                }
                val hits = ArrayList<Pair<String, SafEntry>>()
                val (entries, _) = saf.list(t.root, t.path, recursive = true, limit = 20_000)
                for ((p, e) in entries) {
                    if (e.dir || !allowed(p)) continue
                    if (name != null) {
                        val subject = if (byPath) p.removePrefix(t.path).trimStart('/') else e.name
                        if (!name.matches(subject)) continue
                    }
                    if (text != null) {
                        if (e.size > MAX_SEARCH_BYTES) continue
                        val ok = runCatching {
                            saf.openRead(t.root, p).use { s ->
                                val head = ByteArray(4096); s.mark(4096); val n = s.read(head)
                                if ((0 until maxOf(n, 0)).any { head[it] == 0.toByte() }) return@use false
                                s.reset()
                                s.bufferedReader().lineSequence().any { text.containsMatchIn(it) }
                            }
                        }.getOrDefault(false)
                        if (!ok) continue
                    }
                    hits += p to e
                    if (hits.size >= 20_000) break
                }
                val sorted = when (args.str("sort")) {
                    "largest" -> hits.sortedByDescending { it.second.size }
                    "name" -> hits.sortedBy { it.second.name.lowercase() }
                    else -> hits.sortedByDescending { it.second.mtime }
                }
                val shown = sorted.take(limit)
                ToolResult.text(if (shown.isEmpty()) "No files found." else
                    "${sorted.size} match(es)${if (sorted.size > limit) ", showing $limit" else ""}:\n" +
                        shown.joinToString("\n") { (p, e) -> entryLine(p, e) })
            }
        },
        object : Tool("file_list", ToolGroup.Files, Risk.read, false,
            "List a directory inside a granted storage folder (size, modified time).", {
            string("path", "Directory, default the first granted folder")
            bool("recursive", "Include subdirectories")
            int("limit", "Max entries, default 300")
        }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = io {
                val t = resolve(args.str("path"))
                val limit = (args.int("limit") ?: 300).coerceIn(1, 2000)
                val (all, more) = saf.list(t.root, t.path, recursive = args.bool("recursive") == true, limit = limit + 1)
                val kept = all.filter { (p, _) -> allowed(p) }
                val shown = kept.take(limit)
                val tail = when {
                    more || kept.size > limit -> "\n…(more entries not shown; use file_search or a narrower folder)"
                    else -> ""
                }
                ToolResult.text(if (shown.isEmpty()) "(empty)" else shown.joinToString("\n") { (p, e) -> entryLine(p, e) } + tail)
            }
        },
        object : Tool("file_read", ToolGroup.Files, Risk.read, false,
            "Read a file inside a granted storage folder. Text files return text (use offset/limit lines for big files; GBK/GB18030 is detected); " +
                "images return the image (any size, HEIC included); PDF, Word (docx), Excel (xlsx) and PowerPoint (pptx) return their text.", {
                string("path", "File path", required = true)
                int("offset", "First line (0-based)")
                int("limit", "Number of lines, default 400")
                string("pages", "PDF only: page range like \"1-5\" (default the first 10 pages)")
            }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = io {
                val t = resolve(args.reqStr("path"))
                val e = saf.stat(t.root, t.path) ?: throw InvalidArgsException("Not a file: ${t.path}")
                if (e.dir) throw InvalidArgsException("Not a file: ${t.path}")
                val ext = t.path.substringAfterLast('.', "").lowercase()
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: ""
                val off = (args.int("offset") ?: 0).coerceAtLeast(0)
                val lim = (args.int("limit") ?: 400).coerceIn(1, 4000)
                val described = entryLine(t.path, e)
                val open = { saf.openRead(t.root, t.path) }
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
                    looksBinary(open) -> ToolResult.text("Binary file (${mime.ifEmpty { ext }}), ${human(e.size)}. Cannot show content" +
                        (if (ext in setOf("doc", "xls", "ppt")) " (legacy Office format; only docx/xlsx/pptx text can be read)." else "."))
                    else -> {
                        val cs = charsetOf(open)
                        val lines = open().bufferedReader(cs).useLines { it.drop(off).take(lim + 1).toList() }
                        val note = if (cs != Charsets.UTF_8) "[decoded as ${cs.name()}]\n" else ""
                        ToolResult.text(note + capChars(lines.take(lim).joinToString("\n"), off) +
                            if (lines.size > lim) "\n… (more lines; use offset=${off + lim})" else "")
                    }
                }
            }
        },
        object : Tool("file_stat", ToolGroup.Files, Risk.read, false, "Get size/type/modified time of files or folders (folder size is computed).", {
            strings("paths", "Paths", required = true)
        }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = io {
                ToolResult.text(args.strs("paths").map { p ->
                    val t = resolve(p)
                    val e = saf.stat(t.root, t.path) ?: return@map "$p: not found"
                    if (e.dir) {
                        val files = saf.walk(t.root, t.path)
                        "${t.path}/: folder, ${files.size} files, ${human(files.sumOf { it.size })}"
                    } else entryLine(t.path, e)
                }.joinToString("\n"))
            }
        },
        object : Tool("file_write", ToolGroup.Files, Risk.write, false, "Create or overwrite a text file (or append) inside a granted storage folder.", {
            string("path", "File path", required = true)
            string("content", "Text content", required = true)
            bool("append", "Append instead of overwrite")
        }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = io {
                val t = resolve(args.reqStr("path"))
                val bytes = (args.str("content") ?: "").toByteArray(Charsets.UTF_8)
                saf.mkdirs(t.root, t.path.substringBeforeLast('/', ""))
                saf.openWrite(t.root, t.path, append = args.bool("append") == true).use { it.write(bytes) }
                val size = saf.stat(t.root, t.path)?.size ?: bytes.size.toLong()
                ToolResult.text("Wrote ${t.path} (${human(size)})")
            }
        },
        object : Tool("file_mkdir", ToolGroup.Files, Risk.write, false, "Create folders (with parents) inside a granted storage folder.", {
            strings("paths", "Folders to create", required = true)
        }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = io {
                ToolResult.text(args.strs("paths").map { p -> val t = resolve(p); saf.mkdirs(t.root, t.path) }.joinToString("\n"))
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
                ToolResult.text(items.map { el ->
                    runCatching {
                        val o = el as? JsonObject ?: throw InvalidArgsException("item is not {from,to}")
                        val rawTo = o.reqStr("to")
                        val from = resolve(o.reqStr("from"))
                        val to = resolve(rawTo)
                        if (from.root.uri != to.root.uri)
                            throw InvalidArgsException("Cannot move between different granted folders; copy inside one folder or grant their parent.")
                        val intoFolder = rawTo.endsWith("/") || saf.stat(to.root, to.path)?.dir == true
                        val finalPath = if (intoFolder) "${to.path}/${from.path.substringAfterLast('/')}" else to.path
                        if (isProtected(finalPath)) return@runCatching "refused: $finalPath (destination is in a protected privacy folder)"
                        if (!allowed(finalPath)) return@runCatching "refused: $finalPath (outside the granted folders)"
                        saf.move(from.root, from.path, if (intoFolder) "${to.path}/" else to.path, copy)
                    }.getOrElse { e -> "failed ${(el as? JsonObject)?.str("from")}: ${e.message}" }
                }.joinToString("\n"))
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
                val effective = DeleteConfirmation.collapseOverlaps(paths.map { resolve(it).path })
                val lines = effective.map { path ->
                    val t = resolve(path)
                    val e = saf.stat(t.root, path) ?: return@map "not found ${t.path}"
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
                val canonical = DeleteConfirmation.collapseOverlaps(paths.map { resolve(it).path })
                if (canonical.toSet() != entry.paths.toSet())
                    return@io ToolResult.error("PATH_MISMATCH", "Paths differ from the probed list. Re-run file_delete_probe.")
                ToolResult.text(canonical.map { path ->
                    val t = resolve(path)
                    val snap = entry.identity[path]
                    val now = saf.stat(t.root, path)
                    if (snap != null && (now == null || now.size != snap.size || now.mtime != snap.modified || now.dir != snap.dir))
                        return@map "refused: ${t.path} (changed since probe: re-run file_delete_probe)"
                    if (t.path == t.root.path) return@map "refused: ${t.path} (granted folder root)"
                    saf.delete(t.root, path)
                }.joinToString("\n"))
            }
        },
        object : Tool("archive_create", ToolGroup.Files, Risk.write, false, "Zip files/folders into an archive inside granted storage folders.", {
            strings("paths", "Inputs", required = true)
            string("output", "Output .zip path", required = true)
        }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = io {
                val out = resolve(args.reqStr("output"))
                val inputs = args.strs("paths").map { resolve(it) }
                if (inputs.isEmpty()) throw InvalidArgsException("no paths")
                inputs.firstOrNull { saf.stat(it.root, it.path) == null }?.let { throw InvalidArgsException("Not found: ${it.path}") }
                saf.mkdirs(out.root, out.path.substringBeforeLast('/', ""))
                val names = HashSet<String>()
                var files = 0
                saf.openWrite(out.root, out.path, append = false).use { raw ->
                    ZipOutputStream(raw.buffered()).use { zip ->
                        inputs.forEach { src ->
                            val base = src.path.substringBeforeLast('/', "")
                            val (all, _) = saf.list(src.root, src.path, recursive = true, limit = 20_000)
                            for ((p, e) in all) {
                                if (!allowed(p) || p == out.path) continue
                                if (e.dir) continue
                                var name = p.removePrefix("$base/")
                                if (e.dir) name += "/"
                                var k = 2
                                while (!names.add(name)) name = "(${k++}) $name"
                                zip.putNextEntry(ZipEntry(name))
                                saf.openRead(src.root, p).use { it.copyTo(zip) }
                                zip.closeEntry(); files++
                            }
                        }
                    }
                }
                ToolResult.text("Created ${out.path} ($files files)")
            }
        },
        object : Tool("archive_extract", ToolGroup.Files, Risk.write, false, "Extract a .zip archive inside granted storage folders.", {
            string("archive", "Zip path", required = true)
            string("dest", "Destination folder, default next to the archive")
            bool("overwrite", "Replace files that already exist (default: skip them)")
        }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = io {
                val zip = resolve(args.reqStr("archive"))
                val zipEntry = saf.stat(zip.root, zip.path) ?: throw InvalidArgsException("Not found: ${zip.path}")
                if (zipEntry.dir) throw InvalidArgsException("Not a file: ${zip.path}")
                val destPath = args.str("dest") ?: "${zip.path.substringBeforeLast('/', "")}/${zip.path.substringAfterLast('/').substringBeforeLast('.')}"
                val dest = resolve(destPath)
                val overwrite = args.bool("overwrite") == true
                saf.mkdirs(dest.root, dest.path)
                var n = 0; var skippedUnsafe = 0; var skippedExisting = 0; var replaced = 0
                var protectedEntry: String? = null
                fun extract(charset: java.nio.charset.Charset): Boolean {
                    saf.openRead(zip.root, zip.path).use { raw ->
                        ZipInputStream(raw, charset).use { zis ->
                            while (true) {
                                val e = zis.nextEntry ?: break
                                val outPath = "${dest.path}/${e.name.trimEnd('/')}"
                                if (!outPath.startsWith("${dest.path}/")) { skippedUnsafe++; continue }
                                if (isProtected(outPath)) { protectedEntry = "${e.name} -> $outPath"; return true }
                                if (e.isDirectory) { saf.mkdirs(dest.root, outPath); continue }
                                if (saf.stat(dest.root, outPath) != null) {
                                    if (!overwrite) { skippedExisting++; continue }
                                    replaced++
                                }
                                saf.mkdirs(dest.root, outPath.substringBeforeLast('/', ""))
                                saf.openWrite(dest.root, outPath, append = false).use { o -> zis.copyTo(o) }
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
                protectedEntry?.let { hit ->
                    return@io ToolResult.error("protected_path",
                        "The archive contains $hit, which resolves to a protected privacy folder. Nothing was extracted.")
                }
                ToolResult.text(buildString {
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
