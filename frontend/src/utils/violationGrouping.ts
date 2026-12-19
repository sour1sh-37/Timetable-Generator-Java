import type { ViolationDetailItem } from '../api/types';

export const UNASSIGNED_GROUP = 'General / Unassigned';

const DAY_ORDER = [
  'MONDAY',
  'TUESDAY',
  'WEDNESDAY',
  'THURSDAY',
  'FRIDAY',
  'SATURDAY',
  'SUNDAY',
];

export interface ViolationFilters {
  search: string;
  classGroup: string;
  subjectGroup: string;
  ruleId: string;
  day: string;
  severity: 'ALL' | 'HARD' | 'SOFT';
}

export const EMPTY_VIOLATION_FILTERS: ViolationFilters = {
  search: '',
  classGroup: '',
  subjectGroup: '',
  ruleId: '',
  day: '',
  severity: 'ALL',
};

export interface IndexedViolation {
  index: number;
  item: ViolationDetailItem;
  classGroup: string;
  subjectGroup: string;
  days: string[];
  firstPeriod: number;
}

export interface ViolationRuleGroup {
  ruleId: string;
  ruleName: string;
  severity: 'HARD' | 'SOFT';
  totalCount: number;
  hardCount: number;
  softCount: number;
  entries: IndexedViolation[];
}

export interface ViolationSubjectGroup {
  subjectGroup: string;
  totalCount: number;
  hardCount: number;
  softCount: number;
  rules: ViolationRuleGroup[];
}

export interface ViolationClassGroup {
  classGroup: string;
  totalCount: number;
  hardCount: number;
  softCount: number;
  subjects: ViolationSubjectGroup[];
}

export interface ViolationFilterOptions {
  classes: string[];
  subjects: string[];
  rules: string[];
  days: string[];
}

export interface GroupedViolationsResult {
  classes: ViolationClassGroup[];
  totalCount: number;
  hardCount: number;
  softCount: number;
  filteredCount: number;
  filteredHardCount: number;
  filteredSoftCount: number;
  options: ViolationFilterOptions;
}

function resolveClassGroup(v: ViolationDetailItem): string {
  if (v.primaryClassGroup && v.primaryClassGroup.trim().length > 0) {
    return v.primaryClassGroup.trim();
  }
  if (Array.isArray(v.affectedClassLabels) && v.affectedClassLabels.length === 1 && v.affectedClassLabels[0].trim()) {
    return v.affectedClassLabels[0].trim();
  }
  if (Array.isArray(v.affectedClassIds) && v.affectedClassIds.length === 1 && v.affectedClassIds[0].trim()) {
    return v.affectedClassIds[0].trim();
  }
  return UNASSIGNED_GROUP;
}

function resolveSubjectGroup(v: ViolationDetailItem): string {
  if (v.primarySubjectGroup && v.primarySubjectGroup.trim().length > 0) {
    return v.primarySubjectGroup.trim();
  }
  if (Array.isArray(v.affectedSubjects) && v.affectedSubjects.length === 1 && v.affectedSubjects[0].trim()) {
    return v.affectedSubjects[0].trim();
  }
  return UNASSIGNED_GROUP;
}

function resolveStructuredDays(v: ViolationDetailItem): string[] {
  if (Array.isArray(v.affectedDays) && v.affectedDays.length > 0) {
    return v.affectedDays.filter((d) => typeof d === 'string' && d.trim().length > 0);
  }
  if (Array.isArray(v.affectedSlots) && v.affectedSlots.length > 0) {
    const uniq: string[] = [];
    for (const s of v.affectedSlots) {
      if (s.day && !uniq.includes(s.day)) uniq.push(s.day);
    }
    if (uniq.length > 0) return uniq;
  }
  if (v.day && v.day.trim().length > 0) {
    return [v.day.trim()];
  }
  return [UNASSIGNED_GROUP];
}

function resolveFirstPeriod(v: ViolationDetailItem): number {
  if (Array.isArray(v.affectedPeriods) && v.affectedPeriods.length > 0) {
    return Math.min(...v.affectedPeriods);
  }
  if (Array.isArray(v.affectedSlots) && v.affectedSlots.length > 0) {
    return Math.min(...v.affectedSlots.map((s) => s.period));
  }
  return Number.MAX_SAFE_INTEGER;
}

function compareWithUnassignedLast(a: string, b: string): number {
  if (a === b) return 0;
  if (a === UNASSIGNED_GROUP) return 1;
  if (b === UNASSIGNED_GROUP) return -1;
  return a.localeCompare(b, undefined, { numeric: true, sensitivity: 'base' });
}

function getDayRank(dayLabel: string): number {
  const idx = DAY_ORDER.indexOf(dayLabel.trim().toUpperCase());
  return idx >= 0 ? idx : DAY_ORDER.length + 1;
}

function compareRuleId(a: string, b: string): number {
  const aHard = a.toUpperCase().startsWith('H');
  const bHard = b.toUpperCase().startsWith('H');
  if (aHard !== bHard) return aHard ? -1 : 1;
  return a.localeCompare(b, undefined, { numeric: true, sensitivity: 'base' });
}

export function groupAndFilterViolations(
  violations: ViolationDetailItem[],
  filters: ViolationFilters = EMPTY_VIOLATION_FILTERS
): GroupedViolationsResult {
  const safeList = Array.isArray(violations) ? violations : [];
  const indexed: IndexedViolation[] = safeList.map((item, index) => ({
    index,
    item,
    classGroup: resolveClassGroup(item),
    subjectGroup: resolveSubjectGroup(item),
    days: resolveStructuredDays(item),
    firstPeriod: resolveFirstPeriod(item),
  }));

  const classSet = new Set<string>();
  const subjectSet = new Set<string>();
  const ruleSet = new Set<string>();
  const daySet = new Set<string>();

  let hardCount = 0;
  let softCount = 0;
  for (const entry of indexed) {
    if ((entry.item.severity || '').toUpperCase() === 'HARD') hardCount++;
    else softCount++;
    classSet.add(entry.classGroup);
    subjectSet.add(entry.subjectGroup);
    if (entry.item.constraintId) ruleSet.add(entry.item.constraintId);
    for (const d of entry.days) daySet.add(d);
  }

  const q = filters.search.trim().toLowerCase();
  const filtered = indexed.filter((entry) => {
    const v = entry.item;
    if (filters.severity !== 'ALL' && (v.severity || '').toUpperCase() !== filters.severity) {
      return false;
    }
    if (filters.classGroup && entry.classGroup !== filters.classGroup) {
      return false;
    }
    if (filters.subjectGroup && entry.subjectGroup !== filters.subjectGroup) {
      return false;
    }
    if (filters.ruleId && v.constraintId !== filters.ruleId) {
      return false;
    }
    if (filters.day && !entry.days.some((d) => d.toLowerCase() === filters.day.toLowerCase())) {
      return false;
    }
    if (q.length > 0) {
      const hay = [
        entry.classGroup,
        entry.subjectGroup,
        v.constraintId,
        v.constraintName,
        v.className,
        v.teacher,
        v.subject,
        v.day,
        v.period,
        v.conflictingAssignments,
        v.reason,
        ...(v.affectedClassLabels || []),
        ...(v.affectedSubjects || []),
        ...(v.affectedTeacherCodes || []),
      ]
        .filter(Boolean)
        .join(' ')
        .toLowerCase();
      if (!hay.includes(q)) return false;
    }
    return true;
  });

  // Build strict partition tree: Class -> Subject -> Rule -> (Day -> Period sorted entries)
  const classMap = new Map<
    string,
    Map<string, Map<string, { ruleName: string; severity: 'HARD' | 'SOFT'; entries: IndexedViolation[] }>>
  >();

  let filteredHardCount = 0;
  let filteredSoftCount = 0;

  for (const entry of filtered) {
    const isHard = (entry.item.severity || '').toUpperCase() === 'HARD';
    if (isHard) filteredHardCount++;
    else filteredSoftCount++;

    let subjMap = classMap.get(entry.classGroup);
    if (!subjMap) {
      subjMap = new Map();
      classMap.set(entry.classGroup, subjMap);
    }

    let ruleMap = subjMap.get(entry.subjectGroup);
    if (!ruleMap) {
      ruleMap = new Map();
      subjMap.set(entry.subjectGroup, ruleMap);
    }

    const rId = entry.item.constraintId || 'OTHER';
    let ruleBucket = ruleMap.get(rId);
    if (!ruleBucket) {
      ruleBucket = {
        ruleName: entry.item.constraintName || rId,
        severity: isHard ? 'HARD' : 'SOFT',
        entries: [],
      };
      ruleMap.set(rId, ruleBucket);
    }
    ruleBucket.entries.push(entry);
  }

  const classes: ViolationClassGroup[] = [];
  for (const [classGroup, subjMap] of classMap.entries()) {
    const subjects: ViolationSubjectGroup[] = [];
    let cHard = 0;
    let cSoft = 0;
    let cTotal = 0;

    for (const [subjectGroup, ruleMap] of subjMap.entries()) {
      const rules: ViolationRuleGroup[] = [];
      let sHard = 0;
      let sSoft = 0;
      let sTotal = 0;

      for (const [ruleId, bucket] of ruleMap.entries()) {
        bucket.entries.sort((a, b) => {
          const dayDiff = getDayRank(a.days[0] ?? '') - getDayRank(b.days[0] ?? '');
          if (dayDiff !== 0) return dayDiff;
          const labelDiff = (a.days[0] ?? '').localeCompare(b.days[0] ?? '');
          if (labelDiff !== 0) return labelDiff;
          if (a.firstPeriod !== b.firstPeriod) return a.firstPeriod - b.firstPeriod;
          return a.index - b.index;
        });

        const rHard = bucket.entries.filter((e) => (e.item.severity || '').toUpperCase() === 'HARD').length;
        const rSoft = bucket.entries.length - rHard;
        rules.push({
          ruleId,
          ruleName: bucket.ruleName,
          severity: rHard > 0 ? 'HARD' : 'SOFT',
          totalCount: bucket.entries.length,
          hardCount: rHard,
          softCount: rSoft,
          entries: bucket.entries,
        });
        sHard += rHard;
        sSoft += rSoft;
        sTotal += bucket.entries.length;
      }

      rules.sort((a, b) => compareRuleId(a.ruleId, b.ruleId));
      subjects.push({
        subjectGroup,
        totalCount: sTotal,
        hardCount: sHard,
        softCount: sSoft,
        rules,
      });
      cHard += sHard;
      cSoft += sSoft;
      cTotal += sTotal;
    }

    subjects.sort((a, b) => compareWithUnassignedLast(a.subjectGroup, b.subjectGroup));
    classes.push({
      classGroup,
      totalCount: cTotal,
      hardCount: cHard,
      softCount: cSoft,
      subjects,
    });
  }

  classes.sort((a, b) => {
    // Hard-violation classes float to top when equal priority, otherwise natural class order
    if ((a.hardCount > 0) !== (b.hardCount > 0)) return a.hardCount > 0 ? -1 : 1;
    return compareWithUnassignedLast(a.classGroup, b.classGroup);
  });

  const sortedDays = Array.from(daySet).sort((a, b) => {
    const rankDiff = getDayRank(a) - getDayRank(b);
    return rankDiff !== 0 ? rankDiff : a.localeCompare(b);
  });

  return {
    classes,
    totalCount: indexed.length,
    hardCount,
    softCount,
    filteredCount: filtered.length,
    filteredHardCount,
    filteredSoftCount,
    options: {
      classes: Array.from(classSet).sort(compareWithUnassignedLast),
      subjects: Array.from(subjectSet).sort(compareWithUnassignedLast),
      rules: Array.from(ruleSet).sort(compareRuleId),
      days: sortedDays,
    },
  };
}
