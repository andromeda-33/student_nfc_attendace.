import React, { useMemo, useRef, useState } from 'react';
import {
  Calendar,
  Download,
  FileSpreadsheet,
  FileText,
  ImagePlus,
  List,
  Printer,
  X,
} from 'lucide-react';
import {
  getUniversityById,
  inferDepartmentFromCourse,
} from '../data/kenyanUniversities';
import {
  AttendanceRecord,
  AttendanceSession,
  ExportFormat,
  getColumnName,
  getTotalSessionsCount,
  isMultiSession,
} from '../types/tapattend';
import { getCourseSheetGroups, handleExportFormat } from '../utils/exporter';
import {
  hasCustomSchoolLogo,
  saveSchoolLogoFromFile,
  SCHOOL_LOGOS_UPDATED_EVENT,
} from '../utils/schoolLogos';
import { computeSemesterMatrix } from '../utils/storage';
import { SchoolLogoBadge } from './SchoolLogoBadge';

interface DownloadSheetModalProps {
  session: AttendanceSession;
  allRecords: AttendanceRecord[];
  courseFilter?: string;
  onDismiss: () => void;
  onNotify?: (msg: string) => void;
}

export const DownloadSheetModal: React.FC<DownloadSheetModalProps> = ({
  session,
  allRecords,
  courseFilter,
  onDismiss,
  onNotify,
}) => {
  const [showPdfPreview, setShowPdfPreview] = useState(false);
  const [, setLogoRev] = useState(0);
  const logoInputRef = useRef<HTMLInputElement | null>(null);

  React.useEffect(() => {
    const h = () => setLogoRev((r) => r + 1);
    window.addEventListener(SCHOOL_LOGOS_UPDATED_EVENT, h);
    return () => window.removeEventListener(SCHOOL_LOGOS_UPDATED_EVENT, h);
  }, []);

  const multi = isMultiSession(session);
  const totalSessions = Math.max(1, getTotalSessionsCount(session));
  const uni = useMemo(
    () => getUniversityById(session.universityId),
    [session.universityId]
  );
  const hasCustomLogo = hasCustomSchoolLogo(
    session.universityId,
    session.universityName
  );
  const courseSheetGroups = useMemo(
    () => getCourseSheetGroups(session, allRecords, courseFilter),
    [session, allRecords, courseFilter]
  );

  const formatTime = (ts: number) =>
    new Date(ts).toLocaleTimeString([], {
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
      hour12: false,
    });

  const handleLogoFileChange = async (
    e: React.ChangeEvent<HTMLInputElement>
  ) => {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;
    try {
      await saveSchoolLogoFromFile(
        file,
        session.universityId,
        session.universityName
      );
      onNotify?.(`Saved logo for ${session.universityName}`);
    } catch {
      onNotify?.('Could not read selected image file.');
    }
  };

  if (showPdfPreview) {
    return (
      <div className="fixed inset-0 z-50 bg-slate-900/60 flex items-center justify-center p-4 print:static print:bg-white print:p-0">
        {multi && (
          <style media="print">{`@page { size: A4 landscape; margin: 10mm; }`}</style>
        )}
        <div className="bg-white rounded-2xl shadow-2xl w-full max-w-5xl max-h-[92vh] flex flex-col overflow-hidden print:shadow-none print:max-h-none print:rounded-none print:max-w-none">
          <div className="px-5 py-3 border-b border-slate-200 flex items-center justify-between print:hidden">
            <div className="flex items-center gap-2 font-bold text-slate-800 text-sm">
              <FileSpreadsheet className="w-4 h-4 text-[#0284C7]" />
              <span>
                {multi ? 'Consolidated Multi-Week Sheet' : 'A4 Print Preview'} —{' '}
                {courseSheetGroups.length} Course Sheet
                {courseSheetGroups.length > 1 ? 's' : ''}
              </span>
            </div>
            <div className="flex items-center gap-2">
              <button
                type="button"
                onClick={() => window.print()}
                className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-lg bg-[#0284C7] hover:bg-[#0369A1] text-white text-xs font-semibold cursor-pointer"
              >
                <Printer className="w-4 h-4" />
                Download PDF / Print ({courseSheetGroups.length} Sheet
                {courseSheetGroups.length > 1 ? 's' : ''})
              </button>
              <button
                type="button"
                onClick={() => {
                  setShowPdfPreview(false);
                  onDismiss();
                }}
                className="p-2 rounded-lg text-slate-500 hover:bg-slate-100 cursor-pointer"
                aria-label="Close preview"
              >
                <X className="w-4 h-4" />
              </button>
            </div>
          </div>

          <div className="p-5 sm:p-8 overflow-y-auto space-y-10 text-slate-900 print:p-0 print:space-y-0">
            {courseSheetGroups.map((group, sheetIdx) => {
              const matrixRows = multi
                ? computeSemesterMatrix(session, group.courseName)
                : [];
              const deptName =
                inferDepartmentFromCourse(group.courseName) ||
                session.department;

              return (
                <div
                  key={group.courseName}
                  className={`border border-slate-200 rounded-xl p-5 sm:p-7 print:border-0 print:rounded-none print:p-4 ${
                    sheetIdx < courseSheetGroups.length - 1
                      ? 'print:break-after-page'
                      : ''
                  }`}
                >
                  {/* University Name & Uploaded/Fallback Logo Header */}
                  <div
                    className="flex items-center gap-4 pb-3.5 mb-4 border-b-2"
                    style={{ borderColor: uni.primaryColor }}
                  >
                    <SchoolLogoBadge
                      universityId={session.universityId}
                      universityName={session.universityName}
                      size={54}
                    />
                    <div className="flex-1 min-w-0">
                      <h2
                        className="text-base sm:text-lg font-extrabold tracking-tight"
                        style={{ color: uni.primaryColor }}
                      >
                        {session.universityName}
                      </h2>
                      <p className="text-xs font-semibold text-slate-700">
                        {deptName}
                      </p>
                      <p className="text-xs text-slate-500 mt-0.5">
                        Course / Programme:{' '}
                        <strong className="text-slate-900">
                          {group.courseName}
                        </strong>
                      </p>
                    </div>
                    <div className="text-right text-[11px] text-slate-500 shrink-0 tabular-nums">
                      Sheet {sheetIdx + 1} of {courseSheetGroups.length}
                    </div>
                  </div>

                  <div className="mb-3.5 flex flex-wrap justify-between gap-2 text-xs">
                    <div>
                      <div className="font-bold text-sm text-[#0284C7]">
                        {session.courseCode}: {session.title}
                      </div>
                      <div className="text-slate-600 mt-0.5">
                        Venue: {session.venue} &nbsp;|&nbsp; Lecturer / Rep:{' '}
                        {session.instructorName}
                      </div>
                    </div>
                    <div className="text-right text-slate-600 tabular-nums">
                      <div>
                        {multi ? 'Students' : 'Present'}:{' '}
                        <strong>
                          {multi ? matrixRows.length : group.records.length}
                        </strong>
                      </div>
                      <div>{new Date().toLocaleDateString()}</div>
                    </div>
                  </div>

                  {multi ? (
                    <div className="overflow-x-auto">
                      <table className="w-full border-collapse text-[11px]">
                        <thead>
                          <tr className="bg-sky-50 border-y border-slate-300 text-[#0369A1]">
                            <th className="py-2 px-1.5 text-left border-x border-slate-200 whitespace-nowrap">
                              S/N
                            </th>
                            <th className="py-2 px-2 text-left border-r border-slate-200 whitespace-nowrap">
                              Reg Number
                            </th>
                            <th className="py-2 px-2 text-left border-r border-slate-200 whitespace-nowrap">
                              Full Name
                            </th>
                            {Array.from({ length: totalSessions }, (_, i) => (
                              <th
                                key={i}
                                className="py-2 px-1.5 text-center border-r border-slate-200 whitespace-nowrap"
                              >
                                {getColumnName(session, i + 1)}
                              </th>
                            ))}
                          </tr>
                        </thead>
                        <tbody className="divide-y divide-slate-200">
                          {matrixRows.length === 0 ? (
                            <tr>
                              <td
                                colSpan={3 + totalSessions}
                                className="py-6 text-center text-slate-400 italic"
                              >
                                No students recorded for {group.courseName} yet.
                              </td>
                            </tr>
                          ) : (
                            matrixRows.map((row, idx) => (
                              <tr
                                key={row.student.id}
                                className={
                                  idx % 2 === 1 ? 'bg-slate-50/70' : ''
                                }
                              >
                                <td className="py-1.5 px-1.5 border-x border-slate-200 tabular-nums">
                                  {idx + 1}
                                </td>
                                <td className="py-1.5 px-2 font-bold border-r border-slate-200 whitespace-nowrap">
                                  {row.student.regNumber}
                                </td>
                                <td className="py-1.5 px-2 border-r border-slate-200 whitespace-nowrap">
                                  {row.student.fullName}
                                </td>
                                {Array.from(
                                  { length: totalSessions },
                                  (_, i) => {
                                    const present =
                                      row.attendanceBySession[i + 1] === true;
                                    return (
                                      <td
                                        key={i}
                                        className={`py-1.5 px-1.5 text-center border-r border-slate-200 whitespace-nowrap ${
                                          present
                                            ? 'font-bold text-emerald-700 bg-emerald-50/50'
                                            : 'text-slate-400'
                                        }`}
                                      >
                                        {present ? 'Present' : 'Absent'}
                                      </td>
                                    );
                                  }
                                )}
                              </tr>
                            ))
                          )}
                        </tbody>
                      </table>
                    </div>
                  ) : (
                    <table className="w-full border-collapse text-xs">
                      <thead>
                        <tr className="bg-slate-100 border-y border-slate-300">
                          <th className="py-2 px-2 text-left">S/N</th>
                          <th className="py-2 px-2 text-left">Reg Number</th>
                          <th className="py-2 px-2 text-left">Student Name</th>
                          <th className="py-2 px-2 text-left">Time In</th>
                          <th className="py-2 px-2 text-left">
                            Attestation Token
                          </th>
                          <th className="py-2 px-2 text-left">Status</th>
                        </tr>
                      </thead>
                      <tbody className="divide-y divide-slate-200">
                        {group.records.length === 0 ? (
                          <tr>
                            <td
                              colSpan={6}
                              className="py-6 text-center text-slate-400 italic"
                            >
                              No students from {group.courseName} recorded in
                              this session yet.
                            </td>
                          </tr>
                        ) : (
                          group.records.map((r, idx) => (
                            <tr key={r.id}>
                              <td className="py-2 px-2 tabular-nums">
                                {idx + 1}
                              </td>
                              <td className="py-2 px-2 font-bold">
                                {r.regNumber}
                              </td>
                              <td className="py-2 px-2">{r.studentName}</td>
                              <td className="py-2 px-2 tabular-nums">
                                {formatTime(r.timestamp)}
                              </td>
                              <td className="py-2 px-2 font-mono">
                                {r.attestationToken}
                              </td>
                              <td className="py-2 px-2 font-bold text-emerald-700">
                                {r.status}
                              </td>
                            </tr>
                          ))
                        )}
                      </tbody>
                    </table>
                  )}
                </div>
              );
            })}
          </div>
        </div>
      </div>
    );
  }

  return (
    <div className="fixed inset-0 z-50 bg-slate-900/50 backdrop-blur-xs flex items-center justify-center p-4">
      <div className="bg-white rounded-2xl border border-slate-200 shadow-xl w-full max-w-md p-5 space-y-3.5">
        <div className="flex items-center justify-between">
          <div className="flex items-center gap-2">
            <Download className="w-5 h-5 text-[#0284C7]" />
            <h3 className="text-lg font-bold text-slate-900">
              Download Attendance Sheet(s)
            </h3>
          </div>
          <button
            type="button"
            onClick={onDismiss}
            className="p-1.5 rounded-lg text-slate-400 hover:bg-slate-100 cursor-pointer"
          >
            <X className="w-5 h-5" />
          </button>
        </div>

        <p className="text-xs text-slate-600 leading-relaxed">
          {multi ? (
            <>
              Downloads{' '}
              <strong>
                {courseSheetGroups.length} consolidated sheet
                {courseSheetGroups.length > 1 ? 's' : ''}
              </strong>{' '}
              with all <strong>{totalSessions} weeks</strong> as columns
              (Present / Absent) and <strong>{session.universityName}</strong>{' '}
              logo.
            </>
          ) : (
            <>
              Downloads{' '}
              <strong>
                {courseSheetGroups.length} sheet
                {courseSheetGroups.length > 1 ? 's' : ''}
              </strong>{' '}
              directly to your device with{' '}
              <strong>{session.universityName}</strong> logo.
            </>
          )}
        </p>

        {/* Inline School Logo Upload Shortcut */}
        <div className="flex items-center justify-between gap-2.5 rounded-xl bg-slate-50 border border-slate-200 p-2.5">
          <div className="flex items-center gap-2.5 min-w-0">
            <SchoolLogoBadge
              universityId={session.universityId}
              universityName={session.universityName}
              size={34}
            />
            <div className="min-w-0">
              <div className="text-xs font-bold text-slate-800 truncate">
                {hasCustomLogo ? 'Custom Logo Saved' : 'Default School Crest'}
              </div>
              <div className="text-[11px] text-slate-500 truncate">
                Remembered permanently for this school
              </div>
            </div>
          </div>
          <input
            ref={logoInputRef}
            type="file"
            accept="image/*"
            onChange={(e) => void handleLogoFileChange(e)}
            className="hidden"
          />
          <button
            type="button"
            onClick={() => logoInputRef.current?.click()}
            className="inline-flex items-center gap-1 px-2.5 py-1.5 rounded-lg bg-white border border-slate-300 hover:bg-slate-100 text-[11px] font-semibold text-slate-700 shrink-0 cursor-pointer"
          >
            <ImagePlus className="w-3.5 h-3.5 text-[#0284C7]" />
            <span>{hasCustomLogo ? 'Change' : 'Upload Logo'}</span>
          </button>
        </div>

        <div className="space-y-2">
          {[
            {
              fmt: ExportFormat.PDF,
              title: `PDF Document (${courseSheetGroups.length} Sheet${
                courseSheetGroups.length > 1 ? 's' : ''
              })`,
              sub: multi
                ? `Landscape A4 sheet with all ${totalSessions} weeks & school logo`
                : 'Clean A4 sheet with school logo',
              color: '#DC2626',
              icon: Printer,
            },
            {
              fmt: ExportFormat.EXCEL,
              title: 'Excel Spreadsheet (.xls)',
              sub: multi
                ? `Single workbook per course with ${totalSessions} week columns`
                : 'Formatted workbook per course downloaded to device',
              color: '#107C41',
              icon: Calendar,
            },
            {
              fmt: ExportFormat.WORD,
              title: 'Microsoft Word (.doc)',
              sub: multi
                ? `Landscape editable document with school logo & ${totalSessions} weeks`
                : 'Editable document per course with school logo',
              color: '#185ABD',
              icon: FileText,
            },
            {
              fmt: ExportFormat.CSV,
              title: 'Standard CSV (.csv)',
              sub: multi
                ? 'One CSV per course (Name, Reg No & Present/Absent per week)'
                : 'Comma-separated file downloaded to device',
              color: '#0284C7',
              icon: List,
            },
          ].map((item) => {
            const Icon = item.icon;
            return (
              <button
                key={item.fmt}
                type="button"
                onClick={() => {
                  const count = handleExportFormat(
                    item.fmt,
                    session,
                    allRecords,
                    () => setShowPdfPreview(true),
                    courseFilter
                  );
                  if (item.fmt !== ExportFormat.PDF) {
                    onNotify?.(
                      `Downloaded ${count} ${item.fmt} sheet${
                        count > 1 ? 's' : ''
                      } to your device.`
                    );
                    onDismiss();
                  }
                }}
                className="w-full text-left flex items-center gap-3 p-3 rounded-xl transition-colors cursor-pointer hover:opacity-95"
                style={{ backgroundColor: `${item.color}12` }}
              >
                <div
                  className="w-9 h-9 rounded-lg flex items-center justify-center text-white shrink-0"
                  style={{ backgroundColor: item.color }}
                >
                  <Icon className="w-4 h-4" />
                </div>
                <div>
                  <div className="text-sm font-bold text-slate-900">
                    {item.title}
                  </div>
                  <div className="text-xs text-slate-500">{item.sub}</div>
                </div>
              </button>
            );
          })}
        </div>
      </div>
    </div>
  );
};
