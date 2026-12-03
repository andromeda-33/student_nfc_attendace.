package com.tapattend.nfc.data

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ExportFormat(val displayName: String, val extension: String, val mimeType: String) {
    EXCEL("Excel Spreadsheet (.xls)", "xls", "application/vnd.ms-excel"),
    PDF("PDF Document (.pdf)", "pdf", "application/pdf"),
    WORD("Microsoft Word (.doc)", "doc", "application/msword"),
    CSV("Standard CSV (.csv)", "csv", "text/csv")
}

data class CourseSheetGroup(
    val courseName: String,
    val records: List<AttendanceRecord>
)

data class SavedDownloadResult(
    val displayName: String,
    val displayLocation: String,
    val contentUri: Uri?,
    val cacheFile: File
)

object SheetExporter {

    /**
     * Strictly splits records into single-course groups so each printed/exported sheet
     * contains students of ONLY ONE course (even for Common Units).
     */
    fun getCourseGroups(
        session: AttendanceSession,
        records: List<AttendanceRecord>
    ): List<CourseSheetGroup> {
        val grouped = linkedMapOf<String, MutableList<AttendanceRecord>>()

        session.allowedCourses.forEach { course ->
            val trimmed = course.trim()
            if (trimmed.isNotEmpty()) {
                grouped.putIfAbsent(trimmed, mutableListOf())
            }
        }

        records.forEach { record ->
            val key = record.studentCourse.trim().ifBlank {
                session.allowedCourses.firstOrNull() ?: "General Programme"
            }
            val existingKey = grouped.keys.find {
                CourseMatcher.isCourseMatch(it, key)
            } ?: key
            grouped.getOrPut(existingKey) { mutableListOf() }.add(record)
        }

        if (grouped.isEmpty()) {
            grouped["General Programme"] = records.toMutableList()
        }

        return grouped.entries.map { (courseName, courseRecords) ->
            CourseSheetGroup(courseName = courseName, records = courseRecords)
        }
    }

    private fun safeSlug(text: String): String {
        return text.replace(Regex("[^a-zA-Z0-9]+"), "_").trim('_').take(36).ifBlank { "Course" }
    }

    private fun escapeHtml(value: String): String {
        return value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
    }

    private fun buildWordLogoMarkup(context: Context, session: AttendanceSession, uni: KenyanUniversity): String {
        val customDataUri = SchoolLogoStore.getLogoDataUri(context, session.universityId, session.universityName)
        return if (!customDataUri.isNullOrBlank()) {
            """<img src="$customDataUri" width="56" height="56" style="object-fit:contain;" />"""
        } else {
            KenyanUniversities.buildCrestSvg(uni, 56)
        }
    }

    private fun drawLogoOrCrestOnPdfCanvas(
        canvas: android.graphics.Canvas,
        context: Context,
        session: AttendanceSession,
        uni: KenyanUniversity,
        left: Float,
        top: Float,
        size: Float
    ) {
        val customBitmap = SchoolLogoStore.getLogoBitmap(context, session.universityId, session.universityName)
        if (customBitmap != null && !customBitmap.isRecycled && customBitmap.width > 0 && customBitmap.height > 0) {
            val aspect = customBitmap.width.toFloat() / customBitmap.height.toFloat()
            val targetW: Float
            val targetH: Float
            if (aspect >= 1f) {
                targetW = size
                targetH = size / aspect
            } else {
                targetH = size
                targetW = size * aspect
            }
            val dx = left + (size - targetW) / 2f
            val dy = top + (size - targetH) / 2f
            val destRect = RectF(dx, dy, dx + targetW, dy + targetH)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(customBitmap, null, destRect, paint)
            return
        }

        // Vector Crest fallback scaled cleanly into [left, top, left+size, top+size]
        val uniPrimaryColor = (0xFF000000L or (uni.primaryColorHex and 0xFFFFFFL)).toInt()
        val uniAccentColor = (0xFF000000L or (uni.accentColorHex and 0xFFFFFFL)).toInt()
        val crestFillPaint = Paint().apply {
            color = uniPrimaryColor
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        val crestStrokePaint = Paint().apply {
            color = uniAccentColor
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            isAntiAlias = true
        }
        val crestAccentPaint = Paint().apply {
            color = uniAccentColor
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        val crestSecondaryPaint = Paint().apply {
            color = (0xFF000000L or (uni.secondaryColorHex and 0xFFFFFFL)).toInt()
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        val crestWhitePaint = Paint().apply {
            color = Color.WHITE
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        val crestBannerTextPaint = Paint().apply {
            color = Color.rgb(15, 23, 42)
            textSize = if (uni.shortName.length > 4) 6.5f else 7.8f
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
            isAntiAlias = true
        }

        canvas.save()
        canvas.translate(left - 40f, top - 26f)
        val scale = size / 50f
        if (scale != 1f) {
            canvas.scale(scale, scale, 40f, 26f)
        }

        val shieldPath = Path().apply {
            moveTo(62f, 26f)
            lineTo(84f, 33f)
            lineTo(84f, 52f)
            quadTo(84f, 67f, 62f, 76f)
            quadTo(40f, 67f, 40f, 52f)
            lineTo(40f, 33f)
            close()
        }
        canvas.drawPath(shieldPath, crestFillPaint)
        canvas.drawPath(shieldPath, crestStrokePaint)

        if (uni.id == "dekut") {
            canvas.drawCircle(62f, 39f, 4.5f, crestAccentPaint)
            val peaksPath = Path().apply {
                moveTo(45f, 51f)
                lineTo(55f, 39f)
                lineTo(61f, 45f)
                lineTo(68f, 38f)
                lineTo(79f, 51f)
                close()
            }
            canvas.drawPath(peaksPath, crestWhitePaint)

            canvas.save()
            canvas.translate(62f, 55.5f)
            for (angle in listOf(0f, 45f, 90f, 135f)) {
                canvas.save()
                canvas.rotate(angle)
                canvas.drawRect(-1.5f, -7.2f, 1.5f, 7.2f, crestAccentPaint)
                canvas.restore()
            }
            canvas.drawCircle(0f, 0f, 5.2f, crestSecondaryPaint)
            canvas.drawCircle(0f, 0f, 2.1f, crestWhitePaint)
            canvas.restore()
        } else {
            canvas.drawCircle(62f, 36f, 2.5f, crestAccentPaint)
            val bookPath = Path().apply {
                moveTo(50f, 44f)
                quadTo(56f, 41f, 62f, 44f)
                quadTo(68f, 41f, 74f, 44f)
                lineTo(74f, 53f)
                quadTo(68f, 50f, 62f, 53f)
                quadTo(56f, 50f, 50f, 53f)
                close()
            }
            canvas.drawPath(bookPath, crestWhitePaint)
            canvas.drawLine(62f, 44f, 62f, 53f, crestFillPaint)
        }

        canvas.drawRect(44f, 63.5f, 80f, 73f, crestAccentPaint)
        canvas.drawText(uni.shortName.take(6).uppercase(), 62f, 70.8f, crestBannerTextPaint)
        canvas.restore()
    }

    /**
     * Unified dispatcher: when session.isMultiSession(), generates consolidated single-sheet
     * multi-week attendance matrices (1 sheet per course with all weeks in columns).
     */
    fun exportMultiCourseCsv(
        context: Context,
        session: AttendanceSession,
        records: List<AttendanceRecord>,
        courseFilter: String? = null
    ): List<File> {
        if (session.isMultiSession()) {
            return exportMultiWeekCsv(context, session, records, courseFilter)
        }

        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val groups = getCourseGroups(session, records)
        val uni = KenyanUniversities.getById(session.universityId)

        return groups.map { group ->
            val filename = "${safeSlug(session.courseCode)}_${safeSlug(group.courseName)}_Attendance.csv"
            val file = File(exportDir, filename)

            FileWriter(file).use { writer ->
                writer.append("${escapeCsv(session.universityName.ifBlank { uni.name })}\n")
                writer.append("${escapeCsv(session.department)}\n")
                writer.append("Course / Programme,${escapeCsv(group.courseName)}\n")
                writer.append("Session Title,${escapeCsv(session.title)}\n")
                writer.append("Course Code,${escapeCsv(session.courseCode)}\n")
                writer.append("Session Type,${escapeCsv(session.sessionType.displayName)}\n")
                writer.append("Venue,${escapeCsv(session.venue)}\n")
                writer.append("Instructor / Class Rep,${escapeCsv(session.instructorName)}\n")
                writer.append("Total Present (${escapeCsv(group.courseName)}),${group.records.size}\n")
                writer.append("Generated On,${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())}\n\n")

                writer.append("S/N,Registration Number,Full Name,Course,NFC Card UID,Time In,Status")
                session.customColumns.forEach { col -> writer.append(",${escapeCsv(col)}") }
                writer.append(",Digital Attestation\n")

                group.records.forEachIndexed { index, record ->
                    writer.append("${index + 1},")
                    writer.append("${escapeCsv(record.regNumber)},")
                    writer.append("${escapeCsv(record.studentName)},")
                    writer.append("${escapeCsv(group.courseName)},")
                    writer.append("${record.studentCardUid},")
                    writer.append("${record.getFormattedTime()},")
                    writer.append("${record.status}")
                    session.customColumns.forEach { col ->
                        val customVal = record.customValues[col] ?: ""
                        writer.append(",${escapeCsv(customVal)}")
                    }
                    writer.append(",${record.attestationToken}\n")
                }
            }
            file
        }
    }

    /**
     * Consolidated Single-Sheet Multi-Week CSV: S/N, Reg No, Full Name, Week 1..Week N (Present / Absent only)
     */
    fun exportMultiWeekCsv(
        context: Context,
        session: AttendanceSession,
        records: List<AttendanceRecord>,
        courseFilter: String? = null
    ): List<File> {
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val storage = AttendanceStorage(context)
        val allGroups = getCourseGroups(session, records)
        val targetGroups = if (!courseFilter.isNullOrBlank()) {
            allGroups.filter { CourseMatcher.isCourseMatch(it.courseName, courseFilter) }.ifEmpty {
                listOf(CourseSheetGroup(courseFilter, records))
            }
        } else {
            allGroups
        }
        val totalSessions = session.getTotalSessionsCount().coerceAtLeast(1)

        return targetGroups.map { group ->
            val matrix = storage.computeSemesterMatrix(session, group.courseName)
            val filename = "${safeSlug(session.courseCode)}_${safeSlug(group.courseName)}_Attendance_Sheet.csv"
            val file = File(exportDir, filename)

            FileWriter(file).use { writer ->
                writer.append("${escapeCsv(session.universityName)}\n")
                writer.append("${escapeCsv(KenyanUniversities.inferDepartmentFromCourse(group.courseName) ?: session.department)}\n")
                writer.append("Course / Programme,${escapeCsv(group.courseName)}\n")
                writer.append("Unit,${escapeCsv(session.courseCode)} - ${escapeCsv(session.title)}\n")
                writer.append("Venue,${escapeCsv(session.venue)}\n")
                writer.append("Lecturer / Class Rep,${escapeCsv(session.instructorName)}\n")
                writer.append("Report Date,${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())}\n\n")

                writer.append("S/N,Registration Number,Full Name")
                for (w in 1..totalSessions) {
                    writer.append(",${escapeCsv(session.getColumnName(w))}")
                }
                writer.append("\n")

                matrix.forEachIndexed { index, row ->
                    writer.append("${index + 1},")
                    writer.append("${escapeCsv(row.student.regNumber)},")
                    writer.append(escapeCsv(row.student.fullName))

                    for (w in 1..totalSessions) {
                        val present = row.attendanceBySession[w] ?: false
                        writer.append(if (present) ",Present" else ",Absent")
                    }
                    writer.append("\n")
                }
            }
            file
        }
    }

    /**
     * Kept for backwards compatibility with SemesterMatrixScreen CSV export calls.
     */
    fun exportSemesterMatrixCsv(
        context: Context,
        session: AttendanceSession,
        matrix: List<StudentMatrixRow>,
        courseFilter: String? = null
    ): File {
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val courseLabel = courseFilter ?: session.allowedCourses.firstOrNull() ?: session.courseCode
        val filename = "${safeSlug(session.courseCode)}_${safeSlug(courseLabel)}_Attendance_Sheet.csv"
        val file = File(exportDir, filename)
        val totalSessions = session.getTotalSessionsCount().coerceAtLeast(1)

        FileWriter(file).use { writer ->
            writer.append("${escapeCsv(session.universityName)}\n")
            writer.append("${escapeCsv(session.department)}\n")
            writer.append("Course / Programme,${escapeCsv(courseLabel)}\n")
            writer.append("Unit,${escapeCsv(session.courseCode)} - ${escapeCsv(session.title)}\n")
            writer.append("Report Date,${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())}\n\n")

            writer.append("S/N,Registration Number,Full Name")
            for (w in 1..totalSessions) {
                writer.append(",${escapeCsv(session.getColumnName(w))}")
            }
            writer.append("\n")

            matrix.forEachIndexed { index, row ->
                writer.append("${index + 1},")
                writer.append("${escapeCsv(row.student.regNumber)},")
                writer.append(escapeCsv(row.student.fullName))

                for (w in 1..totalSessions) {
                    val present = row.attendanceBySession[w] ?: false
                    writer.append(if (present) ",Present" else ",Absent")
                }
                writer.append("\n")
            }
        }
        return file
    }

    /**
     * Generates Excel (.xls) file(s) — multi-week matrix on 1 sheet when session.isMultiSession().
     */
    fun exportMultiCourseExcel(
        context: Context,
        session: AttendanceSession,
        records: List<AttendanceRecord>,
        courseFilter: String? = null
    ): List<File> {
        if (session.isMultiSession()) {
            return exportMultiWeekExcel(context, session, records, courseFilter)
        }

        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val groups = getCourseGroups(session, records)
        val uni = KenyanUniversities.getById(session.universityId)
        val primaryHex = String.format("#%06X", (0xFFFFFF and uni.primaryColorHex.toInt()))

        return groups.map { group ->
            val filename = "${safeSlug(session.courseCode)}_${safeSlug(group.courseName)}_Attendance.xls"
            val file = File(exportDir, filename)

            val content = buildString {
                append(
                    """
                    <html xmlns:o="urn:schemas-microsoft-com:office:office" xmlns:x="urn:schemas-microsoft-com:office:excel" xmlns="http://www.w3.org/TR/REC-html40">
                    <head>
                        <meta http-equiv="Content-Type" content="text/html; charset=UTF-8">
                        <style>
                            td, th { font-family: Calibri, Arial; font-size: 11pt; }
                            .uni { background-color: $primaryHex; color: #FFFFFF; font-weight: bold; font-size: 13pt; text-align: center; }
                            .hdr { background-color: #0284C7; color: #FFFFFF; font-weight: bold; text-align: center; }
                            .subhdr { background-color: #F1F5F9; font-weight: bold; }
                            .meta { font-weight: bold; background-color: #E0F2FE; }
                        </style>
                    </head>
                    <body>
                        <table border="1" cellspacing="0" cellpadding="4">
                            <tr><td colspan="7" class="uni">${escapeHtml(session.universityName.ifBlank { uni.name })}</td></tr>
                            <tr><td colspan="7" class="hdr">${escapeHtml(session.department)} — ${escapeHtml(group.courseName)}</td></tr>
                            <tr><td colspan="2" class="meta">Unit / Session:</td><td colspan="5">${escapeHtml(session.courseCode)}: ${escapeHtml(session.title)}</td></tr>
                            <tr><td colspan="2" class="meta">Venue &amp; Instructor:</td><td colspan="5">${escapeHtml(session.venue)} &bull; ${escapeHtml(session.instructorName)}</td></tr>
                            <tr><td colspan="2" class="meta">Total Present:</td><td colspan="5">${group.records.size} Students (${escapeHtml(group.courseName)})</td></tr>
                            <tr><td colspan="2" class="meta">Date:</td><td colspan="5">${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())}</td></tr>
                            <tr><td colspan="7"></td></tr>
                            <tr class="subhdr">
                                <th>S/N</th>
                                <th>Registration No.</th>
                                <th>Student Name</th>
                                <th>NFC Card UID</th>
                                <th>Time In</th>
                                <th>Status</th>
                                <th>Digital Attestation</th>
                            </tr>
                    """.trimIndent()
                )

                group.records.forEachIndexed { idx, r ->
                    append(
                        """
                        <tr>
                            <td align="center">${idx + 1}</td>
                            <td><b>${escapeHtml(r.regNumber)}</b></td>
                            <td>${escapeHtml(r.studentName)}</td>
                            <td align="center">${escapeHtml(r.studentCardUid)}</td>
                            <td align="center">${r.getFormattedTime()}</td>
                            <td align="center" style="color:#059669; font-weight:bold;">${escapeHtml(r.status)}</td>
                            <td align="center" style="font-family:Courier New;">${escapeHtml(r.attestationToken)}</td>
                        </tr>
                        """.trimIndent()
                    )
                }

                append("</table></body></html>")
            }

            FileWriter(file).use { it.write(content) }
            file
        }
    }

    private fun exportMultiWeekExcel(
        context: Context,
        session: AttendanceSession,
        records: List<AttendanceRecord>,
        courseFilter: String? = null
    ): List<File> {
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val storage = AttendanceStorage(context)
        val allGroups = getCourseGroups(session, records)
        val targetGroups = if (!courseFilter.isNullOrBlank()) {
            allGroups.filter { CourseMatcher.isCourseMatch(it.courseName, courseFilter) }.ifEmpty {
                listOf(CourseSheetGroup(courseFilter, records))
            }
        } else {
            allGroups
        }
        val uni = KenyanUniversities.getById(session.universityId)
        val primaryHex = String.format("#%06X", (0xFFFFFF and uni.primaryColorHex.toInt()))
        val totalSessions = session.getTotalSessionsCount().coerceAtLeast(1)
        val totalCols = 3 + totalSessions

        return targetGroups.map { group ->
            val matrix = storage.computeSemesterMatrix(session, group.courseName)
            val filename = "${safeSlug(session.courseCode)}_${safeSlug(group.courseName)}_Attendance_Sheet.xls"
            val file = File(exportDir, filename)
            val deptName = KenyanUniversities.inferDepartmentFromCourse(group.courseName) ?: session.department

            val content = buildString {
                append(
                    """
                    <html xmlns:o="urn:schemas-microsoft-com:office:office" xmlns:x="urn:schemas-microsoft-com:office:excel" xmlns="http://www.w3.org/TR/REC-html40">
                    <head>
                        <meta http-equiv="Content-Type" content="text/html; charset=UTF-8">
                        <style>
                            td, th { font-family: Calibri, Arial; font-size: 10.5pt; }
                            .uni { background-color: $primaryHex; color: #FFFFFF; font-weight: bold; font-size: 13pt; text-align: center; }
                            .hdr { background-color: #0284C7; color: #FFFFFF; font-weight: bold; text-align: center; }
                            .subhdr { background-color: #F1F5F9; font-weight: bold; text-align: center; }
                            .meta { font-weight: bold; background-color: #E0F2FE; }
                            .present { color: #15803D; font-weight: bold; background-color: #ECFDF5; text-align: center; }
                            .absent { color: #94A3B8; text-align: center; }
                        </style>
                    </head>
                    <body>
                        <table border="1" cellspacing="0" cellpadding="4">
                            <tr><td colspan="$totalCols" class="uni">${escapeHtml(session.universityName.ifBlank { uni.name })}</td></tr>
                            <tr><td colspan="$totalCols" class="hdr">${escapeHtml(deptName)} — ${escapeHtml(group.courseName)}</td></tr>
                            <tr><td colspan="2" class="meta">Unit / Session:</td><td colspan="${totalCols - 2}">${escapeHtml(session.courseCode)}: ${escapeHtml(session.title)}</td></tr>
                            <tr><td colspan="2" class="meta">Venue &amp; Instructor:</td><td colspan="${totalCols - 2}">${escapeHtml(session.venue)} &bull; ${escapeHtml(session.instructorName)}</td></tr>
                            <tr><td colspan="2" class="meta">Date:</td><td colspan="${totalCols - 2}">${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())}</td></tr>
                            <tr><td colspan="$totalCols"></td></tr>
                            <tr class="subhdr">
                                <th>S/N</th>
                                <th>Registration No.</th>
                                <th>Full Name</th>
                    """.trimIndent()
                )

                for (w in 1..totalSessions) {
                    append("<th>${escapeHtml(session.getColumnName(w))}</th>")
                }
                append("</tr>")

                matrix.forEachIndexed { idx, row ->
                    append(
                        """
                        <tr>
                            <td align="center">${idx + 1}</td>
                            <td><b>${escapeHtml(row.student.regNumber)}</b></td>
                            <td>${escapeHtml(row.student.fullName)}</td>
                        """.trimIndent()
                    )
                    for (w in 1..totalSessions) {
                        val present = row.attendanceBySession[w] ?: false
                        if (present) {
                            append("""<td class="present">Present</td>""")
                        } else {
                            append("""<td class="absent">Absent</td>""")
                        }
                    }
                    append("</tr>")
                }

                append("</table></body></html>")
            }

            FileWriter(file).use { it.write(content) }
            file
        }
    }

    /**
     * Generates Microsoft Word (.doc) file(s) with uploaded school logo (or crest fallback) & zero signature footers.
     */
    fun exportMultiCourseWord(
        context: Context,
        session: AttendanceSession,
        records: List<AttendanceRecord>,
        courseFilter: String? = null
    ): List<File> {
        if (session.isMultiSession()) {
            return exportMultiWeekWord(context, session, records, courseFilter)
        }

        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val groups = getCourseGroups(session, records)
        val uni = KenyanUniversities.getById(session.universityId)
        val primaryHex = String.format("#%06X", (0xFFFFFF and uni.primaryColorHex.toInt()))
        val logoMarkup = buildWordLogoMarkup(context, session, uni)

        return groups.map { group ->
            val filename = "${safeSlug(session.courseCode)}_${safeSlug(group.courseName)}_Attendance.doc"
            val file = File(exportDir, filename)

            val content = buildString {
                append(
                    """
                    <html xmlns:w="urn:schemas-microsoft-com:office:word" xmlns="http://www.w3.org/TR/REC-html40">
                    <head>
                        <meta http-equiv="Content-Type" content="text/html; charset=UTF-8">
                        <title>${escapeHtml(session.courseCode)} - ${escapeHtml(group.courseName)}</title>
                        <style>
                            body { font-family: 'Calibri', 'Times New Roman', serif; font-size: 11pt; margin: 0.7in; }
                            table { width: 100%; border-collapse: collapse; margin-top: 12pt; }
                            th, td { border: 1pt solid #CBD5E1; padding: 6pt; font-size: 10pt; }
                            th { background-color: #F8FAFC; color: #0F172A; text-align: left; }
                        </style>
                    </head>
                    <body>
                        <table style="border:none; border-bottom: 2pt solid $primaryHex; margin-top:0;">
                            <tr style="border:none;">
                                <td style="border:none; width:64pt; vertical-align:middle;">$logoMarkup</td>
                                <td style="border:none; vertical-align:middle;">
                                    <div style="font-size:15pt; font-weight:bold; color:$primaryHex;">${escapeHtml(session.universityName.ifBlank { uni.name })}</div>
                                    <div style="font-size:11pt; font-weight:bold; color:#334155;">${escapeHtml(session.department)}</div>
                                    <div style="font-size:10pt; color:#475569;">Programme / Course: <strong>${escapeHtml(group.courseName)}</strong></div>
                                </td>
                            </tr>
                        </table>

                        <p style="margin-top:12pt;">
                            <strong style="color:#0284C7; font-size:13pt;">${escapeHtml(session.courseCode)}: ${escapeHtml(session.title)}</strong><br>
                            Venue: ${escapeHtml(session.venue)} &nbsp;|&nbsp; Lecturer / Rep: ${escapeHtml(session.instructorName)}<br>
                            <strong>Students Present:</strong> ${group.records.size} &nbsp;|&nbsp;
                            <strong>Date:</strong> ${SimpleDateFormat("dd MMMM yyyy, HH:mm", Locale.getDefault()).format(Date())}
                        </p>

                        <table>
                            <thead>
                                <tr>
                                    <th>#</th>
                                    <th>Registration No.</th>
                                    <th>Student Name</th>
                                    <th>Time In</th>
                                    <th>Status</th>
                                    <th>Digital Attestation</th>
                                </tr>
                            </thead>
                            <tbody>
                    """.trimIndent()
                )

                group.records.forEachIndexed { idx, r ->
                    append(
                        """
                        <tr>
                            <td>${idx + 1}</td>
                            <td><b>${escapeHtml(r.regNumber)}</b></td>
                            <td>${escapeHtml(r.studentName)}</td>
                            <td>${r.getFormattedTime()}</td>
                            <td style="color:#15803D; font-weight:bold;">${escapeHtml(r.status)}</td>
                            <td style="font-family:Courier New; font-size:9pt;">SHA256:${escapeHtml(r.attestationToken)}</td>
                        </tr>
                        """.trimIndent()
                    )
                }

                append(
                    """
                            </tbody>
                        </table>
                    </body>
                    </html>
                    """.trimIndent()
                )
            }

            FileWriter(file).use { it.write(content) }
            file
        }
    }

    private fun exportMultiWeekWord(
        context: Context,
        session: AttendanceSession,
        records: List<AttendanceRecord>,
        courseFilter: String? = null
    ): List<File> {
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val storage = AttendanceStorage(context)
        val allGroups = getCourseGroups(session, records)
        val targetGroups = if (!courseFilter.isNullOrBlank()) {
            allGroups.filter { CourseMatcher.isCourseMatch(it.courseName, courseFilter) }.ifEmpty {
                listOf(CourseSheetGroup(courseFilter, records))
            }
        } else {
            allGroups
        }
        val uni = KenyanUniversities.getById(session.universityId)
        val primaryHex = String.format("#%06X", (0xFFFFFF and uni.primaryColorHex.toInt()))
        val logoMarkup = buildWordLogoMarkup(context, session, uni)
        val totalSessions = session.getTotalSessionsCount().coerceAtLeast(1)

        return targetGroups.map { group ->
            val matrix = storage.computeSemesterMatrix(session, group.courseName)
            val filename = "${safeSlug(session.courseCode)}_${safeSlug(group.courseName)}_Attendance_Sheet.doc"
            val file = File(exportDir, filename)
            val deptName = KenyanUniversities.inferDepartmentFromCourse(group.courseName) ?: session.department

            val content = buildString {
                append(
                    """
                    <html xmlns:w="urn:schemas-microsoft-com:office:word" xmlns="http://www.w3.org/TR/REC-html40">
                    <head>
                        <meta http-equiv="Content-Type" content="text/html; charset=UTF-8">
                        <title>${escapeHtml(session.courseCode)} - ${escapeHtml(group.courseName)}</title>
                        <style>
                            @page { size: A4 landscape; margin: 0.45in; }
                            body { font-family: 'Calibri', Arial, sans-serif; font-size: 9.5pt; margin: 0.45in; }
                            table { width: 100%; border-collapse: collapse; margin-top: 10pt; }
                            th, td { border: 1pt solid #CBD5E1; padding: 4pt; font-size: 8.5pt; }
                            th { background-color: #F1F5F9; color: #0F172A; text-align: center; }
                            .left { text-align: left; }
                            .present { color: #15803D; font-weight: bold; text-align: center; }
                            .absent { color: #94A3B8; text-align: center; }
                        </style>
                    </head>
                    <body>
                        <table style="border:none; border-bottom: 2pt solid $primaryHex; margin-top:0;">
                            <tr style="border:none;">
                                <td style="border:none; width:64pt; vertical-align:middle;">$logoMarkup</td>
                                <td style="border:none; vertical-align:middle; text-align:left;">
                                    <div style="font-size:14pt; font-weight:bold; color:$primaryHex;">${escapeHtml(session.universityName.ifBlank { uni.name })}</div>
                                    <div style="font-size:10.5pt; font-weight:bold; color:#334155;">${escapeHtml(deptName)}</div>
                                    <div style="font-size:10pt; color:#475569;">Course / Programme: <strong>${escapeHtml(group.courseName)}</strong></div>
                                </td>
                            </tr>
                        </table>

                        <p style="margin-top:8pt;">
                            <strong style="color:#0284C7; font-size:12pt;">${escapeHtml(session.courseCode)}: ${escapeHtml(session.title)}</strong><br>
                            Venue: ${escapeHtml(session.venue)} &nbsp;|&nbsp; Lecturer / Rep: ${escapeHtml(session.instructorName)} &nbsp;|&nbsp;
                            <strong>Students:</strong> ${matrix.size} &nbsp;|&nbsp;
                            <strong>Date:</strong> ${SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault()).format(Date())}
                        </p>

                        <table>
                            <thead>
                                <tr>
                                    <th>S/N</th>
                                    <th class="left">Registration No.</th>
                                    <th class="left">Full Name</th>
                    """.trimIndent()
                )

                for (w in 1..totalSessions) {
                    append("<th>${escapeHtml(session.getColumnName(w))}</th>")
                }

                append("</tr></thead><tbody>")

                matrix.forEachIndexed { idx, row ->
                    append(
                        """
                        <tr>
                            <td align="center">${idx + 1}</td>
                            <td><b>${escapeHtml(row.student.regNumber)}</b></td>
                            <td>${escapeHtml(row.student.fullName)}</td>
                        """.trimIndent()
                    )
                    for (w in 1..totalSessions) {
                        val present = row.attendanceBySession[w] ?: false
                        if (present) {
                            append("""<td class="present">Present</td>""")
                        } else {
                            append("""<td class="absent">Absent</td>""")
                        }
                    }
                    append("</tr>")
                }

                append("</tbody></table></body></html>")
            }

            FileWriter(file).use { it.write(content) }
            file
        }
    }

    /**
     * Generates an A4 PDF (Landscape single-sheet matrix when session.isMultiSession(),
     * Portrait roll call for single-session sheets) with uploaded school logo and NO footer signatures.
     */
    fun exportPdf(
        context: Context,
        session: AttendanceSession,
        records: List<AttendanceRecord>,
        courseFilter: String? = null
    ): File {
        if (session.isMultiSession()) {
            return exportMultiWeekPdf(context, session, records, courseFilter)
        }

        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val filename = "${safeSlug(session.courseCode)}_Attendance_Sheets.pdf"
        val file = File(exportDir, filename)

        val groups = getCourseGroups(session, records)
        val uni = KenyanUniversities.getById(session.universityId)
        val uniPrimaryColor = (0xFF000000L or (uni.primaryColorHex and 0xFFFFFFL)).toInt()

        val document = PdfDocument()
        val rowsPerPage = 29
        var pageNumber = 1

        val uniPaint = Paint().apply {
            color = uniPrimaryColor
            textSize = 13f
            isFakeBoldText = true
            isAntiAlias = true
        }
        val titlePaint = Paint().apply {
            color = Color.rgb(2, 132, 199)
            textSize = 12.5f
            isFakeBoldText = true
            isAntiAlias = true
        }
        val deptPaint = Paint().apply {
            color = Color.rgb(51, 65, 85)
            textSize = 10f
            isFakeBoldText = true
            isAntiAlias = true
        }
        val textPaint = Paint().apply {
            color = Color.rgb(30, 41, 59)
            textSize = 8.8f
            isAntiAlias = true
        }
        val boldPaint = Paint().apply {
            color = Color.rgb(15, 23, 42)
            textSize = 8.8f
            isFakeBoldText = true
            isAntiAlias = true
        }
        val linePaint = Paint().apply {
            color = Color.rgb(203, 213, 225)
            strokeWidth = 1f
        }
        val accentLinePaint = Paint().apply {
            color = uniPrimaryColor
            strokeWidth = 2f
        }
        val headerBgPaint = Paint().apply {
            color = Color.rgb(241, 245, 249)
        }

        val dateStr = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault()).format(Date())

        groups.forEachIndexed { groupIdx, group ->
            val chunks = if (group.records.isEmpty()) listOf(emptyList()) else group.records.chunked(rowsPerPage)

            chunks.forEachIndexed { chunkIdx, chunkRecords ->
                val pageInfo = PdfDocument.PageInfo.Builder(595, 842, pageNumber++).create()
                val page = document.startPage(pageInfo)
                val canvas = page.canvas

                drawLogoOrCrestOnPdfCanvas(canvas, context, session, uni, 40f, 26f, 50f)

                val displayUniName = session.universityName.ifBlank { uni.name }
                canvas.drawText(displayUniName.take(54), 98f, 42f, uniPaint)
                canvas.drawText(session.department.take(64), 98f, 56f, deptPaint)
                canvas.drawText("Course Sheet: ${group.courseName}", 98f, 70f, boldPaint)
                canvas.drawText("Sheet ${groupIdx + 1}/${groups.size}", 510f, 42f, textPaint)

                canvas.drawLine(40f, 84f, 555f, 84f, accentLinePaint)

                var y = 104f
                canvas.drawText("${session.courseCode}: ${session.title}".take(68), 40f, y, titlePaint)
                y += 15f
                canvas.drawText(
                    "Venue: ${session.venue}  |  Lecturer/Rep: ${session.instructorName}  |  Present: ${group.records.size}",
                    40f,
                    y,
                    textPaint
                )
                y += 13f
                canvas.drawText("Generated: $dateStr", 40f, y, textPaint)
                y += 16f

                canvas.drawRect(40f, y, 555f, y + 20f, headerBgPaint)
                canvas.drawText("S/N", 46f, y + 13f, boldPaint)
                canvas.drawText("Reg Number", 76f, y + 13f, boldPaint)
                canvas.drawText("Student Name", 190f, y + 13f, boldPaint)
                canvas.drawText("Time In", 355f, y + 13f, boldPaint)
                canvas.drawText("Attestation", 415f, y + 13f, boldPaint)
                canvas.drawText("Status", 505f, y + 13f, boldPaint)
                y += 24f

                if (chunkRecords.isEmpty()) {
                    canvas.drawText("No students recorded for ${group.courseName} in this session.", 46f, y + 12f, textPaint)
                } else {
                    val baseOffset = chunkIdx * rowsPerPage
                    chunkRecords.forEachIndexed { idx, r ->
                        canvas.drawText("${baseOffset + idx + 1}", 46f, y + 10f, textPaint)
                        canvas.drawText(r.regNumber.take(19), 76f, y + 10f, boldPaint)
                        canvas.drawText(r.studentName.take(25), 190f, y + 10f, textPaint)
                        canvas.drawText(r.getFormattedTime(), 355f, y + 10f, textPaint)
                        canvas.drawText(r.attestationToken.take(12), 415f, y + 10f, textPaint)
                        canvas.drawText(r.status, 505f, y + 10f, boldPaint)
                        canvas.drawLine(40f, y + 15f, 555f, y + 15f, linePaint)
                        y += 20f
                    }
                }

                document.finishPage(page)
            }
        }

        FileOutputStream(file).use { out ->
            document.writeTo(out)
        }
        document.close()

        return file
    }

    private fun exportMultiWeekPdf(
        context: Context,
        session: AttendanceSession,
        records: List<AttendanceRecord>,
        courseFilter: String? = null
    ): File {
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val filename = "${safeSlug(session.courseCode)}_Attendance_Sheet.pdf"
        val file = File(exportDir, filename)

        val storage = AttendanceStorage(context)
        val allGroups = getCourseGroups(session, records)
        val targetGroups = if (!courseFilter.isNullOrBlank()) {
            allGroups.filter { CourseMatcher.isCourseMatch(it.courseName, courseFilter) }.ifEmpty {
                listOf(CourseSheetGroup(courseFilter, records))
            }
        } else {
            allGroups
        }

        val uni = KenyanUniversities.getById(session.universityId)
        val uniPrimaryColor = (0xFF000000L or (uni.primaryColorHex and 0xFFFFFFL)).toInt()
        val totalSessions = session.getTotalSessionsCount().coerceAtLeast(1)

        val document = PdfDocument()
        val rowsPerPage = 22
        var pageNumber = 1

        val uniPaint = Paint().apply {
            color = uniPrimaryColor
            textSize = 13.5f
            isFakeBoldText = true
            isAntiAlias = true
        }
        val deptPaint = Paint().apply {
            color = Color.rgb(51, 65, 85)
            textSize = 9.8f
            isFakeBoldText = true
            isAntiAlias = true
        }
        val titlePaint = Paint().apply {
            color = Color.rgb(2, 132, 199)
            textSize = 11.5f
            isFakeBoldText = true
            isAntiAlias = true
        }
        val textPaint = Paint().apply {
            color = Color.rgb(30, 41, 59)
            textSize = 8.4f
            isAntiAlias = true
        }
        val boldPaint = Paint().apply {
            color = Color.rgb(15, 23, 42)
            textSize = 8.4f
            isFakeBoldText = true
            isAntiAlias = true
        }
        val linePaint = Paint().apply {
            color = Color.rgb(203, 213, 225)
            strokeWidth = 0.8f
        }
        val accentLinePaint = Paint().apply {
            color = uniPrimaryColor
            strokeWidth = 2f
        }
        val headerBgPaint = Paint().apply {
            color = Color.rgb(224, 242, 254)
        }
        val altRowBgPaint = Paint().apply {
            color = Color.rgb(248, 250, 252)
        }

        // Landscape A4 geometry (842 x 595 pt)
        val leftX = 28f
        val rightX = 814f
        val snW = 26f
        val regW = 104f
        val nameW = 144f
        val weekStartX = leftX + snW + regW + nameW
        val availableWeekWidth = rightX - weekStartX
        val weekColW = availableWeekWidth / totalSessions.toFloat()
        val useCompactLabels = weekColW < 28f

        val weekHeaderPaint = Paint().apply {
            color = Color.rgb(3, 105, 161)
            textSize = when {
                weekColW >= 48f -> 8f
                weekColW >= 32f -> 6.8f
                else -> 6f
            }
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
            isAntiAlias = true
        }
        val presentPaint = Paint().apply {
            color = Color.rgb(21, 128, 61)
            textSize = when {
                weekColW >= 42f -> 7.8f
                weekColW >= 30f -> 6.6f
                else -> 7f
            }
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
            isAntiAlias = true
        }
        val absentPaint = Paint().apply {
            color = Color.rgb(148, 163, 184)
            textSize = presentPaint.textSize
            textAlign = Paint.Align.CENTER
            isAntiAlias = true
        }

        val dateStr = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault()).format(Date())

        targetGroups.forEachIndexed { groupIdx, group ->
            val matrix = storage.computeSemesterMatrix(session, group.courseName)
            val chunks = if (matrix.isEmpty()) listOf(emptyList()) else matrix.chunked(rowsPerPage)
            val deptName = KenyanUniversities.inferDepartmentFromCourse(group.courseName) ?: session.department

            chunks.forEachIndexed { chunkIdx, chunkRows ->
                val pageInfo = PdfDocument.PageInfo.Builder(842, 595, pageNumber++).create()
                val page = document.startPage(pageInfo)
                val canvas = page.canvas

                drawLogoOrCrestOnPdfCanvas(canvas, context, session, uni, leftX, 20f, 48f)

                val displayUniName = session.universityName.ifBlank { uni.name }
                canvas.drawText(displayUniName.take(78), leftX + 60f, 36f, uniPaint)
                canvas.drawText(deptName.take(86), leftX + 60f, 50f, deptPaint)
                canvas.drawText("Course Sheet: ${group.courseName}".take(86), leftX + 60f, 64f, boldPaint)
                canvas.drawText(
                    "Course ${groupIdx + 1}/${targetGroups.size} • Page ${chunkIdx + 1}/${chunks.size}",
                    rightX - 115f,
                    36f,
                    textPaint
                )

                canvas.drawLine(leftX, 76f, rightX, 76f, accentLinePaint)

                var y = 94f
                canvas.drawText("${session.courseCode}: ${session.title}".take(96), leftX, y, titlePaint)
                y += 14f
                val legendText = if (useCompactLabels) "  |  Legend: P = Present, A = Absent" else ""
                canvas.drawText(
                    "Venue: ${session.venue}  |  Lecturer/Rep: ${session.instructorName}  |  Students: ${matrix.size}  |  Generated: $dateStr$legendText",
                    leftX,
                    y,
                    textPaint
                )
                y += 12f

                // Table header
                val headerHeight = 22f
                canvas.drawRect(leftX, y, rightX, y + headerHeight, headerBgPaint)
                canvas.drawLine(leftX, y, rightX, y, linePaint)
                canvas.drawLine(leftX, y + headerHeight, rightX, y + headerHeight, linePaint)

                canvas.drawText("S/N", leftX + 4f, y + 14f, boldPaint)
                canvas.drawText("Reg Number", leftX + snW + 4f, y + 14f, boldPaint)
                canvas.drawText("Full Name", leftX + snW + regW + 4f, y + 14f, boldPaint)

                for (w in 1..totalSessions) {
                    val colLeft = weekStartX + (w - 1) * weekColW
                    val colCenter = colLeft + weekColW / 2f
                    canvas.drawLine(colLeft, y, colLeft, y + headerHeight, linePaint)

                    val rawLabel = session.getColumnName(w)
                    val fittedLabel = fitColumnHeader(rawLabel, weekColW - 4f, weekHeaderPaint)
                    canvas.drawText(fittedLabel, colCenter, y + 14f, weekHeaderPaint)
                }
                canvas.drawLine(leftX, y, leftX, y + headerHeight, linePaint)
                canvas.drawLine(leftX + snW, y, leftX + snW, y + headerHeight, linePaint)
                canvas.drawLine(leftX + snW + regW, y, leftX + snW + regW, y + headerHeight, linePaint)
                canvas.drawLine(rightX, y, rightX, y + headerHeight, linePaint)

                y += headerHeight

                if (chunkRows.isEmpty()) {
                    canvas.drawText("No students recorded for ${group.courseName} yet.", leftX + 6f, y + 15f, textPaint)
                } else {
                    val rowHeight = 18.5f
                    val baseOffset = chunkIdx * rowsPerPage
                    chunkRows.forEachIndexed { idx, row ->
                        if (idx % 2 == 1) {
                            canvas.drawRect(leftX, y, rightX, y + rowHeight, altRowBgPaint)
                        }
                        val textY = y + 12.5f
                        canvas.drawText("${baseOffset + idx + 1}", leftX + 4f, textY, textPaint)
                        canvas.drawText(row.student.regNumber.take(18), leftX + snW + 4f, textY, boldPaint)
                        canvas.drawText(row.student.fullName.take(26), leftX + snW + regW + 4f, textY, textPaint)

                        for (w in 1..totalSessions) {
                            val colLeft = weekStartX + (w - 1) * weekColW
                            val colCenter = colLeft + weekColW / 2f
                            canvas.drawLine(colLeft, y, colLeft, y + rowHeight, linePaint)

                            val present = row.attendanceBySession[w] ?: false
                            val cellLabel = when {
                                useCompactLabels && present -> "P"
                                useCompactLabels && !present -> "A"
                                present -> "Present"
                                else -> "Absent"
                            }
                            canvas.drawText(cellLabel, colCenter, textY, if (present) presentPaint else absentPaint)
                        }

                        canvas.drawLine(leftX, y, leftX, y + rowHeight, linePaint)
                        canvas.drawLine(leftX + snW, y, leftX + snW, y + rowHeight, linePaint)
                        canvas.drawLine(leftX + snW + regW, y, leftX + snW + regW, y + rowHeight, linePaint)
                        canvas.drawLine(rightX, y, rightX, y + rowHeight, linePaint)
                        canvas.drawLine(leftX, y + rowHeight, rightX, y + rowHeight, linePaint)

                        y += rowHeight
                    }
                }

                document.finishPage(page)
            }
        }

        FileOutputStream(file).use { out ->
            document.writeTo(out)
        }
        document.close()

        return file
    }

    private fun fitColumnHeader(raw: String, maxWidth: Float, paint: Paint): String {
        val trimmed = raw.trim()
        if (paint.measureText(trimmed) <= maxWidth) return trimmed

        val weekMatch = Regex("^Week\\s+(\\d+)$", RegexOption.IGNORE_CASE).matchEntire(trimmed)
        if (weekMatch != null) {
            val wk = "Wk ${weekMatch.groupValues[1]}"
            if (paint.measureText(wk) <= maxWidth) return wk
            val short = "W${weekMatch.groupValues[1]}"
            if (paint.measureText(short) <= maxWidth) return short
        }

        var candidate = trimmed
        while (candidate.length > 2 && paint.measureText(candidate) > maxWidth) {
            candidate = candidate.dropLast(1)
        }
        return candidate
    }

    /**
     * Saves exported file(s) directly into the device's Downloads/TapAttend folder
     * without launching a Share sheet.
     */
    fun saveFilesToDownloads(
        context: Context,
        files: List<File>,
        mimeType: String
    ): List<SavedDownloadResult> {
        return files.map { srcFile ->
            saveSingleFileToDownloads(context, srcFile, mimeType)
        }
    }

    private fun saveSingleFileToDownloads(
        context: Context,
        srcFile: File,
        mimeType: String
    ): SavedDownloadResult {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, srcFile.name)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TapAttend")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        FileInputStream(srcFile).use { input ->
                            input.copyTo(out)
                        }
                    }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    return SavedDownloadResult(
                        displayName = srcFile.name,
                        displayLocation = "Downloads/TapAttend/${srcFile.name}",
                        contentUri = uri,
                        cacheFile = srcFile
                    )
                } catch (_: Exception) {
                    try {
                        resolver.delete(uri, null, null)
                    } catch (_: Exception) {
                    }
                }
            }
        }

        // Legacy Android 7-9 fallback (or if MediaStore insert failed)
        val hasLegacyWrite = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

        val targetDir = if (hasLegacyWrite) {
            @Suppress("DEPRECATION")
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TapAttend")
        } else {
            File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "TapAttend")
        }.apply { mkdirs() }

        val destFile = resolveUniqueFile(targetDir, srcFile.name)
        srcFile.copyTo(destFile, overwrite = true)

        if (hasLegacyWrite) {
            MediaScannerConnection.scanFile(
                context,
                arrayOf(destFile.absolutePath),
                arrayOf(mimeType),
                null
            )
        }

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", srcFile)
        val displayLoc = if (hasLegacyWrite) {
            "Downloads/TapAttend/${destFile.name}"
        } else {
            destFile.absolutePath
        }
        return SavedDownloadResult(
            displayName = destFile.name,
            displayLocation = displayLoc,
            contentUri = uri,
            cacheFile = srcFile
        )
    }

    private fun resolveUniqueFile(dir: File, filename: String): File {
        val candidate = File(dir, filename)
        if (!candidate.exists()) return candidate
        val dotIdx = filename.lastIndexOf('.')
        val base = if (dotIdx > 0) filename.substring(0, dotIdx) else filename
        val ext = if (dotIdx > 0) filename.substring(dotIdx) else ""
        var counter = 1
        while (true) {
            val numbered = File(dir, "${base}_($counter)$ext")
            if (!numbered.exists()) return numbered
            counter++
        }
    }

    /**
     * Optional secondary helper if user chooses "Share Copy" after saving to Downloads.
     */
    fun shareFiles(context: Context, files: List<File>, mimeType: String = "text/csv") {
        if (files.isEmpty()) return
        if (files.size == 1) {
            shareFile(context, files.first(), mimeType)
            return
        }

        val uris = ArrayList<Uri>(
            files.map { file ->
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            }
        )
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = mimeType
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            putExtra(Intent.EXTRA_SUBJECT, "Attendance Sheets (${files.size} Courses)")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share ${files.size} Course Sheets via"))
    }

    fun shareFile(context: Context, file: File, mimeType: String = "text/csv") {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Attendance Sheet: ${file.name}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share Attendance Sheet via"))
    }

    private fun escapeCsv(value: String): String {
        return if (value.contains(",") || value.contains("\"") || value.contains("\n")) {
            "\"" + value.replace("\"", "\"\"") + "\""
        } else {
            value
        }
    }
}
