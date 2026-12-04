package com.kauth.adapter.web.admin

import com.kauth.domain.model.IdentityProvider
import com.kauth.domain.model.ProviderKey
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AdminLegacyRedirectsTest : AuthenticationPageTestSupport() {
    private val redirects =
        listOf(
            "settings/security" to "authentication/passwords",
            "settings/smtp" to "settings/email",
            "mfa" to "authentication/mfa",
            "settings/passkeys" to "authentication/mfa",
            "settings/sign-in-methods" to "authentication/sign-in-methods",
            "settings/identity-providers" to "authentication/sign-in-methods#providers",
        )

    private fun withQuery(
        target: String,
        query: String,
    ): String {
        val (path, fragment) = target.split('#').let { it[0] to it.getOrNull(1) }
        return "$path?$query" + fragment?.let { "#$it" }.orEmpty()
    }

    @Test
    fun `every old address redirects to its new page`() =
        adminTest { client ->
            for ((old, new) in redirects) {
                val response = client.get("$ws/$old")

                assertEquals(HttpStatusCode.Found, response.status, old)
                assertEquals("$ws/$new", response.headers["Location"], old)
            }
        }

    @Test
    fun `an old address keeps its query string, ahead of any fragment`() =
        adminTest { client ->
            for ((old, new) in redirects) {
                val response = client.get("$ws/$old?saved=true")

                assertEquals(HttpStatusCode.Found, response.status, old)
                assertEquals(withQuery("$ws/$new", "saved=true"), response.headers["Location"], old)
            }
            assertEquals(
                "$ws/settings/email?saved=test_sent",
                client.get("$ws/settings/smtp?saved=test_sent").headers["Location"],
            )
            assertEquals(
                "$ws/authentication/sign-in-methods?saved=true&x=1#providers",
                client.get("$ws/settings/identity-providers?saved=true&x=1").headers["Location"],
            )
        }

    @Test
    fun `every redirect lands on a page that renders`() =
        adminTest { client ->
            for ((_, new) in redirects) {
                val path = new.substringBefore('#')
                assertEquals(HttpStatusCode.OK, client.get("$ws/$path").status, path)
            }
        }

    @Test
    fun `a provider's own page is not redirected`() =
        adminTest { client ->
            idpRepo.add(
                IdentityProvider(
                    tenantId = workspaceId,
                    provider = ProviderKey.GOOGLE,
                    clientId = "client-id",
                    clientSecret = "secret",
                ),
            )

            val response = client.get("$ws/settings/identity-providers/google")

            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(response.bodyAsText().contains("client-id"))
        }

    @Test
    fun `an old address asks a signed-out visitor to sign in, like any admin page`() =
        adminTest {
            val anonymous = createClient { followRedirects = false }
            for ((old, _) in redirects) {
                val response = anonymous.get("$ws/$old")

                assertEquals(HttpStatusCode.Found, response.status, old)
                assertEquals(anonymous.get("$ws/settings").headers["Location"], response.headers["Location"], old)
                assertTrue(response.headers["Location"].orEmpty().contains("/admin/login"), old)
            }
        }

    @Test
    fun `email delivery saves and test sends come back to email delivery`() =
        adminTest { client ->
            val saved =
                client.post("$ws/settings/email") {
                    append("smtpHost", "smtp.acme.test")
                    append("smtpPort", "587")
                    append("smtpFromAddress", "no-reply@acme.test")
                    append("smtpEnabled", "true")
                }
            assertEquals(HttpStatusCode.Found, saved.status)
            assertEquals("$ws/settings/email?saved=true", saved.headers["Location"])

            val tested = client.post("$ws/settings/email/test") {}
            assertEquals(HttpStatusCode.Found, tested.status)
            assertEquals("$ws/settings/email?saved=test_sent", tested.headers["Location"])
            assertEquals(1, emailPort.sent.size)
        }

    @Test
    fun `the email delivery page is called email delivery`() =
        adminTest { client ->
            val html = client.get("$ws/settings/email").bodyAsText()

            assertTrue(html.contains("<title>KotAuth · Email delivery · Acme Corp</title>"), "page title")
            assertTrue(html.contains("""<h1 class="page-header__title">Email delivery</h1>"""), "heading")
            assertTrue(html.contains("""action="$ws/settings/email""""), "the form posts to the new address")
        }

    // ─── No page links to an old address ────────────────────────────────────

    private fun adminSources(): Map<String, String> {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "src/main/kotlin/com/kauth/adapter/web/admin")
            if (candidate.isDirectory) {
                return candidate
                    .listFiles()
                    .orEmpty()
                    .filter { it.extension == "kt" && it.name != "AdminLegacyRedirects.kt" }
                    .associate { it.name to it.readText() }
            }
            dir = dir.parentFile
        }
        error("could not locate the admin source directory")
    }

    @Test
    fun `no admin page or route points at an old address`() {
        val old = """(settings/(security|smtp|passkeys|sign-in-methods)|mfa)"""
        // Any interpolated prefix ending at the old page: an href, an action or a redirect.
        val link = Regex("""\${'$'}\{?[\w.?]+\}?/$old(?=["?#/])""")
        val route = Regex("""\b(get|post)\("/$old"""")
        val sources = adminSources()
        assertTrue(sources.size > 10, "the scan must read the admin sources, found ${sources.keys}")
        val found =
            sources
                .mapValues { (name, source) ->
                    val hits =
                        link
                            .findAll(source)
                            .filterNot { isCurrentMfaAddress(source, it) }
                            .map { it.value }
                            .toList()
                    // AdminAuthenticationRoutes registers its MFA page under route("/authentication").
                    val routes =
                        route.findAll(source).map { it.value }.filterNot {
                            name == "AdminAuthenticationRoutes.kt" && it.endsWith("(\"/mfa\"")
                        }
                    hits + routes
                }.filterValues { it.isNotEmpty() }
        assertTrue(found.isEmpty(), "old console addresses live only in AdminLegacyRedirects.kt: $found")
    }

    // `$auth/mfa` is the new Authentication page; `/users/${id}/mfa/...` is a user's own MFA action.
    private fun isCurrentMfaAddress(
        source: String,
        hit: MatchResult,
    ): Boolean {
        if (!hit.value.contains("/mfa")) return false
        val variable = hit.value.substringBefore("/mfa").trim('$', '{', '}')
        return variable == "auth" || source.substring(0, hit.range.first).endsWith("/users/")
    }
}
