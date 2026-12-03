import {
  buildUniversityCrestSvg,
  getUniversityById,
  inferDepartmentFromCourse,
  isCourseMatch,
} from '../data/kenyanUniversities';
import {
  AttendanceRecord,
  AttendanceSession,
  ExportFormat,
  getColumnName,
  getTotalSessionsCount,
  isMultiSession,
  SESSION_TYPE_META,
  StudentMatrixRow,
} from '../types/tapattend';
import { getSchoolLogoDataUrl } from './schoolLogos';
import { computeSemesterMatrix } from './storage';

export interface CourseSheetGroup {
  courseName: string;
  records: AttendanceRecord[];
}

function escapeCsv(value: string): string {
  if (value.includes(',') || value.includes('"') || value.includes('\n')) {
    return `"${value.replace(/"/g, '""')}"`;
  }
  return value;
}

function escapeHtml(value: string): string {
  return value
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

function formatTime(ts: number): string {
  return new Date(ts).toLocaleTimeString([], {
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false,
  });
}

function slug(text: string): string {
  return text.replace(/[^a-zA-Z0-9]+/g, '_').replace(/^_|_$/g, '');
}

function downloadBlob(content: string, filename: string, mimeType: string): void {
  const blob = new Blob([content], { type: mimeType });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

function buildDocLogoHtml(session: AttendanceSession, size = 54): string {
  const customLogo = getSchoolLogoDataUrl(
    session.universityId,
    session.universityName
  );
  if (customLogo) {
    return `<img src="${customLogo}" width="${size}" height="${size}" style="width:${size}px;height:${size}px;object-fit:contain;" alt="${escapeHtml(
      session.universityName
    )}" />`;
  }
  const uni = getUniversityById(session.universityId);
  return buildUniversityCrestSvg(uni, size);
}

/**
 * Splits attendance records strictly by single course so every generated/printed
 * sheet only contains students of ONE course. If multiple courses exist in the
 * session (common unit), returns 1 sheet group per registered course.
 */
export function getCourseSheetGroups(
  session: AttendanceSession,
  records: AttendanceRecord[],
  courseFilter?: string
): CourseSheetGroup[] {
  const courseList: string[] = [];

  for (const c of session.allowedCourses) {
    const trimmed = c.trim();
    if (trimmed && !courseList.some((existing) => isCourseMatch(existing, trimmed))) {
      courseList.push(trimmed);
    }
  }

  for (const r of records) {
    const rc = (r.studentCourse || '').trim();
    if (rc && !courseList.some((existing) => isCourseMatch(existing, rc))) {
      courseList.push(rc);
    }
  }

  if (courseList.length === 0) {
    courseList.push('General Programme');
  }

  const filteredCourses = courseFilter
    ? courseList.filter((c) => isCourseMatch(c, courseFilter))
    : courseList;
  const finalCourses = filteredCourses.length > 0 ? filteredCourses : courseList;

  return finalCourses.map((courseName) => ({
    courseName,
    records: records.filter((r) =>
      isCourseMatch(r.studentCourse || '', courseName)
    ),
  }));
}

export function exportSingleSessionCsv(
  session: AttendanceSession,
  records: AttendanceRecord[],
  courseFilter?: string
): number {
  if (isMultiSession(session)) {
    return exportSemesterMatrixCsv(session, courseFilter);
  }

  const groups = getCourseSheetGroups(session, records, courseFilter);
  const safeCode = slug(session.courseCode);

  groups.forEach((group) => {
    const lines: string[] = [
      `${escapeCsv(session.universityName)}`,
      'OFFICIAL ATTENDANCE REPORT',
      `Course / Programme,${escapeCsv(group.courseName)}`,
      `Department,${escapeCsv(session.department)}`,
      `Unit / Sheet Title,${escapeCsv(session.courseCode)} - ${escapeCsv(session.title)}`,
      `Session Type,${escapeCsv(SESSION_TYPE_META[session.sessionType].displayName)}`,
      `Venue,${escapeCsv(session.venue)}`,
      `Instructor / Class Rep,${escapeCsv(session.instructorName)}`,
      `Total Present,${group.records.length}`,
      `Generated On,${new Date().toLocaleString()}`,
      '',
    ];

    const customHeaders = session.customColumns.map(escapeCsv).join(',');
    lines.push(
      `S/N,Registration Number,Full Name,Course,NFC Card UID,Time In,Status${
        customHeaders ? `,${customHeaders}` : ''
      },Digital Attestation`
    );

    group.records.forEach((r, idx) => {
      const customVals = session.customColumns
        .map((c) => escapeCsv(r.customValues[c] || ''))
        .join(',');
      lines.push(
        `${idx + 1},${escapeCsv(r.regNumber)},${escapeCsv(r.studentName)},${escapeCsv(
          group.courseName
        )},${r.studentCardUid},${formatTime(r.timestamp)},${r.status}${
          customVals ? `,${customVals}` : ''
        },${r.attestationToken}`
      );
    });

    downloadBlob(
      lines.join('\n'),
      `${safeCode}_${slug(group.courseName)}_Attendance.csv`,
      'text/csv;charset=utf-8;'
    );
  });

  return groups.length;
}

/**
 * Consolidated Single-Sheet Multi-Week CSV:
 * All weeks appear as columns, Reg No & Full Name once along each row,
 * and each week column shows only Present / Absent.
 */
export function exportSemesterMatrixCsv(
  session: AttendanceSession,
  courseFilter?: string
): number {
  const courses = courseFilter
    ? [courseFilter]
    : session.allowedCourses.length > 0
    ? session.allowedCourses
    : ['General Programme'];
  const safeCode = slug(session.courseCode);
  const totalSessions = Math.max(1, getTotalSessionsCount(session));

  courses.forEach((courseName) => {
    const matrix: StudentMatrixRow[] = computeSemesterMatrix(session, courseName);
    const deptName =
      inferDepartmentFromCourse(courseName) || session.department;

    const lines: string[] = [
      `${escapeCsv(session.universityName)}`,
      'ATTENDANCE SHEET',
      `Course / Programme,${escapeCsv(courseName)}`,
      `Department,${escapeCsv(deptName)}`,
      `Unit,${escapeCsv(session.courseCode)} - ${escapeCsv(session.title)}`,
      `Venue,${escapeCsv(session.venue)}`,
      `Lecturer / Class Rep,${escapeCsv(session.instructorName)}`,
      `Report Date,${new Date().toLocaleString()}`,
      '',
    ];

    const colHeaders = Array.from({ length: totalSessions }, (_, i) =>
      escapeCsv(getColumnName(session, i + 1))
    ).join(',');

    lines.push(`S/N,Registration Number,Full Name,${colHeaders}`);

    matrix.forEach((row, idx) => {
      const cells = Array.from({ length: totalSessions }, (_, i) =>
        row.attendanceBySession[i + 1] ? 'Present' : 'Absent'
      ).join(',');
      lines.push(
        `${idx + 1},${escapeCsv(row.student.regNumber)},${escapeCsv(
          row.student.fullName
        )},${cells}`
      );
    });

    downloadBlob(
      lines.join('\n'),
      `${safeCode}_${slug(courseName)}_Attendance_Sheet.csv`,
      'text/csv;charset=utf-8;'
    );
  });

  return courses.length;
}

export function exportExcelXls(
  session: AttendanceSession,
  records: AttendanceRecord[],
  courseFilter?: string
): number {
  if (isMultiSession(session)) {
    return exportMultiWeekExcelXls(session, records, courseFilter);
  }

  const groups = getCourseSheetGroups(session, records, courseFilter);
  const safeCode = slug(session.courseCode);
  const uni = getUniversityById(session.universityId);

  groups.forEach((group) => {
    const rowsHtml = group.records
      .map(
        (r, idx) => `
      <tr>
        <td align="center">${idx + 1}</td>
        <td><b>${escapeHtml(r.regNumber)}</b></td>
        <td>${escapeHtml(r.studentName)}</td>
        <td align="center">${escapeHtml(r.studentCardUid)}</td>
        <td align="center">${formatTime(r.timestamp)}</td>
        <td align="center" style="color:#059669;font-weight:bold;">${escapeHtml(r.status)}</td>
        <td align="center" style="font-family:Courier New;">${escapeHtml(r.attestationToken)}</td>
      </tr>`
      )
      .join('');

    const html = `
    <html xmlns:o="urn:schemas-microsoft-com:office:office" xmlns:x="urn:schemas-microsoft-com:office:excel" xmlns="http://www.w3.org/TR/REC-html40">
    <head>
      <meta http-equiv="Content-Type" content="text/html; charset=UTF-8">
      <style>
        td, th { font-family: Calibri, Arial; font-size: 11pt; }
        .uni { background-color: ${uni.primaryColor}; color: #FFFFFF; font-weight: bold; text-align: center; font-size: 14pt; }
        .hdr { background-color: #0284C7; color: #FFFFFF; font-weight: bold; text-align: center; }
        .subhdr { background-color: #F1F5F9; font-weight: bold; }
        .meta { font-weight: bold; background-color: #E0F2FE; }
      </style>
    </head>
    <body>
      <table border="1" cellspacing="0" cellpadding="4">
        <tr><td colspan="7" class="uni">${escapeHtml(session.universityName)}</td></tr>
        <tr><td colspan="7" class="hdr" style="font-size:12pt;">${escapeHtml(group.courseName)} — ${escapeHtml(session.courseCode)}: ${escapeHtml(session.title)}</td></tr>
        <tr><td colspan="2" class="meta">Department:</td><td colspan="5">${escapeHtml(session.department)}</td></tr>
        <tr><td colspan="2" class="meta">Venue:</td><td colspan="5">${escapeHtml(session.venue)}</td></tr>
        <tr><td colspan="2" class="meta">Instructor / Rep:</td><td colspan="5">${escapeHtml(session.instructorName)}</td></tr>
        <tr><td colspan="2" class="meta">Total Present:</td><td colspan="5">${group.records.length} Students</td></tr>
        <tr><td colspan="2" class="meta">Date:</td><td colspan="5">${new Date().toLocaleString()}</td></tr>
        <tr><td colspan="7"></td></tr>
        <tr class="subhdr">
          <th>S/N</th><th>Registration No.</th><th>Student Name</th><th>NFC Card UID</th><th>Time In</th><th>Status</th><th>Digital Attestation</th>
        </tr>
        ${rowsHtml}
      </table>
    </body>
    </html>`;

    downloadBlob(
      html,
      `${safeCode}_${slug(group.courseName)}_Attendance.xls`,
      'application/vnd.ms-excel'
    );
  });

  return groups.length;
}

function exportMultiWeekExcelXls(
  session: AttendanceSession,
  records: AttendanceRecord[],
  courseFilter?: string
): number {
  const groups = getCourseSheetGroups(session, records, courseFilter);
  const safeCode = slug(session.courseCode);
  const uni = getUniversityById(session.universityId);
  const totalSessions = Math.max(1, getTotalSessionsCount(session));
  const totalCols = 3 + totalSessions;

  groups.forEach((group) => {
    const matrix = computeSemesterMatrix(session, group.courseName);
    const deptName =
      inferDepartmentFromCourse(group.courseName) || session.department;

    const weekHeaders = Array.from(
      { length: totalSessions },
      (_, i) => `<th>${escapeHtml(getColumnName(session, i + 1))}</th>`
    ).join('');

    const rowsHtml = matrix
      .map((row, idx) => {
        const weekCells = Array.from({ length: totalSessions }, (_, i) => {
          const present = row.attendanceBySession[i + 1] === true;
          return present
            ? `<td align="center" style="color:#15803D;font-weight:bold;background-color:#ECFDF5;">Present</td>`
            : `<td align="center" style="color:#94A3B8;">Absent</td>`;
        }).join('');
        return `
      <tr>
        <td align="center">${idx + 1}</td>
        <td><b>${escapeHtml(row.student.regNumber)}</b></td>
        <td>${escapeHtml(row.student.fullName)}</td>
        ${weekCells}
      </tr>`;
      })
      .join('');

    const html = `
    <html xmlns:o="urn:schemas-microsoft-com:office:office" xmlns:x="urn:schemas-microsoft-com:office:excel" xmlns="http://www.w3.org/TR/REC-html40">
    <head>
      <meta http-equiv="Content-Type" content="text/html; charset=UTF-8">
      <style>
        td, th { font-family: Calibri, Arial; font-size: 10.5pt; }
        .uni { background-color: ${uni.primaryColor}; color: #FFFFFF; font-weight: bold; text-align: center; font-size: 13pt; }
        .hdr { background-color: #0284C7; color: #FFFFFF; font-weight: bold; text-align: center; }
        .subhdr { background-color: #F1F5F9; font-weight: bold; text-align: center; }
        .meta { font-weight: bold; background-color: #E0F2FE; }
      </style>
    </head>
    <body>
      <table border="1" cellspacing="0" cellpadding="4">
        <tr><td colspan="${totalCols}" class="uni">${escapeHtml(session.universityName)}</td></tr>
        <tr><td colspan="${totalCols}" class="hdr">${escapeHtml(deptName)} — ${escapeHtml(group.courseName)}</td></tr>
        <tr><td colspan="2" class="meta">Unit / Session:</td><td colspan="${totalCols - 2}">${escapeHtml(session.courseCode)}: ${escapeHtml(session.title)}</td></tr>
        <tr><td colspan="2" class="meta">Venue &amp; Instructor:</td><td colspan="${totalCols - 2}">${escapeHtml(session.venue)} &bull; ${escapeHtml(session.instructorName)}</td></tr>
        <tr><td colspan="2" class="meta">Date:</td><td colspan="${totalCols - 2}">${new Date().toLocaleString()}</td></tr>
        <tr><td colspan="${totalCols}"></td></tr>
        <tr class="subhdr">
          <th>S/N</th><th>Registration No.</th><th>Full Name</th>${weekHeaders}
        </tr>
        ${rowsHtml}
      </table>
    </body>
    </html>`;

    downloadBlob(
      html,
      `${safeCode}_${slug(group.courseName)}_Attendance_Sheet.xls`,
      'application/vnd.ms-excel'
    );
  });

  return groups.length;
}

export function exportWordDoc(
  session: AttendanceSession,
  records: AttendanceRecord[],
  courseFilter?: string
): number {
  if (isMultiSession(session)) {
    return exportMultiWeekWordDoc(session, records, courseFilter);
  }

  const groups = getCourseSheetGroups(session, records, courseFilter);
  const safeCode = slug(session.courseCode);
  const uni = getUniversityById(session.universityId);
  const logoHtml = buildDocLogoHtml(session, 54);

  groups.forEach((group) => {
    const rowsHtml = group.records
      .map(
        (r, idx) => `
      <tr>
        <td>${idx + 1}</td>
        <td><b>${escapeHtml(r.regNumber)}</b></td>
        <td>${escapeHtml(r.studentName)}</td>
        <td>${formatTime(r.timestamp)}</td>
        <td style="color:#15803D;font-weight:bold;">${escapeHtml(r.status)}</td>
        <td style="font-family:Courier New;font-size:9pt;">SHA256:${escapeHtml(r.attestationToken)}</td>
      </tr>`
      )
      .join('');

    const html = `
    <html xmlns:w="urn:schemas-microsoft-com:office:word" xmlns="http://www.w3.org/TR/REC-html40">
    <head>
      <meta http-equiv="Content-Type" content="text/html; charset=UTF-8">
      <title>${escapeHtml(session.courseCode)} - ${escapeHtml(group.courseName)}</title>
      <style>
        body { font-family: Calibri, serif; font-size: 11pt; margin: 0.7in; }
        .header-row { display: flex; align-items: center; gap: 12pt; border-bottom: 2pt solid ${uni.primaryColor}; padding-bottom: 8pt; margin-bottom: 10pt; }
        h1 { color: ${uni.primaryColor}; font-size: 15pt; margin: 0; }
        h2 { color: #0284C7; font-size: 13pt; margin: 4pt 0; }
        p.subtitle { color: #475569; font-size: 10pt; margin: 2pt 0; }
        table { width: 100%; border-collapse: collapse; margin-top: 12pt; }
        th, td { border: 1pt solid #CBD5E1; padding: 6pt; font-size: 10pt; }
        th { background-color: #F8FAFC; color: #0F172A; text-align: left; }
      </style>
    </head>
    <body>
      <div class="header-row">
        <div>${logoHtml}</div>
        <div>
          <h1>${escapeHtml(session.universityName)}</h1>
          <p class="subtitle"><strong>Department:</strong> ${escapeHtml(session.department)}</p>
          <h2>${escapeHtml(group.courseName)} — ${escapeHtml(session.courseCode)}: ${escapeHtml(session.title)}</h2>
        </div>
      </div>
      <p><strong>Venue:</strong> ${escapeHtml(session.venue)} &nbsp;|&nbsp; <strong>Instructor:</strong> ${escapeHtml(session.instructorName)} &nbsp;|&nbsp; <strong>Present:</strong> ${group.records.length}</p>
      <p><strong>Date:</strong> ${new Date().toLocaleString()}</p>
      <table>
        <thead>
          <tr><th>#</th><th>Registration No.</th><th>Student Name</th><th>Time In</th><th>Status</th><th>Digital Attestation</th></tr>
        </thead>
        <tbody>${rowsHtml}</tbody>
      </table>
    </body>
    </html>`;

    downloadBlob(
      html,
      `${safeCode}_${slug(group.courseName)}_Attendance.doc`,
      'application/msword'
    );
  });

  return groups.length;
}

function exportMultiWeekWordDoc(
  session: AttendanceSession,
  records: AttendanceRecord[],
  courseFilter?: string
): number {
  const groups = getCourseSheetGroups(session, records, courseFilter);
  const safeCode = slug(session.courseCode);
  const uni = getUniversityById(session.universityId);
  const logoHtml = buildDocLogoHtml(session, 54);
  const totalSessions = Math.max(1, getTotalSessionsCount(session));

  groups.forEach((group) => {
    const matrix = computeSemesterMatrix(session, group.courseName);
    const deptName =
      inferDepartmentFromCourse(group.courseName) || session.department;

    const weekHeaders = Array.from(
      { length: totalSessions },
      (_, i) => `<th>${escapeHtml(getColumnName(session, i + 1))}</th>`
    ).join('');

    const rowsHtml = matrix
      .map((row, idx) => {
        const weekCells = Array.from({ length: totalSessions }, (_, i) => {
          const present = row.attendanceBySession[i + 1] === true;
          return present
            ? `<td class="present">Present</td>`
            : `<td class="absent">Absent</td>`;
        }).join('');
        return `
      <tr>
        <td align="center">${idx + 1}</td>
        <td><b>${escapeHtml(row.student.regNumber)}</b></td>
        <td>${escapeHtml(row.student.fullName)}</td>
        ${weekCells}
      </tr>`;
      })
      .join('');

    const html = `
    <html xmlns:w="urn:schemas-microsoft-com:office:word" xmlns="http://www.w3.org/TR/REC-html40">
    <head>
      <meta http-equiv="Content-Type" content="text/html; charset=UTF-8">
      <title>${escapeHtml(session.courseCode)} - ${escapeHtml(group.courseName)}</title>
      <style>
        @page { size: A4 landscape; margin: 0.45in; }
        body { font-family: Calibri, Arial, sans-serif; font-size: 9.5pt; margin: 0.45in; }
        .header-row { display: flex; align-items: center; gap: 12pt; border-bottom: 2pt solid ${uni.primaryColor}; padding-bottom: 8pt; margin-bottom: 8pt; }
        h1 { color: ${uni.primaryColor}; font-size: 14pt; margin: 0; }
        h2 { color: #0284C7; font-size: 12pt; margin: 3pt 0; }
        p.subtitle { color: #475569; font-size: 9.5pt; margin: 2pt 0; }
        table { width: 100%; border-collapse: collapse; margin-top: 10pt; }
        th, td { border: 1pt solid #CBD5E1; padding: 4pt; font-size: 8.5pt; }
        th { background-color: #F1F5F9; color: #0F172A; text-align: center; }
        .left { text-align: left; }
        .present { color: #15803D; font-weight: bold; text-align: center; }
        .absent { color: #94A3B8; text-align: center; }
      </style>
    </head>
    <body>
      <div class="header-row">
        <div>${logoHtml}</div>
        <div>
          <h1>${escapeHtml(session.universityName)}</h1>
          <p class="subtitle"><strong>Department:</strong> ${escapeHtml(deptName)}</p>
          <h2>${escapeHtml(group.courseName)} — ${escapeHtml(session.courseCode)}: ${escapeHtml(session.title)}</h2>
        </div>
      </div>
      <p><strong>Venue:</strong> ${escapeHtml(session.venue)} &nbsp;|&nbsp; <strong>Instructor:</strong> ${escapeHtml(session.instructorName)} &nbsp;|&nbsp; <strong>Students:</strong> ${matrix.length} &nbsp;|&nbsp; <strong>Date:</strong> ${new Date().toLocaleString()}</p>
      <table>
        <thead>
          <tr><th>S/N</th><th class="left">Registration No.</th><th class="left">Full Name</th>${weekHeaders}</tr>
        </thead>
        <tbody>${rowsHtml}</tbody>
      </table>
    </body>
    </html>`;

    downloadBlob(
      html,
      `${safeCode}_${slug(group.courseName)}_Attendance_Sheet.doc`,
      'application/msword'
    );
  });

  return groups.length;
}

export function handleExportFormat(
  format: ExportFormat,
  session: AttendanceSession,
  records: AttendanceRecord[],
  onRequestPdfPreview: () => void,
  courseFilter?: string
): number {
  switch (format) {
    case ExportFormat.EXCEL:
      return exportExcelXls(session, records, courseFilter);
    case ExportFormat.WORD:
      return exportWordDoc(session, records, courseFilter);
    case ExportFormat.CSV:
      return exportSingleSessionCsv(session, records, courseFilter);
    case ExportFormat.PDF:
      onRequestPdfPreview();
      return getCourseSheetGroups(session, records, courseFilter).length;
  }
}
