package io.github.jackwener.dsh.core.session

/**
 * 发送前输入脱敏：把用户输入里**明显的凭据**换成占位符，再送进模型。
 *
 * 为什么只取凭据类规则，不直接用 `Diagnostics.Redactor`：那个对象是给诊断报告用的，
 * 它还会把 email 与 IP 也替换掉。正文里出现一个邮箱或一个 IP 是正常内容（"把这个发到
 * a@b.com"、"服务器是 10.0.0.5"），替换了会把用户的意图改坏。诊断产物与用户输入是
 * 两个场景，规则集必须分开。
 *
 * 覆盖的凭据形态（都是"贴进聊天框就泄露"的那一类）：
 *   - `sk-…`（OpenAI 及兼容厂商的 key）
 *   - `ghp_` / `gho_` / `ghu_` / `ghs_` / `ghr_` / `github_pat_`（GitHub token）
 *   - `Bearer …`（Authorization 头）
 *   - JWT（`eyJ…`.`…`.`…` 三段）
 *   - `-----BEGIN … PRIVATE KEY-----` 整块（多行）
 *   - `key=value` / `token: value` 这类具名凭据（名字必须整个匹配到凭据词，
 *     所以 `max_tokens=` 不会被误伤）
 *
 * 刻意不做的事：
 *   - 不改附件与图片（用户主动附带的内容是用户意图，不是"漏出去的凭据"）。
 *   - 不做模糊匹配或"看起来像密钥"的猜测：误伤正文的代价高于多留一条真凭据，
 *     而真正的凭据形态是确定可枚举的。
 *
 * 纯函数，无 Android 依赖，JVM 可测（见 `InputRedactorTest`）。
 */
object InputRedactor {

    /** 替换后的占位符。固定文本，便于用户在会话里看出"这里被脱敏了"。 */
    const val MASK = "<redacted>"

    /**
     * 具名凭据的字段名（整体匹配，不做子串包含）。
     *
     * 刻意不含 `authorization`：`Authorization: Bearer …` 已由 Bearer 规则处理，再放进来会让
     * 同一个头被换两次（`Bearer` 规则一次、具名规则一次），输出变成两个占位符。
     */
    private const val CRED_NAME =
        "(?:api[_-]?key|apikey|access[_-]?token|refresh[_-]?token|auth[_-]?token|token|secret|password|passwd|pwd|cookie)"

    private val rules: List<Pair<Regex, String>> = listOf(
        // 整块的私钥：从 BEGIN 到 END，跨行。必须放最前，否则内部的 base64 会被别的规则切碎。
        // 类型前缀用 *（不是 +）：PKCS#8 的 `-----BEGIN PRIVATE KEY-----` 没有类型词，最常见，必须命中。
        Regex(
            "-----BEGIN [A-Z ]*PRIVATE KEY-----.*?-----END [A-Z ]*PRIVATE KEY-----",
            setOf(RegexOption.DOT_MATCHES_ALL)
        ) to "<redacted private key>",
        // GitHub token：ghp_/gho_/ghu_/ghs_/ghr_ 与细粒度 pat。
        Regex("\\b(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{16,}") to MASK,
        Regex("\\bgithub_pat_[A-Za-z0-9_]{20,}") to MASK,
        // OpenAI 及兼容厂商的 key。
        Regex("\\bsk-[A-Za-z0-9_-]{8,}") to MASK,
        // JWT：三段 base64url，第一段以 eyJ 开头（{"alg":… 的 base64）。
        // 放在 Bearer 之前：Bearer 规则会把整段 token 换掉，JWT 再处理就变成两次占位符。
        Regex("\\beyJ[A-Za-z0-9_-]{6,}\\.[A-Za-z0-9_-]{6,}(?:\\.[A-Za-z0-9_-]*)?") to MASK,
        // Authorization: Bearer …
        Regex("(?i)\\b(bearer)\\s+[A-Za-z0-9._~+/=-]{6,}") to "$1 $MASK",
        // URL 里的 user:pass@。字符类排除 ? 与 #，匹配限定在 authority 内——
        // 否则 https://example.com?next=user:pass@evil.org 会跨过 '?' 吞掉原主机、改变目标。
        Regex("(?<=://)[^/\\s:@?#]+:[^/\\s@?#]+@") to "$MASK@",
        // 具名凭据：api_key=… / "token": "…" / password: …（名字整体匹配，max_tokens 不命中）。
        // 值分三种：双引号、单引号、无引号。引号分支完整吃到未转义的结束引号，允许空格/&/逗号/分号/转义字符，
        // 避免 password="hello world" 只遮前半、后缀泄露；替换时保留引号本身。无引号分支保留原有边界。
        Regex("(?i)(\\b$CRED_NAME)(?![A-Za-z])(\"?\\s*[=:]\\s*\")((?:[^\"\\\\]|\\\\.)*)\"") to "$1$2$MASK\"",
        Regex("""(?i)(\b$CRED_NAME)(?![A-Za-z])("?\s*[=:]\s*')((?:[^'\\]|\\.)*)'""") to "$1$2$MASK'",
        Regex("""(?i)(\b$CRED_NAME)(?![A-Za-z])("?\s*[=:]\s*"?)([^\s"&,;}'#]+)""") to "$1$2$MASK",
    )

    /**
     * 脱敏 [text]。返回**新字符串**，不改入参。
     *
     * 幂等：脱敏后的文本再脱敏一次结果不变（占位符本身不匹配任何规则）。
     */
    fun redact(text: String): String = rules.fold(text) { acc, (re, with) -> re.replace(acc, with) }
}
