import React, { useMemo, useState } from 'react';
import {
  AlertTriangle,
  ChevronDown,
  ChevronRight,
  Search,
  X,
} from 'lucide-react';
import { Badge } from '../common/Badge';
import { Button } from '../common/Button';
import { Card } from '../common/Card';
import type { ViolationDetailItem } from '../../api/types';
import {
  EMPTY_VIOLATION_FILTERS,
  UNASSIGNED_GROUP,
  groupAndFilterViolations,
  type ViolationFilters,
} from '../../utils/violationGrouping';

export interface GroupedRuleVerificationProps {
  violations: ViolationDetailItem[];
  onNavigateToViolation: (v: ViolationDetailItem) => void;
}

export const GroupedRuleVerification: React.FC<GroupedRuleVerificationProps> = ({
  violations,
  onNavigateToViolation,
}) => {
  const [filters, setFilters] = useState<ViolationFilters>(EMPTY_VIOLATION_FILTERS);

  const grouped = useMemo(
    () => groupAndFilterViolations(violations, filters),
    [violations, filters]
  );

  // Track user toggle overrides by node key (keeps large lists fast and clean)
  const [expandedClasses, setExpandedClasses] = useState<Record<string, boolean>>(() => {
    const initial: Record<string, boolean> = {};
    if (grouped.totalCount <= 25) {
      for (const c of grouped.classes) initial[c.classGroup] = true;
    } else if (grouped.classes.length > 0) {
      initial[grouped.classes[0].classGroup] = true;
    }
    return initial;
  });

  const [expandedSubjects, setExpandedSubjects] = useState<Record<string, boolean>>(() => {
    const initial: Record<string, boolean> = {};
    if (grouped.totalCount <= 25) {
      for (const c of grouped.classes) {
        for (const s of c.subjects) {
          initial[`${c.classGroup}::${s.subjectGroup}`] = true;
        }
      }
    }
    return initial;
  });

  const hasActiveFilters =
    filters.search.trim().length > 0 ||
    filters.classGroup !== '' ||
    filters.subjectGroup !== '' ||
    filters.ruleId !== '' ||
    filters.day !== '' ||
    filters.severity !== 'ALL';

  const handleToggleClass = (classKey: string) => {
    setExpandedClasses((prev) => ({ ...prev, [classKey]: !prev[classKey] }));
  };

  const handleToggleSubject = (subjKey: string) => {
    setExpandedSubjects((prev) => ({ ...prev, [subjKey]: !prev[subjKey] }));
  };

  const handleExpandAll = () => {
    const nextCls: Record<string, boolean> = {};
    const nextSubj: Record<string, boolean> = {};
    for (const c of grouped.classes) {
      nextCls[c.classGroup] = true;
      for (const s of c.subjects) {
        nextSubj[`${c.classGroup}::${s.subjectGroup}`] = true;
      }
    }
    setExpandedClasses(nextCls);
    setExpandedSubjects(nextSubj);
  };

  const handleCollapseAll = () => {
    setExpandedClasses({});
    setExpandedSubjects({});
  };

  const handleClearFilters = () => {
    setFilters(EMPTY_VIOLATION_FILTERS);
  };

  const formatClassHeading = (classGroup: string) =>
    classGroup === UNASSIGNED_GROUP ? UNASSIGNED_GROUP : `Class ${classGroup}`;

  return (
    <Card
      title={
        <span className="card-title-cluster">
          <AlertTriangle
            size={18}
            className={grouped.hardCount > 0 ? 'text-terracotta' : 'text-gold'}
          />
          <span>Flagged Schedule Items ({grouped.totalCount})</span>
        </span>
      }
      subtitle="Organized by Class → Subject → Rule → Day → Period. Click any item to jump to its slot in the timetable matrix."
      headerRight={
        <div className="grv-header-badges">
          <Badge variant={grouped.hardCount > 0 ? 'crimson' : 'jade'} size="sm">
            Hard: {grouped.hardCount}
          </Badge>
          <Badge variant={grouped.softCount > 0 ? 'gold' : 'neutral'} size="sm">
            Soft: {grouped.softCount}
          </Badge>
          <Button variant="ghost" size="sm" onClick={handleExpandAll}>
            Expand All
          </Button>
          <Button variant="ghost" size="sm" onClick={handleCollapseAll}>
            Collapse All
          </Button>
        </div>
      }
      accentBorder={grouped.hardCount > 0 ? 'terracotta' : 'default'}
    >
      {/* Filters */}
      <div className="grv-filters" role="region" aria-label="Rule verification filters">
        <div className="grv-search-wrap">
          <Search size={14} className="grv-search-icon" />
          <input
            type="search"
            aria-label="Search flagged items"
            placeholder="Search class, subject, teacher, rule, reason..."
            value={filters.search}
            onChange={(e) => setFilters((prev) => ({ ...prev, search: e.target.value }))}
            className="grv-input grv-input--search"
          />
        </div>

        <select
          aria-label="Filter by class"
          value={filters.classGroup}
          onChange={(e) => setFilters((prev) => ({ ...prev, classGroup: e.target.value }))}
          className="grv-select"
        >
          <option value="">All Classes</option>
          {grouped.options.classes.map((c) => (
            <option key={c} value={c}>
              {c === UNASSIGNED_GROUP ? UNASSIGNED_GROUP : `Class ${c}`}
            </option>
          ))}
        </select>

        <select
          aria-label="Filter by subject"
          value={filters.subjectGroup}
          onChange={(e) => setFilters((prev) => ({ ...prev, subjectGroup: e.target.value }))}
          className="grv-select"
        >
          <option value="">All Subjects</option>
          {grouped.options.subjects.map((s) => (
            <option key={s} value={s}>
              {s}
            </option>
          ))}
        </select>

        <select
          aria-label="Filter by rule ID"
          value={filters.ruleId}
          onChange={(e) => setFilters((prev) => ({ ...prev, ruleId: e.target.value }))}
          className="grv-select"
        >
          <option value="">All Rules</option>
          {grouped.options.rules.map((r) => (
            <option key={r} value={r}>
              {r}
            </option>
          ))}
        </select>

        <select
          aria-label="Filter by day"
          value={filters.day}
          onChange={(e) => setFilters((prev) => ({ ...prev, day: e.target.value }))}
          className="grv-select"
        >
          <option value="">All Days</option>
          {grouped.options.days.map((d) => (
            <option key={d} value={d}>
              {d}
            </option>
          ))}
        </select>

        <select
          aria-label="Filter by severity"
          value={filters.severity}
          onChange={(e) =>
            setFilters((prev) => ({
              ...prev,
              severity: e.target.value as ViolationFilters['severity'],
            }))
          }
          className="grv-select"
        >
          <option value="ALL">All Types</option>
          <option value="HARD">Mandatory (Hard)</option>
          <option value="SOFT">Preference (Soft)</option>
        </select>

        {hasActiveFilters && (
          <Button variant="secondary" size="sm" onClick={handleClearFilters}>
            <X size={13} /> Clear
          </Button>
        )}
      </div>

      {hasActiveFilters && (
        <div className="grv-filter-summary">
          Showing <strong>{grouped.filteredCount}</strong> of <strong>{grouped.totalCount}</strong> flagged items
          (Hard: {grouped.filteredHardCount}, Soft: {grouped.filteredSoftCount})
        </div>
      )}

      {/* Hierarchy: Class -> Subject -> Rule -> Day -> Period */}
      {grouped.classes.length === 0 ? (
        <div className="grv-empty">No flagged items match the current filters.</div>
      ) : (
        <div className="grv-tree">
          {grouped.classes.map((cls) => {
            const isClassOpen = hasActiveFilters ? true : Boolean(expandedClasses[cls.classGroup]);
            return (
              <div
                key={cls.classGroup}
                className={`grv-class-group ${cls.hardCount > 0 ? 'has-hard' : ''}`}
              >
                <button
                  type="button"
                  className="grv-class-header"
                  onClick={() => handleToggleClass(cls.classGroup)}
                  aria-expanded={isClassOpen}
                >
                  <span className="grv-header-left">
                    {isClassOpen ? <ChevronDown size={15} /> : <ChevronRight size={15} />}
                    <span className="grv-class-title">{formatClassHeading(cls.classGroup)}</span>
                  </span>
                  <span className="grv-header-counts">
                    {cls.hardCount > 0 && (
                      <Badge variant="crimson" size="sm">
                        {cls.hardCount} Hard
                      </Badge>
                    )}
                    {cls.softCount > 0 && (
                      <Badge variant="gold" size="sm">
                        {cls.softCount} Soft
                      </Badge>
                    )}
                    <Badge variant="neutral" size="sm">
                      {cls.totalCount} {cls.totalCount === 1 ? 'item' : 'items'}
                    </Badge>
                  </span>
                </button>

                {isClassOpen && (
                  <div className="grv-class-body">
                    {cls.subjects.map((subj) => {
                      const subjKey = `${cls.classGroup}::${subj.subjectGroup}`;
                      const isSubjOpen = hasActiveFilters ? true : Boolean(expandedSubjects[subjKey]);
                      return (
                        <div key={subjKey} className="grv-subject-group">
                          <button
                            type="button"
                            className="grv-subject-header"
                            onClick={() => handleToggleSubject(subjKey)}
                            aria-expanded={isSubjOpen}
                          >
                            <span className="grv-header-left">
                              {isSubjOpen ? <ChevronDown size={14} /> : <ChevronRight size={14} />}
                              <span className="grv-subject-title">{subj.subjectGroup}</span>
                            </span>
                            <span className="grv-header-counts">
                              {subj.hardCount > 0 && (
                                <Badge variant="crimson" size="sm">
                                  {subj.hardCount} Hard
                                </Badge>
                              )}
                              <Badge variant="neutral" size="sm">
                                {subj.totalCount}
                              </Badge>
                            </span>
                          </button>

                          {isSubjOpen && (
                            <div className="grv-subject-body">
                              {subj.rules.map((rule) => (
                                <div key={`${subjKey}::${rule.ruleId}`} className="grv-rule-group">
                                  <div className="grv-rule-header">
                                    <span className="grv-header-left">
                                      <code className={`grv-rule-code ${rule.severity === 'HARD' ? 'is-hard' : 'is-soft'}`}>
                                        {rule.ruleId}
                                      </code>
                                      <span className="grv-rule-title">{rule.ruleName}</span>
                                    </span>
                                    <span className="grv-header-counts">
                                      <Badge variant={rule.severity === 'HARD' ? 'crimson' : 'gold'} size="sm">
                                        {rule.severity === 'HARD' ? 'Mandatory' : 'Preference'}
                                      </Badge>
                                      <Badge variant="neutral" size="sm">
                                        {rule.totalCount}
                                      </Badge>
                                    </span>
                                  </div>

                                  <div className="grv-entries-list">
                                    {rule.entries.map(({ item: v, index }) => {
                                      const periodLabel = v.period
                                        ? v.period.startsWith('P') || v.period.toLowerCase().includes('period') || v.period === 'N/A' || v.period === '-'
                                          ? v.period
                                          : `Period ${v.period}`
                                        : '';
                                      const showAffectedClasses =
                                        cls.classGroup === UNASSIGNED_GROUP && v.className;
                                      const showAffectedSubjects =
                                        subj.subjectGroup === UNASSIGNED_GROUP && v.subject;
                                      return (
                                        <button
                                          key={index}
                                          type="button"
                                          className="grv-entry-row"
                                          onClick={() => onNavigateToViolation(v)}
                                          title="Click to jump to this slot in the timetable matrix"
                                        >
                                          <div className="grv-entry-row__meta">
                                            <span className="grv-entry-slot">
                                              <strong>{v.day || UNASSIGNED_GROUP}</strong>
                                              {periodLabel ? ` · ${periodLabel}` : ''}
                                            </span>
                                            {v.teacher && (
                                              <span className="grv-entry-chip">Teacher: {v.teacher}</span>
                                            )}
                                            {showAffectedClasses && (
                                              <span className="grv-entry-chip">Classes: {v.className}</span>
                                            )}
                                            {showAffectedSubjects && (
                                              <span className="grv-entry-chip">Subjects: {v.subject}</span>
                                            )}
                                          </div>
                                          <div className="grv-entry-row__reason">
                                            {v.reason}
                                            {v.conflictingAssignments && (
                                              <span className="grv-entry-row__conflict">
                                                {' '}— {v.conflictingAssignments}
                                              </span>
                                            )}
                                          </div>
                                        </button>
                                      );
                                    })}
                                  </div>
                                </div>
                              ))}
                            </div>
                          )}
                        </div>
                      );
                    })}
                  </div>
                )}
              </div>
            );
          })}
        </div>
      )}
    </Card>
  );
};

export default GroupedRuleVerification;
