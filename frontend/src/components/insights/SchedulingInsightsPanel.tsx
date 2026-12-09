import React, { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Activity,
  AlertTriangle,
  Award,
  BarChart3,
  BookOpen,
  CheckCircle2,
  Clock,
  Info,
  RefreshCw,
  Search,
  ShieldCheck,
  UserCheck,
  Users,
} from 'lucide-react';
import { TimetableApiClient } from '../../api/client';
import type {
  ClassAnalyticsItem,
  ScheduleSummaryResponse,
  SchoolOverviewMetrics,
  SolverDiagnosticsReport,
  SubjectAnalyticsItem,
  TeacherAnalyticsItem,
  WorkloadDistributionMetrics,
} from '../../api/types';
import {
  filterSubjectAnalytics,
  formatObjectiveStatusLabel,
  sortTeacherAnalytics,
  type TeacherSortKey,
} from '../../utils/studioUtils';
import { useExperienceMode } from '../../context/experienceModeStore';
import { buildPlainInsightsFindings, getSoftRuleCopy } from '../../utils/plainLanguage';
import { Badge } from '../common/Badge';
import { Button } from '../common/Button';
import { Card } from '../common/Card';
import { LoadingSpinner } from '../common/LoadingSpinner';

type InsightsSection = 'overview' | 'classes' | 'teachers' | 'subjects' | 'substitutions';

const DAY_ORDER = ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY'];
const DAY_SHORT: Record<string, string> = {
  MONDAY: 'Mon',
  TUESDAY: 'Tue',
  WEDNESDAY: 'Wed',
  THURSDAY: 'Thu',
  FRIDAY: 'Fri',
  SATURDAY: 'Sat',
};

export interface SchedulingInsightsPanelProps {
  client: TimetableApiClient;
  revision: number;
  summary: ScheduleSummaryResponse;
  selectedClassId: string;
  selectedTeacherCode: string;
  onInspectClass: (classId: string) => void;
  onInspectTeacher: (teacherCode: string) => void;
}

export const SchedulingInsightsPanel: React.FC<SchedulingInsightsPanelProps> = ({
  client,
  revision,
  summary,
  selectedClassId,
  selectedTeacherCode,
  onInspectClass,
  onInspectTeacher,
}) => {
  const { mode: experienceMode, isAdvancedMode } = useExperienceMode();
  const [section, setSection] = useState<InsightsSection>('overview');
  const [isLoading, setIsLoading] = useState<boolean>(true);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [computeMs, setComputeMs] = useState<number | null>(null);

  const [overview, setOverview] = useState<SchoolOverviewMetrics | null>(null);
  const [classes, setClasses] = useState<ClassAnalyticsItem[]>([]);
  const [teachers, setTeachers] = useState<TeacherAnalyticsItem[]>([]);
  const [subjects, setSubjects] = useState<SubjectAnalyticsItem[]>([]);
  const [workload, setWorkload] = useState<WorkloadDistributionMetrics | null>(null);
  const [solverDiag, setSolverDiag] = useState<SolverDiagnosticsReport | null>(null);

  // Local filter & drill-down state
  const [focusedClassKey, setFocusedClassKey] = useState<string>(selectedClassId);
  const [focusedTeacherCode, setFocusedTeacherCode] = useState<string>(selectedTeacherCode);
  const [teacherSearch, setTeacherSearch] = useState<string>('');
  const [teacherSort, setTeacherSort] = useState<TeacherSortKey>('load');
  const [subjectSearch, setSubjectSearch] = useState<string>('');
  const [subjectCategoryFilter, setSubjectCategoryFilter] = useState<string>('ALL');
  const [subDayFilter, setSubDayFilter] = useState<string>('MONDAY');
  const [subPeriodFilter, setSubPeriodFilter] = useState<number>(1);

  const loadAnalytics = useCallback(async () => {
    setIsLoading(true);
    setErrorMsg(null);
    try {
      const [sumRes, clsRes, tchRes, subRes, wklRes, diagRes] = await Promise.all([
        client.getAnalyticsSummary(),
        client.getAnalyticsClasses(),
        client.getAnalyticsTeachers(),
        client.getAnalyticsSubjects(),
        client.getAnalyticsWorkload(),
        client.getSolveDiagnostics().catch(() => null),
      ]);

      if (!sumRes.available || !sumRes.summary) {
        setErrorMsg(sumRes.message || 'No generated timetable is available for analytics.');
        setOverview(null);
        return;
      }

      setOverview(sumRes.summary);
      setComputeMs(sumRes.computationDurationMs ?? null);
      const clsList = clsRes.classes || [];
      const tchList = tchRes.teachers || [];
      setClasses(clsList);
      setTeachers(tchList);
      setSubjects(subRes.subjects || []);
      setWorkload(wklRes.workload || null);
      if (diagRes?.diagnostics) {
        setSolverDiag(diagRes.diagnostics);
      }

      if (clsList.length > 0) {
        setFocusedClassKey((prev) => {
          const cand = prev || selectedClassId;
          const match = clsList.find(
            (c) =>
              c.classId.toLowerCase() === cand.toLowerCase() ||
              c.standardDivisionName.toLowerCase() === cand.toLowerCase() ||
              c.displayName.toLowerCase() === cand.toLowerCase()
          );
          return match ? match.classId : clsList[0].classId;
        });
      }

      if (tchList.length > 0) {
        setFocusedTeacherCode((prev) => {
          const cand = prev || selectedTeacherCode;
          const match = tchList.find((t) => t.teacherCode.toLowerCase() === cand.toLowerCase());
          return match ? match.teacherCode : tchList[0].teacherCode;
        });
      }
    } catch (err: unknown) {
      setErrorMsg(err instanceof Error ? err.message : 'Failed to load scheduling analytics.');
    } finally {
      setIsLoading(false);
    }
  }, [client, selectedClassId, selectedTeacherCode]);

  useEffect(() => {
    // oxlint-disable-next-line react/set-state-in-effect
    loadAnalytics();
  }, [loadAnalytics, revision]);

  const activeClassItem = useMemo(() => {
    if (classes.length === 0) return null;
    return (
      classes.find(
        (c) =>
          c.classId === focusedClassKey ||
          c.standardDivisionName === focusedClassKey ||
          c.displayName === focusedClassKey
      ) || classes[0]
    );
  }, [classes, focusedClassKey]);

  const sortedTeachers = useMemo(
    () => sortTeacherAnalytics(teachers, teacherSort, teacherSearch),
    [teachers, teacherSort, teacherSearch]
  );

  const activeTeacherItem = useMemo(() => {
    if (teachers.length === 0) return null;
    return teachers.find((t) => t.teacherCode === focusedTeacherCode) || sortedTeachers[0] || teachers[0];
  }, [teachers, sortedTeachers, focusedTeacherCode]);

  const filteredSubjects = useMemo(
    () => filterSubjectAnalytics(subjects, subjectCategoryFilter, subjectSearch),
    [subjects, subjectCategoryFilter, subjectSearch]
  );

  const availableDaysForSub = useMemo(() => {
    if (!workload || workload.slotAvailability.length === 0) return DAY_ORDER;
    const seen = new Set<string>();
    workload.slotAvailability.forEach((s) => seen.add(s.day));
    return DAY_ORDER.filter((d) => seen.has(d));
  }, [workload]);

  const periodsForSubDay = useMemo(() => {
    if (!workload) return [1, 2, 3, 4, 5, 6, 7, 8];
    const periods = workload.slotAvailability
      .filter((s) => s.day === subDayFilter)
      .map((s) => s.period)
      .sort((a, b) => a - b);
    return periods.length > 0 ? periods : [1];
  }, [workload, subDayFilter]);

  const activeSlotAvailability = useMemo(() => {
    if (!workload) return null;
    return (
      workload.slotAvailability.find((s) => s.day === subDayFilter && s.period === subPeriodFilter) ||
      workload.slotAvailability.find((s) => s.day === subDayFilter) ||
      null
    );
  }, [workload, subDayFilter, subPeriodFilter]);

  if (isLoading && !overview) {
    return (
      <div className="insights-loading-card" data-testid="insights-loading">
        <LoadingSpinner size="md" />
        <span>Computing measurable class, teacher, and subject analytics...</span>
      </div>
    );
  }

  if (errorMsg || !overview) {
    return (
      <div className="validation-alert-banner is-warning" data-testid="insights-error-banner">
        <AlertTriangle size={18} className="text-gold" />
        <span>{errorMsg || 'Scheduling insights are currently unavailable.'}</span>
        <Button variant="outline" size="sm" onClick={loadAnalytics} leftIcon={<RefreshCw size={13} />}>
          Retry
        </Button>
      </div>
    );
  }

  const telemetry = summary.telemetry ?? solverDiag?.telemetry ?? null;
  const maxHistogramCount = workload
    ? Math.max(1, ...workload.weeklyLoadHistogram.map((b) => b.teacherCount))
    : 1;

  return (
    <div className="insights-container" data-testid="scheduling-insights-panel">
      {/* Header Strip & Sub-Tab Navigation */}
      <div className="insights-header-bar">
        <div className="insights-header-info">
          <div style={{ display: 'flex', alignItems: 'center', gap: '0.55rem', flexWrap: 'wrap' }}>
            <h2 style={{ margin: 0, fontSize: '1.1rem', fontWeight: 700, color: 'var(--color-text-primary)' }}>
              {isAdvancedMode ? 'Scheduling Intelligence & Analytics' : 'School Timetable Insights'}
            </h2>
            {isAdvancedMode ? (
              <>
                <Badge variant="jade" size="sm">
                  Rev {overview.revision}
                </Badge>
                {overview.outcomeClassification && (
                  <Badge variant={overview.outcomeClassification === 'OPTIMAL' ? 'jade' : 'gold'} size="sm">
                    {overview.outcomeClassification}
                  </Badge>
                )}
              </>
            ) : (
              <Badge variant={overview.totalHardViolations === 0 ? 'jade' : 'gold'} size="sm">
                {overview.totalHardViolations === 0 ? 'Healthy Schedule' : 'Review Recommended'}
              </Badge>
            )}
            {overview.isStale && (
              <Badge variant="gold" size="sm">
                {isAdvancedMode ? 'Stale Snapshot' : 'Needs Refresh'}
              </Badge>
            )}
          </div>
          <p style={{ margin: '0.25rem 0 0', fontSize: '0.78rem', color: 'var(--color-text-tertiary)' }}>
            Summary across {overview.totalClasses} classes, {overview.activeTeachers} active +{' '}
            {overview.reserveTeachers} reserve teachers, and {overview.totalScheduledSlots} scheduled periods
            {isAdvancedMode && computeMs !== null ? ` • analyzed in ${computeMs.toFixed(1)} ms` : ''}.
          </p>
        </div>

        <Button
          variant="outline"
          size="sm"
          leftIcon={<RefreshCw size={13} />}
          onClick={loadAnalytics}
          isLoading={isLoading}
        >
          Refresh Analytics
        </Button>
      </div>

      {/* Sub-navigation bar */}
      <nav className="insights-subnav" aria-label="Scheduling Insights Sections">
        <button
          type="button"
          className={`insights-subnav-btn ${section === 'overview' ? 'is-active' : ''}`}
          onClick={() => setSection('overview')}
        >
          <BarChart3 size={14} /> Overview &amp; Objectives
        </button>
        <button
          type="button"
          className={`insights-subnav-btn ${section === 'classes' ? 'is-active' : ''}`}
          onClick={() => setSection('classes')}
        >
          <Users size={14} /> Class Distribution ({classes.length})
        </button>
        <button
          type="button"
          className={`insights-subnav-btn ${section === 'teachers' ? 'is-active' : ''}`}
          onClick={() => setSection('teachers')}
        >
          <UserCheck size={14} /> Teacher Workload &amp; Gaps ({teachers.length})
        </button>
        <button
          type="button"
          className={`insights-subnav-btn ${section === 'subjects' ? 'is-active' : ''}`}
          onClick={() => setSection('subjects')}
        >
          <BookOpen size={14} /> Subject Placement ({subjects.length})
        </button>
        <button
          type="button"
          className={`insights-subnav-btn ${section === 'substitutions' ? 'is-active' : ''}`}
          onClick={() => setSection('substitutions')}
        >
          <Clock size={14} /> Substitution Finder
        </button>
      </nav>

      {/* SECTION 1: OVERVIEW & OBJECTIVES */}
      {section === 'overview' && (
        <div className="insights-section-stack">
          <div className="insights-kpi-grid">
            <div className="diag-stat-card">
              <div className="diag-stat-title">Schedule Completeness</div>
              <div className="diag-stat-val text-jade">
                {overview.totalScheduledSlots} / {overview.totalAvailableClassSlots}
                <span className="insights-kpi-unit"> ({overview.overallClassOccupancyPercent.toFixed(1)}%)</span>
              </div>
              <div className="insights-kpi-sub">
                Free class slots: {overview.totalClassFreePeriods} • Unscheduled reqs:{' '}
                {overview.totalUnscheduledPeriods}
              </div>
            </div>

            <div className="diag-stat-card">
              <div className="diag-stat-title">
                {isAdvancedMode ? 'Hard & Evaluated Soft Score' : 'Timetable Balance & Conflicts'}
              </div>
              <div className="diag-stat-val text-gold">
                {overview.qualityIndex.toFixed(1)} <span className="insights-kpi-unit">/ 100</span>
              </div>
              <div className="insights-kpi-sub">
                {isAdvancedMode
                  ? `Hard violations: ${overview.totalHardViolations} • S1+S2+S4 penalty: ${overview.totalSoftPenalty}`
                  : `Scheduling conflicts: ${overview.totalHardViolations} • Unassigned requirements: ${overview.unscheduledAllocationCount}`}
              </div>
            </div>

            <div className="diag-stat-card">
              <div className="diag-stat-title">
                {isAdvancedMode ? 'Active Faculty Load & Idle Gaps' : 'Teacher Weekly Load & Waiting Gaps'}
              </div>
              <div className="diag-stat-val">
                {overview.averageTeacherWeeklyLoad.toFixed(1)} <span className="insights-kpi-unit">avg periods</span>
              </div>
              <div className="insights-kpi-sub">
                {isAdvancedMode
                  ? `Range: ${overview.minTeacherWeeklyLoad}–${overview.maxTeacherWeeklyLoad} (σ ${overview.teacherLoadStdDev.toFixed(1)}) • Internal idle gaps: ${overview.totalTeacherInternalIdleGaps}`
                  : `Weekly range: ${overview.minTeacherWeeklyLoad}–${overview.maxTeacherWeeklyLoad} periods • Mid-day waiting gaps: ${overview.totalTeacherInternalIdleGaps}`}
              </div>
            </div>

            <div className="diag-stat-card">
              <div className="diag-stat-title">
                {isAdvancedMode ? 'Solver Execution & Peak Streak' : 'Longest Consecutive Run'}
              </div>
              <div className="diag-stat-val">
                {isAdvancedMode
                  ? summary.solveTimeSeconds
                    ? `${summary.solveTimeSeconds.toFixed(2)}s`
                    : '—'
                  : `${overview.maxTeacherConsecutiveRunObserved} periods`}
              </div>
              <div className="insights-kpi-sub">
                {isAdvancedMode
                  ? `Max consecutive run: ${overview.maxTeacherConsecutiveRunObserved} periods (H2) • Edge free: ${overview.totalTeacherEdgeFreePeriods}`
                  : `Max back-to-back lessons per teacher • Free start/end slots: ${overview.totalTeacherEdgeFreePeriods}`}
              </div>
            </div>
          </div>

          {isAdvancedMode && telemetry && (
            <div className="insights-telemetry-strip">
              <span>
                <strong>CP-SAT Phase 1:</strong> {telemetry.phase1Status ?? '—'} (
                {telemetry.phase1WallTimeSeconds.toFixed(2)}s, {telemetry.phase1Variables} vars)
              </span>
              <span>
                <strong>Phase 2 Optimization:</strong> {telemetry.phase2Status ?? '—'} (
                {telemetry.phase2WallTimeSeconds.toFixed(2)}s)
              </span>
              {telemetry.objectiveValue !== null && (
                <span>
                  <strong>Obj / Bound:</strong> {telemetry.objectiveValue} /{' '}
                  {telemetry.bestObjectiveBound ?? '—'}
                </span>
              )}
            </div>
          )}

          {/* Plain-Language Takeaways (Explains what the schedule metrics mean & next step) */}
          {(() => {
            const takeaways = buildPlainInsightsFindings(overview, teachers, activeClassItem ?? undefined);
            if (takeaways.length === 0) return null;
            return (
              <Card
                title={
                  <span className="card-title-cluster">
                    <ShieldCheck size={18} className="text-jade" />
                    <span>What This Means For Your School</span>
                  </span>
                }
                subtitle="Plain-language summary of current strengths, potential teaching imbalances, and suggested reviews"
                accentBorder="jade"
              >
                <div className="insights-takeaways-grid">
                  {takeaways.map((item) => (
                    <div
                      key={item.id}
                      className={`insights-finding-card is-${item.severity}`}
                    >
                      <div>
                        <div className="insights-finding-card__top">
                          <Badge
                            variant={item.severity === 'good' ? 'jade' : item.severity === 'attention' ? 'gold' : 'neutral'}
                            size="sm"
                          >
                            {item.severity === 'good' ? 'Looking Good' : item.severity === 'attention' ? 'Worth Checking' : 'Helpful Note'}
                          </Badge>
                          <strong style={{ fontSize: '0.84rem' }}>{item.title}</strong>
                        </div>
                        <div className="insights-finding-card__body" style={{ marginTop: '0.45rem' }}>
                          <p><strong>Finding:</strong> {item.whatItMeans}</p>
                          <p><strong>Why it matters:</strong> {item.whyItMatters}</p>
                        </div>
                      </div>
                      {item.suggestedAction && (
                        <div className="insights-finding-card__footer">
                          <Button
                            variant="outline"
                            size="sm"
                            onClick={() => setSection(item.suggestedAction!.section)}
                          >
                            {item.suggestedAction.label}
                          </Button>
                        </div>
                      )}
                    </div>
                  ))}
                </div>
              </Card>
            );
          })()}

          {/* Soft Objectives S1-S6 Transparency Table */}
          <Card
            title={
              <span className="card-title-cluster">
                <Award size={18} className="text-gold" />
                <span>
                  {isAdvancedMode
                    ? 'Soft Objective Breakdown & Transparency (S1–S6)'
                    : 'How Scheduling Preferences Performed'}
                </span>
              </span>
            }
            subtitle={
              isAdvancedMode
                ? 'Only implemented objectives (S1, S2, S4) contribute to solver penalty and quality scores; S3, S5, and S6 are explicitly reported as unscored.'
                : 'Active weekly balance goals shape timetable quality scores; optional goals marked Inactive are paused and not counted.'
            }
            accentBorder="gold"
          >
            <div style={{ overflowX: 'auto' }}>
              <table className="diag-violations-table">
                <thead>
                  <tr>
                    {isAdvancedMode && <th>ID</th>}
                    <th>{isAdvancedMode ? 'Objective' : 'Preference'}</th>
                    <th>Status</th>
                    <th>{isAdvancedMode ? 'Count / Devs' : 'Occurrences'}</th>
                    {isAdvancedMode && <th>Penalty Units</th>}
                    <th>{isAdvancedMode ? 'Methodology & Notes' : 'Explanation'}</th>
                  </tr>
                </thead>
                <tbody>
                  {overview.objectiveBreakdown.map((obj) => {
                    const fmt = formatObjectiveStatusLabel(obj.implementationStatus, obj.status);
                    const isUnimpl = obj.implementationStatus === 'NOT_IMPLEMENTED';
                    const softCopy = getSoftRuleCopy(obj.id, obj.name, obj.details, experienceMode);
                    return (
                      <tr key={obj.id}>
                        {isAdvancedMode && (
                          <td>
                            <code>{obj.id}</code>
                          </td>
                        )}
                        <td>
                          <strong>{softCopy.title}</strong>
                        </td>
                        <td>
                          <Badge variant={fmt.variant} size="sm">
                            {isAdvancedMode ? fmt.label : isUnimpl ? 'Inactive' : fmt.label === 'IMPLEMENTED' ? 'Active' : fmt.label}
                          </Badge>
                        </td>
                        <td>{isUnimpl ? '—' : obj.violationCount}</td>
                        {isAdvancedMode && <td>{isUnimpl ? '— (0)' : obj.penaltyScore}</td>}
                        <td style={{ fontSize: '0.75rem', color: 'var(--color-text-secondary)' }}>
                          <div>{isAdvancedMode ? obj.details : softCopy.inactiveNote ?? obj.details}</div>
                          {isAdvancedMode && obj.definitionNote && (
                            <div style={{ marginTop: '0.15rem', color: 'var(--color-gold)' }}>{obj.definitionNote}</div>
                          )}
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          </Card>

          {/* Measurable Observations */}
          {overview.observations.length > 0 && (
            <Card
              title={
                <span className="card-title-cluster">
                  <Activity size={18} className="text-brand" />
                  <span>Measurable Scheduling Observations ({overview.observations.length})</span>
                </span>
              }
              subtitle="Direct observations computed from schedule slot assignments without heuristic guessing"
              accentBorder="default"
            >
              <div className="insights-obs-grid">
                {overview.observations.map((obs, idx) => (
                  <div
                    key={idx}
                    className={`insights-obs-item ${obs.severity === 'WARNING' ? 'is-warning' : obs.severity === 'ADVISORY' ? 'is-advisory' : 'is-info'}`}
                  >
                    <div className="insights-obs-item__head">
                      <Badge
                        variant={obs.severity === 'WARNING' ? 'crimson' : obs.severity === 'ADVISORY' ? 'gold' : 'jade'}
                        size="sm"
                      >
                        {obs.severity}
                      </Badge>
                      <strong>{obs.title}</strong>
                    </div>
                    <p>{obs.description}</p>
                  </div>
                ))}
              </div>
            </Card>
          )}
        </div>
      )}

      {/* SECTION 2: CLASS DISTRIBUTION */}
      {section === 'classes' && activeClassItem && (
        <div className="insights-section-stack">
          <div className="insights-filter-row">
            <div style={{ display: 'flex', alignItems: 'center', gap: '0.65rem', flexWrap: 'wrap' }}>
              <label style={{ fontSize: '0.82rem', fontWeight: 600 }}>Inspect Class:</label>
              <select
                className="studio-select"
                aria-label="Insights Select Class"
                value={activeClassItem.classId}
                onChange={(e) => setFocusedClassKey(e.target.value)}
              >
                {classes.map((c) => (
                  <option key={c.classId} value={c.classId}>
                    Class {c.displayName} ({c.standardDivisionName}) — {c.scheduledSlots}/{c.totalAvailableSlots} periods
                  </option>
                ))}
              </select>
              <Badge variant="jade" size="sm">
                Class Teacher: {activeClassItem.classTeacherName}
                {activeClassItem.classTeacherCode ? ` (${activeClassItem.classTeacherCode})` : ''}
              </Badge>
            </div>
            <Button
              variant="secondary"
              size="sm"
              onClick={() => onInspectClass(activeClassItem.standardDivisionName || activeClassItem.classId)}
            >
              Open Class Grid
            </Button>
          </div>

          <div className="insights-kpi-grid">
            <div className="diag-stat-card">
              <div className="diag-stat-title">Class Occupancy</div>
              <div className="diag-stat-val">
                {activeClassItem.scheduledSlots} / {activeClassItem.totalAvailableSlots}
              </div>
              <div className="insights-kpi-sub">
                {activeClassItem.occupancyPercent.toFixed(1)}% filled • Free periods: {activeClassItem.freePeriods}
              </div>
            </div>
            <div className="diag-stat-card">
              <div className="diag-stat-title">Curriculum Mix</div>
              <div className="diag-stat-val">
                {activeClassItem.corePeriods} <span className="insights-kpi-unit">Core</span>
              </div>
              <div className="insights-kpi-sub">
                Activity: {activeClassItem.activityPeriods} • Lab: {activeClassItem.labPeriods} • Special:{' '}
                {activeClassItem.specialPeriods}
              </div>
            </div>
            <div className="diag-stat-card">
              <div className="diag-stat-title">Continuity &amp; Repetition</div>
              <div className="diag-stat-val">{activeClassItem.maxSameSubjectConsecutivePeriods} max consec</div>
              <div className="insights-kpi-sub">
                Same-day repeats: {activeClassItem.sameDayRepeatedSubjectInstances} • Longest academic run:{' '}
                {activeClassItem.maxAcademicStreakWithoutActivity}
              </div>
            </div>
            <div className="diag-stat-card">
              <div className="diag-stat-title">
                {isAdvancedMode ? 'Class Soft Objective Penalty' : 'Subject Spread Issues'}
              </div>
              <div className="diag-stat-val text-gold">
                {isAdvancedMode
                  ? activeClassItem.s1PenaltyUnits + activeClassItem.s2PenaltyUnits
                  : activeClassItem.sameDayRepeatedSubjectInstances}
              </div>
              <div className="insights-kpi-sub">
                {isAdvancedMode
                  ? `S1 clustering: ${activeClassItem.s1PenaltyUnits} • S2 adj-day: ${activeClassItem.s2PenaltyUnits}`
                  : activeClassItem.sameDayRepeatedSubjectInstances === 0
                  ? 'Subjects are spread cleanly across days'
                  : 'Subjects scheduled more than once on some days'}
              </div>
            </div>
          </div>

          {/* Daily Variety & Load Bars */}
          <Card
            title="Daily Teaching Load & Subject Variety"
            subtitle="Distinct subjects vs total periods scheduled per day for this class"
            accentBorder="jade"
          >
            <div className="insights-day-bars-grid">
              {DAY_ORDER.filter((d) => d in activeClassItem.dailyScheduledCounts).map((day) => {
                const count = activeClassItem.dailyScheduledCounts[day] ?? 0;
                const distinct = activeClassItem.dailyDistinctSubjectCounts[day] ?? 0;
                const maxDay = Math.max(8, count);
                const pct = Math.min(100, Math.round((count / maxDay) * 100));
                return (
                  <div key={day} className="insights-day-bar-item">
                    <div className="insights-day-bar-top">
                      <strong>{DAY_SHORT[day] || day}</strong>
                      <span>
                        {count} periods • {distinct} subjects
                      </span>
                    </div>
                    <div className="insights-bar-track">
                      <div className="insights-bar-fill is-brand" style={{ width: `${pct}%` }} />
                    </div>
                  </div>
                );
              })}
            </div>
          </Card>

          <Card
            title={`Allocated Subjects Breakdown — ${activeClassItem.displayName}`}
            subtitle="Required vs scheduled weekly periods and exact weekday placement"
            accentBorder="default"
          >
            <div style={{ overflowX: 'auto' }}>
              <table className="diag-violations-table">
                <thead>
                  <tr>
                    <th>Subject</th>
                    <th>Category</th>
                    <th>Teacher</th>
                    <th>Sched / Req</th>
                    <th>Days Spread</th>
                    {DAY_ORDER.map((d) => (
                      <th key={d}>{DAY_SHORT[d]}</th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {activeClassItem.subjectBreakdown.map((sub, idx) => (
                    <tr key={`${sub.subjectName}-${idx}`}>
                      <td>
                        <strong>{sub.subjectName}</strong>
                      </td>
                      <td>
                        <Badge variant={sub.isComputer || sub.isLab ? 'gold' : 'neutral'} size="sm">
                          {sub.category.replace('_', ' ')}
                        </Badge>
                      </td>
                      <td>
                        {sub.teacherName} ({sub.teacherCode})
                      </td>
                      <td>
                        {sub.scheduledPeriods} / {sub.requiredPeriods}
                      </td>
                      <td>{sub.distinctDaysCount} days</td>
                      {DAY_ORDER.map((d) => {
                        const c = sub.dailyCounts[d] ?? 0;
                        return (
                          <td key={d} style={{ fontWeight: c > 0 ? 700 : 400, color: c >= 2 ? 'var(--color-gold)' : undefined }}>
                            {c > 0 ? c : '—'}
                          </td>
                        );
                      })}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </Card>
        </div>
      )}

      {/* SECTION 3: TEACHER WORKLOAD & GAPS */}
      {section === 'teachers' && (
        <div className="insights-section-stack">
          {workload && (
            <div className="insights-kpi-grid">
              <div className="diag-stat-card" style={{ gridColumn: 'span 2' }}>
                <div className="diag-stat-title">Faculty Weekly Load Histogram</div>
                <div className="insights-histogram">
                  {workload.weeklyLoadHistogram.map((bucket) => {
                    const widthPct = Math.round((bucket.teacherCount / maxHistogramCount) * 100);
                    return (
                      <div key={bucket.label} className="insights-hist-row">
                        <span className="insights-hist-label">{bucket.label}</span>
                        <div className="insights-bar-track">
                          <div className="insights-bar-fill is-jade" style={{ width: `${widthPct}%` }} />
                        </div>
                        <span className="insights-hist-val">{bucket.teacherCount} teachers</span>
                      </div>
                    );
                  })}
                </div>
              </div>

              <div className="diag-stat-card">
                <div className="diag-stat-title">{isAdvancedMode ? 'Idle Gap Measurement Note' : 'About Teacher Waiting Gaps'}</div>
                <div className="insights-kpi-sub" style={{ marginTop: '0.35rem', lineHeight: 1.45 }}>
                  <strong>{isAdvancedMode ? 'Internal idle gaps' : 'Mid-day waiting gaps'} ({workload.totalInternalIdleGaps})</strong> count ONLY unassigned periods
                  falling strictly between a teacher&apos;s first and last class on a day. Free periods before morning classes,
                  after dismissal, or on off-days are counted separately as{' '}
                  <strong>{isAdvancedMode ? 'edge free periods' : 'start/end free periods'} ({workload.totalEdgeFreePeriods})</strong>.
                </div>
              </div>

              <div className="diag-stat-card">
                <div className="diag-stat-title">Peak Resource Concurrency</div>
                <div className="diag-stat-val">{workload.peakConcurrentLabUsage} max lab</div>
                <div className="insights-kpi-sub">
                  Peak simultaneous Computer/Lab: {workload.peakConcurrentLabUsage} • Peak simultaneous P.E.:{' '}
                  {workload.peakConcurrentPeUsage}
                </div>
              </div>
            </div>
          )}

          <div className="insights-filter-row">
            <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', flexWrap: 'wrap' }}>
              <div className="insights-search-wrap">
                <Search size={14} />
                <input
                  type="text"
                  value={teacherSearch}
                  onChange={(e) => setTeacherSearch(e.target.value)}
                  placeholder="Search teacher code, name, subject..."
                  className="suggestions-filter-input"
                  aria-label="Search teachers"
                />
              </div>
              <select
                className="studio-select"
                aria-label="Sort teachers by"
                value={teacherSort}
                onChange={(e) => setTeacherSort(e.target.value as TeacherSortKey)}
              >
                <option value="load">Sort: Weekly Load (High → Low)</option>
                <option value="gaps">Sort: Mid-Day Waiting Gaps (High → Low)</option>
                <option value="penalty">
                  {isAdvancedMode ? 'Sort: S4 Imbalance Penalty (High → Low)' : 'Sort: Uneven Daily Schedule'}
                </option>
                <option value="code">Sort: Teacher Code (A → Z)</option>
              </select>
            </div>
            <span style={{ fontSize: '0.76rem', color: 'var(--color-text-tertiary)' }}>
              Showing {sortedTeachers.length} of {teachers.length} faculty members
            </span>
          </div>

          <Card
            title={
              isAdvancedMode
                ? 'Faculty Workload, Continuity (H2), and Internal Idle Gaps'
                : 'Teacher Weekly Load & Daily Schedule Balance'
            }
            subtitle="Click any teacher row to inspect daily teaching distribution and free cover periods; click Grid to open their full schedule"
            accentBorder="default"
          >
            <div style={{ overflowX: 'auto', maxHeight: '380px' }}>
              <table className="diag-violations-table">
                <thead>
                  <tr>
                    <th>Teacher</th>
                    <th>Role</th>
                    <th>Weekly Load</th>
                    <th>Min–Max / Day</th>
                    <th>{isAdvancedMode ? 'Internal Idle Gaps' : 'Waiting Gaps'}</th>
                    <th>{isAdvancedMode ? 'Edge Free' : 'Start/End Free'}</th>
                    <th>Max Consec</th>
                    {isAdvancedMode && <th>S4 Penalty</th>}
                    <th>Action</th>
                  </tr>
                </thead>
                <tbody>
                  {sortedTeachers.map((t) => {
                    const isFocused = activeTeacherItem?.teacherCode === t.teacherCode;
                    return (
                      <tr
                        key={t.teacherCode}
                        className="diag-row-clickable"
                        style={isFocused ? { backgroundColor: 'var(--color-brand-subtle)' } : undefined}
                        onClick={() => setFocusedTeacherCode(t.teacherCode)}
                      >
                        <td>
                          <strong>{t.teacherCode}</strong> — {t.teacherName}
                        </td>
                        <td>
                          {t.classTeacherOf ? (
                            <Badge variant="jade" size="sm">
                              CT: {t.classTeacherOf}
                            </Badge>
                          ) : t.isFreeTeacher || t.scheduledWeeklyPeriods === 0 ? (
                            <Badge variant="gold" size="sm">
                              Reserve
                            </Badge>
                          ) : (
                            <span style={{ color: 'var(--color-text-tertiary)' }}>Subject</span>
                          )}
                        </td>
                        <td>
                          <strong>{t.scheduledWeeklyPeriods}</strong> / {t.totalAvailableSlotsPerWeek} (
                          {t.weeklyUtilizationPercent.toFixed(0)}%)
                        </td>
                        <td>
                          {t.minDailyLoad}–{t.maxDailyLoad} (avg {t.averageDailyLoad.toFixed(1)})
                        </td>
                        <td style={{ fontWeight: t.internalIdleGaps >= 6 ? 700 : 400, color: t.internalIdleGaps >= 6 ? 'var(--color-gold)' : undefined }}>
                          {t.internalIdleGaps}
                        </td>
                        <td>{t.edgeFreePeriods}</td>
                        <td>{t.maxConsecutivePeriodsObserved}</td>
                        {isAdvancedMode && <td>{t.s4Penalty}</td>}
                        <td>
                          <Button
                            variant="outline"
                            size="sm"
                            onClick={(e) => {
                              e.stopPropagation();
                              onInspectTeacher(t.teacherCode);
                            }}
                          >
                            Grid
                          </Button>
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          </Card>

          {activeTeacherItem && (
            <Card
              title={`Selected Faculty Detail: ${activeTeacherItem.teacherName} (${activeTeacherItem.teacherCode})`}
              subtitle={`Classes: ${activeTeacherItem.assignedClasses.join(', ') || 'None'} • Subjects: ${activeTeacherItem.subjectsTaught.join(', ') || 'Reserve'}`}
              accentBorder="jade"
            >
              <div className="insights-day-bars-grid">
                {DAY_ORDER.filter((d) => d in activeTeacherItem.dailyLoads).map((day) => {
                  const load = activeTeacherItem.dailyLoads[day] ?? 0;
                  const freeSlots = activeTeacherItem.freePeriodsByDay[day] || [];
                  const pct = Math.min(100, Math.round((load / 8) * 100));
                  return (
                    <div key={day} className="insights-day-bar-item">
                      <div className="insights-day-bar-top">
                        <strong>{DAY_SHORT[day] || day}</strong>
                        <span>{load} taught</span>
                      </div>
                      <div className="insights-bar-track">
                        <div className="insights-bar-fill is-jade" style={{ width: `${pct}%` }} />
                      </div>
                      <div style={{ fontSize: '0.7rem', color: 'var(--color-text-tertiary)', marginTop: '0.25rem' }}>
                        Free periods: {freeSlots.length > 0 ? freeSlots.map((p) => `P${p}`).join(', ') : 'None'}
                      </div>
                    </div>
                  );
                })}
              </div>
            </Card>
          )}
        </div>
      )}

      {/* SECTION 4: SUBJECT PLACEMENT */}
      {section === 'subjects' && (
        <div className="insights-section-stack">
          <div className="insights-filter-row">
            <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', flexWrap: 'wrap' }}>
              <div className="insights-search-wrap">
                <Search size={14} />
                <input
                  type="text"
                  value={subjectSearch}
                  onChange={(e) => setSubjectSearch(e.target.value)}
                  placeholder="Filter subjects..."
                  className="suggestions-filter-input"
                  aria-label="Search subjects"
                />
              </div>
              <select
                className="studio-select"
                aria-label="Filter subject category"
                value={subjectCategoryFilter}
                onChange={(e) => setSubjectCategoryFilter(e.target.value)}
              >
                <option value="ALL">All Categories</option>
                <option value="CORE_ACADEMIC">Core Academic</option>
                <option value="ACTIVITY">Activity</option>
                <option value="LAB">Computer / Lab</option>
                <option value="SPECIAL_CURRICULAR">Special Curricular</option>
              </select>
            </div>
            <span style={{ fontSize: '0.76rem', color: 'var(--color-text-tertiary)' }}>
              Showing {filteredSubjects.length} of {subjects.length} subjects
            </span>
          </div>

          <Card
            title="School-Wide Subject Distribution & Morning/Afternoon Placement"
            subtitle="Measures weekly delivery across classes, pre-recess vs post-recess placement, and clustering frequency"
            accentBorder="gold"
          >
            <div style={{ overflowX: 'auto' }}>
              <table className="diag-violations-table">
                <thead>
                  <tr>
                    <th>Subject</th>
                    <th>Category</th>
                    <th>Classes / Teachers</th>
                    <th>Sched / Req</th>
                    <th>Pre-Recess vs Post-Recess</th>
                    <th>Same-Day Clusters</th>
                    <th>{isAdvancedMode ? 'S2 Adj Days' : 'Back-to-Back Days'}</th>
                  </tr>
                </thead>
                <tbody>
                  {filteredSubjects.map((s) => (
                    <tr key={s.subjectName}>
                      <td>
                        <strong>{s.subjectName}</strong>
                      </td>
                      <td>
                        <Badge variant={s.isComputer || s.isLab ? 'gold' : s.isPhysicalEducation ? 'jade' : 'neutral'} size="sm">
                          {s.category.replace('_', ' ')}
                        </Badge>
                      </td>
                      <td>
                        {s.classesTaughtCount} classes • {s.teachersAssignedCount} teachers
                      </td>
                      <td>
                        {s.totalScheduledPeriods} / {s.totalRequiredPeriods}
                      </td>
                      <td style={{ minWidth: '175px' }}>
                        <div style={{ fontSize: '0.72rem', marginBottom: '0.2rem' }}>
                          Pre: {s.preRecessCount} ({s.preRecessSharePercent.toFixed(0)}%) • Post: {s.postRecessCount}
                          {s.noRecessDayCount > 0 ? ` • Sat: ${s.noRecessDayCount}` : ''}
                        </div>
                        <div className="insights-bar-track">
                          <div
                            className="insights-bar-fill is-brand"
                            style={{ width: `${Math.min(100, Math.round(s.preRecessSharePercent))}%` }}
                          />
                        </div>
                      </td>
                      <td>{s.clusteredSameDayOccurrences}</td>
                      <td>{s.twoPeriodConsecutiveDayCount}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </Card>
        </div>
      )}

      {/* SECTION 5: SUBSTITUTION FINDER */}
      {section === 'substitutions' && (
        <div className="insights-section-stack">
          <div className="insights-filter-row">
            <div style={{ display: 'flex', alignItems: 'center', gap: '0.65rem', flexWrap: 'wrap' }}>
              <label style={{ fontSize: '0.82rem', fontWeight: 600 }}>Day:</label>
              <select
                className="studio-select"
                aria-label="Substitution Day"
                value={subDayFilter}
                onChange={(e) => setSubDayFilter(e.target.value)}
              >
                {availableDaysForSub.map((d) => (
                  <option key={d} value={d}>
                    {d.charAt(0) + d.slice(1).toLowerCase()}
                  </option>
                ))}
              </select>

              <label style={{ fontSize: '0.82rem', fontWeight: 600 }}>Period:</label>
              <select
                className="studio-select"
                aria-label="Substitution Period"
                value={subPeriodFilter}
                onChange={(e) => setSubPeriodFilter(Number(e.target.value))}
              >
                {periodsForSubDay.map((p) => (
                  <option key={p} value={p}>
                    Period {p}
                  </option>
                ))}
              </select>
            </div>

            {activeSlotAvailability && (
              <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
                <Badge variant="jade" size="sm">
                  {activeSlotAvailability.freeTeachersCount} Teachers Available
                </Badge>
                <Badge variant="neutral" size="sm">
                  {activeSlotAvailability.assignedCount} Teaching
                </Badge>
              </div>
            )}
          </div>

          {activeSlotAvailability ? (
            <Card
              title={`Available Faculty on ${subDayFilter.charAt(0) + subDayFilter.slice(1).toLowerCase()} • Period ${activeSlotAvailability.period}`}
              subtitle={
                isAdvancedMode
                  ? 'Verified conflict-free under H4 (single class per slot). Check H2 continuous lecture limits before assigning external emergency cover.'
                  : 'Teachers shown here are free during this period. Check consecutive class limits before assigning an emergency cover class.'
              }
              accentBorder="jade"
            >
              <div className="insights-sub-chips">
                {activeSlotAvailability.freeTeacherCodes.map((code) => {
                  const isReserve = activeSlotAvailability.reserveTeacherCodes.includes(code);
                  const tMeta = teachers.find((t) => t.teacherCode === code);
                  return (
                    <button
                      type="button"
                      key={code}
                      className={`insights-teacher-chip ${isReserve ? 'is-reserve' : ''}`}
                      onClick={() => onInspectTeacher(code)}
                      title="Click to inspect teacher's full timetable"
                    >
                      <div style={{ display: 'flex', alignItems: 'center', gap: '0.35rem' }}>
                        {isReserve ? <ShieldCheck size={13} className="text-gold" /> : <CheckCircle2 size={13} className="text-jade" />}
                        <strong>{code}</strong>
                        <span>{tMeta?.teacherName || ''}</span>
                      </div>
                      <span style={{ fontSize: '0.7rem', color: 'var(--color-text-tertiary)' }}>
                        {isReserve ? 'Reserve' : `${tMeta?.scheduledWeeklyPeriods ?? '?'}p/wk`}
                      </span>
                    </button>
                  );
                })}
              </div>
              {activeSlotAvailability.freeTeacherCodes.length === 0 && (
                <div className="insights-obs-item is-warning">
                  <Info size={15} /> All configured faculty are teaching at this slot.
                </div>
              )}
            </Card>
          ) : (
            <div className="validation-alert-banner is-warning">
              <Info size={16} /> No slot availability data found for {subDayFilter}.
            </div>
          )}
        </div>
      )}
    </div>
  );
};
