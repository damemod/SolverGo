package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionMarkdownTest {
    private fun tool(name: String, state: ToolState) = Block.Tool(
        key = "k$name", callId = "c$name", name = name, arguments = "{\"secret\":\"arg-value\"}", args = null,
        state = state, result = "secret result body", error = null, meta = null, startTime = 0L, endTime = 1L,
    )

    @Test fun `renders visible turns and tool states without thinking or raw tool data`() {
        val turn = Turn(
            key = "t1", number = 1,
            user = UserMsg(seq = 1L, time = 0L, text = "帮我看看", images = 1, files = 0),
            blocks = listOf(
                Block.Reasoning("r1", "hidden thought"),
                tool("file_read", ToolState.Done),
                Block.Tool("kbad", "cbad", "bash", "{}", null, ToolState.Rejected, null, null, null, 0L, 1L),
                Block.Text("x1", "已读取", interrupted = false),
            ),
            startTime = 0L, endTime = 10L, status = TurnStatus.Failed,
            error = TurnError("llm", "boom", null, null), usage = Usage(),
        )
        val md = SessionMarkdown.render("My Chat", Conversation(turns = listOf(turn)))
        assertTrue(md.contains("# My Chat"))
        assertTrue(md.contains("## User"))
        assertTrue(md.contains("帮我看看"))
        assertTrue(md.contains("_Attachments: 1 image(s), 0 file(s)_"))
        assertTrue(md.contains("- Tool `file_read` · done"))
        assertTrue(md.contains("- Tool `bash` · rejected"))
        assertTrue(md.contains("已读取"))
        assertTrue(md.contains("> Error: boom"))
        assertFalse(md.contains("hidden thought"))
        assertFalse(md.contains("arg-value"))
        assertFalse(md.contains("secret result body"))
    }

    @Test fun `file name removes path characters and keeps a fallback`() {
        assertTrue(SessionMarkdown.fileName("a/b\\c:d*e?").endsWith(".md"))
        assertFalse(SessionMarkdown.fileName("a/b\\c:d*e?").contains("/"))
        assertTrue(SessionMarkdown.fileName("   ").endsWith(".md"))
        assertTrue(SessionMarkdown.fileName("   ").startsWith("session"))
    }
}
