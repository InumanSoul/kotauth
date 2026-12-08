package com.kauth.domain.service

import com.kauth.domain.model.TenantId
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookDeliveryStatus
import com.kauth.domain.model.WebhookDeliveryStatus.DELIVERED
import com.kauth.domain.model.WebhookDeliveryStatus.FAILED
import com.kauth.domain.model.WebhookDeliveryStatus.PENDING
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.port.FailureBurst
import com.kauth.domain.port.MfaCounts
import com.kauth.domain.service.AttentionItem.AdminsWithoutSecondFactor
import com.kauth.domain.service.AttentionItem.EmailUnverified
import com.kauth.domain.service.AttentionItem.FailedSignInBurst
import com.kauth.domain.service.AttentionItem.UsersNeedSecondFactor
import com.kauth.domain.service.AttentionItem.WebhookFailing
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class WorkspaceAttentionTest {
    private val ws = TenantId(1)
    private val at = Instant.parse("2026-12-07T12:00:00Z")

    @Test
    fun `nothing needs attention in a quiet workspace`() {
        assertEquals(emptyList(), WorkspaceAttention.evaluate(quiet()))
    }

    @Test
    fun `a webhook with 3 of its last 6 deliveries failed is failing`() {
        val hook = endpoint(7)
        val input =
            quiet().copy(
                webhooks = listOf(hook),
                recentDeliveries = mapOf(7 to deliveries(7, FAILED, FAILED, FAILED, DELIVERED, DELIVERED, DELIVERED)),
            )

        assertEquals(listOf(WebhookFailing(7, hook.url, bad = 3, total = 6)), WorkspaceAttention.evaluate(input))
    }

    @Test
    fun `a failing webhook carries its description`() {
        val hook = endpoint(7).copy(description = "Billing sync")
        val input =
            quiet().copy(
                webhooks = listOf(hook),
                recentDeliveries = mapOf(7 to deliveries(7, FAILED, FAILED, FAILED)),
            )

        assertEquals(
            listOf(WebhookFailing(7, hook.url, bad = 3, total = 3, description = "Billing sync")),
            WorkspaceAttention.evaluate(input),
        )
    }

    @Test
    fun `a webhook with 2 of its last 6 deliveries failed is not failing`() {
        val input =
            quiet().copy(
                webhooks = listOf(endpoint(7)),
                recentDeliveries =
                    mapOf(
                        7 to deliveries(7, FAILED, FAILED, DELIVERED, DELIVERED, DELIVERED, DELIVERED),
                    ),
            )

        assertEquals(emptyList(), WorkspaceAttention.evaluate(input))
    }

    @Test
    fun `only the last 6 deliveries count`() {
        val older = deliveries(7, FAILED, FAILED, FAILED)
        val input =
            quiet().copy(
                webhooks = listOf(endpoint(7)),
                recentDeliveries =
                    mapOf(
                        7 to deliveries(7, FAILED, FAILED, DELIVERED, DELIVERED, DELIVERED, DELIVERED) + older,
                    ),
            )

        assertEquals(emptyList(), WorkspaceAttention.evaluate(input))
    }

    @Test
    fun `a pending delivery that was attempted is not delivered`() {
        val tried = delivery(7, PENDING, attempts = 1)
        val hook = endpoint(7)
        val input =
            quiet().copy(
                webhooks = listOf(hook),
                recentDeliveries = mapOf(7 to listOf(tried) + deliveries(7, FAILED, FAILED, DELIVERED)),
            )

        assertEquals(listOf(WebhookFailing(7, hook.url, bad = 3, total = 4)), WorkspaceAttention.evaluate(input))
    }

    @Test
    fun `a pending delivery not yet attempted is not failed but counts among the last 6`() {
        val fresh = delivery(7, PENDING, attempts = 0)
        val input =
            quiet().copy(
                webhooks = listOf(endpoint(7)),
                recentDeliveries =
                    mapOf(
                        7 to listOf(fresh) + deliveries(7, FAILED, FAILED, DELIVERED, DELIVERED, DELIVERED, FAILED),
                    ),
            )

        assertEquals(emptyList(), WorkspaceAttention.evaluate(input), "the seventh, failed, falls out of the last 6")
    }

    @Test
    fun `a disabled webhook never fires`() {
        val input =
            quiet().copy(
                webhooks = listOf(endpoint(7, enabled = false)),
                recentDeliveries = mapOf(7 to deliveries(7, FAILED, FAILED, FAILED, FAILED, FAILED, FAILED)),
            )

        assertEquals(emptyList(), WorkspaceAttention.evaluate(input))
    }

    @Test
    fun `each failing webhook is its own item`() {
        val a = endpoint(7)
        val b = endpoint(8)
        val input =
            quiet().copy(
                webhooks = listOf(a, b),
                recentDeliveries =
                    mapOf(
                        7 to deliveries(7, FAILED, FAILED, FAILED),
                        8 to deliveries(8, FAILED, FAILED, FAILED, FAILED),
                    ),
            )

        assertEquals(
            listOf(WebhookFailing(7, a.url, 3, 3), WebhookFailing(8, b.url, 4, 4)),
            WorkspaceAttention.evaluate(input),
        )
    }

    @Test
    fun `open sign-up without email verification needs attention`() {
        assertEquals(listOf(EmailUnverified), WorkspaceAttention.evaluate(quiet().copy(registrationEnabled = true)))
    }

    @Test
    fun `closed sign-up or required verification does not`() {
        val closed = quiet().copy(registrationEnabled = false, emailVerificationRequired = false)
        val verified = quiet().copy(registrationEnabled = true, emailVerificationRequired = true)

        assertEquals(emptyList(), WorkspaceAttention.evaluate(closed))
        assertEquals(emptyList(), WorkspaceAttention.evaluate(verified))
    }

    @Test
    fun `under the required policy users without a second factor need attention`() {
        val mfa = counts(required = 4, requiredAdmins = 2)

        assertEquals(
            listOf(UsersNeedSecondFactor(4)),
            WorkspaceAttention.evaluate(quiet().copy(mfaPolicy = "required", mfa = mfa)),
        )
        assertEquals(
            emptyList(),
            WorkspaceAttention.evaluate(
                quiet().copy(mfaPolicy = "required", mfa = counts(required = 0, requiredAdmins = 2)),
            ),
        )
    }

    @Test
    fun `under any other policy admins without a second factor need attention`() {
        val mfa = counts(required = 4, requiredAdmins = 1)

        listOf("optional", "required_admins").forEach { policy ->
            assertEquals(
                listOf(AdminsWithoutSecondFactor(1)),
                WorkspaceAttention.evaluate(quiet().copy(mfaPolicy = policy, mfa = mfa)),
                policy,
            )
            assertEquals(
                emptyList(),
                WorkspaceAttention.evaluate(
                    quiet().copy(mfaPolicy = policy, mfa = counts(required = 4, requiredAdmins = 0)),
                ),
                policy,
            )
        }
    }

    @Test
    fun `a burst of 10 failed sign-ins needs attention and 9 does not`() {
        val ten = FailureBurst("alice", isIp = false, count = 10, endedAt = at)

        assertEquals(listOf(FailedSignInBurst(ten)), WorkspaceAttention.evaluate(quiet().copy(failureBurst = ten)))
        assertEquals(emptyList(), WorkspaceAttention.evaluate(quiet().copy(failureBurst = ten.copy(count = 9))))
    }

    @Test
    fun `items are ordered red before amber`() {
        val hook = endpoint(7)
        val burst = FailureBurst("10.0.0.1", isIp = true, count = 12, endedAt = at)
        val input =
            AttentionInput(
                webhooks = listOf(hook),
                recentDeliveries = mapOf(7 to deliveries(7, FAILED, FAILED, FAILED)),
                registrationEnabled = true,
                emailVerificationRequired = false,
                mfaPolicy = "required_admins",
                mfa = counts(required = 5, requiredAdmins = 2),
                failureBurst = burst,
            )

        val items = WorkspaceAttention.evaluate(input)

        assertEquals(
            listOf(
                WebhookFailing(7, hook.url, 3, 3),
                EmailUnverified,
                AdminsWithoutSecondFactor(2),
                FailedSignInBurst(burst),
            ),
            items,
        )
        assertEquals(items.sortedBy { it.severity }, items)
    }

    private fun quiet() =
        AttentionInput(
            webhooks = emptyList(),
            recentDeliveries = emptyMap(),
            registrationEnabled = false,
            emailVerificationRequired = false,
            mfaPolicy = "optional",
            mfa = MfaCounts.EMPTY,
            failureBurst = null,
        )

    private fun counts(
        required: Int,
        requiredAdmins: Int,
    ) = MfaCounts(10, 0, 0, required, mapOf("required" to required, "required_admins" to requiredAdmins))

    private fun endpoint(
        id: Int,
        enabled: Boolean = true,
    ) = WebhookEndpoint(
        id = id,
        tenantId = ws,
        url = "https://hooks.example.com/$id",
        secret = "s",
        events = setOf(WebhookEventType.USER_CREATED),
        enabled = enabled,
        createdAt = at,
    )

    /** Newest first, as the repository returns them. */
    private fun deliveries(
        endpointId: Int,
        vararg statuses: WebhookDeliveryStatus,
    ) = statuses.mapIndexed { i, s ->
        delivery(
            endpointId,
            s,
            attempts =
                if (s ==
                    PENDING
                ) {
                    0
                } else {
                    1
                },
            minutesAgo = i.toLong(),
        )
    }

    private fun delivery(
        endpointId: Int,
        status: WebhookDeliveryStatus,
        attempts: Int,
        minutesAgo: Long = 0,
    ) = WebhookDelivery(
        endpointId = endpointId,
        eventType = WebhookEventType.USER_CREATED,
        payload = "{}",
        status = status,
        attempts = attempts,
        createdAt = at.minusSeconds(minutesAgo * 60),
    )
}
