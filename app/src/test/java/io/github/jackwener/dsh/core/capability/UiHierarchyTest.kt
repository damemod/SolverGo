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
}
