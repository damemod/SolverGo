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

    @Test fun `structured screen ops build fixed argv and stay screen-scoped`() {
        assertEquals(listOf("input", "tap", "120", "340"),
            CommandCatalog.build("INPUT_TAP", buildJsonObject { put("x", "120"); put("y", "340") }))
        assertEquals(listOf("input", "swipe", "1", "2", "3", "4"),
            CommandCatalog.build("INPUT_SWIPE", buildJsonObject {
                put("x1", "1"); put("y1", "2"); put("x2", "3"); put("y2", "4")
            }))
        assertEquals(listOf("input", "swipe", "1", "2", "3", "4", "700"),
            CommandCatalog.build("INPUT_SWIPE", buildJsonObject {
                put("x1", "1"); put("y1", "2"); put("x2", "3"); put("y2", "4"); put("duration", "700")
            }))
        assertEquals(listOf("input", "text", "a%sb"),
            CommandCatalog.build("INPUT_TEXT", buildJsonObject { put("text", "a b") }))
        assertEquals(listOf("input", "keyevent", "KEYCODE_BACK"),
            CommandCatalog.build("INPUT_KEY", buildJsonObject { put("key", "KEYCODE_BACK") }))
        assertEquals(listOf("screencap", "-p"), CommandCatalog.build("SCREENCAP", buildJsonObject {}))
        assertTrue(CommandCatalog.Op.UI_DUMP.screen && CommandCatalog.Op.UI_DUMP.readOnly)
        assertTrue(CommandCatalog.Op.SCREENCAP.screen && CommandCatalog.Op.SCREENCAP.readOnly)
        assertTrue(CommandCatalog.Op.INPUT_TAP.screen && CommandCatalog.Op.INPUT_TAP.once)
        assertTrue(CommandCatalog.Op.INPUT_SWIPE.once)
        assertThrows(InvalidArgsException::class.java) {
            CommandCatalog.build("INPUT_TAP", buildJsonObject { put("x", "1"); put("y", "-2") })
        }
        assertThrows(InvalidArgsException::class.java) {
            CommandCatalog.build("INPUT_KEY", buildJsonObject { put("key", "KEYCODE_BACK;rm -rf /") })
        }
        assertThrows(InvalidArgsException::class.java) {
            CommandCatalog.build("INPUT_TAP", buildJsonObject { put("x", "1"); put("y", "2"); put("display", "8") })
        }
        assertEquals(listOf("getprop"), CommandCatalog.build("GETPROP", buildJsonObject {}))
        assertEquals(listOf("pm", "list", "packages", "-3"),
            CommandCatalog.build("PM_LIST", buildJsonObject { put("what", "packages"); put("arg", "-3") }))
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
        assertEquals(listOf("dumpsys", "window", "windows"),
            CommandCatalog.build("DUMPSYS_WINDOW", buildJsonObject { put("arg", "windows") }))
        assertThrows("read-only dumpsys must not accept option flags", InvalidArgsException::class.java) {
            CommandCatalog.build("DUMPSYS", buildJsonObject { put("service", "batterystats"); put("arg", "--reset") })
        }
        assertThrows("read-only dumpsys must not accept option flags", InvalidArgsException::class.java) {
            CommandCatalog.build("DUMPSYS_WINDOW", buildJsonObject { put("arg", "-a") })
        }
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

    @Test fun `adb_op accepts nested canonical args and a flat fallback`() {
        val nested = kotlinx.serialization.json.JsonObject(mapOf(
            "op" to kotlinx.serialization.json.JsonPrimitive("GETPROP"),
            "args" to buildJsonObject { put("name", "ro.build.version.release") },
        ))
        assertEquals("ro.build.version.release", CommandCatalog.callArgs(nested)?.get("name")?.let { (it as kotlinx.serialization.json.JsonPrimitive).content })
        assertTrue(CommandCatalog.isNestedArgs(nested))

        val flat = kotlinx.serialization.json.JsonObject(mapOf(
            "op" to kotlinx.serialization.json.JsonPrimitive("GETPROP"),
            "name" to kotlinx.serialization.json.JsonPrimitive("ro.build.version.release"),
        ))
        assertEquals("ro.build.version.release", CommandCatalog.callArgs(flat)?.get("name")?.let { (it as kotlinx.serialization.json.JsonPrimitive).content })
        assertTrue(!CommandCatalog.isNestedArgs(flat))

        val both = kotlinx.serialization.json.JsonObject(mapOf(
            "op" to kotlinx.serialization.json.JsonPrimitive("GETPROP"),
            "args" to buildJsonObject { put("name", "a") },
            "name" to kotlinx.serialization.json.JsonPrimitive("b"),
        ))
        assertEquals(null, CommandCatalog.callArgs(both))
    }
}
