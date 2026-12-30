import type {
  BellScheduleSetup,
  SubjectAnalyticsItem,
  TeacherAnalyticsItem,
  TeacherSummaryItem,
  TimetableCell,
  ViolationDetailItem,
} from '../api/types';

export interface HighlightedSlotTarget {
  day: string;
  periodIndex: number; // 1-indexed period number, or -1 if diagnostic spans a whole day
}

export interface ParsedViolationNavigation {
  classIds: string[];
  teacherCodes: string[];
  slots: HighlightedSlotTarget[];
}

const ARABIC_TO_ROMAN: Record<string, string> = {
  '1': 'I',
  '2': 'II',
  '3': 'III',
  '4': 'IV',
  '5': 'V',
  '6': 'VI',
  '7': 'VII',
  '8': 'VIII',
  '9': 'IX',
  '10': 'X',
  '11': 'XI',
  '12': 'XII',
};

const ROMAN_TO_ARABIC: Record<string, string> = Object.fromEntries(
  Object.entries(ARABIC_TO_ROMAN).map(([k, v]) => [v, k])
);

function canonicalToken(raw: string): string {
  return raw.replace(/[^a-zA-Z0-9]/g, '').toUpperCase();
}

function toRomanClassVariants(raw: string): string[] {
  const token = canonicalToken(raw);
  const variants = new Set<string>([token]);

  const arabicMatch = token.match(/^(\d+)([A-Z]+)$/);
  if (arabicMatch && ARABIC_TO_ROMAN[arabicMatch[1]]) {
    variants.add(`${ARABIC_TO_ROMAN[arabicMatch[1]]}${arabicMatch[2]}`);
  }

  for (const [roman, arabic] of Object.entries(ROMAN_TO_ARABIC)) {
    if (token.startsWith(roman) && token.length > roman.length) {
      const rest = token.slice(roman.length);
      if (/^[A-Z]+$/.test(rest)) {
        variants.add(`${arabic}${rest}`);
      }
    }
  }

  return Array.from(variants);
}

/**
 * Resolves the 1-indexed teaching period number for a rendered grid cell column,
 * handling both regular days with recess and days with recess disabled ("NO BREAK"),
 * as well as shortened days (e.g., Saturday) where trailing cells are "---".
 */
export function getPeriodNumber(
  rowCells: TimetableCell[],
  cIdx: number,
  headers?: string[],
  dailyPeriods?: Record<string, number>,
  dayLabel?: string
): number | null {
  if (!rowCells || cIdx < 0 || cIdx >= rowCells.length) {
    return null;
  }

  const cell = rowCells[cIdx];
  if (!cell) return null;

  const fullUpper = (cell.fullText || '').trim().toUpperCase();
  const mainUpper = (cell.mainText || '').trim().toUpperCase();
  const subUpper = (cell.subText || '').trim().toUpperCase();

  if (
    cell.isRecess ||
    fullUpper === 'RECESS' ||
    fullUpper === 'NO BREAK' ||
    subUpper === 'NO BREAK' ||
    (mainUpper === '---' && subUpper === '')
  ) {
    return null;
  }

  let resolvedPeriod: number | null = null;

  // Prefer column header ("Day" is index 0, so cell cIdx aligns with headers[cIdx + 1])
  if (headers && cIdx + 1 < headers.length) {
    const header = (headers[cIdx + 1] || '').trim();
    if (/^RECESS\b/i.test(header)) {
      return null;
    }
    const match = header.match(/^Period\s+(\d+)/i);
    if (match) {
      resolvedPeriod = parseInt(match[1], 10);
    }
  }

  // Structural fallback counting break/placeholder columns strictly before cIdx
  if (resolvedPeriod === null) {
    let breakColumnsBefore = 0;
    for (let i = 0; i < cIdx; i++) {
      const prev = rowCells[i];
      if (!prev) continue;
      const prevFull = (prev.fullText || '').trim().toUpperCase();
      const prevSub = (prev.subText || '').trim().toUpperCase();
      if (prev.isRecess || prevFull === 'RECESS' || prevFull === 'NO BREAK' || prevSub === 'NO BREAK') {
        breakColumnsBefore++;
      }
    }
    resolvedPeriod = cIdx + 1 - breakColumnsBefore;
  }

  if (resolvedPeriod <= 0) {
    return null;
  }

  if (dailyPeriods && dayLabel) {
    const dayKey = dayLabel.trim().toUpperCase();
    const maxForDay = dailyPeriods[dayKey];
    if (typeof maxForDay === 'number' && resolvedPeriod > maxForDay) {
      return null;
    }
  }

  return resolvedPeriod;
}

/**
 * Resolves a class identifier from display name ("V/A"), hyphenated ("5-A", "V-A"),
 * or canonical form ("VA") against the active class list from summary.
 */
export function resolveClassIdFromList(raw: string | undefined | null, availableClasses: string[]): string | null {
  if (!raw || !availableClasses || availableClasses.length === 0) {
    return null;
  }
  const trimmed = raw.trim();
  if (!trimmed) return null;

  const exact = availableClasses.find((c) => c.toLowerCase() === trimmed.toLowerCase());
  if (exact) return exact;

  const targetVariants = toRomanClassVariants(trimmed);
  for (const candidate of availableClasses) {
    const candVariants = toRomanClassVariants(candidate);
    if (targetVariants.some((tv) => candVariants.includes(tv))) {
      return candidate;
    }
  }

  return null;
}

/**
 * Resolves a teacher code from formatted display strings such as "Teacher Name (AAK)"
 * or bare codes against summary.teachers.
 */
export function resolveTeacherCodeFromList(
  raw: string | undefined | null,
  availableTeachers: TeacherSummaryItem[]
): string | null {
  if (!raw || !availableTeachers || availableTeachers.length === 0) {
    return null;
  }
  const trimmed = raw.trim();
  if (!trimmed) return null;

  const parenMatch = trimmed.match(/\(([^)]+)\)\s*$/);
  const parenCode = parenMatch ? parenMatch[1].trim() : null;

  const found = availableTeachers.find(
    (t) =>
      t.code.toLowerCase() === trimmed.toLowerCase() ||
      (parenCode !== null && t.code.toLowerCase() === parenCode.toLowerCase()) ||
      t.name.toLowerCase() === trimmed.toLowerCase()
  );

  return found ? found.code : parenCode || null;
}

function extractPeriodNumbers(periodStr: string | undefined | null): number[] {
  if (!periodStr) return [];
  const trimmed = periodStr.trim();
  if (!trimmed || /^N\/A$/i.test(trimmed) || /all/i.test(trimmed)) {
    return [];
  }

  // Range syntax e.g. "P2-P4"
  const rangeMatch = trimmed.match(/^P?(\d+)\s*-\s*P?(\d+)$/i);
  if (rangeMatch) {
    const start = parseInt(rangeMatch[1], 10);
    const end = parseInt(rangeMatch[2], 10);
    const lo = Math.min(start, end);
    const hi = Math.max(start, end);
    const nums: number[] = [];
    for (let p = lo; p <= hi && p - lo <= 12; p++) {
      nums.push(p);
    }
    return nums;
  }

  const out: number[] = [];
  const matches = trimmed.matchAll(/\d+/g);
  for (const m of matches) {
    const n = parseInt(m[0], 10);
    if (!out.includes(n)) out.push(n);
  }
  return out;
}

/**
 * Resolves all navigation targets (multiple classes, multiple teachers, and exact day/period slots)
 * for a diagnostic ViolationDetailItem, using backend-enriched metadata when present with clean fallback parsing.
 */
export function parseViolationTargets(
  v: ViolationDetailItem,
  availableClasses: string[],
  availableTeachers: TeacherSummaryItem[]
): ParsedViolationNavigation {
  const classIds: string[] = [];
  if (v.affectedClassIds && v.affectedClassIds.length > 0) {
    for (const cid of v.affectedClassIds) {
      const resolved = resolveClassIdFromList(cid, availableClasses) || cid;
      if (resolved && !classIds.includes(resolved)) classIds.push(resolved);
    }
  } else if (v.className) {
    for (const part of v.className.split(',')) {
      const resolved = resolveClassIdFromList(part, availableClasses);
      if (resolved && !classIds.includes(resolved)) classIds.push(resolved);
    }
  }

  const teacherCodes: string[] = [];
  if (v.affectedTeacherCodes && v.affectedTeacherCodes.length > 0) {
    for (const code of v.affectedTeacherCodes) {
      const resolved = resolveTeacherCodeFromList(code, availableTeachers) || code;
      if (resolved && !teacherCodes.includes(resolved)) teacherCodes.push(resolved);
    }
  } else if (v.teacher) {
    for (const part of v.teacher.split(',')) {
      const resolved = resolveTeacherCodeFromList(part, availableTeachers);
      if (resolved && !teacherCodes.includes(resolved)) teacherCodes.push(resolved);
    }
  }

  const slots: HighlightedSlotTarget[] = [];
  if (v.affectedSlots && v.affectedSlots.length > 0) {
    for (const s of v.affectedSlots) {
      slots.push({ day: s.day, periodIndex: s.period });
    }
  } else if (v.day && !/weekly/i.test(v.day)) {
    const dayParts = v.day.split(/[&,]/).map((s) => s.trim()).filter(Boolean);
    const periodStr = v.period || '';
    if (v.day.includes('&') && periodStr.includes('&')) {
      const pParts = periodStr.split('&').map((s) => s.trim());
      for (let i = 0; i < Math.min(dayParts.length, pParts.length); i++) {
        const nums = extractPeriodNumbers(pParts[i]);
        if (nums.length === 0) {
          slots.push({ day: dayParts[i], periodIndex: -1 });
        } else {
          for (const p of nums) {
            slots.push({ day: dayParts[i], periodIndex: p });
          }
        }
      }
    } else {
      const nums = extractPeriodNumbers(periodStr);
      for (const dayName of dayParts) {
        if (nums.length === 0) {
          slots.push({ day: dayName, periodIndex: -1 });
        } else {
          for (const p of nums) {
            slots.push({ day: dayName, periodIndex: p });
          }
        }
      }
    }
  }

  return { classIds, teacherCodes, slots };
}

/**
 * Checks whether a specific grid cell (dayLabel + resolved periodNum) matches any
 * highlighted diagnostic target. Never highlights non-period or non-matching columns.
 */
export function isCellHighlighted(
  highlightedCells: HighlightedSlotTarget[],
  dayLabel: string,
  periodNum: number | null
): boolean {
  if (!highlightedCells || highlightedCells.length === 0 || periodNum === null) {
    return false;
  }
  const dayNorm = dayLabel.trim().toLowerCase();
  return highlightedCells.some((target) => {
    const tDayNorm = target.day.trim().toLowerCase();
    if (tDayNorm !== dayNorm) return false;
    return target.periodIndex === periodNum || target.periodIndex === -1;
  });
}

export function buildSlotKey(day: string, period: number): string {
  return `${day.trim().toUpperCase()}:${period}`;
}

export interface BellTimelineSlot {
  type: 'period' | 'short_break' | 'recess';
  periodNumber?: number;
  label: string;
  startTime: string;
  endTime: string;
  timeRange: string;
  durationMinutes: number;
  isOverridden: boolean;
}

function parseClockMinutes(timeStr: string | undefined | null, fallbackMinutes = 7 * 60 + 10): number {
  if (!timeStr) return fallbackMinutes;
  const parts = timeStr.trim().split(':');
  if (parts.length < 2) return fallbackMinutes;
  const h = Number(parts[0]);
  const m = Number(parts[1]);
  if (Number.isNaN(h) || Number.isNaN(m)) return fallbackMinutes;
  return h * 60 + m;
}

function formatClockMinutes(totalMinutes: number): string {
  const h = Math.floor(totalMinutes / 60) % 24;
  const m = totalMinutes % 60;
  return `${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}`;
}

/**
 * Authoritative bell-schedule timeline calculator matching backend
 * SchoolConfig.computePeriodTimings(day) and SchoolConfig.getRecessTiming(day).
 */
export function computeDayBellTimeline(bell: BellScheduleSetup, day: string): BellTimelineSlot[] {
  const dayKey = day.trim().toUpperCase();
  const isSat = dayKey === 'SATURDAY';
  const startStr = isSat && bell.saturdayStartTime ? bell.saturdayStartTime : bell.schoolStartTime || '07:10';
  let currentMin = parseClockMinutes(startStr);

  const periodsCount = bell.dailyPeriods?.[dayKey] ?? bell.periodsPerDay ?? 8;
  if (periodsCount <= 0) return [];

  const rawRecessPos = bell.dailyRecessAfterPeriod?.[dayKey] ?? bell.recessAfterPeriod ?? 4;
  const recPeriod = periodsCount > 1 && rawRecessPos >= periodsCount ? Math.max(1, periodsCount - 1) : rawRecessPos;

  let recessOn: boolean;
  if (bell.dailyRecessEnabled && dayKey in bell.dailyRecessEnabled) {
    recessOn = bell.dailyRecessEnabled[dayKey] !== false && recPeriod > 0 && recPeriod < periodsCount;
  } else if (isSat && periodsCount <= 4) {
    recessOn = false;
  } else {
    recessOn = recPeriod > 0 && recPeriod < periodsCount;
  }

  const recDur = bell.dailyRecessDurations?.[dayKey] ?? bell.recessDuration ?? 20;
  const defaultDur = bell.defaultPeriodDuration && bell.defaultPeriodDuration > 0 ? bell.defaultPeriodDuration : 35;
  const passTime = bell.passingTime || 0;
  const shortBreakOn = Boolean(bell.shortBreakEnabled);
  const shortBreakPeriod = bell.shortBreakAfterPeriod || 2;
  const shortBreakDur = bell.shortBreakDuration && bell.shortBreakDuration > 0 ? bell.shortBreakDuration : 10;

  const slots: BellTimelineSlot[] = [];

  for (let p = 1; p <= periodsCount; p++) {
    const pKey = String(p);
    const overrideTime = bell.periodTimeOverrides?.[pKey];
    const durOverride = bell.periodDurationOverrides?.[pKey];
    const pDur = durOverride ?? (p === 1 && defaultDur === 35 ? 40 : defaultDur);
    let pStart = '';
    let pEnd = '';
    let isOverridden = false;

    if (overrideTime && overrideTime.includes('-')) {
      const parts = overrideTime.split('-');
      pStart = parts[0].trim();
      pEnd = parts[1].trim();
      currentMin = parseClockMinutes(pEnd, currentMin + pDur);
      isOverridden = true;
    } else {
      pStart = formatClockMinutes(currentMin);
      currentMin += pDur;
      pEnd = formatClockMinutes(currentMin);
    }

    slots.push({
      type: 'period',
      periodNumber: p,
      label: `Period ${p}`,
      startTime: pStart,
      endTime: pEnd,
      timeRange: `${pStart} - ${pEnd}`,
      durationMinutes: pDur,
      isOverridden,
    });

    if (shortBreakOn && p === shortBreakPeriod && p < periodsCount) {
      const sbStart = formatClockMinutes(currentMin);
      currentMin += shortBreakDur;
      const sbEnd = formatClockMinutes(currentMin);
      slots.push({
        type: 'short_break',
        label: 'Short Break',
        startTime: sbStart,
        endTime: sbEnd,
        timeRange: `${sbStart} - ${sbEnd}`,
        durationMinutes: shortBreakDur,
        isOverridden: false,
      });
    }

    if (recessOn && p === recPeriod && p < periodsCount) {
      const rStart = formatClockMinutes(currentMin);
      currentMin += recDur;
      const rEnd = formatClockMinutes(currentMin);
      slots.push({
        type: 'recess',
        label: 'Recess',
        startTime: rStart,
        endTime: rEnd,
        timeRange: `${rStart} - ${rEnd}`,
        durationMinutes: recDur,
        isOverridden: false,
      });
    } else if (passTime > 0 && p < periodsCount) {
      currentMin += passTime;
    }
  }

  return slots;
}

export type TeacherSortKey = 'load' | 'gaps' | 'penalty' | 'code';

export function sortTeacherAnalytics(
  teachers: TeacherAnalyticsItem[],
  sortBy: TeacherSortKey,
  searchQuery = ''
): TeacherAnalyticsItem[] {
  const q = searchQuery.trim().toLowerCase();
  const filtered = q
    ? teachers.filter(
        (t) =>
          t.teacherCode.toLowerCase().includes(q) ||
          t.teacherName.toLowerCase().includes(q) ||
          t.subjectsTaught.some((s) => s.toLowerCase().includes(q))
      )
    : [...teachers];

  return filtered.sort((a, b) => {
    if (sortBy === 'load') {
      return b.scheduledWeeklyPeriods - a.scheduledWeeklyPeriods || a.teacherCode.localeCompare(b.teacherCode);
    }
    if (sortBy === 'gaps') {
      return b.internalIdleGaps - a.internalIdleGaps || b.scheduledWeeklyPeriods - a.scheduledWeeklyPeriods;
    }
    if (sortBy === 'penalty') {
      return b.s4Penalty - a.s4Penalty || b.internalIdleGaps - a.internalIdleGaps || a.teacherCode.localeCompare(b.teacherCode);
    }
    return a.teacherCode.localeCompare(b.teacherCode);
  });
}

export function filterSubjectAnalytics(
  subjects: SubjectAnalyticsItem[],
  categoryFilter = 'ALL',
  searchQuery = ''
): SubjectAnalyticsItem[] {
  const q = searchQuery.trim().toLowerCase();
  return subjects
    .filter((s) => (categoryFilter === 'ALL' ? true : s.category === categoryFilter))
    .filter((s) => (!q ? true : s.subjectName.toLowerCase().includes(q)))
    .sort((a, b) => b.totalScheduledPeriods - a.totalScheduledPeriods || a.subjectName.localeCompare(b.subjectName));
}

export function formatObjectiveStatusLabel(implementationStatus?: string, status?: string): {
  label: string;
  variant: 'jade' | 'gold' | 'neutral' | 'crimson';
} {
  if (implementationStatus === 'NOT_IMPLEMENTED' || status === 'NOT_EVALUATED') {
    return { label: 'NOT EVALUATED', variant: 'gold' };
  }
  if (implementationStatus === 'DISABLED' || status === 'DISABLED') {
    return { label: 'DISABLED', variant: 'neutral' };
  }
  if (status === 'OPTIMIZED' || status === 'PASS' || implementationStatus === 'IMPLEMENTED_AND_EVALUATED') {
    return { label: 'IMPLEMENTED', variant: 'jade' };
  }
  return { label: status || 'UNKNOWN', variant: 'neutral' };
}

export function buildProtectionKey(classId: string, day: string, period: number): string {
  return `${classId.trim().toUpperCase()}|${day.trim().toUpperCase()}|P${period}`;
}

export function getSlotProtectionLevel(
  protections: Record<string, string> | undefined,
  classId: string,
  day: string,
  period: number | null
): 'HARD_LOCK' | 'PROTECTED' | 'FLEXIBLE' {
  if (!protections || period === null) return 'FLEXIBLE';
  const raw = protections[buildProtectionKey(classId, day, period)];
  if (raw === 'HARD_LOCK' || raw === 'PROTECTED') return raw;
  return 'FLEXIBLE';
}

export function formatRepairStrategyLabel(strategy: string): string {
  switch (strategy) {
    case 'LOCAL_REPAIR':
      return 'Strategy A — Local Repair';
    case 'DIRECT_CONFLICT_CLASSES':
      return 'Strategy A+ — Directly Conflicting Classes';
    case 'PROGRESSIVE_EXPANSION_RING_1':
      return 'Strategy B (Ring 1) — Neighbour Expansion';
    case 'PROGRESSIVE_EXPANSION_RING_2':
      return 'Strategy B (Ring 2) — Connected Subgraph';
    case 'GLOBAL_REOPTIMIZATION':
      return 'Strategy C — Global Re-Optimization';
    case 'NONE':
      return 'Direct Verification';
    default:
      return strategy;
  }
}

