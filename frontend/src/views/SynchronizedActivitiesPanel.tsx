import React, { useMemo, useState } from 'react';
import { Users, Plus, Trash2, Edit3, AlertTriangle, CheckCircle2 } from 'lucide-react';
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

function makeEmptyDraft(model: SetupModelDto): ActivityDraft {
  return {
    name: '',
    standard: model.startStandard || 6,
    allDivisions: true,
    participatingDivisions: [],
    weeklyFrequency: 1,
    sessionDurationPeriods: 1,
    eligibleDays: [],
    eligibleStartPeriods: [],
    instructorMode: 'NONE',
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

  const standardsList = useMemo(() => {
    const out: number[] = [];
    for (let s = model.startStandard; s <= model.endStandard; s++) out.push(s);
    return out.length > 0 ? out : [6];
  }, [model.startStandard, model.endStandard]);

  const divisionsForStandard = useMemo(() => {
    const count = model.standardDivisions?.[String(draft.standard)] ?? 0;
    const matched = model.classes.filter((cls) => cls.startsWith(`${draft.standard}-`) || cls.startsWith(`${draft.standard}/`));
    if (matched.length > 0) return matched;
    return Array.from({ length: count }, (_, i) => `${draft.standard}-${String.fromCharCode(65 + i)}`);
  }, [draft.standard, model.classes, model.standardDivisions]);

  const activeDays = useMemo(
    () => ALL_DAYS.filter((d) => model.bellSchedule.days.includes(d)),
    [model.bellSchedule.days]
  );

  const maxPeriods = useMemo(
    () => Math.max(1, ...activeDays.map((d) => model.bellSchedule.dailyPeriods[d] ?? model.bellSchedule.periodsPerDay ?? 8)),
    [activeDays, model.bellSchedule]
  );

  const effectiveDivisions = draft.allDivisions ? divisionsForStandard : draft.participatingDivisions;

  const handleResetForm = () => {
    setDraft(makeEmptyDraft(model));
    setEditingIndex(null);
    setFormError(null);
  };

  const handleEdit = (idx: number) => {
    const act = activities[idx];
    const hasDivMap = act.divisionInstructorMap && Object.keys(act.divisionInstructorMap).length > 0;
    setDraft({
      id: act.id,
      name: act.name,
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
    const cleanName = draft.name.trim();
    if (!cleanName) {
      setFormError('Please enter an activity name (for example, Scouts & Guides).');
      return;
    }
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
    const id = draft.id && draft.id.trim() ? draft.id.trim() : slugifyId(cleanName, draft.standard);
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
              Make sure each participating division&apos;s regular subject allocations plus synchronized activity periods add up to the weekly total required periods.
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

        <div className="timings-control-grid">
          <div className="timings-field">
            <label className="timings-field__label" htmlFor="sync-act-name">Activity Name</label>
            <input
              id="sync-act-name"
              type="text"
              className="timings-input"
              placeholder="e.g., Scouts & Guides"
              value={draft.name}
              onChange={(e) => setDraft({ ...draft, name: e.target.value })}
              disabled={disabled}
            />
          </div>

          <div className="timings-field">
            <label className="timings-field__label" htmlFor="sync-act-std">Standard</label>
            <select
              id="sync-act-std"
              className="timings-select"
              value={draft.standard}
              onChange={(e) => setDraft({ ...draft, standard: Number(e.target.value), participatingDivisions: [], divisionInstructorMap: {} })}
              disabled={disabled}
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
