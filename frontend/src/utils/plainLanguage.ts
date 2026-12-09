import type {
  ClassAnalyticsItem,
  DestinationEvaluation,
  ProtectionLevel,
  RepairAssignmentDelta,
  RepairConflictEntry,
  RepairPreviewResponse,
  RepairStatus,
  RepairStrategy,
  ReplacementSuggestion,
  SchoolOverviewMetrics,
  TeacherAnalyticsItem,
} from '../api/types';
import type { ExperienceMode } from './experienceMode';

export interface RulePlainCopy {
  adminTitle: string;
  adminDescription: string;
  adminCategoryNote?: string;
}

const HARD_RULE_PLAIN_COPY: Record<string, RulePlainCopy> = {
  H1: {
    adminTitle: 'Class Teacher Opens Morning Period 1',
    adminDescription:
      'Schedules each class with its designated class teacher for Period 1 in the morning whenever possible.',
  },
  H2: {
    adminTitle: 'Break Between Consecutive Lessons',
    adminDescription:
      'Prevents any teacher from teaching too many periods in a row without a break.',
  },
  H3: {
    adminTitle: 'Every Class Period Properly Assigned',
    adminDescription:
      'Ensures every required class period has one subject and teacher assigned, without missing or overlapping classes.',
  },
  H4: {
    adminTitle: 'One Teacher in One Class at a Time',
    adminDescription:
      'Prevents scheduling the same teacher in two different classrooms during the same period.',
  },
  H5: {
    adminTitle: 'Computer Room Shared One Class at a Time',
    adminDescription:
      'Limits simultaneous computer sessions so classes never exceed the school’s available computer room capacity.',
  },
  H6: {
    adminTitle: 'No P.E. During Restricted Morning Period',
    adminDescription:
      'Keeps Physical Education out of the restricted early period (usually Period 1).',
  },
  H7: {
    adminTitle: 'No P.E. Immediately After Recess',
    adminDescription:
      'Avoids scheduling strenuous Physical Education right after students return from the recess break.',
  },
  H8: {
    adminTitle: 'Daily Limit on Activity Periods',
    adminDescription:
      'Caps activity classes (such as P.E., Art, Craft, Computer, or Library) so academic subjects remain balanced each day.',
  },
  H9: {
    adminTitle: 'Exact Weekly Period Count Per Subject',
    adminDescription:
      'Guarantees every class receives the exact number of weekly periods planned for each subject.',
  },
  H10: {
    adminTitle: 'Separate Lab and P.E. Across Recess',
    adminDescription:
      'Avoids putting Computer Lab and P.E. in the same half of the day on full school days with recess.',
  },
};

const SOFT_PREFERENCE_PLAIN_COPY: Record<string, RulePlainCopy> = {
  S1: {
    adminTitle: 'Spread Each Subject Evenly Across the Week',
    adminDescription:
      'Avoids bunching too many periods of the same subject onto the same day when spread across the week works better.',
  },
  S2: {
    adminTitle: 'Avoid Back-to-Back Days for Two-Period Subjects',
    adminDescription:
      'Places subjects that meet twice a week on separated days so lessons are spaced nicely across the week.',
  },
  S3: {
    adminTitle: 'Morning Placement Preference (Inactive)',
    adminDescription:
      'Optional preference not currently active in automatic scheduling or timetable quality scoring.',
    adminCategoryNote: 'Inactive — Not currently scored or enforced in automatic timetable calculations.',
  },
  S4: {
    adminTitle: 'Keep Each Teacher’s Daily Workload Balanced',
    adminDescription:
      'Distributes a teacher’s weekly lessons evenly across teaching days instead of overloading some days and leaving others nearly empty.',
  },
  S5: {
    adminTitle: 'Compact Teacher Schedules (Inactive)',
    adminDescription:
      'Optional preference not currently active in automatic scheduling or timetable quality scoring.',
    adminCategoryNote: 'Inactive — Not currently scored or enforced in automatic timetable calculations.',
  },
  S6: {
    adminTitle: 'Afternoon Placement for Activities (Inactive)',
    adminDescription:
      'Optional preference not currently active in automatic scheduling or timetable quality scoring.',
    adminCategoryNote: 'Inactive — Not currently scored or enforced in automatic timetable calculations.',
  },
};

export function getHardRuleCopy(id: string, fallbackName: string, fallbackDesc: string, mode: ExperienceMode): {
  title: string;
  description: string;
} {
  if (mode === 'advanced') {
    return { title: fallbackName, description: fallbackDesc };
  }
  const copy = HARD_RULE_PLAIN_COPY[id];
  return copy ? { title: copy.adminTitle, description: copy.adminDescription } : { title: fallbackName, description: fallbackDesc };
}

export function getSoftRuleCopy(id: string, fallbackName: string, fallbackDesc: string, mode: ExperienceMode): {
  title: string;
  description: string;
  inactiveNote?: string;
} {
  if (mode === 'advanced') {
    return { title: fallbackName, description: fallbackDesc };
  }
  const copy = SOFT_PREFERENCE_PLAIN_COPY[id];
  return copy
    ? {
        title: copy.adminTitle,
        description: copy.adminDescription,
        inactiveNote: copy.adminCategoryNote,
      }
    : { title: fallbackName, description: fallbackDesc };
}

export function formatDayDisplay(day: string | null | undefined): string {
  if (!day) return '';
  const trimmed = day.trim();
  if (!trimmed) return '';
  return trimmed.charAt(0).toUpperCase() + trimmed.slice(1).toLowerCase();
}

export function formatSlotDisplay(day: string | null | undefined, period: number | null | undefined): string {
  const dayLabel = formatDayDisplay(day);
  if (!dayLabel && period == null) return 'Selected Period';
  if (period == null) return dayLabel;
  return `${dayLabel} • Period ${period}`;
}

export function formatProtectionDisplay(
  level: ProtectionLevel | string | undefined,
  mode: ExperienceMode
): {
  label: string;
  badgeLabel: string;
  helperText: string;
} {
  const norm = level === 'HARD_LOCK' || level === 'PROTECTED' ? level : 'FLEXIBLE';
  if (mode === 'advanced') {
    if (norm === 'HARD_LOCK') {
      return {
        label: 'Hard Lock',
        badgeLabel: 'HARD_LOCK',
        helperText: 'Hard Lock — cannot move during manual edits or adaptive repair.',
      };
    }
    if (norm === 'PROTECTED') {
      return {
        label: 'Protected',
        badgeLabel: 'PROTECTED',
        helperText: 'Protected — repair moves this slot only when strictly necessary (50x penalty).',
      };
    }
    return {
      label: 'Flexible',
      badgeLabel: 'FLEXIBLE',
      helperText: 'Flexible — standard minimal-disruption priority.',
    };
  }

  if (norm === 'HARD_LOCK') {
    return {
      label: 'Locked (Never Move)',
      badgeLabel: 'Locked',
      helperText: 'This period is kept fixed and will not be changed automatically.',
    };
  }
  if (norm === 'PROTECTED') {
    return {
      label: 'Protected (Avoid Moving)',
      badgeLabel: 'Protected',
      helperText: 'Moved only if needed to solve an unavoidable timetable clash.',
    };
  }
  return {
    label: 'Allow Moving If Needed',
    badgeLabel: 'Adjustable',
    helperText: 'May be adjusted automatically if needed to keep the timetable valid.',
  };
}

export function formatDestinationDisplay(
  dest: DestinationEvaluation,
  mode: ExperienceMode
): {
  pillText: string;
  pillKind: string;
  cellClass: string;
} {
  if (dest.classification === 'VALID') {
    if (mode === 'advanced') {
      return {
        cellClass: 'is-dest-valid',
        pillKind: 'is-valid',
        pillText:
          dest.softPenaltyDelta < 0
            ? `Valid (${dest.qualityDelta >= 0 ? `+${dest.qualityDelta.toFixed(1)}` : dest.qualityDelta.toFixed(1)})`
            : 'Valid',
      };
    }
    return {
      cellClass: 'is-dest-valid',
      pillKind: 'is-valid',
      pillText: dest.softPenaltyDelta < 0 ? 'Great Fit' : 'Available',
    };
  }
  if (dest.classification === 'VALID_WITH_WARNING') {
    return {
      cellClass: 'is-dest-warning',
      pillKind: 'is-warning',
      pillText: mode === 'advanced' ? 'Warning' : 'Caution',
    };
  }
  if (dest.classification === 'VALID_WITH_PENALTY') {
    return {
      cellClass: 'is-dest-penalty',
      pillKind: 'is-penalty',
      pillText: mode === 'advanced' ? `+${dest.softPenaltyDelta} Pen` : 'Minor Trade-off',
    };
  }
  if (dest.classification === 'INVALID') {
    return {
      cellClass: 'is-dest-invalid',
      pillKind: 'is-invalid',
      pillText: mode === 'advanced' ? 'Conflict' : 'Clash (Fixable)',
    };
  }
  if (dest.classification === 'NO_OP') {
    return {
      cellClass: '',
      pillKind: 'is-neutral',
      pillText: mode === 'advanced' ? 'Same' : 'No Change',
    };
  }
  return { cellClass: '', pillKind: '', pillText: '' };
}

export function formatSuggestionImpactBadge(
  s: Pick<ReplacementSuggestion, 'softPenaltyDelta' | 'qualityDelta'>,
  mode: ExperienceMode
): {
  label: string;
  variant: 'jade' | 'gold' | 'neutral';
} {
  if (mode === 'advanced') {
    if (s.softPenaltyDelta === 0) return { label: 'Neutral', variant: 'neutral' };
    if (s.softPenaltyDelta < 0) {
      return {
        label: `Improves (${s.qualityDelta >= 0 ? `+${s.qualityDelta.toFixed(1)}` : s.qualityDelta.toFixed(1)})`,
        variant: 'jade',
      };
    }
    return { label: `+${s.softPenaltyDelta} Penalty`, variant: 'gold' };
  }

  if (s.softPenaltyDelta < 0) return { label: 'Improves Balance', variant: 'jade' };
  if (s.softPenaltyDelta === 0) return { label: 'Good Choice', variant: 'jade' };
  return { label: 'Valid (Slight Trade-off)', variant: 'gold' };
}

export function formatStrategyPlainExplanation(strategy: RepairStrategy | string, mode: ExperienceMode): string {
  switch (strategy) {
    case 'LOCAL_REPAIR':
      return mode === 'advanced'
        ? 'Strategy A — Local Repair'
        : 'Adjusted only nearby classes and periods directly connected to this edit';
    case 'PROGRESSIVE_EXPANSION_RING_1':
      return mode === 'advanced'
        ? 'Strategy B (Ring 1) — Neighbour Expansion'
        : 'Expanded search slightly to include related teachers and classes';
    case 'PROGRESSIVE_EXPANSION_RING_2':
      return mode === 'advanced'
        ? 'Strategy B (Ring 2) — Connected Subgraph'
        : 'Expanded search across connected classes to find a conflict-free fit';
    case 'GLOBAL_REOPTIMIZATION':
      return mode === 'advanced'
        ? 'Strategy C — Global Re-Optimization'
        : 'Checked across the full timetable while keeping unaffected periods unchanged';
    case 'NONE':
      return mode === 'advanced' ? 'Direct Verification' : 'Checked directly without needing extra adjustments';
    default:
      return strategy;
  }
}

export function formatRepairOutcomeStatus(
  status: RepairStatus,
  canApply: boolean,
  independentValidationPassed: boolean,
  mode: ExperienceMode
): {
  badgeLabel: string;
  badgeVariant: 'jade' | 'gold' | 'crimson' | 'neutral';
  headline: string;
  summaryText: string;
} {
  if (mode === 'advanced') {
    const variant =
      status === 'OPTIMAL' || status === 'FEASIBLE'
        ? 'jade'
        : status === 'CANCELLED'
        ? 'gold'
        : 'crimson';
    return {
      badgeLabel: status,
      badgeVariant: variant,
      headline: 'Adaptive Conflict Repair Proposal',
      summaryText:
        canApply && independentValidationPassed
          ? `Solver status ${status}; independently validated against H1–H10.`
          : `Solver status ${status}. Review constraints before applying.`,
    };
  }

  switch (status) {
    case 'OPTIMAL':
      return {
        badgeLabel: canApply && independentValidationPassed ? 'Ready to Apply' : 'Needs Review',
        badgeVariant: canApply && independentValidationPassed ? 'jade' : 'gold',
        headline: 'Changes Needed to Fix the Timetable',
        summaryText:
          canApply && independentValidationPassed
            ? 'Found the best adjustment that applies your change while keeping every mandatory school rule satisfied.'
            : 'An adjustment was computed, but validation checks must pass before applying.',
      };
    case 'FEASIBLE':
      return {
        badgeLabel: canApply && independentValidationPassed ? 'Valid Fix Found' : 'Blocked by Rules',
        badgeVariant: canApply && independentValidationPassed ? 'jade' : 'crimson',
        headline: 'Changes Needed to Fix the Timetable',
        summaryText:
          canApply && independentValidationPassed
            ? 'Found a working way to fit this change by adjusting nearby periods. Review the changes below before applying.'
            : 'The suggested adjustment did not pass the final school-rule safety check, so it cannot be applied.',
      };
    case 'INFEASIBLE':
      return {
        badgeLabel: 'No Valid Fix',
        badgeVariant: 'crimson',
        headline: 'Automatic Fix Not Possible Without Breaking Rules',
        summaryText:
          'This change cannot fit within all mandatory school rules right now (for example, locked periods or teacher limits block all alternatives).',
      };
    case 'TIMEOUT':
      return {
        badgeLabel: 'Timed Out',
        badgeVariant: 'gold',
        headline: 'Automatic Search Timed Out',
        summaryText:
          'The scheduler ran out of time before finding a complete conflict-free adjustment. Your active timetable has not changed.',
      };
    case 'CANCELLED':
      return {
        badgeLabel: 'Cancelled',
        badgeVariant: 'gold',
        headline: 'Automatic Adjustment Cancelled',
        summaryText: 'You stopped the search before changes were chosen. Your active timetable remains unchanged.',
      };
    case 'INVALID_INPUT':
    case 'MODEL_INVALID':
    case 'UNKNOWN':
    default:
      return {
        badgeLabel: 'Could Not Complete',
        badgeVariant: 'crimson',
        headline: 'Unable to Prepare Adjustment',
        summaryText:
          'A scheduling setup issue prevented automatic conflict repair from running. Your active timetable remains unchanged.',
      };
  }
}

export function formatConflictEntryPlain(conflict: RepairConflictEntry): string {
  const slot = formatSlotDisplay(conflict.day, conflict.period ? Number(conflict.period) || null : null);
  const teacherPart = conflict.teacher ? ` involving ${conflict.teacher}` : '';
  const classPart = conflict.className ? ` for Class ${conflict.className}` : '';
  const reason = (conflict.reason || '').trim();
  if (reason) {
    return `${slot}${classPart}${teacherPart}: ${reason}`;
  }
  return `${conflict.constraintName || 'Scheduling Rule'} at ${slot}${classPart}${teacherPart}`;
}

export function formatAssignmentSummary(a: {
  isFree?: boolean;
  subject?: string;
  teacherCode?: string;
  teacherName?: string;
}): string {
  if (!a || a.isFree) return 'Free Period';
  if (a.teacherCode && a.teacherName && a.teacherName !== a.teacherCode) {
    return `${a.subject} — ${a.teacherName} (${a.teacherCode})`;
  }
  return a.teacherCode ? `${a.subject} (${a.teacherCode})` : `${a.subject || 'Assigned'}`;
}

export interface RepairAdminViewModel {
  statusBanner: ReturnType<typeof formatRepairOutcomeStatus>;
  whatHappened: string;
  whyItHappened: string;
  requestedChanges: RepairAssignmentDelta[];
  cascadeAdjustments: RepairAssignmentDelta[];
  impact: {
    stillValid: boolean;
    validityLabel: string;
    conflictsResolvedText: string;
    remainingConflictsText: string;
    protectedMovedText: string;
    qualityEffectText: string;
    qualityDirection: 'improved' | 'unchanged' | 'decreased';
  };
  canApprove: boolean;
}

export function buildRepairAdminViewModel(
  preview: RepairPreviewResponse,
  mode: ExperienceMode
): RepairAdminViewModel {
  const statusBanner = formatRepairOutcomeStatus(
    preview.repairStatus,
    preview.canApply,
    preview.independentValidationPassed,
    mode
  );

  const introduced = preview.conflicts?.introducedByEditConflicts ?? [];
  const preExisting = preview.conflicts?.preExistingConflicts ?? [];
  const introCount = preview.conflicts?.introducedByEditCount ?? 0;
  const preCount = preview.conflicts?.preExistingCount ?? 0;
  const resolvedCount = preview.conflicts?.resolvedCount ?? 0;
  const remainingCount = preview.conflicts?.remainingCount ?? 0;

  let whatHappened: string;
  if (introduced.length > 0) {
    whatHappened = formatConflictEntryPlain(introduced[0]);
  } else if (preview.trigger === 'REPAIR_CONFLICTS' && preExisting.length > 0) {
    whatHappened = `Detected ${preCount} existing scheduling conflict(s) in the timetable (for example, ${formatConflictEntryPlain(
      preExisting[0]
    )}).`;
  } else if (preview.message) {
    whatHappened = preview.message;
  } else {
    whatHappened = 'Moving or swapping this period directly would cause a scheduling conflict.';
  }

  let whyItHappened: string;
  if (introCount > 0 && preCount === 0) {
    whyItHappened =
      'This conflict was caused directly by the change you requested (for example, the same teacher or lab room is already booked in that period). The timetable had no existing conflicts beforehand.';
  } else if (introCount > 0 && preCount > 0) {
    whyItHappened = `Your requested change introduced ${introCount} new conflict(s), while ${preCount} unrelated conflict(s) already existed elsewhere in the schedule.`;
  } else if (preCount > 0) {
    whyItHappened = `This conflict (${preCount} item${preCount === 1 ? '' : 's'}) existed in the schedule before your latest edit — it was not caused by this edit.`;
  } else if (!preview.canApply) {
    whyItHappened =
      'Mandatory school rules (such as preventing teacher double-booking or respecting locked periods) do not leave a valid alternative arrangement.';
  } else {
    whyItHappened =
      'Because a direct two-period swap was not allowed by school rules, one or more neighboring periods also need to shift to keep every teacher and class clash-free.';
  }

  const moved = preview.movedAssignments ?? [];
  const requestedChanges = moved.filter((m) => m.role === 'REQUESTED_EDIT');
  const cascadeAdjustments = moved.filter((m) => m.role !== 'REQUESTED_EDIT');

  const stillValid = Boolean(preview.canApply && preview.independentValidationPassed && remainingCount === 0);
  const validityLabel = stillValid
    ? 'Yes — All mandatory school rules are satisfied'
    : preview.canApply && preview.independentValidationPassed
    ? `Valid fix applied, though ${remainingCount} prior conflict(s) still remain`
    : 'No — A valid, rule-compliant timetable could not be produced';

  const conflictsResolvedText =
    resolvedCount > 0
      ? `Resolved ${resolvedCount} scheduling conflict${resolvedCount === 1 ? '' : 's'}.`
      : stillValid
      ? 'Avoided the conflict triggered by the edit.'
      : 'No conflicts were resolved.';

  const remainingConflictsText =
    remainingCount === 0
      ? '0 scheduling conflicts remain in the timetable.'
      : `${remainingCount} scheduling conflict${remainingCount === 1 ? '' : 's'} remain${
          remainingCount === 1 ? 's' : ''
        } after adjustment.`;

  const protMoved = preview.metrics?.protectedAssignmentsMovedCount ?? 0;
  const protectedMovedText =
    protMoved === 0
      ? 'No protected periods had to be moved.'
      : `${protMoved} protected period${protMoved === 1 ? '' : 's'} had to be adjusted to make this fit.`;

  const delta = preview.metrics?.qualityDelta ?? 0;
  const qBefore = preview.metrics?.qualityBefore ?? 0;
  const qAfter = preview.metrics?.qualityAfter ?? 0;
  let qualityDirection: 'improved' | 'unchanged' | 'decreased' = 'unchanged';
  let qualityEffectText = `Timetable balance stayed the same (${qAfter.toFixed(1)} / 100).`;
  if (delta > 0.05) {
    qualityDirection = 'improved';
    qualityEffectText = `Timetable balance improved slightly (+${delta.toFixed(1)}, from ${qBefore.toFixed(1)} to ${qAfter.toFixed(1)}).`;
  } else if (delta < -0.05) {
    qualityDirection = 'decreased';
    qualityEffectText = `Timetable balance dipped slightly (${delta.toFixed(1)}, from ${qBefore.toFixed(1)} to ${qAfter.toFixed(1)}) to fit your edit.`;
  }

  return {
    statusBanner,
    whatHappened,
    whyItHappened,
    requestedChanges,
    cascadeAdjustments,
    impact: {
      stillValid,
      validityLabel,
      conflictsResolvedText,
      remainingConflictsText,
      protectedMovedText,
      qualityEffectText,
      qualityDirection,
    },
    canApprove: Boolean(preview.canApply && preview.independentValidationPassed),
  };
}

export interface PlainInsightFinding {
  id: string;
  severity: 'good' | 'attention' | 'info';
  title: string;
  whatItMeans: string;
  whyItMatters: string;
  suggestedAction?: {
    label: string;
    section: 'classes' | 'teachers' | 'subjects' | 'substitutions';
  };
}

/**
 * Computes conservative, data-backed plain-language interpretations from analytics
 * without inventing unsupported conclusions.
 */
export function buildPlainInsightsFindings(
  overview: SchoolOverviewMetrics | undefined,
  teachers: TeacherAnalyticsItem[],
  activeClassItem?: ClassAnalyticsItem
): PlainInsightFinding[] {
  const findings: PlainInsightFinding[] = [];
  if (!overview) return findings;

  if (overview.totalHardViolations === 0 && overview.unscheduledAllocationCount === 0) {
    findings.push({
      id: 'validity',
      severity: 'good',
      title: 'All school scheduling rules pass with zero conflicts',
      whatItMeans: `All ${overview.totalScheduledSlots} teaching slots are filled with no teacher clashes, double bookings, or missing syllabus periods.`,
      whyItMatters: 'The timetable is ready for classes, teachers, and parent exports.',
    });
  } else {
    findings.push({
      id: 'conflicts',
      severity: 'attention',
      title: `${overview.totalHardViolations} scheduling conflict(s) require attention`,
      whatItMeans:
        overview.unscheduledAllocationCount > 0
          ? `${overview.unscheduledAllocationCount} planned subject allocation(s) could not yet be placed, or rules are violated.`
          : 'One or more mandatory scheduling rules are currently broken in the grid.',
      whyItMatters: 'Resolving these prevents teacher double-bookings or missing class periods.',
    });
  }

  const unevenTeachers = teachers
    .filter((t) => !t.isFreeTeacher && t.scheduledWeeklyPeriods > 0 && t.dailyLoadSpread >= 3)
    .sort((a, b) => b.dailyLoadSpread - a.dailyLoadSpread || b.internalIdleGaps - a.internalIdleGaps);

  if (unevenTeachers.length > 0) {
    const top = unevenTeachers[0];
    findings.push({
      id: 'teacher-balance',
      severity: 'attention',
      title: `${unevenTeachers.length} teacher(s) have an uneven daily teaching load`,
      whatItMeans: `For example, ${top.teacherName} (${top.teacherCode}) teaches ${top.minDailyLoad} to ${top.maxDailyLoad} periods across different days.`,
      whyItMatters: 'Very heavy days next to light days increase teacher fatigue and reduce daily flexibility for cover duties.',
      suggestedAction: { label: 'Inspect Teacher Workload', section: 'teachers' },
    });
  } else if (overview.activeTeachers > 0) {
    findings.push({
      id: 'teacher-balance-good',
      severity: 'good',
      title: 'Teachers’ daily schedules are evenly balanced',
      whatItMeans: `Active teachers average ${overview.averageTeacherWeeklyLoad.toFixed(1)} periods/week (${overview.minTeacherWeeklyLoad}–${overview.maxTeacherWeeklyLoad}) without extreme day-to-day swings.`,
      whyItMatters: 'Balanced days help teachers maintain consistent energy and planning time.',
    });
  }

  const highGapTeachers = teachers
    .filter((t) => !t.isFreeTeacher && t.internalIdleGaps >= 6)
    .sort((a, b) => b.internalIdleGaps - a.internalIdleGaps);
  if (highGapTeachers.length > 0) {
    const topGap = highGapTeachers[0];
    findings.push({
      id: 'idle-gaps',
      severity: 'info',
      title: `${highGapTeachers.length} teacher(s) have multiple waiting gaps between classes`,
      whatItMeans: `${topGap.teacherName} (${topGap.teacherCode}) has ${topGap.internalIdleGaps} free periods falling between their first and last lesson of a day.`,
      whyItMatters: 'Free mid-day gaps can double as ready substitution windows, though very high gaps fragment a teacher’s day.',
      suggestedAction: { label: 'Find Substitute Windows', section: 'substitutions' },
    });
  }

  if (activeClassItem && activeClassItem.sameDayRepeatedSubjectInstances > 0) {
    findings.push({
      id: 'class-repeats',
      severity: 'info',
      title: `Class ${activeClassItem.displayName} has ${activeClassItem.sameDayRepeatedSubjectInstances} subject(s) repeating on the same day`,
      whatItMeans: 'Some subjects appear twice in a single day instead of spreading across different days.',
      whyItMatters: 'Unless intended for double-period sessions, spreading lessons across days usually improves student retention.',
      suggestedAction: { label: 'Review Class Distribution', section: 'classes' },
    });
  }

  if (overview.totalS1ConcentratedDays === 0 && overview.totalS2ConsecutiveTwoPeriodOccurrences === 0) {
    findings.push({
      id: 'subject-spacing',
      severity: 'good',
      title: 'Subjects are spread nicely across school days',
      whatItMeans: 'No classes have subjects clustered unnecessarily or two-period subjects scheduled on consecutive days.',
      whyItMatters: 'Steady weekly spacing gives students regular practice without overload.',
      suggestedAction: { label: 'Inspect Subject Placement', section: 'subjects' },
    });
  }

  return findings;
}
