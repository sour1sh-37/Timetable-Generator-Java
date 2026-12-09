import test from 'node:test';
import assert from 'node:assert/strict';
import {
  normalizeExperienceMode,
  getStoredExperienceMode,
  getExperienceModeLabel,
} from '../src/utils/experienceMode.ts';
import {
  getHardRuleCopy,
  getSoftRuleCopy,
  formatProtectionDisplay,
  formatDestinationDisplay,
  formatSuggestionImpactBadge,
  formatRepairOutcomeStatus,
  buildRepairAdminViewModel,
  buildPlainInsightsFindings,
} from '../src/utils/plainLanguage.ts';

test('experienceMode defaults to admin and normalizes persisted strings safely', () => {
  assert.equal(getStoredExperienceMode(), 'admin');
  assert.equal(normalizeExperienceMode(null), 'admin');
  assert.equal(normalizeExperienceMode('unknown'), 'admin');
  assert.equal(normalizeExperienceMode('advanced'), 'advanced');
  assert.equal(getExperienceModeLabel('admin'), 'Administrator Mode');
  assert.equal(getExperienceModeLabel('advanced'), 'Advanced Mode');
});

test('getHardRuleCopy and getSoftRuleCopy translate for Admin View while keeping S3/S5/S6 strictly inactive', () => {
  const h4Admin = getHardRuleCopy('H4', 'No Teacher Double-Booking', 'Strict clash rule', 'admin');
  assert.match(h4Admin.title, /One Teacher in One Class/i);

  const h4Adv = getHardRuleCopy('H4', 'No Teacher Double-Booking', 'Strict clash rule', 'advanced');
  assert.equal(h4Adv.title, 'No Teacher Double-Booking');
  assert.equal(h4Adv.description, 'Strict clash rule');

  for (const inactiveId of ['S3', 'S5', 'S6']) {
    const soft = getSoftRuleCopy(inactiveId, 'Legacy Title', 'Legacy Desc', 'admin');
    assert.match(soft.title, /Inactive/i);
    assert.match(soft.inactiveNote ?? '', /Inactive/i);
  }
});

test('formatProtectionDisplay, formatDestinationDisplay, and formatSuggestionImpactBadge adapt to mode', () => {
  assert.equal(formatProtectionDisplay('HARD_LOCK', 'admin').label, 'Locked (Never Move)');
  assert.equal(formatProtectionDisplay('FLEXIBLE', 'admin').label, 'Allow Moving If Needed');
  assert.equal(formatProtectionDisplay('PROTECTED', 'advanced').badgeLabel, 'PROTECTED');

  const baseDest = {
    day: 'MONDAY',
    period: 3,
    timing: '08:25 - 09:00',
    isValid: true,
    hasSoftPenalty: true,
    hasWarnings: false,
    hardViolations: 0,
    softPenaltyBefore: 100,
    softPenaltyAfter: 120,
    softPenaltyDelta: 20,
    qualityScore: 88,
    qualityDelta: -1.5,
    currentAssignment: {
      classId: 'VA',
      classDisplayName: 'V/A',
      subject: 'MATH',
      subjectCategory: 'CORE_ACADEMIC',
      teacherCode: 'T01',
      teacherName: 'Teacher 1',
      allocationId: 1,
      isFree: false,
    },
    errors: [],
    warnings: [],
    newWarnings: [],
    summaryReason: 'Slight clustering',
  };

  assert.equal(
    formatDestinationDisplay({ ...baseDest, classification: 'VALID_WITH_PENALTY' }, 'admin').pillText,
    'Minor Trade-off'
  );
  assert.equal(
    formatDestinationDisplay({ ...baseDest, classification: 'VALID_WITH_PENALTY' }, 'advanced').pillText,
    '+20 Pen'
  );
  assert.equal(
    formatDestinationDisplay({ ...baseDest, classification: 'INVALID' }, 'admin').pillText,
    'Clash (Fixable)'
  );

  assert.equal(formatSuggestionImpactBadge({ softPenaltyDelta: -20, qualityDelta: 1.5 }, 'admin').label, 'Improves Balance');
  assert.equal(formatSuggestionImpactBadge({ softPenaltyDelta: 10, qualityDelta: -0.5 }, 'advanced').label, '+10 Penalty');
});

test('formatRepairOutcomeStatus handles every solver status and enforces independent validation gate on FEASIBLE', () => {
  const feasiblePass = formatRepairOutcomeStatus('FEASIBLE', true, true, 'admin');
  assert.equal(feasiblePass.badgeVariant, 'jade');
  assert.equal(feasiblePass.headline, 'Changes Needed to Fix the Timetable');

  const feasibleFailedValidation = formatRepairOutcomeStatus('FEASIBLE', false, false, 'admin');
  assert.equal(feasibleFailedValidation.badgeVariant, 'crimson');
  assert.equal(feasibleFailedValidation.badgeLabel, 'Blocked by Rules');

  for (const status of ['INFEASIBLE', 'TIMEOUT', 'CANCELLED', 'MODEL_INVALID', 'INVALID_INPUT', 'UNKNOWN']) {
    const res = formatRepairOutcomeStatus(status, false, false, 'admin');
    assert.ok(res.headline.length > 5);
    assert.ok(res.summaryText.length > 10);
  }
});

test('buildRepairAdminViewModel separates requested edit from cascade moves and distinguishes pre-existing vs introduced conflicts', () => {
  const mkSummary = (subject, teacherCode) => ({
    classId: 'VA',
    classDisplayName: 'V/A',
    subject,
    subjectCategory: 'CORE_ACADEMIC',
    teacherCode,
    teacherName: teacherCode,
    allocationId: 1,
    isFree: false,
  });

  const introducedPreview = {
    status: 'SUCCESS',
    proposalId: 'prop-1',
    baseRevision: 4,
    repairStatus: 'OPTIMAL',
    strategyUsed: 'LOCAL_REPAIR',
    canApply: true,
    independentValidationPassed: true,
    message: 'Repaired cleanly',
    trigger: 'SWAP',
    classId: 'VA',
    source: null,
    target: null,
    movedAssignments: [
      {
        classId: 'VA',
        classDisplayName: 'V/A',
        day: 'MONDAY',
        period: 3,
        timing: '08:25 - 09:00',
        previousAssignment: mkSummary('ENGLISH', 'T02'),
        proposedAssignment: mkSummary('MATH', 'T01'),
        protectionLevel: 'FLEXIBLE',
        role: 'REQUESTED_EDIT',
      },
      {
        classId: 'VB',
        classDisplayName: 'V/B',
        day: 'MONDAY',
        period: 3,
        timing: '08:25 - 09:00',
        previousAssignment: mkSummary('MATH', 'T01'),
        proposedAssignment: mkSummary('SCIENCE', 'T03'),
        protectionLevel: 'FLEXIBLE',
        role: 'REPAIR_MOVE',
      },
    ],
    affectedTeachers: ['T01', 'T02', 'T03'],
    affectedClasses: ['V/A', 'V/B'],
    affectedPeriods: ['MONDAY P3'],
    conflicts: {
      preExistingCount: 0,
      introducedByEditCount: 1,
      resolvedCount: 1,
      resolvedPreExistingCount: 0,
      resolvedIntroducedCount: 1,
      remainingCount: 0,
      remainingPreExistingCount: 0,
      remainingIntroducedCount: 0,
      preExistingConflicts: [],
      introducedByEditConflicts: [
        {
          constraintId: 'H4',
          constraintName: 'Teacher Clash',
          severity: 'HARD',
          day: 'MONDAY',
          period: '3',
          className: 'V/B',
          teacher: 'T01',
          subject: 'MATH',
          conflictingAssignments: 'V/A vs V/B',
          reason: 'T01 is already teaching V/B in Period 3',
        },
      ],
      resolvedConflicts: [],
      remainingConflicts: [],
    },
    metrics: {
      changedAssignmentsCount: 2,
      protectedAssignmentsMovedCount: 0,
      flexibleAssignmentsMovedCount: 2,
      affectedTeachersCount: 3,
      affectedClassesCount: 2,
      softPenaltyBefore: 80,
      softPenaltyAfter: 60,
      softPenaltyDelta: -20,
      qualityBefore: 91.0,
      qualityAfter: 92.5,
      qualityDelta: 1.5,
      s1Delta: -20,
      s2Delta: 0,
      s4Delta: 0,
      softObjectiveImpacts: [],
      teacherWorkloadChanges: [],
      objectiveHierarchy: [],
    },
    attemptHistory: [],
    totalElapsedMs: 85,
  };

  const vmIntro = buildRepairAdminViewModel(introducedPreview, 'admin');
  assert.equal(vmIntro.canApprove, true);
  assert.equal(vmIntro.impact.stillValid, true);
  assert.equal(vmIntro.requestedChanges.length, 1);
  assert.equal(vmIntro.cascadeAdjustments.length, 1);
  assert.match(vmIntro.whyItHappened, /caused directly by the change you requested/i);
  assert.equal(vmIntro.impact.qualityDirection, 'improved');

  const preExistingOnlyPreview = {
    ...introducedPreview,
    trigger: 'REPAIR_CONFLICTS',
    conflicts: {
      ...introducedPreview.conflicts,
      preExistingCount: 2,
      introducedByEditCount: 0,
      introducedByEditConflicts: [],
      preExistingConflicts: introducedPreview.conflicts.introducedByEditConflicts,
    },
  };
  const vmPre = buildRepairAdminViewModel(preExistingOnlyPreview, 'admin');
  assert.match(vmPre.whyItHappened, /existed in the schedule before your latest edit/i);
});

test('buildPlainInsightsFindings computes truthful findings from actual analytics metrics', () => {
  const overview = {
    revision: 2,
    isStale: false,
    allHardConstraintsPassed: true,
    totalHardViolations: 0,
    totalSoftPenalty: 40,
    qualityIndex: 94.0,
    outcomeClassification: 'OPTIMAL',
    totalClasses: 10,
    totalTeachers: 15,
    activeTeachers: 14,
    reserveTeachers: 1,
    totalSubjects: 12,
    activeDaysCount: 6,
    weeklyConfiguredSlotsPerClass: 44,
    totalAvailableClassSlots: 440,
    totalScheduledSlots: 440,
    totalClassFreePeriods: 0,
    overallClassOccupancyPercent: 100,
    unscheduledAllocationCount: 0,
    totalUnscheduledPeriods: 0,
    averageTeacherWeeklyLoad: 25.0,
    minTeacherWeeklyLoad: 18,
    maxTeacherWeeklyLoad: 30,
    teacherLoadStdDev: 2.1,
    totalTeacherInternalIdleGaps: 12,
    totalTeacherEdgeFreePeriods: 40,
    maxTeacherConsecutiveRunObserved: 2,
    totalS1ConcentratedDays: 0,
    totalS2ConsecutiveTwoPeriodOccurrences: 0,
    totalS4ImbalancedTeacherDays: 2,
    objectiveBreakdown: [],
    observations: [],
  };

  const teachers = [
    {
      teacherCode: 'T01',
      teacherName: 'Priya Sharma',
      isFreeTeacher: false,
      classTeacherOf: 'V/A',
      allottedWeeklyPeriods: 26,
      scheduledWeeklyPeriods: 26,
      totalAvailableSlotsPerWeek: 44,
      weeklyUtilizationPercent: 59,
      averageDailyLoad: 4.3,
      minDailyLoad: 2,
      maxDailyLoad: 6,
      dailyLoadSpread: 4,
      s4Deviations: 2,
      s4Penalty: 80,
      dailyLoads: {},
      internalIdleGaps: 7,
      edgeFreePeriods: 5,
      totalFreePeriods: 12,
      maxConsecutivePeriodsObserved: 2,
      twoPeriodConsecutiveSessionCount: 1,
      distinctClassesCount: 4,
      assignedClasses: ['V/A'],
      subjectsTaught: ['MATH'],
      freePeriodsByDay: {},
      s1AttributedPenalty: 0,
      s2AttributedPenalty: 0,
      insights: [],
    },
  ];

  const findings = buildPlainInsightsFindings(overview, teachers, undefined);
  assert.ok(findings.some((f) => f.id === 'validity' && f.severity === 'good'));
  assert.ok(findings.some((f) => f.id === 'teacher-balance' && /Priya Sharma/i.test(f.whatItMeans)));
  assert.ok(findings.some((f) => f.id === 'idle-gaps' && f.suggestedAction?.section === 'substitutions'));
});
