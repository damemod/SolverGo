package io.github.jackwener.dsh.core.session

/**
 * A3：不可见 Unicode 控制字符的确定性剥离。
 *
 * 两处落点共用同一个码点表（见 [strip] 与 `js/packages/plugin-device/invisible-text.js`）：
 * 1. 入模前：设备能力工具把结果回灌给模型前（JS 侧 `toDshContent` / 引擎内置工具结果的
 *    `toolResultPart`）去掉零宽、双向覆盖、变体选择符，避免外部文本里夹带的控制码点进入模型上下文；
 * 2. 审批卡展示：参数、理由、摘要渲染前剥掉同一组码点，防止 U+202E 之类的双向覆盖把
 *    "收件人 / 路径 / URL"在人类审批人眼前重排（LANGUAGE / 外部安全建议 4.2）。
 *
 * 只删码点、不改换行/空白/正常文字：零宽连接符 U+200D 也在剥离范围内（emoji 序列里的
 * 连接符会被拆开，但审批卡与工具结果里保留一个可被利用的隐形连接符更不划算）。
 */
object InvisibleText {
    /** 单个码点是否属于不可见控制字符集。 */
    fun isInvisible(cp: Int): Boolean =
        cp == 0x200B || cp == 0x200C || cp == 0x200D || cp == 0x200E || cp == 0x200F ||
            cp in 0x202A..0x202E || cp == 0x2060 || cp == 0x2061 || cp == 0x2062 || cp == 0x2063 || cp == 0x2064 ||
            cp in 0x2066..0x2069 || cp == 0xFEFF || cp in 0xFE00..0xFE0F || cp in 0xE0000..0xE007F ||
            cp in 0xE0100..0xE01EF

    /** True when [s] contains any invisible control code point (i.e. [strip] would change it). */
    fun hasInvisible(s: String): Boolean = s.codePoints().anyMatch { isInvisible(it) }

    /** 删除所有不可见控制码点，其余字符原样保留。 */
    fun strip(s: String): String {
        // 按码点判断：补充平面字符（如 U+E0100）在 UTF-16 里是两个代理项，逐 Char 检查会漏掉。
        if (!s.codePoints().anyMatch { isInvisible(it) }) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (!isInvisible(cp)) sb.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return sb.toString()
    }
}
