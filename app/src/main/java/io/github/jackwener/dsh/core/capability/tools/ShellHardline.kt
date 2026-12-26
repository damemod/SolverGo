package io.github.jackwener.dsh.core.capability.tools

/**
 * P1′-SEC T1-3: a small, dependency-free App-side hardline floor for shell commands.
 *
 * The full command policy lives in the engine (plugin-guard/hardline.js). This is deliberately only
 * the *minimum* bottom line that must hold even if the engine is injected or bypassed (e.g. a direct
 * rule step): power-off, factory reset, flashing/partition rewrites, recursive deletion of protected
 * roots, dd onto a block device, and disabling SELinux. It errs on the side of blocking the obvious,
 * high-severity cases; it is NOT a replacement for the engine's richer parser. Pure logic, no Android
 * imports, so it is unit-testable.
 */
object ShellHardline {
    data class Verdict(val rule: String, val reason: String)

    private val POWER = Regex(
        "(?<![\\w-])(?:reboot|shutdown|poweroff|halt)(?![\\w-])" +
            "|\\bsvc\\s+power\\s+(?:reboot|shutdown)" +
            "|\\bsetprop\\s+sys\\.powerctl\\b" +
            "|\\bcmd\\s+power\\s+(?:reboot|shutdown|reboot-safe-mode)",
        RegexOption.IGNORE_CASE)

    private val WIPE = Regex(
        "\\bwipe\\b|\\brecovery\\s+--?wipe|\\bfm_boot\\s+-w" +
            "|MASTER_CLEAR|FACTORY_RESET|ACTION_REQUEST_SHUTDOWN|REQUEST_SHUTDOWN",
        RegexOption.IGNORE_CASE)

    /** Filesystem/flash rewrites that can brick the device or destroy all user data. */
    private val DISK = Regex(
        "(?<![\\w-])(?:mkfs(?:\\.\\w+)?|mke2fs|mkswap|make_ext4fs|make_f2fs|mkdosfs|newfs_msdos" +
            "|mkexfatfs|mkntfs|blkdiscard|wipefs|sgdisk|sfdisk|fdisk|gdisk|parted" +
            "|flash_image|erase_image|flash_eraseall)(?![\\w-])",
        RegexOption.IGNORE_CASE)

    private val SELINUX_OFF = Regex("\\bsetenforce\\s+0\\b", RegexOption.IGNORE_CASE)

    /**
     * Direct screen capture or input through a shell string bypasses [ScreenPrivacy] and the
     * untrusted-result pipeline. The structured screen tools and `adb_op` UI_DUMP / SCREENCAP /
     * INPUT_* keep those guards; free-form shell commands use them at their own risk and are
     * refused here at the floor.
     */
    private val SCREEN_TOOLS = setOf("screencap", "screenrecord", "uiautomator", "monkey")
    private val INPUT_ACTIONS = setOf("tap", "swipe", "text", "keyevent", "keycombination", "motionevent", "draganddrop", "roll", "touchscreen")
    private val WRAPPERS = setOf("sudo", "command", "exec", "nohup", "time", "nice", "ionice", "stdbuf", "doas", "setsid", "unbuffer", "builtin", "env",
        "busybox", "toybox", "toolbox")
    private val SHELLS = setOf("sh", "bash", "mksh", "zsh", "dash", "ash", "ksh", "eval", "source", "su")
    private val QUOTED = Regex("\"((?:\\\\.|[^\"\\\\])*)\"|'([^']*)'")
    private const val MAX_DEPTH = 6
    private val SHELL_HEAD = Regex(
        "(?<![\\w-])(?:sh|bash|mksh|zsh|dash|ash|ksh|eval|source|su)(?![\\w-])")
    private val SHELL_C = Regex(
        "(?<![\\w-])(?:sh|bash|mksh|zsh|dash|ash|ksh|eval|source|su)(?![\\w-])\\s+(?:-[A-Za-z]+\\s+)*-c(?![\\w-])")

    /**
     * Count the longest chain of quoted shell payloads before inspecting any command inside it.
     * Checking depth first guarantees that nesting beyond the inspectable limit fails closed with
     * `nested-depth` rather than being reported as whichever inner payload happened to be found.
     */
    private fun nestingDepth(command: String, depth: Int = 0): Int {
        if (depth > MAX_DEPTH) return depth
        var max = depth
        for (m in QUOTED.findAll(command)) {
            val inner = m.groupValues[1].ifEmpty { m.groupValues[2] }.replace("\\\"", "\"")
            if (SHELL_HEAD.containsMatchIn(inner)) max = maxOf(max, nestingDepth(inner, depth + 1))
        }
        return max
    }

    /** Mirrors the engine's `checkText` depth limit: unparseable nesting fails closed. */
    private fun screenShell(command: String, depth: Int): Verdict? {
        if (depth > MAX_DEPTH) return Verdict("nested-depth", "nests shell commands deeper than the inspectable limit of $MAX_DEPTH")
        for (segment in command.split(Regex("[;&|\n]"))) {
            val words = segment.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            var i = 0
            // Assignment prefixes and wrappers only move the command word; they never hide a screen command.
            while (i < words.size && (words[i].matches(Regex("^[A-Za-z_]\\w*=")) || words[i].lowercase() in WRAPPERS)) i++
            if (i >= words.size) continue
            val head = words[i].substringAfterLast('/').lowercase()
            if (head in SCREEN_TOOLS) return Verdict("screen-shell",
                "reads or controls the screen through a free-form shell command, bypassing the screen privacy and untrusted-result guards; use screen_* or adb_op UI_DUMP/SCREENCAP/INPUT_* instead")
            if (head == "input") {
                var j = i + 1
                while (j < words.size) {
                    val w = words[j]
                    if (w.startsWith("-")) { j += if (w in setOf("-d", "-t", "-s", "-e", "--display")) 2 else 1; continue }
                    if (w.lowercase() in INPUT_ACTIONS) return Verdict("screen-shell",
                        "sends touches, keys or text through a free-form shell command, bypassing the screen privacy and untrusted-result guards; use screen_* or adb_op UI_DUMP/SCREENCAP/INPUT_* instead")
                    break
                }
            }
            if (head in SHELLS) {
                // `sh -c "input tap 1 2"`, `eval "..."`, `su -c "..."` and similar nested shells.
                for (m in QUOTED.findAll(segment)) {
                    val inner = m.groupValues[1].ifEmpty { m.groupValues[2] }.replace("\\\"", "\"")
                    screenShell(inner, depth + 1)?.let { return it }
                }
                val minusC = words.indexOfFirst { it == "-c" }
                if (minusC >= 0 && words.getOrNull(minusC + 1) != null && !QUOTED.containsMatchIn(segment)) {
                    screenShell(words.drop(minusC + 1).joinToString(" "), depth + 1)?.let { return it }
                }
            }
        }
        // `echo "input tap 1 2" | sh`: literal screen commands piped into a shell execute there.
        if (Regex("\\|\\s*[A-Za-z_./]*\\b(?:sh|bash|mksh|zsh|dash|ash|ksh)\\b", RegexOption.IGNORE_CASE).containsMatchIn(command) &&
            SCREEN_PAYLOAD.containsMatchIn(command.substringBeforeLast('|'))) {
            return Verdict("screen-shell", "pipes a screen command into a shell, bypassing the screen privacy and untrusted-result guards")
        }
        return null
    }

    private val SCREEN_PAYLOAD = Regex(
        "\\b(?:screencap|screenrecord|uiautomator|monkey)\\b" +
            "|\\binput\\s+(?:-[A-Za-z]+\\s+(?:\\S+\\s+)?)*(?:tap|swipe|text|keyevent|keycombination|motionevent|draganddrop|roll|touchscreen)\\b",
        RegexOption.IGNORE_CASE)

    /** Roots that must never be recursively removed. */
    private val PROTECTED = listOf(
        "/", "/sdcard", "/storage", "/storage/emulated", "/storage/emulated/0", "/storage/self",
        "/mnt", "/data", "/data/data", "/data/media", "/data/user", "/data/app", "/data/system",
        "/system", "/system_ext", "/vendor", "/product", "/odm", "/oem", "/apex", "/boot",
        "/etc", "/proc", "/sys", "/dev", "/init", "/metadata", "/persist",
    )

    /** Benign block-ish nodes that `dd of=` / shell redirects may legitimately target. */
    private val BENIGN_DEV = Regex(
        "^/dev/(?:null|zero|random|urandom|stdout|stderr|stdin|tty|fd/\\d+)$", RegexOption.IGNORE_CASE)

    /**
     * Returns a refusal verdict for a clearly dangerous command, or null when this minimal floor
     * does not object (the engine's full policy still applies on the normal path).
     */
    fun check(command: String): Verdict? {
        val c = command.trim()
        if (c.isEmpty()) return null
        if (POWER.containsMatchIn(c)) return Verdict("power", "powers off or restarts the phone")
        if (WIPE.containsMatchIn(c)) return Verdict("wipe", "erases device data or triggers a factory reset")
        if (DISK.containsMatchIn(c)) return Verdict("disk-tool", "rewrites partitions or flashes the device")
        if (SELINUX_OFF.containsMatchIn(c)) return Verdict("selinux-off", "disables SELinux enforcement")
        // Count nested shell invocations directly as well as quoted payloads: mixed escaping can
        // defeat quote matching, but a long chain of `-c` wrappers must still fail closed.
        if (nestingDepth(c) > MAX_DEPTH)
            return Verdict("nested-depth", "nests shell commands deeper than the inspectable limit of $MAX_DEPTH")
        if (SHELL_C.findAll(c).count() > MAX_DEPTH)
            return Verdict("nested-depth", "nests shell commands deeper than the inspectable limit of $MAX_DEPTH")
        screenShell(c, 0)?.let { return it }
        // dd writing onto a real block device (not a benign pseudo-device).
        DD_OF.find(c)?.let { m ->
            val target = m.groupValues[1].trim()
            if (target.startsWith("/dev/") && !BENIGN_DEV.matches(target))
                return Verdict("dd-block-device", "writes to the block device $target")
        }
        // rm -r / recursive on a protected root or its whole contents.
        if (RM_R.containsMatchIn(c)) {
            for (raw in RM_TARGETS.findAll(c)) {
                val t = raw.groupValues[1].trim().trimEnd('/').ifEmpty { "/" }
                // Only the protected roots themselves and their whole-content globs are the bottom line.
                // A concrete subpath such as /sdcard/Download/tmp is a legitimate deletion and must pass —
                // over-blocking it breaks normal cleanup. The engine's full policy still sees every call.
                if (t in PROTECTED || t == "/*" || t == "/sdcard/*" || t == "/data/*" || t == "/storage/emulated/0/*")
                    return Verdict("rm-protected-root", "recursively deletes the protected root $t")
            }
        }
        return null
    }

    private val DD_OF = Regex("\\bdd\\b[^\\n]*?\\bof=([^\\s;&|]+)")
    private val RM_R = Regex("(?<![\\w-])rm\\s+(?:-[\\w]*[rR][\\w]*|--recursive)(?![\\w-])", RegexOption.IGNORE_CASE)
    private val RM_TARGETS = Regex("[\\s](/[^\\s;&|]*)")
}
