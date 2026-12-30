import type {
  ClassAnalyticsItem,
  DestinationEvaluation,
  ObjectiveImplementationStatus,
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

export interface RulePlainCopy {
  title: string;
  description: string;
  inactiveNote?: string;
}

export type UnifiedSoftObjectiveState = 'ACTIVE' | 'INACTIVE' | 'NOT_EVALUATED';

export function resolveSoftObjectiveState(obj: {
  id: string;
  enabled: boolean;
  weight: number;
  mode?: 'OFF' | 'SOFT' | 'HARD';
  implementationStatus?: ObjectiveImplementationStatus | string;
}): UnifiedSoftObjectiveState {
  if (obj.implementationStatus === 'NOT_IMPLEMENTED') {
    return 'NOT_EVALUATED';
  }
  if (obj.id === 'S7' && obj.mode === 'HARD') {
    return 'ACTIVE';
  }
  if (obj.id === 'S7' && obj.mode === 'OFF') {
    return 'INACTIVE';
  }
  return obj.enabled && obj.weight > 0 ? 'ACTIVE' : 'INACTIVE';
}

const HARD_RULE_PLAIN_COPY: Record<string, RulePlainCopy> = {
  H1: {
    title: 'Class Teacher Opens Morning Period 1',
    description:
      'Assigns each class with its designated class teacher for Period 1 in the morning whenever possible.',
  },
  H2: {
    title: 'Break Between Consecutive Lessons',
    description:
      'Prevents any teacher from teaching too many back-to-back periods without a break.',
  },
  H3: {
    title: 'Every Class Period Properly Assigned',
    description:
      'Ensures every required class period has one subject and teacher assigned, without missing or overlapping classes.',
  },
  H4: {
    title: 'One Teacher in One Class at a Time',
    description:
      'Prevents scheduling the same teacher in two different classrooms during the same period.',
  },
  H5: {
    title: 'Computer Lab Capacity Limit',
    description:
      'Limits simultaneous computer sessions so classes never exceed available computer lab capacity.',
  },
  H6: {
    title: 'No P.E. During Restricted Morning Period',
    description:
      'Keeps Physical Education out of the configured morning restricted period (typically Period 1).',
  },
  H7: {
    title: 'No P.E. Immediately After Recess',
    description:
      'Avoids scheduling strenuous Physical Education right after students return from the recess break.',
  },
  H8: {
    title: 'Daily Limit on Activity Periods',
    description:
      'Caps non-academic activity periods (P.E., Art, Craft, Computer, Library) per class each day.',
  },
  H9: {
    title: 'Exact Weekly Period Count Per Subject',
    description:
      'Guarantees every class receives the exact weekly periods allotted to every subject.',
  },
  H10: {
    title: 'Separate Lab and P.E. Across Recess',
    description:
      'Places Computer Lab and P.E. on opposite sides of recess when both fall on the same full school day.',
  },
  H11: {
    title: 'Split Repeated Daily Lectures Across Recess',
    description:
      'When a regular (non-lab) subject occurs twice on the same day, schedules one before recess and one after recess using the configured recess break.',
  },
  H12: {
    title: 'Daily Limit Per Theory Subject',
    description:
      'Each division gets at most 1 lecture per day for any theory subject with 1–5 weekly lectures, and at most 2 per day for 6 or more weekly lectures. Practical and lab blocks are exempt.',
  },
  H13: {
    title: 'Synchronized Standard-Wide Activities',
    description:
      'Keeps shared group activities (such as Scouts & Guides) at the exact same day, time, and duration across every participating division, with no overlapping regular classes.',
  },
};

const SOFT_PREFERENCE_PLAIN_COPY: Record<string, RulePlainCopy> = {
  S1: {
    title: 'Spread Each Subject Evenly Across the Week',
    description:
      'Avoids clustering too many periods of the same subject onto one day when spreading across days works better.',
  },
  S2: {
    title: 'Avoid Back-to-Back Days for Two-Period Subjects',
    description:
      'Places subjects with 2 periods per week on non-consecutive days for steadier weekly spacing.',
  },
  S3: {
    title: 'Space Repeated Subjects Evenly Through the Week',
    description:
      'Avoids crowding multi-period subjects (3+ lessons per week) onto back-to-back days when balanced spacing works.',
  },
  S4: {
    title: 'Keep Each Teacher’s Daily Workload Balanced',
    description:
      'Distributes a teacher’s weekly lessons evenly across teaching days to prevent heavy overload days alongside light days.',
  },
  S5: {
    title: 'Minimize Teacher Mid-Day Waiting Gaps',
    description:
      'Groups each teacher’s lessons closer together within the day to cut unnecessary idle gaps between classes.',
  },
  S6: {
    title: 'Prevent Long Runs of Heavy Academic Subjects',
    description:
      'Avoids scheduling more than 3 heavy academic periods in a row without an activity, special curricular, or language break.',
  },
  S7: {
    title: 'Avoid Back-to-Back Periods of the Same Subject',
    description:
      'Prevents or discourages two regular lectures of the same subject in consecutive periods (practical/lab blocks stay allowed).',
  },
  S8: {
    title: 'Distribute Language Subjects Across the Day',
    description:
      'Avoids back-to-back language periods and unnecessary clustering of configured language subjects on the same day.',
  },
  S9: {
    title: 'Cover Every Active Day for Frequent Subjects',
    description:
      'Spreads any regular subject whose weekly periods equal or exceed the school week across all active working days.',
  },
};

export function getHardRuleCopy(
  id: string,
  fallbackName: string,
  fallbackDesc: string
): {
  title: string;
  description: string;
  technicalName: string;
} {
  const copy = HARD_RULE_PLAIN_COPY[id];
  return copy
    ? { title: copy.title, description: copy.description, technicalName: fallbackName }
    : { title: fallbackName, description: fallbackDesc, technicalName: fallbackName };
}

export function getSoftRuleCopy(
  id: string,
  fallbackName: string,
  fallbackDesc: string
): {
  title: string;
  description: string;
  inactiveNote?: string;
  technicalName: string;
} {
  const copy = SOFT_PREFERENCE_PLAIN_COPY[id];
  return copy
    ? {
        title: copy.title,
        description: copy.description,
        inactiveNote: copy.inactiveNote,
        technicalName: fallbackName,
      }
    : { title: fallbackName, description: fallbackDesc, technicalName: fallbackName };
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

export function formatProtectionDisplay(level: ProtectionLevel | string | undefined): {
  label: string;
  badgeLabel: string;
  helperText: string;
} {
  const norm = level === 'HARD_LOCK' || level === 'PROTECTED' ? level : 'FLEXIBLE';
  if (norm === 'HARD_LOCK') {
    return {
      label: 'Hard Lock (Never Move)',
      badgeLabel: 'Hard Lock',
      helperText: 'Locked in place — cannot move during manual edits or automatic conflict repair.',
    };
  }
  if (norm === 'PROTECTED') {
    return {
      label: 'Protected (Avoid Moving)',
      badgeLabel: 'Protected',
      helperText: 'Moved only if strictly necessary to solve an unavoidable timetable clash (high disruption penalty).',
    };
  }
  return {
    label: 'Flexible (Allow Moving)',
    badgeLabel: 'Flexible',
    helperText: 'May adjust cleanly with minimal disruption when needed to resolve a conflict.',
  };
}

export function formatDestinationDisplay(dest: DestinationEvaluation): {
  pillText: string;
  pillKind: string;
  cellClass: string;
} {
  if (dest.classification === 'VALID') {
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
      pillText: 'Caution',
    };
  }
  if (dest.classification === 'VALID_WITH_PENALTY') {
    return {
      cellClass: 'is-dest-penalty',
      pillKind: 'is-penalty',
      pillText: 'Minor Trade-off',
    };
  }
  if (dest.classification === 'INVALID') {
    return {
      cellClass: 'is-dest-invalid',
      pillKind: 'is-invalid',
      pillText: 'Clash (Auto-Fix)',
    };
  }
  if (dest.classification === 'NO_OP') {
    return {
      cellClass: '',
      pillKind: 'is-neutral',
      pillText: 'No Change',
    };
  }
  return { cellClass: '', pillKind: '', pillText: '' };
}

export function formatSuggestionImpactBadge(
  s: Pick<ReplacementSuggestion, 'softPenaltyDelta'>
): {
  label: string;
  variant: 'jade' | 'gold' | 'neutral';
} {
  if (s.softPenaltyDelta < 0) return { label: 'Improves Balance', variant: 'jade' };
  if (s.softPenaltyDelta === 0) return { label: 'Good Choice', variant: 'jade' };
  return { label: 'Valid (Minor Trade-off)', variant: 'gold' };
}

export function formatStrategyPlainExplanation(strategy: RepairStrategy | string): string {
  switch (strategy) {
    case 'LOCAL_REPAIR':
      return 'Adjusted only nearby classes and periods directly connected to this edit';
    case 'DIRECT_CONFLICT_CLASSES':
      return 'Adjusted the edited class together with the specific conflicting classes involved';
    case 'PROGRESSIVE_EXPANSION_RING_1':
      return 'Expanded the check slightly to immediately related teachers and classes';
    case 'PROGRESSIVE_EXPANSION_RING_2':
      return 'Expanded across connected classes to find a valid timetable arrangement';
    case 'GLOBAL_REOPTIMIZATION':
      return 'Checked across the full timetable while keeping unaffected periods unchanged wherever possible';
    case 'NONE':
      return 'Checked directly against all mandatory school rules';
    default:
      return strategy;
  }
}

export function formatRepairOutcomeStatus(
  status: RepairStatus,
  canApply: boolean,
  independentValidationPassed: boolean
): {
  badgeLabel: string;
  badgeVariant: 'jade' | 'gold' | 'crimson' | 'neutral';
  headline: string;
  summaryText: string;
} {
  switch (status) {
    case 'OPTIMAL':
      return {
        badgeLabel: canApply && independentValidationPassed ? 'Ready to Apply' : 'Needs Review',
        badgeVariant: canApply && independentValidationPassed ? 'jade' : 'gold',
        headline: 'Changes Needed to Fix the Timetable',
        summaryText:
          canApply && independentValidationPassed
            ? 'Found the least disruptive valid adjustment that fits your change while satisfying every mandatory school rule.'
            : 'An adjustment was computed, but final validation checks must pass before applying.',
      };
    case 'FEASIBLE':
      return {
        badgeLabel: canApply && independentValidationPassed ? 'Valid Fix Found' : 'Blocked by Rules',
        badgeVariant: canApply && independentValidationPassed ? 'jade' : 'crimson',
        headline: 'Changes Needed to Fix the Timetable',
        summaryText:
          canApply && independentValidationPassed
            ? 'Found a valid timetable adjustment by shifting related periods and verified it against all mandatory rules.'
            : 'The proposed adjustment did not pass the independent school-rule check, so it cannot be applied.',
      };
    case 'INFEASIBLE':
      return {
        badgeLabel: 'No Valid Fix',
        badgeVariant: 'crimson',
        headline: 'Automatic Fix Not Possible Without Breaking Rules',
        summaryText:
          'This change cannot fit within all mandatory school rules right now (for example, teacher limits or locked periods block all alternatives).',
      };
    case 'TIMEOUT':
      return {
        badgeLabel: 'Timed Out',
        badgeVariant: 'gold',
        headline: 'Automatic Search Timed Out',
        summaryText:
          'The timetable search ran out of time before finding a complete conflict-free adjustment. A timeout does not prove no valid adjustment exists. Your active timetable remains untouched.',
      };
    case 'CANCELLED':
      return {
        badgeLabel: 'Cancelled',
        badgeVariant: 'gold',
        headline: 'Automatic Search Cancelled',
        summaryText: 'You stopped the automatic repair before changes were selected. Your active timetable remains untouched.',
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
          'A scheduling setup issue prevented automatic conflict repair from completing. Your active timetable remains untouched.',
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
  yourRequestedEdit: string;
  whatHappened: string;
  whyItHappened: string;
  requestedChanges: RepairAssignmentDelta[];
  cascadeAdjustments: RepairAssignmentDelta[];
  otherAffectedClasses: string[];
  otherAffectedTeachers: string[];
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

export function buildRepairAdminViewModel(preview: RepairPreviewResponse): RepairAdminViewModel {
  const statusBanner = formatRepairOutcomeStatus(
    preview.repairStatus,
    preview.canApply,
    preview.independentValidationPassed
  );

  const introduced = preview.conflicts?.introducedByEditConflicts ?? [];
  const preExisting = preview.conflicts?.preExistingConflicts ?? [];
  const introCount = preview.conflicts?.introducedByEditCount ?? 0;
  const preCount = preview.conflicts?.preExistingCount ?? 0;
  const resolvedCount = preview.conflicts?.resolvedCount ?? 0;
  const remainingCount = preview.conflicts?.remainingCount ?? 0;

  let yourRequestedEdit: string;
  if (preview.trigger === 'REPAIR_CONFLICTS') {
    yourRequestedEdit = 'Repair existing scheduling conflicts across the active timetable while keeping unaffected periods unchanged.';
  } else if (preview.source && preview.target && preview.trigger === 'MOVE') {
    yourRequestedEdit = `Move Class ${preview.classId ?? ''} from ${formatSlotDisplay(
      preview.source.day,
      preview.source.period
    )} to empty slot ${formatSlotDisplay(preview.target.day, preview.target.period)} (leaving the original slot free).`;
  } else if (preview.source && preview.target) {
    yourRequestedEdit = `Swap Class ${preview.classId ?? ''} between ${formatSlotDisplay(
      preview.source.day,
      preview.source.period
    )} and ${formatSlotDisplay(preview.target.day, preview.target.period)}.`;
  } else {
    yourRequestedEdit = preview.message || 'Apply requested period adjustment.';
  }

  let whatHappened: string;
  if (introduced.length > 0) {
    whatHappened = formatConflictEntryPlain(introduced[0]);
  } else if (preview.trigger === 'REPAIR_CONFLICTS' && preExisting.length > 0) {
    whatHappened = `Detected ${preCount} pre-existing scheduling conflict(s) (for example, ${formatConflictEntryPlain(
      preExisting[0]
    )}).`;
  } else if (preview.message) {
    whatHappened = preview.message;
  } else {
    whatHappened = 'Moving or swapping this period directly would create a scheduling rule conflict.';
  }

  let whyItHappened: string;
  if (introCount > 0 && preCount === 0) {
    whyItHappened =
      'This conflict was introduced directly by your requested edit (no conflicts existed beforehand).';
  } else if (introCount > 0 && preCount > 0) {
    whyItHappened = `Your requested edit introduced ${introCount} new conflict(s), while ${preCount} unrelated conflict(s) already existed beforehand.`;
  } else if (preCount > 0) {
    whyItHappened = `This conflict (${preCount} item${preCount === 1 ? '' : 's'}) existed in the schedule before this edit — it was not caused by your request.`;
  } else if (!preview.canApply) {
    whyItHappened =
      'Mandatory school rules (such as preventing teacher double-booking or respecting hard-locked periods) leave no valid alternative arrangement.';
  } else {
    whyItHappened =
      'Because a direct two-period swap breaks a mandatory rule, one or more neighboring periods also shift so every class and teacher remains conflict-free.';
  }

  const moved = preview.movedAssignments ?? [];
  const requestedChanges = moved.filter((m) => m.role === 'REQUESTED_EDIT');
  const cascadeAdjustments = moved.filter((m) => m.role !== 'REQUESTED_EDIT');

  const requestedClassSet = new Set(requestedChanges.map((m) => m.classDisplayName || m.classId));
  const otherAffectedClasses = Array.from(
    new Set(
      cascadeAdjustments
        .map((m) => m.classDisplayName || m.classId)
        .filter((name) => Boolean(name) && !requestedClassSet.has(name))
    )
  );
  const cascadeTeacherSet = new Set<string>();
  for (const m of cascadeAdjustments) {
    if (!m.previousAssignment.isFree && m.previousAssignment.teacherCode) {
      cascadeTeacherSet.add(m.previousAssignment.teacherCode);
    }
    if (!m.proposedAssignment.isFree && m.proposedAssignment.teacherCode) {
      cascadeTeacherSet.add(m.proposedAssignment.teacherCode);
    }
  }
  const otherAffectedTeachers = Array.from(cascadeTeacherSet);

  const stillValid = Boolean(preview.canApply && preview.independentValidationPassed && remainingCount === 0);
  const validityLabel = stillValid
    ? 'Yes — All mandatory school rules (H1–H13) pass with 0 conflicts'
    : preview.canApply && preview.independentValidationPassed
    ? `Valid adjustment available, though ${remainingCount} pre-existing conflict(s) remain`
    : 'No — A valid, rule-compliant timetable could not be produced';

  const conflictsResolvedText =
    resolvedCount > 0
      ? `Resolved ${resolvedCount} scheduling conflict${resolvedCount === 1 ? '' : 's'}.`
      : stillValid
      ? 'Avoided the conflict triggered by this edit.'
      : !preview.canApply
      ? 'No changes were applied (active timetable remains untouched).'
      : 'No conflicts were resolved.';

  const remainingConflictsText = !preview.canApply
    ? remainingCount === 0
      ? '0 conflicts in your untouched active timetable.'
      : `${remainingCount} pre-existing conflict${remainingCount === 1 ? '' : 's'} remain in your untouched active timetable.`
    : remainingCount === 0
    ? '0 conflicts remain in the timetable.'
    : `${remainingCount} conflict${remainingCount === 1 ? '' : 's'} remain${remainingCount === 1 ? 's' : ''} after adjustment.`;

  const protMoved = preview.metrics?.protectedAssignmentsMovedCount ?? 0;
  const protectedMovedText =
    protMoved === 0
      ? 'No Protected or Hard-Locked periods had to be moved.'
      : `${protMoved} Protected period${protMoved === 1 ? '' : 's'} had to shift to fit this edit (0 Hard-Locked periods moved).`;

  const softDelta = preview.metrics?.softPenaltyDelta ?? 0;

  let qualityDirection: 'improved' | 'unchanged' | 'decreased' = 'unchanged';
  let qualityEffectText = 'Weekly scheduling preference balance unchanged.';
  if (softDelta < 0) {
    qualityDirection = 'improved';
    qualityEffectText = 'Improves weekly scheduling preference balance under active rules.';
  } else if (softDelta > 0) {
    qualityDirection = 'decreased';
    qualityEffectText = 'Minor scheduling preference trade-off to resolve the clash.';
  }

  return {
    statusBanner,
    yourRequestedEdit,
    whatHappened,
    whyItHappened,
    requestedChanges,
    cascadeAdjustments,
    otherAffectedClasses,
    otherAffectedTeachers,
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
      title: 'All mandatory school scheduling rules pass with zero conflicts',
      whatItMeans: `All ${overview.totalScheduledSlots} teaching slots are filled with no teacher clashes, lab over-bookings, or missing syllabus periods.`,
      whyItMatters: 'The timetable is ready for classes, teachers, and parent/staff exports.',
    });
  } else {
    findings.push({
      id: 'conflicts',
      severity: 'attention',
      title: `${overview.totalHardViolations} scheduling conflict(s) require attention`,
      whatItMeans:
        overview.unscheduledAllocationCount > 0
          ? `${overview.unscheduledAllocationCount} planned subject allocation(s) could not yet be placed, or mandatory rules are broken.`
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

  if (
    overview.totalS1ConcentratedDays === 0 &&
    overview.totalS2ConsecutiveTwoPeriodOccurrences === 0 &&
    (overview.totalS3ClusteredWindows ?? 0) === 0
  ) {
    findings.push({
      id: 'subject-spacing',
      severity: 'good',
      title: 'Subjects are spread nicely across school days',
      whatItMeans:
        'No classes have subjects clustered unnecessarily or multi-period subjects grouped on consecutive days.',
      whyItMatters: 'Steady weekly spacing gives students regular practice without overload.',
      suggestedAction: { label: 'Inspect Subject Placement', section: 'subjects' },
    });
  }

  return findings;
}
