/*
 * Copyright 2021-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.auth

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import androidx.browser.customtabs.CustomTabsCallback
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsServiceConnection
import androidx.browser.customtabs.CustomTabsSession
import com.airbnb.mvrx.Mavericks
import com.airbnb.mvrx.viewModel
import com.airbnb.mvrx.withState
import dagger.hilt.android.AndroidEntryPoint
import im.vector.app.core.extensions.addFragment
import im.vector.app.core.platform.SimpleFragmentActivity
import im.vector.app.core.utils.openUrlInChromeCustomTab
import im.vector.lib.core.utils.compat.getParcelableExtraCompat
import im.vector.lib.strings.CommonStrings
import kotlinx.parcelize.Parcelize
import org.matrix.android.sdk.api.auth.data.LoginFlowTypes
import org.matrix.android.sdk.api.auth.registration.RegistrationFlowResponse
import org.matrix.android.sdk.api.auth.registration.nextUncompletedStage
import org.matrix.android.sdk.api.util.appendParamToUrl
import timber.log.Timber
import androidx.core.net.toUri

@AndroidEntryPoint
class ReAuthActivity : SimpleFragmentActivity() {

    @Parcelize
    data class Args(
            val flowType: String?,
            val title: String?,
            val session: String?,
            val lastErrorCode: String?,
            val resultKeyStoreAlias: String,
            val uiaStage: String? = null,
            /** Non-null for m.oauth / org.matrix.cross_signing_reset UIA stages. */
            val oauthUrl: String? = null
    ) : Parcelable

    // For sso
    private var customTabsServiceConnection: CustomTabsServiceConnection? = null
    private var customTabsClient: CustomTabsClient? = null
    private var customTabsSession: CustomTabsSession? = null

    private val sharedViewModel: ReAuthViewModel by viewModel()

    // override fun getTitleRes() = CommonStrings.re_authentication_activity_title

    override fun initUiAndData() {
        super.initUiAndData()

        if (isReAuthRedirect(intent.data)) {
            Timber.d("## UIA redirect callback received on activity creation")
            finishWithSsoSuccess()
            return
        }

        val title = intent.extras?.getString(EXTRA_REASON_TITLE) ?: getString(CommonStrings.re_authentication_activity_title)
        supportActionBar?.setTitle(title) ?: run { setTitle(title) }

//        val authArgs = intent.getParcelableExtra<Args>(Mavericks.KEY_ARG)

        // For cross-signing reset, verification must happen in web first.
        if (isFirstCreation() && currentArgs()?.uiaStage == CROSS_SIGNING_RESET_STAGE) {
            val resetUrl = currentArgs()?.oauthUrl ?: run {
                setResult(RESULT_CANCELED)
                finish()
                return
            }
            startActivity(ReAuthResetWebActivity.newIntent(this, resetUrl))
        }

        if (isFirstCreation()) {
            addFragment(
                    views.container,
                    PromptFragment::class.java
            )
        }

        sharedViewModel.observeViewEvents {
            when (it) {
                is ReAuthEvents.OpenSsoURl -> {
                    openInCustomTab(it.url)
                }
                ReAuthEvents.Dismiss -> {
                    setResult(RESULT_CANCELED)
                    finish()
                }
                is ReAuthEvents.PasswordFinishSuccess -> {
                    setResult(RESULT_OK, Intent().apply {
                        putExtra(RESULT_FLOW_TYPE, LoginFlowTypes.PASSWORD)
                        putExtra(RESULT_VALUE, it.passwordSafeForIntent)
                    })
                    finish()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)

        if (isReAuthRedirect(intent.data)) {
            Timber.d("## UIA redirect callback received via onNewIntent")
            finishWithSsoSuccess()
        }
    }

    override fun onResume() {
        super.onResume()
        // It's the only way we have to know if sso fallback flow was successful
        withState(sharedViewModel) {
            if (it.ssoFallbackPageWasShown) {
                Timber.d("## UIA ssoFallbackPageWasShown tentative success")
                finishWithSsoSuccess()
            }
        }
    }

    override fun onStart() {
        super.onStart()

        withState(sharedViewModel) { state ->
            if (state.ssoFallbackPageWasShown) {
                sharedViewModel.handle(ReAuthActions.FallBackPageClosed)
                return@withState
            }
        }

        val packageName = CustomTabsClient.getPackageName(this, null)

        // packageName can be null if there are 0 or several CustomTabs compatible browsers installed on the device
        if (packageName != null) {
            customTabsServiceConnection = object : CustomTabsServiceConnection() {
                override fun onCustomTabsServiceConnected(name: ComponentName, client: CustomTabsClient) {
                    Timber.d("## CustomTab onCustomTabsServiceConnected($name)")
                    customTabsClient = client
                            .also { it.warmup(0L) }
                    customTabsSession = customTabsClient?.newSession(object : CustomTabsCallback() {
//                        override fun onPostMessage(message: String, extras: Bundle?) {
//                            Timber.v("## CustomTab onPostMessage($message)")
//                        }
//
//                        override fun onMessageChannelReady(extras: Bundle?) {
//                            Timber.v("## CustomTab onMessageChannelReady()")
//                        }

                        override fun onNavigationEvent(navigationEvent: Int, extras: Bundle?) {
                            Timber.v("## CustomTab onNavigationEvent($navigationEvent), $extras")
                            super.onNavigationEvent(navigationEvent, extras)
                        }

                        override fun onRelationshipValidationResult(relation: Int, requestedOrigin: Uri, result: Boolean, extras: Bundle?) {
                            Timber.v("## CustomTab onRelationshipValidationResult($relation), $requestedOrigin")
                            super.onRelationshipValidationResult(relation, requestedOrigin, result, extras)
                        }
                    })
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    Timber.d("## CustomTab onServiceDisconnected($name)")
                }
            }.also {
                CustomTabsClient.bindCustomTabsService(
                        this,
                        // Despite the API, packageName cannot be null
                        packageName,
                        it
                )
            }
        }
    }

    override fun onStop() {
        super.onStop()
        customTabsServiceConnection?.let { this.unbindService(it) }
        customTabsServiceConnection = null
        customTabsSession = null
    }

    private fun openInCustomTab(ssoUrl: String) {
        val resolvedUrl = currentArgs()
                ?.uiaStage
                ?.takeIf { it in CALLBACK_REDIRECTABLE_UIA_STAGES }
                ?.let {
                    val uri = ssoUrl.toUri()
                    if (uri.getQueryParameter(UIA_REDIRECT_URL_PARAM) != null) {
                        ssoUrl
                    } else {
                        buildString {
                            append(ssoUrl)
                            appendParamToUrl(UIA_REDIRECT_URL_PARAM, ReAuthRedirectRouterActivity.VECTOR_REAUTH_REDIRECT_URL)
                        }
                    }
                }
                ?: ssoUrl

        openUrlInChromeCustomTab(this, customTabsSession, resolvedUrl)
        val channelOpened = customTabsSession?.requestPostMessageChannel("https://element.io".toUri())
        Timber.d("## CustomTab channelOpened: $channelOpened")
    }

    private fun currentArgs(): Args? {
        return intent.getParcelableExtraCompat(Mavericks.KEY_ARG)
    }

    private fun isReAuthRedirect(uri: Uri?): Boolean {
        if (uri == null) return false
        val expectedUri = ReAuthRedirectRouterActivity.VECTOR_REAUTH_REDIRECT_URL.toUri()
        return uri.scheme == expectedUri.scheme && uri.host == expectedUri.host
    }

    private fun finishWithSsoSuccess() {
        setResult(RESULT_OK, Intent().apply {
            putExtra(RESULT_FLOW_TYPE, LoginFlowTypes.SSO)
        })
        finish()
    }

    companion object {
        private const val CROSS_SIGNING_RESET_STAGE = "org.matrix.cross_signing_reset"
        private const val UIA_REDIRECT_URL_PARAM = "redirectUrl"
        private val CALLBACK_REDIRECTABLE_UIA_STAGES = setOf("m.oauth", "org.matrix.cross_signing_reset")

        const val EXTRA_REASON_TITLE = "EXTRA_REASON_TITLE"
        const val RESULT_FLOW_TYPE = "RESULT_FLOW_TYPE"
        const val RESULT_VALUE = "RESULT_VALUE"
        const val DEFAULT_RESULT_KEYSTORE_ALIAS = "ReAuthActivity"

        fun newIntent(
                context: Context,
                fromError: RegistrationFlowResponse,
                lastErrorCode: String?,
                reasonTitle: String?,
                resultKeyStoreAlias: String = DEFAULT_RESULT_KEYSTORE_ALIAS
        ): Intent {
            val nextStage = fromError.nextUncompletedStage()
            val authType = when (nextStage) {
                LoginFlowTypes.PASSWORD -> LoginFlowTypes.PASSWORD
                LoginFlowTypes.SSO -> LoginFlowTypes.SSO
                "m.oauth", "org.matrix.cross_signing_reset" -> LoginFlowTypes.SSO
                else -> null
            }
            // For OAuth / cross-signing-reset the server provides a direct browser URL in params.
            val oauthUrl: String? = when (nextStage) {
                "m.oauth" ->
                    (fromError.params?.get("m.oauth") as? Map<*, *>)?.get("url") as? String
                        ?: (fromError.params?.get("org.matrix.cross_signing_reset") as? Map<*, *>)?.get("url") as? String
                "org.matrix.cross_signing_reset" ->
                    (fromError.params?.get("org.matrix.cross_signing_reset") as? Map<*, *>)?.get("url") as? String
                        ?: (fromError.params?.get("m.oauth") as? Map<*, *>)?.get("url") as? String
                else -> null
            }
            return Intent(context, ReAuthActivity::class.java).apply {
                putExtra(Mavericks.KEY_ARG, Args(authType, reasonTitle, fromError.session, lastErrorCode, resultKeyStoreAlias, nextStage, oauthUrl))
            }
        }

        fun redirectIntent(context: Context, data: Uri?): Intent {
            return Intent(context, ReAuthActivity::class.java).apply {
                setData(data)
            }
        }
    }
}
