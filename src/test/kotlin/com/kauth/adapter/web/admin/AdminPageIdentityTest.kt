package com.kauth.adapter.web.admin

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Every admin page takes its width from `pageBody()` and its breadcrumb and heading from
 * `adminPage()` (or `pageHeader()` on top-level pages with no trail).
 *
 * Hand-written copies drift: sixteen of thirty-seven pages once said "New Role" in the trail and
 * "Create Role" in the heading, and widths were set per page with literals. Reading the source
 * rather than rendering is deliberate: rendering every page would mean constructing every page's
 * arguments, which is far more code than the property is worth.
 */
class AdminPageIdentityTest {
    private fun adminViewSources(): Map<String, String> {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "src/main/kotlin/com/kauth/adapter/web/admin")
            if (candidate.isDirectory) {
                return candidate
                    .listFiles()
                    .orEmpty()
                    .filter { it.extension == "kt" && it.name != "AdminComponents.kt" }
                    .associate { it.name to it.readText() }
            }
            dir = dir.parentFile
        }
        error("could not locate the admin view directory")
    }

    private fun offenders(pattern: Regex): Map<String, Int> =
        adminViewSources()
            .mapValues { (_, source) -> pattern.findAll(source).count() }
            .filterValues { it > 0 }

    @Test
    fun `no page renders its own breadcrumb`() {
        val found = offenders(Regex("""\bbreadcrumb\("""))
        assertTrue(found.isEmpty(), "use adminPage(), which renders trail and heading from one title: $found")
    }

    @Test
    fun `no page hand-writes a page header`() {
        val found = offenders(Regex("""div\((classes\s*=\s*)?"page-header["\s]"""))
        assertTrue(found.isEmpty(), "use adminPage() or pageHeader(): $found")
    }

    @Test
    fun `no page sets its own content width`() {
        val found = offenders(Regex("""div\((classes\s*=\s*)?"content-inner"""))
        assertTrue(found.isEmpty(), "use pageBody(PageKind.WIDE or PageKind.FORM): $found")
    }
}
