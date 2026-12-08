package com.kauth.domain.service

import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.port.FailureBurst
import com.kauth.domain.port.MfaCounts
import java.time.Duration

enum class AttentionSeverity { RED, AMBER }

/** Something in a workspace an admin should look at, as the Overview's "Needs attention" card lists it. */
sealed interface AttentionItem {
    val severity: AttentionSeverity

    /** [bad] of the last [total] deliveries to an enabled endpoint were not delivered. */
    data class WebhookFailing(
        val endpointId: Int,
        val url: String,
        val bad: Int,
        val total: Int,
        val description: String = "",
    ) : AttentionItem {
        override val severity = AttentionSeverity.RED
    }

    /** Sign-up is open and does not ask anyone to verify their address. */
    data object EmailUnverified : AttentionItem {
        override val severity = AttentionSeverity.AMBER
    }

    /** [count] enabled admins have no second factor; the policy is not `required`. */
    data class AdminsWithoutSecondFactor(
        val count: Int,
    ) : AttentionItem {
        override val severity = AttentionSeverity.AMBER
    }

    /** [count] enabled users have no second factor under the `required` policy. */
    data class UsersNeedSecondFactor(
        val count: Int,
    ) : AttentionItem {
        override val severity = AttentionSeverity.AMBER
    }

    /** The worst run of failed sign-ins for one user or IP in the last day. */
    data class FailedSignInBurst(
        val burst: FailureBurst,
    ) : AttentionItem {
        override val severity = AttentionSeverity.AMBER
    }
}

/**
 * What [WorkspaceAttention.evaluate] decides from. [recentDeliveries] holds each endpoint's deliveries newest
 * first, keyed by endpoint id; [mfa] is the MFA overview's counts for the workspace.
 */
data class AttentionInput(
    val webhooks: List<WebhookEndpoint>,
    val recentDeliveries: Map<Int, List<WebhookDelivery>>,
    val registrationEnabled: Boolean,
    val emailVerificationRequired: Boolean,
    val mfaPolicy: String,
    val mfa: MfaCounts,
    val failureBurst: FailureBurst?,
)

/** The Overview's attention rules: pure, and ordered red before amber. */
object WorkspaceAttention {
    const val RECENT_DELIVERIES = 6
    const val FAILING_DELIVERIES = 3
    const val BURST_MIN_FAILURES = 10
    val BURST_WINDOW: Duration = Duration.ofMinutes(5)
    val BURST_LOOKBACK: Duration = Duration.ofHours(24)

    fun evaluate(input: AttentionInput): List<AttentionItem> =
        buildList {
            addAll(failingWebhooks(input))
            if (input.registrationEnabled && !input.emailVerificationRequired) add(AttentionItem.EmailUnverified)
            secondFactor(input.mfaPolicy, input.mfa)?.let(::add)
            val burst = input.failureBurst
            if (burst != null && burst.count >= BURST_MIN_FAILURES) add(AttentionItem.FailedSignInBurst(burst))
        }.sortedBy { it.severity }

    private fun failingWebhooks(input: AttentionInput): List<AttentionItem.WebhookFailing> =
        input.webhooks.mapNotNull { endpoint ->
            val id = endpoint.id ?: return@mapNotNull null
            val recent = input.recentDeliveries[id].orEmpty().take(RECENT_DELIVERIES)
            val bad = recent.count { it.notDelivered() }
            if (endpoint.enabled && bad >= FAILING_DELIVERIES) {
                AttentionItem.WebhookFailing(id, endpoint.url, bad, recent.size, endpoint.description)
            } else {
                null
            }
        }

    private fun secondFactor(
        policy: String,
        mfa: MfaCounts,
    ): AttentionItem? =
        if (policy == REQUIRED) {
            mfa.affected(REQUIRED).takeIf { it > 0 }?.let { AttentionItem.UsersNeedSecondFactor(it) }
        } else {
            mfa.affected(REQUIRED_ADMINS).takeIf { it > 0 }?.let { AttentionItem.AdminsWithoutSecondFactor(it) }
        }

    // A fresh PENDING delivery has not been tried yet, so it is neither delivered nor failed.
    private fun WebhookDelivery.notDelivered(): Boolean =
        status == WebhookDeliveryStatus.FAILED || (status == WebhookDeliveryStatus.PENDING && attempts > 0)

    private const val REQUIRED = "required"
    private const val REQUIRED_ADMINS = "required_admins"
}
