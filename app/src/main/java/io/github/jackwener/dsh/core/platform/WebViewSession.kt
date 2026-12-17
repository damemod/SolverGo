package io.github.jackwener.dsh.core.platform

import android.webkit.CookieManager
import android.webkit.WebStorage

/**
 * Credentials the in-app platform WebView (sign-in / 充值 / 用量 pages) leaves behind. Clearing
 * them on sign-out keeps a shared-device profile from staying logged in through stale cookies or
 * DOM storage after the account state itself was dropped.
 */
object WebViewSession {
    /**
     * Best-effort: a WebView may not be initialized on this device, so never let this mask or fail
     * the local sign-out it accompanies.
     */
    fun clear() = runCatching {
        CookieManager.getInstance().let { it.removeAllCookies(null); it.flush() }
        WebStorage.getInstance().deleteAllData()
    }
}
