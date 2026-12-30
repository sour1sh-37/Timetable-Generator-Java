import test from 'node:test';
import assert from 'node:assert/strict';
import {
  WEEKDAYS,
  applySyncDisabled,
  applySyncEnabled,
  describeSyncImpact,
  getSyncFlags,
  updateDailyPeriodsWithSync,
  updateRecessDurationWithSync,
  updateRecessEnabledWithSync,
  updateRecessPositionWithSync,
  validateBellScheduleSync,
} from '../src/utils/scheduleSync.ts';

function makeBell(overrides = {}) {
  return {
    days: ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY'],
    periodsPerDay: 8,
    weeklyRequiredPeriodsPerClass: 44,
    recessAfterPeriod: 4,
    recessDuration: 20,
    dailyPeriods: {
      MONDAY: 8,
      TUESDAY: 8,
      WEDNESDAY: 8,
      THURSDAY: 8,
      FRIDAY: 8,
      SATURDAY: 4,
    },
    recessOverrides: {
      MONDAY: 4,
      TUESDAY: 4,
      WEDNESDAY: 4,
      THURSDAY: 4,
      FRIDAY: 4,
      SATURDAY: 2,
    },
    dailyRecessEnabled: {
      MONDAY: true,
      TUESDAY: true,
      WEDNESDAY: true,
      THURSDAY: true,
      FRIDAY: true,
      SATURDAY: false,
    },
    dailyRecessAfterPeriod: {
      MONDAY: 4,
      TUESDAY: 4,
      WEDNESDAY: 4,
      THURSDAY: 4,
      FRIDAY: 4,
      SATURDAY: 2,
    },
    dailyRecessDurations: {
      MONDAY: 20,
      TUESDAY: 20,
      WEDNESDAY: 20,
      THURSDAY: 20,
      FRIDAY: 20,
      SATURDAY: 20,
    },
    saturdayEnabled: true,
    syncWeekdayLectures: true,
    syncWeekdayRecess: true,
    syncSaturdayLectures: false,
    syncSaturdayRecess: false,
    saturdayLecturesSourceDay: null,
    saturdayRecessSourceDay: null,
    ...overrides,
  };
}

test('weekday lecture sync ON propagates Monday and Wednesday edits to all five weekdays without touching Saturday', () => {
  const b1 = updateDailyPeriodsWithSync(makeBell(), 'MONDAY', 7);
  for (const wd of WEEKDAYS) assert.equal(b1.dailyPeriods[wd], 7);
  assert.equal(b1.dailyPeriods.SATURDAY, 4);

  const b2 = updateDailyPeriodsWithSync(b1, 'WEDNESDAY', 6);
  for (const wd of WEEKDAYS) assert.equal(b2.dailyPeriods[wd], 6);
  assert.equal(b2.dailyPeriods.SATURDAY, 4);
});

test('weekday lecture sync OFF edits only the targeted weekday', () => {
  const bell = applySyncDisabled(makeBell(), 'weekdayLectures');
  const updated = updateDailyPeriodsWithSync(bell, 'TUESDAY', 5);
  assert.equal(updated.dailyPeriods.TUESDAY, 5);
  assert.equal(updated.dailyPeriods.MONDAY, 8);
  assert.equal(updated.dailyPeriods.WEDNESDAY, 8);
  assert.equal(validateBellScheduleSync(updated), null);
});

test('weekday recess sync ON updates enabled, placement, and duration across all five weekdays', () => {
  const b1 = updateRecessPositionWithSync(makeBell(), 'WEDNESDAY', 3);
  for (const wd of WEEKDAYS) assert.equal(b1.dailyRecessAfterPeriod[wd], 3);
  assert.equal(b1.dailyRecessAfterPeriod.SATURDAY, 2);

  const b2 = updateRecessDurationWithSync(b1, 'FRIDAY', 25);
  for (const wd of WEEKDAYS) assert.equal(b2.dailyRecessDurations[wd], 25);
  assert.equal(b2.dailyRecessDurations.SATURDAY, 20);

  const b3 = updateRecessEnabledWithSync(b2, 'MONDAY', false);
  for (const wd of WEEKDAYS) assert.equal(b3.dailyRecessEnabled[wd], false);
});

test('weekday recess sync OFF allows independent enabled, placement, and duration per weekday', () => {
  let bell = applySyncDisabled(makeBell(), 'weekdayRecess');
  bell = updateRecessEnabledWithSync(bell, 'TUESDAY', false);
  bell = updateRecessPositionWithSync(bell, 'WEDNESDAY', 2);
  bell = updateRecessDurationWithSync(bell, 'THURSDAY', 30);

  assert.equal(bell.dailyRecessEnabled.MONDAY, true);
  assert.equal(bell.dailyRecessEnabled.TUESDAY, false);
  assert.equal(bell.dailyRecessAfterPeriod.WEDNESDAY, 2);
  assert.equal(bell.dailyRecessAfterPeriod.MONDAY, 4);
  assert.equal(bell.dailyRecessDurations.THURSDAY, 30);
  assert.equal(bell.dailyRecessDurations.MONDAY, 20);
  assert.equal(validateBellScheduleSync(bell), null);
});

test('all four Saturday synchronization combinations behave independently and preserve values on disable', () => {
  let bell = makeBell();
  // Combo 1: both OFF (default)
  assert.equal(bell.syncSaturdayLectures, false);
  assert.equal(bell.syncSaturdayRecess, false);

  // Combo 2: Saturday lectures ON, recess OFF
  bell = applySyncEnabled(bell, 'saturdayLectures', 'MONDAY');
  assert.equal(bell.dailyPeriods.SATURDAY, 8);
  assert.equal(bell.dailyRecessEnabled.SATURDAY, false);
  bell = updateDailyPeriodsWithSync(bell, 'WEDNESDAY', 7);
  assert.equal(bell.dailyPeriods.SATURDAY, 7);

  // Combo 3: Saturday lectures OFF, recess ON
  bell = applySyncDisabled(bell, 'saturdayLectures');
  assert.equal(bell.dailyPeriods.SATURDAY, 7, 'disabling sync must preserve current value');
  bell = applySyncEnabled(bell, 'saturdayRecess', 'MONDAY');
  assert.equal(bell.dailyRecessEnabled.SATURDAY, true);
  assert.equal(bell.dailyRecessAfterPeriod.SATURDAY, 4);

  // Combo 4: both ON
  bell = applySyncEnabled(bell, 'saturdayLectures', 'MONDAY');
  bell = updateRecessPositionWithSync(bell, 'FRIDAY', 3);
  assert.equal(bell.dailyRecessAfterPeriod.SATURDAY, 3);
  assert.equal(validateBellScheduleSync(bell), null);

  // Disable both preserves synced values
  bell = applySyncDisabled(applySyncDisabled(bell, 'saturdayLectures'), 'saturdayRecess');
  assert.equal(bell.dailyPeriods.SATURDAY, 7);
  assert.equal(bell.dailyRecessEnabled.SATURDAY, true);
  assert.equal(bell.dailyRecessAfterPeriod.SATURDAY, 3);
});

test('original Saturday regression: 8 periods + recess P4 -> disable recess -> reduce to 3 -> valid', () => {
  let bell = makeBell({
    dailyPeriods: { MONDAY: 8, TUESDAY: 8, WEDNESDAY: 8, THURSDAY: 8, FRIDAY: 8, SATURDAY: 8 },
    dailyRecessEnabled: { MONDAY: true, TUESDAY: true, WEDNESDAY: true, THURSDAY: true, FRIDAY: true, SATURDAY: true },
    dailyRecessAfterPeriod: { MONDAY: 4, TUESDAY: 4, WEDNESDAY: 4, THURSDAY: 4, FRIDAY: 4, SATURDAY: 4 },
  });
  bell = updateRecessEnabledWithSync(bell, 'SATURDAY', false);
  bell = updateDailyPeriodsWithSync(bell, 'SATURDAY', 3);

  assert.equal(bell.dailyPeriods.SATURDAY, 3);
  assert.equal(bell.dailyRecessEnabled.SATURDAY, false);
  assert.equal(bell.dailyRecessAfterPeriod.MONDAY, 4);
  assert.equal(validateBellScheduleSync(bell), null);
});

test('describeSyncImpact highlights differing days and getSyncFlags safely migrates legacy configs', () => {
  const legacy = {
    days: ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY'],
    periodsPerDay: 8,
    weeklyRequiredPeriodsPerClass: 42,
    recessAfterPeriod: 4,
    dailyPeriods: { MONDAY: 8, TUESDAY: 6, WEDNESDAY: 8, THURSDAY: 8, FRIDAY: 8, SATURDAY: 4 },
    recessOverrides: { MONDAY: 4, TUESDAY: 3, WEDNESDAY: 4, THURSDAY: 4, FRIDAY: 4, SATURDAY: 2 },
    dailyRecessEnabled: { MONDAY: true, TUESDAY: true, WEDNESDAY: true, THURSDAY: true, FRIDAY: true, SATURDAY: false },
    dailyRecessAfterPeriod: { MONDAY: 4, TUESDAY: 3, WEDNESDAY: 4, THURSDAY: 4, FRIDAY: 4, SATURDAY: 2 },
    saturdayEnabled: true,
  };
  const flags = getSyncFlags(legacy);
  assert.equal(flags.syncWeekdayLectures, false);
  assert.equal(flags.syncWeekdayRecess, false);
  assert.equal(flags.syncSaturdayLectures, false);
  assert.equal(flags.syncSaturdayRecess, false);

  const impact = describeSyncImpact(legacy, 'weekdayLectures', 'MONDAY');
  assert.equal(impact.anyChange, true);
  assert.equal(impact.targets.find((t) => t.day === 'TUESDAY')?.willChange, true);
  assert.equal(impact.targets.find((t) => t.day === 'MONDAY')?.willChange, false);
});

test('Saturday sync ON with weekday sync OFF requires explicit reference day', () => {
  const bell = makeBell({
    syncWeekdayLectures: false,
    syncSaturdayLectures: true,
    saturdayLecturesSourceDay: null,
    dailyPeriods: { MONDAY: 8, TUESDAY: 6, WEDNESDAY: 8, THURSDAY: 8, FRIDAY: 8, SATURDAY: 6 },
  });
  const err = validateBellScheduleSync(bell);
  assert.ok(err && err.includes('reference day'), `Expected explicit reference day error, got: ${err}`);
});
