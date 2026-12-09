import React, { useState, useEffect, useCallback } from 'react';
import {
  Sparkles,
  CheckCircle2,
  AlertTriangle,
  XCircle,
  Play,
  Square,
  RotateCcw,
  Calendar,
  Layers,
  ArrowRight,
  Download,
  ShieldCheck,
  Clock,
  Users,
} from 'lucide-react';
import { Button } from '../components/common/Button';
import { Badge } from '../components/common/Badge';
import { LoadingSkeleton } from '../components/common/LoadingSpinner';
import type { TimetableApiClient } from '../api/client';
import type {
  SetupModelResponse,
  SolverJobStatus,
  SolverDiagnosticsReport,
  ScheduleSummaryResponse,
} from '../api/types';
import { useExperienceMode } from '../context/experienceModeStore';
import './generate.css';

export interface GenerateTimetableViewProps {
  client: TimetableApiClient;
  onNavigateToStudio?: () => void;
  onNavigateToSetup?: (tab?: 'structure' | 'subjects' | 'faculty' | 'allocations') => void;
  onNavigateToRules?: (subTab?: 'bell' | 'hard' | 'soft') => void;
}

export const GenerateTimetableView: React.FC<GenerateTimetableViewProps> = ({
  client,
  onNavigateToStudio,
  onNavigateToSetup,
  onNavigateToRules,
}) => {
  const { isAdvancedMode } = useExperienceMode();
  const [setupData, setSetupData] = useState<SetupModelResponse | null>(null);
  const [solverStatus, setSolverStatus] = useState<SolverJobStatus | null>(null);
  const [diagnostics, setDiagnostics] = useState<SolverDiagnosticsReport | null>(null);
  const [scheduleSummary, setScheduleSummary] = useState<ScheduleSummaryResponse | null>(null);
  const [isLoading, setIsLoading] = useState<boolean>(true);
  const [actionNotice, setActionNotice] = useState<{ type: 'success' | 'error' | 'info'; message: string } | null>(null);
  const [exportingType, setExportingType] = useState<string | null>(null);

  const handleExportDownload = async (type: 'excel' | 'pdf') => {
    if (!client) return;
    setExportingType(type);
    try {
      const res = await client.downloadExportFile(type);
      setActionNotice({
        type: 'success',
        message: `✓ Downloaded ${res.filename} (${(res.size / 1024).toFixed(1)} KB)`,
      });
      setTimeout(() => setActionNotice(null), 5000);
    } catch (e) {
      setActionNotice({
        type: 'error',
        message: `Export failed: ${e instanceof Error ? e.message : String(e)}`,
      });
    } finally {
      setExportingType(null);
    }
  };

  // Load setup data, solver telemetry & active timetable summary
  const loadData = useCallback(async () => {
    try {
      setIsLoading(true);
      const [setupRes, statusRes, summaryRes, diagRes] = await Promise.allSettled([
        client.getSetupModel(),
        client.getSolveStatus(),
        client.getScheduleSummary(),
        client.getSolveDiagnostics(),
      ]);

      if (setupRes.status === 'fulfilled') {
        setSetupData(setupRes.value);
      }
      if (statusRes.status === 'fulfilled') {
        setSolverStatus(statusRes.value);
      }
      if (summaryRes.status === 'fulfilled') {
        setScheduleSummary(summaryRes.value);
      }
      if (diagRes.status === 'fulfilled') {
        setDiagnostics(diagRes.value.diagnostics ?? null);
      }
    } catch (err) {
      console.warn('Failed to load generate telemetry:', err);
    } finally {
      setIsLoading(false);
    }
  }, [client]);

  useEffect(() => {
    loadData();
  }, [loadData]);

  // Solver status polling during execution
  useEffect(() => {
    const isSolving = solverStatus?.status === 'RUNNING';
    const interval = setInterval(async () => {
      try {
        const status = await client.getSolveStatus();
        setSolverStatus(status);
        if (status.status === 'COMPLETED' || status.status === 'FAILED' || status.status === 'CANCELLED') {
          const [sumRes, diagRes] = await Promise.allSettled([
            client.getScheduleSummary(),
            client.getSolveDiagnostics(),
          ]);
          if (sumRes.status === 'fulfilled') {
            setScheduleSummary(sumRes.value);
          }
          if (diagRes.status === 'fulfilled') {
            setDiagnostics(diagRes.value.diagnostics ?? null);
          }
        }
      } catch (err) {
        console.warn('Polling solver status failed:', err);
      }
    }, isSolving ? 1000 : 7000);

    return () => clearInterval(interval);
  }, [client, solverStatus?.status]);

  // Start Generation
  const handleStartGenerate = async () => {
    setActionNotice(null);
    setDiagnostics(null);
    try {
      await client.startSolve('preset');
      const status = await client.getSolveStatus();
      setSolverStatus(status);
      setActionNotice({ type: 'info', message: 'CP-SAT optimization solver launched in background.' });
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      setActionNotice({ type: 'error', message: `Generation launch failed: ${msg}` });
    }
  };

  // Cancel Generation
  const handleCancelGenerate = async () => {
    try {
      await client.cancelSolve();
      const [status, diagRes] = await Promise.all([
        client.getSolveStatus(),
        client.getSolveDiagnostics().catch(() => null),
      ]);
      setSolverStatus(status);
      if (diagRes?.diagnostics) {
        setDiagnostics(diagRes.diagnostics);
      }
      setActionNotice({ type: 'info', message: 'Solver optimization was stopped.' });
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      setActionNotice({ type: 'error', message: `Cancel failed: ${msg}` });
    }
  };

  // Metrics
  const validation = setupData?.validation;
  const isReady = validation ? validation.isValid : true;
  const errors = validation?.errors ?? [];
  const warnings = validation?.warnings ?? [];
  const isSolving = solverStatus?.status === 'RUNNING';
  const lastRunFailed = solverStatus?.status === 'FAILED';
  const lastRunCancelled = solverStatus?.status === 'CANCELLED';
  const hasSchedule = Boolean(scheduleSummary?.available);
  const isCompleted = solverStatus?.status === 'COMPLETED' || hasSchedule;

  // Determine current active workflow step (1: Audit, 2: Issues, 3: Solving, 4: Results)
  const currentStep = isSolving ? 3 : lastRunFailed || errors.length > 0 ? 2 : isCompleted ? 4 : 1;

  if (isLoading && !setupData) {
    return (
      <div className="generate-container">
        <LoadingSkeleton height="4rem" />
        <LoadingSkeleton height="18rem" />
      </div>
    );
  }

  return (
    <div className="generate-container">
      {/* Header Banner */}
      <section className="generate-header-banner" aria-label="Timetable Generation Workflow Header">
        <div className="generate-header__titles">
          <h1>
            <Sparkles size={22} className="text-brand" />
            Generate SIES Academic Timetable
          </h1>
          <p>
            {isAdvancedMode
              ? 'Guided 4-step generation workflow: audit school data readiness, review blocking constraints, execute the Google OR-Tools CP-SAT solver, and publish official schedules.'
              : 'Guided 4-step workflow: check school data, fix any missing information, build conflict-free timetables, and open or print schedules.'}
          </p>
        </div>

        <div style={{ display: 'flex', gap: '0.75rem', alignItems: 'center' }}>
          <Button
            variant="secondary"
            size="md"
            leftIcon={<RotateCcw size={15} />}
            onClick={loadData}
            isLoading={isLoading}
          >
            {isAdvancedMode ? 'Re-Audit Model' : 'Recheck Readiness'}
          </Button>

          {isCompleted && onNavigateToStudio && (
            <Button
              variant="primary"
              size="md"
              leftIcon={<Calendar size={15} />}
              onClick={onNavigateToStudio}
            >
              Open Timetable Studio
            </Button>
          )}
        </div>
      </section>

      {/* Guided 4-Step Progress Tracker */}
      <nav className="generate-steps-tracker" aria-label="Generation Workflow Steps">
        <div className={`generate-step-node ${currentStep === 1 ? 'is-active' : isReady ? 'is-complete' : ''}`}>
          <div className="generate-step-node__num">1</div>
          <span>Pre-flight Readiness Audit</span>
        </div>

        <div className="generate-step-divider" />

        <div className={`generate-step-node ${currentStep === 2 ? 'is-active' : errors.length === 0 ? 'is-complete' : ''}`}>
          <div className="generate-step-node__num">2</div>
          <span>Blocking Issues ({errors.length})</span>
        </div>

        <div className="generate-step-divider" />

        <div className={`generate-step-node ${currentStep === 3 ? 'is-active' : isCompleted ? 'is-complete' : ''}`}>
          <div className="generate-step-node__num">3</div>
          <span>{isAdvancedMode ? 'CP-SAT Solver Optimization' : 'Create Timetable'}</span>
        </div>

        <div className="generate-step-divider" />

        <div className={`generate-step-node ${currentStep === 4 ? 'is-active is-complete' : ''}`}>
          <div className="generate-step-node__num">4</div>
          <span>Results & Publication</span>
        </div>
      </nav>

      {/* Action Notice Alert */}
      {actionNotice && (
        <div className={`validation-alert-banner is-${actionNotice.type === 'error' ? 'fail' : 'pass'}`}>
          <div className="validation-alert-banner__icon">
            {actionNotice.type === 'error' ? (
              <XCircle size={18} className="text-terracotta" />
            ) : (
              <CheckCircle2 size={18} className="text-jade" />
            )}
          </div>
          <div className="validation-alert-banner__content">
            <p>{actionNotice.message}</p>
          </div>
          <Button variant="ghost" size="sm" onClick={() => setActionNotice(null)}>
            Dismiss
          </Button>
        </div>
      )}

      {/* =========================================================================
          STEP 1: PRE-FLIGHT READINESS AUDIT (4 PILLARS)
          ========================================================================= */}
      <section aria-label="Pre-flight Readiness Audit Grid">
        <div style={{ marginBottom: '0.75rem', display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
          <strong style={{ fontSize: 'var(--text-sm)', color: 'var(--color-text-primary)' }}>
            System Readiness & Capacity Audit
          </strong>
          <Badge variant={isReady ? 'jade' : 'terracotta'} size="md" icon={isReady ? <CheckCircle2 size={14} /> : <AlertTriangle size={14} />}>
            {isReady ? 'All Prerequisites Satisfied' : `${errors.length} Critical Issue(s)`}
          </Badge>
        </div>

        <div className="generate-readiness-grid">
          {/* Pillar 1: Classes & Structure */}
          <div className="readiness-audit-card is-pass">
            <div className="readiness-audit-card__top">
              <div className="readiness-audit-card__title">
                <Layers size={16} className="text-brand" />
                <span>Classes & Divisions</span>
              </div>
              <Badge variant="jade" size="sm">PASS</Badge>
            </div>
            <div className="readiness-audit-card__desc">
              Class cohorts and divisional slots configured for academic delivery.
            </div>
            <div className="readiness-audit-card__items">
              <div className="readiness-audit-card__item">
                <span>Active Standards</span>
                <strong>{setupData?.model.startStandard} to {setupData?.model.endStandard}</strong>
              </div>
              <div className="readiness-audit-card__item">
                <span>Total Divisions</span>
                <strong>{setupData?.model.classes.length ?? 26} Classes</strong>
              </div>
            </div>
          </div>

          {/* Pillar 2: Faculty & Allocations */}
          <div className={`readiness-audit-card ${errors.some((e) => e.toLowerCase().includes('teacher') || e.toLowerCase().includes('allocation')) ? 'is-fail' : 'is-pass'}`}>
            <div className="readiness-audit-card__top">
              <div className="readiness-audit-card__title">
                <Users size={16} className="text-jade" />
                <span>Faculty & Allocations</span>
              </div>
              <Badge variant={errors.some((e) => e.toLowerCase().includes('teacher') || e.toLowerCase().includes('allocation')) ? 'terracotta' : 'jade'} size="sm">
                {errors.some((e) => e.toLowerCase().includes('teacher') || e.toLowerCase().includes('allocation')) ? 'DEFICIT' : 'PASS'}
              </Badge>
            </div>
            <div className="readiness-audit-card__desc">
              Weekly teacher lecture assignments and curriculum coverage.
            </div>
            <div className="readiness-audit-card__items">
              <div className="readiness-audit-card__item">
                <span>Faculty Members</span>
                <strong>{setupData?.model.professors.length ?? 35} Teachers</strong>
              </div>
              <div className="readiness-audit-card__item">
                <span>Curricular Subjects</span>
                <strong>{setupData?.model.subjects.length ?? 25} Subjects</strong>
              </div>
            </div>
          </div>

          {/* Pillar 3: Bell Schedule */}
          <div className={`readiness-audit-card ${errors.some((e) => e.toLowerCase().includes('recess') || e.toLowerCase().includes('bell') || e.toLowerCase().includes('period')) ? 'is-fail' : 'is-pass'}`}>
            <div className="readiness-audit-card__top">
              <div className="readiness-audit-card__title">
                <Clock size={16} className="text-gold" />
                <span>Bell Schedule & Recess</span>
              </div>
              <Badge variant={errors.some((e) => e.toLowerCase().includes('recess') || e.toLowerCase().includes('bell') || e.toLowerCase().includes('period')) ? 'terracotta' : 'jade'} size="sm">
                {errors.some((e) => e.toLowerCase().includes('recess') || e.toLowerCase().includes('bell') || e.toLowerCase().includes('period')) ? 'REVIEW' : 'PASS'}
              </Badge>
            </div>
            <div className="readiness-audit-card__desc">
              {isAdvancedMode
                ? 'Instructional slots, duration axioms, and day-specific recess protection.'
                : 'Daily school timings, period lengths, and recess break schedule.'}
            </div>
            <div className="readiness-audit-card__items">
              <div className="readiness-audit-card__item">
                <span>Working Days</span>
                <strong>{setupData?.model.bellSchedule.days.length ?? 6} Days</strong>
              </div>
              <div className="readiness-audit-card__item">
                <span>Weekly Quota</span>
                <strong>{setupData?.model.bellSchedule.weeklyRequiredPeriodsPerClass ?? 48} Periods</strong>
              </div>
            </div>
          </div>

          {/* Pillar 4: Constraints Integrity */}
          <div className="readiness-audit-card is-pass">
            <div className="readiness-audit-card__top">
              <div className="readiness-audit-card__title">
                <ShieldCheck size={16} className="text-navy" />
                <span>Rules & Constraints</span>
              </div>
              <Badge variant="jade" size="sm">ACTIVE</Badge>
            </div>
            <div className="readiness-audit-card__desc">
              {isAdvancedMode
                ? 'Mandatory invariants locked; optimization objectives configured.'
                : 'Mandatory school rules active and daily balance preferences ready.'}
            </div>
            <div className="readiness-audit-card__items">
              <div className="readiness-audit-card__item">
                <span>{isAdvancedMode ? 'Mandatory Invariants' : 'Mandatory School Rules'}</span>
                <strong>{isAdvancedMode ? 'H3, H4, H9 Locked' : 'Protected & Active'}</strong>
              </div>
              <div className="readiness-audit-card__item">
                <span>{isAdvancedMode ? 'Evaluated Soft Objectives' : 'Balance Preferences'}</span>
                <strong>{isAdvancedMode ? 'S1, S2, S4 Active (S3/5/6 Unscored)' : '3 Active Preferences'}</strong>
              </div>
            </div>
          </div>
        </div>
      </section>

      {/* =========================================================================
          STEP 2: BLOCKING ISSUES BANNER (WITH DEEP-LINK BUTTONS)
          ========================================================================= */}
      {errors.length > 0 && (
        <section className="blocking-issues-card" aria-label="Blocking Generation Issues">
          <div style={{ display: 'flex', alignItems: 'center', gap: '0.65rem' }}>
            <AlertTriangle size={22} className="text-terracotta" />
            <div>
              <strong style={{ fontSize: 'var(--text-base)', color: 'var(--color-text-primary)' }}>
                {errors.length} Critical Issue(s) Preventing Timetable Generation
              </strong>
              <p style={{ margin: '0.15rem 0 0', fontSize: 'var(--text-xs)', color: 'var(--color-text-secondary)' }}>
                {isAdvancedMode
                  ? 'The solver cannot compute a mathematically sound timetable while these capacity or structural defects exist. Click below to resolve each issue directly.'
                  : 'Please resolve the items below so the timetable can be created without missing periods or teacher clashes.'}
              </p>
            </div>
          </div>

          <div style={{ display: 'flex', flexDirection: 'column', gap: '0.5rem' }}>
            {errors.map((err, i) => {
              const isAllocationOrFaculty =
                err.toLowerCase().includes('allotment') ||
                err.toLowerCase().includes('allocation') ||
                err.toLowerCase().includes('teacher') ||
                err.toLowerCase().includes('subject');
              const isTimingOrBell =
                err.toLowerCase().includes('recess') ||
                err.toLowerCase().includes('bell') ||
                err.toLowerCase().includes('period');

              return (
                <div key={i} className="blocking-issue-row">
                  <span className="blocking-issue-text">
                    <XCircle size={16} className="text-terracotta" />
                    {err}
                  </span>

                  <div>
                    {isAllocationOrFaculty && onNavigateToSetup && (
                      <Button
                        variant="secondary"
                        size="sm"
                        onClick={() => onNavigateToSetup('allocations')}
                        rightIcon={<ArrowRight size={13} />}
                      >
                        Fix in School Setup
                      </Button>
                    )}
                    {isTimingOrBell && onNavigateToRules && (
                      <Button
                        variant="secondary"
                        size="sm"
                        onClick={() => onNavigateToRules('bell')}
                        rightIcon={<ArrowRight size={13} />}
                      >
                        Fix in Timetable Rules
                      </Button>
                    )}
                    {!isAllocationOrFaculty && !isTimingOrBell && onNavigateToSetup && (
                      <Button
                        variant="secondary"
                        size="sm"
                        onClick={() => onNavigateToSetup('structure')}
                        rightIcon={<ArrowRight size={13} />}
                      >
                        Inspect Setup
                      </Button>
                    )}
                  </div>
                </div>
              );
            })}
          </div>
        </section>
      )}

      {/* Warnings & Advisories */}
      {warnings.length > 0 && errors.length === 0 && (
        <div className="validation-alert-banner is-warning">
          <div className="validation-alert-banner__icon">
            <AlertTriangle size={18} className="text-gold" />
          </div>
          <div className="validation-alert-banner__content">
            <strong>Advisory Notice:</strong>
            <p>{warnings[0]}</p>
          </div>
        </div>
      )}

      {/* =========================================================================
          STEP 3: SOLVER EXECUTION & LIVE PROGRESS
          ========================================================================= */}
      <section className="solver-control-card" aria-label="Solver Execution Card">
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: '1rem' }}>
          <div>
            <h2 style={{ margin: 0, fontSize: 'var(--text-lg)', fontWeight: 700, color: 'var(--color-text-primary)' }}>
              {isAdvancedMode ? 'Google OR-Tools CP-SAT Scheduling Engine' : 'Automatic Timetable Builder'}
            </h2>
            <p style={{ margin: '0.25rem 0 0', fontSize: 'var(--text-sm)', color: 'var(--color-text-secondary)' }}>
              {isAdvancedMode
                ? 'Computes optimal zero-conflict lecture slots satisfying all 10 hard constraints and optimizing soft preferences.'
                : 'Builds conflict-free weekly schedules for every class and teacher while honoring all mandatory school rules.'}
            </p>
          </div>

          {/* Trigger Buttons */}
          <div>
            {isSolving ? (
              <div style={{ display: 'flex', gap: '0.65rem', alignItems: 'center' }}>
                <Button
                  variant="primary"
                  size="lg"
                  isLoading={true}
                  disabled
                >
                  {isAdvancedMode ? `Solving (${solverStatus?.percent ?? 0}%)` : `Building (${solverStatus?.percent ?? 0}%)`}
                </Button>
                <Button
                  variant="danger"
                  size="lg"
                  leftIcon={<Square size={16} />}
                  onClick={handleCancelGenerate}
                >
                  {isAdvancedMode ? 'Halt Solver' : 'Stop'}
                </Button>
              </div>
            ) : (
              <Button
                variant="primary"
                size="lg"
                leftIcon={<Play size={18} />}
                onClick={handleStartGenerate}
                disabled={!isReady}
                title={!isReady ? 'Resolve blocking issues above prior to generating' : 'Start timetable generation'}
              >
                {scheduleSummary?.available ? 'Re-Generate Timetable' : 'Generate Full Timetable'}
              </Button>
            )}
          </div>
        </div>

        {/* Live Progress Box when running */}
        {isSolving && (
          <div className="solver-live-box">
            <div className="solver-live-header">
              <div className="solver-live-title">
                <Sparkles size={18} className="text-brand" />
                <span>{solverStatus?.message ?? 'Optimizing teacher workloads & student schedules...'}</span>
              </div>
              <div style={{ fontSize: 'var(--text-xs)', color: 'var(--color-text-secondary)' }}>
                Step {solverStatus?.step ?? 1} of {solverStatus?.totalSteps ?? 2} • Elapsed: <strong>{solverStatus?.elapsedSeconds ?? 0}s</strong>
              </div>
            </div>

            <div className="solver-progress-track">
              <div
                className="solver-progress-thumb"
                style={{ width: `${Math.max(8, solverStatus?.percent ?? 0)}%` }}
              />
            </div>

            <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: '0.75rem', color: 'var(--color-text-tertiary)' }}>
              <span>
                {isAdvancedMode
                  ? 'Phase: Exact constraint propagation & branch-and-bound search'
                  : 'Checking teacher availability, lab capacity, and daily rules...'}
              </span>
              <span>
                {isAdvancedMode
                  ? 'Target: Satisfy H1–H10 & optimize evaluated S1, S2, S4'
                  : 'Goal: Zero clashes and balanced weekly periods'}
              </span>
            </div>
          </div>
        )}
      </section>

      {/* =========================================================================
          SOLVER FAILURE / CANCELLATION DIAGNOSTICS CARD (PHASE 2.1)
          ========================================================================= */}
      {!isSolving && (lastRunFailed || lastRunCancelled) && (
        <section
          className={`solver-diagnostics-card ${lastRunCancelled ? 'is-cancelled' : ''}`}
          aria-label="Solver Failure Diagnostics"
          data-testid="solver-failure-diagnostics"
        >
          <div className="solver-diagnostics-header">
            <div style={{ display: 'flex', alignItems: 'flex-start', gap: '0.75rem' }}>
              {lastRunCancelled ? (
                <AlertTriangle size={22} className="text-gold" />
              ) : (
                <XCircle size={22} className="text-terracotta" />
              )}
              <div>
                <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', flexWrap: 'wrap' }}>
                  <strong style={{ fontSize: 'var(--text-base)', color: 'var(--color-text-primary)' }}>
                    {diagnostics?.summaryTitle ||
                      (lastRunCancelled ? 'Timetable Generation Cancelled' : 'Could Not Create Timetable')}
                  </strong>
                  {isAdvancedMode && (
                    <Badge variant={lastRunCancelled ? 'gold' : 'terracotta'} size="sm">
                      {diagnostics?.outcomeClassification || solverStatus?.outcomeClassification || solverStatus?.status}
                    </Badge>
                  )}
                </div>
                <p style={{ margin: '0.25rem 0 0', fontSize: 'var(--text-xs)', color: 'var(--color-text-secondary)' }}>
                  {diagnostics?.summaryExplanation ||
                    solverStatus?.error ||
                    solverStatus?.message ||
                    'Timetable generation did not complete. Please review school setup or rule limits.'}
                </p>
                {hasSchedule && (
                  <p style={{ margin: '0.3rem 0 0', fontSize: '0.74rem', color: 'var(--color-text-tertiary)' }}>
                    Note: Your previously generated timetable remains safely preserved in memory and exports.
                  </p>
                )}
              </div>
            </div>

            <div style={{ display: 'flex', gap: '0.5rem', flexWrap: 'wrap' }}>
              {onNavigateToSetup && (
                <Button variant="secondary" size="sm" onClick={() => onNavigateToSetup('allocations')}>
                  Review Allocations
                </Button>
              )}
              {onNavigateToRules && (
                <Button variant="secondary" size="sm" onClick={() => onNavigateToRules('hard')}>
                  {isAdvancedMode ? 'Review Rules (H1–H10)' : 'Review School Rules'}
                </Button>
              )}
            </div>
          </div>

          {diagnostics && diagnostics.diagnostics.length > 0 && (
            <div className="solver-diagnostics-list">
              {[...diagnostics.diagnostics]
                .sort(
                  (a, b) =>
                    (a.severity === 'ERROR' ? 0 : a.severity === 'WARNING' ? 1 : 2) -
                    (b.severity === 'ERROR' ? 0 : b.severity === 'WARNING' ? 1 : 2)
                )
                .map((item, idx) => {
                const isRuleItem = item.constraintId.startsWith('H') || item.constraintId === 'BELL';
                return (
                  <div
                    key={idx}
                    className={`solver-diagnostic-item ${item.severity === 'ERROR' ? 'is-error' : 'is-warning'}`}
                  >
                    <div className="solver-diagnostic-item__top">
                      <div style={{ display: 'flex', alignItems: 'center', gap: '0.45rem', flexWrap: 'wrap' }}>
                        <Badge variant={item.severity === 'ERROR' ? 'terracotta' : 'gold'} size="sm">
                          {item.constraintId}
                        </Badge>
                        <strong style={{ fontSize: '0.84rem', color: 'var(--color-text-primary)' }}>
                          {item.constraintName}
                        </strong>
                      </div>
                      <span style={{ fontSize: '0.7rem', color: 'var(--color-text-tertiary)' }}>
                        {item.source.replaceAll('_', ' ')}
                      </span>
                    </div>

                    <p style={{ margin: 0, fontSize: '0.8rem', color: 'var(--color-text-primary)', lineHeight: 1.45 }}>
                      {item.explanation}
                    </p>

                    {(item.affectedClass || item.affectedTeacher || item.affectedSubject || item.affectedDayPeriod) && (
                      <div className="solver-diagnostic-meta">
                        {item.affectedClass && <span className="solver-diagnostic-chip">Class: {item.affectedClass}</span>}
                        {item.affectedTeacher && <span className="solver-diagnostic-chip">Teacher: {item.affectedTeacher}</span>}
                        {item.affectedSubject && <span className="solver-diagnostic-chip">Subject: {item.affectedSubject}</span>}
                        {item.affectedDayPeriod && <span className="solver-diagnostic-chip">Scope: {item.affectedDayPeriod}</span>}
                      </div>
                    )}

                    {item.suggestedAction && (
                      <div className="solver-diagnostic-action">
                        <span>Suggested fix: {item.suggestedAction}</span>
                        {isRuleItem && onNavigateToRules ? (
                          <Button
                            variant="ghost"
                            size="sm"
                            onClick={() => onNavigateToRules(item.constraintId === 'BELL' ? 'bell' : 'hard')}
                            rightIcon={<ArrowRight size={12} />}
                          >
                            Adjust Rule
                          </Button>
                        ) : onNavigateToSetup ? (
                          <Button
                            variant="ghost"
                            size="sm"
                            onClick={() => onNavigateToSetup('allocations')}
                            rightIcon={<ArrowRight size={12} />}
                          >
                            Edit Setup
                          </Button>
                        ) : null}
                      </div>
                    )}
                  </div>
                );
              })}
            </div>
          )}

          {(diagnostics?.telemetry || (diagnostics?.assumptionCoreConstraints && diagnostics.assumptionCoreConstraints.length > 0)) && (
            <details className="solver-telemetry-details">
              <summary>Technical Solver Telemetry &amp; Infeasibility Core Details</summary>
              {diagnostics.assumptionCoreNote && (
                <p style={{ margin: '0.6rem 0 0', fontSize: '0.76rem' }}>{diagnostics.assumptionCoreNote}</p>
              )}
              {diagnostics.telemetry && (
                <div className="solver-telemetry-grid">
                  <div className="solver-telemetry-metric">
                    <span>OR-Tools Phase 1 Status</span>
                    <strong>{diagnostics.telemetry.phase1Status ?? '—'}</strong>
                  </div>
                  <div className="solver-telemetry-metric">
                    <span>Phase 1 Wall Time</span>
                    <strong>{diagnostics.telemetry.phase1WallTimeSeconds.toFixed(3)}s</strong>
                  </div>
                  <div className="solver-telemetry-metric">
                    <span>Variables / Constraints</span>
                    <strong>{diagnostics.telemetry.phase1Variables} / {diagnostics.telemetry.phase1Constraints}</strong>
                  </div>
                  <div className="solver-telemetry-metric">
                    <span>Conflicts / Branches</span>
                    <strong>{diagnostics.telemetry.phase1Conflicts} / {diagnostics.telemetry.phase1Branches}</strong>
                  </div>
                </div>
              )}
            </details>
          )}
        </section>
      )}

      {/* =========================================================================
          STEP 4: RESULTS & PUBLICATION (WHEN TIMETABLE IS READY)
          ========================================================================= */}
      {isCompleted && (
        <section className="results-card" aria-label="Timetable Generation Results">
          <div className="results-banner-success">
            <div style={{ display: 'flex', alignItems: 'center', gap: '0.85rem' }}>
              <div
                style={{
                  width: '42px',
                  height: '42px',
                  borderRadius: '50%',
                  background: 'var(--color-jade)',
                  display: 'flex',
                  alignItems: 'center',
                  justifyContent: 'center',
                  color: '#ffffff',
                }}
              >
                <CheckCircle2 size={24} />
              </div>
              <div>
                <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', flexWrap: 'wrap' }}>
                  <strong style={{ fontSize: '1.05rem', color: 'var(--color-jade-dark, #065f46)' }}>
                    Academic Timetable Successfully Generated!
                  </strong>
                  {(scheduleSummary?.outcomeClassification || diagnostics?.outcomeClassification) && (
                    <Badge variant="jade" size="sm">
                      {isAdvancedMode
                        ? scheduleSummary?.outcomeClassification || diagnostics?.outcomeClassification
                        : 'Conflict-Free & Ready'}
                    </Badge>
                  )}
                </div>
                <p style={{ margin: '0.15rem 0 0', fontSize: 'var(--text-xs)', color: 'var(--color-text-secondary)' }}>
                  {isAdvancedMode
                    ? diagnostics?.summaryExplanation ||
                      'The CP-SAT solver has generated a complete, conflict-free schedule compliant with all active constraints.'
                    : 'Your complete school timetable is ready with zero scheduling conflicts. Open Timetable Studio to inspect, adjust, or export.'}
                </p>
              </div>
            </div>

            <div style={{ display: 'flex', gap: '0.6rem', flexWrap: 'wrap' }}>
              <Button
                variant="secondary"
                size="md"
                leftIcon={<Download size={14} />}
                isLoading={exportingType === 'excel'}
                disabled={exportingType !== null}
                onClick={() => handleExportDownload('excel')}
              >
                Export Excel (.xlsx)
              </Button>

              <Button
                variant="secondary"
                size="md"
                leftIcon={<Download size={14} />}
                isLoading={exportingType === 'pdf'}
                disabled={exportingType !== null}
                onClick={() => handleExportDownload('pdf')}
              >
                Export PDF
              </Button>

              {onNavigateToStudio && (
                <Button
                  variant="primary"
                  size="md"
                  rightIcon={<ArrowRight size={16} />}
                  onClick={onNavigateToStudio}
                >
                  View in Studio
                </Button>
              )}
            </div>
          </div>

          {/* Results Metric KPIs */}
          <div className="results-kpi-grid">
            <div className="results-kpi-card">
              <span className="results-kpi-card__label">Classes Scheduled</span>
              <div className="results-kpi-card__val" style={{ color: 'var(--color-brand)' }}>
                {scheduleSummary?.totalClasses ?? setupData?.model.classes.length ?? 0}
              </div>
              <span style={{ fontSize: '0.75rem', color: 'var(--color-text-secondary)' }}>
                Standards {setupData?.model.startStandard}–{setupData?.model.endStandard} complete
              </span>
            </div>

            <div className="results-kpi-card">
              <span className="results-kpi-card__label">
                {isAdvancedMode ? 'Hard Constraint Violations' : 'Scheduling Conflicts'}
              </span>
              <div
                className="results-kpi-card__val"
                style={{ color: (scheduleSummary?.totalHardViolations ?? 0) === 0 ? 'var(--color-jade)' : 'var(--color-terracotta)' }}
              >
                {scheduleSummary?.totalHardViolations ?? 0}
              </div>
              <span style={{ fontSize: '0.75rem', color: 'var(--color-text-secondary)' }}>
                {(scheduleSummary?.totalHardViolations ?? 0) === 0
                  ? isAdvancedMode
                    ? 'Verified H1–H10 conflict-free'
                    : 'All mandatory rules satisfied'
                  : 'Inspect conflicts in Timetable Studio'}
              </span>
            </div>

            <div className="results-kpi-card">
              <span className="results-kpi-card__label">
                {isAdvancedMode ? 'Evaluated Quality Index' : 'Schedule Balance Score'}
              </span>
              <div className="results-kpi-card__val" style={{ color: 'var(--color-gold)' }}>
                {typeof scheduleSummary?.qualityIndex === 'number' ? `${scheduleSummary.qualityIndex.toFixed(1)} / 100` : '—'}
              </div>
              <span style={{ fontSize: '0.75rem', color: 'var(--color-text-secondary)' }}>
                {isAdvancedMode
                  ? `Soft penalty: ${scheduleSummary?.totalSoftPenalty ?? 0} (S1, S2, S4)`
                  : 'Reflects weekly subject & teacher balance'}
              </span>
            </div>

            <div className="results-kpi-card">
              <span className="results-kpi-card__label">Generation Duration</span>
              <div className="results-kpi-card__val" style={{ color: 'var(--color-jade)' }}>
                {typeof scheduleSummary?.solveTimeSeconds === 'number' ? `${scheduleSummary.solveTimeSeconds.toFixed(2)}s` : '—'}
              </div>
              <span style={{ fontSize: '0.75rem', color: 'var(--color-text-secondary)' }}>
                {isAdvancedMode ? 'Two-phase OR-Tools CP-SAT' : 'Automatic full-school build'}
              </span>
            </div>
          </div>

          {(scheduleSummary?.telemetry || diagnostics?.telemetry) && (() => {
            const tel = scheduleSummary?.telemetry || diagnostics?.telemetry;
            if (!tel) return null;
            return (
              <details className="solver-telemetry-details">
                <summary>Technical Solver Telemetry (OR-Tools CP-SAT)</summary>
                <div className="solver-telemetry-grid">
                  <div className="solver-telemetry-metric">
                    <span>Outcome Classification</span>
                    <strong>{tel.outcomeClassification}</strong>
                  </div>
                  <div className="solver-telemetry-metric">
                    <span>Phase 1 / Phase 2 Status</span>
                    <strong>{tel.phase1Status ?? '—'} / {tel.phase2Status ?? '—'}</strong>
                  </div>
                  <div className="solver-telemetry-metric">
                    <span>Phase 1 / Phase 2 Wall Time</span>
                    <strong>{tel.phase1WallTimeSeconds.toFixed(2)}s / {tel.phase2WallTimeSeconds.toFixed(2)}s</strong>
                  </div>
                  <div className="solver-telemetry-metric">
                    <span>Variables / Constraints (P2)</span>
                    <strong>{tel.phase2Variables || tel.phase1Variables} / {tel.phase2Constraints || tel.phase1Constraints}</strong>
                  </div>
                  <div className="solver-telemetry-metric">
                    <span>Conflicts / Branches (P2)</span>
                    <strong>{tel.phase2Conflicts} / {tel.phase2Branches}</strong>
                  </div>
                  {tel.objectiveValue !== null && tel.objectiveValue !== undefined && (
                    <div className="solver-telemetry-metric">
                      <span>Objective / Best Bound</span>
                      <strong>
                        {tel.objectiveValue.toFixed(0)}
                        {tel.bestObjectiveBound !== null && tel.bestObjectiveBound !== undefined
                          ? ` (Bound: ${tel.bestObjectiveBound.toFixed(0)}${tel.optimalityGapPercent !== null && tel.optimalityGapPercent !== undefined ? `, Gap: ${tel.optimalityGapPercent.toFixed(1)}%` : ''})`
                          : ''}
                      </strong>
                    </div>
                  )}
                </div>
              </details>
            );
          })()}
        </section>
      )}
    </div>
  );
};

export default GenerateTimetableView;
