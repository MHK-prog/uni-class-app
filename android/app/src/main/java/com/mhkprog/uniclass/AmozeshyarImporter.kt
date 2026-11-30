package com.mhkprog.uniclass

import android.content.Context
import android.util.Base64
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

object AmozeshyarImporter {
    fun parse(bytes: ByteArray, context: Context? = null): List<Course> {
        if (bytes.take(1024).toByteArray().toString(StandardCharsets.ISO_8859_1).contains("%PDF-")) {
            val appContext = context?.applicationContext
                ?: throw IllegalArgumentException("برای خواندن فایل PDF، برنامه را به‌روز کنید.")
            return parsePdf(bytes, appContext)
        }
        return parseHtmlFile(bytes)
    }

    private fun parseHtmlFile(bytes: ByteArray): List<Course> {
        val html = extractHtml(bytes)
        val document = Jsoup.parse(html)
        val candidates = mutableListOf<Triple<Element, Int, Columns>>()

        for (table in document.select("table")) {
            val rows = table.select("tr")
            for (headerIndex in rows.indices) {
                val headers = cells(rows[headerIndex]).map { normalizeHeader(it) }
                val columns = findColumns(headers)
                if (columns.name >= 0 && columns.teacher >= 0 && columns.schedule >= 0) {
                    candidates += Triple(table, headerIndex, columns)
                    break
                }
            }
        }
        if (candidates.isEmpty()) {
            val table = document.getElementById("panel__3")
            if (table != null && table.select("tr").size > 1) candidates += Triple(table, 0, Columns(4, 11, 14, -1, -1))
        }
        val selected = candidates.firstOrNull { it.first.id() == "panel__3" } ?: candidates.firstOrNull()
            ?: throw IllegalArgumentException("جدول درس‌های آموزشیار در فایل پیدا نشد.")
        val (table, headerIndex, columns) = selected
        val courses = linkedMapOf<String, Course>()
        val rows = table.select("tr")
        for (row in rows.drop(headerIndex + 1)) {
            val values = cells(row)
            if (values.size <= maxOf(columns.name, columns.teacher, columns.schedule)) continue
            val title = values.getOrNull(columns.name).orEmpty().trim().faDigits()
            if (title.isBlank()) continue
            val teacher = values.getOrNull(columns.teacher).orEmpty().trim().faDigits()
            val scheduleText = values.getOrNull(columns.schedule).orEmpty()
            val className = (values.getOrNull(columns.className).orEmpty().takeIf { it.isNotBlank() && it != "-" }
                ?: values.getOrNull(columns.location).orEmpty().takeIf { it.isNotBlank() && it != "-" }.orEmpty()).faDigits()
            val key = normalizeKey(title) + "|" + normalizeKey(teacher)
            val course = courses.getOrPut(key) { Course(title = title, teacher = teacher, className = className) }
            val meetings = parseSchedule(scheduleText)
            val weeks = course.scheduleByWeek.map { it.toMutableList() }.toMutableList()
            meetings.forEachIndexed { week, items -> items.forEach { if (it !in weeks[week]) weeks[week].add(it) } }
            courses[key] = course.copy(className = course.className.ifBlank { className }, scheduleByWeek = weeks)
        }
        if (courses.isEmpty()) throw IllegalArgumentException("در فایل، درس قابل وارد کردنی پیدا نشد.")
        return courses.values.map { course ->
            course.copy(scheduleByWeek = course.scheduleByWeek.map { entries ->
                entries.sortedWith(compareBy<Meeting> { weekDays.indexOf(it.day) }.thenBy { it.start })
            })
        }
    }

    private data class PdfFragment(val page: Int, val x: Float, val y: Float, val text: String)
    private enum class PdfColumn { SCHEDULE, TEACHER, OFFERING, TITLE, COURSE_CODE }
    private data class PdfHeader(val page: Int, val columns: Map<PdfColumn, Float>)
    private data class PdfCourseRow(val page: Int, val y: Float, val code: String)

    private class PositionedTextStripper : PDFTextStripper() {
        val fragments = mutableListOf<PdfFragment>()
        private var pageNumber = 0

        init { sortByPosition = true }

        override fun startPage(page: PDPage) {
            super.startPage(page)
            pageNumber++
        }

        override fun writeString(text: String, textPositions: MutableList<TextPosition>) {
            val value = text.replace(Regex("\\s+"), " ").trim()
            if (value.isBlank() || textPositions.isEmpty()) return
            fragments += PdfFragment(
                pageNumber,
                textPositions.map { it.xDirAdj }.average().toFloat(),
                textPositions.map { it.yDirAdj }.average().toFloat(),
                value
            )
        }
    }

    private fun parsePdf(bytes: ByteArray, context: Context): List<Course> {
        PDFBoxResourceLoader.init(context)
        val stripper = PositionedTextStripper()
        val fragments = PDDocument.load(bytes).use { document -> stripper.getText(document); stripper.fragments.toList() }
        val headers = fragments.groupBy { it.page }.mapNotNull { (page, pageFragments) ->
            fun center(predicate: (String) -> Boolean) = pageFragments.firstOrNull { predicate(normalizeHeader(it.text)) }?.x
            val schedule = center { it.contains("زمانبند") || (it.contains("زمان") && it.contains("کلاس")) }
            val teacher = center { it.contains("ناماستاد") || it.contains("اساتید") }
            val title = center { it.contains("نامدرس") }
            val courseCode = center { it.contains("کددرس") || it.contains("کدرس") }
            if (schedule == null || teacher == null || title == null || courseCode == null) null
            else {
                val offering = center { it.contains("کدارائه") }
                val columns = buildMap {
                    put(PdfColumn.SCHEDULE, schedule)
                    put(PdfColumn.TEACHER, teacher)
                    offering?.let { put(PdfColumn.OFFERING, it) }
                    put(PdfColumn.TITLE, title)
                    put(PdfColumn.COURSE_CODE, courseCode)
                }
                PdfHeader(page, columns)
            }
        }
        if (headers.isEmpty()) {
            throw IllegalArgumentException("در این PDF جدول درس‌های آموزشیار پیدا نشد. فایل باید PDF متنیِ برنامهٔ انتخاب واحد باشد.")
        }

        val courses = linkedMapOf<String, Course>()
        headers.forEach { header ->
            val pageFragments = fragments.filter { it.page == header.page }
            val codeCenter = header.columns.getValue(PdfColumn.COURSE_CODE)
            val anchors = pageFragments.filter { fragment ->
                fragment.x in (codeCenter - 45f)..(codeCenter + 48f) &&
                    normalizeText(fragment.text).trim().matches(Regex("\\d{4,11}"))
            }.map { PdfCourseRow(header.page, it.y, normalizeText(it.text).trim()) }
                .distinctBy { "${it.page}|${"%.1f".format(java.util.Locale.ROOT, it.y)}|${it.code}" }
                .sortedBy { it.y }
            if (anchors.isEmpty()) return@forEach

            anchors.forEachIndexed { index, anchor ->
                val previousGap = (anchor.y - (anchors.getOrNull(index - 1)?.y ?: anchor.y - 32f)).coerceAtLeast(18f)
                val nextGap = ((anchors.getOrNull(index + 1)?.y ?: anchor.y + 32f) - anchor.y).coerceAtLeast(18f)
                val top = anchor.y - previousGap / 2f - 2f
                val bottom = anchor.y + nextGap / 2f + 2f
                val rowFragments = pageFragments.filter { it.y in top..bottom }
                fun field(column: PdfColumn): String {
                    val center = header.columns.getValue(column)
                    return rowFragments.asSequence()
                        .filter { fragment ->
                            val closest = header.columns.minByOrNull { (_, headerX) -> kotlin.math.abs(fragment.x - headerX) }?.key
                            closest == column && kotlin.math.abs(fragment.x - center) <= 100f
                        }
                        .sortedWith(compareBy<PdfFragment> { it.y }.thenBy { it.x })
                        .map { it.text }
                        .filter { normalizeText(it).trim() != anchor.code }
                        .distinct()
                        .joinToString(" ")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                }

                val title = cleanPdfCell(field(PdfColumn.TITLE)).faDigits()
                if (title.isBlank() || normalizeHeader(title) in setOf("نامدرس", "کددرس", "کدرس", "کدارائه")) return@forEachIndexed
                val teacher = cleanPdfCell(field(PdfColumn.TEACHER)).faDigits()
                val scheduleText = field(PdfColumn.SCHEDULE)
                val meetings = parseSchedule(scheduleText)
                val key = normalizeKey(title) + "|" + normalizeKey(teacher)
                val existing = courses[key]
                val base = existing ?: Course(title = title, teacher = teacher)
                val combinedWeeks = base.scheduleByWeek.mapIndexed { week, oldEntries ->
                    (oldEntries + meetings[week]).distinct()
                        .sortedWith(compareBy<Meeting> { weekDays.indexOf(it.day) }.thenBy { it.start })
                }
                courses[key] = base.copy(
                    teacher = base.teacher.ifBlank { teacher },
                    scheduleByWeek = combinedWeeks
                )
            }
        }
        if (courses.isEmpty()) {
            throw IllegalArgumentException("متن PDF پیدا شد، اما ردیف قابل‌شناساییِ درس در آن نبود. اگر فایل اسکن‌شده است، نسخهٔ متنی را ذخیره کنید.")
        }
        return courses.values.toList()
    }

    private fun cleanPdfCell(value: String): String = value
        .replace(Regex("[\\u0000-\\u001f]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim(' ', '-', '–', '—', '…', '.')

    private data class Columns(val name: Int, val teacher: Int, val schedule: Int, val className: Int, val location: Int)

    private fun cells(row: Element): List<String> = row.children().filter { it.tagName() == "td" || it.tagName() == "th" }.map { cell ->
        cell.select("br").append(" ")
        cell.text().replace(Regex("\\s+"), " ").trim()
    }

    private fun findColumns(headers: List<String>): Columns {
        fun index(predicate: (String) -> Boolean) = headers.indexOfFirst(predicate)
        val name = index { it.contains("نامدرس") }
        val teacher = index { it.contains("ناماستاد") || it.contains("اساتید") }
        val schedule = index { it.contains("زمان") && (it.contains("برگزاری") || it.contains("کلاس")) }
        val className = index { it.contains("نامکلاس") || it.contains("شمارهکلاس") }
        val location = index { it.contains("مکان") && it.contains("برگزاری") }
        return Columns(name, teacher, schedule, className, location)
    }

    private fun normalizeHeader(value: String): String = normalizeText(value).replace(Regex("[\\s:()（）\\-–—_]+"), "")

    private fun parseSchedule(raw: String): List<List<Meeting>> {
        val text = normalizeText(raw)
        val markers = Regex("هفته\\s*(فرد|زوج)").findAll(text).toList()
        val segments = mutableListOf<Pair<Int?, String>>()
        if (markers.isEmpty()) segments += null to text
        else {
            val first = markers.first()
            if (text.substring(0, first.range.first).isNotBlank()) segments += null to text.substring(0, first.range.first)
            markers.forEachIndexed { index, marker ->
                val end = markers.getOrNull(index + 1)?.range?.first ?: text.length
                segments += (if (marker.groupValues[1] == "فرد") 0 else 1) to text.substring(marker.range.last + 1, end)
            }
        }
        val result = listOf(mutableListOf<Meeting>(), mutableListOf())
        val dayPattern = Regex("یک\\s*شنبه|دو\\s*شنبه|سه\\s*شنبه|چهار\\s*شنبه|پنج\\s*شنبه|جمعه|شنبه")
        val timePattern = Regex("(\\d{1,2})\\s*[:٫.]\\s*(\\d{2})\\s*(?:تا|الی|[-–—])\\s*(\\d{1,2})\\s*[:٫.]\\s*(\\d{2})")
        val dayMap = mapOf(
            "شنبه" to "شنبه", "یکشنبه" to "یکشنبه", "دوشنبه" to "دوشنبه", "سهشنبه" to "سه‌شنبه",
            "چهارشنبه" to "چهارشنبه", "پنجشنبه" to "پنجشنبه", "جمعه" to "جمعه"
        )
        segments.forEach { (parity, segment) ->
            val dayMatches = dayPattern.findAll(segment).toList()
            val ranges = timePattern.findAll(segment).toList()
            var cursor = 0
            var previousDays = emptySet<String>()
            ranges.forEach { range ->
                val between = dayMatches.filter { it.range.first >= cursor && it.range.first < range.range.first }
                val candidates = if (between.isNotEmpty()) between else if (previousDays.isNotEmpty()) emptyList() else dayMatches.filter { it.range.first < range.range.first }
                if (between.isNotEmpty()) previousDays = between.mapNotNull { match -> dayMap[match.value.replace(Regex("\\s+"), "")] }.toSet()
                val days = if (candidates.isNotEmpty()) candidates.mapNotNull { dayMap[it.value.replace(Regex("\\s+"), "")] }.toSet() else previousDays
                cursor = range.range.last + 1
                val start = "${range.groupValues[1].toInt().toString().padStart(2, '0')}:${range.groupValues[2]}"
                val end = "${range.groupValues[3].toInt().toString().padStart(2, '0')}:${range.groupValues[4]}"
                if (start >= end || days.isEmpty()) return@forEach
                val targets = if (parity == null) listOf(0, 1) else listOf(parity)
                targets.forEach { week -> days.forEach { day -> result[week].add(Meeting(day, start, end)) } }
            }
        }
        return result.map { it.distinct() }
    }

    private fun normalizeText(raw: String): String = raw
        .replace(Regex("[۰-۹٠-٩]")) { match ->
            val digit = match.value[0].code
            ((if (digit in 0x06F0..0x06F9) digit - 0x06F0 else digit - 0x0660) + '0'.code).toChar().toString()
        }
        .replace('ي', 'ی').replace('ك', 'ک').replace("‌", "")
        .replace(Regex("[\\u064B-\\u065F\\u0670\\u200F]"), "")
        .replace('\u00a0', ' ').replace(Regex("\\s+"), " ").trim()

    private fun normalizeKey(value: String): String = normalizeText(value).lowercase().replace(Regex("[^a-z0-9\\u0600-\\u06ff]"), "")

    private fun extractHtml(bytes: ByteArray): String {
        val raw = String(bytes, StandardCharsets.ISO_8859_1)
        val boundary = Regex("boundary\\s*=\\s*(?:\"([^\"]+)\"|'([^']+)'|([^;\\s\\r\\n]+))", RegexOption.IGNORE_CASE)
            .find(raw.take(8192))?.groupValues?.drop(1)?.firstOrNull(String::isNotBlank)
        val parts = if (boundary.isNullOrBlank()) listOf(raw) else raw.split("--$boundary")
        for (part in parts) {
            val separator = part.indexOf("\r\n\r\n").takeIf { it >= 0 } ?: part.indexOf("\n\n").takeIf { it >= 0 } ?: continue
            val separatorSize = if (part.startsWith("\r\n\r\n", separator)) 4 else 2
            val headers = part.substring(0, separator)
            var body = part.substring(separator + separatorSize).replace(Regex("\\r?\\n--?\\s*$"), "")
            val htmlPart = Regex("content-type\\s*:\\s*text/html", RegexOption.IGNORE_CASE).containsMatchIn(headers) ||
                Regex("<html[\\s>]|<table[\\s>]").containsMatchIn(body)
            if (!htmlPart) continue
            val transfer = Regex("content-transfer-encoding\\s*:\\s*([^\\s;]+)", RegexOption.IGNORE_CASE).find(headers)?.groupValues?.get(1)?.lowercase()
            val charsetName = Regex("charset\\s*=\\s*\"?([^;\\s\"\\r\\n]+)", RegexOption.IGNORE_CASE).find(headers)?.groupValues?.get(1)
            val decoded = decodePart(body, transfer)
            val charset = runCatching { Charset.forName(charsetName ?: "UTF-8") }.getOrDefault(StandardCharsets.UTF_8)
            val text = String(decoded, charset)
            if (Regex("<html[\\s>]|<table[\\s>]").containsMatchIn(text)) return text
        }
        val utf8 = String(bytes, StandardCharsets.UTF_8)
        if (Regex("<html[\\s>]|<table[\\s>]").containsMatchIn(utf8)) return utf8
        throw IllegalArgumentException("بخش HTML در فایل پیدا نشد؛ فایل MHT آموزشیار را دوباره ذخیره کنید.")
    }

    private fun decodePart(body: String, transfer: String?): ByteArray = when (transfer) {
        "base64" -> runCatching { Base64.decode(body.filterNot(Char::isWhitespace), Base64.DEFAULT) }.getOrDefault(body.toByteArray(StandardCharsets.ISO_8859_1))
        "quoted-printable" -> {
            val compact = body.replace(Regex("=\\r?\\n"), "")
            val output = ArrayList<Byte>(compact.length)
            var index = 0
            while (index < compact.length) {
                if (compact[index] == '=' && index + 2 < compact.length) {
                    val hex = compact.substring(index + 1, index + 3).toIntOrNull(16)
                    if (hex != null) { output.add(hex.toByte()); index += 3; continue }
                }
                output.add(compact[index].code.toByte()); index++
            }
            output.toByteArray()
        }
        else -> body.toByteArray(StandardCharsets.ISO_8859_1)
    }
}
