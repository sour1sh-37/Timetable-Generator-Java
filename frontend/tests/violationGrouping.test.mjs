import test from 'node:test';
import assert from 'node:assert/strict';
import {
  EMPTY_VIOLATION_FILTERS,
  UNASSIGNED_GROUP,
  groupAndFilterViolations,
} from '../src/utils/violationGrouping.ts';

function makeViolation(overrides) {
  return {
    constraintId: 'S1',
    constraintName: 'Subject Daily Concentration',
    severity: 'SOFT',
    day: 'Monday',
    period: 'P2, P5',
    className: 'V/A',
    teacher: 'Mrs. A (AAA)',
    subject: 'MATHS',
    resource: '',
    conflictingAssignments: '',
    reason: 'Too many lectures on same day.',
    penaltyScore: 100,
    affectedClassIds: ['5-A'],
    affectedClassLabels: ['V/A'],
    affectedSubjects: ['MATHS'],
    affectedDays: ['Monday'],
    affectedPeriods: [2, 5],
    primaryClassGroup: 'V/A',
    primarySubjectGroup: 'MATHS',
    ...overrides,
  };
}

test('groups violations strictly as Class -> Subject -> Rule -> Day/Period with exact count conservation', () => {
  const violations = [
    makeViolation({ constraintId: 'S1', day: 'Wednesday', affectedDays: ['Wednesday'], affectedPeriods: [4] }),
    makeViolation({ constraintId: 'S1', day: 'Monday', affectedDays: ['Monday'], affectedPeriods: [2] }),
    makeViolation({ constraintId: 'S2', constraintName: 'Consecutive Days', day: 'Friday & Saturday', affectedDays: ['Friday', 'Saturday'], affectedPeriods: [3, 2] }),
    makeViolation({ primaryClassGroup: 'V/A', primarySubjectGroup: 'ENGLISH', subject: 'ENGLISH', affectedSubjects: ['ENGLISH'], day: 'Tuesday', affectedDays: ['Tuesday'], affectedPeriods: [2] }),
    makeViolation({ primaryClassGroup: 'VI/B', className: 'VI/B', affectedClassIds: ['6-B'], affectedClassLabels: ['VI/B'], primarySubjectGroup: 'SCIENCE', subject: 'SCIENCE', affectedSubjects: ['SCIENCE'], constraintId: 'H6', constraintName: 'P.E. in Period 1', severity: 'HARD', affectedPeriods: [1], penaltyScore: 0 }),
    makeViolation({ primaryClassGroup: UNASSIGNED_GROUP, primarySubjectGroup: UNASSIGNED_GROUP, className: 'V/A, V/B', affectedClassLabels: ['V/A', 'V/B'], affectedSubjects: ['MATHS', 'P.E'], constraintId: 'H4', constraintName: 'Teacher Clash', severity: 'HARD', affectedPeriods: [3], penaltyScore: 0 }),
  ];

  const res = groupAndFilterViolations(violations, EMPTY_VIOLATION_FILTERS);
  assert.equal(res.totalCount, 6);
  assert.equal(res.hardCount, 2);
  assert.equal(res.softCount, 4);

  // Sum of every leaf entry across entire tree must equal exact validator total (zero drop / zero duplication)
  let leafSum = 0;
  for (const c of res.classes) {
    let clsSum = 0;
    for (const s of c.subjects) {
      let subjSum = 0;
      for (const r of s.rules) {
        subjSum += r.entries.length;
        assert.equal(r.totalCount, r.entries.length);
      }
      assert.equal(s.totalCount, subjSum);
      clsSum += subjSum;
    }
    assert.equal(c.totalCount, clsSum);
    leafSum += clsSum;
  }
  assert.equal(leafSum, violations.length);

  // Hard classes appear first, unassigned last among same hard status
  assert.equal(res.classes[0].classGroup, 'VI/B');
  assert.equal(res.classes[1].classGroup, UNASSIGNED_GROUP);
  assert.equal(res.classes[2].classGroup, 'V/A');

  // Within V/A -> MATHS -> S1, Monday sorts before Wednesday
  const va = res.classes.find((c) => c.classGroup === 'V/A');
  const maths = va.subjects.find((s) => s.subjectGroup === 'MATHS');
  const s1 = maths.rules.find((r) => r.ruleId === 'S1');
  assert.deepEqual(s1.entries.map((e) => e.item.day), ['Monday', 'Wednesday']);
});

test('supports class, subject, rule, day, severity, and search filters accurately', () => {
  const violations = [
    makeViolation({ primaryClassGroup: 'V/A', primarySubjectGroup: 'MATHS', constraintId: 'S1', affectedDays: ['Monday'], teacher: 'Rao (RAO)' }),
    makeViolation({ primaryClassGroup: 'V/A', primarySubjectGroup: 'ENGLISH', constraintId: 'S2', affectedDays: ['Tuesday'], teacher: 'Nair (NAI)' }),
    makeViolation({ primaryClassGroup: 'VI/B', primarySubjectGroup: 'MATHS', constraintId: 'H4', severity: 'HARD', affectedDays: ['Monday'], teacher: 'Rao (RAO)' }),
  ];

  assert.equal(groupAndFilterViolations(violations, { ...EMPTY_VIOLATION_FILTERS, classGroup: 'V/A' }).filteredCount, 2);
  assert.equal(groupAndFilterViolations(violations, { ...EMPTY_VIOLATION_FILTERS, subjectGroup: 'MATHS' }).filteredCount, 2);
  assert.equal(groupAndFilterViolations(violations, { ...EMPTY_VIOLATION_FILTERS, ruleId: 'S2' }).filteredCount, 1);
  assert.equal(groupAndFilterViolations(violations, { ...EMPTY_VIOLATION_FILTERS, day: 'Monday' }).filteredCount, 2);
  assert.equal(groupAndFilterViolations(violations, { ...EMPTY_VIOLATION_FILTERS, severity: 'HARD' }).filteredCount, 1);
  assert.equal(groupAndFilterViolations(violations, { ...EMPTY_VIOLATION_FILTERS, search: 'nair' }).filteredCount, 1);
});

test('handles unassigned items and large violation lists without dropping records', () => {
  const large = [];
  for (let i = 0; i < 240; i++) {
    large.push(
      makeViolation({
        primaryClassGroup: i % 10 === 0 ? '' : `VII/${String.fromCharCode(65 + (i % 4))}`,
        affectedClassIds: [],
        affectedClassLabels: [],
        primarySubjectGroup: i % 7 === 0 ? '' : `SUBJ_${i % 5}`,
        constraintId: i % 2 === 0 ? 'S1' : 'S4',
        affectedDays: [['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday'][i % 5]],
        affectedPeriods: [(i % 8) + 1],
      })
    );
  }
  const res = groupAndFilterViolations(large, EMPTY_VIOLATION_FILTERS);
  assert.equal(res.totalCount, 240);
  const sum = res.classes.reduce((acc, c) => acc + c.totalCount, 0);
  assert.equal(sum, 240);
  assert.ok(res.classes.some((c) => c.classGroup === UNASSIGNED_GROUP));
});
