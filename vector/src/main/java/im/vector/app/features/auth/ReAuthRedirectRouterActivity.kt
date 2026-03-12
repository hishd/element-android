/*
 * Copyright 2026 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.auth

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity

class ReAuthRedirectRouterActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(ReAuthActivity.redirectIntent(this, intent.data))
        finish()
    }

    companion object {
        const val VECTOR_REAUTH_REDIRECT_URL = "element://reauth"
    }
}

