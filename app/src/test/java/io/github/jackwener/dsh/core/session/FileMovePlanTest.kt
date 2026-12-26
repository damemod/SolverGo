package io.github.jackwener.dsh.core.session

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F-19: a bulk file_move must show every row and execute only the checked subset. */
class FileMovePlanTest {
    private fun args(rows: Int, copy: Boolean = false) = buildJsonObject {
        put("items", JsonArray((0 until rows).map { i ->
            buildJsonObject {
                put("from", JsonPrimitive("/sdcard/in/$i.txt"))
                put("to", JsonPrimitive("/sdcard/out/$i.txt"))
            }
        }))
        if (copy) put("copy", JsonPrimitive(true))
    }

    @Test fun `narrowed args contain only checked rows in original order`() {
        val plan = FileMovePlan.parse(args(5, copy = true))!!
        val narrowed = plan.narrowed(setOf(3, 1))!!
        val items = narrowed["items"] as JsonArray
        assertEquals(2, items.size)
        assertEquals("/sdcard/in/1.txt", (items[0] as JsonObject)["from"]?.toString()?.trim('"'))
        assertEquals("/sdcard/in/3.txt", (items[1] as JsonObject)["from"]?.toString()?.trim('"'))
        assertEquals("true", narrowed["copy"]?.toString())
        assertEquals(plan.display(setOf(3, 1)).fields.count { it.key == ApprovalIntent.FieldKey.PATH }, 2)
        assertNull(plan.narrowed(emptySet()))
    }

    @Test fun `invalid or oversized plans never produce a checklist`() {
        assertNull(FileMovePlan.parse(buildJsonObject { put("items", JsonArray(emptyList())) }))
        assertNull(FileMovePlan.parse(args(FileMovePlan.MAX_ROWS + 1)))
        assertNull(FileMovePlan.parse(buildJsonObject {
            put("items", JsonArray(listOf(buildJsonObject { put("from", JsonPrimitive("/a")) })))
        }))
        assertNull(FileMovePlan.parseSelection("""{"selected":[]}""", 3))
        assertEquals(setOf(0, 2), FileMovePlan.parseSelection("""{"selected":[0,2,-1,99]}""", 3))
    }

    @Test fun `consent projection covers the whole plan instead of stopping at four rows`() {
        val raw = args(12).toString()
        val intent = ApprovalIntent.project("file_move", raw)
        assertTrue(intent.confidence)
        assertFalse("all rows must be visible so the digest covers what executes", intent.truncated)
        assertEquals(12, intent.fields.count { it.key == ApprovalIntent.FieldKey.PATH })
        assertEquals(12, intent.fields.count { it.key == ApprovalIntent.FieldKey.DESTINATION })
        assertNotNull(FileMovePlan.argsDigest(args(12)))
    }
}
