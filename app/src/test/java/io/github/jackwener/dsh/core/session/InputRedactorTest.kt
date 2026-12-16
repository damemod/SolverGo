package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 发送前输入脱敏的规则验证。每条用例对应一种凭据形态或一种不该被误伤的正文。
 */
class InputRedactorTest {

    @Test fun `sk key is masked`() {
        assertEquals("key <redacted>", InputRedactor.redact("key sk-proj-abcdefgh12345678"))
    }

    @Test fun `github token is masked`() {
        assertEquals("<redacted>", InputRedactor.redact("ghp_abcdefghij1234567890XYZ"))
        assertNotEquals("github_pat_11ABCDEFG0123456789_abcdefghijklmnop",
            InputRedactor.redact("github_pat_11ABCDEFG0123456789_abcdefghijklmnop"))
    }

    @Test fun `bearer and jwt are each masked once`() {
        // A Bearer + JWT in one string: the JWT rule runs first, then Bearer consumes the placeholder.
        // The result must show exactly one placeholder, not two.
        val out = InputRedactor.redact("Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig")
        assertTrue("must contain placeholder: $out", out.contains("<redacted>"))
        assertEquals(1, out.count { it == '<' })
    }

    @Test fun `named credential pairs are masked`() {
        assertEquals("api_key=<redacted>", InputRedactor.redact("api_key=sk-live-1234567890abc"))
        assertEquals("\"token\": \"<redacted>\"", InputRedactor.redact("\"token\": \"abcdef123456\""))
        assertEquals("password=<redacted>", InputRedactor.redact("password=hunter2"))
    }

    @Test fun `max_tokens is not masked`() {
        // The credential-name rule matches whole words only: max_tokens ends in "tokens", not "token".
        val original = "max_tokens=4096 and the answer"
        assertEquals(original, InputRedactor.redact(original))
    }

    @Test fun `email and IP are not masked`() {
        // Those belong to the diagnostics redactor, not the input redactor: they are normal content
        // in a user prompt (\"send it to a@b.com\", \"server is 10.0.0.5\").
        assertEquals("send it to a@b.com", InputRedactor.redact("send it to a@b.com"))
        assertEquals("server is 10.0.0.5", InputRedactor.redact("server is 10.0.0.5"))
    }

    @Test fun `multiline private key block is replaced as a unit`() {
        val pem = "here it is:\n-----BEGIN RSA PRIVATE KEY-----\nMIIEowIBAAKCAQEA1234567890abcdef\n-----END RSA PRIVATE KEY-----\ndone"
        val out = InputRedactor.redact(pem)
        assertTrue("header preserved: $out", out.startsWith("here it is:"))
        assertTrue("body gone: $out", !out.contains("MIIEowIBAAKCAQEA"))
        assertTrue("trailer preserved: $out", out.endsWith("done"))
    }

    @Test fun `redaction is idempotent`() {
        val text = "key sk-proj-abcdefgh12345678 and token ghp_abcdefghij1234567890XYZ"
        val once = InputRedactor.redact(text)
        val twice = InputRedactor.redact(once)
        assertEquals(once, twice)
    }

    @Test fun `PKCS8 private key block without type prefix is masked`() {
        // CodeRabbit PR#12: `[A-Z ]+PRIVATE KEY` required a type word, so the most common
        // `-----BEGIN PRIVATE KEY-----` (PKCS#8) slipped through. RSA/EC still covered.
        val pem = "-----BEGIN PRIVATE KEY-----\nMIIEvQIBADANBgkq\n-----END PRIVATE KEY-----"
        val out = InputRedactor.redact(pem)
        assertTrue("body gone: $out", !out.contains("MIIEvQIBADANBgkq"))
        assertTrue("block masked: $out", out.contains("<redacted private key>"))
    }

    @Test fun `URL credential matching stays inside the authority`() {
        // CodeRabbit PR#12: the value class did not exclude '?', so a query like
        // `?next=user:pass@host` ate the original host and changed the target.
        val url = "https://example.com?next=user:pass@example.org"
        assertEquals(url, InputRedactor.redact(url)) // untouched: '?' is not an authority boundary
        // A genuine userinfo credential is still masked.
        assertEquals("https://<redacted>@example.org/path", InputRedactor.redact("https://user:pass@example.org/path"))
    }

    @Test fun `quoted named credential is fully masked`() {
        // CodeRabbit PR#12: `[^\s"&,;}]+` stopped at the first space, leaking the rest of a
        // quoted password; a value starting with '&' was not matched at all.
        assertEquals("password=\"<redacted>\"", InputRedactor.redact("password=\"hello world\""))
        assertEquals("token='<redacted>'", InputRedactor.redact("token='a&b,c;d'"))
        assertEquals("secret=\"<redacted>\"", InputRedactor.redact("secret=\"&leading-amp\""))
        // Unquoted values keep their original delimiters and still stop at '&'.
        assertEquals("password=<redacted>&next=1", InputRedactor.redact("password=hunter2&next=1"))
    }

    @Test fun `nested credential field does not leak the outer secret`() {
        // Three independent branch rules ran in sequence. The double-quote rule first consumed a
        // quote inside the outer single-quoted value, breaking the password's closing quote; the
        // single-quote rule then could not match the whole value and `alpha` leaked into the engine
        // request. Old output: password='alpha token="<redacted>"gamma". A single match-first
        // alternation selects the outer credential and leaves the rest intact.
        val out = InputRedactor.redact("password='alpha token=\"hunter2' note=\"gamma\"")
        assertEquals("password='<redacted>' note=\"gamma\"", out)
        assertTrue("outer secret leaked: $out", !out.contains("alpha"))
        assertTrue("inner secret leaked: $out", !out.contains("hunter2"))
    }
}
