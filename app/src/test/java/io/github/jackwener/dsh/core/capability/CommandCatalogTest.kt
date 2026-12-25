package io.github.jackwener.dsh.core.capability

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 结构化命令构造器：固定 argv、参数白名单、拒绝屏幕命令与 shell 元字符。 */
class CommandCatalogTest {
    @Test fun `settings put builds fixed argv`() {
        val argv = CommandCatalog.build("SETTINGS_PUT", buildJsonObject {
            put("namespace", "system"); put("key", "wifi_on"); put("value", "1")
        })
        assertEquals(listOf("settings", "put", "system", "wifi_on", "1"), argv)
    }

    @Test fun `screen commands are not in the catalog`() {
        assertThrows(InvalidArgsException::class.java) { CommandCatalog.build("INPUT_TAP", buildJsonObject { put("x", "1") }) }
        assertThrows(InvalidArgsException::class.java) { CommandCatalog.build("SCREENCAP", buildJsonObject {}) }
    }

    @Test fun `shell metacharacters and whitespace are rejected`() {
        assertThrows(InvalidArgsException::class.java) {
            CommandCatalog.build("SETTINGS_PUT", buildJsonObject {
                put("namespace", "system"); put("key", "wifi_on"); put("value", "1;input tap 1 2")
            })
        }
        assertThrows(InvalidArgsException::class.java) {
            CommandCatalog.build("AM_START", buildJsonObject { put("package", "com.app\nrm -rf /") })
        }
    }

    @Test fun `invalid namespace and package are rejected`() {
        assertThrows(InvalidArgsException::class.java) {
            CommandCatalog.build("SETTINGS_GET", buildJsonObject { put("namespace", "other"); put("key", "k") })
        }
        assertThrows(InvalidArgsException::class.java) {
            CommandCatalog.build("PM_ENABLE", buildJsonObject { put("package", "bad/package") })
        }
    }

    @Test fun `optional dumpsys and logcat parameters are whitelisted`() {
        assertEquals(listOf("dumpsys", "window"), CommandCatalog.build("DUMPSYS_WINDOW", buildJsonObject {}))
        assertEquals(listOf("logcat", "-d"), CommandCatalog.build("LOGCAT_D", buildJsonObject {}))
        assertEquals(listOf("dumpsys", "window", "-a"),
            CommandCatalog.build("DUMPSYS_WINDOW", buildJsonObject { put("arg", "-a") }))
        assertEquals(listOf("logcat", "-d", "-s", "ActivityManager:V"),
            CommandCatalog.build("LOGCAT_D", buildJsonObject { put("filter", "ActivityManager:V") }))
        assertThrows(InvalidArgsException::class.java) {
            CommandCatalog.build("DUMPSYS_WINDOW", buildJsonObject { put("arg", "--args=$(id)") })
        }
        assertThrows(InvalidArgsException::class.java) {
            CommandCatalog.build("LOGCAT_D", buildJsonObject { put("filter", "*:E") })
        }
        assertThrows("logcat option injection must be rejected", InvalidArgsException::class.java) {
            CommandCatalog.build("LOGCAT_D", buildJsonObject { put("filter", "-c") })
        }
    }

    @Test fun `settings get key and package start are validated`() {
        assertEquals(listOf("settings", "get", "system", "wifi_on"),
            CommandCatalog.build("SETTINGS_GET", buildJsonObject { put("namespace", "system"); put("key", "wifi_on") }))
        assertThrows(InvalidArgsException::class.java) {
            CommandCatalog.build("SETTINGS_GET", buildJsonObject { put("namespace", "system"); put("key", "wifi_on=1") })
        }
        assertThrows(InvalidArgsException::class.java) {
            CommandCatalog.build("AM_START", buildJsonObject { put("package", "..") })
        }
    }

    @Test fun `quoteArgv escapes single quotes for the ADB channel`() {
        assertEquals(listOf("dumpsys", "window"), CommandCatalog.build("DUMPSYS_WINDOW", buildJsonObject { put("filter", "mCurrentFocus|mFocusedApp") }))
        assertThrows(InvalidArgsException::class.java) { CommandCatalog.build("DUMPSYS_WINDOW", buildJsonObject { put("filter", "mCurrentFocus|$(id)") }) }
        assertThrows(InvalidArgsException::class.java) { CommandCatalog.build("DUMPSYS_WINDOW", buildJsonObject { put("args", "x") }) }
        assertEquals(listOf("dumpsys", "window", "windows"), CommandCatalog.build("DUMPSYS_WINDOW", buildJsonObject { put("arg", "windows"); put("filter", "focus") }))
        assertEquals("'settings' 'put' 'a'", CommandCatalog.quoteArgv(listOf("settings", "put", "a")))
        assertEquals("'it'\\''s'", CommandCatalog.quoteArgv(listOf("it's")))
    }

    @Test fun `expanded catalog covers common read and write operations`() {
        assertEquals(listOf("dumpsys", "battery"), CommandCatalog.build("DUMPSYS", buildJsonObject { put("service", "battery") }))
        assertEquals(listOf("dumpsys", "activity", "top"), CommandCatalog.build("DUMPSYS", buildJsonObject { put("service", "activity"); put("arg", "top") }))
        assertEquals(listOf("wm", "size"), CommandCatalog.build("WM_SIZE", buildJsonObject {}))
        assertEquals(listOf("pm", "grant", "com.example.app", "android.permission.CAMERA"),
            CommandCatalog.build("PM_GRANT", buildJsonObject { put("package", "com.example.app"); put("permission", "android.permission.CAMERA") }))
        assertEquals(listOf("am", "start", "-n", "com.example.app/.MainActivity"),
            CommandCatalog.build("AM_START_COMPONENT", buildJsonObject { put("component", "com.example.app/.MainActivity") }))
        assertTrue(CommandCatalog.Op.GETPROP.readOnly)
        assertTrue(CommandCatalog.Op.PM_CLEAR.dangerous)
        assertTrue(CommandCatalog.Op.SETTINGS_PUT.highImpact)
        assertThrows(InvalidArgsException::class.java) {
            CommandCatalog.build("PM_GRANT", buildJsonObject { put("package", "com.example.app"); put("permission", "bad permission") })
        }
    }
}
