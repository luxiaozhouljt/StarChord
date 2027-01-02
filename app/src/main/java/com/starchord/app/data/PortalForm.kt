package com.starchord.app.data

import com.starchord.app.core.portal.CloudPortalConfig

internal enum class RegistrationState { LOADING, UNAVAILABLE, CLOSED, OPEN }

internal fun CloudPortalConfig.registrationState(loading: Boolean, fresh: Boolean) = when {
    loading -> RegistrationState.LOADING
    !fresh || !hasLibraryEndpoint -> RegistrationState.UNAVAILABLE
    !registrationEnabled -> RegistrationState.CLOSED
    else -> RegistrationState.OPEN
}

/** No credentials are kept. Completing a request after the form changed is a no-op. */
internal class FormProbe {
    private var active: Any? = null

    fun start(): Any = Any().also { active = it }
    fun discard() { active = null }
    fun accept(token: Any): Boolean {
        if (active !== token) return false
        discard()
        return true
    }
}
