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
  isRunningRepair: boolean;
  isApplyingRepair: boolean;
  repairPreview: RepairPreviewResponse | null;
  onCancelRepair: () => void;
  onRejectRepair: () => void;
  onApplyRepair: () => void;
  onInspectClassGrid?: (classId: string) => void;
}

export const ConflictRepairPanel: React.FC<ConflictRepairPanelProps> = ({
  isRunningRepair,
  isApplyingRepair,
  repairPreview,
  onCancelRepair,
  onRejectRepair,
  onApplyRepair,
  onInspectClassGrid,
}) => {
  const [showDetailedBreakdown, setShowDetailedBreakdown] = useState<boolean>(true);
  const [showTechnicalDetails, setShowTechnicalDetails] = useState<boolean>(false);

  if (isRunningRepair && !repairPreview) {
    return (
      <div className="repair-preview-panel" data-testid="adaptive-repair-preview-panel">
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: '0.75rem', flexWrap: 'wrap' }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: '0.6rem' }}>
            <LoadingSpinner size="sm" />
            <div>
              <strong>Finding Automatic Conflict-Free Adjustment...</strong>
              <div style={{ fontSize: '0.75rem', color: 'var(--color-text-tertiary)' }}>
                Checking directly connected classes and nearby periods first while preserving your active timetable until approved.
              </div>
            </div>
          </div>
          <Button variant="danger" size="sm" leftIcon={<StopCircle size={13} />} onClick={onCancelRepair}>
            Stop Search
          </Button>
        </div>
      </div>
    );
  }

  if (!repairPreview) {
    return null;
  }

  const vm = buildRepairAdminViewModel(repairPreview);
  const movedAll = repairPreview.movedAssignments ?? [];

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
          {repairPreview.independentValidationPassed && (
            <Badge variant="jade" size="sm">
              Verified Valid
            </Badge>
          )}
        </div>

        <Button variant="ghost" size="sm" onClick={onRejectRepair} disabled={isApplyingRepair} title="Close proposal">
          <X size={14} />
        </Button>
      </div>

      {/* Primary Outcome Banner */}
      <div className={`validation-alert-banner ${repairPreview.canApply ? 'is-pass' : 'is-fail'}`} style={{ margin: 0 }}>
        {repairPreview.canApply ? (
          <CheckCircle2 size={16} className="text-jade" />
        ) : (
          <AlertTriangle size={16} className="text-crimson" />
        )}
        <span>{vm.statusBanner.summaryText}</span>
      </div>

      {/* Section 1 & 2: Your Requested Edit + Problem Identified */}
      <div className="repair-admin-story-grid">
        <div className="repair-story-card">
          <div className="repair-story-card__eyebrow">Your Requested Edit</div>
          <p className="repair-story-card__main">{vm.yourRequestedEdit}</p>
          <p className="repair-story-card__sub">
            Your active timetable stays unchanged unless you explicitly click <strong>Apply Changes</strong> below.
          </p>
        </div>

        <div className="repair-story-card">
          <div className="repair-story-card__eyebrow">Problem Identified</div>
          <p className="repair-story-card__main">{vm.whatHappened}</p>
          <p className="repair-story-card__sub">
            <strong>Origin:</strong> {vm.whyItHappened}
          </p>
        </div>
      </div>

      {/* Section 3 & 4: Changes Needed to Fix the Timetable + Other Affected Classes and Teachers */}
      <div className="repair-admin-story-grid">
        <div className="repair-story-card">
          <div className="repair-story-card__eyebrow">Changes Needed to Fix the Timetable</div>
          <p className="repair-story-card__main">
            {repairPreview.canApply
              ? formatStrategyPlainExplanation(repairPreview.strategyUsed)
              : 'No automatic adjustment could satisfy all mandatory school rules right now.'}
          </p>
          <p className="repair-story-card__sub">
            {repairPreview.canApply ? (
              <>
                Proposed changes touch <strong>{repairPreview.metrics.changedAssignmentsCount}</strong> period slot(s):{' '}
                <strong>{vm.requestedChanges.length}</strong> from your request and{' '}
                <strong>{vm.cascadeAdjustments.length}</strong> supporting adjustment(s).
              </>
            ) : (
              'Your current timetable was not modified. Try selecting another slot or relaxing a period lock.'
            )}
          </p>
        </div>

        <div className="repair-story-card">
          <div className="repair-story-card__eyebrow">Other Affected Classes and Teachers</div>
          <p className="repair-story-card__main">
            {repairPreview.canApply
              ? `${repairPreview.affectedClasses.length} total class(es) and ${repairPreview.affectedTeachers.length} total teacher(s)`
              : '0 classes changed (no valid repair applied)'}
          </p>
          <p className="repair-story-card__sub">
            <strong>Other classes shifted:</strong>{' '}
            {vm.otherAffectedClasses.length > 0 ? vm.otherAffectedClasses.join(', ') : 'None besides your target class'}
            {' • '}
            <strong>Teachers involved:</strong>{' '}
            {repairPreview.affectedTeachers.length > 0 ? repairPreview.affectedTeachers.join(', ') : 'None'}
          </p>
        </div>
      </div>

      {/* Section 5: Before and After Table (Review Changes) */}
      {movedAll.length > 0 && (
        <div className="repair-section-box">
          <div className="repair-section-box__head">
            <div>
              <strong>Before and After ({movedAll.length} period slot{movedAll.length === 1 ? '' : 's'})</strong>
              <div style={{ fontSize: '0.75rem', color: 'var(--color-text-secondary)', marginTop: '0.15rem' }}>
                <span>
                  <strong>All Classes:</strong> {repairPreview.affectedClasses.join(', ') || 'None'}
                </span>
                <span> • </span>
                <span>
                  <strong>Periods:</strong> {repairPreview.affectedPeriods.join(', ') || 'None'}
                </span>
              </div>
            </div>

            <Button
              variant="outline"
              size="sm"
              leftIcon={<Eye size={13} />}
              onClick={() => setShowDetailedBreakdown((prev) => !prev)}
            >
              {showDetailedBreakdown ? 'Hide Before & After' : 'Show Before & After'}
            </Button>
          </div>

          {showDetailedBreakdown && (
            <div style={{ overflowX: 'auto', marginTop: '0.55rem' }}>
              <table className="repair-delta-table">
                <thead>
                  <tr>
                    <th>Change Role</th>
                    <th>Class</th>
                    <th>Day &amp; Period</th>
                    <th>Before</th>
                    <th>After</th>
                    <th>Protection</th>
                  </tr>
                </thead>
                <tbody>
                  {movedAll.map((delta, idx) => {
                    const isReq = delta.role === 'REQUESTED_EDIT';
                    const protInfo = formatProtectionDisplay(delta.protectionLevel);
                    return (
                      <tr key={`${delta.classId}-${delta.day}-${delta.period}-${idx}`}>
                        <td>
                          <Badge variant={isReq ? 'jade' : 'neutral'} size="sm">
                            {isReq ? 'Your Requested Edit' : 'Needed Adjustment'}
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
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}
        </div>
      )}

      {/* Impact Check */}
      <div className="repair-section-box">
        <div className="repair-section-box__head">
          <strong>Review Changes &amp; Impact Check</strong>
          <Badge variant={vm.impact.stillValid ? 'jade' : 'crimson'} size="sm">
            {vm.impact.stillValid ? 'Valid & Rule-Safe' : 'Needs Attention'}
          </Badge>
        </div>

        <ul className="repair-impact-list">
          <li>
            <ShieldCheck size={14} className={vm.impact.stillValid ? 'text-jade' : 'text-crimson'} />
            <span>
              <strong>Rule Check:</strong> {vm.impact.validityLabel}
            </span>
          </li>
          <li>
            <CheckCircle2 size={14} className={repairPreview.conflicts.remainingCount === 0 ? 'text-jade' : 'text-gold'} />
            <span>
              <strong>Conflicts:</strong> {vm.impact.conflictsResolvedText} {vm.impact.remainingConflictsText}
              {repairPreview.conflicts.preExistingCount > 0
                ? ` (${repairPreview.conflicts.preExistingCount} conflict(s) existed beforehand; ${repairPreview.conflicts.introducedByEditCount} introduced by this edit.)`
                : ''}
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
              <strong>Schedule Balance:</strong> {vm.impact.qualityEffectText}
            </span>
          </li>
        </ul>
      </div>

      {/* Collapsed-by-Default Expandable Technical Details */}
      <details
        className="swap-existing-warnings"
        open={showTechnicalDetails}
        onToggle={(e) => setShowTechnicalDetails((e.target as HTMLDetailsElement).open)}
      >
        <summary>
          {showTechnicalDetails ? <ChevronDown size={14} /> : <ChevronRight size={14} />}
          <span>
            Technical Details (Constraint IDs, Repair Strategy, Penalty Deltas &amp; Validation Trace)
          </span>
        </summary>
        <div style={{ marginTop: '0.55rem', display: 'flex', flexDirection: 'column', gap: '0.55rem' }}>
          <div className="repair-conflict-summary-grid">
            <div className="repair-stat-tile">
              <div className="repair-stat-tile__label">Generation Status</div>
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
              <div className="repair-stat-tile__label">Protection Breakdown</div>
              <div className="repair-stat-tile__value">
                {repairPreview.metrics.changedAssignmentsCount}{' '}
                <span style={{ fontSize: '0.7rem', fontWeight: 400, color: 'var(--color-text-tertiary)' }}>
                  ({repairPreview.metrics.protectedAssignmentsMovedCount} Protected /{' '}
                  {repairPreview.metrics.flexibleAssignmentsMovedCount} Flexible)
                </span>
              </div>
            </div>
            <div className="repair-stat-tile">
              <div className="repair-stat-tile__label">Preference Impact (S1/S2/S4)</div>
              <div className="repair-stat-tile__value" style={{ fontSize: '0.84rem' }}>
                {repairPreview.metrics.softPenaltyDelta > 0 ? '+' : ''}
                {repairPreview.metrics.softPenaltyDelta} (S1{' '}
                {repairPreview.metrics.s1Delta >= 0 ? `+${repairPreview.metrics.s1Delta}` : repairPreview.metrics.s1Delta},
                S2{' '}
                {repairPreview.metrics.s2Delta >= 0 ? `+${repairPreview.metrics.s2Delta}` : repairPreview.metrics.s2Delta},
                S4{' '}
                {repairPreview.metrics.s4Delta >= 0 ? `+${repairPreview.metrics.s4Delta}` : repairPreview.metrics.s4Delta})
              </div>
            </div>
          </div>

          <div style={{ fontSize: '0.73rem', color: 'var(--color-text-tertiary)' }}>
            Strategy: <strong>{formatRepairStrategyLabel(repairPreview.strategyUsed)}</strong> • Elapsed:{' '}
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

      {/* Administrator Approval Actions */}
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
          Reject Changes
        </Button>
        <Button
          variant="primary"
          size="sm"
          leftIcon={<Check size={14} />}
          onClick={onApplyRepair}
          disabled={!vm.canApprove || isApplyingRepair}
          isLoading={isApplyingRepair}
        >
          Apply Changes
        </Button>
      </div>
    </div>
  );
};
