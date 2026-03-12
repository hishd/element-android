/*
 * Copyright 2022-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.auth

import im.vector.app.core.di.ActiveSessionHolder
import org.matrix.android.sdk.api.Matrix
import org.matrix.android.sdk.api.auth.UIABaseAuth
import org.matrix.android.sdk.api.auth.UserPasswordAuth
import org.matrix.android.sdk.api.session.uia.exceptions.UiaCancelledException
import org.matrix.android.sdk.api.util.fromBase64
import timber.log.Timber
import javax.inject.Inject
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class PendingAuthHandler @Inject constructor(
        private val matrix: Matrix,
        private val activeSessionHolder: ActiveSessionHolder,
) {
    var uiaContinuation: Continuation<UIABaseAuth>? = null
    var pendingAuth: UIABaseAuth? = null

    fun ssoAuthDone() {
        val continuation = uiaContinuation
        val auth = pendingAuth
        // Clear immediately so a racing reAuthCancelled cannot touch the same continuation.
        uiaContinuation = null
        pendingAuth = null
        auth?.let {
            Timber.d("ssoAuthDone, resuming action")
            try {
                continuation?.resume(it)
            } catch (e: IllegalStateException) {
                Timber.w(e, "ssoAuthDone: continuation was already resumed, ignoring")
            }
        } ?: run {
            Timber.d("ssoAuthDone, cannot resume: no pendingAuth")
            try {
                continuation?.resumeWithException(IllegalArgumentException())
            } catch (e: IllegalStateException) {
                Timber.w(e, "ssoAuthDone: continuation was already resumed (no pendingAuth), ignoring")
            }
        }
    }

    fun passwordAuthDone(password: String) {
        Timber.d("passwordAuthDone")
        val continuation = uiaContinuation
        val auth = pendingAuth
        // Clear immediately so a racing reAuthCancelled cannot touch the same continuation.
        uiaContinuation = null
        pendingAuth = null
        val decryptedPass = matrix.secureStorageService()
                .loadSecureSecret<String>(
                        inputStream = password.fromBase64().inputStream(),
                        keyAlias = ReAuthActivity.DEFAULT_RESULT_KEYSTORE_ALIAS
                )
        try {
            continuation?.resume(
                    UserPasswordAuth(
                            session = auth?.session,
                            password = decryptedPass,
                            user = activeSessionHolder.getActiveSession().myUserId
                    )
            )
        } catch (e: IllegalStateException) {
            Timber.w(e, "passwordAuthDone: continuation was already resumed, ignoring")
        }
    }

    fun reAuthCancelled() {
        Timber.d("reAuthCancelled")
        val continuation = uiaContinuation
        uiaContinuation = null
        pendingAuth = null
        try {
            continuation?.resumeWithException(UiaCancelledException())
        } catch (e: IllegalStateException) {
            Timber.w(e, "reAuthCancelled: continuation was already resumed, ignoring")
        }
    }
}
