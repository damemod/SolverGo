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
    private val SCREEN_COMMAND = Regex(
        "(?m)(?:^|[;&|()\\n])\\s*(?:[A-Za-z_][A-Za-z0-9_]*=\\S*\\s+)*(?:(?:busybox|toybox|toolbox)\\s+)?" +
            "(?:(?:screencap|screenrecord|uiautomator|monkey)(?![\\w-])" +
            "|input\\s+(?:-[A-Za-z]+\\s+(?:\\d+\\s+)?)*(?:tap|swipe|text|keyevent|keycombination|motionevent|draganddrop|roll|touchscreen)\\b)",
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
        if (SCREEN_COMMAND.containsMatchIn(c)) return Verdict("screen-shell",
            "reads or controls the screen through a free-form shell command, bypassing the screen privacy and untrusted-result guards; use screen_* or adb_op UI_DUMP/SCREENCAP/INPUT_* instead")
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
