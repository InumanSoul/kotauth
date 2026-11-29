package com.kauth.infrastructure

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.port.TranslationPort
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText

class BundleTranslation(
    bundleDir: Path,
    private val fallback: TranslationPort = EnglishOnlyTranslation(),
) : TranslationPort {
    private val log = LoggerFactory.getLogger(BundleTranslation::class.java)

    private val bundles: Map<String, Map<String, String>> = loadBundles(bundleDir)

    override val availableLocales: Set<String> = bundles.keys + setOf("en")

    override fun t(
        key: String,
        locale: String,
        vararg args: Any?,
    ): String {
        val template = bundles[locale]?.get(key) ?: return fallback.t(key, "en", *args)
        return substitute(template, args)
    }

    /** Locale to the [required] keys its bundle lacks, sorted; complete locales are left out. */
    fun missingKeys(required: Set<String>): Map<String, List<String>> =
        bundles
            .mapValues { (_, bundle) -> (required - bundle.keys).sorted() }
            .filterValues { it.isNotEmpty() }

    /** Logs one warning per loaded locale that lacks any of [required]. Never fails startup. */
    fun warnMissing(
        required: Set<String>,
        scope: String,
    ) {
        missingKeys(required).forEach { (locale, keys) -> log.warn(gapSummary(locale, keys, scope)) }
    }

    companion object {
        private const val GAP_EXAMPLES = 10

        fun gapSummary(
            locale: String,
            missing: List<String>,
            scope: String,
        ): String {
            val examples = missing.take(GAP_EXAMPLES).joinToString(", ")
            val more = if (missing.size > GAP_EXAMPLES) ", …" else ""
            return "i18n: $locale is missing ${missing.size} keys used on $scope ($examples$more)"
        }
    }

    private fun loadBundles(dir: Path): Map<String, Map<String, String>> {
        if (!Files.isDirectory(dir)) {
            log.warn(
                "KAUTH_I18N_BUNDLE_DIR={} is not a directory — falling back to English only",
                dir,
            )
            return emptyMap()
        }
        val files =
            Files.list(dir).use { stream ->
                stream
                    .filter { Files.isRegularFile(it) && it.extension.equals("json", ignoreCase = true) }
                    .toList()
            }
        return files
            .mapNotNull { path ->
                val locale = path.nameWithoutExtension.lowercase()
                if (locale == "en") {
                    log.warn(
                        "Ignoring {}: English is baked into the JAR and cannot be overridden via bundle dir",
                        path,
                    )
                    null
                } else {
                    parseBundle(path)?.let { locale to it }
                }
            }.toMap()
    }

    private fun parseBundle(path: Path): Map<String, String>? =
        try {
            val obj = Json.parseToJsonElement(path.readText(Charsets.UTF_8)).jsonObject
            obj
                .mapValues { (key, value) ->
                    val primitive = value as? JsonPrimitive ?: error("non-string value for key '$key'")
                    require(primitive.isString) { "non-string value for key '$key'" }
                    primitive.content
                }.also { map ->
                    val englishKnown = EnglishStrings.byKey.keys
                    val unknown = map.keys - englishKnown
                    if (unknown.isNotEmpty()) {
                        log.info(
                            "Bundle {} contains {} key(s) not present in EnglishStrings — they will be returned " +
                                "if requested but have no English fallback. Examples: {}",
                            path.fileName,
                            unknown.size,
                            unknown.take(5),
                        )
                    }
                }
        } catch (e: Exception) {
            log.warn("Failed to parse i18n bundle {}: {}", path, e.message, e)
            null
        }

    private fun substitute(
        template: String,
        args: Array<out Any?>,
    ): String {
        if (args.isEmpty()) return template
        return args.foldIndexed(template) { index, acc, value ->
            acc.replace("{$index}", value?.toString() ?: "")
        }
    }
}
