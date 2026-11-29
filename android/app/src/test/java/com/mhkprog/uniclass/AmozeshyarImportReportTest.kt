package com.mhkprog.uniclass

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AmozeshyarImportReportTest {
    @Test
    fun reportResultsForLocalAmozeshyarFiles() {
        val directoryPath = System.getProperty("eclass.import.fixtures.dir").orEmpty()
        assumeTrue("Pass -PeclassImportFixturesDir to run the local-file report", directoryPath.isNotBlank())
        val directory = File(directoryPath)
        assertTrue("Fixture directory does not exist: $directoryPath", directory.isDirectory)
        val files = directory.listFiles { file ->
            file.isFile && file.extension.lowercase() in setOf("pdf", "mht", "mhtml")
        }.orEmpty().sortedBy { it.name.lowercase() }
        assertTrue("No PDF, MHT, or MHTML files found in $directoryPath", files.isNotEmpty())

        val context = ApplicationProvider.getApplicationContext<Context>()
        val results = files.map { file ->
            runCatching {
                val courses = AmozeshyarImporter.parse(file.readBytes(), context)
                val meetings = courses.sumOf { course -> course.scheduleByWeek.sumOf { it.size } }
                val coursesWithoutTime = courses.count { course -> course.scheduleByWeek.all { it.isEmpty() } }
                ImportFileResult(file.name, true, courses.size, meetings, coursesWithoutTime, "")
            }.getOrElse { error ->
                ImportFileResult(file.name, false, 0, 0, 0, error.message ?: error.javaClass.simpleName)
            }
        }

        val reportPath = System.getProperty("eclass.import.report.path").orEmpty()
            .ifBlank { File("build/reports/uniclass-amozeshyar-import-report.json").absolutePath }
        val report = File(reportPath)
        report.parentFile?.mkdirs()
        report.writeText(results.toJson(), StandardCharsets.UTF_8)
        results.forEach { result ->
            val status = if (result.success) "OK" else "PROBLEM"
            println("IMPORT_RESULT|${result.fileName}|$status|courses=${result.courseCount}|meetings=${result.meetingCount}|coursesWithoutTime=${result.coursesWithoutTime}|${result.message}")
        }
        println("Import report written to: ${report.absolutePath}")
    }
}

private data class ImportFileResult(
    val fileName: String,
    val success: Boolean,
    val courseCount: Int,
    val meetingCount: Int,
    val coursesWithoutTime: Int,
    val message: String
)

private fun List<ImportFileResult>.toJson(): String = joinToString(",\n", "[\n", "\n]\n") { result ->
    """  {"file": ${jsonString(result.fileName)}, "success": ${result.success}, "courses": ${result.courseCount}, "meetings": ${result.meetingCount}, "coursesWithoutTime": ${result.coursesWithoutTime}, "message": ${jsonString(result.message)}}"""
}

private fun jsonString(value: String): String = "\"" + value
    .replace("\\", "\\\\")
    .replace("\"", "\\\"")
    .replace("\r", "\\r")
    .replace("\n", "\\n") + "\""
