import React, { useState } from 'react';
import {
  AlertTriangle,
  Check,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Eye,
  Info,
  ShieldCheck,
  StopCircle,
  Wrench,
  X,
} from 'lucide-react';
import { Badge } from '../common/Badge';
import { Button } from '../common/Button';
import { LoadingSpinner } from '../common/LoadingSpinner';
import type { ExperienceMode } from '../../utils/experienceMode';
import type { RepairPreviewResponse } from '../../api/types';
import {
  buildRepairAdminViewModel,
  formatAssignmentSummary,
  formatProtectionDisplay,
  formatSlotDisplay,
  formatStrategyPlainExplanation,
} from '../../utils/plainLanguage';
import { formatRepairStrategyLabel } from '../../utils/studioUtils';

export interface ConflictRepairPanelProps {
  mode: ExperienceMode;
  isRunningRepair: boolean;
  isApplyingRepair: boolean;
  repairPreview: RepairPreviewResponse | null;
  onCancelRepair: () => void;
  onRejectRepair: () => void;
  onApplyRepair: () => void;
  onInspectClassGrid?: (classId: string) => void;
}

export const ConflictRepairPanel: React.FC<ConflictRepairPanelProps> = ({
  mode,
  isRunningRepair,
  isApplyingRepair,
  repairPreview,
  onCancelRepair,
  onRejectRepair,
  onApplyRepair,
  onInspectClassGrid,
}) => {
  const isAdvanced = mode === 'advanced';
  const [showDetailedBreakdown, setShowDetailedBreakdown] = useState<boolean>(true);
  const [showTechnicalDetails, setShowTechnicalDetails] = useState<boolean>(false);

  if (isRunningRepair && !repairPreview) {
    return (
      <div className="repair-preview-panel" data-testid="adaptive-repair-preview-panel">
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: '0.75rem', flexWrap: 'wrap' }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: '0.6rem' }}>
            <LoadingSpinner size="sm" />
            <div>
              <strong>
                {isAdvanced ? 'Running Hybrid Adaptive Conflict Repair...' : 'Finding the best automatic adjustment...'}
              </strong>
              <div style={{ fontSize: '0.75rem', color: 'var(--color-text-tertiary)' }}>
                {isAdvanced
                  ? 'Executing Strategy A (Local Repair) → Strategy B (Neighbour Expansion) → Strategy C (Global Re-Optimization) with independent H1–H10 check.'
                  : 'Checking nearby periods first so we can fit your change while keeping the rest of the timetable intact.'}
              </div>
            </div>
          </div>
          <Button variant="danger" size="sm" leftIcon={<StopCircle size={13} />} onClick={onCancelRepair}>
            {isAdvanced ? 'Cancel Repair' : 'Stop Search'}
          </Button>
        </div>
      </div>
    );
  }

  if (!repairPreview) {
    return null;
  }

  const vm = buildRepairAdminViewModel(repairPreview, mode);
  const movedAll = repairPreview.movedAssignments ?? [];
  const techExpanded = isAdvanced || showTechnicalDetails;

  return (
    <div className="repair-preview-panel" data-testid="adaptive-repair-preview-panel">
      {/* Header */}
      <div className="repair-preview-header">
        <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', flexWrap: 'wrap' }}>
          <Wrench size={17} className="text-brand" />
          <strong style={{ fontSize: '0.96rem' }}>{vm.statusBanner.headline}</strong>
          <Badge variant={vm.statusBanner.badgeVariant} size="sm">
            {vm.statusBanner.badgeLabel}
          </Badge>
          {isAdvanced && (
            <>
              <Badge variant="neutral" size="sm">
                {formatRepairStrategyLabel(repairPreview.strategyUsed)}
              </Badge>
              {repairPreview.independentValidationPassed && (
                <Badge variant="jade" size="sm">
                  Independently Validated (H1–H10)
                </Badge>
              )}
            </>
          )}
        </div>

        <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
          {isAdvanced && (
            <span style={{ fontSize: '0.74rem', color: 'var(--color-text-tertiary)' }}>
              {repairPreview.totalElapsedMs} ms • Base Rev {repairPreview.baseRevision}
            </span>
          )}
          <Button variant="ghost" size="sm" onClick={onRejectRepair} disabled={isApplyingRepair} title="Close proposal">
            <X size={14} />
          </Button>
        </div>
      </div>

      {/* Primary Status Alert */}
      <div className={`validation-alert-banner ${repairPreview.canApply ? 'is-pass' : 'is-fail'}`} style={{ margin: 0 }}>
        {repairPreview.canApply ? (
          <CheckCircle2 size={16} className="text-jade" />
        ) : (
          <AlertTriangle size={16} className="text-crimson" />
        )}
        <span>{isAdvanced ? repairPreview.message : vm.statusBanner.summaryText}</span>
      </div>

      {/* Plain-language 5-Question Administrator Summary */}
      <div className="repair-admin-story-grid">
        <div className="repair-story-card">
          <div className="repair-story-card__eyebrow">1. Problem Identified</div>
          <p className="repair-story-card__main">{vm.whatHappened}</p>
          <p className="repair-story-card__sub">
            <strong>Why this happened:</strong> {vm.whyItHappened}
          </p>
        </div>

        <div className="repair-story-card">
          <div className="repair-story-card__eyebrow">2. What We Recommend</div>
          <p className="repair-story-card__main">
            {repairPreview.canApply
              ? formatStrategyPlainExplanation(repairPreview.strategyUsed, mode)
              : 'No automatic change can safely satisfy all mandatory rules right now.'}
          </p>
          <p className="repair-story-card__sub">
            {repairPreview.canApply ? (
              <>
                Affects <strong>{repairPreview.affectedClasses.length}</strong> class(es) and{' '}
                <strong>{repairPreview.affectedTeachers.length}</strong> teacher(s) across{' '}
                <strong>{repairPreview.metrics.changedAssignmentsCount}</strong> period slot(s). Your active timetable
                will not change unless you approve below.
              </>
            ) : (
              'Your current active timetable remains untouched. Try picking another period or relaxing a period lock.'
            )}
          </p>
        </div>
      </div>

      {/* 3. What Will Change */}
      {movedAll.length > 0 && (
        <div className="repair-section-box">
          <div className="repair-section-box__head">
            <div>
              <strong>3. What Will Change ({movedAll.length} period slot{movedAll.length === 1 ? '' : 's'})</strong>
              <div style={{ fontSize: '0.75rem', color: 'var(--color-text-secondary)', marginTop: '0.15rem' }}>
                <span>
                  <strong>Classes affected:</strong> {repairPreview.affectedClasses.join(', ') || 'None'}
                </span>
                <span> • </span>
                <span>
                  <strong>Teachers affected:</strong> {repairPreview.affectedTeachers.join(', ') || 'None'}
                </span>
              </div>
            </div>

            <Button
              variant="outline"
              size="sm"
              leftIcon={<Eye size={13} />}
              onClick={() => setShowDetailedBreakdown((prev) => !prev)}
            >
              {showDetailedBreakdown ? 'Hide Period Details' : 'Review Changes'}
            </Button>
          </div>

          {showDetailedBreakdown && (
            <div style={{ overflowX: 'auto', marginTop: '0.55rem' }}>
              <table className="repair-delta-table">
                <thead>
                  <tr>
                    <th>Change Type</th>
                    <th>Class</th>
                    <th>Day &amp; Period</th>
                    <th>Current Period</th>
                    <th>Proposed New Period</th>
                    {isAdvanced && <th>Protection</th>}
                  </tr>
                </thead>
                <tbody>
                  {movedAll.map((delta, idx) => {
                    const isReq = delta.role === 'REQUESTED_EDIT';
                    const protInfo = formatProtectionDisplay(delta.protectionLevel, mode);
                    return (
                      <tr key={`${delta.classId}-${delta.day}-${delta.period}-${idx}`}>
                        <td>
                          <Badge variant={isReq ? 'jade' : 'neutral'} size="sm">
                            {isAdvanced
                              ? isReq
                                ? 'REQUESTED_EDIT'
                                : 'Repair Move'
                              : isReq
                              ? 'Your Requested Edit'
                              : 'Needed Adjustment'}
                          </Badge>
                        </td>
                        <td>
                          {onInspectClassGrid ? (
                            <button
                              type="button"
                              className="inline-link-btn"
                              onClick={() => onInspectClassGrid(delta.classId)}
                              title={`Jump to Class ${delta.classDisplayName}`}
                            >
                              {delta.classDisplayName}
                            </button>
                          ) : (
                            <strong>{delta.classDisplayName}</strong>
                          )}
                        </td>
                        <td>
                          <strong>{formatSlotDisplay(delta.day, delta.period)}</strong>
                          {delta.timing ? (
                            <span style={{ display: 'block', fontSize: '0.69rem', color: 'var(--color-text-tertiary)' }}>
                              {delta.timing}
                            </span>
                          ) : null}
                        </td>
                        <td>{formatAssignmentSummary(delta.previousAssignment)}</td>
                        <td>
                          <strong>{formatAssignmentSummary(delta.proposedAssignment)}</strong>
                        </td>
                        {isAdvanced && (
                          <td>
                            <Badge
                              variant={
                                delta.protectionLevel === 'HARD_LOCK'
                                  ? 'crimson'
                                  : delta.protectionLevel === 'PROTECTED'
                                  ? 'gold'
                                  : 'neutral'
                              }
                              size="sm"
                            >
                              {protInfo.badgeLabel}
                            </Badge>
                          </td>
                        )}
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}
        </div>
      )}

      {/* 4. Impact Summary */}
      <div className="repair-section-box">
        <div className="repair-section-box__head">
          <strong>4. Impact on the Timetable</strong>
          <Badge variant={vm.impact.stillValid ? 'jade' : 'crimson'} size="sm">
            {vm.impact.stillValid ? 'Valid & Rule-Safe' : 'Needs Attention'}
          </Badge>
        </div>

        <ul className="repair-impact-list">
          <li>
            <ShieldCheck size={14} className={vm.impact.stillValid ? 'text-jade' : 'text-crimson'} />
            <span>
              <strong>Validity:</strong> {vm.impact.validityLabel}
            </span>
          </li>
          <li>
            <CheckCircle2 size={14} className={repairPreview.conflicts.remainingCount === 0 ? 'text-jade' : 'text-gold'} />
            <span>
              <strong>Conflicts:</strong> {vm.impact.conflictsResolvedText} {vm.impact.remainingConflictsText}
            </span>
          </li>
          <li>
            <Info size={14} className="text-gold" />
            <span>
              <strong>Protected Periods:</strong> {vm.impact.protectedMovedText}
            </span>
          </li>
          <li>
            <Info size={14} className="text-brand" />
            <span>
              <strong>Schedule Quality:</strong> {vm.impact.qualityEffectText}
            </span>
          </li>
        </ul>
      </div>

      {/* Expandable Technical Details (progressive disclosure) */}
      <details
        className="swap-existing-warnings"
        open={techExpanded}
        onToggle={(e) => setShowTechnicalDetails((e.target as HTMLDetailsElement).open)}
      >
        <summary>
          {techExpanded ? <ChevronDown size={14} /> : <ChevronRight size={14} />}
          <span>
            Technical Details (Constraint IDs, Solver Status, Penalty Deltas &amp; Validation Trace)
          </span>
        </summary>
        <div style={{ marginTop: '0.55rem', display: 'flex', flexDirection: 'column', gap: '0.55rem' }}>
          <div className="repair-conflict-summary-grid">
            <div className="repair-stat-tile">
              <div className="repair-stat-tile__label">Solver Status</div>
              <div className="repair-stat-tile__value">{repairPreview.repairStatus}</div>
            </div>
            <div className="repair-stat-tile">
              <div className="repair-stat-tile__label">Pre-Existing Conflicts</div>
              <div className="repair-stat-tile__value">{repairPreview.conflicts.preExistingCount}</div>
            </div>
            <div className="repair-stat-tile">
              <div className="repair-stat-tile__label">Introduced By Edit</div>
              <div className="repair-stat-tile__value text-crimson">{repairPreview.conflicts.introducedByEditCount}</div>
            </div>
            <div className="repair-stat-tile">
              <div className="repair-stat-tile__label">Resolved / Remaining</div>
              <div className="repair-stat-tile__value">
                {repairPreview.conflicts.resolvedCount} / {repairPreview.conflicts.remainingCount}
              </div>
            </div>
            <div className="repair-stat-tile">
              <div className="repair-stat-tile__label">Moved Breakdown</div>
              <div className="repair-stat-tile__value">
                {repairPreview.metrics.changedAssignmentsCount}{' '}
                <span style={{ fontSize: '0.7rem', fontWeight: 400, color: 'var(--color-text-tertiary)' }}>
                  ({repairPreview.metrics.protectedAssignmentsMovedCount} Prot / {repairPreview.metrics.flexibleAssignmentsMovedCount} Flex)
                </span>
              </div>
            </div>
            <div className="repair-stat-tile">
              <div className="repair-stat-tile__label">Soft Δ (S1/S2/S4)</div>
              <div className="repair-stat-tile__value" style={{ fontSize: '0.84rem' }}>
                {repairPreview.metrics.softPenaltyDelta > 0 ? '+' : ''}
                {repairPreview.metrics.softPenaltyDelta} (S1 {repairPreview.metrics.s1Delta >= 0 ? `+${repairPreview.metrics.s1Delta}` : repairPreview.metrics.s1Delta}, S2 {repairPreview.metrics.s2Delta >= 0 ? `+${repairPreview.metrics.s2Delta}` : repairPreview.metrics.s2Delta}, S4 {repairPreview.metrics.s4Delta >= 0 ? `+${repairPreview.metrics.s4Delta}` : repairPreview.metrics.s4Delta})
              </div>
            </div>
          </div>

          <div style={{ fontSize: '0.73rem', color: 'var(--color-text-tertiary)' }}>
            Strategy: <strong>{formatStrategyPlainExplanation(repairPreview.strategyUsed, 'advanced')}</strong> • Elapsed:{' '}
            {repairPreview.totalElapsedMs} ms • Base Rev {repairPreview.baseRevision} • Independent H1–H10 check:{' '}
            {repairPreview.independentValidationPassed ? 'PASS' : 'FAIL'} • S3, S5, S6 remain NOT EVALUATED.
          </div>

          {repairPreview.conflicts.introducedByEditConflicts.map((c, i) => (
            <div key={`intro-${i}`} style={{ fontSize: '0.75rem' }}>
              <strong>[Introduced • {c.constraintId}]</strong> {c.day} P{c.period} • {c.className} • {c.teacher}: {c.reason}
            </div>
          ))}
          {repairPreview.conflicts.preExistingConflicts.map((c, i) => (
            <div key={`pre-${i}`} style={{ fontSize: '0.75rem' }}>
              <strong>[Pre-Existing • {c.constraintId}]</strong> {c.day} P{c.period} • {c.className}: {c.reason}
            </div>
          ))}
          {repairPreview.attemptHistory.map((att, i) => (
            <div key={`att-${i}`} style={{ fontSize: '0.74rem', color: 'var(--color-text-tertiary)' }}>
              <strong>{formatRepairStrategyLabel(att.strategy)}:</strong> {att.status} ({att.elapsedMs} ms,{' '}
              {att.unlockedSlotsCount} unlocked slots, {att.variablesCount} vars) — {att.detail}
            </div>
          ))}
        </div>
      </details>

      {/* 5. Administrator Actions */}
      <div className="swap-preview-actions">
        <Button
          variant="outline"
          size="sm"
          leftIcon={<Eye size={14} />}
          onClick={() => setShowDetailedBreakdown((prev) => !prev)}
          disabled={isApplyingRepair || movedAll.length === 0}
        >
          {showDetailedBreakdown ? 'Hide Period Table' : 'Review Changes'}
        </Button>
        <Button
          variant="outline"
          size="sm"
          leftIcon={<X size={14} />}
          onClick={onRejectRepair}
          disabled={isApplyingRepair}
        >
          {isAdvanced ? 'Reject Repair' : 'Reject Changes'}
        </Button>
        <Button
          variant="primary"
          size="sm"
          leftIcon={<Check size={14} />}
          onClick={onApplyRepair}
          disabled={!vm.canApprove || isApplyingRepair}
          isLoading={isApplyingRepair}
        >
          {isAdvanced ? 'Apply Repair' : 'Apply Changes'}
        </Button>
      </div>
    </div>
  );
};
