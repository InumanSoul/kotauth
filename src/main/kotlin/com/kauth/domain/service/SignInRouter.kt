package com.kauth.domain.service

import com.kauth.domain.model.Tenant

/** Where an identifier-first sign-in goes after its first step. */
sealed interface SignInRoute {
    /** The workspace's own second step: password, email link or code. */
    data object WorkspaceMethods : SignInRoute
}

/**
 * Picks the second step for what was typed at the first. The place to route by email domain to an
 * organization's identity provider (ADR-31). A route may depend on the identifier's form, never on
 * whether an account exists, or the first step would answer that question.
 */
fun interface SignInRouter {
    fun routeFor(
        tenant: Tenant,
        identifier: String,
    ): SignInRoute

    companion object {
        /** Every identifier gets the workspace's own methods. */
        val Default = SignInRouter { _, _ -> SignInRoute.WorkspaceMethods }
    }
}
