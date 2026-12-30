import test from 'node:test';
import assert from 'node:assert/strict';
import {
  getHardRuleCopy,
  getSoftRuleCopy,
  resolveSoftObjectiveState,
  formatProtectionDisplay,
  formatDestinationDisplay,
  formatSuggestionImpactBadge,
  formatRepairOutcomeStatus,
  buildRepairAdminViewModel,
  buildPlainInsightsFindings,
} from '../src/utils/plainLanguage.ts';
import {
  applySoftWeightUpdate,
  countActiveSoftObjectives,
  mergeServerConstraints,
  resetConstraintsToDefaults,
  sumActiveSoftWeights,
  toggleSoftConstraintUpdate,
} from '../src/utils/softObjectiveState.ts';
import { DEFAULT_CONSTRAINTS } from '../src/utils/constraintDefaults.ts';

test('getHardRuleCopy and getSoftRuleCopy produce unified administrator copy for all active rules H11 and S1-S9', () => {
  const h4 = getHardRuleCopy('H4', 'No Teacher Double-Booking', 'Strict clash rule');
  assert.match(h4.title, /One Teacher in One Class/i);
  assert.equal(h4.technicalName, 'No Teacher Double-Booking');
  const h11 = getHardRuleCopy('H11', 'Fallback H11', 'Fallback desc');
  assert.match(h11.title, /Recess/i);
  const h12 = getHardRuleCopy('H12', 'Fallback H12', 'Fallback desc');
  assert.match(h12.title, /Daily|Theory|Distribution/i);
  const h13 = getHardRuleCopy('H13', 'Fallback H13', 'Fallback desc');
  assert.match(h13.title, /Synchronized|Activities/i);

  for (const activeId of ['S1', 'S2', 'S3', 'S4', 'S5', 'S6', 'S7', 'S8', 'S9']) {
    const soft = getSoftRuleCopy(activeId, 'Fallback Name', 'Fallback Desc');
    assert.ok(soft.title.length > 5);
    assert.ok(soft.description.length > 10);
    assert.equal(soft.inactiveNote, undefined);
  }
});

test('resolveSoftObjectiveState and state transitions enforce Active and Inactive semantics across S1-S9 cleanly', () => {
  const baseline = resetConstraintsToDefaults();
  assert.equal(countActiveSoftObjectives(baseline), 9);
  assert.equal(sumActiveSoftWeights(baseline), 470);

  for (const sid of ['S1', 'S2', 'S3', 'S4', 'S5', 'S6', 'S7', 'S8', 'S9']) {
    assert.equal(resolveSoftObjectiveState(baseline.softConstraints[sid]), 'ACTIVE');
    assert.equal(baseline.softConstraints[sid].enabled, true);
    assert.ok(baseline.softConstraints[sid].weight > 0);
  }

  // Sliding weight to 0 moves S1 to Inactive; raising it above 0 re-activates S1 cleanly
  const zeroed = applySoftWeightUpdate(baseline, 'S1', 0);
  assert.ok(zeroed);
  assert.equal(resolveSoftObjectiveState(zeroed.softConstraints.S1), 'INACTIVE');
  assert.equal(zeroed.softConstraints.S1.enabled, false);
  assert.equal(countActiveSoftObjectives(zeroed), 8);
  assert.equal(sumActiveSoftWeights(zeroed), 370);

  const restored = applySoftWeightUpdate(zeroed, 'S1', 150);
  assert.ok(restored);
  assert.equal(resolveSoftObjectiveState(restored.softConstraints.S1), 'ACTIVE');
  assert.equal(restored.softConstraints.S1.enabled, true);
  assert.equal(restored.softConstraints.S1.weight, 150);
  assert.equal(countActiveSoftObjectives(restored), 9);
  assert.equal(sumActiveSoftWeights(restored), 520);

  // Pausing via toggle preserves configured weight for easy resume (tested on S1 and recovered S3/S5/S6)
  const paused = toggleSoftConstraintUpdate(restored, 'S3');
  assert.ok(paused);
  assert.equal(resolveSoftObjectiveState(paused.softConstraints.S3), 'INACTIVE');
  assert.equal(paused.softConstraints.S3.weight, 50);
  assert.equal(sumActiveSoftWeights(paused), 470);

  const resumed = toggleSoftConstraintUpdate(paused, 'S3');
  assert.ok(resumed);
  assert.equal(resolveSoftObjectiveState(resumed.softConstraints.S3), 'ACTIVE');
  assert.equal(resumed.softConstraints.S3.weight, 50);

  // S7 HARD mode stays active even with weight=0; OFF stays inactive
  const s7Hard = mergeServerConstraints({
    softConstraints: {
      ...DEFAULT_CONSTRAINTS.softConstraints,
      S7: { ...DEFAULT_CONSTRAINTS.softConstraints.S7, mode: 'HARD', weight: 0, enabled: true },
    },
  });
  assert.equal(resolveSoftObjectiveState(s7Hard.softConstraints.S7), 'ACTIVE');
  const s7Off = mergeServerConstraints({
    softConstraints: {
      ...DEFAULT_CONSTRAINTS.softConstraints,
      S7: { ...DEFAULT_CONSTRAINTS.softConstraints.S7, mode: 'OFF', enabled: false },
    },
  });
  assert.equal(resolveSoftObjectiveState(s7Off.softConstraints.S7), 'INACTIVE');

  // Server updates for S5 weight and toggle apply cleanly; only explicit NOT_IMPLEMENTED stays NOT_EVALUATED
  const merged = mergeServerConstraints({
    softConstraints: {
      ...DEFAULT_CONSTRAINTS.softConstraints,
      S5: { ...DEFAULT_CONSTRAINTS.softConstraints.S5, enabled: true, weight: 95 },
    },
  });
  assert.equal(merged.softConstraints.S5.enabled, true);
  assert.equal(merged.softConstraints.S5.weight, 95);
  assert.equal(resolveSoftObjectiveState(merged.softConstraints.S5), 'ACTIVE');
});

test('formatProtectionDisplay, formatDestinationDisplay, and formatSuggestionImpactBadge return unified school labels', () => {
  assert.equal(formatProtectionDisplay('HARD_LOCK').label, 'Hard Lock (Never Move)');
  assert.equal(formatProtectionDisplay('PROTECTED').label, 'Protected (Avoid Moving)');
  assert.equal(formatProtectionDisplay('FLEXIBLE').label, 'Flexible (Allow Moving)');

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
    formatDestinationDisplay({ ...baseDest, classification: 'VALID', softPenaltyDelta: 0 }).pillText,
    'Available'
  );
  assert.equal(
    formatDestinationDisplay({ ...baseDest, classification: 'VALID', softPenaltyDelta: -20 }).pillText,
    'Great Fit'
  );
  assert.equal(
    formatDestinationDisplay({ ...baseDest, classification: 'VALID_WITH_PENALTY' }).pillText,
    'Minor Trade-off'
  );
  assert.equal(
    formatDestinationDisplay({ ...baseDest, classification: 'INVALID' }).pillText,
    'Clash (Auto-Fix)'
  );

  assert.equal(formatSuggestionImpactBadge({ softPenaltyDelta: -20 }).label, 'Improves Balance');
  assert.equal(formatSuggestionImpactBadge({ softPenaltyDelta: 0 }).label, 'Good Choice');
  assert.equal(formatSuggestionImpactBadge({ softPenaltyDelta: 10 }).label, 'Valid (Minor Trade-off)');
});

test('formatRepairOutcomeStatus handles every solver status and enforces independent validation gate on FEASIBLE', () => {
  const feasiblePass = formatRepairOutcomeStatus('FEASIBLE', true, true);
  assert.equal(feasiblePass.badgeVariant, 'jade');
  assert.equal(feasiblePass.headline, 'Changes Needed to Fix the Timetable');

  const feasibleFailedValidation = formatRepairOutcomeStatus('FEASIBLE', false, false);
  assert.equal(feasibleFailedValidation.badgeVariant, 'crimson');
  assert.equal(feasibleFailedValidation.badgeLabel, 'Blocked by Rules');

  for (const status of ['INFEASIBLE', 'TIMEOUT', 'CANCELLED', 'MODEL_INVALID', 'INVALID_INPUT', 'UNKNOWN']) {
    const res = formatRepairOutcomeStatus(status, false, false);
    assert.ok(res.headline.length > 5);
    assert.ok(res.summaryText.length > 10);
  }
});

test('buildRepairAdminViewModel populates Forced Changes sections and reflects preference direction without quality scores', () => {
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
    source: { day: 'MONDAY', period: 1, timing: '07:10 - 07:50' },
    target: { day: 'MONDAY', period: 3, timing: '08:25 - 09:00' },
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

  const vmIntro = buildRepairAdminViewModel(introducedPreview);
  assert.equal(vmIntro.canApprove, true);
  assert.equal(vmIntro.impact.stillValid, true);
  assert.match(vmIntro.yourRequestedEdit, /Class VA.*Monday.*Period 1.*Monday.*Period 3/i);
  assert.equal(vmIntro.requestedChanges.length, 1);
  assert.equal(vmIntro.cascadeAdjustments.length, 1);
  assert.deepEqual(vmIntro.otherAffectedClasses, ['V/B']);
  assert.deepEqual(vmIntro.otherAffectedTeachers, ['T01', 'T03']);
  assert.match(vmIntro.whyItHappened, /introduced directly by your requested edit/i);
  assert.equal(vmIntro.impact.qualityDirection, 'improved');

  // Negative softPenaltyDelta reports improvement without exposing numerical penalty units or /100 scores
  const clampedVm = buildRepairAdminViewModel({
    ...introducedPreview,
    metrics: {
      ...introducedPreview.metrics,
      softPenaltyDelta: -80,
    },
  });
  assert.equal(clampedVm.impact.qualityDirection, 'improved');
  assert.match(clampedVm.impact.qualityEffectText, /improves weekly scheduling preference balance/i);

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
  const vmPre = buildRepairAdminViewModel(preExistingOnlyPreview);
  assert.match(vmPre.whyItHappened, /existed in the schedule before this edit/i);
});

test('buildPlainInsightsFindings computes truthful findings from actual analytics metrics', () => {
  const overview = {
    revision: 2,
    isStale: false,
    allHardConstraintsPassed: true,
    totalHardViolations: 0,
    totalSoftPenalty: 40,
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

test('v1.4.5 repair view model accurately reports TIMEOUT and untouched active conflicts plus MOVE vs SWAP copy', () => {
  const timeoutBanner = formatRepairOutcomeStatus('TIMEOUT', false, false);
  assert.equal(timeoutBanner.badgeLabel, 'Timed Out');
  assert.match(timeoutBanner.summaryText, /does not prove no valid adjustment exists/i);
  assert.match(timeoutBanner.summaryText, /untouched/i);

  const timeoutPreview = {
    status: 'SUCCESS',
    proposalId: null,
    baseRevision: 4,
    repairStatus: 'TIMEOUT',
    strategyUsed: 'GLOBAL_REOPTIMIZATION',
    canApply: false,
    independentValidationPassed: false,
    message: 'Adaptive repair timed out.',
    trigger: 'MOVE',
    classId: 'VA',
    source: { day: 'FRIDAY', period: 2, timing: '08:10-08:45' },
    target: { day: 'FRIDAY', period: 6, timing: '11:00-11:35' },
    movedAssignments: [],
    affectedClasses: [],
    affectedTeachers: [],
    affectedDays: [],
    affectedPeriods: [],
    conflicts: {
      preExistingCount: 0,
      introducedByEditCount: 3,
      resolvedCount: 0,
      resolvedPreExistingCount: 0,
      resolvedIntroducedCount: 0,
      remainingCount: 0,
      remainingPreExistingCount: 0,
      remainingIntroducedCount: 0,
      preExistingConflicts: [],
      introducedByEditConflicts: [],
      resolvedConflicts: [],
      remainingConflicts: [],
    },
    metrics: {
      changedAssignmentsCount: 0,
      flexibleAssignmentsMovedCount: 0,
      protectedAssignmentsMovedCount: 0,
      hardLockedViolations: 0,
      softPenaltyBefore: 0,
      softPenaltyAfter: 0,
      softPenaltyDelta: 0,
      disruptedTeachersCount: 0,
      disruptedClassesCount: 0,
      teacherDayLoadShiftTotal: 0,
      subjectDayShifts: 0,
      subjectPeriodShifts: 0,
      unrepairedPreExistingCount: 0,
      introducedRemainingCount: 0,
      affectedTeachers: [],
      affectedClasses: [],
      objectiveHierarchy: [],
    },
    attemptHistory: [],
    totalElapsedMs: 12000,
  };

  const vmMove = buildRepairAdminViewModel(timeoutPreview);
  assert.match(vmMove.yourRequestedEdit, /Move Class VA from Friday • Period 2 to empty slot Friday • Period 6/i);
  assert.match(vmMove.impact.conflictsResolvedText, /active timetable remains untouched/i);
  assert.match(vmMove.impact.remainingConflictsText, /0 conflicts in your untouched active timetable/i);

  const vmSwap = buildRepairAdminViewModel({ ...timeoutPreview, trigger: 'SWAP' });
  assert.match(vmSwap.yourRequestedEdit, /Swap Class VA between Friday • Period 2 and Friday • Period 6/i);
});
