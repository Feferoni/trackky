package se.trackky.display

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Every time the user sees comes from [TimeFormatter]; UI code must not format a time itself. */
class NoHandWrittenTimeFormatTest {
    private val roots = listOf("ui", "widget", "lockscreen", "tile")
    private val forbidden =
        listOf(
            Regex("""ofLocalizedTime"""),
            Regex("""ofLocalizedDateTime"""),
            Regex("""["']([^"']*)(HH|hh|H|h):mm"""),
            Regex("""is24HourFormat"""),
        )

    private fun mainRoot(): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "src/main/kotlin/se/trackky")
            if (candidate.isDirectory) return candidate
            val app = File(dir, "app/src/main/kotlin/se/trackky")
            if (app.isDirectory) return app
            dir = dir.parentFile
        }
        error("source tree not found")
    }

    @Test
    fun uiCode_doesNotFormatTimesItself() {
        val main = mainRoot()
        val files = roots.flatMap { File(main, it).walkTopDown().filter { f -> f.extension == "kt" }.toList() }
        assertTrue("found no UI sources under $main", files.size > 10)
        val offences =
            files.flatMap { f ->
                f.readLines().withIndex().flatMap { (i, line) ->
                    forbidden
                        .filter {
                            it.containsMatchIn(
                                line,
                            )
                        }.map { "${f.relativeTo(main)}:${i + 1}: ${line.trim()}" }
                }
            }
        assertTrue("Use TimeFormatter instead:\n" + offences.joinToString("\n"), offences.isEmpty())
    }
}
