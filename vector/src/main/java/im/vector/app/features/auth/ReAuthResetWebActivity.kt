/*
 * Copyright 2026 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.auth

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import timber.log.Timber
import androidx.core.net.toUri

class ReAuthResetWebActivity : AppCompatActivity() {

    private var callbackDispatched = false
    private var resetHost: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val resetUrl = intent.getStringExtra(EXTRA_RESET_URL)
        if (resetUrl.isNullOrBlank()) {
            finish()
            return
        }

        resetHost = resetUrl.toUri().host

        val webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            addJavascriptInterface(LocationBridge(), JS_BRIDGE_NAME)
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, newProgress: Int) {
                    super.onProgressChanged(view, newProgress)
                    handleUrl(view.url)
                }
            }
            webViewClient = object : WebViewClient() {
                @Deprecated("Deprecated in Java")
                override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                    return handleUrl(url)
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    return handleUrl(request.url.toString())
                }

                override fun onPageFinished(view: WebView, url: String) {
                    super.onPageFinished(view, url)
                    installHistoryObserver(view)
                    handleUrl(url)
                }
            }
        }

        setContentView(webView)
        webView.loadUrl(resetUrl)
    }

    private fun handleUrl(url: String?): Boolean {
        if (callbackDispatched) return true

        val uri = runCatching { url?.toUri() }.getOrNull() ?: return false
        if (isReAuthRedirect(uri) || isResetSuccessUrl(uri)) {
            dispatchCallback()
            return true
        }
        return false
    }

    private fun installHistoryObserver(webView: WebView) {
        // Some auth pages use pushState/replaceState, which does not always trigger WebView navigation callbacks.
        webView.evaluateJavascript(
                """
                (function() {
                  if (window.__mxResetObserverInstalled) return;
                  window.__mxResetObserverInstalled = true;
                  function notify() {
                    try { $JS_BRIDGE_NAME.onLocationChanged(String(window.location.href)); } catch (e) {}
                  }
                  var pushState = history.pushState;
                  history.pushState = function() { pushState.apply(history, arguments); notify(); };
                  var replaceState = history.replaceState;
                  history.replaceState = function() { replaceState.apply(history, arguments); notify(); };
                  window.addEventListener('popstate', notify);
                  window.addEventListener('hashchange', notify);
                  notify();
                })();
                """.trimIndent(),
                null
        )
    }

    private fun isResetSuccessUrl(uri: Uri): Boolean {
        if (uri.host == null || uri.path.isNullOrBlank()) return false
        if (resetHost != null && uri.host != resetHost) return false
        return uri.path?.trimEnd('/') == RESET_SUCCESS_PATH
    }

    private fun isReAuthRedirect(uri: Uri): Boolean {
        val expectedUri = ReAuthRedirectRouterActivity.VECTOR_REAUTH_REDIRECT_URL.toUri()
        return uri.scheme == expectedUri.scheme && uri.host == expectedUri.host
    }

    private fun dispatchCallback() {
        if (callbackDispatched) return
        callbackDispatched = true
        Timber.d("## UIA reset web success detected, dispatching callback")
        startActivity(
                Intent(
                        Intent.ACTION_VIEW,
                        ReAuthRedirectRouterActivity.VECTOR_REAUTH_REDIRECT_URL.toUri()
                )
        )
        finish()
    }

    inner class LocationBridge {
        @JavascriptInterface
        fun onLocationChanged(url: String?) {
            if (url.isNullOrBlank()) return
            runOnUiThread {
                handleUrl(url)
            }
        }
    }

    companion object {
        private const val EXTRA_RESET_URL = "EXTRA_RESET_URL"
        private const val RESET_SUCCESS_PATH = "/account/reset-cross-signing/success"
        private const val JS_BRIDGE_NAME = "MxResetBridge"

        fun newIntent(context: Context, resetUrl: String): Intent {
            return Intent(context, ReAuthResetWebActivity::class.java).apply {
                putExtra(EXTRA_RESET_URL, resetUrl)
            }
        }
    }
}



