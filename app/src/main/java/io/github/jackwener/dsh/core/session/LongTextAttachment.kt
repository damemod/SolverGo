package io.github.jackwener.dsh.core.session

import android.content.Context
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.extensions.PluginCommand
import java.io.File

/**
 * 长文本一次性文件化：输入框里超过 [MIN_CHARS] 字的正文不整段塞进 prompt，而是**先过
 * [InputRedactor] 脱敏**、再落成 `home/attachments` 下的一次性文件，只把一行预览与附件
 * 路径送进模型，由模型按路径读文件（复用既有附件管线，不改 SDK 契约）。
 *
 * 放在 SessionStore 的发送入口而非某个输入框：主界面、快捷面板、语音、排队消息与插话
 * 最终都汇聚到 prompt()/steer()，一处收敛，避免任何路径把整段原文送进模型。
 * 远程会话（hostId != null）不转换：文件在手机上，电脑侧 dsh 读不到。
 *
 * 纯函数部分（[split] / [shouldFile] / [redactedContent] / [preview]）无 Android 依赖，JVM 可测。
 */
object LongTextAttachment {
    const val MIN_CHARS = 2000
    const val PREVIEW_CHARS = 60
    private const val APP_PROMPT_PREFIX = "[DSH] "

    /**
     * 把正文与 composer 追加的附件路径行分开：用户已附的文件不进一次性文件，
     * 它们的引用行原样留在生成的短引用后面。
     */
    fun split(text: String, attachmentPrefix: String): Pair<String, String> {
        if (attachmentPrefix.isEmpty()) return text to ""
        val lines = text.split('\n')
        val first = lines.indexOfFirst { it.startsWith(attachmentPrefix) }
        if (first < 0) return text to ""
        return lines.take(first).joinToString("\n") to lines.drop(first).joinToString("\n")
    }

    fun shouldFile(body: String): Boolean =
        body.length >= MIN_CHARS && !body.startsWith(APP_PROMPT_PREFIX) && PluginCommand.nameOf(body) == null

    /** 与 prompt()/steer() 同一套发送前脱敏；形成文件前必过这一步。 */
    fun redactedContent(body: String): String = InputRedactor.redact(body)

    /** 预览取脱敏后正文的首个非空行，供会话标题与模型了解主题；不泄露凭据。 */
    fun preview(redacted: String): String =
        redacted.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty().take(PREVIEW_CHARS)

    fun reference(context: Context, path: String, preview: String, trailing: String = ""): String = buildString {
        if (preview.isNotEmpty()) append(preview).append('\n')
        append(context.getString(R.string.attached_file, path))
        if (trailing.isNotEmpty()) append('\n').append(trailing)
    }

    /** 生成一次性文件并返回送模型的短引用；短正文、内部提示或插件命令返回 null。 */
    fun create(context: Context, text: String): String? {
        val (body, trailing) = split(text, context.getString(R.string.attached_file, ""))
        if (!shouldFile(body)) return null
        val redacted = redactedContent(body)
        if (redacted.length < MIN_CHARS) return null
        val dir = File(context.filesDir, "home/attachments").apply { mkdirs() }
        val file = File.createTempFile("dsh-input-", ".txt", dir)
        file.writeText(redacted)
        return reference(context, file.path, preview(redacted), trailing)
    }
}
