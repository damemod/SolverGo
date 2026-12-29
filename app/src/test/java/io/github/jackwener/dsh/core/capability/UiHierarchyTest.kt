package io.github.jackwener.dsh.core.capability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `uiautomator dump` 结构后端：与无障碍同模型，密码字不进入元素。 */
class UiHierarchyTest {
    private val xml = """
        <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
        <hierarchy rotation="0">
          <node index="0" text="" resource-id="" class="android.widget.FrameLayout" package="com.pipepipe.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,0][1080,2400]">
            <node index="0" text="热门视频" resource-id="com.pipepipe.app:id/title" class="android.widget.TextView" package="com.pipepipe.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[100,300][500,380]" />
            <node index="1" text="secret" resource-id="" class="android.widget.EditText" package="com.pipepipe.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="true" scrollable="false" long-clickable="false" password="true" selected="false" bounds="[100,500][900,620]" />
            <node index="2" text="" resource-id="" class="android.widget.Button" package="com.pipepipe.app" content-desc="打开抽屉" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,0][120,120]" />
          </node>
        </hierarchy>
    """.trimIndent()

    @Test fun `parses text, description and coordinates from uiautomator xml`() {
        val r = UiHierarchy.parse(xml)!!
        assertEquals("com.pipepipe.app", r.packageName)
        assertEquals(3, r.elements.size)
        assertEquals("热门视频", r.elements[0].text)
        assertEquals("title", r.elements[0].resId)
        assertEquals(300, r.elements[0].x)
        assertEquals(340, r.elements[0].y)
        assertTrue("click" in r.elements[0].flags)
        assertEquals("打开抽屉", r.elements[2].desc)
        assertEquals(60, r.elements[2].x)
    }

    @Test fun `password fields are blanked but still marked`() {
        val field = UiHierarchy.parse(xml)!!.elements[1]
        assertNull(field.text)
        assertNull(field.desc)
        assertTrue(field.password)
        assertTrue(field.editable)
        assertTrue("focused" in field.flags)
    }

    @Test fun `truncated or unrelated xml is rejected rather than half-read`() {
        assertNull(UiHierarchy.parse("""<hierarchy><node text="x" bounds="[0,0][1,1]""""))
        assertNull(UiHierarchy.parse("ERROR: could not get idle state."))
        assertNull(UiHierarchy.parse("""<hierarchy rotation="0"><node text="x" package="p" bounds="[0,0][0,0]"/></hierarchy>"""))
    }

    private fun node(
        text: String,
        pkg: String,
        bounds: String = "[0,0][100,100]",
        cls: String = "android.widget.TextView",
        password: Boolean = false,
        clickable: Boolean = false,
        desc: String = "",
    ) = """
        <node index="0" text="$text" resource-id="" class="$cls" package="$pkg" content-desc="$desc"
          checkable="false" checked="false" clickable="$clickable" enabled="true" focusable="false" focused="false"
          scrollable="false" long-clickable="false" password="$password" selected="false" bounds="$bounds" />
    """.trimIndent()

    private val windowsXml = """
        <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
        <displays>
          <display id="0" name="Built-in">
            <window index="0" title="Main" bounds="[0,0][1080,2400]" active="true" focused="true" accessibility-focused="false" id="1" layer="1" type="APPLICATION">
              <hierarchy rotation="0">
                ${node("主屏标题", "com.main.app")}
              </hierarchy>
            </window>
            <window index="1" title="StatusBar" bounds="[0,0][1080,80]" active="false" focused="false" accessibility-focused="false" id="2" layer="2" type="SYSTEM">
              <hierarchy rotation="0">
                ${node("12:00", "com.android.systemui")}
              </hierarchy>
            </window>
          </display>
          <display id="7" name="DSH Agent Display">
            <window index="0" title="Behind" bounds="[0,0][1080,2280]" active="false" focused="false" accessibility-focused="false" id="3" layer="1" type="APPLICATION">
              <hierarchy rotation="0">
                ${node("后窗按钮", "com.behind.app", "[10,20][30,40]", clickable = true)}
              </hierarchy>
            </window>
            <window index="1" title="Foreground" bounds="[0,0][1080,2280]" active="true" focused="true" accessibility-focused="false" id="4" layer="2" type="APPLICATION">
              <hierarchy rotation="0">
                ${node("前窗文本", "com.agent.app", "[50,60][70,80]")}
                ${node("secret", "com.agent.app", cls = "android.widget.EditText", password = true)}
                ${node("", "com.agent.app", desc = "返回")}
              </hierarchy>
            </window>
            <window index="2" title="System" bounds="[0,0][1080,80]" active="false" focused="false" accessibility-focused="false" id="5" layer="3" type="SYSTEM">
              <hierarchy rotation="0">
                ${node("7:00", "com.android.systemui")}
              </hierarchy>
            </window>
          </display>
        </displays>
    """.trimIndent()

    @Test fun `display-filtered windows dump reads only the requested background display`() {
        val r = UiHierarchy.parseDisplays(windowsXml, 7)!!
        // Active application window labels the screen and comes before the window behind it.
        assertEquals("com.agent.app", r.packageName)
        assertEquals("前窗文本", r.elements[0].text)
        assertEquals(60, r.elements[0].x)
        assertEquals(70, r.elements[0].y)
        assertNull(r.elements[1].text)
        assertTrue(r.elements[1].password)
        assertEquals("返回", r.elements[2].desc)
        assertTrue("主屏标题" !in r.elements.mapNotNull { it.text })
        assertTrue(r.elements.any { it.text == "后窗按钮" }) // still present after the foreground window
        val system = r.elements.first { it.text == "7:00" }
        assertTrue(system.system)
        assertTrue(r.elements.none { it.text == "12:00" })
    }

    @Test fun `main display keeps its own windows and system bars`() {
        val r = UiHierarchy.parseDisplays(windowsXml, 0)!!
        assertEquals("com.main.app", r.packageName)
        assertEquals(listOf("主屏标题", "12:00"), r.elements.mapNotNull { it.text })
        assertTrue(r.elements[1].system)
    }

    @Test fun `missing display or malformed window xml refuses instead of reading another display`() {
        assertNull(UiHierarchy.parseDisplays(windowsXml, 8))
        assertNull(UiHierarchy.parseDisplays(windowsXml.replace("</displays>", ""), 7))
        assertNull(UiHierarchy.parseDisplays(xml, 0))
        assertNull(UiHierarchy.parseDisplays("ERROR: no windows", 7))
    }

    @Test fun `sed-style single display fragment parses only when the id matches`() {
        val start = windowsXml.indexOf("""<display id="7"""")
        val end = windowsXml.indexOf("</display>", start) + "</display>".length
        val fragment = windowsXml.substring(start, end)
        val r = UiHierarchy.parseDisplays(fragment, 7)!!
        assertEquals("com.agent.app", r.packageName)
        assertTrue(r.elements.any { it.text == "前窗文本" })
        assertNull(UiHierarchy.parseDisplays(fragment, 0))
    }

    /** Mirrors `sed -n /<display id="7"/,/<\/display>/p` on an Android line-structured dump. */
    private fun sedDisplaySlice(xml: String, displayId: Int): String {
        val start = Regex("""<display id="$displayId"""")
        val end = Regex("""</display>""")
        var active = false
        val out = StringBuilder()
        for (line in xml.lineSequence()) {
            if (start.containsMatchIn(line)) active = true
            if (active) out.append(line).append('\n')
            if (active && end.containsMatchIn(line)) active = false
        }
        return out.toString()
    }

    private fun guardRejects(slice: String, displayId: Int): Boolean {
        val returned = Regex("""<display\b[^>]*\bid="(\d+)"""").findAll(slice)
            .mapNotNull { it.groupValues[1].toIntOrNull() }.toSet()
        return slice.contains("<displays") || returned.any { it != displayId }
    }

    @Test fun `window dump avoids compressed xml so the line-address display filter works`() {
        val argv = ShellUiReader.windowDumpArgv()
        assertTrue("uiautomator --windows must emit line-structured XML", "--windows" in argv)
        assertTrue("--compressed minifies all displays onto one line and breaks sed", "--compressed" !in argv)
        val start = ShellUiReader.displayStartScript(7)
        assertTrue("""<display id="7"""" in start)
        assertTrue(start.endsWith("="))
        assertTrue("</display>" in ShellUiReader.displayCloseScript().replace("\\/", "/"))

        // The line-structured dump accepted by windowDumpArgv filters down to display 7 only.
        val slice = sedDisplaySlice(windowsXml, 7)
        assertTrue("display 7 slice must not be rejected", !guardRejects(slice, 7))
        val parsed = UiHierarchy.parseDisplays(slice, 7)!!
        assertEquals("com.agent.app", parsed.packageName)
        assertEquals(60, parsed.elements.first { it.text == "前窗文本" }.x)
        assertEquals(70, parsed.elements.first { it.text == "前窗文本" }.y)
        assertTrue(parsed.elements.none { it.text == "主屏标题" })

        // Regression: the old `--compressed` single-line dump made sed print every display, and the
        // fail-closed guard returned "the device-side display filter returned multiple displays".
        val minified = windowsXml.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("<?xml") }.joinToString("")
        assertTrue(guardRejects(sedDisplaySlice(minified, 7), 7))
    }
}
