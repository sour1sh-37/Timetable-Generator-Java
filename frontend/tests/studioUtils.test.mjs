import test from 'node:test';
import assert from 'node:assert/strict';
import {
  getPeriodNumber,
  resolveClassIdFromList,
  resolveTeacherCodeFromList,
  parseViolationTargets,
  isCellHighlighted,
  computeDayBellTimeline,
  sortTeacherAnalytics,
  filterSubjectAnalytics,
  formatObjectiveStatusLabel,
  buildProtectionKey,
  getSlotProtectionLevel,
  formatRepairStrategyLabel,
} from '../src/utils/studioUtils.ts';

function makeCell(mainText, { isRecess = false, isFree = false, subText = '', fullText } = {}) {
  return {
    mainText,
    subText,
    fullText: fullText ?? mainText,
    isRecess,
    isFree,
    category: 'CORE_ACADEMIC',
  };
}

test('getPeriodNumber handles standard recess day and non-recess day (NO BREAK) identically for periods', () => {
  const headers = [
    'Day',
    'Period 1\n07:30-08:10',
    'Period 2\n08:10-08:50',
    'Period 3\n08:50-09:30',
    'Period 4\n09:30-10:10',
    'RECESS\n10:10-10:30',
    'Period 5\n10:30-11:10',
    'Period 6\n11:10-11:50',
  ];

  const mondayCells = [
    makeCell('MATH'),
    makeCell('ENG'),
    makeCell('SCI'),
    makeCell('HIST'),
    makeCell('RECESS', { isRecess: true, subText: 'BREAK', fullText: 'RECESS' }),
    makeCell('HINDI'),
    makeCell('MARATHI'),
  ];

  // Post-recess columns on Monday
  assert.equal(getPeriodNumber(mondayCells, 3, headers), 4);
  assert.equal(getPeriodNumber(mondayCells, 4, headers), null);
  assert.equal(getPeriodNumber(mondayCells, 5, headers), 5);
  assert.equal(getPeriodNumber(mondayCells, 6, headers), 6);

  // Saturday with recess disabled ("NO BREAK" inserted at recess column, 5 daily periods)
  const saturdayCells = [
    makeCell('MATH'),
    makeCell('ENG'),
    makeCell('SCI'),
    makeCell('HIST'),
    makeCell('---', { isRecess: false, isFree: true, subText: 'NO BREAK', fullText: 'NO BREAK' }),
    makeCell('COMPUTER'),
    makeCell('---', { isRecess: false, isFree: true, subText: '', fullText: '---' }),
  ];

  const dailyPeriods = { MONDAY: 6, SATURDAY: 5 };

  // Both with headers AND structural fallback (headers = undefined): cIdx 5 MUST be Period 5, NOT Period 6!
  assert.equal(getPeriodNumber(saturdayCells, 4, headers, dailyPeriods, 'Saturday'), null);
  assert.equal(getPeriodNumber(saturdayCells, 5, headers, dailyPeriods, 'Saturday'), 5);
  assert.equal(getPeriodNumber(saturdayCells, 5, undefined, dailyPeriods, 'Saturday'), 5);
  // Inactive Period 6 on half-day Saturday returns null
  assert.equal(getPeriodNumber(saturdayCells, 6, headers, dailyPeriods, 'Saturday'), null);
});

test('resolveClassIdFromList and resolveTeacherCodeFromList normalize display and canonical formats', () => {
  const classes = ['VA', 'VB', 'VIIIA'];
  assert.equal(resolveClassIdFromList('V/A', classes), 'VA');
  assert.equal(resolveClassIdFromList('5-A', classes), 'VA');
  assert.equal(resolveClassIdFromList('V-B', classes), 'VB');
  assert.equal(resolveClassIdFromList('8-A', classes), 'VIIIA');

  const teachers = [
    { code: 'AAK', name: 'Ashwini Kulkarni' },
    { code: 'T01', name: 'Teacher One' },
  ];
  assert.equal(resolveTeacherCodeFromList('Ashwini Kulkarni (AAK)', teachers), 'AAK');
  assert.equal(resolveTeacherCodeFromList('AAK', teachers), 'AAK');
  assert.equal(resolveTeacherCodeFromList('Teacher One', teachers), 'T01');
});

test('parseViolationTargets supports multi-class, range periods, and enriched metadata', () => {
  const classes = ['VA', 'VB'];
  const teachers = [{ code: 'AAK', fullName: 'Ashwini Kulkarni' }];

  const h4MultiClass = {
    constraintId: 'H4',
    constraintName: 'Teacher Clash',
    severity: 'HARD',
    day: 'Tuesday',
    period: '3',
    className: 'V/A, V/B',
    teacher: 'Ashwini Kulkarni (AAK)',
    subject: 'SCIENCE',
    resource: '',
    conflictingAssignments: 'V/A vs V/B',
    reason: 'Clash',
    penaltyScore: 0,
  };

  const nav = parseViolationTargets(h4MultiClass, classes, teachers);
  assert.deepEqual(nav.classIds, ['VA', 'VB']);
  assert.deepEqual(nav.teacherCodes, ['AAK']);
  assert.deepEqual(nav.slots, [{ day: 'Tuesday', periodIndex: 3 }]);

  const h2Range = {
    ...h4MultiClass,
    constraintId: 'H2',
    day: 'Monday',
    period: 'P2-P4',
  };
  const navRange = parseViolationTargets(h2Range, classes, teachers);
  assert.deepEqual(navRange.slots, [
    { day: 'Monday', periodIndex: 2 },
    { day: 'Monday', periodIndex: 3 },
    { day: 'Monday', periodIndex: 4 },
  ]);
});

test('isCellHighlighted matches exact day + periodIndex instead of entire day row', () => {
  const targets = [{ day: 'Tuesday', periodIndex: 3 }];
  assert.equal(isCellHighlighted(targets, 'Tuesday', 3), true);
  assert.equal(isCellHighlighted(targets, 'Tuesday', 4), false);
  assert.equal(isCellHighlighted(targets, 'Tuesday', null), false);
  assert.equal(isCellHighlighted(targets, 'Monday', 3), false);
});

test('computeDayBellTimeline produces authoritative weekday recess and Saturday non-recess timings matching SchoolConfig', () => {
  const bell = {
    days: ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY'],
    periodsPerDay: 8,
    weeklyRequiredPeriodsPerClass: 45,
    recessAfterPeriod: 4,
    dailyPeriods: { MONDAY: 8, SATURDAY: 5 },
    recessOverrides: { MONDAY: 4, SATURDAY: 4 },
    dailyRecessEnabled: { MONDAY: true, SATURDAY: false },
    dailyRecessAfterPeriod: { MONDAY: 4, SATURDAY: 4 },
    dailyRecessDurations: { MONDAY: 20, SATURDAY: 20 },
    saturdayEnabled: true,
    schoolStartTime: '07:30',
    saturdayStartTime: '08:00',
    defaultPeriodDuration: 35,
    passingTime: 0,
    recessDuration: 20,
    shortBreakEnabled: false,
    shortBreakAfterPeriod: 2,
    shortBreakDuration: 10,
    periodDurationOverrides: {},
    periodTimeOverrides: {},
  };

  const mon = computeDayBellTimeline(bell, 'MONDAY');
  assert.equal(mon[0].timeRange, '07:30 - 08:10');
  assert.equal(mon[3].timeRange, '09:20 - 09:55');
  assert.equal(mon[4].type, 'recess');
  assert.equal(mon[4].timeRange, '09:55 - 10:15');
  assert.equal(mon[5].label, 'Period 5');
  assert.equal(mon[5].timeRange, '10:15 - 10:50');

  const sat = computeDayBellTimeline(bell, 'SATURDAY');
  assert.equal(sat.length, 5);
  assert.equal(sat.some((s) => s.type === 'recess'), false);
  assert.equal(sat[0].timeRange, '08:00 - 08:40');
  assert.equal(sat[3].timeRange, '09:50 - 10:25');
  assert.equal(sat[4].label, 'Period 5');
  assert.equal(sat[4].timeRange, '10:25 - 11:00');
});

test('sortTeacherAnalytics, filterSubjectAnalytics, and formatObjectiveStatusLabel work accurately', () => {
  const teachers = [
    { teacherCode: 'TB', teacherName: 'Beta', scheduledWeeklyPeriods: 18, internalIdleGaps: 4, s4Penalty: 40, subjectsTaught: ['MATHS'] },
    { teacherCode: 'TA', teacherName: 'Alpha', scheduledWeeklyPeriods: 26, internalIdleGaps: 1, s4Penalty: 80, subjectsTaught: ['ENGLISH'] },
    { teacherCode: 'TC', teacherName: 'Reserve', scheduledWeeklyPeriods: 0, internalIdleGaps: 0, s4Penalty: 0, subjectsTaught: [] },
  ];

  assert.deepEqual(sortTeacherAnalytics(teachers, 'load').map((t) => t.teacherCode), ['TA', 'TB', 'TC']);
  assert.deepEqual(sortTeacherAnalytics(teachers, 'gaps').map((t) => t.teacherCode), ['TB', 'TA', 'TC']);
  assert.deepEqual(sortTeacherAnalytics(teachers, 'penalty').map((t) => t.teacherCode), ['TA', 'TB', 'TC']);
  assert.deepEqual(sortTeacherAnalytics(teachers, 'code', 'eng').map((t) => t.teacherCode), ['TA']);

  const subjects = [
    { subjectName: 'MATHS', category: 'CORE_ACADEMIC', totalScheduledPeriods: 120 },
    { subjectName: 'P.E', category: 'ACTIVITY', totalScheduledPeriods: 48 },
    { subjectName: 'COMPUTER', category: 'LAB', totalScheduledPeriods: 52 },
  ];
  assert.deepEqual(filterSubjectAnalytics(subjects, 'ACTIVITY').map((s) => s.subjectName), ['P.E']);
  assert.deepEqual(filterSubjectAnalytics(subjects, 'ALL', 'com').map((s) => s.subjectName), ['COMPUTER']);

  assert.equal(formatObjectiveStatusLabel('NOT_IMPLEMENTED', 'NOT_EVALUATED').label, 'NOT EVALUATED');
  assert.equal(formatObjectiveStatusLabel('DISABLED', 'DISABLED').label, 'DISABLED');
  assert.equal(formatObjectiveStatusLabel('IMPLEMENTED_AND_EVALUATED', 'OPTIMIZED').label, 'IMPLEMENTED');
});

test('buildProtectionKey, getSlotProtectionLevel, and formatRepairStrategyLabel normalize Phase 3 protection and strategy state', () => {
  assert.equal(buildProtectionKey('5-A', 'monday', 2), '5-A|MONDAY|P2');
  const map = {
    'VA|MONDAY|P1': 'HARD_LOCK',
    'VA|TUESDAY|P3': 'PROTECTED',
  };
  assert.equal(getSlotProtectionLevel(map, 'va', 'Monday', 1), 'HARD_LOCK');
  assert.equal(getSlotProtectionLevel(map, 'VA', 'tuesday', 3), 'PROTECTED');
  assert.equal(getSlotProtectionLevel(map, 'VA', 'Wednesday', 2), 'FLEXIBLE');
  assert.equal(getSlotProtectionLevel(map, 'VA', 'Monday', null), 'FLEXIBLE');

  assert.match(formatRepairStrategyLabel('LOCAL_REPAIR'), /Strategy A/i);
  assert.match(formatRepairStrategyLabel('DIRECT_CONFLICT_CLASSES'), /Strategy A\+/i);
  assert.match(formatRepairStrategyLabel('PROGRESSIVE_EXPANSION_RING_1'), /Strategy B/i);
  assert.match(formatRepairStrategyLabel('GLOBAL_REOPTIMIZATION'), /Strategy C/i);
});
