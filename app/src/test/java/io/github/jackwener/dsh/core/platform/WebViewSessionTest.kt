package io.github.jackwener.dsh.core.platform

import android.webkit.CookieManager
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Sign-out must not leave platform WebView cookies behind for the next profile. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WebViewSessionTest {
    private val url = "https://platform.deepseek.com/"

    @Test fun clearRemovesCookies() {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setCookie(url, "session=abc; Path=/")
        assertFalse("cookie was set", cm.getCookie(url).isNullOrEmpty())

        WebViewSession.clear()

        assertFalse("session cookie must be gone after sign-out", cm.getCookie(url).orEmpty().contains("session=abc"))
    }
}
