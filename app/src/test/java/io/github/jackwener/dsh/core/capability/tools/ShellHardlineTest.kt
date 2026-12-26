package io.github.jackwener.dsh.core.capability.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P1′-SEC T1-3: the App-side minimum shell hardline floor. Every blocker category is exercised, plus
 * the benign commands that must pass so the floor does not break normal tool use.
 */
class ShellHardlineTest {
    private fun blocked(cmd: String) = ShellHardline.check(cmd)
    private fun allowed(cmd: String) = assertNull("should be allowed: $cmd", ShellHardline.check(cmd))

    @Test fun `power off and reboot are blocked`() {
        listOf("reboot", "reboot -p", "shutdown -h now", "poweroff", "svc power reboot", "setprop sys.powerctl reboot", "cmd power shutdown")
            .forEach { assertEquals(it, "power", blocked(it)?.rule) }
    }

    @Test fun `wipe and factory reset are blocked`() {
        listOf("wipe data", "recovery --wipe_data", "am broadcast -a android.intent.action.MASTER_CLEAR", "fm_boot -w")
            .forEach { assertTrue("expected wipe block: $it", blocked(it)?.rule == "wipe") }
    }

    @Test fun `disk and flash tools are blocked`() {
        listOf("mkfs.ext4 /dev/block/mmcblk0p1", "make_ext4fs /data", "flash_image boot boot.img", "sgdisk -Z /dev/block/sda", "blkdiscard /dev/block/mmcblk0")
            .forEach { assertEquals(it, "disk-tool", blocked(it)?.rule) }
    }

    @Test fun `disabling selinux is blocked`() {
        assertEquals("selinux-off", blocked("setenforce 0")?.rule)
        allowed("setenforce 1")
        allowed("getenforce")
    }

    @Test fun `dd onto a real block device is blocked but pseudo devices pass`() {
        assertEquals("dd-block-device", blocked("dd if=/sdcard/x of=/dev/block/mmcblk0 bs=4096")?.rule)
        allowed("dd if=/dev/zero of=/sdcard/f bs=1M count=1")
        allowed("echo hi > /dev/null")
    }

    @Test fun `recursive delete of protected roots is blocked`() {
        listOf("rm -rf /", "rm -rf /data", "rm -rf /sdcard/", "rm -r /system", "rm -rf /data/data", "rm -rf /storage/emulated/0", "rm -rf /*")
            .forEach { assertEquals(it, "rm-protected-root", blocked(it)?.rule) }
    }

    @Test fun `recursive delete of ordinary paths is allowed`() {
        allowed("rm -rf /sdcard/Download/tmp")
        allowed("rm /sdcard/a.txt")
        allowed("rm -rf /data/local/tmp/dsh-test-cache")
    }

    @Test fun `direct screen capture and input through a shell string are blocked`() {
        listOf(
            "screencap -p /sdcard/s.png", "screenrecord /sdcard/s.mp4", "uiautomator dump /sdcard/ui.xml",
            "input tap 100 200", "input -d 0 swipe 1 2 3 4 100", "input text hello", "input keyevent 4",
            "cd /tmp && toybox input tap 1 2", "monkey -p com.example 1",
            "sh -c \"input tap 1 2\"", "eval \"screencap -p /sdcard/s.png\"", "su -c 'input keyevent 4'",
            "echo \"input tap 1 2\" | sh", "echo \"screencap -p /sdcard/s.png\" | bash",
        ).forEach { assertEquals(it, "screen-shell", blocked(it)?.rule) }
    }

    @Test fun `nesting deeper than the hardline can inspect fails closed`() {
        var deep = "input tap 100 200"
        repeat(8) { deep = "sh -c \"${deep.replace("\"", "\\\"")}\"" }
        assertEquals("nested-depth", blocked(deep)?.rule)
    }

    @Test fun `screen-like text in arguments is not a shell command`() {
        allowed("echo \"input tap 1 2\" > /sdcard/note.txt")
        allowed("grep -r screencap /sdcard/Download")
    }

    @Test fun `ordinary commands and benign text are allowed`() {
        allowed("")
        allowed("   ")
        allowed("ls -la /sdcard")
        allowed("echo 'rm -rf /' > /sdcard/note.txt") // string literal, not an executed rm
        allowed("getprop ro.build.version.sdk")
        allowed("settings get system screen_brightness")
    }
}
