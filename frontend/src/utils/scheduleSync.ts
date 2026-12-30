import type { BellScheduleSetup } from '../api/types';

export const WEEKDAYS = ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY'] as const;
export type WeekdayName = (typeof WEEKDAYS)[number];
export type SyncKind =
  | 'weekdayLectures'
  | 'weekdayRecess'
  | 'saturdayLectures'
  | 'saturdayRecess';

export function isWeekdayName(day: string): day is WeekdayName {
  return (WEEKDAYS as readonly string[]).includes(day.toUpperCase());
}

export function formatDayLabel(day: string): string {
  if (!day) return '';
  return day.charAt(0).toUpperCase() + day.slice(1).toLowerCase();
}

export function isDayRecessEnabled(bell: BellScheduleSetup, day: string): boolean {
  if (bell.dailyRecessEnabled && Object.prototype.hasOwnProperty.call(bell.dailyRecessEnabled, day)) {
    return bell.dailyRecessEnabled[day] !== false;
  }
  const dp = bell.dailyPeriods[day] ?? (day === 'SATURDAY' ? 4 : 8);
  if (day === 'SATURDAY' && dp <= 4) return false;
  return dp > 1;
}

export function getDayRecessPosition(bell: BellScheduleSetup, day: string): number {
  const dp = bell.dailyPeriods[day] ?? (day === 'SATURDAY' ? 4 : 8);
  const raw = bell.dailyRecessAfterPeriod?.[day] ?? bell.recessOverrides?.[day];
  if (typeof raw === 'number' && raw > 0) return raw;
  const fallback = isWeekdayName(day) ? bell.recessAfterPeriod || 4 : Math.max(1, Math.min(2, dp - 1));
  return dp > 1 ? Math.max(1, Math.min(fallback, dp - 1)) : 1;
}

export function getDayRecessDuration(bell: BellScheduleSetup, day: string): number {
  const raw = bell.dailyRecessDurations?.[day];
  if (typeof raw === 'number' && raw > 0) return raw;
  return bell.recessDuration ?? 20;
}

export function areActiveWeekdaysUniformInPeriods(bell: BellScheduleSetup): boolean {
  const activeWds = WEEKDAYS.filter((d) => bell.days.includes(d));
  if (activeWds.length <= 1) return true;
  const first = bell.dailyPeriods[activeWds[0]] ?? 8;
  return activeWds.every((d) => (bell.dailyPeriods[d] ?? 8) === first);
}

export function areActiveWeekdaysUniformInRecess(bell: BellScheduleSetup): boolean {
  const activeWds = WEEKDAYS.filter((d) => bell.days.includes(d));
  if (activeWds.length <= 1) return true;
  const refDay = activeWds[0];
  const refEn = isDayRecessEnabled(bell, refDay);
  const refPos = getDayRecessPosition(bell, refDay);
  const refDur = getDayRecessDuration(bell, refDay);
  return activeWds.every((d) => {
    const en = isDayRecessEnabled(bell, d);
    if (en !== refEn) return false;
    if (!en) return true;
    return getDayRecessPosition(bell, d) === refPos && getDayRecessDuration(bell, d) === refDur;
  });
}

export interface SyncFlags {
  syncWeekdayLectures: boolean;
  syncWeekdayRecess: boolean;
  syncSaturdayLectures: boolean;
  syncSaturdayRecess: boolean;
  saturdayLecturesSourceDay: string | null;
  saturdayRecessSourceDay: string | null;
}

export function getSyncFlags(bell: BellScheduleSetup): SyncFlags {
  const syncWeekdayLectures =
    typeof bell.syncWeekdayLectures === 'boolean'
      ? bell.syncWeekdayLectures
      : areActiveWeekdaysUniformInPeriods(bell);
  const syncWeekdayRecess =
    typeof bell.syncWeekdayRecess === 'boolean'
      ? bell.syncWeekdayRecess
      : areActiveWeekdaysUniformInRecess(bell);
  return {
    syncWeekdayLectures,
    syncWeekdayRecess,
    syncSaturdayLectures: Boolean(bell.syncSaturdayLectures),
    syncSaturdayRecess: Boolean(bell.syncSaturdayRecess),
    saturdayLecturesSourceDay: bell.saturdayLecturesSourceDay ?? null,
    saturdayRecessSourceDay: bell.saturdayRecessSourceDay ?? null,
  };
}

export function resolveSaturdayLectureSource(bell: BellScheduleSetup): string | null {
  const flags = getSyncFlags(bell);
  const activeWds = WEEKDAYS.filter((d) => bell.days.includes(d));
  if (activeWds.length === 0) return null;
  if (flags.saturdayLecturesSourceDay && activeWds.includes(flags.saturdayLecturesSourceDay as WeekdayName)) {
    return flags.saturdayLecturesSourceDay;
  }
  return flags.syncWeekdayLectures ? activeWds[0] : null;
}

export function resolveSaturdayRecessSource(bell: BellScheduleSetup): string | null {
  const flags = getSyncFlags(bell);
  const activeWds = WEEKDAYS.filter((d) => bell.days.includes(d));
  if (activeWds.length === 0) return null;
  if (flags.saturdayRecessSourceDay && activeWds.includes(flags.saturdayRecessSourceDay as WeekdayName)) {
    return flags.saturdayRecessSourceDay;
  }
  return flags.syncWeekdayRecess ? activeWds[0] : null;
}

export function formatRecessSummary(bell: BellScheduleSetup, day: string): string {
  const enabled = isDayRecessEnabled(bell, day);
  if (!enabled) return 'Recess disabled';
  return `Recess after P${getDayRecessPosition(bell, day)}, ${getDayRecessDuration(bell, day)} min`;
}

export function formatLectureSummary(bell: BellScheduleSetup, day: string): string {
  const count = bell.dailyPeriods[day] ?? (day === 'SATURDAY' ? 4 : 8);
  return `${count} ${count === 1 ? 'period' : 'periods'}`;
}

export interface SyncDiffItem {
  day: string;
  label: string;
  currentSummary: string;
  nextSummary: string;
  willChange: boolean;
}

export function describeSyncImpact(
  bell: BellScheduleSetup,
  kind: SyncKind,
  sourceDay: string
): { sourceSummary: string; targets: SyncDiffItem[]; anyChange: boolean } {
  const activeWds = WEEKDAYS.filter((d) => bell.days.includes(d));
  const flags = getSyncFlags(bell);
  if (kind === 'weekdayLectures') {
    const srcCount = bell.dailyPeriods[sourceDay] ?? 8;
    const nextSummary = formatLectureSummary(bell, sourceDay);
    const targetDays: string[] = [...activeWds];
    if (flags.syncSaturdayLectures && bell.days.includes('SATURDAY')) {
      targetDays.push('SATURDAY');
    }
    const targets = targetDays.map((day) => {
      const current = bell.dailyPeriods[day] ?? 8;
      return {
        day,
        label: formatDayLabel(day),
        currentSummary: `${current} ${current === 1 ? 'period' : 'periods'}`,
        nextSummary,
        willChange: current !== srcCount,
      };
    });
    return {
      sourceSummary: `${formatDayLabel(sourceDay)} (${nextSummary})`,
      targets,
      anyChange: targets.some((t) => t.willChange),
    };
  }
  if (kind === 'weekdayRecess') {
    const srcEn = isDayRecessEnabled(bell, sourceDay);
    const srcPos = getDayRecessPosition(bell, sourceDay);
    const srcDur = getDayRecessDuration(bell, sourceDay);
    const nextSummary = formatRecessSummary(bell, sourceDay);
    const targetDays: string[] = [...activeWds];
    if (flags.syncSaturdayRecess && bell.days.includes('SATURDAY')) {
      targetDays.push('SATURDAY');
    }
    const targets = targetDays.map((day) => {
      const en = isDayRecessEnabled(bell, day);
      const pos = getDayRecessPosition(bell, day);
      const dur = getDayRecessDuration(bell, day);
      const willChange = en !== srcEn || (srcEn && (pos !== srcPos || dur !== srcDur));
      return {
        day,
        label: formatDayLabel(day),
        currentSummary: formatRecessSummary(bell, day),
        nextSummary,
        willChange,
      };
    });
    return {
      sourceSummary: `${formatDayLabel(sourceDay)} (${nextSummary})`,
      targets,
      anyChange: targets.some((t) => t.willChange),
    };
  }
  if (kind === 'saturdayLectures') {
    const srcCount = bell.dailyPeriods[sourceDay] ?? 8;
    const satCount = bell.dailyPeriods.SATURDAY ?? 4;
    const nextSummary = `${srcCount} ${srcCount === 1 ? 'period' : 'periods'}`;
    const targets: SyncDiffItem[] = [
      {
        day: 'SATURDAY',
        label: 'Saturday',
        currentSummary: `${satCount} ${satCount === 1 ? 'period' : 'periods'}`,
        nextSummary,
        willChange: satCount !== srcCount,
      },
    ];
    return {
      sourceSummary: `${formatDayLabel(sourceDay)} (${nextSummary})`,
      targets,
      anyChange: satCount !== srcCount,
    };
  }
  // saturdayRecess
  const srcEn = isDayRecessEnabled(bell, sourceDay);
  const srcPos = getDayRecessPosition(bell, sourceDay);
  const srcDur = getDayRecessDuration(bell, sourceDay);
  const satEn = isDayRecessEnabled(bell, 'SATURDAY');
  const satPos = getDayRecessPosition(bell, 'SATURDAY');
  const satDur = getDayRecessDuration(bell, 'SATURDAY');
  const nextSummary = formatRecessSummary(bell, sourceDay);
  const willChange = satEn !== srcEn || (srcEn && (satPos !== srcPos || satDur !== srcDur));
  return {
    sourceSummary: `${formatDayLabel(sourceDay)} (${nextSummary})`,
    targets: [
      {
        day: 'SATURDAY',
        label: 'Saturday',
        currentSummary: formatRecessSummary(bell, 'SATURDAY'),
        nextSummary,
        willChange,
      },
    ],
    anyChange: willChange,
  };
}

export function applySyncEnabled(
  bell: BellScheduleSetup,
  kind: SyncKind,
  sourceDay: string
): BellScheduleSetup {
  const flags = getSyncFlags(bell);
  const nextDaily = { ...bell.dailyPeriods };
  const nextRecEnabled = { ...(bell.dailyRecessEnabled || {}) };
  const nextRecAfter = { ...(bell.dailyRecessAfterPeriod || {}) };
  const nextRecDur = { ...(bell.dailyRecessDurations || {}) };
  let nextGlobalRecess = bell.recessAfterPeriod || 4;
  let nextGlobalRecDur = bell.recessDuration ?? 20;

  let nextSyncWdLec = flags.syncWeekdayLectures;
  let nextSyncWdRec = flags.syncWeekdayRecess;
  let nextSyncSatLec = flags.syncSaturdayLectures;
  let nextSyncSatRec = flags.syncSaturdayRecess;
  let nextSatLecSrc = flags.saturdayLecturesSourceDay;
  let nextSatRecSrc = flags.saturdayRecessSourceDay;

  if (kind === 'weekdayLectures') {
    const srcCount = Math.max(1, Math.min(12, nextDaily[sourceDay] ?? 8));
    nextSyncWdLec = true;
    for (const wd of WEEKDAYS) {
      nextDaily[wd] = srcCount;
      if (srcCount <= 1) {
        nextRecEnabled[wd] = false;
      } else if (isDayRecessEnabled(bell, wd) && getDayRecessPosition(bell, wd) >= srcCount) {
        nextRecAfter[wd] = srcCount - 1;
      }
    }
    if (nextSyncWdRec && srcCount > 1 && nextGlobalRecess >= srcCount) {
      nextGlobalRecess = srcCount - 1;
      for (const wd of WEEKDAYS) {
        nextRecAfter[wd] = nextGlobalRecess;
      }
    }
    if (nextSyncSatLec && bell.days.includes('SATURDAY')) {
      nextDaily.SATURDAY = srcCount;
      if (srcCount <= 1) {
        nextRecEnabled.SATURDAY = false;
      } else if (!nextSyncSatRec && isDayRecessEnabled(bell, 'SATURDAY') && getDayRecessPosition(bell, 'SATURDAY') >= srcCount) {
        nextRecAfter.SATURDAY = srcCount - 1;
      }
    }
  } else if (kind === 'weekdayRecess') {
    const srcEn = isDayRecessEnabled(bell, sourceDay);
    const srcPos = getDayRecessPosition(bell, sourceDay);
    const srcDur = getDayRecessDuration(bell, sourceDay);
    nextSyncWdRec = true;
    for (const wd of WEEKDAYS) {
      nextRecEnabled[wd] = srcEn;
      if (srcEn) {
        nextRecAfter[wd] = srcPos;
        nextRecDur[wd] = srcDur;
      }
    }
    if (srcEn) {
      nextGlobalRecess = srcPos;
      nextGlobalRecDur = srcDur;
    }
    if (nextSyncSatRec && bell.days.includes('SATURDAY')) {
      nextRecEnabled.SATURDAY = srcEn;
      if (srcEn) {
        nextRecAfter.SATURDAY = srcPos;
        nextRecDur.SATURDAY = srcDur;
      }
    }
  } else if (kind === 'saturdayLectures') {
    const srcCount = Math.max(1, Math.min(12, nextDaily[sourceDay] ?? 8));
    nextSyncSatLec = true;
    nextSatLecSrc = sourceDay;
    nextDaily.SATURDAY = srcCount;
    if (srcCount <= 1) {
      nextRecEnabled.SATURDAY = false;
    } else if (!nextSyncSatRec && isDayRecessEnabled(bell, 'SATURDAY') && getDayRecessPosition(bell, 'SATURDAY') >= srcCount) {
      nextRecAfter.SATURDAY = srcCount - 1;
    }
  } else if (kind === 'saturdayRecess') {
    const srcEn = isDayRecessEnabled(bell, sourceDay);
    const srcPos = getDayRecessPosition(bell, sourceDay);
    const srcDur = getDayRecessDuration(bell, sourceDay);
    nextSyncSatRec = true;
    nextSatRecSrc = sourceDay;
    nextRecEnabled.SATURDAY = srcEn;
    if (srcEn) {
      nextRecAfter.SATURDAY = srcPos;
      nextRecDur.SATURDAY = srcDur;
    }
  }

  const activeDays = bell.days;
  const maxDaily = Math.max(
    1,
    ...activeDays.map((d) => nextDaily[d] ?? 8)
  );

  return {
    ...bell,
    periodsPerDay: maxDaily,
    recessAfterPeriod: nextGlobalRecess,
    recessDuration: nextGlobalRecDur,
    dailyPeriods: nextDaily,
    dailyRecessEnabled: nextRecEnabled,
    dailyRecessAfterPeriod: nextRecAfter,
    dailyRecessDurations: nextRecDur,
    syncWeekdayLectures: nextSyncWdLec,
    syncWeekdayRecess: nextSyncWdRec,
    syncSaturdayLectures: nextSyncSatLec,
    syncSaturdayRecess: nextSyncSatRec,
    saturdayLecturesSourceDay: nextSatLecSrc,
    saturdayRecessSourceDay: nextSatRecSrc,
  };
}

export function applySyncDisabled(bell: BellScheduleSetup, kind: SyncKind): BellScheduleSetup {
  const flags = getSyncFlags(bell);
  return {
    ...bell,
    syncWeekdayLectures: kind === 'weekdayLectures' ? false : flags.syncWeekdayLectures,
    syncWeekdayRecess: kind === 'weekdayRecess' ? false : flags.syncWeekdayRecess,
    syncSaturdayLectures: kind === 'saturdayLectures' ? false : flags.syncSaturdayLectures,
    syncSaturdayRecess: kind === 'saturdayRecess' ? false : flags.syncSaturdayRecess,
    saturdayLecturesSourceDay: kind === 'saturdayLectures' ? null : flags.saturdayLecturesSourceDay,
    saturdayRecessSourceDay: kind === 'saturdayRecess' ? null : flags.saturdayRecessSourceDay,
  };
}

export function updateDailyPeriodsWithSync(
  bell: BellScheduleSetup,
  day: string,
  count: number
): BellScheduleSetup {
  const flags = getSyncFlags(bell);
  const val = Math.max(0, Math.min(12, count));
  const nextDaily = { ...bell.dailyPeriods };
  const nextRecEnabled = { ...(bell.dailyRecessEnabled || {}) };
  const nextRecAfter = { ...(bell.dailyRecessAfterPeriod || {}) };
  let nextGlobalRecess = bell.recessAfterPeriod || 4;

  if (isWeekdayName(day)) {
    const daysToUpdate: string[] = flags.syncWeekdayLectures ? [...WEEKDAYS] : [day];
    for (const d of daysToUpdate) {
      nextDaily[d] = val;
    }
    if (flags.syncSaturdayLectures && bell.days.includes('SATURDAY')) {
      const satSrc = resolveSaturdayLectureSource(bell);
      if (flags.syncWeekdayLectures || satSrc === day) {
        nextDaily.SATURDAY = val;
      }
    }

    if (flags.syncWeekdayRecess) {
      if (val <= 1) {
        for (const wd of WEEKDAYS) nextRecEnabled[wd] = false;
      } else {
        const activeWds = bell.days.filter((d) => isWeekdayName(d));
        const minWd = activeWds.length > 0
          ? Math.min(...activeWds.map((d) => nextDaily[d] ?? 8))
          : val;
        if (minWd > 1 && nextGlobalRecess >= minWd) {
          nextGlobalRecess = Math.max(1, minWd - 1);
          for (const wd of WEEKDAYS) {
            nextRecAfter[wd] = nextGlobalRecess;
          }
        }
      }
    } else {
      for (const d of daysToUpdate) {
        if (val <= 1) {
          nextRecEnabled[d] = false;
        } else if (isDayRecessEnabled(bell, d) && getDayRecessPosition(bell, d) >= val) {
          nextRecAfter[d] = val - 1;
        }
      }
    }
    if (flags.syncSaturdayLectures && !flags.syncSaturdayRecess && bell.days.includes('SATURDAY')) {
      const satVal = nextDaily.SATURDAY ?? val;
      if (satVal <= 1) {
        nextRecEnabled.SATURDAY = false;
      } else if (isDayRecessEnabled(bell, 'SATURDAY') && getDayRecessPosition(bell, 'SATURDAY') >= satVal) {
        nextRecAfter.SATURDAY = satVal - 1;
      }
    }
  } else {
    nextDaily[day] = val;
    if (val <= 1) {
      nextRecEnabled[day] = false;
    } else if (!flags.syncSaturdayRecess && getDayRecessPosition(bell, day) >= val) {
      nextRecAfter[day] = val - 1;
    }
  }

  return {
    ...bell,
    recessAfterPeriod: nextGlobalRecess,
    dailyPeriods: nextDaily,
    dailyRecessEnabled: nextRecEnabled,
    dailyRecessAfterPeriod: nextRecAfter,
  };
}

export function updateRecessEnabledWithSync(
  bell: BellScheduleSetup,
  day: string,
  nextEnabled: boolean
): BellScheduleSetup {
  const flags = getSyncFlags(bell);
  const nextRecEnabled = { ...(bell.dailyRecessEnabled || {}) };
  const nextRecAfter = { ...(bell.dailyRecessAfterPeriod || {}) };
  const nextRecDur = { ...(bell.dailyRecessDurations || {}) };
  let nextGlobalRecess = bell.recessAfterPeriod || 4;

  if (isWeekdayName(day)) {
    const daysToUpdate: string[] = flags.syncWeekdayRecess ? [...WEEKDAYS] : [day];
    for (const d of daysToUpdate) {
      nextRecEnabled[d] = nextEnabled;
    }
    if (nextEnabled) {
      if (flags.syncWeekdayRecess) {
        const activeWds = bell.days.filter((d) => isWeekdayName(d));
        const minWd = activeWds.length > 0
          ? Math.min(...activeWds.map((d) => bell.dailyPeriods[d] ?? 8))
          : 8;
        const cur = nextRecAfter.MONDAY ?? nextGlobalRecess;
        const safeRec = Math.max(1, Math.min(cur > 0 ? cur : 4, Math.max(1, minWd - 1)));
        const curDur = getDayRecessDuration(bell, day);
        for (const wd of WEEKDAYS) {
          nextRecAfter[wd] = safeRec;
          nextRecDur[wd] = curDur;
        }
        nextGlobalRecess = safeRec;
      } else {
        const dp = bell.dailyPeriods[day] ?? 8;
        const cur = getDayRecessPosition(bell, day);
        nextRecAfter[day] = Math.max(1, Math.min(cur > 0 ? cur : 4, Math.max(1, dp - 1)));
      }
    }
    if (flags.syncSaturdayRecess && bell.days.includes('SATURDAY')) {
      const satSrc = resolveSaturdayRecessSource(bell);
      if (flags.syncWeekdayRecess || satSrc === day) {
        nextRecEnabled.SATURDAY = nextEnabled;
        if (nextEnabled) {
          nextRecAfter.SATURDAY = nextRecAfter[day] ?? nextGlobalRecess;
          nextRecDur.SATURDAY = getDayRecessDuration(bell, day);
        }
      }
    }
  } else {
    nextRecEnabled[day] = nextEnabled;
    if (nextEnabled) {
      const dp = bell.dailyPeriods[day] ?? 4;
      const existing = nextRecAfter[day];
      nextRecAfter[day] =
        existing && existing >= 1 && existing < dp
          ? existing
          : Math.max(1, Math.min(2, Math.max(1, dp - 1)));
    }
  }

  return {
    ...bell,
    recessAfterPeriod: nextGlobalRecess,
    dailyRecessEnabled: nextRecEnabled,
    dailyRecessAfterPeriod: nextRecAfter,
    dailyRecessDurations: nextRecDur,
  };
}

export function updateRecessPositionWithSync(
  bell: BellScheduleSetup,
  day: string,
  periodNumber: number
): BellScheduleSetup {
  const flags = getSyncFlags(bell);
  const nextRecAfter = { ...(bell.dailyRecessAfterPeriod || {}) };
  let nextGlobalRecess = bell.recessAfterPeriod || 4;

  if (isWeekdayName(day)) {
    if (flags.syncWeekdayRecess) {
      const activeWds = bell.days.filter((d) => isWeekdayName(d));
      const minWd = Math.max(
        2,
        ...activeWds.length > 0 ? [Math.min(...activeWds.map((d) => bell.dailyPeriods[d] ?? 8))] : [8]
      );
      const safe = Math.max(1, Math.min(minWd - 1, periodNumber));
      for (const wd of WEEKDAYS) {
        nextRecAfter[wd] = safe;
      }
      nextGlobalRecess = safe;
    } else {
      const dp = bell.dailyPeriods[day] ?? 8;
      nextRecAfter[day] = Math.max(1, Math.min(Math.max(1, dp - 1), periodNumber));
    }
    if (flags.syncSaturdayRecess && bell.days.includes('SATURDAY')) {
      const satSrc = resolveSaturdayRecessSource(bell);
      if (flags.syncWeekdayRecess || satSrc === day) {
        nextRecAfter.SATURDAY = nextRecAfter[day];
      }
    }
  } else {
    const dp = bell.dailyPeriods[day] ?? 4;
    nextRecAfter[day] = Math.max(1, Math.min(Math.max(1, dp - 1), periodNumber));
  }

  return {
    ...bell,
    recessAfterPeriod: nextGlobalRecess,
    dailyRecessAfterPeriod: nextRecAfter,
  };
}

export function updateRecessDurationWithSync(
  bell: BellScheduleSetup,
  day: string,
  minutes: number
): BellScheduleSetup {
  const flags = getSyncFlags(bell);
  const dur = Math.max(5, Math.min(90, minutes));
  const nextRecDur = { ...(bell.dailyRecessDurations || {}) };
  let nextGlobalDur = bell.recessDuration ?? 20;

  if (isWeekdayName(day)) {
    if (flags.syncWeekdayRecess) {
      for (const wd of WEEKDAYS) {
        nextRecDur[wd] = dur;
      }
      nextGlobalDur = dur;
    } else {
      nextRecDur[day] = dur;
    }
    if (flags.syncSaturdayRecess && bell.days.includes('SATURDAY')) {
      const satSrc = resolveSaturdayRecessSource(bell);
      if (flags.syncWeekdayRecess || satSrc === day) {
        nextRecDur.SATURDAY = dur;
      }
    }
  } else {
    nextRecDur[day] = dur;
  }

  return {
    ...bell,
    recessDuration: nextGlobalDur,
    dailyRecessDurations: nextRecDur,
  };
}

export function validateBellScheduleSync(bell: BellScheduleSetup): string | null {
  const activeDays = bell.days;
  if (activeDays.length === 0) {
    return 'At least one working instructional day must be selected.';
  }
  const flags = getSyncFlags(bell);
  const activeWeekdays = WEEKDAYS.filter((d) => activeDays.includes(d));

  for (const d of activeDays) {
    const dp = bell.dailyPeriods[d] ?? 0;
    if (dp < 1 || dp > 12) {
      return `Invalid teaching periods for ${formatDayLabel(d)}: must be between 1 and 12 (got ${dp}).`;
    }
    const en = isDayRecessEnabled(bell, d);
    if (en) {
      if (dp <= 1) {
        return `Invalid bell schedule for ${formatDayLabel(d)}: Recess cannot be scheduled with only ${dp} period.`;
      }
      const pos = getDayRecessPosition(bell, d);
      if (pos < 1 || pos >= dp) {
        return `Invalid recess placement for ${formatDayLabel(d)}: Recess after period ${pos} must be between 1 and ${dp - 1} (daily periods: ${dp}).`;
      }
      const dur = getDayRecessDuration(bell, d);
      if (dur < 5 || dur > 90) {
        return `Invalid recess duration for ${formatDayLabel(d)}: must be between 5 and 90 minutes (got ${dur}).`;
      }
    }
  }

  if (flags.syncWeekdayLectures && activeWeekdays.length > 1) {
    const ref = bell.dailyPeriods[activeWeekdays[0]] ?? 8;
    const mismatch = activeWeekdays.find((d) => (bell.dailyPeriods[d] ?? 8) !== ref);
    if (mismatch) {
      return `Inconsistent weekday lecture counts: Monday through Friday must match when weekday lecture synchronization is ON (${formatDayLabel(activeWeekdays[0])}: ${ref}, ${formatDayLabel(mismatch)}: ${bell.dailyPeriods[mismatch]}).`;
    }
  }

  if (flags.syncWeekdayRecess && activeWeekdays.length > 1) {
    const refDay = activeWeekdays[0];
    const refEn = isDayRecessEnabled(bell, refDay);
    const refPos = getDayRecessPosition(bell, refDay);
    const refDur = getDayRecessDuration(bell, refDay);
    for (const d of activeWeekdays.slice(1)) {
      const en = isDayRecessEnabled(bell, d);
      if (en !== refEn) {
        return `Inconsistent weekday recess configuration: Monday through Friday must share the same recess enabled setting.`;
      }
      if (en) {
        const pos = getDayRecessPosition(bell, d);
        if (pos !== refPos) {
          return `Inconsistent weekday recess placement: Period ${refPos} on ${formatDayLabel(refDay)} vs Period ${pos} on ${formatDayLabel(d)}.`;
        }
        const dur = getDayRecessDuration(bell, d);
        if (dur !== refDur) {
          return `Inconsistent weekday recess duration: ${refDur} min on ${formatDayLabel(refDay)} vs ${dur} min on ${formatDayLabel(d)}.`;
        }
      }
    }
  }

  if (activeDays.includes('SATURDAY')) {
    if (flags.syncSaturdayLectures) {
      const src = resolveSaturdayLectureSource(bell);
      if (!src) {
        return 'Saturday lecture synchronization requires an explicit active weekday reference day (Monday–Friday).';
      }
      if ((bell.dailyPeriods.SATURDAY ?? 0) !== (bell.dailyPeriods[src] ?? 0)) {
        return `Saturday lecture count (${bell.dailyPeriods.SATURDAY}) must match ${formatDayLabel(src)} (${bell.dailyPeriods[src]}).`;
      }
    }
    if (flags.syncSaturdayRecess) {
      const src = resolveSaturdayRecessSource(bell);
      if (!src) {
        return 'Saturday recess synchronization requires an explicit active weekday reference day (Monday–Friday).';
      }
      const satEn = isDayRecessEnabled(bell, 'SATURDAY');
      const srcEn = isDayRecessEnabled(bell, src);
      if (satEn !== srcEn) {
        return `Saturday recess status must match ${formatDayLabel(src)} (${srcEn ? 'enabled' : 'disabled'}).`;
      }
      if (satEn) {
        const satPos = getDayRecessPosition(bell, 'SATURDAY');
        const srcPos = getDayRecessPosition(bell, src);
        const satDur = getDayRecessDuration(bell, 'SATURDAY');
        const srcDur = getDayRecessDuration(bell, src);
        if (satPos !== srcPos) {
          return `Saturday recess placement (P${satPos}) must match ${formatDayLabel(src)} (P${srcPos}).`;
        }
        if (satDur !== srcDur) {
          return `Saturday recess duration (${satDur} min) must match ${formatDayLabel(src)} (${srcDur} min).`;
        }
      }
    }
  }

  return null;
}
