package com.fauxx.service

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * No notification text is written into the code: every title, text, action and channel name
 * comes from string resources, so it is translated. The end-to-end test found them all in
 * English.
 */
class NotificationTextSourceTest {

    private val literalText = listOf(
        Regex("""setContentTitle\(\s*"""") to "setContentTitle",
        Regex("""setContentText\(\s*"""") to "setContentText",
        Regex("""bigText\(\s*"""") to "bigText",
        Regex("""addAction\([^,()]*,\s*"""") to "addAction",
        Regex("""NotificationChannel\(\s*[^,()]*,\s*"""") to "NotificationChannel name",
        Regex("""\bdescription\s*=\s*"""") to "channel description",
        Regex("""Toast\.makeText\([^,()]*,\s*"""") to "Toast",
    )

    @Test
    fun `notification and toast text comes from resources`() {
        val root = File("src/main/java/com/fauxx")
        assertTrue("run from the app module: ${root.absolutePath}", root.isDirectory)
        val offenders = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file ->
                file.readLines().withIndex().flatMap { (index, line) ->
                    literalText.filter { (pattern, _) -> pattern.containsMatchIn(line) }
                        .map { (_, what) -> "${file.relativeTo(root)}:${index + 1} $what: ${line.trim()}" }
                }
            }
            .toList()
        assertTrue("Literal user-facing text:\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }
}
