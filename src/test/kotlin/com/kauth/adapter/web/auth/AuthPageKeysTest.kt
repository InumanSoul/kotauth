package com.kauth.adapter.web.auth

import com.kauth.adapter.web.EnglishStrings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** Keeps the auth-page key list in step with the pages, and the sample Spanish bundle in step with the list. */
class AuthPageKeysTest {
    private val authSources = File("src/main/kotlin/com/kauth/adapter/web/auth")
    private val keyCall = Regex("""\bt\("([A-Z0-9_]+)"""")

    @Test
    fun `every key the auth pages translate is listed in AuthPageKeys`() {
        val found =
            authSources
                .listFiles { f -> f.extension == "kt" }!!
                .flatMap { keyCall.findAll(it.readText()).map { m -> m.groupValues[1] } }
                .toSet()

        val unlisted = found - AuthPageKeys.all
        assertTrue(unlisted.isEmpty(), "Add these to AuthPageKeys: ${unlisted.sorted()}")
    }

    @Test
    fun `every AuthPageKeys key exists in EnglishStrings`() {
        val unknown = AuthPageKeys.all - EnglishStrings.byKey.keys
        assertTrue(unknown.isEmpty(), "Not in EnglishStrings: ${unknown.sorted()}")
    }

    @Test
    fun `sample es json covers every auth page key`() {
        val es = Json.parseToJsonElement(File("docs/i18n/es.json").readText()).jsonObject.keys

        val missing = AuthPageKeys.all - es
        assertTrue(missing.isEmpty(), "docs/i18n/es.json is missing ${missing.size}: ${missing.sorted()}")
    }
}
