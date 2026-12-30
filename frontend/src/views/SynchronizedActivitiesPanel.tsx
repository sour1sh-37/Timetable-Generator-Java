import React, { useMemo, useState } from 'react';
import { Users, Plus, Trash2, Edit3, AlertTriangle, CheckCircle2, Search, Link2 } from 'lucide-react';
import { Button } from '../components/common/Button';
import { Badge } from '../components/common/Badge';
import type { SetupModelDto, SynchronizedActivityDto } from '../api/types';

export interface SynchronizedActivitiesPanelProps {
  model: SetupModelDto;
  onChangeActivities: (next: SynchronizedActivityDto[]) => void;
  disabled?: boolean;
}

const ALL_DAYS = ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY'] as const;

type InstructorMode = 'NONE' | 'SHARED' | 'PER_DIVISION';

interface ActivityDraft {
  id?: string;
  name: string;
  linkedSubjectCode: string;
  standard: number;
  allDivisions: boolean;
  participatingDivisions: string[];
  weeklyFrequency: number;
  sessionDurationPeriods: number;
  eligibleDays: string[];
  eligibleStartPeriods: number[];
  instructorMode: InstructorMode;
  instructorCode: string;
  divisionInstructorMap: Record<string, string>;
  facilityName: string;
  mandatory: boolean;
}

interface DivisionAllocationInfo {
  classId: string;
  weeklyPeriods: number;
  teacherCodes: string[];
}

interface AllocatedSubjectOption {
  key: string; // `${subjectCode.toUpperCase()}::${standard}`
  subjectCode: string;
  subjectName: string;
  category: string;
  standard: number;
  divisionMap: Record<string, DivisionAllocationInfo>;
  divisions: string[];
  teachers: string[];
  minWeekly: number;
  maxWeekly: number;
  searchText: string;
}

function normalizeClassKey(raw: string): string {
  return raw.trim().toUpperCase().replace(/[^A-Z0-9]+/g, '');
}

function classStandardNumber(raw: string): number | null {
  const m = raw.trim().match(/^(\d+)[-/]/);
  if (m) return parseInt(m[1], 10);
  const romanMatch = raw.trim().toUpperCase().match(/^(XII|XI|IX|VIII|VII|VI|IV|V|III|II|I)[-/]/);
  if (!romanMatch) return null;
  const map: Record<string, number> = {
    I: 1, II: 2, III: 3, IV: 4, V: 5, VI: 6, VII: 7, VIII: 8, IX: 9, X: 10, XI: 11, XII: 12,
  };
  return map[romanMatch[1]] ?? null;
}

function makeEmptyDraft(model: SetupModelDto): ActivityDraft {
  return {
    name: '',
    linkedSubjectCode: '',
    standard: model.startStandard || 6,
    allDivisions: true,
    participatingDivisions: [],
    weeklyFrequency: 1,
    sessionDurationPeriods: 1,
    eligibleDays: [],
    eligibleStartPeriods: [],
    instructorMode: 'PER_DIVISION',
    instructorCode: '',
    divisionInstructorMap: {},
    facilityName: '',
    mandatory: true,
  };
}

function slugifyId(name: string, standard: number): string {
  const base = name.toLowerCase().replace(/[^a-z0-9]+/g, '_').replace(/^_+|_+$/g, '') || 'activity';
  return `${base}_std${standard}`;
}

export const SynchronizedActivitiesPanel: React.FC<SynchronizedActivitiesPanelProps> = ({
  model,
  onChangeActivities,
  disabled = false,
}) => {
  const activities = model.synchronizedActivities ?? [];
  const [draft, setDraft] = useState<ActivityDraft>(() => makeEmptyDraft(model));
  const [editingIndex, setEditingIndex] = useState<number | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [allocationSearch, setAllocationSearch] = useState<string>('');

  const standardsList = useMemo(() => {
    const out: number[] = [];
    for (let s = model.startStandard; s <= model.endStandard; s++) out.push(s);
    return out.length > 0 ? out : [6];
  }, [model.startStandard, model.endStandard]);

  const subjectByCode = useMemo(() => {
    const map = new Map<string, { code: string; name: string; category: string }>();
    for (const s of model.subjects ?? []) {
      map.set(s.code.trim().toUpperCase(), {
        code: s.code.trim(),
        name: s.name.trim() || s.code.trim(),
        category: s.category || 'ACTIVITY',
      });
    }
    return map;
  }, [model.subjects]);

  // Build deduplicated list of existing Faculty Allocation subjects grouped by (subjectCode, standard)
  const allocatedOptions = useMemo<AllocatedSubjectOption[]>(() => {
    const grouped = new Map<string, {
      subjectCode: string;
      subjectName: string;
      category: string;
      standard: number;
      divisionMap: Record<string, DivisionAllocationInfo>;
      teacherSet: Set<string>;
    }>();

    const canonicalClassMap = new Map<string, string>();
    for (const cls of model.classes ?? []) {
      canonicalClassMap.set(normalizeClassKey(cls), cls);
    }

    for (const prof of model.professors ?? []) {
      for (const alloc of prof.allocations ?? []) {
        const rawCode = (alloc.subjectCode || '').trim();
        if (!rawCode || alloc.weeklyLectures <= 0) continue;
        const meta = subjectByCode.get(rawCode.toUpperCase());
        const subjCode = meta?.code ?? rawCode;
        const subjName = (alloc.subjectName || '').trim() || meta?.name || subjCode;
        const category = meta?.category ?? 'CORE_ACADEMIC';

        for (const rawCls of alloc.classes ?? []) {
          const resolvedCls = canonicalClassMap.get(normalizeClassKey(rawCls)) ?? rawCls.trim();
          const std = classStandardNumber(resolvedCls);
          if (std === null) continue;
          const key = `${subjCode.toUpperCase()}::${std}`;
          let entry = grouped.get(key);
          if (!entry) {
            entry = {
              subjectCode: subjCode,
              subjectName: subjName,
              category,
              standard: std,
              divisionMap: {},
              teacherSet: new Set<string>(),
            };
            grouped.set(key, entry);
          }
          const existingDiv = entry.divisionMap[resolvedCls] ?? {
            classId: resolvedCls,
            weeklyPeriods: 0,
            teacherCodes: [],
          };
          existingDiv.weeklyPeriods += alloc.weeklyLectures;
          if (!existingDiv.teacherCodes.includes(prof.code)) {
            existingDiv.teacherCodes.push(prof.code);
          }
          entry.divisionMap[resolvedCls] = existingDiv;
          entry.teacherSet.add(prof.code);
        }
      }
    }

    return Array.from(grouped.entries())
      .map(([key, e]) => {
        const divisions = Object.keys(e.divisionMap).sort((a, b) => a.localeCompare(b));
        const weeklyVals = divisions.map((d) => e.divisionMap[d].weeklyPeriods);
        const teachers = Array.from(e.teacherSet).sort((a, b) => a.localeCompare(b));
        const searchText = [
          e.subjectName,
          e.subjectCode,
          `std ${e.standard}`,
          `standard ${e.standard}`,
          ...divisions,
          ...teachers,
        ].join(' ').toLowerCase();
        return {
          key,
          subjectCode: e.subjectCode,
          subjectName: e.subjectName,
          category: e.category,
          standard: e.standard,
          divisionMap: e.divisionMap,
          divisions,
          teachers,
          minWeekly: weeklyVals.length > 0 ? Math.min(...weeklyVals) : 0,
          maxWeekly: weeklyVals.length > 0 ? Math.max(...weeklyVals) : 0,
          searchText,
        };
      })
      .sort((a, b) => a.standard - b.standard || a.subjectName.localeCompare(b.subjectName));
  }, [model.classes, model.professors, subjectByCode]);

  const filteredAllocatedOptions = useMemo(() => {
    const q = allocationSearch.trim().toLowerCase();
    if (!q) return allocatedOptions;
    return allocatedOptions.filter((opt) => opt.searchText.includes(q));
  }, [allocatedOptions, allocationSearch]);

  const divisionsForStandard = useMemo(() => {
    const count = model.standardDivisions?.[String(draft.standard)] ?? 0;
    const matched = model.classes.filter((cls) => classStandardNumber(cls) === draft.standard);
    if (matched.length > 0) return matched;
    return Array.from({ length: count }, (_, i) => `${draft.standard}-${String.fromCharCode(65 + i)}`);
  }, [draft.standard, model.classes, model.standardDivisions]);

  const selectedOptionKey = draft.linkedSubjectCode
    ? `${draft.linkedSubjectCode.trim().toUpperCase()}::${draft.standard}`
    : '';

  const selectedOption = useMemo(
    () => allocatedOptions.find((o) => o.key === selectedOptionKey) ?? null,
    [allocatedOptions, selectedOptionKey]
  );

  const activeDays = useMemo(
    () => ALL_DAYS.filter((d) => model.bellSchedule.days.includes(d)),
    [model.bellSchedule.days]
  );

  const maxPeriods = useMemo(
    () => Math.max(1, ...activeDays.map((d) => model.bellSchedule.dailyPeriods[d] ?? model.bellSchedule.periodsPerDay ?? 8)),
    [activeDays, model.bellSchedule]
  );

  const effectiveDivisions = draft.allDivisions ? divisionsForStandard : draft.participatingDivisions;

  // Live allocation reconciliation across participating divisions (prevents double-counting / invented allocations)
  const reconciliation = useMemo(() => {
    if (!draft.linkedSubjectCode.trim()) {
      return {
        isLinked: false,
        ok: false,
        expectedPeriods: draft.weeklyFrequency * draft.sessionDurationPeriods,
        missingDivisions: [] as string[],
        mismatchedDivisions: [] as string[],
        divisionRows: [] as Array<{ cls: string; allocated: number; teachers: string[]; status: 'OK' | 'MISSING' | 'MISMATCH' }>,
      };
    }
    const expectedPeriods = draft.weeklyFrequency * draft.sessionDurationPeriods;
    const missingDivisions: string[] = [];
    const mismatchedDivisions: string[] = [];
    const divisionRows: Array<{ cls: string; allocated: number; teachers: string[]; status: 'OK' | 'MISSING' | 'MISMATCH' }> = [];

    for (const cls of effectiveDivisions) {
      const info = selectedOption?.divisionMap[cls];
      if (!info || info.weeklyPeriods <= 0) {
        missingDivisions.push(cls);
        divisionRows.push({ cls, allocated: 0, teachers: [], status: 'MISSING' });
      } else if (info.weeklyPeriods !== expectedPeriods) {
        mismatchedDivisions.push(`${cls} (${info.weeklyPeriods}/wk vs ${expectedPeriods}/wk)`);
        divisionRows.push({ cls, allocated: info.weeklyPeriods, teachers: info.teacherCodes, status: 'MISMATCH' });
      } else {
        divisionRows.push({ cls, allocated: info.weeklyPeriods, teachers: info.teacherCodes, status: 'OK' });
      }
    }

    return {
      isLinked: true,
      ok: effectiveDivisions.length > 0 && missingDivisions.length === 0 && mismatchedDivisions.length === 0,
      expectedPeriods,
      missingDivisions,
      mismatchedDivisions,
      divisionRows,
    };
  }, [draft.linkedSubjectCode, draft.weeklyFrequency, draft.sessionDurationPeriods, effectiveDivisions, selectedOption]);

  const handleResetForm = () => {
    setDraft(makeEmptyDraft(model));
    setEditingIndex(null);
    setFormError(null);
    setAllocationSearch('');
  };

  const handleSelectAllocatedSubject = (key: string) => {
    setFormError(null);
    if (!key) {
      setDraft(makeEmptyDraft(model));
      return;
    }
    const opt = allocatedOptions.find((o) => o.key === key);
    if (!opt) return;

    const stdDivs = model.classes.filter((cls) => classStandardNumber(cls) === opt.standard);
    const coversAll = stdDivs.length > 0 && stdDivs.every((d) => Boolean(opt.divisionMap[d]));

    const divInstMap: Record<string, string> = {};
    for (const cls of opt.divisions) {
      const tc = opt.divisionMap[cls]?.teacherCodes ?? [];
      if (tc.length > 0) divInstMap[cls] = tc[0];
    }
    const uniqueTeachers = new Set(Object.values(divInstMap).filter(Boolean));
    const singleSharedTeacher = uniqueTeachers.size === 1 && opt.divisions.length > 1
      ? Array.from(uniqueTeachers)[0]
      : '';

    const defaultWeekly = opt.minWeekly > 0 ? opt.minWeekly : 1;

    setDraft((prev) => ({
      ...prev,
      linkedSubjectCode: opt.subjectCode,
      name: opt.subjectName,
      standard: opt.standard,
      allDivisions: coversAll,
      participatingDivisions: coversAll ? [] : [...opt.divisions],
      weeklyFrequency: defaultWeekly,
      sessionDurationPeriods: 1,
      instructorMode: singleSharedTeacher ? 'SHARED' : 'PER_DIVISION',
      instructorCode: singleSharedTeacher,
      divisionInstructorMap: divInstMap,
    }));
  };

  const handleEdit = (idx: number) => {
    const act = activities[idx];
    const hasDivMap = act.divisionInstructorMap && Object.keys(act.divisionInstructorMap).length > 0;
    setDraft({
      id: act.id,
      name: act.name,
      linkedSubjectCode: act.linkedSubjectCode ?? '',
      standard: act.standard,
      allDivisions: act.allDivisions,
      participatingDivisions: [...(act.participatingDivisions ?? [])],
      weeklyFrequency: act.weeklyFrequency,
      sessionDurationPeriods: act.sessionDurationPeriods,
      eligibleDays: [...(act.eligibleDays ?? [])],
      eligibleStartPeriods: [...(act.eligibleStartPeriods ?? [])],
      instructorMode: hasDivMap ? 'PER_DIVISION' : act.instructorCode ? 'SHARED' : 'NONE',
      instructorCode: act.instructorCode ?? '',
      divisionInstructorMap: { ...(act.divisionInstructorMap ?? {}) },
      facilityName: act.facilityName ?? '',
      mandatory: act.mandatory !== false,
    });
    setEditingIndex(idx);
    setFormError(null);
  };

  const handleDelete = (idx: number) => {
    if (disabled) return;
    const next = activities.filter((_, i) => i !== idx);
    onChangeActivities(next);
    if (editingIndex === idx) handleResetForm();
  };

  const handleToggleDivision = (cls: string) => {
    setDraft((prev) => ({
      ...prev,
      participatingDivisions: prev.participatingDivisions.includes(cls)
        ? prev.participatingDivisions.filter((c) => c !== cls)
        : [...prev.participatingDivisions, cls],
    }));
  };

  const handleToggleDay = (day: string) => {
    setDraft((prev) => ({
      ...prev,
      eligibleDays: prev.eligibleDays.includes(day)
        ? prev.eligibleDays.filter((d) => d !== day)
        : [...prev.eligibleDays, day],
    }));
  };

  const handleToggleStartPeriod = (p: number) => {
    setDraft((prev) => ({
      ...prev,
      eligibleStartPeriods: prev.eligibleStartPeriods.includes(p)
        ? prev.eligibleStartPeriods.filter((x) => x !== p)
        : [...prev.eligibleStartPeriods, p].sort((a, b) => a - b),
    }));
  };

  const handleSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    setFormError(null);
    const linkedCode = draft.linkedSubjectCode.trim();
    const isLegacyUnlinkedEdit = editingIndex !== null && !linkedCode && !activities[editingIndex]?.linkedSubjectCode;

    if (!linkedCode && !isLegacyUnlinkedEdit) {
      setFormError('Select an existing allocated subject from the Faculty Allocation dropdown.');
      return;
    }

    const cleanName = draft.name.trim() || linkedCode;
    if (!draft.allDivisions && draft.participatingDivisions.length === 0) {
      setFormError('Select at least one participating division, or choose All divisions of the standard.');
      return;
    }
    if (draft.weeklyFrequency < 1 || draft.weeklyFrequency > 20) {
      setFormError('Weekly frequency must be between 1 and 20 sessions.');
      return;
    }
    if (draft.sessionDurationPeriods < 1 || draft.sessionDurationPeriods > 6) {
      setFormError('Session duration must be between 1 and 6 consecutive periods.');
      return;
    }
    if (linkedCode) {
      if (reconciliation.missingDivisions.length > 0) {
        setFormError(
          `Cannot save: '${cleanName}' has no Faculty Allocation for ${reconciliation.missingDivisions.join(', ')}. Update Faculty Allocation first or select only allocated divisions.`
        );
        return;
      }
      if (reconciliation.mismatchedDivisions.length > 0) {
        setFormError(
          `Cannot save: sessions × duration (${reconciliation.expectedPeriods}/wk) does not match existing Faculty Allocation for ${reconciliation.mismatchedDivisions.join(', ')}.`
        );
        return;
      }
    }

    const id = draft.id && draft.id.trim() ? draft.id.trim() : slugifyId(linkedCode || cleanName, draft.standard);
    const duplicateIdx = activities.findIndex((a, idx) => a.id.toLowerCase() === id.toLowerCase() && idx !== editingIndex);
    const finalId = duplicateIdx >= 0 ? `${id}_${Date.now() % 10000}` : id;

    const cleanDivMap: Record<string, string> = {};
    if (draft.instructorMode === 'PER_DIVISION') {
      for (const div of effectiveDivisions) {
        const code = (draft.divisionInstructorMap[div] ?? '').trim();
        if (code) cleanDivMap[div] = code;
      }
    }

    const entry: SynchronizedActivityDto = {
      id: finalId,
      name: cleanName,
      ...(linkedCode ? { linkedSubjectCode: linkedCode } : {}),
      standard: draft.standard,
      allDivisions: draft.allDivisions,
      participatingDivisions: draft.allDivisions ? [] : [...draft.participatingDivisions],
      weeklyFrequency: draft.weeklyFrequency,
      sessionDurationPeriods: draft.sessionDurationPeriods,
      eligibleDays: [...draft.eligibleDays],
      eligibleStartPeriods: [...draft.eligibleStartPeriods],
      ...(draft.instructorMode === 'SHARED' && draft.instructorCode.trim()
        ? { instructorCode: draft.instructorCode.trim() }
        : {}),
      ...(draft.instructorMode === 'PER_DIVISION' && Object.keys(cleanDivMap).length > 0
        ? { divisionInstructorMap: cleanDivMap }
        : {}),
      ...(draft.facilityName.trim() ? { facilityName: draft.facilityName.trim() } : {}),
      mandatory: draft.mandatory,
    };

    const next = [...activities];
    if (editingIndex !== null && editingIndex >= 0 && editingIndex < next.length) {
      next[editingIndex] = entry;
    } else {
      next.push(entry);
    }
    onChangeActivities(next);
    handleResetForm();
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: '1.25rem' }}>
      <div className="rules-card">
        <div className="rules-card__header">
          <div>
            <h2 className="rules-card__title">
              <Users size={18} className="text-brand" /> Standard-Wide Synchronized Activities
            </h2>
            <p className="rules-card__subtitle">
              Schedule shared group activities (for example, Scouts &amp; Guides) so every participating division attends on the exact same day, start period, and duration with no overlapping regular classes. Remember to click <strong>Save Rules</strong> after changes.
            </p>
          </div>
          <Badge variant={activities.length > 0 ? 'jade' : 'neutral'} size="md">
            {activities.length} Configured
          </Badge>
        </div>

        {/* Existing activities table/cards */}
        {activities.length === 0 ? (
          <div style={{ padding: '1rem', borderRadius: 'var(--radius-sm)', border: '1px dashed var(--surface-border)', color: 'var(--color-text-secondary)', fontSize: '0.84rem' }}>
            No synchronized activities are currently configured. Use the form below to add a standard-wide activity.
          </div>
        ) : (
          <div style={{ display: 'flex', flexDirection: 'column', gap: '0.65rem' }}>
            {activities.map((act, idx) => (
              <div
                key={act.id}
                className="rule-card"
                style={{ display: 'flex', flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: '1rem', flexWrap: 'wrap' }}
              >
                <div style={{ display: 'flex', flexDirection: 'column', gap: '0.25rem' }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', flexWrap: 'wrap' }}>
                    <span className="rule-card__id-badge">STD {act.standard}</span>
                    <strong style={{ fontSize: '0.92rem' }}>{act.name}</strong>
                    {act.linkedSubjectCode ? (
                      <Badge variant="jade" size="sm">
                        <Link2 size={11} style={{ marginRight: '0.2rem' }} /> Linked: {act.linkedSubjectCode}
                      </Badge>
                    ) : (
                      <Badge variant="gold" size="sm">Legacy Unlinked</Badge>
                    )}
                    <Badge variant={act.mandatory ? 'jade' : 'neutral'} size="sm">
                      {act.mandatory ? 'Mandatory' : 'Optional'}
                    </Badge>
                    <Badge variant="gold" size="sm">
                      {act.weeklyFrequency}×/wk · {act.sessionDurationPeriods} period{act.sessionDurationPeriods > 1 ? 's' : ''}
                    </Badge>
                  </div>
                  <div style={{ fontSize: '0.78rem', color: 'var(--color-text-secondary)' }}>
                    Divisions: <strong>{act.allDivisions ? `All Standard ${act.standard} divisions` : act.participatingDivisions.join(', ')}</strong>
                    {' · '}Days: <strong>{act.eligibleDays && act.eligibleDays.length > 0 ? act.eligibleDays.map((d) => d.slice(0, 3)).join(', ') : 'Any active day'}</strong>
                    {act.eligibleStartPeriods && act.eligibleStartPeriods.length > 0 ? (
                      <> · Start Periods: <strong>{act.eligibleStartPeriods.map((p) => `P${p}`).join(', ')}</strong></>
                    ) : null}
                    {act.instructorCode ? (
                      <> · Instructor: <strong>{act.instructorCode}</strong></>
                    ) : act.divisionInstructorMap && Object.keys(act.divisionInstructorMap).length > 0 ? (
                      <> · Instructors: <strong>Per division</strong></>
                    ) : null}
                    {act.facilityName ? <> · Facility: <strong>{act.facilityName}</strong></> : null}
                  </div>
                </div>
                <div style={{ display: 'flex', gap: '0.45rem' }}>
                  <Button variant="secondary" size="sm" onClick={() => handleEdit(idx)} disabled={disabled}>
                    <Edit3 size={13} /> Edit
                  </Button>
                  <Button variant="ghost" size="sm" onClick={() => handleDelete(idx)} disabled={disabled}>
                    <Trash2 size={13} /> Remove
                  </Button>
                </div>
              </div>
            ))}
          </div>
        )}
      </div>

      {/* Add / Edit Form */}
      <form className="rules-card" onSubmit={handleSubmit}>
        <div className="rules-card__header">
          <div>
            <h3 className="rules-card__title">
              <Plus size={17} className="text-brand" /> {editingIndex !== null ? 'Edit Synchronized Activity' : 'Add Synchronized Activity'}
            </h3>
            <p className="rules-card__subtitle">
              Select an existing subject directly from Faculty Allocation so its original identity, teachers, and weekly periods are reused without duplication.
            </p>
          </div>
          {editingIndex !== null && (
            <Button type="button" variant="ghost" size="sm" onClick={handleResetForm}>
              Cancel Edit
            </Button>
          )}
        </div>

        {formError && (
          <div className="validation-alert-banner is-fail" style={{ marginBottom: '0.75rem' }}>
            <AlertTriangle size={16} className="text-terracotta" />
            <p style={{ margin: 0, fontSize: '0.82rem' }}>{formError}</p>
          </div>
        )}

        {/* Faculty Allocation Subject Picker */}
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(260px, 1fr))', gap: '0.75rem', marginBottom: '0.85rem' }}>
          <div className="timings-field">
            <label className="timings-field__label" htmlFor="sync-act-search">
              <Search size={12} style={{ verticalAlign: '-1px', marginRight: '0.25rem' }} />
              Search Faculty Allocation
            </label>
            <input
              id="sync-act-search"
              type="text"
              className="timings-input"
              placeholder="Search subject, code, division, or teacher..."
              value={allocationSearch}
              onChange={(e) => setAllocationSearch(e.target.value)}
              disabled={disabled}
            />
          </div>

          <div className="timings-field">
            <label className="timings-field__label" htmlFor="sync-act-subject-select">
              1. Select Allocated Subject *
            </label>
            <select
              id="sync-act-subject-select"
              className="timings-select"
              value={selectedOptionKey}
              onChange={(e) => handleSelectAllocatedSubject(e.target.value)}
              disabled={disabled}
            >
              <option value="">
                {filteredAllocatedOptions.length === 0
                  ? 'No matching allocated subjects found...'
                  : 'Choose an allocated subject from Faculty Allocation...'}
              </option>
              {filteredAllocatedOptions.map((opt) => {
                const wkLabel = opt.minWeekly === opt.maxWeekly
                  ? `${opt.minWeekly}/wk`
                  : `${opt.minWeekly}–${opt.maxWeekly}/wk`;
                return (
                  <option key={opt.key} value={opt.key}>
                    {opt.subjectName} ({opt.subjectCode}) — Std {opt.standard} · {opt.divisions.join(', ')} · {opt.teachers.join('/')} · {wkLabel}
                  </option>
                );
              })}
            </select>
          </div>
        </div>

        {/* Live Allocation Reconciliation Preview */}
        {reconciliation.isLinked && (
          <div
            className={`validation-alert-banner ${reconciliation.ok ? 'is-pass' : 'is-fail'}`}
            style={{ marginBottom: '0.85rem', flexDirection: 'column', alignItems: 'flex-start', gap: '0.35rem' }}
          >
            <div style={{ display: 'flex', alignItems: 'center', gap: '0.45rem', fontWeight: 600, fontSize: '0.82rem' }}>
              {reconciliation.ok ? (
                <CheckCircle2 size={15} className="text-jade" />
              ) : (
                <AlertTriangle size={15} className="text-terracotta" />
              )}
              <span>
                {reconciliation.ok
                  ? `Reconciled with Faculty Allocation: ${draft.name} (${draft.linkedSubjectCode}) — ${reconciliation.expectedPeriods} weekly period(s) reused with zero double counting.`
                  : 'Allocation Mismatch Detected — Resolve Before Saving'}
              </span>
            </div>
            <div style={{ fontSize: '0.76rem', color: 'var(--color-text-secondary)', display: 'flex', gap: '0.65rem', flexWrap: 'wrap' }}>
              {reconciliation.divisionRows.map((row) => (
                <span key={row.cls}>
                  <strong>{row.cls}:</strong>{' '}
                  {row.status === 'MISSING'
                    ? 'Missing allocation'
                    : `${row.allocated}/wk (${row.teachers.join('/') || 'No teacher'})`}
                  {row.status === 'OK' ? ' ✓' : ' ⚠'}
                </span>
              ))}
            </div>
          </div>
        )}

        <div className="timings-control-grid">
          <div className="timings-field">
            <label className="timings-field__label" htmlFor="sync-act-std">2. Standard</label>
            <select
              id="sync-act-std"
              className="timings-select"
              value={draft.standard}
              onChange={(e) => setDraft({ ...draft, standard: Number(e.target.value), participatingDivisions: [], divisionInstructorMap: {} })}
              disabled={disabled || Boolean(draft.linkedSubjectCode)}
            >
              {standardsList.map((s) => (
                <option key={s} value={s}>Standard {s}</option>
              ))}
            </select>
          </div>

          <div className="timings-field">
            <label className="timings-field__label" htmlFor="sync-act-freq">Sessions / Week</label>
            <input
              id="sync-act-freq"
              type="number"
              min={1}
              max={20}
              className="timings-input timings-input--num"
              value={draft.weeklyFrequency}
              onChange={(e) => setDraft({ ...draft, weeklyFrequency: Math.max(1, parseInt(e.target.value, 10) || 1) })}
              disabled={disabled}
            />
          </div>

          <div className="timings-field">
            <label className="timings-field__label" htmlFor="sync-act-dur">Duration (periods/session)</label>
            <input
              id="sync-act-dur"
              type="number"
              min={1}
              max={6}
              className="timings-input timings-input--num"
              value={draft.sessionDurationPeriods}
              onChange={(e) => setDraft({ ...draft, sessionDurationPeriods: Math.max(1, parseInt(e.target.value, 10) || 1) })}
              disabled={disabled}
            />
          </div>

          <div className="timings-field">
            <label className="timings-field__label" htmlFor="sync-act-facility">Facility / Room (optional)</label>
            <input
              id="sync-act-facility"
              type="text"
              className="timings-input"
              placeholder="e.g., School Ground"
              value={draft.facilityName}
              onChange={(e) => setDraft({ ...draft, facilityName: e.target.value })}
              disabled={disabled}
            />
          </div>

          <div className="timings-field">
            <label className="timings-field__label" htmlFor="sync-act-inst-mode">Instructor Requirement</label>
            <select
              id="sync-act-inst-mode"
              className="timings-select"
              value={draft.instructorMode}
              onChange={(e) => setDraft({ ...draft, instructorMode: e.target.value as InstructorMode })}
              disabled={disabled}
            >
              <option value="NONE">None / Coordinated</option>
              <option value="SHARED">Single shared instructor</option>
              <option value="PER_DIVISION">Separate instructor per division</option>
            </select>
          </div>
        </div>

        {/* Participation */}
        <div style={{ display: 'flex', flexDirection: 'column', gap: '0.5rem', marginTop: '0.85rem' }}>
          <label style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', fontSize: '0.84rem', fontWeight: 600, cursor: 'pointer' }}>
            <input
              type="checkbox"
              checked={draft.allDivisions}
              onChange={(e) => setDraft({ ...draft, allDivisions: e.target.checked })}
              disabled={disabled}
            />
            <span>Applies to all divisions of Standard {draft.standard} ({divisionsForStandard.join(', ') || 'none'})</span>
          </label>

          {!draft.allDivisions && (
            <div style={{ display: 'flex', gap: '0.75rem', flexWrap: 'wrap', paddingLeft: '0.25rem' }}>
              {divisionsForStandard.map((cls) => (
                <label key={cls} style={{ display: 'flex', alignItems: 'center', gap: '0.35rem', fontSize: '0.82rem', cursor: 'pointer' }}>
                  <input
                    type="checkbox"
                    checked={draft.participatingDivisions.includes(cls)}
                    onChange={() => handleToggleDivision(cls)}
                    disabled={disabled}
                  />
                  <span>{cls}</span>
                </label>
              ))}
            </div>
          )}
        </div>

        {/* Instructor selectors */}
        {draft.instructorMode === 'SHARED' && (
          <div className="timings-field" style={{ marginTop: '0.75rem', maxWidth: '320px' }}>
            <label className="timings-field__label" htmlFor="sync-act-shared-inst">Shared Instructor</label>
            <select
              id="sync-act-shared-inst"
              className="timings-select"
              value={draft.instructorCode}
              onChange={(e) => setDraft({ ...draft, instructorCode: e.target.value })}
              disabled={disabled}
            >
              <option value="">Select staff member...</option>
              {model.professors.map((p) => (
                <option key={p.code} value={p.code}>{p.name} ({p.code})</option>
              ))}
            </select>
          </div>
        )}

        {draft.instructorMode === 'PER_DIVISION' && effectiveDivisions.length > 0 && (
          <div className="timings-control-grid" style={{ marginTop: '0.75rem' }}>
            {effectiveDivisions.map((cls) => (
              <div key={cls} className="timings-field">
                <label className="timings-field__label">{cls} Instructor</label>
                <select
                  className="timings-select"
                  value={draft.divisionInstructorMap[cls] ?? ''}
                  onChange={(e) =>
                    setDraft({
                      ...draft,
                      divisionInstructorMap: { ...draft.divisionInstructorMap, [cls]: e.target.value },
                    })
                  }
                  disabled={disabled}
                >
                  <option value="">None specified</option>
                  {model.professors.map((p) => (
                    <option key={p.code} value={p.code}>{p.name} ({p.code})</option>
                  ))}
                </select>
              </div>
            ))}
          </div>
        )}

        {/* Eligible days & start periods */}
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(260px, 1fr))', gap: '1rem', marginTop: '0.85rem' }}>
          <div>
            <div style={{ fontSize: '0.78rem', fontWeight: 600, marginBottom: '0.35rem', color: 'var(--color-text-secondary)' }}>
              Eligible Days (leave unchecked for any active day)
            </div>
            <div style={{ display: 'flex', gap: '0.65rem', flexWrap: 'wrap' }}>
              {activeDays.map((d) => (
                <label key={d} style={{ display: 'flex', alignItems: 'center', gap: '0.3rem', fontSize: '0.8rem', cursor: 'pointer' }}>
                  <input type="checkbox" checked={draft.eligibleDays.includes(d)} onChange={() => handleToggleDay(d)} disabled={disabled} />
                  <span>{d.charAt(0) + d.slice(1, 3).toLowerCase()}</span>
                </label>
              ))}
            </div>
          </div>

          <div>
            <div style={{ fontSize: '0.78rem', fontWeight: 600, marginBottom: '0.35rem', color: 'var(--color-text-secondary)' }}>
              Eligible Start Periods (leave unchecked for any valid slot)
            </div>
            <div style={{ display: 'flex', gap: '0.6rem', flexWrap: 'wrap' }}>
              {Array.from({ length: maxPeriods }, (_, i) => i + 1).map((p) => (
                <label key={p} style={{ display: 'flex', alignItems: 'center', gap: '0.25rem', fontSize: '0.8rem', cursor: 'pointer' }}>
                  <input type="checkbox" checked={draft.eligibleStartPeriods.includes(p)} onChange={() => handleToggleStartPeriod(p)} disabled={disabled} />
                  <span>P{p}</span>
                </label>
              ))}
            </div>
          </div>
        </div>

        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginTop: '1rem', flexWrap: 'wrap', gap: '0.75rem' }}>
          <label style={{ display: 'flex', alignItems: 'center', gap: '0.45rem', fontSize: '0.82rem', cursor: 'pointer' }}>
            <input
              type="checkbox"
              checked={draft.mandatory}
              onChange={(e) => setDraft({ ...draft, mandatory: e.target.checked })}
              disabled={disabled}
            />
            <span>Mandatory (generation fails with explanation if unschedulable)</span>
          </label>

          <Button type="submit" variant="primary" size="sm" disabled={disabled}>
            <CheckCircle2 size={14} /> {editingIndex !== null ? 'Update Activity' : 'Add Activity'}
          </Button>
        </div>
      </form>
    </div>
  );
};

export default SynchronizedActivitiesPanel;
