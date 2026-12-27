package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QueuePersistenceTest {
    @Test fun `round-trips queued messages and keeps special text intact`() {
        val queue = listOf(QueuedMessage("a", "第一行\n第二行"), QueuedMessage("b", "  keep {json}  "))
        assertEquals(queue, QueuePersistence.decode(QueuePersistence.encode(queue)))
    }

    @Test fun `empty queue clears the stored value`() {
        assertNull(QueuePersistence.encode(emptyList()))
    }

    @Test fun `malformed and blank records are ignored instead of crashing`() {
        assertEquals(emptyList<QueuedMessage>(), QueuePersistence.decode("not json"))
        assertEquals(emptyList<QueuedMessage>(), QueuePersistence.decode("""[{"id":"","text":"x"},{"id":"a","text":"  "}]"""))
        assertEquals(
            listOf(QueuedMessage("ok", "hello")),
            QueuePersistence.decode("""[{"id":"ok","text":"hello"},{"id":3,"text":"bad"}]"""),
        )
    }

    @Test fun `queue length is capped at twenty messages`() {
        val queue = (1..25).map { QueuedMessage("id$it", "text$it") }
        val raw = QueuePersistence.encode(queue)
        assertEquals(queue.take(QueuePersistence.MAX_MESSAGES), QueuePersistence.decode(raw))
    }
}
