package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.BotCheckConfig
import com.kauth.domain.model.IdentityProvider
import com.kauth.domain.model.LoginLayout
import com.kauth.domain.model.ProviderKey
import com.kauth.domain.model.ProviderKind
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.BotCheckSettingsService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.IdentityProviderProbeService
import com.kauth.domain.service.RoleGroupService
import com.kauth.domain.service.SecurityMethodsService
import com.kauth.domain.service.WorkspaceSettingsService
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuditLogRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakeIdentityProviderRepository
import com.kauth.fakes.FakeOidcDiscoveryPort
import com.kauth.fakes.FakeOidcIssuer
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantEmailBrandingRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeThemeRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.KeyProvisioningService
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.respond
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.sessions.SessionTransportTransformerMessageAuthentication
import io.ktor.server.sessions.Sessions
import io.ktor.server.sessions.cookie
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
import io.ktor.server.testing.testApplication
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Integration tests for admin workspace settings routes:
 * general settings, SMTP, security policy, branding.
 *
 * All routes live behind the session guard — tests login first,
 * then exercise the settings endpoints with a cookie jar.
 */
class AdminSettingsTest {
    private val tenantRepo = FakeTenantRepository()
    private val userRepo = FakeUserRepository()
    private val appRepo = FakeApplicationRepository()
    private val sessionRepo = FakeSessionRepository()
    private val roleRepo = FakeRoleRepository()
    private val groupRepo = FakeGroupRepository()
    private val idpRepo = FakeIdentityProviderRepository()
    private val auditLogRepo = FakeAuditLogRepository()
    private val auditLogPort = FakeAuditLogPort()
    private val hasher = FakePasswordHasher()
    private val tokenPort = FakeTokenPort()
    private val themeRepo = FakeThemeRepository()
    private val emailBrandingRepo = FakeTenantEmailBrandingRepository()

    private val keyProvisioningService = mockk<KeyProvisioningService>(relaxed = true)
    private val encryptionService = EncryptionService("test-secret-key")

    private val masterTenant =
        Tenant(
            id = TenantId(1),
            slug = "master",
            displayName = "Master",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
        )

    private val workspace =
        Tenant(
            id = TenantId(2),
            slug = "acme",
            displayName = "Acme Corp",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
        )

    private val adminUser =
        User(
            id = UserId(1),
            tenantId = TenantId(1),
            username = "admin",
            email = "admin@kotauth.dev",
            fullName = "Admin",
            passwordHash = hasher.hash("admin-pass"),
            enabled = true,
        )

    private fun buildCredentialFlowService() =
        CredentialFlowService(
            userRepository = userRepo,
            tenantRepository = tenantRepo,
            sessionRepository = sessionRepo,
            passwordHasher = hasher,
            auditLog = auditLogPort,
            evTokenRepo = FakeEmailVerificationTokenRepository(),
            prTokenRepo = FakePasswordResetTokenRepository(),
            emailPort = FakeEmailPort(),
            emailScope = CoroutineScope(Dispatchers.Unconfined),
        )

    private fun buildAdminService() =
        AdminAccountService(
            tenantRepository = tenantRepo,
            userRepository = userRepo,
            auditLog = auditLogPort,
            credentialFlowService = buildCredentialFlowService(),
        )

    private fun buildAdminUserService() =
        com.kauth.domain.service.AdminUserService(
            tenantRepository = tenantRepo,
            userRepository = userRepo,
            sessionRepository = sessionRepo,
            passwordHasher = hasher,
            auditLog = auditLogPort,
            credentialFlowService = buildCredentialFlowService(),
            collisionCheck =
                com.kauth.domain.service
                    .IdentifierCollisionCheck(userRepo),
            usernameGenerator =
                com.kauth.domain.service
                    .UsernameGenerator(userRepo),
        )

    private fun buildAppMgmtService() =
        com.kauth.domain.service.ApplicationManagementService(
            applicationRepository = appRepo,
            tenantRepository = tenantRepo,
            passwordHasher = hasher,
            auditLog = auditLogPort,
        )

    private fun buildWorkspaceSettingsService() =
        WorkspaceSettingsService(
            tenantRepository = tenantRepo,
            auditLog = auditLogPort,
            themeRepository = themeRepo,
            emailBrandingRepository = emailBrandingRepo,
        )

    private fun buildRoleGroupService() =
        RoleGroupService(
            roleRepository = roleRepo,
            groupRepository = groupRepo,
            tenantRepository = tenantRepo,
            userRepository = userRepo,
            applicationRepository = appRepo,
            auditLog = auditLogPort,
        )

    /** Discovery answers for one issuer; the fake issuer serves the key set that issuer points at. */
    private val fakeIssuer = FakeOidcIssuer()
    private val discoveryPort = FakeOidcDiscoveryPort(issuer = fakeIssuer.issuer)

    private fun buildProbeService() =
        IdentityProviderProbeService(
            discovery = discoveryPort,
            jwks = fakeIssuer,
        )

    @BeforeTest
    fun setup() {
        tenantRepo.clear()
        userRepo.clear()
        roleRepo.clear()
        idpRepo.clear()
        auditLogPort.clear()
        auditLogRepo.clear()
        themeRepo.clear()
        emailBrandingRepo.clear()
        tokenPort.reset()
        tenantRepo.add(masterTenant)
        tenantRepo.add(workspace)
        userRepo.add(adminUser)
        val adminRole =
            roleRepo.add(
                com.kauth.domain.model.Role(
                    tenantId = TenantId(1),
                    name = "admin",
                    scope = com.kauth.domain.model.RoleScope.TENANT,
                ),
            )
        roleRepo.assignRoleToUser(
            UserId(1),
            adminRole.id!!,
        )
    }

    // =========================================================================
    // General workspace settings
    // =========================================================================

    @Test
    fun `GET workspace settings returns 200 for authenticated admin`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val response = authed.get("/admin/workspaces/acme/settings")

            assertEquals(HttpStatusCode.OK, response.status)
        }

    @Test
    fun `POST workspace settings saves and redirects with saved flag`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings",
                    formParameters =
                        Parameters.build {
                            append("displayName", "Acme Updated")
                            append("tokenExpirySeconds", "7200")
                            append("refreshTokenExpirySeconds", "172800")
                        },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            assertTrue(response.headers["Location"]?.contains("saved=true") == true)
        }

    @Test
    fun `the settings form saves a public domain and shows it back`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            authed.submitForm(
                url = "/admin/workspaces/acme/settings",
                formParameters =
                    Parameters.build {
                        append("displayName", "Acme")
                        append("publicBaseUrl", "https://auth.acme.test")
                        append("tokenExpirySeconds", "3600")
                        append("refreshTokenExpirySeconds", "86400")
                    },
            )
            val page = authed.get("/admin/workspaces/acme/settings").bodyAsText()

            assertEquals("https://auth.acme.test", tenantRepo.findBySlug("acme")!!.publicBaseUrl)
            assertTrue(page.contains("""value="https://auth.acme.test""""), "the field shows the saved domain")
        }

    // =========================================================================
    // Create workspace
    // =========================================================================

    @Test
    fun `POST create workspace with both boxes unticked creates a closed workspace`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces",
                    formParameters =
                        Parameters.build {
                            append("slug", "closed-corp")
                            append("displayName", "Closed Corp")
                        },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            val created = tenantRepo.findBySlug("closed-corp")!!
            assertFalse(created.registrationEnabled)
            assertFalse(created.emailVerificationRequired)
        }

    @Test
    fun `POST create workspace with both boxes ticked enables registration and email verification`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces",
                    formParameters =
                        Parameters.build {
                            append("slug", "open-corp")
                            append("displayName", "Open Corp")
                            append("registrationEnabled", "true")
                            append("emailVerificationRequired", "true")
                        },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            val created = tenantRepo.findBySlug("open-corp")!!
            assertTrue(created.registrationEnabled)
            assertTrue(created.emailVerificationRequired)
        }

    // =========================================================================
    // Sign out
    // =========================================================================

    @Test
    fun `POST admin logout hands end_session a relative post-logout URI`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val response = authed.submitForm(url = "/admin/logout", formParameters = Parameters.build { })

            assertEquals(
                "/t/master/protocol/openid-connect/logout?post_logout_redirect_uri=%2Fadmin%2Flogin",
                response.headers["Location"],
            )
        }

    // =========================================================================
    // SMTP settings
    // =========================================================================

    @Test
    fun `GET email delivery returns 200 for authenticated admin`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val response = authed.get("/admin/workspaces/acme/settings/email")

            assertEquals(HttpStatusCode.OK, response.status)
        }

    @Test
    fun `email delivery is a form-width page whose header stays in reach with its Save button`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val body = authed.get("/admin/workspaces/acme/settings/email").bodyAsText()

            assertTrue(body.contains("content-inner content-inner--form"), "Email delivery must render at form width")
            assertTrue(body.contains("page-header page-header--sticky"), "A page with Save must have a sticky header")
            assertTrue(
                Regex("""page-header__actions.*?<button[^>]*form="smtp-form"""", RegexOption.DOT_MATCHES_ALL)
                    .containsMatchIn(body),
                "Save must sit in the sticky header's actions",
            )
        }

    @Test
    fun `POST email delivery saves and redirects to email delivery with saved flag`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/email",
                    formParameters =
                        Parameters.build {
                            append("smtpHost", "smtp.example.com")
                            append("smtpPort", "587")
                            append("smtpFromAddress", "no-reply@acme.dev")
                            append("smtpTlsEnabled", "true")
                            append("smtpEnabled", "true")
                        },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("/admin/workspaces/acme/settings/email?saved=true", response.headers["Location"])
            assertEquals(
                "admin",
                auditLogPort.events
                    .single {
                        it.eventType == AuditEventType.ADMIN_SMTP_UPDATED
                    }.details["adminUsername"],
            )
        }

    @Test
    fun `a refused email delivery save keeps what was typed and never echoes the password`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/email",
                    formParameters =
                        Parameters.build {
                            append("smtpHost", "mail.typed.test")
                            append("smtpPort", "2525")
                            append("smtpUsername", "typed-user")
                            append("smtpPassword", "typed-secret-pw")
                            append("smtpFromAddress", "not-an-address")
                            append("smtpFromName", "Typed Name")
                            append("smtpEnabled", "true")
                        },
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains("mail.typed.test"))
            assertTrue(body.contains("2525"))
            assertTrue(body.contains("typed-user"))
            assertTrue(body.contains("Typed Name"))
            assertTrue(body.contains("not-an-address"))
            assertTrue(!body.contains("typed-secret-pw"), "the SMTP password is write-only")
        }

    @Test
    fun `a bad SMTP port is refused with 422 and is not defaulted to 587`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            for (bad in listOf("abc", "")) {
                val response =
                    authed.submitForm(
                        url = "/admin/workspaces/acme/settings/email",
                        formParameters =
                            Parameters.build {
                                append("smtpHost", "smtp.example.com")
                                append("smtpPort", bad)
                                append("smtpFromAddress", "no-reply@acme.dev")
                                append("smtpEnabled", "true")
                            },
                    )

                assertEquals(HttpStatusCode.UnprocessableEntity, response.status, "port '$bad'")
                val body = response.bodyAsText()
                assertTrue(body.contains(com.kauth.adapter.web.EnglishStrings.EMAIL_DELIVERY_PORT_INVALID))
                assertTrue(!body.contains("""value="587""""), "the port is not defaulted")
            }
        }

    @Test
    fun `an SMTP port outside 1 to 65535 is refused with what was typed, enabled or not`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            val before = tenantRepo.findBySlug("acme")

            for (bad in listOf("0", "65536", "99999")) {
                for (enabled in listOf("true", "false")) {
                    val response =
                        authed.submitForm(
                            url = "/admin/workspaces/acme/settings/email",
                            formParameters =
                                Parameters.build {
                                    append("smtpHost", "smtp.typed.example")
                                    append("smtpPort", bad)
                                    append("smtpFromAddress", "no-reply@acme.dev")
                                    append("smtpEnabled", enabled)
                                },
                        )

                    assertEquals(HttpStatusCode.UnprocessableEntity, response.status, "port '$bad' enabled=$enabled")
                    val body = response.bodyAsText()
                    assertTrue(body.contains(com.kauth.adapter.web.EnglishStrings.EMAIL_DELIVERY_PORT_INVALID))
                    assertTrue(body.contains("""value="$bad""""), "the typed port is kept")
                    assertTrue(body.contains("smtp.typed.example"), "the typed host is kept")
                }
            }
            assertEquals(before, tenantRepo.findBySlug("acme"))
        }

    // =========================================================================
    // Unsaved changes: save bar and sidebar dot
    // =========================================================================

    private fun tagWith(
        body: String,
        marker: String,
    ): String =
        Regex("""<[a-z]+[^>]*$marker[^>]*>""").find(body)?.value
            ?: error("no element carrying $marker")

    private fun assertCleanSaveBar(
        body: String,
        formId: String,
    ) {
        assertTrue(
            Regex("""<form[^>]*id="$formId"[^>]*data-dirty-form""").containsMatchIn(body),
            "$formId must be tracked for unsaved changes",
        )
        val status = tagWith(body, """data-save-status="$formId"""")
        assertContains(status, """aria-live="polite"""")
        assertContains(status, """data-state="clean"""")
        assertTrue(
            body.contains("""$status</span>"""),
            "without JS nothing claims the form is clean: the script fills that in",
        )
        val discard = tagWith(body, "data-discard")
        assertContains(discard, """form="$formId"""")
        assertContains(discard, """type="button"""")
        assertContains(discard, "hidden")
        assertTrue(
            Regex(
                """page-header__actions.*?<button[^>]*type="submit"[^>]*form="$formId"[^>]*>""" +
                    EnglishStrings.SAVE_BAR_SAVE,
                RegexOption.DOT_MATCHES_ALL,
            ).containsMatchIn(body),
            "Save changes sits in the sticky header",
        )
        val dot = tagWith(body, "data-unsaved-dot")
        assertContains(dot, "sidebar__dot sidebar__dot--unsaved")
        assertContains(dot, """aria-label="${EnglishStrings.SAVE_BAR_UNSAVED_DOT}"""")
        assertContains(dot, "hidden")
        assertFalse(
            body.contains("""class="sidebar__dot""""),
            "the old active-item dot is gone; the dot only means unsaved changes",
        )
    }

    @Test
    fun `email delivery and general settings render a clean save bar and a hidden unsaved dot`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            assertCleanSaveBar(authed.get("/admin/workspaces/acme/settings/email").bodyAsText(), "smtp-form")
            assertCleanSaveBar(authed.get("/admin/workspaces/acme/settings").bodyAsText(), "general-form")
        }

    @Test
    fun `email delivery and general settings read Saved straight after a save`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val pages =
                listOf(
                    "/admin/workspaces/acme/settings/email" to "smtp-form",
                    "/admin/workspaces/acme/settings" to "general-form",
                )
            for ((url, formId) in pages) {
                val body = authed.get("$url?saved=true").bodyAsText()
                val status = tagWith(body, """data-save-status="$formId"""")
                assertContains(status, """data-state="saved"""")
                assertTrue(body.contains("""$status${EnglishStrings.SAVE_BAR_SAVED}</span>"""), "$url must read Saved")
            }
            val testSent = authed.get("/admin/workspaces/acme/settings/email?saved=test_sent").bodyAsText()
            val testSentStatus = tagWith(testSent, """data-save-status="smtp-form"""")
            assertContains(testSentStatus, """data-state="clean"""")
            assertFalse(
                testSent.contains("$testSentStatus${EnglishStrings.SAVE_BAR_SAVED}"),
                "a test email is not a save",
            )
        }

    @Test
    fun `the strings the save bar script needs come from the server`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val status = tagWith(authed.get("/admin/workspaces/acme/settings").bodyAsText(), "data-save-status")
            assertContains(status, """data-one="${EnglishStrings.SAVE_BAR_ONE_CHANGE}"""")
            assertContains(status, """data-many="${EnglishStrings.SAVE_BAR_MANY_CHANGES}"""")
            assertContains(status, """data-invalid="${EnglishStrings.SAVE_BAR_INVALID}"""")
            assertContains(status, """data-clean="${EnglishStrings.SAVE_BAR_CLEAN}"""")
        }

    @Test
    fun `the sign-up page shows the bot check fields without the stored secret`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            tenantRepo.update(
                tenantRepo.findBySlug("acme")!!.copy(
                    botCheck = BotCheckConfig(siteKey = "site-key-123", secretKey = "secret-456"),
                ),
            )

            val body = authed.get("/admin/workspaces/acme/authentication/sign-up").bodyAsText()

            assertTrue(body.contains("value=\"site-key-123\""))
            assertFalse(body.contains("secret-456"), "the secret key is never sent back")
        }

    @Test
    fun `POST bot check saves the keys and turns it on, and a blank secret keeps the stored one`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            val url = "/admin/workspaces/acme/settings/bot-check"

            val saved =
                authed.submitForm(
                    url = url,
                    formParameters =
                        Parameters.build {
                            append("enabled", "true")
                            append("provider", "TURNSTILE")
                            append("siteKey", "site-key-123")
                            append("secretKey", "secret-456")
                        },
                )
            assertEquals(HttpStatusCode.Found, saved.status)
            assertEquals(
                BotCheckConfig(enabled = true, siteKey = "site-key-123", secretKey = "secret-456"),
                tenantRepo.findBySlug("acme")!!.botCheck,
            )
            assertEquals(
                "admin",
                auditLogPort.events
                    .single {
                        it.eventType == AuditEventType.ADMIN_BOT_CHECK_UPDATED
                    }.details["adminUsername"],
                "the audit names the admin who changed it",
            )

            authed.submitForm(
                url = url,
                formParameters =
                    Parameters.build {
                        append("enabled", "true")
                        append("siteKey", "site-key-123")
                        append("secretKey", "")
                        append("failOpen", "true")
                    },
            )
            val stored = tenantRepo.findBySlug("acme")!!.botCheck
            assertEquals("secret-456", stored.secretKey)
            assertTrue(stored.failOpen)
        }

    @Test
    fun `POST bot check refuses to turn it on without keys`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/bot-check",
                    formParameters = Parameters.build { append("enabled", "true") },
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertFalse(tenantRepo.findBySlug("acme")!!.botCheck.enabled)
            val body = response.bodyAsText()
            assertContains(body, """id="sign-up-form"""", message = "a refused bot check re-renders Sign-up")
            assertFalse(body.contains("""id="general-form""""))
        }

    @Test
    fun `POST bot check refuses an unknown provider`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/bot-check",
                    formParameters = Parameters.build { append("provider", "recaptcha") },
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        }

    // =========================================================================
    // Branding settings
    // =========================================================================

    @Test
    fun `GET branding settings returns 200 for authenticated admin`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val response = authed.get("/admin/workspaces/acme/settings/branding")

            assertEquals(HttpStatusCode.OK, response.status)
        }

    @Test
    fun `GET branding renders the fallback language with a follow-the-browser option`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val body = authed.get("/admin/workspaces/acme/settings/branding").bodyAsText()

            assertTrue(body.contains("themeDefaultLocale"), "Locale select input missing")
            assertTrue(body.contains(EnglishStrings.BRANDING_LOCALE_BROWSER), "Follow-the-browser option missing")
        }

    @Test
    fun `POST branding silently drops unknown locale not in availableLocales`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/branding",
                    formParameters =
                        Parameters.build {
                            append("themeDefaultLocale", "es")
                        },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            val saved = themeRepo.findByTenantId(workspace.id)?.defaultLocale
            assertEquals(null, saved, "Unknown locale must not be persisted")
        }

    @Test
    fun `POST branding saves the error and success colors`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            authed.submitForm(
                url = "/admin/workspaces/acme/settings/branding",
                formParameters =
                    Parameters.build {
                        append("themeErrorColor", "#9A1B1B")
                        append("themeSuccessColor", "#1B5E20")
                    },
            )

            val saved = themeRepo.findByTenantId(workspace.id)
            assertEquals("#9A1B1B", saved?.errorColor)
            assertEquals("#1B5E20", saved?.successColor)
        }

    @Test
    fun `POST branding turns naming the application on, and off when the box is left unticked`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            val url = "/admin/workspaces/acme/settings/branding"

            authed.submitForm(url = url, formParameters = Parameters.build { append("themeShowSignInApp", "true") })
            assertEquals(true, themeRepo.findByTenantId(workspace.id)?.showSignInApp)

            authed.submitForm(url = url, formParameters = Parameters.build { append("themeLoginLayout", "CENTERED") })
            assertEquals(false, themeRepo.findByTenantId(workspace.id)?.showSignInApp)
        }

    @Test
    fun `GET branding offers the show-application checkbox, unticked by default`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val body = authed.get("/admin/workspaces/acme/settings/branding").bodyAsText()

            val box = assertNotNull(Regex("<input[^>]*name=\"themeShowSignInApp\"[^>]*>").find(body)).value
            assertFalse(box.contains("checked"))
        }

    @Test
    fun `GET branding offers error and success color pickers`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val body = authed.get("/admin/workspaces/acme/settings/branding").bodyAsText()

            assertTrue(body.contains("name=\"themeErrorColor\""))
            assertTrue(body.contains("name=\"themeSuccessColor\""))
        }

    @Test
    fun `POST branding persists locale when present in availableLocales`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            authed.submitForm(
                url = "/admin/workspaces/acme/settings/branding",
                formParameters =
                    Parameters.build {
                        append("themeDefaultLocale", "en")
                    },
            )

            val saved = themeRepo.findByTenantId(workspace.id)?.defaultLocale
            assertEquals("en", saved)
        }

    @Test
    fun `branding POST does not consume fromDisplayName (UI-dropped, API-only)`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val before = emailBrandingRepo.findByTenantId(TenantId(2))?.fromDisplayName

            authed.submitForm(
                url = "/admin/workspaces/acme/settings/branding",
                formParameters =
                    Parameters.build {
                        append("emailSupportEmail", "support@example.com")
                        append("emailFromDisplayName", "Should Not Be Persisted")
                    },
            )

            val after = emailBrandingRepo.findByTenantId(TenantId(2))
            assertEquals(before, after?.fromDisplayName, "fromDisplayName must NOT be writable via branding form")
            assertEquals("support@example.com", after?.supportEmail)
        }

    @Test
    fun `branding page renders the Theme, Brand assets and Sign-in layout tabs`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val html = authed.get("/admin/workspaces/acme/settings/branding").bodyAsText()

            assertContains(html, EnglishStrings.BRANDING_TAB_THEME)
            assertContains(html, EnglishStrings.BRANDING_TAB_BRAND)
            assertContains(html, EnglishStrings.BRANDING_TAB_LAYOUT)
            assertContains(html, "name=\"themeLogoUrl\"")
            assertContains(html, "name=\"themeAccentColor\"")
            assertContains(html, "name=\"emailSupportEmail\"")
            assertFalse(
                html.contains("name=\"emailFromDisplayName\""),
                "fromDisplayName input must not appear in the branding form",
            )
        }

    @Test
    fun `POST branding accepts themeLoginLayout=SPLIT and persists it`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/branding",
                    formParameters =
                        Parameters.build {
                            append("themeLoginLayout", "SPLIT")
                        },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals(LoginLayout.SPLIT, themeRepo.findByTenantId(workspace.id)?.loginLayout)
        }

    @Test
    fun `POST branding accepts themeLoginTagline and persists it`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/branding",
                    formParameters =
                        Parameters.build {
                            append("themeLoginTagline", "Welcome back to Acme")
                        },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("Welcome back to Acme", themeRepo.findByTenantId(workspace.id)?.loginTagline)
        }

    @Test
    fun `POST branding accepts themeLoginBackgroundUrl https and persists it`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/branding",
                    formParameters =
                        Parameters.build {
                            append("themeLoginBackgroundUrl", "https://cdn.example.com/hero.jpg")
                        },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals(
                "https://cdn.example.com/hero.jpg",
                themeRepo.findByTenantId(workspace.id)?.loginBackgroundUrl,
            )
        }

    @Test
    fun `POST branding returns 422 when loginBackgroundUrl is not http or https`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/branding",
                    formParameters =
                        Parameters.build {
                            append("themeLoginBackgroundUrl", "javascript:alert(1)")
                        },
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertEquals(null, themeRepo.findByTenantId(workspace.id)?.loginBackgroundUrl)
        }

    @Test
    fun `POST branding returns 422 when loginTagline exceeds 200 chars`() =
        testApplication {
            application { installTestApp() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/branding",
                    formParameters =
                        Parameters.build {
                            append("themeLoginTagline", "a".repeat(201))
                        },
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        }

    @Test
    fun `POST branding preserves loginLayout when the field is unknown or malformed`() =
        testApplication {
            application { installTestApp() }
            // Simulate a tenant whose current theme is SPLIT (production keeps Tenant.theme
            // and ThemeRepository in sync via a JOIN; the fakes are independent stores, so
            // both are seeded here to mirror that behavior for this request).
            tenantRepo.add(workspace.copy(theme = TenantTheme.DEFAULT.copy(loginLayout = LoginLayout.SPLIT)))
            themeRepo.upsert(workspace.id, TenantTheme.DEFAULT.copy(loginLayout = LoginLayout.SPLIT))
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/branding",
                    formParameters =
                        Parameters.build {
                            append("themeLoginLayout", "NOT_A_REAL_LAYOUT")
                        },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals(
                LoginLayout.SPLIT,
                themeRepo.findByTenantId(workspace.id)?.loginLayout,
                "Unknown loginLayout value must preserve the existing SPLIT setting, not fall back to CENTERED",
            )
        }

    @Test
    fun `branding page renders login layout section with three new fields`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val html = authed.get("/admin/workspaces/acme/settings/branding").bodyAsText()

            assertContains(html, "name=\"themeLoginLayout\"")
            assertContains(html, "name=\"themeLoginTagline\"")
            assertContains(html, "name=\"themeLoginBackgroundUrl\"")
        }

    @Test
    fun `POST workspace settings for unknown slug returns 404`() =
        testApplication {
            application { installTestApp() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val response = authed.get("/admin/workspaces/ghost/settings")

            assertEquals(HttpStatusCode.NotFound, response.status)
        }

    // =========================================================================
    // Identity provider key guard
    // =========================================================================

    @Test
    fun `saving an identity provider for an unreserved key is accepted and writes the row`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            // "oriana" has no compiled-in adapter. Phase 1 refused it here; brokering is the point
            // of Phase 2, so the key is now accepted and the row is written. The issuer is what
            // an unreserved key always needed to broker a login — before Task 5 the form wrote
            // the repository directly and would happily store a row the resolver then refused.
            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/identity-providers/oriana",
                    formParameters =
                        Parameters.build {
                            append("clientId", "oriana-client-id")
                            append("clientSecret", "oriana-secret")
                            append("issuer", "https://example.oriana.com")
                            append("enabled", "true")
                        },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            val stored = idpRepo.findByTenantAndProvider(workspace.id, ProviderKey.of("oriana")!!)
            assertEquals(
                "oriana-client-id",
                stored?.clientId,
                "An unreserved key must persist its own row, not be dropped by a provider guard",
            )
        }

    @Test
    fun `deleting an identity provider for an unreserved key removes its row`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            idpRepo.seed(workspace.id, "oriana")

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/identity-providers/oriana/delete",
                    formParameters = Parameters.build { },
                )

            // Seeding first is what makes this more than a status check: a guard that refused the
            // key would 400 AND leave the row, so the empty repository is the discriminating half.
            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals(
                "/admin/workspaces/acme/authentication/sign-in-methods?deleted=true#providers",
                response.headers[HttpHeaders.Location],
            )
            assertTrue(idpRepo.findAllByTenant(workspace.id).isEmpty())
        }

    @Test
    fun `deleting an identity provider for a reserved key is accepted`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            idpRepo.seed(workspace.id, "google")

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/identity-providers/google/delete",
                    formParameters = Parameters.build { },
                )

            // The companion to the test above: proves the 400 there comes from the key being
            // unreserved, not from something both requests share.
            assertEquals(HttpStatusCode.Found, response.status)
            assertTrue(idpRepo.findAllByTenant(workspace.id).isEmpty())
        }

    // =========================================================================
    // Identity providers go through IdentityProviderService
    // =========================================================================

    @Test
    fun `the add form creates an OIDC provider with its issuer and endpoint overrides`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/identity-providers",
                    formParameters =
                        Parameters.build {
                            append("providerKey", "oriana")
                            append("kind", "oidc")
                            append("clientId", "oriana-client-id")
                            append("clientSecret", "oriana-secret")
                            append("displayName", "Oriana")
                            append("issuer", "https://example.oriana.com")
                            append("jwksUri", "https://example.oriana.com/keys")
                            append("scopes", "openid email")
                            append("enabled", "true")
                        },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            val stored = idpRepo.findByTenantAndProvider(workspace.id, ProviderKey.of("oriana")!!)
            assertEquals(ProviderKind.OIDC, stored?.kind)
            assertEquals("https://example.oriana.com", stored?.issuer)
            assertEquals("https://example.oriana.com/keys", stored?.jwksUri)
            assertEquals("Oriana", stored?.displayName)
            assertEquals("openid email", stored?.scopes)
        }

    @Test
    fun `the admin form refuses an OIDC provider with no issuer and writes nothing`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            // The rule lives in IdentityProviderService, so this only holds while the form
            // writes through it rather than reaching for the repository.
            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/identity-providers/oriana",
                    formParameters =
                        Parameters.build {
                            append("clientId", "oriana-client-id")
                            append("clientSecret", "oriana-secret")
                            append("enabled", "true")
                        },
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(response.bodyAsText(), "issuer")
            assertTrue(idpRepo.findAllByTenant(workspace.id).isEmpty())
        }

    @Test
    fun `the admin form refuses a client id it would otherwise have written blank`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/identity-providers/google",
                    formParameters =
                        Parameters.build {
                            append("clientId", "  ")
                            append("clientSecret", "google-secret")
                            append("enabled", "true")
                        },
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertTrue(idpRepo.findAllByTenant(workspace.id).isEmpty())
        }

    @Test
    fun `the identity providers page never renders a stored client secret`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            idpRepo.add(
                IdentityProvider(
                    tenantId = workspace.id,
                    provider = ProviderKey.of("oriana")!!,
                    clientId = "oriana-client-id",
                    clientSecret = "s3cr3t-oriana-client-secret",
                    kind = ProviderKind.OIDC,
                    issuer = "https://example.oriana.com",
                ),
            )

            val body = authed.get("/admin/workspaces/acme/settings/identity-providers/oriana").bodyAsText()

            assertFalse("s3cr3t-oriana-client-secret" in body, "The admin page must never render a stored secret")
            assertContains(body, "oriana-client-id")
        }

    // =========================================================================
    // Helpers
    // =========================================================================

    private suspend fun login(client: io.ktor.client.HttpClient) {
        client.submitForm(
            url = "/test-admin-login",
            formParameters = Parameters.build { },
        )
    }

    private fun io.ktor.server.application.Application.installTestAppWithIdpRepo() {
        installTestApp(identityProviderRepository = idpRepo)
    }

    private fun io.ktor.server.application.Application.installTestAppWithoutProbe() {
        installTestApp(identityProviderRepository = idpRepo, identityProviderProbeService = null)
    }

    private fun io.ktor.server.application.Application.installTestApp(
        securityMethodsService: SecurityMethodsService? = null,
        identityProviderRepository: com.kauth.domain.port.IdentityProviderRepository? = null,
        baseUrl: String = APP_BASE_URL,
        identityProviderProbeService: IdentityProviderProbeService? = buildProbeService(),
    ) {
        install(ContentNegotiation) { json() }
        install(Sessions) {
            cookie<AdminSession>("KOTAUTH_ADMIN") {
                transform(SessionTransportTransformerMessageAuthentication(ByteArray(32)))
            }
        }
        routing {
            // Test-only route to inject an admin session without bypass
            post("/test-admin-login") {
                call.sessions.set(
                    AdminSession(
                        userId = 1,
                        tenantId = 1,
                        username = "admin",
                    ),
                )
                call.respond(HttpStatusCode.OK, "session set")
            }
            adminRoutes(
                accountService = buildAdminService(),
                workspaceSettingsService = buildWorkspaceSettingsService(),
                adminUserService = buildAdminUserService(),
                applicationManagementService = buildAppMgmtService(),
                roleGroupService = buildRoleGroupService(),
                appInfo = AppInfo(),
                tenantRepository = tenantRepo,
                applicationRepository = appRepo,
                userRepository = userRepo,
                sessionRepository = sessionRepo,
                auditLogSearch = com.kauth.fakes.FakeAuditLogSearch(userRepo, appRepo),
                webhookService = com.kauth.fakes.fakeWebhookService(),
                webhookEndpointService = com.kauth.fakes.fakeWebhookEndpointService(),
                workspaceOverviewService = com.kauth.fakes.fakeWorkspaceOverviewService(userRepo, appRepo, sessionRepo),
                auditLogRepository = auditLogRepo,
                keyProvisioningService = keyProvisioningService,
                encryptionService = encryptionService,
                roleRepository = roleRepo,
                userAttributeService =
                    com.kauth.domain.service.UserAttributeService(
                        userAttributeRepository = com.kauth.fakes.FakeUserAttributeRepository(),
                        userRepository = userRepo,
                    ),
                claimMapperService =
                    com.kauth.infrastructure.CachingClaimMapperService(
                        mapperRepository = com.kauth.fakes.FakeTenantClaimMapperRepository(),
                    ),
                securityMethodsService = securityMethodsService,
                identityProviderRepository = identityProviderRepository,
                baseUrl = baseUrl,
                identityProviderProbeService = identityProviderProbeService,
                botCheckSettingsService = BotCheckSettingsService(tenantRepo, auditLogPort),
            )
        }
    }
    // =========================================================================
    // Identity provider diagnostics — recent sign-in failures
    // =========================================================================

    private fun recordFailure(
        tenantId: TenantId,
        provider: String,
        reason: String,
        emailDomain: String? = null,
        idpErrorCode: String? = null,
    ) = auditLogRepo.add(
        com.kauth.domain.model.AuditEvent(
            tenantId = tenantId,
            userId = null,
            clientId = null,
            eventType = com.kauth.domain.model.AuditEventType.SOCIAL_LOGIN_FAILED,
            ipAddress = "203.0.113.9",
            userAgent = null,
            details =
                buildMap {
                    put("provider", provider)
                    put("reason", reason)
                    emailDomain?.let { put("email_domain", it) }
                    idpErrorCode?.let { put("idp_error_code", it) }
                },
        ),
    )

    @Test
    fun `provider detail keeps its Save in the sticky header beside the enable toggle`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            idpRepo.seed(workspace.id, "oriana")

            val body = authed.get("/admin/workspaces/acme/settings/identity-providers/oriana").bodyAsText()
            val actions = body.substringAfter("page-header__actions").substringBefore("id=\"idp-form\"")
            val form = body.substringAfter("id=\"idp-form\"")

            assertContains(body, "page-header page-header--sticky")
            assertContains(actions, "form=\"idp-form\"")
            assertContains(actions, "/identity-providers/oriana/enabled")
            assertFalse(
                Regex("""<button type="submit" class="btn btn--primary""").containsMatchIn(form),
                "The mid-form Save moved to the header",
            )
        }

    @Test
    fun `the identity providers page names the reason a sign-in failed`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            idpRepo.seed(workspace.id, "oriana")
            recordFailure(workspace.id, "oriana", "domain_not_allowed", emailDomain = "contractor.example")

            val body = authed.get("/admin/workspaces/acme/settings/identity-providers/oriana").bodyAsText()

            // A count of failures is not a diagnosis: the operator fixes an allowlist from the
            // domain and the reason, and nothing else on the page shows either.
            assertContains(body, "Email domain not on the allowed list")
            assertContains(body, "contractor.example")
        }

    @Test
    fun `a redirect URI the provider rejected is visible with its error code`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            idpRepo.seed(workspace.id, "oriana")
            recordFailure(workspace.id, "oriana", "idp_returned_error", idpErrorCode = "redirect_uri_mismatch")

            val body = authed.get("/admin/workspaces/acme/settings/identity-providers/oriana").bodyAsText()

            // Discovery fetches the issuer's document and cannot see a redirect-URI mismatch.
            // Without this row the operator's experience of that mistake is silence.
            assertContains(body, "redirect_uri_mismatch")
        }

    @Test
    fun `a failure is listed under the provider it happened on and no other`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            idpRepo.seed(workspace.id, "oriana")
            idpRepo.seed(workspace.id, "google")
            recordFailure(workspace.id, "oriana", "domain_not_allowed", emailDomain = "oriana-side.example")
            recordFailure(workspace.id, "google", "domain_not_allowed", emailDomain = "google-side.example")

            // Each provider has its own page now, so attribution is asserted across two of them:
            // the failure appears on the provider it happened on, and is absent from the other.
            // Counting occurrences on one combined page no longer tests anything.
            val oriana = authed.get("/admin/workspaces/acme/settings/identity-providers/oriana").bodyAsText()
            val google = authed.get("/admin/workspaces/acme/settings/identity-providers/google").bodyAsText()

            assertContains(oriana, "oriana-side.example")
            assertFalse(
                "google-side.example" in oriana,
                "google's failure must not appear on oriana's page",
            )
            assertContains(google, "google-side.example")
            assertFalse(
                "oriana-side.example" in google,
                "oriana's failure must not appear on google's page",
            )
        }

    @Test
    fun `a failure recorded in another workspace is not listed`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            idpRepo.seed(workspace.id, "oriana")
            recordFailure(masterTenant.id, "oriana", "domain_not_allowed", emailDomain = "other-workspace.example")

            val body = authed.get("/admin/workspaces/acme/settings/identity-providers/oriana").bodyAsText()

            assertFalse(
                body.contains("other-workspace.example"),
                "Diagnostics are tenant-scoped like every other query, got: $body",
            )
        }

    @Test
    fun `a provider with no recorded failures says so rather than showing nothing`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            idpRepo.seed(workspace.id, "oriana")

            val body = authed.get("/admin/workspaces/acme/settings/identity-providers/oriana").bodyAsText()

            assertContains(body, "No sign-in failures recorded for this provider.")
        }
    // =========================================================================
    // Test discovery, the just-in-time toggle, and the allowed-domain chips
    // =========================================================================

    /** The one issuer the fake discovery port answers for. Its endpoints are derived from it. */
    private val probeIssuer get() = fakeIssuer.issuer

    private fun seedOriana(
        jitEnabled: Boolean = false,
        jitAllowedDomains: List<String> = emptyList(),
        clientSecret: String = "oriana-stored-secret",
    ) = idpRepo.add(
        IdentityProvider(
            tenantId = workspace.id,
            provider = ProviderKey.of("oriana")!!,
            clientId = "oriana-client-id",
            clientSecret = clientSecret,
            kind = ProviderKind.OIDC,
            issuer = probeIssuer,
            jitEnabled = jitEnabled,
            jitAllowedDomains = jitAllowedDomains,
        ),
    )

    private fun storedOriana() = idpRepo.findByTenantAndProvider(workspace.id, ProviderKey.of("oriana")!!)

    // =========================================================================
    // The provider catalog and the per-provider pages
    // =========================================================================

    @Test
    fun `the catalog surfaces a broken provider's failure count without a click`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            seedOriana()
            recordFailure(workspace.id, "oriana", "domain_not_allowed", emailDomain = "contractor.example")
            recordFailure(workspace.id, "oriana", "domain_not_allowed", emailDomain = "contractor.example")

            val body = authed.get("/admin/workspaces/acme/authentication/sign-in-methods").bodyAsText()

            // The whole point of collapsing configuration behind a click: an index that hides
            // whether a provider is working is worse than the long form it replaced.
            assertContains(body, EnglishStrings.recentFailures(2))
        }

    @Test
    fun `the catalog reads a healthy provider without a failure badge`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            seedOriana()

            val body = authed.get("/admin/workspaces/acme/authentication/sign-in-methods").bodyAsText()

            assertFalse("recent failure" in body, "No failures means no alarm, got: $body")
        }

    @Test
    fun `the catalog tells a disabled provider apart from one never configured`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            idpRepo.seed(workspace.id, "oriana", enabled = false)

            val body = authed.get("/admin/workspaces/acme/authentication/sign-in-methods").bodyAsText()

            // One grey badge for both states told the operator a configured-but-off provider had
            // never been set up, which is the opposite of the action it needs.
            assertContains(body, "data-provider=\"oriana\"")
            assertFalse(
                EnglishStrings.IDP_STATUS_NOT_CONFIGURED in body,
                "A stored provider has been configured, whatever its switch says",
            )
        }

    @Test
    fun `the catalog never renders a client secret or a credential field`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            seedOriana(clientSecret = "s3cr3t-catalog-must-not-show")

            val body = authed.get("/admin/workspaces/acme/authentication/sign-in-methods").bodyAsText()

            assertFalse("s3cr3t-catalog-must-not-show" in body, "A stored secret never reaches the page")
            assertFalse("name=\"clientSecret\"" in body, "Credentials belong on the provider's own page")
        }

    @Test
    fun `the add page carries a callback URL before a provider key exists`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val body = authed.get("/admin/workspaces/acme/settings/identity-providers/new").bodyAsText()

            // Without this the operator registers a guessed redirect URI at the issuer, saves
            // here, then goes back to correct it — the URL is only knowable after it is needed.
            assertContains(body, "$APP_BASE_URL/t/acme/auth/social/provider-key/callback")
            assertContains(body, "data-callback-key-input")
        }

    @Test
    fun `a built-in provider has a page before anything is stored against it`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)

            val response = authed.get("/admin/workspaces/acme/settings/identity-providers/google")

            assertEquals(HttpStatusCode.OK, response.status)
            assertContains(response.bodyAsText(), "$APP_BASE_URL/t/acme/auth/social/google/callback")
        }

    @Test
    fun `a brokered key with nothing stored has no page of its own`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)

            val response = authed.get("/admin/workspaces/acme/settings/identity-providers/never-configured")

            // Unlike the reserved keys, an arbitrary key names nothing until it is saved.
            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals(
                "/admin/workspaces/acme/authentication/sign-in-methods#providers",
                response.headers[HttpHeaders.Location],
            )
        }

    @Test
    fun `the enable switch applies on its own without saving the form`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            seedOriana()

            authed.submitForm(
                url = "/admin/workspaces/acme/settings/identity-providers/oriana/enabled",
                formParameters = Parameters.build { append("enabled", "false") },
            )

            assertEquals(false, storedOriana()?.enabled, "The switch is its own write, not a form field")
        }

    @Test
    fun `the enable switch returns to the page it was pressed on`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            seedOriana()

            val fromDetail =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/identity-providers/oriana/enabled",
                    formParameters = Parameters.build { append("enabled", "false") },
                )
            val fromList =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/identity-providers/oriana/enabled",
                    formParameters =
                        Parameters.build {
                            append("enabled", "true")
                            append("from", "sign-in-methods")
                        },
                )

            assertEquals(
                "/admin/workspaces/acme/settings/identity-providers/oriana",
                fromDetail.headers[HttpHeaders.Location],
            )
            assertEquals(
                "/admin/workspaces/acme/authentication/sign-in-methods?providerSaved=true#providers",
                fromList.headers[HttpHeaders.Location],
            )
            assertEquals(true, storedOriana()?.enabled)
        }

    @Test
    fun `the enable switch leaves the stored secret alone`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            seedOriana(clientSecret = "kept-through-the-toggle")

            authed.submitForm(
                url = "/admin/workspaces/acme/settings/identity-providers/oriana/enabled",
                formParameters = Parameters.build { append("enabled", "false") },
            )

            // The toggle posts no credentials, so a save that treated a missing secret as an
            // empty one would silently clear it.
            assertEquals("kept-through-the-toggle", storedOriana()?.clientSecret)
        }

    @Test
    fun `test discovery reports the endpoints the issuer publishes`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            seedOriana()

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/identity-providers/oriana/test-discovery",
                    formParameters = Parameters.build { },
                )
            val body = response.bodyAsText()

            assertEquals(HttpStatusCode.OK, response.status)
            assertContains(body, "$probeIssuer/authorize")
            assertContains(body, "$probeIssuer/token")
            assertContains(body, "$probeIssuer/jwks")
        }

    @Test
    fun `test discovery reports how many signing keys the issuer publishes`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            seedOriana()

            val body =
                authed
                    .submitForm(
                        url = "/admin/workspaces/acme/settings/identity-providers/oriana/test-discovery",
                        formParameters = Parameters.build { },
                    ).bodyAsText()

            // The fake issuer publishes exactly two usable verification keys. Reaching the key set
            // is the one thing beyond the document itself that discovery genuinely proves.
            assertContains(body, EnglishStrings.IDP_DISCOVERY_KEYS_LABEL)
            assertContains(body, "2")
        }

    @Test
    fun `test discovery leaves the stored provider exactly as it was`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            val before = seedOriana(jitEnabled = true, jitAllowedDomains = listOf("acme.example"))

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/identity-providers/oriana/test-discovery",
                    formParameters = Parameters.build { },
                )

            // Status and row together: a 404 would also leave the row alone, so the equality
            // assertion only means something once the route is known to have run.
            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals(before, storedOriana(), "A discovery test is a read — it must write nothing")
            assertEquals(1, idpRepo.findAllByTenant(workspace.id).size)
        }

    @Test
    fun `test discovery names the redirect URI it did not verify`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            seedOriana()

            val body =
                authed
                    .submitForm(
                        url = "/admin/workspaces/acme/settings/identity-providers/oriana/test-discovery",
                        formParameters = Parameters.build { },
                    ).bodyAsText()

            // A tick that quietly means "half of it is fine" converts uncertainty into false
            // confidence. The panel has to name the half it could not see, and show the URL the
            // operator must register for that half to hold.
            assertContains(body, EnglishStrings.IDP_DISCOVERY_NOT_VERIFIED_TITLE)
            assertContains(body, EnglishStrings.IDP_DISCOVERY_NOT_VERIFIED_REDIRECT)
            assertContains(body, "$APP_BASE_URL/t/acme/auth/social/oriana/callback")
        }

    @Test
    fun `test discovery never renders the stored client secret`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            seedOriana(clientSecret = "s3cr3t-oriana-probe-secret")

            val body =
                authed
                    .submitForm(
                        url = "/admin/workspaces/acme/settings/identity-providers/oriana/test-discovery",
                        formParameters = Parameters.build { },
                    ).bodyAsText()

            assertFalse("s3cr3t-oriana-probe-secret" in body, "A discovery test must not echo a secret back")
        }

    @Test
    fun `test discovery says why an issuer could not be reached`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            idpRepo.add(
                IdentityProvider(
                    tenantId = workspace.id,
                    provider = ProviderKey.of("oriana")!!,
                    clientId = "oriana-client-id",
                    clientSecret = "oriana-stored-secret",
                    kind = ProviderKind.OIDC,
                    issuer = "https://unreachable.example",
                ),
            )

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/identity-providers/oriana/test-discovery",
                    formParameters = Parameters.build { },
                )
            val body = response.bodyAsText()

            assertEquals(HttpStatusCode.OK, response.status)
            assertContains(body, EnglishStrings.IDP_DISCOVERY_FAILED_TITLE)
            assertContains(body, "https://unreachable.example")
        }

    @Test
    fun `the callback URL on a provider card is the one the login flow sends`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            // The flow builds its redirect_uri from the deployment's base URL. A workspace whose
            // issuerUrl says something else must not change what the operator is told to register,
            // or setup is broken by the page that was meant to guide it.
            tenantRepo.update(workspace.copy(issuerUrl = "https://issuer.acme.example"))
            seedOriana()

            val body = authed.get("/admin/workspaces/acme/settings/identity-providers/oriana").bodyAsText()

            assertContains(body, "$APP_BASE_URL/t/acme/auth/social/oriana/callback")
            assertFalse(
                "https://issuer.acme.example/t/acme/auth/social/oriana/callback" in body,
                "The callback URL must come from the base URL the login flow uses, not from issuerUrl",
            )
        }

    @Test
    fun `a provider with no allowed domains says no account is created automatically`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            seedOriana(jitEnabled = true, jitAllowedDomains = emptyList())

            val body = authed.get("/admin/workspaces/acme/settings/identity-providers/oriana").bodyAsText()

            // Empty means the feature is off. An empty box reads as "not configured yet", which is
            // the opposite meaning, and nothing on the page tells the two apart.
            assertContains(body, EnglishStrings.IDP_JIT_DOMAINS_EMPTY)
        }

    @Test
    fun `the allowed domains a provider already has are rendered as chips`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            seedOriana(jitEnabled = true, jitAllowedDomains = listOf("acme.example", "acme.test"))

            val body = authed.get("/admin/workspaces/acme/settings/identity-providers/oriana").bodyAsText()

            assertContains(body, "value=\"acme.example\"")
            assertContains(body, "value=\"acme.test\"")
            assertFalse(EnglishStrings.IDP_JIT_DOMAINS_EMPTY in body, "A populated list is not the off-state")
        }

    @Test
    fun `a built-in provider card carries the just-in-time controls`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed = createClient { install(HttpCookies) }
            login(authed)
            idpRepo.seed(workspace.id, "google")

            val body = authed.get("/admin/workspaces/acme/settings/identity-providers/google").bodyAsText()

            // The gate reads jitEnabled off the row whatever the provider kind is, so a Google
            // workspace needs the same two controls an OIDC one does.
            assertContains(body, "name=\"jitEnabled\"")
            assertContains(body, "name=\"$JIT_DOMAIN_TO_ADD_FIELD\"")
        }

    @Test
    fun `saving switches just-in-time provisioning on for the provider`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            seedOriana()

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/identity-providers/oriana",
                    formParameters =
                        Parameters.build {
                            append("clientId", "oriana-client-id")
                            append("issuer", probeIssuer)
                            append("kind", "oidc")
                            append("enabled", "true")
                            append("jitEnabled", "true")
                        },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            assertTrue(storedOriana()?.jitEnabled == true, "The toggle must reach the stored row")
        }

    @Test
    fun `a domain entered with capitals and spaces is stored normalised`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            seedOriana(jitEnabled = true)

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/identity-providers/oriana",
                    formParameters =
                        Parameters.build {
                            append("clientId", "oriana-client-id")
                            append("issuer", probeIssuer)
                            append("kind", "oidc")
                            append("enabled", "true")
                            append("jitEnabled", "true")
                            append(JIT_DOMAIN_TO_ADD_FIELD, "  ACME.Example  ")
                        },
                )

            assertEquals(HttpStatusCode.Found, response.status)
            // The service already trims, lower-cases and de-duplicates. What the operator typed and
            // what the chip shows back have to be the same string, so the form must not normalise
            // differently — or not at all.
            assertEquals(listOf("acme.example"), storedOriana()?.jitAllowedDomains)
        }

    @Test
    fun `a domain left ticked survives a save that adds another`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            seedOriana(jitEnabled = true, jitAllowedDomains = listOf("acme.example"))

            authed.submitForm(
                url = "/admin/workspaces/acme/settings/identity-providers/oriana",
                formParameters =
                    Parameters.build {
                        append("clientId", "oriana-client-id")
                        append("issuer", probeIssuer)
                        append("kind", "oidc")
                        append("enabled", "true")
                        append("jitEnabled", "true")
                        append(JIT_DOMAINS_FIELD, "acme.example")
                        append(JIT_DOMAIN_TO_ADD_FIELD, "acme.test")
                    },
            )

            assertEquals(listOf("acme.example", "acme.test"), storedOriana()?.jitAllowedDomains)
        }

    @Test
    fun `a domain unticked before saving is removed from the list`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            seedOriana(jitEnabled = true, jitAllowedDomains = listOf("acme.example", "contractor.example"))

            authed.submitForm(
                url = "/admin/workspaces/acme/settings/identity-providers/oriana",
                formParameters =
                    Parameters.build {
                        append("clientId", "oriana-client-id")
                        append("issuer", probeIssuer)
                        append("kind", "oidc")
                        append("enabled", "true")
                        append("jitEnabled", "true")
                        append(JIT_DOMAINS_FIELD, "acme.example")
                    },
            )

            // An unticked chip is a removal. Preserving what the row already had would make the
            // control unable to express the one state that matters most — the empty list.
            assertEquals(listOf("acme.example"), storedOriana()?.jitAllowedDomains)
        }

    @Test
    fun `a domain that is not a domain is refused and the stored list is unchanged`() =
        testApplication {
            application { installTestAppWithIdpRepo() }
            val authed =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            login(authed)
            seedOriana(jitEnabled = true, jitAllowedDomains = listOf("acme.example"))

            val response =
                authed.submitForm(
                    url = "/admin/workspaces/acme/settings/identity-providers/oriana",
                    formParameters =
                        Parameters.build {
                            append("clientId", "oriana-client-id")
                            append("issuer", probeIssuer)
                            append("kind", "oidc")
                            append("enabled", "true")
                            append("jitEnabled", "true")
                            append(JIT_DOMAIN_TO_ADD_FIELD, "someone@acme.example")
                        },
                )

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(response.bodyAsText(), "someone@acme.example")
            assertEquals(listOf("acme.example"), storedOriana()?.jitAllowedDomains)
        }

    private companion object {
        /** The deployment base URL the login flow builds its redirect_uri from. */
        const val APP_BASE_URL = "https://kotauth.example"
        const val JIT_DOMAINS_FIELD = "jitAllowedDomains"
        const val JIT_DOMAIN_TO_ADD_FIELD = "jitAllowedDomainToAdd"
    }
}
