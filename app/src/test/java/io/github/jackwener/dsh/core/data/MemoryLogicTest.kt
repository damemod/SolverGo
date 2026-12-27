package io.github.jackwener.dsh.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure, deterministic guards for on-device macros and memory recall. */
class MemoryLogicTest {
    @Test fun `macro renders exact slots and refuses missing or unknown keys`() {
        val m = TaskMacro("m1", "整理", "把 {{path1}} 整理到 {{path2}}", listOf("path1", "path2"))
        assertEquals("把 /sdcard/a 整理到 /sdcard/b", m.render(mapOf("path1" to "/sdcard/a", "path2" to "/sdcard/b")))
        assertNull(m.render(mapOf("path1" to "/sdcard/a")))
        assertNull(m.render(mapOf("path1" to "/a", "path2" to "/b", "extra" to "c")))
    }

    @Test fun `draft extracts paths and urls into named slots`() {
        val m = MemoryLogic.draftMacro("常规备份", "把 /sdcard/DCIM 备份到 https://example.com/u", 42L)
        assertEquals(listOf("url1", "path1"), m?.slots)
        assertEquals("把 {{path1}} 备份到 {{url1}}", m?.promptTemplate)
        assertNull(MemoryLogic.draftMacro("无槽位", "你好", 42L))
        val macro = MemoryLogic.draftMacro("整理", "把 /sdcard/project 整理好", 42L)!!
        assertEquals("path1", macro.slots.single())
        assertEquals("把 /sdcard/a 整理好", macro.render(mapOf("path1" to "/sdcard/a")))
        assertNull(m!!.render(mapOf("path1" to "/sdcard/a")))
        assertEquals(1, macro.recordOutcome(false).failureCount)
        assertEquals(1, macro.recordOutcome(false).recordOutcome(true).successCount)
    }

    @Test fun `memory append-first dedupes exact repeats and refuses credentials`() {
        var entries = emptyList<MemoryEntry>()
        val first = MemoryEntry("语言", "中文", MemoryKind.Preference, 1L)
        entries = MemoryLogic.upsert(entries, first)
        entries = MemoryLogic.upsert(entries, first)
        assertEquals(1, entries.size)
        entries = MemoryLogic.upsert(entries, MemoryEntry("语言", "English", MemoryKind.Preference, 2L))
        assertEquals(1, entries.size)
        assertEquals("中文", entries[0].value)
        assertEquals(MemoryLogic.Disposition.Defer(first),
            MemoryLogic.dispose(entries, MemoryEntry("语言", "English", MemoryKind.Preference, 2L)))
        assertEquals(MemoryLogic.Disposition.Accept,
            MemoryLogic.dispose(entries, MemoryEntry("时区", "Asia/Shanghai", MemoryKind.Fact, 3L)))
        assertEquals(entries, MemoryLogic.upsert(entries, MemoryEntry("api_key", "sk-abcdefgh12345678", MemoryKind.Fact, 3L)))
        assertNull(MemoryLogic.sanitize("token=ghp_abcdefghijklmnop"))
    }

    @Test fun `recall ranks by relevance and stays bounded`() {
        val entries = listOf(
            MemoryEntry("工作目录", "/sdcard/project", MemoryKind.Path, 1L),
            MemoryEntry("语言", "中文", MemoryKind.Preference, 2L),
            MemoryEntry("别名", "老王", MemoryKind.Alias, 3L),
        )
        val hits = MemoryLogic.recall(entries, "把 project 目录整理一下")
        assertEquals("工作目录", hits.first().key)
        assertEquals("工作目录", MemoryLogic.recall(entries, "现在处理 /sdcard/project").first().key)
        assertTrue(hits.size <= MemoryLogic.MAX_RECALL)
        assertTrue(MemoryLogic.injectFor(entries, "").isEmpty())
    }

    @Test fun `progressive disclosure keeps pinned first inside budget`() {
        val now = 1_800_000_000_000L
        val entries = listOf(
            MemoryEntry("工作目录", "/sdcard/project", MemoryKind.Path, now - 3_600_000L, hits = 1),
            MemoryEntry("语言", "中文", MemoryKind.Preference, now - 200L, pinned = true),
            MemoryEntry("上次失败", "file_move 被拒绝", MemoryKind.Episode, now - 86_400_000L,
                source = "confirmed", outcome = "failed", sourceTurn = 7),
        )
        val injected = MemoryLogic.injectFor(entries, "整理目录", maxChars = 60, now = now)
        assertTrue(injected.startsWith("- [P] 语言"))
        assertTrue(injected.lines().size <= 3)
        assertTrue(injected.contains("… (+1)"))
    }

    @Test fun `episodes carry provenance and expired memories auto-hide`() {
        val now = 1_800_000_000_000L
        val episode = MemoryLogic.episode("上次拒绝", "file_move 被拒绝", 7, false, now)!!
        assertEquals("上次拒绝", episode.key)
        assertEquals(MemoryKind.Episode, episode.kind)
        assertEquals("failed", episode.outcome)
        assertEquals(7, episode.sourceTurn)
        assertNull(MemoryLogic.episode("密钥", "token=ghp_abcdefghijklmnop", 7, false, now))
        val temporary = MemoryEntry("明天考试", "复习第 3 章", MemoryKind.Fact, now, validUntil = now + 1000L)
        val entries = listOf(temporary, MemoryEntry("工作目录", "/sdcard/project", MemoryKind.Path, now))
        assertEquals("工作目录", MemoryLogic.recall(entries, "考试", now = now + 2000L).first().key)
        assertTrue(MemoryLogic.injectFor(entries, "考试", now = now + 2000L).contains("工作目录"))
    }

    @Test fun `sanitize shares AppNotes privacy gate and conflicts are surfaced`() {
        assertNull(MemoryLogic.sanitize("邮箱 test@example.com"))
        assertNull(MemoryLogic.sanitize("电话 13800138000"))
        val existing = MemoryEntry("语言", "中文", MemoryKind.Preference, 1L)
        val conflict = MemoryEntry("语言", "English", MemoryKind.Preference, 2L)
        assertEquals(listOf(existing), MemoryLogic.conflicts(listOf(existing), conflict))
        assertEquals(MemoryLogic.Disposition.Defer(existing), MemoryLogic.dispose(listOf(existing), conflict))
        assertFalse(MemoryLogic.conflicts(listOf(existing), existing).isNotEmpty())
    }

    @Test fun `snapshot is prefixed bounded and frozen to the entries given`() {
        val entries = listOf(MemoryEntry("语言", "中文", MemoryKind.Preference, 1L, pinned = true))
        val snapshot = MemoryLogic.snapshot(entries, "你好", maxChars = 600, now = 1000L)
        assertTrue(snapshot.startsWith(io.github.jackwener.dsh.core.session.AppContextBlocks.MEMORY_PREFIX))
        assertTrue(snapshot.contains("- [P] 语言: 中文"))
        assertTrue(MemoryLogic.snapshot(emptyList(), "你好", now = 1000L).isEmpty())
    }

    @Test fun `confirmed conflict replacement keeps pin history and expiry is explicit`() {
        val old = MemoryEntry("语言", "中文", MemoryKind.Preference, 1L, pinned = true, hits = 4, source = "user")
        val candidate = MemoryEntry("语言", "English", MemoryKind.Preference, 2L, source = "user")
        val replaced = MemoryLogic.replace(listOf(old), candidate)
        assertEquals(1, replaced.size)
        assertEquals("English", replaced.single().value)
        assertTrue(replaced.single().pinned)
        assertEquals(4, replaced.single().hits)
        assertEquals("user", replaced.single().source)
        val entry = MemoryEntry("临时", "只是今天", MemoryKind.Fact, 1L, validUntil = 100L)
        assertFalse(MemoryLogic.isExpired(entry, 99L))
        assertTrue(MemoryLogic.isExpired(entry, 100L))
        assertTrue(MemoryLogic.isExpired(entry, 101L))
    }

    @Test fun `cjk bigram tokenizer and auto mode inject the whole store`() {
        assertEquals(setOf("整理", "理相", "相册"), MemoryLogic.tokenize("整理相册"))
        val entries = listOf(
            MemoryEntry("偏好", "喜欢整理相册", MemoryKind.Preference, 1L),
            MemoryEntry("工作目录", "/sdcard/project", MemoryKind.Path, 2L),
        )
        assertEquals("偏好", MemoryLogic.recall(entries, "相册").first().key)
        assertEquals(entries.toSet(), MemoryLogic.selectForInjection(entries, "你好", now = 1000L).toSet())
        val snapshot = MemoryLogic.snapshot(entries, "你好", now = 1000L)
        assertTrue(snapshot.contains("- [U] 偏好: 喜欢整理相册"))
        assertTrue(snapshot.contains("- [U] 工作目录: /sdcard/project"))
        assertFalse(snapshot.contains("… (+"))
    }

    @Test fun `denial episode records the reject reason as a preference signal`() {
        val e = MemoryLogic.denialEpisode("sms_send", "Messages", "too_risky", 100L)!!
        assertTrue(e.value.contains("risk was too high"))
        assertTrue(e.key.startsWith("deny:sms_send:"))
        assertEquals("denied", e.outcome)
        assertFalse(MemoryLogic.denialEpisode("sms_send", "Messages", null, 100L)!!.value.contains("because"))
    }
}
