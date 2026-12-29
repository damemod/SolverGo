package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.capability.Card
import io.github.jackwener.dsh.core.capability.CardAction
import io.github.jackwener.dsh.feature.conversation.cards.CardTime
import io.github.jackwener.dsh.feature.conversation.cards.filterListItems
import io.github.jackwener.dsh.feature.conversation.cards.showListSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Relative time, undo countdown and list search for result cards. */
class CardPolishTest {
    @Test fun `relative time buckets never hide a unit behind a rounded boundary`() {
        assertEquals(CardTime.Bucket.JustNow, CardTime.bucket(59_999))
        assertEquals(CardTime.Bucket.Minutes, CardTime.bucket(60_000))
        assertEquals(1L, CardTime.unitCount(119_999))
        assertEquals(CardTime.Bucket.Hours, CardTime.bucket(3_600_000))
        assertEquals(1L, CardTime.unitCount(7_199_999))
        assertEquals(CardTime.Bucket.Days, CardTime.bucket(86_400_000))
        assertEquals(2L, CardTime.unitCount(2 * 86_400_000L))
    }

    @Test fun `countdown uses ascii minutes and seconds and clamps at zero`() {
        assertEquals("10:00", CardTime.countdown(600_000))
        assertEquals("09:42", CardTime.countdown(582_000))
        assertEquals("00:01", CardTime.countdown(1_999))
        assertEquals("00:00", CardTime.countdown(-5))
    }

    @Test fun `list search only appears for long lists and matches both lines`() {
        assertFalse(showListSearch(8))
        assertTrue(showListSearch(9))
        val items = listOf(
            Card.Item("北京", "朝阳区", CardAction.Copy("a")),
            Card.Item("上海", "南京西路"),
            Card.Item("广州", "BEIJING road"),
        )
        assertEquals(1, filterListItems(items, "北京").size)
        assertEquals(1, filterListItems(items, "beijing").size)
        assertEquals(1, filterListItems(items, "road").size)
        assertEquals(1, filterListItems(items, " 南京 ").size)
        assertEquals(items, filterListItems(items, "   "))
    }
}
