package io.github.jackwener.dsh.core.capability.tools

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.InputStream
import java.io.OutputStream

/**
 * SAF 路线 B 的 I/O 层：所有共享存储读写都经系统 SAF（`DocumentsContract`）完成，而不是
 * `java.io.File`。`MANAGE_EXTERNAL_STORAGE` 移除后，App 对共享存储没有路径级权限，只有用户
 * 逐根授予的 tree URI；本类把"规范路径"映射到某个已授予根内的 document id，再走 ContentResolver。
 *
 * 只认 `com.android.externalstorage.documents` 这类能映射到真实目录的 tree（[SafRoots.grant]
 * 用 [io.github.jackwener.dsh.core.platform.Workspace.pickedDir] 过滤过）；document id 约定为
 * `<treeDocId>/<相对路径>`，这是 ExternalStorageProvider 的 id 形式（`primary:foo/bar`）。
 *
 * 失败语义：找不到根/文档时抛 [SafDeniedException]（带稳定错误码），底层 I/O 失败抛
 * [IllegalStateException]，由工具层转成模型可读的失败信息。
 */
class SafFs(private val context: Context, private val registry: SafRootRegistry) {

    private val resolver: ContentResolver get() = context.contentResolver

    /** 判定 [path] 落在哪个已授予根内；被拒时抛 [SafDeniedException]（带 registry 给的错误码）。 */
    fun rootOf(path: String, now: Long = System.currentTimeMillis(), sessionId: String? = null): SafRoot =
        when (val d = registry.decide(path, now, sessionId)) {
            is SafDecision.Allowed -> d.root
            is SafDecision.Denied -> throw SafDeniedException(d.code, d.message, path)
        }

    /** [path] 在 [root] 内的 document id（根本身为 tree document id）。 */
    fun docIdOf(root: SafRoot, path: String): String {
        val canonical = registry.canonical(path)
        val rel = when {
            canonical == root.path -> ""
            canonical.startsWith("${root.path}/") -> canonical.removePrefix("${root.path}/")
            else -> throw IllegalArgumentException("$canonical is outside the granted folder ${root.path}")
        }.trim('/')
        val tree = DocumentsContract.getTreeDocumentId(Uri.parse(root.uri))
        return if (rel.isEmpty()) tree else "$tree/$rel"
    }

    /** [path] 的 document URI（带 tree 前缀，供 ContentResolver 使用）。 */
    fun uriOf(root: SafRoot, path: String): Uri =
        DocumentsContract.buildDocumentUriUsingTree(Uri.parse(root.uri), docIdOf(root, path))

    /** 目录的直接子项；[path] 不是目录时抛 [IllegalStateException]。 */
    fun children(root: SafRoot, path: String): List<SafEntry> {
        val parent = docIdOf(root, path)
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(Uri.parse(root.uri), parent)
        val out = ArrayList<SafEntry>()
        resolver.query(uri, PROJECTION, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: id.substringAfterLast('/')
                val mime = c.getString(2) ?: ""
                out += SafEntry(id, name, mime == DocumentsContract.Document.MIME_TYPE_DIR, c.getLong(3), c.getLong(4))
            }
        } ?: throw IllegalStateException("cannot list ${root.path}: provider returned no cursor")
        return out
    }

    /**
     * 一项的元数据；不存在返回 null。
     *
     * 不用 `query(buildDocumentUriUsingTree(docId))` 直接查子项：Android 13 的
     * ExternalStorageProvider 在 `enforceTree → isChildDocument` 里对**不存在**的文档抛
     * `FileNotFoundException`（"Missing file for …"），会让 stat/新建/删除全部炸掉。
     * 改为列出父目录再按 display name 匹配——父目录一定存在，缺项自然得到 null。
     */
    fun stat(root: SafRoot, path: String): SafEntry? {
        val canonical = registry.canonical(path)
        val rootPath = registry.canonical(root.path)
        val rel = when {
            canonical == rootPath -> ""
            canonical.startsWith("$rootPath/") -> canonical.removePrefix("$rootPath/")
            else -> return null
        }
        if (rel.isEmpty()) {
            val uri = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(root.uri),
                DocumentsContract.getTreeDocumentId(Uri.parse(root.uri)))
            resolver.query(uri, PROJECTION, null, null, null)?.use { c ->
                if (!c.moveToFirst()) return null
                val id = c.getString(0) ?: return null
                val name = c.getString(1) ?: rootPath.substringAfterLast('/')
                val mime = c.getString(2) ?: ""
                return SafEntry(id, name, mime == DocumentsContract.Document.MIME_TYPE_DIR, c.getLong(3), c.getLong(4))
            }
            return null
        }
        val parent = rel.substringBeforeLast('/', "")
        val name = rel.substringAfterLast('/')
        val parentPath = if (parent.isEmpty()) rootPath else "$rootPath/$parent"
        return runCatching { children(root, parentPath) }.getOrNull()?.firstOrNull { it.name == name }
    }

    fun openRead(root: SafRoot, path: String): InputStream =
        resolver.openInputStream(uriOf(root, path)) ?: throw IllegalStateException("cannot open $path for reading")

    /** 打开写入流；[append] 为 true 时追加（`wa`），否则截断重写（`wt`）。文档不存在时先建。 */
    fun openWrite(root: SafRoot, path: String, append: Boolean): OutputStream {
        val mode = if (append) "wa" else "wt"
        val uri = if (stat(root, path) == null) {
            createDocument(root, path.substringBeforeLast('/', ""), path.substringAfterLast('/'), MIME_TEXT)
        } else uriOf(root, path)
        return resolver.openOutputStream(uri, mode) ?: throw IllegalStateException("cannot open $path for writing")
    }

    /** 在 [parentPath] 下建文档；已存在同名则返回已存在的真实 URI，都失败则抛（不猜 URI 继续写）。 */
    fun createDocument(root: SafRoot, parentPath: String, name: String, mime: String): Uri {
        val parent = uriOf(root, parentPath.ifEmpty { root.path })
        DocumentsContract.createDocument(resolver, parent, mime, name)?.let { return it }
        // provider 可能因重名自动改名（"a (1).txt"）而拒绝精确名；只在父目录里找真实存在的文档，
        // 绝不凭路径拼一个猜测的 URI 继续写——那会写到非预期目标或静默失败，违背 fail-closed。
        childNamed(root, parentPath.ifEmpty { root.path }, name)?.let { existing ->
            return DocumentsContract.buildDocumentUriUsingTree(Uri.parse(root.uri), existing.docId)
        }
        throw IllegalStateException("cannot create $name under $parentPath in ${root.path}")
    }

    /** 同名文件在 [parentPath] 下是否已存在（用于"存在就跳过/覆盖"的判定）。 */
    fun exists(root: SafRoot, path: String): Boolean = stat(root, path) != null

    /** 目录里找同名子项（SAF 的 display name 可能与请求名不同，如重名自动加 " (1)"）。 */
    fun childNamed(root: SafRoot, parentPath: String, name: String): SafEntry? =
        runCatching { children(root, parentPath) }.getOrNull()?.firstOrNull { it.name == name }

    /** 逐级建目录（已存在的跳过）；返回 "ok <path>" 或 "failed <path>"。 */
    fun mkdirs(root: SafRoot, path: String): String {
        val rel = registry.canonical(path).removePrefix(root.path).trim('/')
        if (rel.isEmpty()) return "ok ${root.path}"
        var cur = root.path
        for (seg in rel.split('/')) {
            cur = if (cur.isEmpty()) seg else "$cur/$seg"
            val existing = stat(root, cur)
            if (existing != null) { if (!existing.dir) return "failed $cur: not a directory"; continue }
            val parentPath = cur.substringBeforeLast('/', "")
            val created = DocumentsContract.createDocument(resolver, uriOf(root, parentPath.ifEmpty { root.path }),
                DocumentsContract.Document.MIME_TYPE_DIR, seg)
            if (created == null) return "failed $cur"
        }
        return "ok $cur"
    }

    /** 删除文档或目录（递归）；不存在返回 "not found <path>"。 */
    fun delete(root: SafRoot, path: String): String {
        val entry = stat(root, path) ?: return "not found $path"
        val ok = runCatching { DocumentsContract.deleteDocument(resolver, uriOf(root, path)) }.getOrDefault(false)
        return if (ok) "deleted $path" else "failed $path"
    }

    /**
     * 重命名/移动一项。同一父目录内用 renameDocument；跨目录则复制到目标再删源（SAF 没有原子 move）。
     * [to] 以 '/' 结尾或目标是已存在目录时表示"移进这个目录"。
     */
    fun move(root: SafRoot, from: String, to: String, copy: Boolean): String {
        val src = stat(root, from) ?: return "failed $from: not found"
        val dest = if (to.endsWith("/")) "$to/${from.substringAfterLast('/')}" else to
        if (dest == from) return "skip $from: same path"
        val existing = stat(root, dest)
        if (existing != null && !existing.dir) return "skip $from: $dest exists"
        val finalPath = if (existing?.dir == true) "$dest/${from.substringAfterLast('/')}" else dest
        if (stat(root, finalPath) != null) return "skip $from: $finalPath exists"
        val sameParent = from.substringBeforeLast('/', "") == finalPath.substringBeforeLast('/', "")
        if (sameParent && src.dir.not()) {
            val renamed = runCatching { DocumentsContract.renameDocument(resolver, uriOf(root, from), finalPath.substringAfterLast('/')) }.getOrNull()
            if (renamed != null) return "renamed $from → $finalPath"
        }
        // 跨目录或目录：递归复制，非 copy 时删源。
        if (!copyTree(root, from, finalPath)) return "failed $from: cannot write $finalPath"
        if (!copy) delete(root, from)
        return if (copy) "copied $from → $finalPath" else "moved $from → $finalPath"
    }

    /** 把 [from]（文件或目录）复制到 [to]；成功 true。 */
    fun copyTree(root: SafRoot, from: String, to: String): Boolean = runCatching {
        val src = stat(root, from) ?: return false
        if (src.dir) {
            mkdirs(root, to)
            for (child in children(root, from)) {
                if (!copyTree(root, "$from/${child.name}", "$to/${child.name}")) return false
            }
            true
        } else {
            openRead(root, from).use { input ->
                openWrite(root, to, append = false).use { output -> input.copyTo(output) }
            }
            true
        }
    }.getOrDefault(false)

    /** 递归遍历 [path] 下的全部文件（最多 [limit] 项）。 */
    fun walk(root: SafRoot, path: String, limit: Int = 5000): List<SafEntry> {
        val out = ArrayList<SafEntry>()
        fun visit(p: String, depth: Int) {
            if (out.size >= limit || depth > 16) return
            val kids = runCatching { children(root, p) }.getOrNull() ?: return
            for (k in kids) {
                if (out.size >= limit) return
                val childPath = "$p/${k.name}"
                if (k.dir) visit(childPath, depth + 1) else out += k
            }
        }
        visit(path, 0)
        return out
    }

    /**
     * 列出 [path] 下的条目（完整路径 + 元数据），按"目录在前、名字升序"排序。
     * [recursive] 时深度优先展开（先目录后子项），最多 [limit] 项，返回 (条目, 是否还有更多)。
     */
    fun list(root: SafRoot, path: String, recursive: Boolean, limit: Int): Pair<List<Pair<String, SafEntry>>, Boolean> {
        val out = ArrayList<Pair<String, SafEntry>>()
        var more = false
        fun sorted(p: String): List<SafEntry> = children(root, p).sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
        fun visit(p: String, depth: Int) {
            for (k in sorted(p)) {
                if (out.size >= limit) { more = true; return }
                val childPath = "$p/${k.name}"
                out += childPath to k
                if (recursive && k.dir && depth < 16) visit(childPath, depth + 1)
            }
        }
        visit(path, 0)
        return out to more
    }

    /**
     * 流式遍历优化版：边遍历边把条目交给 [sink]，[sink] 返回 false 立即终止（早停）。
     * [sorted] 为 false 时跳过逐目录排序 —— file_search 最后自行排序，遍历期排序可省。
     * 与 [list] 的 DFS 顺序一致（深度 <16、目录在前仅当 sorted）。
     */
    fun forEachEntry(root: SafRoot, path: String, recursive: Boolean, sorted: Boolean, sink: (String, SafEntry) -> Boolean) {
        fun kids(p: String): List<SafEntry> {
            val raw = children(root, p)
            return if (sorted) raw.sortedWith(compareBy({ !it.dir }, { it.name.lowercase() })) else raw
        }
        fun visit(p: String, depth: Int): Boolean {
            for (k in kids(p)) {
                val childPath = "$p/${k.name}"
                if (!sink(childPath, k)) return false // 早停
                if (recursive && k.dir && depth < 16 && !visit(childPath, depth + 1)) return false
            }
            return true
        }
        visit(path, 0)
    }

    companion object {
        const val MIME_TEXT = "text/plain"
        private val PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
    }
}

/** SAF 目录/文件条目。[docId] 是 provider 的 document id。 */
data class SafEntry(val docId: String, val name: String, val dir: Boolean, val size: Long, val mtime: Long)

/** 白名单拒绝：带稳定错误码（[SafDenial.NOT_GRANTED] / [SafDenial.EXPIRED]），由 CapabilityHub 转成 ToolResult.error。 */
class SafDeniedException(val code: String, message: String, val path: String = "") : Exception(message)
