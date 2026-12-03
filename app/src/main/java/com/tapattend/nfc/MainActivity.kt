package com.tapattend.nfc

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.tapattend.nfc.data.*
import com.tapattend.nfc.nfc.NfcHelper
import com.tapattend.nfc.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AppScreen {
    HOME,
    LIVE_SCAN,
    SEMESTER_MATRIX,
    STUDENT_ROSTER
}

class MainActivity : ComponentActivity() {

    private lateinit var storage: AttendanceStorage
    private lateinit var nfcHelper: NfcHelper

    // Observable states for Compose
    private var currentScreen by mutableStateOf(AppScreen.HOME)
    private var activeSession by mutableStateOf<AttendanceSession?>(null)
    private var activeWeek by mutableIntStateOf(1)
    private var lastScannedUid by mutableStateOf<String?>(null)
    private var lastScanResult by mutableStateOf<ScanBannerState?>(null)
    private var pendingCardToEnroll by mutableStateOf<ParsedCardData?>(null)
    private var showCardInspector by mutableStateOf(false)
    private var inspectedCardData by mutableStateOf<ParsedCardData?>(null)
    private var showExportFormatDialog by mutableStateOf(false)
    private var exportCourseFilter by mutableStateOf<String?>(null)
    private var savedDownloadsInfo by mutableStateOf<SavedDownloadsDialogState?>(null)
    private var refreshTrigger by mutableIntStateOf(0)
    @Volatile
    private var isReadingNfc = false
    private var pendingDownloadAction: (() -> Unit)? = null

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        pendingDownloadAction?.invoke()
        pendingDownloadAction = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        storage = AttendanceStorage(this)
        nfcHelper = NfcHelper(this)

        if (!nfcHelper.isNfcSupported) {
            Toast.makeText(
                this,
                "Notice: NFC is not supported on this phone. Use 'Fast Manual Check-In' to mark attendance.",
                Toast.LENGTH_LONG
            ).show()
        }

        setContent {
            TapAttendTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val students = remember(refreshTrigger) { storage.getStudents() }
                    val sessions = remember(refreshTrigger) { storage.getSessions() }
                    val records = remember(refreshTrigger) { storage.getRecords() }
                    val customCourses = remember(refreshTrigger) { storage.getCustomCourses() }

                    var showCreateDialog by remember { mutableStateOf(false) }

                    when (currentScreen) {
                        AppScreen.HOME -> {
                            HomeScreen(
                                sessions = sessions,
                                records = records,
                                studentCount = students.size,
                                onSelectSession = { session ->
                                    activeSession = session
                                    activeWeek = 1
                                    lastScanResult = null
                                    currentScreen = AppScreen.LIVE_SCAN
                                },
                                onCreateNewSession = { showCreateDialog = true },
                                onOpenRoster = { currentScreen = AppScreen.STUDENT_ROSTER },
                                onOpenCardInspector = {
                                    inspectedCardData = null
                                    showCardInspector = true
                                },
                                onDeleteSession = { session ->
                                    storage.deleteSession(session.id)
                                    refreshTrigger++
                                }
                            )

                            if (showCreateDialog) {
                                CreateSessionDialog(
                                    customCourses = customCourses,
                                    onAddCustomCourse = { course ->
                                        storage.addCustomCourse(course)
                                        refreshTrigger++
                                    },
                                    onDismiss = { showCreateDialog = false },
                                    onCreate = { newSession ->
                                        storage.addSession(newSession)
                                        showCreateDialog = false
                                        refreshTrigger++
                                        activeSession = newSession
                                        activeWeek = 1
                                        lastScanResult = null
                                        currentScreen = AppScreen.LIVE_SCAN
                                    }
                                )
                            }
                        }

                        AppScreen.LIVE_SCAN -> {
                            activeSession?.let { session ->
                                val allSessionRecords = records.filter { it.sessionId == session.id }
                                val weekRecords = allSessionRecords.filter {
                                    !session.isMultiSession() || it.weekNumber == activeWeek
                                }

                                LiveScanScreen(
                                    session = session,
                                    records = weekRecords,
                                    students = students,
                                    customCourses = customCourses,
                                    selectedWeek = activeWeek,
                                    onWeekChanged = { activeWeek = it },
                                    onBack = { currentScreen = AppScreen.HOME },
                                    onOpenMatrix = { currentScreen = AppScreen.SEMESTER_MATRIX },
                                    onExport = {
                                        exportCourseFilter = null
                                        showExportFormatDialog = true
                                    },
                                    lastScannedResult = lastScanResult,
                                    onManualCheckIn = { student ->
                                        val weekNum = if (session.isMultiSession()) activeWeek else null
                                        val res = storage.manualCheckInStudent(session, student, weekNum)
                                        handleRecordResult(res, ParsedCardData(student.cardUid))
                                    },
                                    onFastManualCheckIn = { reg, name, courseName, dept, customVals ->
                                        val weekNum = if (session.isMultiSession()) activeWeek else null
                                        val res = storage.manualFastCheckIn(
                                            session = session,
                                            regNumber = reg,
                                            fullName = name,
                                            courseName = courseName,
                                            department = dept,
                                            weekNumber = weekNum,
                                            customValues = customVals
                                        )
                                        handleRecordResult(res, ParsedCardData(""))
                                    },
                                    pendingCardToEnroll = pendingCardToEnroll,
                                    onDismissEnrollDialog = { pendingCardToEnroll = null },
                                    onSaveAndEnrollTap = { cardUid, existingId, reg, name, uniId, uniName, dept, crsCode, crsName, customVals ->
                                        val res = storage.enrollAndRecordTap(
                                            session = session,
                                            cardUid = cardUid,
                                            weekNumber = if (session.isMultiSession()) activeWeek else null,
                                            existingStudentIdToLink = existingId,
                                            newRegNumber = reg,
                                            newFullName = name,
                                            universityId = uniId,
                                            universityName = uniName,
                                            department = dept,
                                            courseCode = crsCode,
                                            courseName = crsName,
                                            customValues = customVals
                                        )
                                        handleRecordResult(res, ParsedCardData(cardUid))
                                    }
                                )

                                if (showExportFormatDialog) {
                                    val sheetCount = SheetExporter.getCourseGroups(session, allSessionRecords).size
                                    ExportFormatChooserDialog(
                                        sheetCount = sheetCount,
                                        universityName = session.universityName,
                                        isMultiSession = session.isMultiSession(),
                                        totalColumns = session.getTotalSessionsCount(),
                                        onDismiss = { showExportFormatDialog = false },
                                        onSelectFormat = { format ->
                                            showExportFormatDialog = false
                                            handleExportFormat(session, allSessionRecords, format, exportCourseFilter)
                                        }
                                    )
                                }
                            }
                        }

                        AppScreen.SEMESTER_MATRIX -> {
                            activeSession?.let { session ->
                                val allSessionRecords = records.filter { it.sessionId == session.id }
                                var selectedMatrixCourse by remember(session.id) {
                                    mutableStateOf(session.allowedCourses.firstOrNull())
                                }
                                val matrix = remember(refreshTrigger, session.id, selectedMatrixCourse) {
                                    storage.computeSemesterMatrix(session, selectedMatrixCourse)
                                }
                                SemesterMatrixScreen(
                                    session = session,
                                    matrix = matrix,
                                    selectedCourse = selectedMatrixCourse,
                                    onSelectCourse = { selectedMatrixCourse = it },
                                    totalWeeks = session.getTotalSessionsCount(),
                                    onBack = { currentScreen = AppScreen.LIVE_SCAN },
                                    onExportCsv = {
                                        exportCourseFilter = selectedMatrixCourse
                                        showExportFormatDialog = true
                                    },
                                    onAddSessionColumn = { colName ->
                                        storage.addSessionColumn(session.id, colName)
                                        activeSession = storage.getSessions().find { it.id == session.id }
                                        refreshTrigger++
                                    }
                                )

                                if (showExportFormatDialog) {
                                    ExportFormatChooserDialog(
                                        sheetCount = 1,
                                        universityName = session.universityName,
                                        isMultiSession = session.isMultiSession(),
                                        totalColumns = session.getTotalSessionsCount(),
                                        onDismiss = { showExportFormatDialog = false },
                                        onSelectFormat = { format ->
                                            showExportFormatDialog = false
                                            handleExportFormat(session, allSessionRecords, format, selectedMatrixCourse)
                                        }
                                    )
                                }
                            }
                        }

                        AppScreen.STUDENT_ROSTER -> {
                            StudentRosterScreen(
                                students = students,
                                customCourses = customCourses,
                                onBack = { currentScreen = AppScreen.HOME },
                                onAddStudent = { newStudent ->
                                    val saved = storage.addOrUpdateStudent(newStudent)
                                    refreshTrigger++
                                    Toast.makeText(this@MainActivity, "Saved: ${saved.fullName}", Toast.LENGTH_SHORT).show()
                                },
                                onDeleteStudent = { student ->
                                    val updated = students.filter { it.id != student.id }
                                    storage.saveStudents(updated)
                                    refreshTrigger++
                                },
                                onImportCsv = { csvText, uniId, dept, code, course ->
                                    val count = storage.importStudentsFromCsv(csvText, uniId, dept, code, course)
                                    refreshTrigger++
                                    Toast.makeText(this@MainActivity, "Imported $count students!", Toast.LENGTH_LONG).show()
                                },
                                lastScannedUid = lastScannedUid
                            )
                        }
                    }

                    if (showCardInspector) {
                        CardInspectorDialog(
                            inspectedCard = inspectedCardData,
                            onClear = { inspectedCardData = null },
                            onDismiss = {
                                showCardInspector = false
                                inspectedCardData = null
                            }
                        )
                    }

                    savedDownloadsInfo?.let { info ->
                        SavedDownloadsDialog(
                            state = info,
                            onShareCopy = {
                                savedDownloadsInfo = null
                                SheetExporter.shareFiles(this@MainActivity, info.files, info.mimeType)
                            },
                            onDismiss = { savedDownloadsInfo = null }
                        )
                    }
                }
            }
        }
    }

    private fun handleExportFormat(
        session: AttendanceSession,
        records: List<AttendanceRecord>,
        format: ExportFormat,
        courseFilter: String? = null
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownloadAction = { executeDownload(session, records, format, courseFilter) }
            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        executeDownload(session, records, format, courseFilter)
    }

    private fun executeDownload(
        session: AttendanceSession,
        records: List<AttendanceRecord>,
        format: ExportFormat,
        courseFilter: String? = null
    ) {
        lifecycleScope.launch {
            val savedResults = withContext(Dispatchers.IO) {
                val files = when (format) {
                    ExportFormat.EXCEL -> SheetExporter.exportMultiCourseExcel(this@MainActivity, session, records, courseFilter)
                    ExportFormat.PDF -> listOf(SheetExporter.exportPdf(this@MainActivity, session, records, courseFilter))
                    ExportFormat.WORD -> SheetExporter.exportMultiCourseWord(this@MainActivity, session, records, courseFilter)
                    ExportFormat.CSV -> SheetExporter.exportMultiCourseCsv(this@MainActivity, session, records, courseFilter)
                }
                SheetExporter.saveFilesToDownloads(this@MainActivity, files, format.mimeType)
            }
            savedDownloadsInfo = SavedDownloadsDialogState(
                format = format,
                results = savedResults,
                files = savedResults.map { it.cacheFile },
                mimeType = format.mimeType
            )
            Toast.makeText(
                this@MainActivity,
                "Saved ${savedResults.size} file(s) to Downloads/TapAttend",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onResume() {
        super.onResume()
        nfcHelper.enableForegroundDispatch()
    }

    override fun onPause() {
        super.onPause()
        nfcHelper.disableForegroundDispatch()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleNfcIntent(intent)
    }

    @Suppress("DEPRECATION")
    private fun handleNfcIntent(intent: Intent) {
        val action = intent.action ?: return
        if (action != NfcAdapter.ACTION_TAG_DISCOVERED &&
            action != NfcAdapter.ACTION_TECH_DISCOVERED &&
            action != NfcAdapter.ACTION_NDEF_DISCOVERED
        ) {
            return
        }

        val tag = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(NfcAdapter.EXTRA_TAG, Tag::class.java)
        } else {
            intent.getParcelableExtra(NfcAdapter.EXTRA_TAG)
        } ?: return

        if (isReadingNfc) return
        isReadingNfc = true

        val inInspector = showCardInspector
        val session = activeSession
        val screen = currentScreen
        val weekNum = if (session?.isMultiSession() == true) activeWeek else null

        lifecycleScope.launch {
            try {
                val (parsedData, tapResult) = withContext<Pair<ParsedCardData, AttendanceStorage.RecordResult?>>(Dispatchers.IO) {
                    val parsed = nfcHelper.parseStudentCard(tag, intent, quickMode = !inInspector)
                    if (inInspector || session == null || screen != AppScreen.LIVE_SCAN) {
                        Pair(parsed, null)
                    } else {
                        val initialRes = storage.recordTapForSession(session, parsed.cardUid, weekNum)
                        val finalRes = if (initialRes is AttendanceStorage.RecordResult.UnknownCard && parsed.hasLocalStudentData) {
                            storage.enrollAndRecordTap(
                                session = session,
                                cardUid = parsed.cardUid,
                                weekNumber = weekNum,
                                newRegNumber = parsed.suggestedRegNumber,
                                newFullName = parsed.suggestedName,
                                universityId = session.universityId,
                                universityName = session.universityName,
                                department = parsed.suggestedDepartment ?: session.department,
                                courseCode = parsed.suggestedCourseCode ?: session.courseCode,
                                courseName = parsed.suggestedCourse ?: session.allowedCourses.firstOrNull() ?: "General Programme"
                            )
                        } else {
                            initialRes
                        }
                        Pair(parsed, finalRes)
                    }
                }

                lastScannedUid = parsedData.cardUid

                if (inInspector) {
                    inspectedCardData = parsedData
                    if (parsedData.hasLocalStudentData || !parsedData.ndefText.isNullOrBlank()) {
                        nfcHelper.playSuccessFeedback()
                        Toast.makeText(this@MainActivity, "Local card data read: ${parsedData.memorySource}", Toast.LENGTH_SHORT).show()
                    } else {
                        nfcHelper.playDuplicateWarningFeedback()
                        Toast.makeText(this@MainActivity, "Card UID read (${parsedData.cardUid}) — memory locked/empty", Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }

                if (session == null || screen != AppScreen.LIVE_SCAN) {
                    val summary = if (parsedData.hasLocalStudentData) {
                        "Read locally: ${parsedData.suggestedName} (${parsedData.suggestedRegNumber})"
                    } else {
                        "NFC Card Scanned: ${parsedData.cardUid}"
                    }
                    Toast.makeText(this@MainActivity, summary, Toast.LENGTH_SHORT).show()
                    return@launch
                }

                if (tapResult != null) {
                    handleRecordResult(tapResult, parsedData, allowAutoEnrollFromCard = false)
                }
            } finally {
                isReadingNfc = false
            }
        }
    }

    private fun handleRecordResult(
        result: AttendanceStorage.RecordResult,
        cardData: ParsedCardData,
        allowAutoEnrollFromCard: Boolean = true
    ) {
        when (result) {
            is AttendanceStorage.RecordResult.Success -> {
                nfcHelper.playSuccessFeedback()
                lastScanResult = ScanBannerState("VERIFIED: ${result.student.fullName}", result.record)
                refreshTrigger++
            }
            is AttendanceStorage.RecordResult.Duplicate -> {
                nfcHelper.playDuplicateWarningFeedback()
                lastScanResult = ScanBannerState("ALREADY SCANNED TODAY", result.record)
                Toast.makeText(this, "${result.student.fullName} is already marked present!", Toast.LENGTH_SHORT).show()
            }
            is AttendanceStorage.RecordResult.WrongCourse -> {
                nfcHelper.playUnrecognizedStudentFeedback()
                lastScanResult = ScanBannerState(
                    status = "WRONG_COURSE: ${result.student.courseName}",
                    record = null,
                    blockedStudent = result.student
                )
                Toast.makeText(
                    this,
                    "Blocked: ${result.student.fullName} belongs to ${result.student.courseName}",
                    Toast.LENGTH_LONG
                ).show()
            }
            is AttendanceStorage.RecordResult.UnknownCard -> {
                val session = activeSession
                if (allowAutoEnrollFromCard && session != null && cardData.hasLocalStudentData) {
                    val weekNum = if (session.isMultiSession()) activeWeek else null
                    val autoRes = storage.enrollAndRecordTap(
                        session = session,
                        cardUid = cardData.cardUid,
                        weekNumber = weekNum,
                        newRegNumber = cardData.suggestedRegNumber,
                        newFullName = cardData.suggestedName,
                        universityId = session.universityId,
                        universityName = session.universityName,
                        department = cardData.suggestedDepartment ?: session.department,
                        courseCode = cardData.suggestedCourseCode ?: session.courseCode,
                        courseName = cardData.suggestedCourse ?: session.allowedCourses.firstOrNull() ?: "General Programme"
                    )
                    handleRecordResult(autoRes, cardData, allowAutoEnrollFromCard = false)
                } else {
                    nfcHelper.playUnrecognizedStudentFeedback()
                    lastScanResult = ScanBannerState("UNKNOWN CARD: ${result.cardUid}", null)
                    pendingCardToEnroll = cardData
                }
            }
        }
    }
}

data class SavedDownloadsDialogState(
    val format: ExportFormat,
    val results: List<SavedDownloadResult>,
    val files: List<java.io.File>,
    val mimeType: String
)

@Composable
fun SavedDownloadsDialog(
    state: SavedDownloadsDialogState,
    onShareCopy: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                Icons.Default.DownloadDone,
                contentDescription = null,
                tint = Color(0xFF059669),
                modifier = Modifier.size(32.dp)
            )
        },
        title = {
            Text(
                "Saved to Device Storage",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "${state.results.size} ${state.format.displayName} file${if (state.results.size > 1) "s" else ""} downloaded to:",
                    fontSize = 12.sp,
                    color = Color(0xFF475569)
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFFECFDF5),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "Downloads/TapAttend/",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        color = Color(0xFF065F46),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
                state.results.forEach { res ->
                    Text(
                        "• ${res.displayName}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFF0F172A)
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("Done")
            }
        },
        dismissButton = {
            TextButton(onClick = onShareCopy) {
                Text("Share Copy")
            }
        }
    )
}

@Composable
fun ExportFormatChooserDialog(
    sheetCount: Int,
    universityName: String,
    isMultiSession: Boolean = false,
    totalColumns: Int = 1,
    onDismiss: () -> Unit,
    onSelectFormat: (ExportFormat) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Download Attendance Sheet(s)", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (isMultiSession) {
                        "Downloads $sheetCount consolidated sheet${if (sheetCount > 1) "s" else ""} to Downloads/TapAttend with all $totalColumns weeks in columns (Present / Absent) and $universityName logo."
                    } else {
                        "Downloads $sheetCount sheet${if (sheetCount > 1) "s" else ""} directly to Downloads/TapAttend with $universityName logo."
                    },
                    fontSize = 12.sp
                )

                ExportOptionItem(
                    title = "PDF Document (.pdf)",
                    subtitle = if (isMultiSession) {
                        "Landscape A4 matrix with all $totalColumns weeks & school logo"
                    } else {
                        "$sheetCount A4 sheet${if (sheetCount > 1) "s" else ""} with university logo"
                    },
                    icon = Icons.Default.Print,
                    color = Color(0xFFDC2626),
                    onClick = { onSelectFormat(ExportFormat.PDF) }
                )

                ExportOptionItem(
                    title = "Excel Spreadsheet (.xls)",
                    subtitle = "$sheetCount formatted workbook${if (sheetCount > 1) "s" else ""} saved to Downloads",
                    icon = Icons.Default.DateRange,
                    color = Color(0xFF107C41),
                    onClick = { onSelectFormat(ExportFormat.EXCEL) }
                )

                ExportOptionItem(
                    title = "Microsoft Word (.doc)",
                    subtitle = "$sheetCount editable doc${if (sheetCount > 1) "s" else ""} with school logo",
                    icon = Icons.Default.Description,
                    color = Color(0xFF185ABD),
                    onClick = { onSelectFormat(ExportFormat.WORD) }
                )

                ExportOptionItem(
                    title = "Standard CSV (.csv)",
                    subtitle = "$sheetCount comma-separated sheet${if (sheetCount > 1) "s" else ""} saved to Downloads",
                    icon = Icons.Default.List,
                    color = Color(0xFF0284C7),
                    onClick = { onSelectFormat(ExportFormat.CSV) }
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun ExportOptionItem(
    title: String,
    subtitle: String,
    icon: ImageVector,
    color: Color,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = color.copy(alpha = 0.08f),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = color,
                modifier = Modifier.size(34.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Text(title, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color(0xFF1E293B))
                Text(subtitle, fontSize = 11.sp, color = Color(0xFF64748B))
            }
        }
    }
}
