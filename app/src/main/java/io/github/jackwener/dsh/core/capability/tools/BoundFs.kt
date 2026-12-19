package io.github.jackwener.dsh.core.capability.tools

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * 绑定的文件 I/O 后端：`file_*` 工具通过它访问文件，不再写死 SAF DocumentsContract。
 *
 * 两个实现：
 * - [SafFsBackend]：绑定到某个已授予的 SAF 根，委托 [SafFs]（共享存储）。
 * - [LocalFs]：绑定到 App 私有目录 `<filesDir>/home`，直接用 java.io（引擎 cwd，同 UID 可达）。
 *
 * 这样 `file_read` 的 PDF/Office/HEIC 解析既能作用于用户授权的共享存储文件，也能作用于引擎
 * 工作目录里的文件——后者此前只有引擎 bash/read（POSIX）能读，`file_*` 反而读不到，反直觉。
 * [LocalFs] 把所有路径限制在绑定目录内（折叠 `..` 后校验前缀），防止越界到 `dsh-home` 等敏感目录。
 */
internal interface BoundFs {
    /** 后端身份，用于跨后端移动判断（SAF 根用 tree URI，本地用 local:<base>）。 */
    val id: String
    /** 路径是否就是本后端的根。 */
    fun isRoot(path: String): Boolean
    fun stat(path: String): SafEntry?
    fun openRead(path: String): InputStream
    fun openWrite(path: String, append: Boolean): OutputStream
    fun list(path: String, recursive: Boolean, limit: Int): Pair<List<Pair<String, SafEntry>>, Boolean>

    /**
     * 流式遍历优化版：边遍历边把条目交给 [sink]，[sink] 返回 false 立即终止（早停）。
     * 默认实现退化到 [list]（一次性物化），保持向后兼容；支持早停的后端覆写它。
     * [sorted] 为 false 时后端可跳过逐目录排序（调用方自行排序时省掉）。
     */
    fun forEachEntry(path: String, recursive: Boolean, sorted: Boolean, sink: (String, SafEntry) -> Boolean) {
        val (all, _) = list(path, recursive, Int.MAX_VALUE)
        for ((p, e) in all) if (!sink(p, e)) return
    }

    fun walk(path: String, limit: Int): List<SafEntry>
    fun mkdirs(path: String): String
    fun delete(path: String): String
    fun move(from: String, to: String, copy: Boolean): String
}

/** SAF 后端：委托 [SafFs]，root 在构造时绑定。 */
internal class SafFsBackend(
    private val saf: SafFs,
    val root: SafRoot,
) : BoundFs {
    override val id: String get() = "saf:${root.uri}"
    // resolve() 传入的 path 已经过 registry.canonical，root.path 也是规范路径，直接比较即可。
    override fun isRoot(path: String) = path.equals(root.path, ignoreCase = true)
    override fun stat(path: String) = saf.stat(root, path)
    override fun openRead(path: String) = saf.openRead(root, path)
    override fun openWrite(path: String, append: Boolean) = saf.openWrite(root, path, append)
    override fun list(path: String, recursive: Boolean, limit: Int) = saf.list(root, path, recursive, limit)
    override fun forEachEntry(path: String, recursive: Boolean, sorted: Boolean, sink: (String, SafEntry) -> Boolean) =
        saf.forEachEntry(root, path, recursive, sorted, sink)
    override fun walk(path: String, limit: Int) = saf.walk(root, path, limit)
    override fun mkdirs(path: String) = saf.mkdirs(root, path)
    override fun delete(path: String) = saf.delete(root, path)
    override fun move(from: String, to: String, copy: Boolean) = saf.move(root, from, to, copy)
}

/** 本地私有目录后端：所有路径折叠后必须落在 [base] 内（含自身）。纯 java.io，JVM 可单测。 */
internal class LocalFs(private val baseRaw: String) : BoundFs {
    private val base: String = File(baseRaw).canonicalPath
    override val id: String get() = "local:$base"

    /** 把 [path] 解析成 base 内的 File；越界返回 null。绝对路径、base 相对路径、`~`/`~/` 都接受。 */
    fun resolve(path: String): File? {
        val expanded = when {
            path == "~" -> base
            path.startsWith("~/") -> "$base/${path.removePrefix("~/")}"
            else -> path
        }
        val f = runCatching {
            val abs = File(expanded).let { if (it.isAbsolute) it else File(base, it.path) }
            abs.canonicalFile
        }.getOrNull() ?: return null
        // 用 File.separator 而非硬编码 '/':canonicalFile.path 在 Windows 用 '\\'，
        // 硬编码正斜杠会让子路径判定永远失败（JVM 单测全红；Android/Linux 不受影响）。
        val prefix = base + File.separator
        return f.takeIf { it.path == base || it.path.startsWith(prefix) }
    }

    override fun isRoot(path: String) = resolve(path)?.path == base

    override fun stat(path: String): SafEntry? {
        val f = resolve(path) ?: return null
        if (!f.exists()) return null
        return SafEntry(f.path, f.name, f.isDirectory, if (f.isDirectory) 0L else f.length(), f.lastModified())
    }

    override fun openRead(path: String): InputStream {
        val f = resolve(path) ?: throw IllegalStateException("cannot open $path for reading")
        return FileInputStream(f)
    }

    override fun openWrite(path: String, append: Boolean): OutputStream {
        val f = resolve(path) ?: throw IllegalStateException("cannot open $path for writing")
        f.parentFile?.mkdirs()
        return FileOutputStream(f, append)
    }

    override fun list(path: String, recursive: Boolean, limit: Int): Pair<List<Pair<String, SafEntry>>, Boolean> {
        val root = resolve(path) ?: return emptyList<Pair<String, SafEntry>>() to false
        val out = ArrayList<Pair<String, SafEntry>>()
        var more = false
        fun sorted(dir: File): List<File> =
            (dir.listFiles()?.toList() ?: emptyList()).sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
        fun visit(dir: File, depth: Int) {
            for (k in sorted(dir)) {
                if (out.size >= limit) { more = true; return }
                val e = SafEntry(k.path, k.name, k.isDirectory, if (k.isDirectory) 0L else k.length(), k.lastModified())
                out += k.path to e
                if (recursive && k.isDirectory && depth < 16) visit(k, depth + 1)
            }
        }
        visit(root, 0)
        return out to more
    }

    override fun forEachEntry(path: String, recursive: Boolean, sorted: Boolean, sink: (String, SafEntry) -> Boolean) {
        val root = resolve(path) ?: return
        fun kids(dir: File): List<File> {
            val raw = dir.listFiles()?.toList() ?: emptyList()
            return if (sorted) raw.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })) else raw
        }
        fun visit(dir: File, depth: Int): Boolean {
            for (k in kids(dir)) {
                val e = SafEntry(k.path, k.name, k.isDirectory, if (k.isDirectory) 0L else k.length(), k.lastModified())
                if (!sink(k.path, e)) return false // 早停
                if (recursive && k.isDirectory && depth < 16 && !visit(k, depth + 1)) return false
            }
            return true
        }
        visit(root, 0)
    }

    override fun walk(path: String, limit: Int): List<SafEntry> {
        val root = resolve(path) ?: return emptyList()
        val out = ArrayList<SafEntry>()
        fun visit(dir: File, depth: Int) {
            if (out.size >= limit || depth > 16) return
            for (k in dir.listFiles() ?: emptyArray()) {
                if (out.size >= limit) return
                if (k.isDirectory) visit(k, depth + 1)
                else out += SafEntry(k.path, k.name, false, k.length(), k.lastModified())
            }
        }
        visit(root, 0)
        return out
    }

    override fun mkdirs(path: String): String {
        val f = resolve(path) ?: return "failed $path"
        return if (f.isDirectory || f.mkdirs()) "ok $f" else "failed $path"
    }

    override fun delete(path: String): String {
        val f = resolve(path) ?: return "failed $path"
        return if (f.deleteRecursively()) "deleted $path" else "failed $path"
    }

    override fun move(from: String, to: String, copy: Boolean): String {
        val src = resolve(from) ?: return "failed $from: not found"
        var dst = resolve(to) ?: return "failed $to"
        if (dst.isDirectory) dst = File(dst, src.name)
        if (src.path == dst.path) return "skip $from: same path"
        return if (copy) {
            if (src.isDirectory) src.copyRecursively(dst) else src.copyTo(dst, overwrite = true)
            "copied $from → $dst"
        } else {
            val ok = src.renameTo(dst)
            if (ok) "moved $from → $dst" else "failed $from: cannot move"
        }
    }
}
