import React, { useState, useEffect, useMemo, useCallback, useRef } from 'react';
import {
  Clock,
  Shield,
  SlidersHorizontal,
  Lock,
  RotateCcw,
  Save,
  CheckCircle2,
  AlertTriangle,
  ArrowRight,
  Coffee,
  Check,
  Calendar,
  Info,
  Link2,
  Users,
} from 'lucide-react';
import { Button } from '../components/common/Button';
import { Badge } from '../components/common/Badge';
import { Modal } from '../components/common/Modal';
import { LoadingSkeleton } from '../components/common/LoadingSpinner';
import type { TimetableApiClient } from '../api/client';
import type {
  SetupModelDto,
  ConstraintsSetupDto,
  SynchronizedActivityDto,
} from '../api/types';
import { SynchronizedActivitiesPanel } from './SynchronizedActivitiesPanel';
import { DEFAULT_CONSTRAINTS } from '../utils/constraintDefaults';
import { computeDayBellTimeline } from '../utils/studioUtils';
import { getHardRuleCopy, getSoftRuleCopy } from '../utils/plainLanguage';
import {
  applySoftWeightUpdate,
  countActiveSoftObjectives,
  isImplementedSoftObjective,
  mergeServerConstraints,
  resetConstraintsToDefaults,
  resolveSoftObjectiveState,
  sumActiveSoftWeights,
  toggleSoftConstraintUpdate,
} from '../utils/softObjectiveState';
import {
  WEEKDAYS,
  applySyncDisabled,
  applySyncEnabled,
  describeSyncImpact,
  formatDayLabel,
  formatLectureSummary,
  formatRecessSummary,
  getDayRecessDuration,
  getDayRecessPosition,
  getSyncFlags,
  isDayRecessEnabled,
  isWeekdayName,
  resolveSaturdayLectureSource,
  resolveSaturdayRecessSource,
  updateDailyPeriodsWithSync,
  updateRecessDurationWithSync,
  updateRecessEnabledWithSync,
  updateRecessPositionWithSync,
  validateBellScheduleSync,
  type SyncKind,
} from '../utils/scheduleSync';
import './rules.css';

export type RulesSubTab = 'bell' | 'hard' | 'soft' | 'activities';

export interface TimetableRulesViewProps {
  client: TimetableApiClient;
  activeSubTab?: RulesSubTab;
  onSubTabChange?: (tab: RulesSubTab) => void;
  onNavigateToGenerate?: () => void;
}

export const TimetableRulesView: React.FC<TimetableRulesViewProps> = ({
  client,
  activeSubTab: controlledTab,
  onSubTabChange,
  onNavigateToGenerate,
}) => {
  const [internalTab, setInternalTab] = useState<RulesSubTab>('bell');
  const activeTab = controlledTab ?? internalTab;

  const handleSelectTab = (tab: RulesSubTab) => {
    if (onSubTabChange) {
      onSubTabChange(tab);
    }
    setInternalTab(tab);
  };

  const [model, setModel] = useState<SetupModelDto | null>(null);
  const [previewDay, setPreviewDay] = useState<'MONDAY' | 'SATURDAY'>('MONDAY');
  const [isLoading, setIsLoading] = useState<boolean>(true);
  const [isSaving, setIsSaving] = useState<boolean>(false);
  const [isDirty, setIsDirty] = useState<boolean>(false);
  const [feedbackMsg, setFeedbackMsg] = useState<{ text: string; type: 'success' | 'error' } | null>(null);
  const [syncModal, setSyncModal] = useState<{ kind: SyncKind; sourceDay: string } | null>(null);
  const pendingSyncRef = useRef<Promise<void>>(Promise.resolve());
  const nextSnapshotRef = useRef<ConstraintsSetupDto | null>(null);
  const isSyncingRef = useRef<boolean>(false);

  const queueConstraintSync = (updatedConstraints: ConstraintsSetupDto) => {
    nextSnapshotRef.current = updatedConstraints;
    if (isSyncingRef.current) return;

    const runSync = async () => {
      isSyncingRef.current = true;
      while (nextSnapshotRef.current) {
        const toSend = nextSnapshotRef.current;
        nextSnapshotRef.current = null;
        try {
          await client.updateConstraints(toSend);
          setFeedbackMsg((prev) => (prev?.type === 'error' ? null : prev));
        } catch (err) {
          const msg = err instanceof Error ? err.message : String(err);
          console.warn('Auto-sync of constraints failed:', err);
          setIsDirty(true);
          setFeedbackMsg({
            text: `Could not sync preference change to the scheduling service (${msg}). Click Save & Validate Configuration to retry.`,
            type: 'error',
          });
        }
      }
      isSyncingRef.current = false;
    };

    pendingSyncRef.current = pendingSyncRef.current
      .catch(() => undefined)
      .then(runSync);
  };

  const flushConstraintSync = async () => {
    await pendingSyncRef.current;
    while (nextSnapshotRef.current || isSyncingRef.current) {
      await pendingSyncRef.current;
    }
  };

  // Load Setup Model from backend
  const loadData = useCallback(async (showSpinner = true) => {
    if (showSpinner) {
      setIsLoading(true);
    }
    setFeedbackMsg(null);
    try {
      const res = await client.getSetupModel();
      const mergedConstraints = mergeServerConstraints(res.model.constraints);
      setModel({
        ...res.model,
        constraints: mergedConstraints,
      });
      setIsDirty(false);
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      setFeedbackMsg({ text: 'Failed to load school timing and constraints: ' + msg, type: 'error' });
    } finally {
      setIsLoading(false);
    }
  }, [client]);

  useEffect(() => {
    const timer = setTimeout(() => {
      void loadData(false);
    }, 0);
    return () => clearTimeout(timer);
  }, [loadData]);

  // Current constraints with defaults
  const currentConstraints = useMemo<ConstraintsSetupDto>(() => {
    if (!model || !model.constraints) return DEFAULT_CONSTRAINTS;
    return mergeServerConstraints(model.constraints);
  }, [model]);

  // Constraint counts
  const activeHardCount = useMemo(() => {
    return Object.values(currentConstraints.hardConstraints).filter((c) => c.mandatory || c.enabled).length;
  }, [currentConstraints]);

  const mandatoryCount = useMemo(() => {
    return Object.values(currentConstraints.hardConstraints).filter((c) => c.mandatory).length;
  }, [currentConstraints]);

  const activeSoftCount = useMemo(() => {
    return countActiveSoftObjectives(currentConstraints);
  }, [currentConstraints]);

  const totalSoftWeight = useMemo(() => {
    return sumActiveSoftWeights(currentConstraints);
  }, [currentConstraints]);

  // Hard constraint toggle
  const handleToggleHardConstraint = (id: string) => {
    if (isSaving || !model) return;
    const target = currentConstraints.hardConstraints[id];
    if (!target || target.mandatory) return; // Locked mandatory invariant
    const updatedConstraints: ConstraintsSetupDto = {
      ...currentConstraints,
      hardConstraints: {
        ...currentConstraints.hardConstraints,
        [id]: {
          ...target,
          enabled: !target.enabled,
        },
      },
    };
    setModel({
      ...model,
      constraints: updatedConstraints,
    });
    setIsDirty(true);
    queueConstraintSync(updatedConstraints);
  };

  // Hard constraint parameter change
  const handleHardParamChange = (id: string, paramKey: string, val: number) => {
    if (isSaving || !model) return;
    const target = currentConstraints.hardConstraints[id];
    if (!target) return;
    const updatedConstraints: ConstraintsSetupDto = {
      ...currentConstraints,
      hardConstraints: {
        ...currentConstraints.hardConstraints,
        [id]: {
          ...target,
          [paramKey]: val,
        },
      },
    };
    setModel({
      ...model,
      constraints: updatedConstraints,
    });
    setIsDirty(true);
    queueConstraintSync(updatedConstraints);
  };

  // Soft constraint toggle
  const handleToggleSoftConstraint = (id: string) => {
    if (isSaving || !model) return;
    const updatedConstraints = toggleSoftConstraintUpdate(currentConstraints, id);
    if (!updatedConstraints) return;
    setModel({
      ...model,
      constraints: updatedConstraints,
    });
    setIsDirty(true);
    queueConstraintSync(updatedConstraints);
  };

  // Soft constraint weight change
  const handleSoftWeightChange = (id: string, weight: number) => {
    if (isSaving || !model) return;
    const updatedConstraints = applySoftWeightUpdate(currentConstraints, id, weight);
    if (!updatedConstraints) return;
    setModel({
      ...model,
      constraints: updatedConstraints,
    });
    setIsDirty(true);
    queueConstraintSync(updatedConstraints);
  };

  // Soft constraint extra mode/parameter change (S7 mode, S8 language controls)
  const handleSoftExtraChange = (
    id: string,
    patch: { mode?: 'OFF' | 'SOFT' | 'HARD'; avoidConsecutiveLanguages?: boolean; maxLanguagesPerDaySoft?: number }
  ) => {
    if (isSaving || !model) return;
    const target = currentConstraints.softConstraints[id];
    if (!target) return;
    const nextMode = patch.mode ?? target.mode;
    const nextEnabled =
      id === 'S7' && nextMode
        ? nextMode !== 'OFF'
        : target.enabled;
    const nextWeight =
      id === 'S7' && nextMode === 'SOFT' && target.weight <= 0
        ? target.defaultWeight || 70
        : target.weight;
    const active = id === 'S7' && nextMode === 'HARD' ? true : nextEnabled && nextWeight > 0;
    const updatedConstraints: ConstraintsSetupDto = {
      ...currentConstraints,
      softConstraints: {
        ...currentConstraints.softConstraints,
        [id]: {
          ...target,
          ...patch,
          ...(id === 'S7' && nextMode ? { mode: nextMode, enabled: nextEnabled, weight: nextWeight } : {}),
          implementationStatus: active ? 'IMPLEMENTED_AND_EVALUATED' : 'DISABLED',
          activeInSolver: active,
        },
      },
    };
    setModel({
      ...model,
      constraints: updatedConstraints,
    });
    setIsDirty(true);
    queueConstraintSync(updatedConstraints);
  };

  // Reset constraints to defaults
  const handleResetConstraints = () => {
    if (!model) return;
    if (!window.confirm('Reset all hard and soft constraints to official SIES APJ School default settings?')) {
      return;
    }
    const resetConstraints = resetConstraintsToDefaults();
    setModel({
      ...model,
      constraints: resetConstraints,
    });
    setIsDirty(false);
    queueConstraintSync(resetConstraints);
    setFeedbackMsg({
      text: 'Constraints reset to official SIES APJ School defaults and synced with the timetable engine.',
      type: 'success',
    });
  };

  // Toggle active day
  const handleToggleDay = (day: string) => {
    if (!model) return;
    const bell = model.bellSchedule;
    const flags = getSyncFlags(bell);
    const activeDays = bell.days;
    let nextDays: string[];
    const enabling = !activeDays.includes(day);
    if (!enabling) {
      if (activeDays.length <= 1) {
        setFeedbackMsg({ text: 'At least one working instructional day must remain active.', type: 'error' });
        return;
      }
      nextDays = activeDays.filter((d) => d !== day);
    } else {
      const order = ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY'];
      nextDays = [...activeDays, day].sort((a, b) => order.indexOf(a) - order.indexOf(b));
    }
    const nextDaily = { ...bell.dailyPeriods };
    const nextRecEnabled = { ...(bell.dailyRecessEnabled || {}) };
    const nextRecAfter = { ...(bell.dailyRecessAfterPeriod || {}) };
    const nextRecDur = { ...(bell.dailyRecessDurations || {}) };
    const activeWds = activeDays.filter((d) => isWeekdayName(d));

    if (enabling) {
      if (isWeekdayName(day) && activeWds.length > 0) {
        const refWd = activeWds[0];
        if (flags.syncWeekdayLectures) {
          nextDaily[day] = nextDaily[refWd] ?? 8;
        } else if (!nextDaily[day] || nextDaily[day] === 0) {
          nextDaily[day] = 8;
        }
        if (flags.syncWeekdayRecess) {
          nextRecEnabled[day] = isDayRecessEnabled(bell, refWd);
          nextRecAfter[day] = getDayRecessPosition(bell, refWd);
          nextRecDur[day] = getDayRecessDuration(bell, refWd);
        }
      } else if (day === 'SATURDAY') {
        const lecSrc = resolveSaturdayLectureSource(bell);
        if (flags.syncSaturdayLectures && lecSrc) {
          nextDaily.SATURDAY = nextDaily[lecSrc] ?? 8;
        } else if (!nextDaily.SATURDAY || nextDaily.SATURDAY === 0) {
          nextDaily.SATURDAY = 4;
        }
        const recSrc = resolveSaturdayRecessSource(bell);
        if (flags.syncSaturdayRecess && recSrc) {
          nextRecEnabled.SATURDAY = isDayRecessEnabled(bell, recSrc);
          nextRecAfter.SATURDAY = getDayRecessPosition(bell, recSrc);
          nextRecDur.SATURDAY = getDayRecessDuration(bell, recSrc);
        }
      } else if (!nextDaily[day] || nextDaily[day] === 0) {
        nextDaily[day] = 8;
      }
    }

    let nextSatLecSrc = flags.saturdayLecturesSourceDay;
    let nextSatRecSrc = flags.saturdayRecessSourceDay;
    if (!enabling && nextSatLecSrc === day) {
      nextSatLecSrc = null;
    }
    if (!enabling && nextSatRecSrc === day) {
      nextSatRecSrc = null;
    }

    setModel({
      ...model,
      bellSchedule: {
        ...bell,
        days: nextDays,
        dailyPeriods: nextDaily,
        dailyRecessEnabled: nextRecEnabled,
        dailyRecessAfterPeriod: nextRecAfter,
        dailyRecessDurations: nextRecDur,
        saturdayLecturesSourceDay: nextSatLecSrc,
        saturdayRecessSourceDay: nextSatRecSrc,
        saturdayEnabled: nextDays.includes('SATURDAY'),
      },
    });
    setIsDirty(true);
  };

  // Synchronization toggle handlers
  const handleRequestToggleSync = (kind: SyncKind) => {
    if (!model) return;
    const bell = model.bellSchedule;
    const flags = getSyncFlags(bell);
    const isCurrentlyOn =
      kind === 'weekdayLectures'
        ? flags.syncWeekdayLectures
        : kind === 'weekdayRecess'
        ? flags.syncWeekdayRecess
        : kind === 'saturdayLectures'
        ? flags.syncSaturdayLectures
        : flags.syncSaturdayRecess;

    if (isCurrentlyOn) {
      setModel({
        ...model,
        bellSchedule: applySyncDisabled(bell, kind),
      });
      setIsDirty(true);
      setFeedbackMsg({
        text: 'Synchronization turned OFF. Current day values were preserved and can now be edited independently.',
        type: 'success',
      });
      return;
    }

    const activeWds = WEEKDAYS.filter((d) => bell.days.includes(d));
    if (activeWds.length === 0) {
      setFeedbackMsg({
        text: 'Activate at least one weekday (Monday–Friday) before enabling schedule synchronization.',
        type: 'error',
      });
      return;
    }
    const existingSrc =
      kind === 'saturdayLectures'
        ? flags.saturdayLecturesSourceDay
        : kind === 'saturdayRecess'
        ? flags.saturdayRecessSourceDay
        : null;
    const defaultSrc =
      existingSrc && activeWds.includes(existingSrc as (typeof WEEKDAYS)[number])
        ? existingSrc
        : activeWds[0];
    setSyncModal({ kind, sourceDay: defaultSrc });
  };

  const handleConfirmSyncModal = () => {
    if (!model || !syncModal) return;
    const updatedBell = applySyncEnabled(model.bellSchedule, syncModal.kind, syncModal.sourceDay);
    setModel({
      ...model,
      bellSchedule: updatedBell,
    });
    setSyncModal(null);
    setIsDirty(true);
    setFeedbackMsg({
      text: `Synchronization enabled using ${formatDayLabel(syncModal.sourceDay)}. Save Rules to persist changes.`,
      type: 'success',
    });
  };

  // Daily periods change (honors independent weekday & Saturday lecture sync flags)
  const handleDailyPeriodChange = (day: string, count: number) => {
    if (!model) return;
    setModel({
      ...model,
      bellSchedule: updateDailyPeriodsWithSync(model.bellSchedule, day, count),
    });
    setIsDirty(true);
  };

  // Recess position change (honors independent weekday & Saturday recess sync flags)
  const handleRecessPeriodChange = (day: string, periodNumber: number) => {
    if (!model) return;
    setModel({
      ...model,
      bellSchedule: updateRecessPositionWithSync(model.bellSchedule, day, periodNumber),
    });
    setIsDirty(true);
  };

  // Recess toggle (honors independent weekday & Saturday recess sync flags)
  const handleToggleDailyRecess = (day: string) => {
    if (!model) return;
    const bell = model.bellSchedule;
    const flags = getSyncFlags(bell);
    const currentEnabled = isDayRecessEnabled(bell, day);
    const nextEnabled = !currentEnabled;

    if (nextEnabled) {
      if (isWeekdayName(day) && flags.syncWeekdayRecess) {
        const activeWds = bell.days.filter((d) => isWeekdayName(d));
        const minWdPeriods = activeWds.length > 0
          ? Math.min(...activeWds.map((d) => bell.dailyPeriods[d] ?? 8))
          : 8;
        if (minWdPeriods <= 1) {
          setFeedbackMsg({
            text: 'Cannot enable shared weekday recess while an active weekday has only 1 period.',
            type: 'error',
          });
          return;
        }
      } else {
        const dPeriods = bell.dailyPeriods[day] ?? (day === 'SATURDAY' ? 4 : 8);
        if (dPeriods <= 1) {
          setFeedbackMsg({
            text: `Cannot enable recess for ${formatDayLabel(day)} with only ${dPeriods} period.`,
            type: 'error',
          });
          return;
        }
      }
    }

    setModel({
      ...model,
      bellSchedule: updateRecessEnabledWithSync(bell, day, nextEnabled),
    });
    setIsDirty(true);
  };

  // Day/shared recess duration update (honors independent weekday & Saturday recess sync flags)
  const handleRecessDurationChange = (day: string, minutes: number) => {
    if (!model) return;
    setModel({
      ...model,
      bellSchedule: updateRecessDurationWithSync(model.bellSchedule, day, minutes),
    });
    setIsDirty(true);
  };

  // Save changes
  const handleSaveModel = async (): Promise<boolean> => {
    if (!model) return false;
    const bell = model.bellSchedule;
    const flags = getSyncFlags(bell);
    const validationError = validateBellScheduleSync(bell);
    if (validationError) {
      setFeedbackMsg({ text: validationError, type: 'error' });
      return false;
    }

    const activeDays = bell.days;
    const activeWeekdays = activeDays.filter((d) => isWeekdayName(d));

    setIsSaving(true);
    setFeedbackMsg(null);
    try {
      await flushConstraintSync();
      const maxDaily = Math.max(...activeDays.map((d) => bell.dailyPeriods[d] ?? 8));
      const cleanDailyRecessAfterPeriod: Record<string, number> = {
        ...(bell.dailyRecessAfterPeriod || {}),
      };
      const cleanDailyRecessEnabled: Record<string, boolean> = {
        ...(bell.dailyRecessEnabled || {}),
      };
      const cleanDailyRecessDurations: Record<string, number> = {
        ...(bell.dailyRecessDurations || {}),
      };

      const minWdPeriods =
        activeWeekdays.length > 0
          ? Math.min(...activeWeekdays.map((d) => bell.dailyPeriods[d] ?? 8))
          : maxDaily;
      const wdRefDay = activeWeekdays[0] ?? 'MONDAY';
      const wdRefEnabled = activeWeekdays.length > 0 ? isDayRecessEnabled(bell, wdRefDay) : false;
      const wdRefPos = getDayRecessPosition(bell, wdRefDay);
      const wdRefDur = getDayRecessDuration(bell, wdRefDay);

      const cleanGlobalRecess =
        flags.syncWeekdayRecess && activeWeekdays.length > 0 && wdRefEnabled
          ? Math.max(1, Math.min(wdRefPos, Math.max(1, minWdPeriods - 1)))
          : Math.max(1, Math.min(bell.recessAfterPeriod || wdRefPos || 4, 11));

      if (flags.syncWeekdayRecess && activeWeekdays.length > 0) {
        for (const wd of WEEKDAYS) {
          cleanDailyRecessEnabled[wd] = wdRefEnabled;
          cleanDailyRecessAfterPeriod[wd] = cleanGlobalRecess;
          cleanDailyRecessDurations[wd] = wdRefDur;
        }
      } else {
        for (const d of activeWeekdays) {
          const dp = bell.dailyPeriods[d] ?? 8;
          const en = isDayRecessEnabled(bell, d);
          cleanDailyRecessEnabled[d] = en;
          cleanDailyRecessDurations[d] = getDayRecessDuration(bell, d);
          if (!en && dp > 1) {
            const curPos = cleanDailyRecessAfterPeriod[d];
            if (!curPos || curPos < 1 || curPos >= dp) {
              cleanDailyRecessAfterPeriod[d] = Math.max(1, dp - 1);
            }
          }
        }
      }

      if (activeDays.includes('SATURDAY')) {
        const satPeriods = bell.dailyPeriods.SATURDAY ?? 0;
        const satEnabled = satPeriods > 1 && isDayRecessEnabled(bell, 'SATURDAY');
        cleanDailyRecessEnabled.SATURDAY = satEnabled;
        cleanDailyRecessDurations.SATURDAY = getDayRecessDuration(bell, 'SATURDAY');
        const rawSatRec = cleanDailyRecessAfterPeriod.SATURDAY;
        if (!flags.syncSaturdayRecess && !satEnabled && satPeriods > 1 && (!rawSatRec || rawSatRec < 1 || rawSatRec >= satPeriods)) {
          cleanDailyRecessAfterPeriod.SATURDAY = Math.max(1, satPeriods - 1);
        }
      }

      const modelToSave: SetupModelDto = {
        ...model,
        bellSchedule: {
          ...bell,
          recessAfterPeriod: cleanGlobalRecess,
          dailyRecessEnabled: cleanDailyRecessEnabled,
          dailyRecessAfterPeriod: cleanDailyRecessAfterPeriod,
          dailyRecessDurations: cleanDailyRecessDurations,
          periodsPerDay: maxDaily,
          syncWeekdayLectures: flags.syncWeekdayLectures,
          syncWeekdayRecess: flags.syncWeekdayRecess,
          syncSaturdayLectures: flags.syncSaturdayLectures,
          syncSaturdayRecess: flags.syncSaturdayRecess,
          saturdayLecturesSourceDay: flags.syncSaturdayLectures ? resolveSaturdayLectureSource(bell) : null,
          saturdayRecessSourceDay: flags.syncSaturdayRecess ? resolveSaturdayRecessSource(bell) : null,
        },
      };

      const res = await client.updateSetupModel(modelToSave);
      const mergedConstraints = mergeServerConstraints(res.model.constraints);
      setModel({
        ...res.model,
        constraints: mergedConstraints,
      });
      setIsDirty(false);
      setFeedbackMsg({ text: 'Timetable rules & optimization constraints successfully saved!', type: 'success' });
      return true;
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      setFeedbackMsg({ text: 'Error saving rules: ' + msg, type: 'error' });
      return false;
    } finally {
      setIsSaving(false);
    }
  };

  const handleProceedToGenerate = async () => {
    await flushConstraintSync();
    if (isDirty) {
      const saved = await handleSaveModel();
      if (!saved) return;
    }
    if (onNavigateToGenerate) {
      onNavigateToGenerate();
    }
  };

  // Authoritative timeline preview matching SchoolConfig.computePeriodTimings(day)
  const timelinePreview = useMemo(() => {
    if (!model) return [];
    const targetDay =
      previewDay === 'SATURDAY' && model.bellSchedule.days.includes('SATURDAY') ? 'SATURDAY' : 'MONDAY';
    return computeDayBellTimeline(model.bellSchedule, targetDay).map((slot) => ({
      type: slot.type,
      num: slot.periodNumber ?? 0,
      label: slot.label,
      time: slot.timeRange.replace(' - ', ' – '),
      dur: `${slot.durationMinutes}m`,
    }));
  }, [model, previewDay]);

  if (isLoading || !model) {
    return (
      <div className="rules-container">
        <LoadingSkeleton height="4rem" />
        <LoadingSkeleton height="20rem" />
      </div>
    );
  }

  return (
    <div className="rules-container">
      {/* Header Banner */}
      <section className="rules-header-banner" aria-label="Timetable Rules & Optimization Banner">
        <div className="rules-header__titles">
          <h1>
            <SlidersHorizontal size={22} className="text-brand" />
            Timings &amp; School Rules
          </h1>
          <p>
            Configure school bell timings, day-specific recess breaks, mandatory conflict rules, and scheduling preference priorities.
          </p>
        </div>

        <div className="rules-header__actions">
          <Button
            variant="secondary"
            size="md"
            onClick={handleResetConstraints}
            disabled={isSaving}
          >
            <RotateCcw size={15} /> Reset Defaults
          </Button>

          <Button
            variant="primary"
            size="md"
            onClick={handleSaveModel}
            isLoading={isSaving}
          >
            <Save size={15} /> Save Rules
          </Button>

          {onNavigateToGenerate && (
            <Button
              variant="secondary"
              size="md"
              onClick={handleProceedToGenerate}
              rightIcon={<ArrowRight size={15} />}
            >
              Generate Timetable
            </Button>
          )}
        </div>
      </section>

      {/* Summary KPI Bar */}
      <section className="rules-summary-bar" aria-label="Rules and Constraints Summary">
        <div className="rules-stat-card">
          <span className="rules-stat-card__label">Bell Schedule</span>
          <div className="rules-stat-card__val">
            {model.bellSchedule.days.length} Days Active
          </div>
          <span className="rules-stat-card__sub">
            {model.bellSchedule.weeklyRequiredPeriodsPerClass} weekly lectures required per class
          </span>
        </div>

        <div className="rules-stat-card">
          <span className="rules-stat-card__label">Mandatory School Rules</span>
          <div className="rules-stat-card__val">
            {activeHardCount} <span style={{ fontSize: '0.9rem', color: 'var(--color-text-secondary)' }}>/ 13 Active</span>
          </div>
          <span className="rules-stat-card__sub">
            {mandatoryCount} core integrity rules always locked on
          </span>
        </div>

        <div className="rules-stat-card">
          <span className="rules-stat-card__label">Scheduling Preferences</span>
          <div className="rules-stat-card__val">
            {activeSoftCount}{' '}
            <span style={{ fontSize: '0.9rem', color: 'var(--color-text-secondary)' }}>
              / 9 Active
            </span>
          </div>
          <span className="rules-stat-card__sub">
            Combined priority weight across S1–S9: {totalSoftWeight}
          </span>
        </div>
      </section>

      {/* Feedback Messages */}
      {feedbackMsg && (
        <div
          className={`validation-alert-banner is-${feedbackMsg.type === 'error' ? 'fail' : 'pass'}`}
          style={{ marginBottom: '0.5rem' }}
        >
          <div className="validation-alert-banner__icon">
            {feedbackMsg.type === 'error' ? (
              <AlertTriangle size={18} className="text-terracotta" />
            ) : (
              <CheckCircle2 size={18} className="text-jade" />
            )}
          </div>
          <div className="validation-alert-banner__content">
            <p>{feedbackMsg.text}</p>
          </div>
          <Button variant="ghost" size="sm" onClick={() => setFeedbackMsg(null)}>
            Dismiss
          </Button>
        </div>
      )}

      {/* Sub-Navigation Tabs */}
      <nav className="rules-nav-tabs" aria-label="Timetable Rules Sub-sections">
        <button
          type="button"
          className={`rules-nav-tab ${activeTab === 'bell' ? 'is-active' : ''}`}
          onClick={() => handleSelectTab('bell')}
        >
          <Clock size={16} />
          <span>School Timings & Bell Schedule</span>
          <span className="rules-nav-tab__badge">{model.bellSchedule.days.length}d</span>
        </button>

        <button
          type="button"
          className={`rules-nav-tab ${activeTab === 'hard' ? 'is-active' : ''}`}
          onClick={() => handleSelectTab('hard')}
        >
          <Shield size={16} />
          <span>Mandatory Rules</span>
          <span className="rules-nav-tab__badge">{activeHardCount}/13</span>
        </button>

        <button
          type="button"
          className={`rules-nav-tab ${activeTab === 'soft' ? 'is-active' : ''}`}
          onClick={() => handleSelectTab('soft')}
        >
          <SlidersHorizontal size={16} />
          <span>Scheduling Preferences</span>
          <span className="rules-nav-tab__badge">{activeSoftCount}/9</span>
        </button>

        <button
          type="button"
          className={`rules-nav-tab ${activeTab === 'activities' ? 'is-active' : ''}`}
          onClick={() => handleSelectTab('activities')}
        >
          <Users size={16} />
          <span>Synchronized Activities</span>
          <span className="rules-nav-tab__badge">{model.synchronizedActivities?.length ?? 0}</span>
        </button>
      </nav>

      {/* =========================================================================
          TAB 1: TIMINGS & BELL SCHEDULE (v1.4.2 Configurable Synchronization)
          ========================================================================= */}
      {activeTab === 'bell' && (() => {
        const bell = model.bellSchedule;
        const flags = getSyncFlags(bell);
        const activeDays = bell.days;
        const activeWeekdays = WEEKDAYS.filter((d) => activeDays.includes(d));
        const minWeekdayPeriods =
          activeWeekdays.length > 0
            ? Math.min(...activeWeekdays.map((d) => bell.dailyPeriods[d] ?? 8))
            : 8;
        const weekdayRefDay = activeWeekdays[0] ?? 'MONDAY';
        const weekdayRecessEnabled = isDayRecessEnabled(bell, weekdayRefDay);
        const weekdayRecessAfter = getDayRecessPosition(bell, weekdayRefDay);
        const weekdayRecessDuration = getDayRecessDuration(bell, weekdayRefDay);
        const weekdayMismatch =
          flags.syncWeekdayRecess &&
          activeWeekdays.length > 1 &&
          activeWeekdays.some((d) => {
            const en = isDayRecessEnabled(bell, d);
            const pos = getDayRecessPosition(bell, d);
            const dur = getDayRecessDuration(bell, d);
            return en !== weekdayRecessEnabled || (weekdayRecessEnabled && (pos !== weekdayRecessAfter || dur !== weekdayRecessDuration));
          });
        const weekdayLectureMismatch =
          flags.syncWeekdayLectures &&
          activeWeekdays.length > 1 &&
          activeWeekdays.some((d) => (bell.dailyPeriods[d] ?? 8) !== (bell.dailyPeriods[weekdayRefDay] ?? 8));
        const weekdayRecessError =
          !flags.syncWeekdayRecess || activeWeekdays.length === 0
            ? null
            : weekdayMismatch
            ? 'Weekday recess settings differ across Monday–Friday while synchronization is ON.'
            : weekdayRecessEnabled && minWeekdayPeriods <= 1
            ? 'Recess cannot be enabled when an active weekday has only 1 teaching period.'
            : weekdayRecessEnabled && (weekdayRecessAfter < 1 || weekdayRecessAfter >= minWeekdayPeriods)
            ? `Recess placement (${weekdayRecessAfter}) must be between Period 1 and ${Math.max(1, minWeekdayPeriods - 1)}.`
            : null;

        const isSatActive = activeDays.includes('SATURDAY');
        const satPeriods = bell.dailyPeriods.SATURDAY ?? (isSatActive ? 4 : 0);
        const satRecessEnabled = isDayRecessEnabled(bell, 'SATURDAY');
        const satRecessAfter = getDayRecessPosition(bell, 'SATURDAY');
        const satRecessDuration = getDayRecessDuration(bell, 'SATURDAY');
        const satLecSource = resolveSaturdayLectureSource(bell);
        const satRecSource = resolveSaturdayRecessSource(bell);
        const satPeriodError =
          isSatActive && (satPeriods < 1 || satPeriods > 12)
            ? 'Saturday teaching periods must be between 1 and 12.'
            : isSatActive && flags.syncSaturdayLectures && !satLecSource
            ? 'Select a weekday reference day for Saturday lecture count.'
            : null;
        const satRecessError =
          isSatActive && flags.syncSaturdayRecess && !satRecSource
            ? 'Select a weekday reference day for Saturday recess configuration.'
            : isSatActive && satRecessEnabled
            ? satPeriods <= 1
              ? 'Recess cannot be scheduled on a 1-period Saturday. Disable Saturday recess.'
              : satRecessAfter < 1 || satRecessAfter >= satPeriods
              ? `Saturday recess (${satRecessAfter}) must be between Period 1 and ${satPeriods - 1}.`
              : null
            : null;

        return (
          <div className="timings-stack">
            {/* Card 1: Working Days, Daily Teaching Periods & Synchronization */}
            <div className="rules-card">
              <div className="rules-card__header">
                <div>
                  <h2 className="rules-card__title">
                    <Calendar size={18} className="text-brand" /> Working Days &amp; Daily Teaching Periods
                  </h2>
                  <p className="rules-card__subtitle">
                    Toggle active school days and decide independently which days share lecture counts and recess configurations.
                  </p>
                </div>
              </div>

              {/* Group A: Monday–Friday Schedule + Weekday Synchronization Controls */}
              <div className="timings-group">
                <div className="timings-group__head">
                  <div>
                    <h3 className="timings-group__title">
                      <span>Monday – Friday Schedule</span>
                      <Badge variant="neutral" size="sm">
                        {activeWeekdays.length} of 5 Active
                      </Badge>
                    </h3>
                    <p className="timings-group__sub">
                      Regular weekday schedule. Lecture count synchronization and recess synchronization operate independently.
                    </p>
                  </div>
                </div>

                {/* Weekday Schedule Synchronization Panel */}
                <div className="sync-policy-panel" aria-label="Weekday Schedule Synchronization">
                  <div className="sync-policy-panel__head">
                    <Link2 size={14} className="text-brand" />
                    <span>Weekday Schedule Synchronization</span>
                  </div>
                  <div className="sync-policy-grid">
                    <div className="sync-toggle-row">
                      <div className="sync-toggle-row__info">
                        <span className="sync-toggle-row__title">Same Number of Lectures (Monday–Friday)</span>
                        <span className="sync-toggle-row__desc">
                          {flags.syncWeekdayLectures
                            ? 'ON: Updating any weekday updates the teaching period count for all five weekdays.'
                            : 'OFF: Each weekday can have its own independent teaching period count.'}
                        </span>
                      </div>
                      <button
                        type="button"
                        role="switch"
                        id="toggle-sync-weekday-lectures"
                        aria-checked={flags.syncWeekdayLectures}
                        className={`sync-switch-btn ${flags.syncWeekdayLectures ? 'is-on' : ''}`}
                        onClick={() => handleRequestToggleSync('weekdayLectures')}
                      >
                        <span className="sync-switch-btn__thumb" />
                        <span>{flags.syncWeekdayLectures ? 'ON' : 'OFF'}</span>
                      </button>
                    </div>

                    <div className="sync-toggle-row">
                      <div className="sync-toggle-row__info">
                        <span className="sync-toggle-row__title">Same Recess Configuration (Monday–Friday)</span>
                        <span className="sync-toggle-row__desc">
                          {flags.syncWeekdayRecess
                            ? 'ON: Recess status, placement, and duration apply identically across all five weekdays.'
                            : 'OFF: Configure recess status, placement, and duration separately on each weekday.'}
                        </span>
                      </div>
                      <button
                        type="button"
                        role="switch"
                        id="toggle-sync-weekday-recess"
                        aria-checked={flags.syncWeekdayRecess}
                        className={`sync-switch-btn ${flags.syncWeekdayRecess ? 'is-on' : ''}`}
                        onClick={() => handleRequestToggleSync('weekdayRecess')}
                      >
                        <span className="sync-switch-btn__thumb" />
                        <span>{flags.syncWeekdayRecess ? 'ON' : 'OFF'}</span>
                      </button>
                    </div>
                  </div>
                  {weekdayLectureMismatch && (
                    <span className="timings-field__error">
                      Weekday lecture counts differ while synchronization is ON. Edit a weekday below to align all five days.
                    </span>
                  )}
                </div>

                <div className={`weekday-cards-grid ${flags.syncWeekdayRecess ? '' : 'is-independent-recess'}`}>
                  {WEEKDAYS.map((day) => {
                    const isActive = activeDays.includes(day);
                    const pCount = bell.dailyPeriods[day] ?? (isActive ? 8 : 0);
                    const dayRecOn = isDayRecessEnabled(bell, day);
                    const dayRecPos = getDayRecessPosition(bell, day);
                    const dayRecDur = getDayRecessDuration(bell, day);
                    const dayRecError =
                      !flags.syncWeekdayRecess && isActive && dayRecOn
                        ? pCount <= 1
                          ? 'Disable recess for 1-period day.'
                          : dayRecPos < 1 || dayRecPos >= pCount
                          ? `Place between P1–P${Math.max(1, pCount - 1)}.`
                          : null
                        : null;
                    const dayError =
                      isActive && (pCount < 1 || pCount > 12) ? 'Enter 1–12 periods.' : dayRecError;
                    const displayName = formatDayLabel(day);

                    return (
                      <div
                        key={day}
                        className={`day-schedule-card ${isActive ? '' : 'is-inactive'} ${dayError ? 'has-error' : ''}`}
                      >
                        <div className="day-schedule-card__head">
                          <span className="day-schedule-card__name">{displayName}</span>
                          <button
                            type="button"
                            className={`day-toggle-pill ${isActive ? 'is-active' : ''}`}
                            onClick={() => handleToggleDay(day)}
                            aria-pressed={isActive}
                            title={isActive ? `Mark ${displayName} off` : `Activate ${displayName}`}
                          >
                            {isActive && <Check size={11} />}
                            <span>{isActive ? 'Active' : 'Off'}</span>
                          </button>
                        </div>

                        <div className="day-schedule-card__body">
                          <label className="day-schedule-card__label" htmlFor={`periods-${day}`}>
                            Daily Periods {flags.syncWeekdayLectures && isActive ? '(Shared)' : ''}
                          </label>
                          <div className="timings-inline-group">
                            <input
                              id={`periods-${day}`}
                              type="number"
                              min={isActive ? 1 : 0}
                              max={12}
                              disabled={!isActive}
                              value={isActive ? pCount : 0}
                              onChange={(e) => handleDailyPeriodChange(day, parseInt(e.target.value, 10) || 0)}
                              className={`timings-input timings-input--num ${dayError && (pCount < 1 || pCount > 12) ? 'is-invalid' : ''}`}
                            />
                            <span className="timings-unit">slots</span>
                          </div>
                        </div>

                        {!flags.syncWeekdayRecess && isActive && (
                          <div className="day-recess-controls">
                            <label className={`recess-switch-label recess-switch-label--compact ${pCount <= 1 ? 'is-disabled' : ''}`}>
                              <input
                                type="checkbox"
                                checked={dayRecOn && pCount > 1}
                                disabled={pCount <= 1}
                                onChange={() => handleToggleDailyRecess(day)}
                              />
                              <span>Recess break</span>
                            </label>
                            <div className="day-recess-controls__row">
                              <select
                                aria-label={`${displayName} recess placement`}
                                id={`recess-after-${day}`}
                                value={
                                  dayRecPos >= 1 && dayRecPos < Math.max(2, pCount)
                                    ? dayRecPos
                                    : Math.max(1, Math.min(4, Math.max(1, pCount - 1)))
                                }
                                disabled={!dayRecOn || pCount <= 1}
                                onChange={(e) => handleRecessPeriodChange(day, parseInt(e.target.value, 10) || 1)}
                                className={`timings-select timings-select--compact ${dayRecError ? 'is-invalid' : ''}`}
                              >
                                {Array.from({ length: Math.max(1, pCount - 1) }, (_, i) => i + 1).map((num) => (
                                  <option key={num} value={num}>
                                    After P{num}
                                  </option>
                                ))}
                              </select>
                              <div className="timings-inline-group">
                                <input
                                  aria-label={`${displayName} recess duration`}
                                  id={`recess-duration-${day}`}
                                  type="number"
                                  min={5}
                                  max={90}
                                  disabled={!dayRecOn || pCount <= 1}
                                  value={dayRecDur}
                                  onChange={(e) => handleRecessDurationChange(day, parseInt(e.target.value, 10) || 20)}
                                  className="timings-input timings-input--num-sm"
                                />
                                <span className="timings-unit">m</span>
                              </div>
                            </div>
                          </div>
                        )}

                        {dayError && <span className="timings-field__error">{dayError}</span>}

                        <div className="day-schedule-card__meta">
                          {isActive
                            ? dayRecOn
                              ? `Recess after P${dayRecPos} (${dayRecDur}m)`
                              : 'No recess break'
                            : 'Non-instructional day'}
                        </div>
                      </div>
                    );
                  })}
                </div>

                {/* Shared Mon–Fri Recess Control Bar (shown when Weekday Recess Sync is ON) */}
                {flags.syncWeekdayRecess && (
                  <div className={`recess-policy-bar ${weekdayRecessError ? 'has-error' : ''}`}>
                    <div className="recess-policy-bar__info">
                      <div className="recess-policy-bar__title">
                        <Coffee size={15} className="text-brand" />
                        <span>Shared Monday–Friday Recess Policy</span>
                        <Badge variant={weekdayRecessEnabled ? 'jade' : 'neutral'} size="sm">
                          {weekdayRecessEnabled ? `After Period ${weekdayRecessAfter} · ${weekdayRecessDuration}m` : 'Disabled'}
                        </Badge>
                      </div>
                      <span className="recess-policy-bar__desc">
                        Changing this setting updates Monday, Tuesday, Wednesday, Thursday, and Friday together.
                      </span>
                      {weekdayRecessError && (
                        <span className="timings-field__error">{weekdayRecessError}</span>
                      )}
                    </div>

                    <div className="recess-policy-bar__controls">
                      <label
                        className={`recess-switch-label ${activeWeekdays.length === 0 || minWeekdayPeriods <= 1 ? 'is-disabled' : ''}`}
                      >
                        <input
                          type="checkbox"
                          checked={weekdayRecessEnabled && minWeekdayPeriods > 1}
                          disabled={activeWeekdays.length === 0 || minWeekdayPeriods <= 1}
                          onChange={() => handleToggleDailyRecess(weekdayRefDay)}
                        />
                        <span>Recess break</span>
                      </label>

                      <div className="recess-control-pair">
                        <label htmlFor="weekday-recess-after">After</label>
                        <select
                          id="weekday-recess-after"
                          value={
                            weekdayRecessAfter >= 1 && weekdayRecessAfter < Math.max(2, minWeekdayPeriods)
                              ? weekdayRecessAfter
                              : Math.max(1, Math.min(4, Math.max(1, minWeekdayPeriods - 1)))
                          }
                          disabled={!weekdayRecessEnabled || activeWeekdays.length === 0 || minWeekdayPeriods <= 1}
                          onChange={(e) => handleRecessPeriodChange(weekdayRefDay, parseInt(e.target.value, 10) || 1)}
                          className={`timings-select timings-select--period ${weekdayRecessError ? 'is-invalid' : ''}`}
                        >
                          {Array.from({ length: Math.max(1, minWeekdayPeriods - 1) }, (_, i) => i + 1).map((num) => (
                            <option key={num} value={num}>
                              Period {num}
                            </option>
                          ))}
                        </select>
                      </div>

                      <div className="recess-control-pair">
                        <label htmlFor="weekday-recess-duration">Duration</label>
                        <div className="timings-inline-group">
                          <input
                            id="weekday-recess-duration"
                            type="number"
                            min={5}
                            max={90}
                            disabled={!weekdayRecessEnabled || activeWeekdays.length === 0}
                            value={weekdayRecessDuration}
                            onChange={(e) => handleRecessDurationChange(weekdayRefDay, parseInt(e.target.value, 10) || 20)}
                            className="timings-input timings-input--num"
                          />
                          <span className="timings-unit">min</span>
                        </div>
                      </div>
                    </div>
                  </div>
                )}
              </div>

              {/* Group B: Saturday Schedule + Saturday Synchronization Controls */}
              <div className={`timings-group timings-group--saturday ${isSatActive ? '' : 'is-inactive'}`}>
                <div className="timings-group__head">
                  <div>
                    <h3 className="timings-group__title">
                      <span>Saturday Schedule</span>
                      <Badge
                        variant={flags.syncSaturdayLectures || flags.syncSaturdayRecess ? 'gold' : 'neutral'}
                        size="sm"
                      >
                        {flags.syncSaturdayLectures && flags.syncSaturdayRecess
                          ? 'Synced to Weekdays'
                          : flags.syncSaturdayLectures
                          ? 'Lectures Synced'
                          : flags.syncSaturdayRecess
                          ? 'Recess Synced'
                          : 'Independent'}
                      </Badge>
                    </h3>
                    <p className="timings-group__sub">
                      Independent by default. Optionally link Saturday&apos;s lecture count and/or recess configuration separately to weekday settings.
                    </p>
                  </div>

                  <button
                    type="button"
                    className={`day-toggle-pill ${isSatActive ? 'is-active' : ''}`}
                    onClick={() => handleToggleDay('SATURDAY')}
                    aria-pressed={isSatActive}
                  >
                    {isSatActive && <Check size={11} />}
                    <span>{isSatActive ? 'Active' : 'Off'}</span>
                  </button>
                </div>

                {/* Saturday Schedule Synchronization Panel */}
                {isSatActive && (
                  <div className="sync-policy-panel" aria-label="Saturday Schedule Synchronization">
                    <div className="sync-policy-panel__head">
                      <Link2 size={14} className="text-brand" />
                      <span>Saturday Schedule Synchronization</span>
                    </div>
                    <div className="sync-policy-grid">
                      <div className="sync-toggle-row">
                        <div className="sync-toggle-row__info">
                          <span className="sync-toggle-row__title">Saturday Follows Weekday Lecture Count</span>
                          <span className="sync-toggle-row__desc">
                            {flags.syncSaturdayLectures
                              ? satLecSource
                                ? flags.syncWeekdayLectures
                                  ? 'ON: Following shared Monday–Friday lecture count.'
                                  : `ON: Following ${formatDayLabel(satLecSource)} lecture count.`
                                : 'ON: Select a reference weekday.'
                              : 'OFF: Saturday has its own independent teaching period count.'}
                          </span>
                          {flags.syncSaturdayLectures && !flags.syncWeekdayLectures && (
                            <button
                              type="button"
                              className="sync-change-src-btn"
                              onClick={() => setSyncModal({ kind: 'saturdayLectures', sourceDay: satLecSource ?? activeWeekdays[0] ?? 'MONDAY' })}
                            >
                              Change source day
                            </button>
                          )}
                        </div>
                        <button
                          type="button"
                          role="switch"
                          id="toggle-sync-saturday-lectures"
                          aria-checked={flags.syncSaturdayLectures}
                          className={`sync-switch-btn ${flags.syncSaturdayLectures ? 'is-on' : ''}`}
                          onClick={() => handleRequestToggleSync('saturdayLectures')}
                        >
                          <span className="sync-switch-btn__thumb" />
                          <span>{flags.syncSaturdayLectures ? 'ON' : 'OFF'}</span>
                        </button>
                      </div>

                      <div className="sync-toggle-row">
                        <div className="sync-toggle-row__info">
                          <span className="sync-toggle-row__title">Saturday Follows Weekday Recess Configuration</span>
                          <span className="sync-toggle-row__desc">
                            {flags.syncSaturdayRecess
                              ? satRecSource
                                ? flags.syncWeekdayRecess
                                  ? 'ON: Following shared Monday–Friday recess policy.'
                                  : `ON: Following ${formatDayLabel(satRecSource)} recess configuration.`
                                : 'ON: Select a reference weekday.'
                              : 'OFF: Saturday has its own independent recess settings.'}
                          </span>
                          {flags.syncSaturdayRecess && !flags.syncWeekdayRecess && (
                            <button
                              type="button"
                              className="sync-change-src-btn"
                              onClick={() => setSyncModal({ kind: 'saturdayRecess', sourceDay: satRecSource ?? activeWeekdays[0] ?? 'MONDAY' })}
                            >
                              Change source day
                            </button>
                          )}
                        </div>
                        <button
                          type="button"
                          role="switch"
                          id="toggle-sync-saturday-recess"
                          aria-checked={flags.syncSaturdayRecess}
                          className={`sync-switch-btn ${flags.syncSaturdayRecess ? 'is-on' : ''}`}
                          onClick={() => handleRequestToggleSync('saturdayRecess')}
                        >
                          <span className="sync-switch-btn__thumb" />
                          <span>{flags.syncSaturdayRecess ? 'ON' : 'OFF'}</span>
                        </button>
                      </div>
                    </div>
                  </div>
                )}

                <div className={`sat-schedule-layout ${satPeriodError || satRecessError ? 'has-error' : ''}`}>
                  <div className="sat-schedule-layout__controls">
                    <div className="recess-control-pair">
                      <label htmlFor="periods-SATURDAY">Daily Periods</label>
                      <div className="timings-inline-group">
                        <input
                          id="periods-SATURDAY"
                          type="number"
                          min={isSatActive ? 1 : 0}
                          max={12}
                          disabled={!isSatActive || flags.syncSaturdayLectures}
                          value={isSatActive ? satPeriods : 0}
                          onChange={(e) => handleDailyPeriodChange('SATURDAY', parseInt(e.target.value, 10) || 0)}
                          className={`timings-input timings-input--num ${satPeriodError ? 'is-invalid' : ''}`}
                        />
                        <span className="timings-unit">
                          {flags.syncSaturdayLectures && isSatActive ? 'slots (synced)' : 'slots'}
                        </span>
                      </div>
                    </div>

                    <label className={`recess-switch-label ${!isSatActive || flags.syncSaturdayRecess || satPeriods <= 1 ? 'is-disabled' : ''}`}>
                      <input
                        type="checkbox"
                        checked={isSatActive && satRecessEnabled && satPeriods > 1}
                        disabled={!isSatActive || flags.syncSaturdayRecess || satPeriods <= 1}
                        onChange={() => handleToggleDailyRecess('SATURDAY')}
                      />
                      <span>{flags.syncSaturdayRecess && isSatActive ? 'Recess (synced)' : 'Recess break'}</span>
                    </label>

                    <div className="recess-control-pair">
                      <label htmlFor="saturday-recess-after">After</label>
                      <select
                        id="saturday-recess-after"
                        value={
                          satRecessAfter >= 1 && satRecessAfter < Math.max(2, satPeriods)
                            ? satRecessAfter
                            : Math.max(1, satPeriods - 1)
                        }
                        disabled={!isSatActive || flags.syncSaturdayRecess || !satRecessEnabled || satPeriods <= 1}
                        onChange={(e) => handleRecessPeriodChange('SATURDAY', parseInt(e.target.value, 10) || 1)}
                        className={`timings-select timings-select--period ${satRecessError ? 'is-invalid' : ''}`}
                      >
                        {Array.from({ length: Math.max(1, satPeriods - 1) }, (_, i) => i + 1).map((num) => (
                          <option key={num} value={num}>
                            Period {num}
                          </option>
                        ))}
                      </select>
                    </div>

                    <div className="recess-control-pair">
                      <label htmlFor="saturday-recess-duration">Duration</label>
                      <div className="timings-inline-group">
                        <input
                          id="saturday-recess-duration"
                          type="number"
                          min={5}
                          max={90}
                          disabled={!isSatActive || flags.syncSaturdayRecess || !satRecessEnabled || satPeriods <= 1}
                          value={satRecessDuration}
                          onChange={(e) => handleRecessDurationChange('SATURDAY', parseInt(e.target.value, 10) || 20)}
                          className="timings-input timings-input--num"
                        />
                        <span className="timings-unit">min</span>
                      </div>
                    </div>
                  </div>

                  <div className="sat-schedule-layout__summary">
                    {!isSatActive
                      ? 'Saturday is off.'
                      : satPeriods <= 1
                      ? 'Single-period session (recess disabled).'
                      : satRecessEnabled
                      ? `Recess after Period ${satRecessAfter} (${satRecessDuration} min; valid range: 1–${satPeriods - 1}).`
                      : `Continuous ${satPeriods}-period session (no recess).`}
                  </div>
                </div>

                {(satPeriodError || satRecessError) && (
                  <span className="timings-field__error">{satPeriodError || satRecessError}</span>
                )}
              </div>
            </div>

            {/* Card 2: School Start Times & Period Durations */}
            <div className="rules-card">
              <div className="rules-card__header">
                <div>
                  <h2 className="rules-card__title">
                    <Clock size={18} className="text-brand" /> School Start Times &amp; Period Durations
                  </h2>
                  <p className="rules-card__subtitle">
                    Set morning opening bell times and standard period length. Individual clock times below update automatically.
                  </p>
                </div>
              </div>

              <div className="timings-control-grid">
                <div className="timings-field">
                  <label className="timings-field__label" htmlFor="weekday-start-time">
                    Monday–Friday Start Time
                  </label>
                  <input
                    id="weekday-start-time"
                    type="time"
                    value={model.bellSchedule.schoolStartTime || '07:10'}
                    onChange={(e) => {
                      setModel({
                        ...model,
                        bellSchedule: {
                          ...model.bellSchedule,
                          schoolStartTime: e.target.value,
                        },
                      });
                      setIsDirty(true);
                    }}
                    className="timings-input timings-input--time"
                  />
                  <span className="timings-field__hint">Opening bell time (SIES default 07:10 AM).</span>
                </div>

                <div className="timings-field">
                  <label className="timings-field__label" htmlFor="saturday-start-time">
                    Saturday Start Time
                  </label>
                  <input
                    id="saturday-start-time"
                    type="time"
                    value={model.bellSchedule.saturdayStartTime || '07:30'}
                    onChange={(e) => {
                      setModel({
                        ...model,
                        bellSchedule: {
                          ...model.bellSchedule,
                          saturdayStartTime: e.target.value,
                        },
                      });
                      setIsDirty(true);
                    }}
                    className="timings-input timings-input--time"
                  />
                  <span className="timings-field__hint">Saturday opening bell (SIES default 07:30 AM).</span>
                </div>

                <div className="timings-field">
                  <label className="timings-field__label" htmlFor="standard-period-duration">
                    Standard Period Duration
                  </label>
                  <div className="timings-inline-group">
                    <input
                      id="standard-period-duration"
                      type="number"
                      min={15}
                      max={120}
                      value={model.bellSchedule.defaultPeriodDuration || 35}
                      onChange={(e) => {
                        const dur = parseInt(e.target.value, 10) || 35;
                        setModel({
                          ...model,
                          bellSchedule: {
                            ...model.bellSchedule,
                            defaultPeriodDuration: dur,
                          },
                        });
                        setIsDirty(true);
                      }}
                      className="timings-input timings-input--num"
                    />
                    <span className="timings-unit">minutes</span>
                  </div>
                  <span className="timings-field__hint">Base length for standard lectures (35 mins).</span>
                </div>

                <div className="timings-field">
                  <label className="timings-field__label" htmlFor="default-recess-duration">
                    Default Recess Duration
                  </label>
                  <div className="timings-inline-group">
                    <input
                      id="default-recess-duration"
                      type="number"
                      min={5}
                      max={90}
                      value={model.bellSchedule.recessDuration || 20}
                      onChange={(e) => {
                        const dur = Math.max(5, Math.min(90, parseInt(e.target.value, 10) || 20));
                        const flags = getSyncFlags(model.bellSchedule);
                        if (flags.syncWeekdayRecess) {
                          handleRecessDurationChange('MONDAY', dur);
                        } else {
                          setModel({
                            ...model,
                            bellSchedule: {
                              ...model.bellSchedule,
                              recessDuration: dur,
                            },
                          });
                          setIsDirty(true);
                        }
                      }}
                      className="timings-input timings-input--num"
                    />
                    <span className="timings-unit">minutes</span>
                  </div>
                  <span className="timings-field__hint">
                    {getSyncFlags(model.bellSchedule).syncWeekdayRecess
                      ? 'Synced with Monday–Friday recess duration.'
                      : 'Fallback default only; independent weekday durations stay unchanged.'}
                  </span>
                </div>
              </div>

              {/* Interactive Timeline Preview */}
              <div className="timings-preview-block">
                <div className="timings-preview-head">
                  <span className="timings-preview-title">
                    Timeline Preview ({previewDay === 'SATURDAY' ? 'Saturday Schedule' : 'Weekday (Mon–Fri) Schedule'})
                  </span>
                  <div style={{ display: 'flex', gap: '0.35rem' }}>
                    <Button
                      variant={previewDay === 'MONDAY' ? 'primary' : 'outline'}
                      size="sm"
                      onClick={() => setPreviewDay('MONDAY')}
                    >
                      Weekday (Mon–Fri)
                    </Button>
                    {isSatActive && (
                      <Button
                        variant={previewDay === 'SATURDAY' ? 'primary' : 'outline'}
                        size="sm"
                        onClick={() => setPreviewDay('SATURDAY')}
                      >
                        Saturday
                      </Button>
                    )}
                  </div>
                </div>
                <div className="timeline-strip">
                  {timelinePreview.map((slot, i) => (
                    <div
                      key={i}
                      className={`timeline-slot ${slot.type !== 'period' ? 'is-recess' : ''}`}
                    >
                      <span className="timeline-slot__num">{slot.label}</span>
                      <span className="timeline-slot__time">{slot.time}</span>
                      <span className="timeline-slot__dur">{slot.dur}</span>
                    </div>
                  ))}
                </div>
              </div>

              {/* Advanced Overrides Disclosure */}
              <details className="rules-disclosure">
                <summary>
                  <Info size={15} /> Advanced Overrides (Assembly &amp; Homeroom Duration)
                </summary>
                <div className="rules-disclosure__content">
                  <div className="timings-field">
                    <label className="timings-field__label" htmlFor="p1-override-duration">
                      Period 1 Assembly / Homeroom Duration Override
                    </label>
                    <div className="timings-inline-group">
                      <input
                        id="p1-override-duration"
                        type="number"
                        min={15}
                        max={90}
                        value={
                          model.bellSchedule.periodDurationOverrides?.['1'] ??
                          (model.bellSchedule.defaultPeriodDuration === 35 ? 40 : model.bellSchedule.defaultPeriodDuration || 35)
                        }
                        onChange={(e) => {
                          const dur = parseInt(e.target.value, 10) || 40;
                          const nextOverrides = { ...(model.bellSchedule.periodDurationOverrides || {}) };
                          nextOverrides['1'] = dur;
                          setModel({
                            ...model,
                            bellSchedule: {
                              ...model.bellSchedule,
                              periodDurationOverrides: nextOverrides,
                            },
                          });
                          setIsDirty(true);
                        }}
                        className="timings-input timings-input--num"
                      />
                      <span className="timings-unit">minutes (Period 1)</span>
                    </div>
                    <span className="timings-field__hint">
                      Morning assembly / prayer / roll call typically requires 40 minutes at SIES.
                    </span>
                  </div>
                </div>
              </details>
            </div>
          </div>
        );
      })()}

      {/* =========================================================================
          TAB 2: HARD CONSTRAINTS (H1–H13)
          ========================================================================= */}
      {activeTab === 'hard' && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: '1.25rem' }}>
          <div className="rules-card">
            <div className="rules-card__header">
              <div>
                <h2 className="rules-card__title">
                  <Shield size={18} className="text-jade" />{' '}
                  Mandatory School Rules (H1–H13)
                </h2>
                <p className="rules-card__subtitle">
                  These rules prevent teacher clashes, protect lab capacity, enforce daily theory limits (1–5 weekly → max 1/day, 6+ weekly → max 2/day), synchronize standard-wide activities, split repeated daily lectures across recess, and ensure every class receives all planned weekly periods. Core rules (H3, H4, H9) stay locked on.
                </p>
              </div>
              <Badge variant={activeHardCount === 13 ? 'jade' : 'gold'} size="md">
                {activeHardCount} of 13 Active
              </Badge>
            </div>

            <div className="rules-constraints-grid">
              {['H1', 'H2', 'H3', 'H4', 'H5', 'H6', 'H7', 'H8', 'H9', 'H10', 'H11', 'H12', 'H13'].map((id) => {
                const c = currentConstraints.hardConstraints[id];
                if (!c) return null;
                const isMandatory = Boolean(c.mandatory);
                const isEnabled = isMandatory ? true : Boolean(c.enabled);
                const ruleCopy = getHardRuleCopy(id, c.name, c.description);

                return (
                  <div
                    key={id}
                    className={`rule-card ${isMandatory ? 'is-mandatory' : ''} ${!isEnabled ? 'is-disabled' : ''}`}
                  >
                    <div>
                      <div className="rule-card__top">
                        <div className="rule-card__title-row">
                          <span className="rule-card__id-badge">{c.id}</span>
                          <h4 className="rule-card__name">{ruleCopy.title}</h4>
                        </div>

                        {isMandatory ? (
                          <span className="rule-card__locked-tag" title="Mandatory rule required for schedule integrity">
                            <Lock size={11} /> Mandatory
                          </span>
                        ) : (
                          <label className="sies-toggle-label" title={isEnabled ? 'Click to disable' : 'Click to enable'}>
                            <input
                              type="checkbox"
                              checked={isEnabled}
                              onChange={() => handleToggleHardConstraint(id)}
                            />
                            <span className="sies-toggle-track" />
                          </label>
                        )}
                      </div>

                      <p className="rule-card__desc">{ruleCopy.description}</p>
                    </div>

                    {/* Numerical Parameters for Configurable Constraints */}
                    {id === 'H2' && isEnabled && (
                      <div className="rule-card__param-box">
                        <div className="rule-card__param-row">
                          <span>Max Continuous Lectures:</span>
                          <input
                            type="number"
                            min={1}
                            max={4}
                            value={c.maxContinuousLectures ?? 2}
                            onChange={(e) =>
                              handleHardParamChange('H2', 'maxContinuousLectures', parseInt(e.target.value, 10) || 2)
                            }
                            className="rule-card__param-input"
                          />
                        </div>
                        <span style={{ fontSize: '0.72rem', color: 'var(--color-text-secondary)' }}>
                          Standard workload: max <strong>{c.maxContinuousLectures ?? 2}</strong> back-to-back lectures.
                        </span>
                      </div>
                    )}

                    {id === 'H5' && isEnabled && (
                      <div className="rule-card__param-box">
                        <div className="rule-card__param-row">
                          <span>Max Simultaneous Lab Classes:</span>
                          <input
                            type="number"
                            min={1}
                            max={5}
                            value={c.maxConcurrentLabClasses ?? 1}
                            onChange={(e) =>
                              handleHardParamChange('H5', 'maxConcurrentLabClasses', parseInt(e.target.value, 10) || 1)
                            }
                            className="rule-card__param-input"
                          />
                        </div>
                        <span style={{ fontSize: '0.72rem', color: 'var(--color-text-secondary)' }}>
                          Enforces dedicated single computer lab exclusivity across Standards 5 to 10.
                        </span>
                      </div>
                    )}

                    {id === 'H6' && isEnabled && (
                      <div className="rule-card__param-box">
                        <div className="rule-card__param-row">
                          <span>Prohibited PE Period:</span>
                          <select
                            value={c.prohibitedPeriod ?? 1}
                            onChange={(e) =>
                              handleHardParamChange('H6', 'prohibitedPeriod', parseInt(e.target.value, 10) || 1)
                            }
                            className="setup-select"
                            style={{ width: '100px', padding: '0.3rem 0.5rem', fontSize: '0.78rem' }}
                          >
                            <option value={1}>Period 1</option>
                            <option value={2}>Period 2</option>
                            <option value={3}>Period 3</option>
                          </select>
                        </div>
                        <span style={{ fontSize: '0.72rem', color: 'var(--color-text-secondary)' }}>
                          Physical education sessions will not be scheduled in Period {c.prohibitedPeriod ?? 1}.
                        </span>
                      </div>
                    )}

                    {id === 'H8' && isEnabled && (
                      <div className="rule-card__param-box">
                        <div className="rule-card__param-row">
                          <span>Max Activity Periods / Day:</span>
                          <input
                            type="number"
                            min={1}
                            max={4}
                            value={c.maxActivityPeriodsPerDay ?? 2}
                            onChange={(e) =>
                              handleHardParamChange('H8', 'maxActivityPeriodsPerDay', parseInt(e.target.value, 10) || 2)
                            }
                            className="rule-card__param-input"
                          />
                        </div>
                        <span style={{ fontSize: '0.72rem', color: 'var(--color-text-secondary)' }}>
                          Caps non-academic subjects (Drawing, Craft, PE, Library) per division per day.
                        </span>
                      </div>
                    )}
                  </div>
                );
              })}
            </div>
          </div>
        </div>
      )}

      {/* =========================================================================
          TAB 3: SOFT CONSTRAINTS (S1–S9)
          ========================================================================= */}
      {activeTab === 'soft' && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: '1.25rem' }}>
          <div className="rules-card">
            <div className="rules-card__header">
              <div>
                <h2 className="rules-card__title">
                  <SlidersHorizontal size={18} className="text-brand" />{' '}
                  Scheduling Preferences (S1–S9)
                </h2>
                <p className="rules-card__subtitle">
                  Preferences guide how the timetable generation engine optimizes subject spacing, language separation, consecutive regular lectures, and teacher daily balance once all mandatory rules are met.
                </p>
              </div>
              <Badge variant={activeSoftCount > 0 ? 'jade' : 'neutral'} size="md">
                {activeSoftCount} of 9 Active
              </Badge>
            </div>

            <div className="validation-alert-banner is-pass" style={{ marginBottom: '0.85rem' }}>
              <div className="validation-alert-banner__icon">
                <Info size={18} className="text-jade" />
              </div>
              <div className="validation-alert-banner__content">
                <strong>Preference States Explained — Active &amp; Inactive</strong>
                <p style={{ margin: '0.25rem 0 0', fontSize: '0.78rem' }}>
                  All nine scheduling preferences (<strong>S1–S9</strong>) are evaluated by the timetable engine.{' '}
                  <strong>Active</strong> preferences directly guide generation and repair by their priority weight (and <strong>S7</strong> can optionally be enforced as a strict hard rule).{' '}
                  <strong>Inactive</strong> preferences are turned off and have zero solver influence. Configure language subjects for <strong>S6</strong> and <strong>S8</strong> under School Setup → Subjects.
                </p>
              </div>
            </div>

            <div className="rules-constraints-grid">
              {['S1', 'S2', 'S3', 'S4', 'S5', 'S6', 'S7', 'S8', 'S9'].map((id) => {
                const c = currentConstraints.softConstraints[id];
                if (!c) return null;
                const implemented = isImplementedSoftObjective(c);
                const objState = resolveSoftObjectiveState(c);
                const isEnabled = objState === 'ACTIVE';

                const softCopy = getSoftRuleCopy(id, c.name, c.description);
                return (
                  <div
                    key={id}
                    className={`rule-card ${!isEnabled ? 'is-disabled' : ''}`}
                    data-testid={`soft-objective-card-${id}`}
                  >
                    <div>
                      <div className="rule-card__top">
                        <div className="rule-card__title-row">
                          <span className="rule-card__id-badge is-soft">{c.id}</span>
                          <h4 className="rule-card__name">{softCopy.title}</h4>
                          <Badge
                            variant={
                              objState === 'ACTIVE'
                                ? 'jade'
                                : objState === 'INACTIVE'
                                ? 'neutral'
                                : 'gold'
                            }
                            size="sm"
                          >
                            {objState === 'ACTIVE'
                              ? 'Active'
                              : objState === 'INACTIVE'
                              ? 'Inactive'
                              : 'Not Evaluated'}
                          </Badge>
                        </div>

                        <label
                          className="sies-toggle-label"
                          title={
                            !implemented
                              ? 'Not Evaluated: unavailable due to unresolved specification conflict'
                              : isEnabled
                              ? 'Turn preference off (Inactive)'
                              : 'Turn preference on (Active)'
                          }
                        >
                          <input
                            type="checkbox"
                            checked={isEnabled}
                            disabled={!implemented}
                            onChange={() => implemented && handleToggleSoftConstraint(id)}
                          />
                          <span className="sies-toggle-track" />
                        </label>
                      </div>

                      <p className="rule-card__desc">{softCopy.description}</p>
                      {!implemented && (
                        <div
                          style={{
                            marginTop: '0.5rem',
                            padding: '0.45rem 0.65rem',
                            borderRadius: 'var(--radius-sm)',
                            background: 'var(--color-gold-subtle)',
                            border: '1px solid var(--color-gold-border)',
                            fontSize: '0.73rem',
                            color: 'var(--color-text-primary)',
                            lineHeight: 1.4,
                          }}
                        >
                          <strong>Not Evaluated (0 Influence):</strong>{' '}
                          {c.specConflictNote ?? softCopy.inactiveNote ?? 'Not implemented in the timetable engine.'}
                        </div>
                      )}
                    </div>

                    <div className="rule-card__param-box">
                      <div className="rule-card__param-row">
                        <span>Priority Weight:</span>
                        <div style={{ display: 'flex', alignItems: 'center', gap: '0.4rem' }}>
                          <input
                            type="number"
                            min={0}
                            max={500}
                            step={5}
                            value={implemented ? c.weight : 0}
                            disabled={!implemented}
                            onChange={(e) =>
                              implemented && handleSoftWeightChange(id, parseInt(e.target.value, 10) || 0)
                            }
                            className="rule-card__param-input"
                          />
                          <span className="rule-card__weight-pill">
                            {!implemented
                              ? 'N/A'
                              : !isEnabled
                              ? 'Off'
                              : c.weight >= 100
                              ? 'High'
                              : c.weight >= 50
                              ? 'Med'
                              : 'Low'}
                          </span>
                        </div>
                      </div>

                      <input
                        type="range"
                        min={0}
                        max={300}
                        step={5}
                        value={implemented ? c.weight : 0}
                        disabled={!implemented}
                        onChange={(e) =>
                          implemented && handleSoftWeightChange(id, parseInt(e.target.value, 10) || 0)
                        }
                        style={{ width: '100%', accentColor: 'var(--color-brand)', opacity: implemented ? 1 : 0.45 }}
                      />

                      <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: '0.72rem', color: 'var(--color-text-secondary)' }}>
                        <span>{implemented ? `School Default: ${c.defaultWeight}` : 'Priority Controls Locked'}</span>
                        <span>
                          {!implemented
                            ? 'Not Evaluated (No Solver Effect)'
                            : id === 'S7' && c.mode === 'HARD'
                            ? 'Strict Hard Rule (Always Enforced)'
                            : isEnabled
                            ? 'Active in Generation'
                            : 'Inactive (Excluded from Optimization)'}
                        </span>
                      </div>

                      {id === 'S7' && (
                        <div className="rule-card__param-row" style={{ marginTop: '0.55rem', paddingTop: '0.55rem', borderTop: '1px solid var(--surface-border-subtle)' }}>
                          <span>Enforcement Mode:</span>
                          <select
                            id="s7-enforcement-mode"
                            value={c.mode ?? (isEnabled ? 'SOFT' : 'OFF')}
                            onChange={(e) =>
                              handleSoftExtraChange('S7', {
                                mode: e.target.value as 'OFF' | 'SOFT' | 'HARD',
                              })
                            }
                            className="setup-select"
                            style={{ width: '165px', padding: '0.3rem 0.5rem', fontSize: '0.78rem' }}
                          >
                            <option value="OFF">Off (Allow)</option>
                            <option value="SOFT">Preferred (Soft)</option>
                            <option value="HARD">Strict (Hard Rule)</option>
                          </select>
                        </div>
                      )}

                      {id === 'S8' && isEnabled && (
                        <div style={{ marginTop: '0.55rem', paddingTop: '0.55rem', borderTop: '1px solid var(--surface-border-subtle)', display: 'flex', flexDirection: 'column', gap: '0.45rem' }}>
                          <label style={{ display: 'flex', alignItems: 'center', gap: '0.45rem', fontSize: '0.76rem', color: 'var(--color-text-primary)', cursor: 'pointer' }}>
                            <input
                              type="checkbox"
                              checked={c.avoidConsecutiveLanguages !== false}
                              onChange={(e) =>
                                handleSoftExtraChange('S8', { avoidConsecutiveLanguages: e.target.checked })
                              }
                            />
                            <span>Avoid consecutive language periods</span>
                          </label>
                          <div className="rule-card__param-row">
                            <span>Languages/day before penalty:</span>
                            <input
                              id="s8-max-languages-per-day"
                              type="number"
                              min={1}
                              max={6}
                              value={c.maxLanguagesPerDaySoft ?? 2}
                              onChange={(e) =>
                                handleSoftExtraChange('S8', {
                                  maxLanguagesPerDaySoft: Math.max(1, Math.min(6, parseInt(e.target.value, 10) || 2)),
                                })
                              }
                              className="rule-card__param-input"
                            />
                          </div>
                        </div>
                      )}
                    </div>
                  </div>
                );
              })}
            </div>

            <details className="rules-disclosure">
              <summary>
                <Info size={15} /> Technical Details: Objective Optimization Hierarchy &amp; Weight Scaling
              </summary>
              <div className="rules-disclosure__content">
                <p style={{ margin: 0, fontSize: '0.78rem', color: 'var(--color-text-secondary)', lineHeight: 1.5 }}>
                  All nine soft objectives (<strong>S1–S9</strong>) enter the CP-SAT minimization objective directly with their configured integer weights (<code>0–500</code>) and are independently verified 1:1 by <code>ScheduleValidator</code> and <code>AdaptiveRepairSolver</code>: weekly subject spread (<strong>S1</strong>), 2-period non-consecutive days (<strong>S2</strong>), 3+ repeated-lecture spacing (<strong>S3</strong>), teacher daily workload balance (<strong>S4</strong>), teacher idle gap minimization (<strong>S5</strong>), heavy academic sequencing variety (<strong>S6</strong>), same-subject consecutive periods with optional hard mode (<strong>S7</strong>), configurable language subject distribution (<strong>S8</strong>), and full-week daily coverage for frequent subjects (<strong>S9</strong>). Setting weight to <code>0</code> or toggling a preference to <strong>Inactive</strong> omits its objective terms and penalty calculation cleanly.
                </p>
              </div>
            </details>
          </div>
        </div>
      )}

      {/* =========================================================================
          TAB 4: STANDARD-WIDE SYNCHRONIZED ACTIVITIES (H13)
          ========================================================================= */}
      {activeTab === 'activities' && (
        <SynchronizedActivitiesPanel
          model={model}
          disabled={isSaving}
          onChangeActivities={(next: SynchronizedActivityDto[]) => {
            setModel({ ...model, synchronizedActivities: next });
            setIsDirty(true);
          }}
        />
      )}

      {/* Persistent Bottom Action Bar */}
      <div className="rules-footer-bar">
        <div className="rules-footer-bar__status">
          <span>
            Rules summary: <strong>{activeHardCount}/13 mandatory rules on</strong> •{' '}
            <strong>{activeSoftCount}/9 preferences active</strong> •{' '}
            <strong>{model.synchronizedActivities?.length ?? 0} synchronized activities</strong>
          </span>
          {isDirty && (
            <Badge variant="gold" size="sm" icon={<AlertTriangle size={12} />}>
              Unsaved Changes
            </Badge>
          )}
        </div>

        <div style={{ display: 'flex', gap: '0.75rem' }}>
          <Button variant="secondary" size="sm" onClick={handleResetConstraints} disabled={isSaving}>
            <RotateCcw size={14} /> Reset
          </Button>

          <Button variant="primary" size="sm" onClick={handleSaveModel} isLoading={isSaving}>
            <Save size={14} /> Save Rules
          </Button>

          {onNavigateToGenerate && (
            <Button variant="secondary" size="sm" onClick={handleProceedToGenerate} rightIcon={<ArrowRight size={14} />}>
              Proceed to Generate
            </Button>
          )}
        </div>
      </div>

      {/* Synchronization Confirmation Modal */}
      {syncModal && model && (() => {
        const bell = model.bellSchedule;
        const activeWds = WEEKDAYS.filter((d) => bell.days.includes(d));
        const impact = describeSyncImpact(bell, syncModal.kind, syncModal.sourceDay);
        const modalTitle =
          syncModal.kind === 'weekdayLectures'
            ? 'Enable Same Number of Lectures (Monday–Friday)'
            : syncModal.kind === 'weekdayRecess'
            ? 'Enable Same Recess Configuration (Monday–Friday)'
            : syncModal.kind === 'saturdayLectures'
            ? 'Link Saturday Lecture Count to Weekdays'
            : 'Link Saturday Recess Configuration to Weekdays';
        const isLectureKind = syncModal.kind === 'weekdayLectures' || syncModal.kind === 'saturdayLectures';

        return (
          <Modal
            isOpen={true}
            onClose={() => setSyncModal(null)}
            title={modalTitle}
            description="Choose which existing active weekday should become the shared configuration source. Existing differing values will only be updated after you confirm."
            size="md"
            footer={
              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: '0.65rem' }}>
                <Button variant="secondary" size="sm" onClick={() => setSyncModal(null)}>
                  Cancel
                </Button>
                <Button variant="primary" size="sm" onClick={handleConfirmSyncModal}>
                  Apply &amp; Enable Sync
                </Button>
              </div>
            }
          >
            <div className="sync-modal-body">
              <div className="timings-field">
                <label className="timings-field__label" htmlFor="sync-source-day-select">
                  Reference Source Weekday
                </label>
                <select
                  id="sync-source-day-select"
                  className="timings-select"
                  value={syncModal.sourceDay}
                  onChange={(e) => setSyncModal({ kind: syncModal.kind, sourceDay: e.target.value })}
                >
                  {activeWds.map((wd) => (
                    <option key={wd} value={wd}>
                      {formatDayLabel(wd)} —{' '}
                      {isLectureKind ? formatLectureSummary(bell, wd) : formatRecessSummary(bell, wd)}
                    </option>
                  ))}
                </select>
                <span className="timings-field__hint">
                  Selected source: <strong>{impact.sourceSummary}</strong>
                </span>
              </div>

              <div className="sync-modal-impact">
                <div className="sync-modal-impact__head">
                  <span>Days Affected</span>
                  <span>{impact.anyChange ? 'Existing values will be overwritten' : 'All target days already match'}</span>
                </div>
                <div className="sync-modal-impact__list">
                  {impact.targets.map((t) => (
                    <div key={t.day} className={`sync-modal-impact__row ${t.willChange ? 'will-change' : ''}`}>
                      <strong>{t.label}</strong>
                      <span>
                        {t.willChange ? `${t.currentSummary} → ${t.nextSummary}` : `${t.currentSummary} (unchanged)`}
                      </span>
                    </div>
                  ))}
                </div>
              </div>
            </div>
          </Modal>
        );
      })()}
    </div>
  );
};

export default TimetableRulesView;
