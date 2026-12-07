import React, { useState, useEffect, useCallback, useRef } from 'react';
import {
  Calendar,
  User,
  Users,
  FileSpreadsheet,
  FileText,
  FolderOpen,
  Play,
  RotateCcw,
  CheckCircle2,
  AlertTriangle,
  ShieldCheck,
  Award,
  Sparkles,
  StopCircle,
  Edit3,
  Undo2,
  Redo2,
  ArrowLeftRight,
  Check,
  X,
  Info,
  BarChart3,
  Lock,
  Unlock,
  Shield,
  Wrench,
} from 'lucide-react';
import { Button } from '../components/common/Button';
import { Badge } from '../components/common/Badge';
import { Card } from '../components/common/Card';
import { LoadingSpinner, LoadingSkeleton } from '../components/common/LoadingSpinner';
import { EmptyState } from '../components/common/EmptyState';
import { SchedulingInsightsPanel } from '../components/insights/SchedulingInsightsPanel';
import { ApiError, TimetableApiClient } from '../api/client';
import type {
  ScheduleSummaryResponse,
  TimetableGrid,
  TimetableCell,
  SolverJobStatus,
  SolverDiagnosticsReport,
  ScheduleValidationResult,
  ViolationDetailItem,
  ScheduleEditRequest,
  EditPreview,
  DestinationEvaluation,
  SuggestionsResponse,
  ReplacementSuggestion,
  ExportStatus,
  ProtectionLevel,
  ProtectionCounts,
  ScheduleHistoryStatus,
  RepairPreviewResponse,
  RepairTrigger,
} from '../api/types';
import {
  getPeriodNumber,
  resolveClassIdFromList,
  parseViolationTargets,
  isCellHighlighted,
  buildSlotKey,
  getSlotProtectionLevel,
  formatRepairStrategyLabel,
  type HighlightedSlotTarget,
} from '../utils/studioUtils';
import './studio.css';

export interface TimetableStudioViewProps {
  client: TimetableApiClient;
  initialTarget?: { viewMode: 'class' | 'teacher'; id: string } | null;
}

export const TimetableStudioView: React.FC<TimetableStudioViewProps> = ({ client, initialTarget }) => {
  // Mode: 'class' or 'teacher'
  const [viewMode, setViewMode] = useState<'class' | 'teacher'>(initialTarget?.viewMode || 'class');
  const [selectedClass, setSelectedClass] = useState<string>(
    initialTarget?.viewMode === 'class' ? initialTarget.id : '5-A'
  );
  const [selectedTeacher, setSelectedTeacher] = useState<string>(
    initialTarget?.viewMode === 'teacher' ? initialTarget.id : ''
  );

  useEffect(() => {
    if (initialTarget) {
      // oxlint-disable-next-line react/set-state-in-effect
      setViewMode(initialTarget.viewMode);
      if (initialTarget.viewMode === 'class') {
        setSelectedClass(initialTarget.id);
      } else {
        setSelectedTeacher(initialTarget.id);
      }
    }
  }, [initialTarget]);

  // Data states
  const [summary, setSummary] = useState<ScheduleSummaryResponse | null>(null);
  const [currentGrid, setCurrentGrid] = useState<TimetableGrid | null>(null);
  const [validation, setValidation] = useState<ScheduleValidationResult | null>(null);
  const [solverStatus, setSolverStatus] = useState<SolverJobStatus | null>(null);
  const [solveDiagnostics, setSolveDiagnostics] = useState<SolverDiagnosticsReport | null>(null);
  const prevSolverJobStatusRef = useRef<string | null>(null);

  // Loading & Diagnostics states
  const [isLoadingSummary, setIsLoadingSummary] = useState<boolean>(true);
  const [isLoadingGrid, setIsLoadingGrid] = useState<boolean>(false);
  const [highlightedCells, setHighlightedCells] = useState<HighlightedSlotTarget[]>([]);
  const [violationContextBanner, setViolationContextBanner] = useState<{
    constraintId: string;
    title: string;
    classIds: string[];
    slots: HighlightedSlotTarget[];
  } | null>(null);
  const [activeTab, setActiveTab] = useState<'grid' | 'diagnostics' | 'insights'>('grid');
  const [folderOpenNotice, setFolderOpenNotice] = useState<string | null>(null);
  const [exportingType, setExportingType] = useState<string | null>(null);
  const [exportNotice, setExportNotice] = useState<{ type: 'success' | 'error'; message: string } | null>(null);
  const [isOpeningFolder, setIsOpeningFolder] = useState<boolean>(false);

  // Manual & Smart Editing States (Phase 1)
  const [isEditMode, setIsEditMode] = useState<boolean>(false);
  const [selectedSourceSlot, setSelectedSourceSlot] = useState<{
    day: string;
    period: number;
    label: string;
    cell: TimetableCell;
  } | null>(null);
  const [selectedTargetSlot, setSelectedTargetSlot] = useState<{
    day: string;
    period: number;
    label: string;
    cell: TimetableCell;
  } | null>(null);
  const [editValidation, setEditValidation] = useState<{
    isValid: boolean;
    checking: boolean;
    errors: string[];
    warnings: string[];
    qualityScore?: number;
    preview?: EditPreview;
  } | null>(null);
  const [destinationsMap, setDestinationsMap] = useState<Record<string, DestinationEvaluation>>({});
  const [isLoadingDestinations, setIsLoadingDestinations] = useState<boolean>(false);
  const [suggestionsOutcome, setSuggestionsOutcome] = useState<SuggestionsResponse | null>(null);
  const [isLoadingSuggestions, setIsLoadingSuggestions] = useState<boolean>(false);
  const [suggestionSubjectFilter, setSuggestionSubjectFilter] = useState<string>('');
  const assistAbortRef = useRef<AbortController | null>(null);

  // Unified Assignment Protection, Adaptive Conflict Repair & Transactional Undo/Redo (Phase 2/3)
  const [protectionsMap, setProtectionsMap] = useState<Record<string, ProtectionLevel>>({});
  const [protectionCounts, setProtectionCounts] = useState<ProtectionCounts>({
    hardLockCount: 0,
    protectedCount: 0,
    totalConfigured: 0,
  });
  const [historyStatus, setHistoryStatus] = useState<ScheduleHistoryStatus>({
    canUndo: false,
    canRedo: false,
    undoDepth: 0,
    redoDepth: 0,
    lastUndoSummary: null,
    lastRedoSummary: null,
  });
  const [repairPreview, setRepairPreview] = useState<RepairPreviewResponse | null>(null);
  const [isRunningRepair, setIsRunningRepair] = useState<boolean>(false);
  const [isApplyingRepair, setIsApplyingRepair] = useState<boolean>(false);
  const [lastAppliedWasRepair, setLastAppliedWasRepair] = useState<boolean>(false);
  const repairAbortRef = useRef<AbortController | null>(null);

  const [isApplyingEdit, setIsApplyingEdit] = useState<boolean>(false);
  const [editSuccessNotice, setEditSuccessNotice] = useState<string | null>(null);
  const noticeTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const [exportStatus, setExportStatus] = useState<ExportStatus | null>(null);
  const [isSyncingExports, setIsSyncingExports] = useState<boolean>(false);

  const showEditSuccessNotice = useCallback((message: string, durationMs = 7000) => {
    if (noticeTimerRef.current) {
      clearTimeout(noticeTimerRef.current);
    }
    setEditSuccessNotice(message);
    noticeTimerRef.current = setTimeout(() => {
      setEditSuccessNotice(null);
      noticeTimerRef.current = null;
    }, durationMs);
  }, []);

  useEffect(() => {
    return () => {
      if (noticeTimerRef.current) {
        clearTimeout(noticeTimerRef.current);
      }
    };
  }, []);

  // Clear slot selection when changing class or perspective
  useEffect(() => {
    assistAbortRef.current?.abort();
    // oxlint-disable-next-line react/set-state-in-effect
    setSelectedSourceSlot(null);
    setSelectedTargetSlot(null);
    setEditValidation(null);
    setDestinationsMap({});
    setSuggestionsOutcome(null);
    setSuggestionSubjectFilter('');
    setRepairPreview(null);
  }, [selectedClass, viewMode]);

  // Disable edit mode if switching to teacher perspective
  useEffect(() => {
    if (viewMode === 'teacher') {
      assistAbortRef.current?.abort();
      // oxlint-disable-next-line react/set-state-in-effect
      setIsEditMode(false);
    }
  }, [viewMode]);

  // 1. Fetch Schedule Summary
  const fetchSummary = useCallback(async () => {
    setIsLoadingSummary(true);
    try {
      const sum = await client.getScheduleSummary();
      setSummary(sum);

      if (sum.available) {
        if (sum.classes && sum.classes.length > 0) {
          const resolvedClass = resolveClassIdFromList(selectedClass, sum.classes);
          if (!selectedClass || !resolvedClass) {
            setSelectedClass(sum.classes[0]);
          } else if (resolvedClass !== selectedClass) {
            setSelectedClass(resolvedClass);
          }
        }
        if (sum.teachers && sum.teachers.length > 0 && !selectedTeacher) {
          setSelectedTeacher(sum.teachers[0].code);
        }
        setExportStatus({
          available: true,
          exportsSynced: Boolean(sum.exportsSynced ?? true),
          syncing: Boolean(sum.exportSyncing ?? false),
          currentRevision: sum.revision ?? 0,
          exportedRevision: sum.exportsSynced ? (sum.revision ?? 0) : 0,
          lastError: null,
        });
        if (sum.history) setHistoryStatus(sum.history);
        if (sum.protectionCounts) setProtectionCounts(sum.protectionCounts);
      }
    } catch (e) {
      console.warn('Failed to fetch schedule summary:', e);
    } finally {
      setIsLoadingSummary(false);
    }
  }, [client, selectedClass, selectedTeacher]);

  // 2. Fetch Solver Status periodically
  const fetchStatus = useCallback(async () => {
    try {
      const status = await client.getSolveStatus();
      const prevStatus = prevSolverJobStatusRef.current;
      prevSolverJobStatusRef.current = status.status;
      setSolverStatus(status);

      if (status.status === 'RUNNING') {
        setSolveDiagnostics(null);
      } else if (status.status === 'COMPLETED') {
        setSolveDiagnostics(null);
        if (prevStatus === 'RUNNING' || !summary || !summary.available) {
          fetchSummary();
        }
      } else if (status.status === 'FAILED' || status.status === 'CANCELLED') {
        if (status.hasDiagnostics && (prevStatus === 'RUNNING' || prevStatus === null)) {
          try {
            const diagRes = await client.getSolveDiagnostics();
            if (diagRes.diagnostics) {
              setSolveDiagnostics(diagRes.diagnostics);
            }
          } catch (diagErr) {
            console.warn('Failed to fetch solver diagnostics:', diagErr);
          }
        }
      }
    } catch (e) {
      console.warn('Failed to fetch solver status:', e);
    }
  }, [client, summary, fetchSummary]);

  // 3. Fetch Grid when entity changes (do NOT clobber violation highlights set during navigation)
  const fetchGrid = useCallback(async () => {
    if (!summary?.available) return;

    setIsLoadingGrid(true);
    try {
      if (viewMode === 'class' && selectedClass) {
        const res = await client.getClassGrid(selectedClass);
        if (res.grid) setCurrentGrid(res.grid);
        if (res.protections) setProtectionsMap(res.protections);
        if (res.protectionCounts) setProtectionCounts(res.protectionCounts);
        if (res.history) setHistoryStatus(res.history);
      } else if (viewMode === 'teacher' && selectedTeacher) {
        const res = await client.getTeacherGrid(selectedTeacher);
        if (res.grid) setCurrentGrid(res.grid);
      }
    } catch (e) {
      console.error('Failed to fetch timetable grid:', e);
    } finally {
      setIsLoadingGrid(false);
    }
  }, [client, summary?.available, viewMode, selectedClass, selectedTeacher]);

  // 4. Fetch Independent Validation Report
  const fetchValidation = useCallback(async () => {
    if (!summary?.available) return;
    try {
      const val = await client.getValidationReport();
      if (val.validation) setValidation(val.validation);
    } catch (e) {
      console.warn('Failed to fetch validation report:', e);
    }
  }, [client, summary?.available]);

  useEffect(() => {
    // oxlint-disable-next-line react/set-state-in-effect
    fetchSummary();
  }, [fetchSummary]);

  useEffect(() => {
    // oxlint-disable-next-line react/set-state-in-effect
    fetchGrid();
  }, [fetchGrid]);

  useEffect(() => {
    if (summary?.available) {
      // oxlint-disable-next-line react/set-state-in-effect
      fetchValidation();
    }
  }, [summary?.available, fetchValidation]);

  // Polling solver status
  useEffect(() => {
    // oxlint-disable-next-line react/set-state-in-effect
    fetchStatus();
    const interval = setInterval(fetchStatus, solverStatus?.status === 'RUNNING' ? 1000 : 5000);
    return () => clearInterval(interval);
  }, [fetchStatus, solverStatus?.status]);

  // Trigger Solver
  const handleStartSolve = async () => {
    try {
      await client.startSolve('preset');
      fetchStatus();
    } catch (err: unknown) {
      alert(`Failed to start solver: ${err instanceof Error ? err.message : String(err)}`);
    }
  };

  const handleCancelSolve = async () => {
    try {
      await client.cancelSolve();
      fetchStatus();
    } catch (err: unknown) {
      alert(`Failed to cancel solver: ${err instanceof Error ? err.message : String(err)}`);
    }
  };

  const handleExportDownload = async (type: 'excel' | 'student_csv' | 'teacher_csv' | 'pdf', classId?: string) => {
    setExportingType(type);
    setExportNotice(null);
    try {
      const res = await client.downloadExportFile(type, classId);
      setExportNotice({
        type: 'success',
        message: `✓ Successfully exported and downloaded ${res.filename} (${(res.size / 1024).toFixed(1)} KB)`,
      });
      setTimeout(() => setExportNotice(null), 6000);
    } catch (err: unknown) {
      const errMsg = err instanceof Error ? err.message : String(err);
      setExportNotice({
        type: 'error',
        message: `Export failed: ${errMsg}`,
      });
    } finally {
      setExportingType(null);
    }
  };

  const handleOpenFolder = async () => {
    setIsOpeningFolder(true);
    setFolderOpenNotice(null);
    try {
      const res = await client.openOutputFolder();
      if (res.opened) {
        setFolderOpenNotice(`✓ Opened output folder in File Explorer: ${res.path}`);
      } else {
        setFolderOpenNotice(`Output folder location: ${res.path} (Direct folder launching is not supported in this environment)`);
      }
      setTimeout(() => setFolderOpenNotice(null), 6000);
    } catch (e) {
      alert(`Could not open output folder: ${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setIsOpeningFolder(false);
    }
  };

  const handleSyncExports = async () => {
    setIsSyncingExports(true);
    try {
      const res = await client.syncExports();
      if (res.exportStatus) {
        setExportStatus(res.exportStatus);
      }
      await fetchSummary();
      showEditSuccessNotice('✓ All Excel, CSV, and PDF exports refreshed from the latest schedule.', 6000);
    } catch (err: unknown) {
      alert(`Failed to synchronize exports: ${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setIsSyncingExports(false);
    }
  };

  // Navigate from diagnostic violation to exact class/teacher and slot(s)
  const handleNavigateToViolation = (v: ViolationDetailItem) => {
    const nav = parseViolationTargets(
      v,
      summary?.classes ?? [],
      summary?.teachers ?? []
    );

    if (nav.classIds.length > 0) {
      setViewMode('class');
      setSelectedClass(nav.classIds[0]);
      setViolationContextBanner(
        nav.classIds.length > 1
          ? {
              constraintId: v.constraintId,
              title: v.constraintName,
              classIds: nav.classIds,
              slots: nav.slots,
            }
          : null
      );
    } else if (nav.teacherCodes.length > 0) {
      setViewMode('teacher');
      setSelectedTeacher(nav.teacherCodes[0]);
      setViolationContextBanner(null);
    } else {
      setViolationContextBanner(null);
    }

    setHighlightedCells(nav.slots);
    setActiveTab('grid');
  };

  const loadSmartAssistForSource = useCallback(
    async (dayUpper: string, period: number, subjectFilter: string) => {
      if (!selectedClass) return;
      assistAbortRef.current?.abort();
      const controller = new AbortController();
      assistAbortRef.current = controller;

      setIsLoadingDestinations(true);
      setIsLoadingSuggestions(true);
      try {
        const [destRes, suggRes] = await Promise.all([
          client.evaluateEditDestinations(
            { classId: selectedClass, source: { day: dayUpper, period } },
            controller.signal
          ),
          client.getEditSuggestions(
            {
              classId: selectedClass,
              source: { day: dayUpper, period },
              preferredSubject: subjectFilter.trim() || undefined,
              limit: 12,
            },
            controller.signal
          ),
        ]);

        if (!controller.signal.aborted) {
          const nextMap: Record<string, DestinationEvaluation> = {};
          for (const d of destRes.destinations || []) {
            nextMap[buildSlotKey(d.day, d.period)] = d;
          }
          setDestinationsMap(nextMap);
          setSuggestionsOutcome(suggRes);
        }
      } catch (err: unknown) {
        if (err instanceof Error && err.name === 'AbortError') return;
        console.warn('Smart editor analysis failed:', err);
      } finally {
        if (!controller.signal.aborted) {
          setIsLoadingDestinations(false);
          setIsLoadingSuggestions(false);
        }
      }
    },
    [client, selectedClass]
  );

  // Manual Editing Slot Resolution & Operations
  const handleCellClick = async (dayLabel: string, cIdx: number, cell: TimetableCell, rowCells: TimetableCell[]) => {
    if (!isEditMode || viewMode !== 'class' || !currentGrid) return;

    const period = getPeriodNumber(rowCells, cIdx, currentGrid.headers, summary?.dailyPeriods, dayLabel);
    if (period === null) return;

    const dayUpper = dayLabel.trim().toUpperCase();

    // If no source slot selected yet: select source & load destination map + ranked suggestions
    if (!selectedSourceSlot) {
      setSelectedSourceSlot({
        day: dayUpper,
        period,
        label: `${dayLabel} Period ${period} (${cell.mainText}${cell.subText ? ` - ${cell.subText}` : ''})`,
        cell,
      });
      setSelectedTargetSlot(null);
      setEditValidation(null);
      setDestinationsMap({});
      setSuggestionsOutcome(null);
      await loadSmartAssistForSource(dayUpper, period, suggestionSubjectFilter);
      return;
    }

    // If clicked on the exact same slot: deselect it
    if (selectedSourceSlot.day === dayUpper && selectedSourceSlot.period === period) {
      assistAbortRef.current?.abort();
      setSelectedSourceSlot(null);
      setSelectedTargetSlot(null);
      setEditValidation(null);
      setDestinationsMap({});
      setSuggestionsOutcome(null);
      return;
    }

    // Otherwise, select as target slot and trigger backend constraint validation + preview
    const target = {
      day: dayUpper,
      period,
      label: `${dayLabel} Period ${period} (${cell.mainText}${cell.subText ? ` - ${cell.subText}` : ''})`,
      cell,
    };
    setSelectedTargetSlot(target);
    setEditValidation({ isValid: false, checking: true, errors: [], warnings: [] });

    try {
      const res = await client.validateScheduleEdit({
        classId: selectedClass,
        source: { day: selectedSourceSlot.day, period: selectedSourceSlot.period },
        target: { day: target.day, period: target.period },
        operation: selectedSourceSlot.cell.isFree || target.cell.isFree ? 'MOVE' : 'SWAP',
      });

      setEditValidation({
        isValid: res.isValid,
        checking: false,
        errors: res.errors || [],
        warnings: res.warnings || [],
        qualityScore: res.qualityScore,
        preview: res.preview,
      });
    } catch (err: unknown) {
      setEditValidation({
        isValid: false,
        checking: false,
        errors: [err instanceof Error ? err.message : String(err)],
        warnings: [],
      });
    }
  };

  const handleSelectSuggestion = (sugg: ReplacementSuggestion) => {
    if (!currentGrid || !selectedSourceSlot) return;

    const targetRowIdx = currentGrid.rowLabels.findIndex(
      (r) => r.trim().toUpperCase() === sugg.targetLocation.day.trim().toUpperCase()
    );
    const matchingCell: TimetableCell =
      targetRowIdx >= 0
        ? (currentGrid.cells[targetRowIdx] || []).find((_cell, idx) => {
            const p = getPeriodNumber(
              currentGrid.cells[targetRowIdx] || [],
              idx,
              currentGrid.headers,
              summary?.dailyPeriods,
              currentGrid.rowLabels[targetRowIdx]
            );
            return p === sugg.targetLocation.period;
          }) || {
            mainText: sugg.proposedAssignmentAtSource.subject,
            subText: sugg.proposedAssignmentAtSource.teacherCode,
            fullText: sugg.proposedAssignmentAtSource.subject,
            isRecess: false,
            isFree: sugg.proposedAssignmentAtSource.isFree,
            category: 'CORE_ACADEMIC',
          }
        : {
            mainText: sugg.proposedAssignmentAtSource.subject,
            subText: sugg.proposedAssignmentAtSource.teacherCode,
            fullText: sugg.proposedAssignmentAtSource.subject,
            isRecess: false,
            isFree: sugg.proposedAssignmentAtSource.isFree,
            category: 'CORE_ACADEMIC',
          };

    setSelectedTargetSlot({
      day: sugg.targetLocation.day.toUpperCase(),
      period: sugg.targetLocation.period,
      label: `${sugg.targetLocation.day} Period ${sugg.targetLocation.period} (${matchingCell.mainText})`,
      cell: matchingCell,
    });

    setEditValidation({
      isValid: sugg.isValid,
      checking: false,
      errors: [],
      warnings: sugg.warnings || [],
      qualityScore: sugg.qualityAfter,
      preview: sugg.preview,
    });
  };

  const handleCancelSelection = () => {
    assistAbortRef.current?.abort();
    setSelectedSourceSlot(null);
    setSelectedTargetSlot(null);
    setEditValidation(null);
    setDestinationsMap({});
    setSuggestionsOutcome(null);
    setRepairPreview(null);
  };

  const handleSetSlotProtection = async (dayUpper: string, period: number, level: ProtectionLevel) => {
    if (!selectedClass) return;
    try {
      const res = await client.setSlotProtection({
        classId: selectedClass,
        day: dayUpper,
        period,
        protectionLevel: level,
      });
      setProtectionCounts(res.counts);
      const classPrefix = `${selectedClass.trim().toUpperCase()}|`;
      const filteredForClass: Record<string, ProtectionLevel> = {};
      for (const [k, v] of Object.entries(res.protections || {})) {
        if (k.startsWith(classPrefix)) {
          filteredForClass[k] = v;
        }
      }
      setProtectionsMap(filteredForClass);
      setRepairPreview(null);
      if (selectedSourceSlot) {
        await loadSmartAssistForSource(selectedSourceSlot.day, selectedSourceSlot.period, suggestionSubjectFilter);
      }
      showEditSuccessNotice(
        `Updated protection at ${dayUpper} P${period} to ${level.replace('_', ' ')}.`,
        4000
      );
    } catch (err: unknown) {
      alert(`Failed to update slot protection: ${err instanceof Error ? err.message : String(err)}`);
    }
  };

  const handlePreviewRepair = async (trigger: RepairTrigger) => {
    repairAbortRef.current?.abort();
    const controller = new AbortController();
    repairAbortRef.current = controller;
    setIsRunningRepair(true);
    setRepairPreview(null);
    try {
      const payload =
        trigger === 'REPAIR_CONFLICTS'
          ? { trigger: 'REPAIR_CONFLICTS' as RepairTrigger, timeLimitSeconds: 12 }
          : {
              trigger,
              classId: selectedClass,
              source: selectedSourceSlot
                ? { day: selectedSourceSlot.day, period: selectedSourceSlot.period }
                : undefined,
              target: selectedTargetSlot
                ? { day: selectedTargetSlot.day, period: selectedTargetSlot.period }
                : undefined,
              timeLimitSeconds: 12,
            };
      const res = await client.previewRepair(payload, controller.signal);
      if (!controller.signal.aborted) {
        setRepairPreview(res);
      }
    } catch (err: unknown) {
      if (err instanceof Error && err.name === 'AbortError') return;
      alert(`Adaptive repair preview failed: ${err instanceof Error ? err.message : String(err)}`);
    } finally {
      if (!controller.signal.aborted) {
        setIsRunningRepair(false);
      }
    }
  };

  const handleCancelRepair = async () => {
    repairAbortRef.current?.abort();
    setIsRunningRepair(false);
    try {
      await client.cancelRepair();
    } catch (err) {
      console.warn('Cancel repair error:', err);
    }
  };

  const handleRejectRepair = async () => {
    const pid = repairPreview?.proposalId;
    setRepairPreview(null);
    if (pid) {
      try {
        await client.rejectRepair(pid);
      } catch (err) {
        console.warn('Reject repair cleanup failed:', err);
      }
    }
    showEditSuccessNotice('Repair proposal dismissed. Active timetable remains unchanged.', 4000);
  };

  const handleApplyRepair = async () => {
    if (!repairPreview?.proposalId || !repairPreview.canApply || !repairPreview.independentValidationPassed) {
      return;
    }
    setIsApplyingRepair(true);
    try {
      const res = await client.applyRepair({
        proposalId: repairPreview.proposalId,
        expectedRevision: repairPreview.baseRevision,
      });
      if (res.status === 'SUCCESS') {
        setLastAppliedWasRepair(true);
        if (res.history) setHistoryStatus(res.history);
        setExportStatus((prev) => ({
          available: true,
          exportsSynced: Boolean(res.exportsSynced),
          syncing: Boolean(res.exportsPending),
          currentRevision: res.revision ?? (prev?.currentRevision ?? 0) + 1,
          exportedRevision: res.exportsSynced ? (res.revision ?? 0) : (prev?.exportedRevision ?? 0),
          lastError: null,
        }));
        const stratLabel = formatRepairStrategyLabel(String(res.strategyUsed ?? repairPreview.strategyUsed));
        const movedCount = res.changedAssignmentsCount ?? repairPreview.movedAssignments.length;
        handleCancelSelection();
        await Promise.all([fetchGrid(), fetchSummary(), fetchValidation()]);
        showEditSuccessNotice(
          `Applied adaptive repair (${stratLabel}, ${movedCount} slot change(s), Rev ${res.revision ?? 'updated'}). Background export sync queued.`,
          9000
        );
      } else {
        alert(`Repair could not be applied: ${res.error || res.message || 'Validation failed'}`);
      }
    } catch (err: unknown) {
      if (err instanceof ApiError && err.statusCode === 409) {
        alert(`Repair proposal is stale: ${err.message}. Refreshing latest schedule.`);
        handleCancelSelection();
        await Promise.all([fetchSummary(), fetchGrid(), fetchValidation()]);
      } else {
        alert(`Failed to apply repair: ${err instanceof Error ? err.message : String(err)}`);
      }
    } finally {
      setIsApplyingRepair(false);
    }
  };

  const handleApplySwap = async () => {
    if (!selectedSourceSlot || !selectedTargetSlot || !editValidation?.isValid) return;

    setIsApplyingEdit(true);
    try {
      const op: 'SWAP' | 'MOVE' =
        selectedSourceSlot.cell.isFree || selectedTargetSlot.cell.isFree ? 'MOVE' : 'SWAP';
      const req: ScheduleEditRequest = {
        classId: selectedClass,
        source: { day: selectedSourceSlot.day, period: selectedSourceSlot.period },
        target: { day: selectedTargetSlot.day, period: selectedTargetSlot.period },
        operation: op,
        expectedRevision: summary?.revision,
      };

      const res = await client.applyScheduleEdit(req);
      if (res.status === 'SUCCESS') {
        setLastAppliedWasRepair(false);
        setExportStatus((prev) => ({
          available: true,
          exportsSynced: Boolean(res.exportsSynced),
          syncing: Boolean(res.exportsPending),
          currentRevision: res.revision ?? (prev?.currentRevision ?? 0) + 1,
          exportedRevision: res.exportsSynced ? (res.revision ?? 0) : (prev?.exportedRevision ?? 0),
          lastError: null,
        }));

        const appliedSrcDay = selectedSourceSlot.day;
        const appliedSrcPeriod = selectedSourceSlot.period;
        const appliedTgtDay = selectedTargetSlot.day;
        const appliedTgtPeriod = selectedTargetSlot.period;

        handleCancelSelection();

        await fetchGrid();
        await fetchSummary();
        await fetchValidation();

        showEditSuccessNotice(
          `✓ Applied edit (${appliedSrcDay} P${appliedSrcPeriod} ↔ ${appliedTgtDay} P${appliedTgtPeriod}, Rev ${res.revision ?? 'updated'}). Background export refresh queued.`,
          7000
        );
      } else {
        alert(`Failed to apply edit: ${res.error || 'Unknown error'}`);
      }
    } catch (err: unknown) {
      if (err instanceof ApiError && err.statusCode === 409) {
        alert(`Edit conflict detected: ${err.message}. Refreshing latest schedule so you can re-validate.`);
        handleCancelSelection();
        await fetchSummary();
        await fetchGrid();
        await fetchValidation();
      } else {
        alert(`Failed to apply edit: ${err instanceof Error ? err.message : String(err)}`);
      }
    } finally {
      setIsApplyingEdit(false);
    }
  };

  const handleUndo = async () => {
    if (!historyStatus.canUndo || isApplyingEdit || isApplyingRepair) return;
    setIsApplyingEdit(true);
    try {
      const res = await client.undoScheduleEdit(summary?.revision);
      if (res.status === 'SUCCESS') {
        if (res.history) setHistoryStatus(res.history);
        setLastAppliedWasRepair(false);
        handleCancelSelection();
        await Promise.all([fetchGrid(), fetchSummary(), fetchValidation()]);
        showEditSuccessNotice(
          `✓ ${res.message || 'Undo applied'} (Rev ${res.revision ?? 'updated'}). Background export refresh queued.`,
          7000
        );
      }
    } catch (err: unknown) {
      alert(`Undo failed: ${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setIsApplyingEdit(false);
    }
  };

  const handleRedo = async () => {
    if (!historyStatus.canRedo || isApplyingEdit || isApplyingRepair) return;
    setIsApplyingEdit(true);
    try {
      const res = await client.redoScheduleEdit(summary?.revision);
      if (res.status === 'SUCCESS') {
        if (res.history) setHistoryStatus(res.history);
        handleCancelSelection();
        await Promise.all([fetchGrid(), fetchSummary(), fetchValidation()]);
        showEditSuccessNotice(
          `✓ ${res.message || 'Redo applied'} (Rev ${res.revision ?? 'updated'}). Background export refresh queued.`,
          7000
        );
      }
    } catch (err: unknown) {
      alert(`Redo failed: ${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setIsApplyingEdit(false);
    }
  };

  const isSolving = solverStatus?.status === 'RUNNING';

  return (
    <div className="studio-container">
      {/* 1. Header Toolbar & Perspective Controls */}
      <div className="studio-toolbar">
        <div className="studio-toolbar__left">
          {/* View Perspective Switch */}
          <div className="view-mode-toggle">
            <button
              className={`view-mode-btn ${viewMode === 'class' ? 'is-active' : ''}`}
              onClick={() => {
                setViewMode('class');
                setHighlightedCells([]);
                setViolationContextBanner(null);
              }}
            >
              <Users size={14} /> Class Timetable
            </button>
            <button
              className={`view-mode-btn ${viewMode === 'teacher' ? 'is-active' : ''}`}
              onClick={() => {
                setViewMode('teacher');
                setHighlightedCells([]);
                setViolationContextBanner(null);
              }}
            >
              <User size={14} /> Faculty Timetable
            </button>
          </div>

          {/* Entity Selector */}
          {summary?.available && (
            <div className="entity-selector-cluster">
              <span className="selector-label">
                {viewMode === 'class' ? 'Select Standard & Div:' : 'Select Faculty Member:'}
              </span>

              {viewMode === 'class' ? (
                <select
                  value={selectedClass}
                  onChange={(e) => {
                    setSelectedClass(e.target.value);
                    setHighlightedCells([]);
                    setViolationContextBanner(null);
                  }}
                  className="studio-select"
                  aria-label="Select Class"
                >
                  {summary.classes?.map((c) => (
                    <option key={c} value={c}>
                      Class {c}
                    </option>
                  )) ?? <option value="VA">Class V/A</option>}
                </select>
              ) : (
                <select
                  value={selectedTeacher}
                  onChange={(e) => {
                    setSelectedTeacher(e.target.value);
                    setHighlightedCells([]);
                    setViolationContextBanner(null);
                  }}
                  className="studio-select"
                  aria-label="Select Teacher"
                >
                  {summary.teachers?.map((t) => (
                    <option key={t.code} value={t.code}>
                      {t.code} — {t.name} ({t.totalWorkload} Periods)
                    </option>
                  )) ?? <option value="">No faculty loaded</option>}
                </select>
              )}
            </div>
          )}

          {/* Tab View Switch */}
          {summary?.available && (
            <div className="view-mode-toggle" style={{ marginLeft: '0.5rem' }}>
              <button
                className={`view-mode-btn ${activeTab === 'grid' ? 'is-active' : ''}`}
                onClick={() => setActiveTab('grid')}
              >
                Schedule Matrix
              </button>
              <button
                className={`view-mode-btn ${activeTab === 'diagnostics' ? 'is-active' : ''}`}
                onClick={() => setActiveTab('diagnostics')}
              >
                Rule Verification
              </button>
              <button
                className={`view-mode-btn ${activeTab === 'insights' ? 'is-active' : ''}`}
                onClick={() => setActiveTab('insights')}
              >
                <BarChart3 size={14} /> Scheduling Insights
              </button>
            </div>
          )}

          {/* Manual Edit Mode Toggle & Controls */}
          {summary?.available && viewMode === 'class' && activeTab === 'grid' && (
            <div style={{ display: 'flex', alignItems: 'center', gap: '0.4rem', marginLeft: '0.5rem' }}>
              <Button
                variant={isEditMode ? 'primary' : 'outline'}
                size="sm"
                leftIcon={<Edit3 size={14} />}
                onClick={() => {
                  setIsEditMode(!isEditMode);
                  handleCancelSelection();
                }}
              >
                {isEditMode ? 'Exit Edit Mode' : 'Edit Schedule'}
              </Button>

              {isEditMode && (
                <div style={{ display: 'flex', gap: '0.25rem', alignItems: 'center' }}>
                  <Button
                    variant="secondary"
                    size="sm"
                    leftIcon={<Undo2 size={13} />}
                    onClick={handleUndo}
                    disabled={!historyStatus.canUndo || isApplyingEdit || isApplyingRepair}
                    title={historyStatus.lastUndoSummary ? `Undo: ${historyStatus.lastUndoSummary}` : 'Nothing to undo'}
                  >
                    {lastAppliedWasRepair && historyStatus.canUndo ? 'Undo Applied Repair' : 'Undo'}
                  </Button>
                  <Button
                    variant="secondary"
                    size="sm"
                    leftIcon={<Redo2 size={13} />}
                    onClick={handleRedo}
                    disabled={!historyStatus.canRedo || isApplyingEdit || isApplyingRepair}
                    title={historyStatus.lastRedoSummary ? `Redo: ${historyStatus.lastRedoSummary}` : 'Nothing to redo'}
                  >
                    Redo
                  </Button>
                </div>
              )}
            </div>
          )}
        </div>

        {/* Toolbar Right: Solver Action Buttons */}
        <div className="studio-toolbar__right">
          {isSolving ? (
            <Button
              variant="danger"
              size="sm"
              leftIcon={<StopCircle size={14} />}
              onClick={handleCancelSolve}
            >
              Cancel Solver
            </Button>
          ) : (
            <Button
              variant={summary?.available ? 'secondary' : 'primary'}
              size="sm"
              leftIcon={summary?.available ? <RotateCcw size={14} /> : <Play size={14} />}
              onClick={handleStartSolve}
              isLoading={isLoadingSummary}
            >
              {summary?.available ? 'Regenerate Timetable' : 'Generate 2026–27 Schedule'}
            </Button>
          )}
        </div>
      </div>

      {/* 2. Asynchronous Solver Progress Indicator (Real-Time CP-SAT State) */}
      {isSolving && solverStatus && (
        <div className="solver-progress-banner">
          <div className="solver-progress-header">
            <div className="solver-progress-title">
              <Sparkles size={16} className="text-gold" />
              <span>Google OR-Tools CP-SAT Solving in Progress...</span>
            </div>
            <div className="solver-progress-meta">
              Step {solverStatus.step}/{solverStatus.totalSteps} • {solverStatus.elapsedSeconds.toFixed(1)}s elapsed
            </div>
          </div>

          <div className="solver-progress-track">
            <div className="solver-progress-fill" style={{ width: `${solverStatus.percent}%` }} />
          </div>

          <div className="solver-progress-message">
            <span>{solverStatus.message}</span>
            <span>{solverStatus.percent}% complete</span>
          </div>
        </div>
      )}

      {/* Notice if folder opened */}
      {folderOpenNotice && (
        <div className="validation-alert-banner is-pass">
          <CheckCircle2 size={18} className="text-jade" />
          <span>{folderOpenNotice}</span>
        </div>
      )}

      {/* Latest Solver Failure / Cancellation Diagnostics */}
      {!isSolving && solverStatus && (solverStatus.status === 'FAILED' || solverStatus.status === 'CANCELLED') && (
        <div
          className={`validation-alert-banner ${solverStatus.status === 'FAILED' ? 'is-fail' : 'is-warning'}`}
          role="alert"
          data-testid="studio-solver-failure-banner"
          style={{ margin: '0.75rem 0', alignItems: 'flex-start' }}
        >
          <div className="validation-alert-banner__icon" style={{ paddingTop: '0.1rem' }}>
            {solverStatus.status === 'FAILED' ? (
              <AlertTriangle size={18} className="text-crimson" />
            ) : (
              <StopCircle size={18} className="text-gold" />
            )}
          </div>
          <div className="validation-alert-banner__content" style={{ width: '100%' }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', flexWrap: 'wrap' }}>
              <strong>
                {solveDiagnostics?.summaryTitle ??
                  (solverStatus.status === 'CANCELLED'
                    ? 'Timetable Generation Cancelled'
                    : 'Timetable Generation Failed')}
              </strong>
              {(solveDiagnostics?.outcomeClassification || solverStatus.outcomeClassification) && (
                <Badge
                  variant={solverStatus.status === 'FAILED' ? 'crimson' : 'gold'}
                  size="sm"
                >
                  {solveDiagnostics?.outcomeClassification ?? solverStatus.outcomeClassification}
                </Badge>
              )}
            </div>
            <p>
              {solveDiagnostics?.summaryExplanation ??
                solverStatus.error ??
                solverStatus.message}
              {summary?.available &&
                ' The previous verified timetable remains loaded below.'}
            </p>
            {solveDiagnostics && solveDiagnostics.diagnostics.length > 0 && (
              <ul style={{ margin: '0.45rem 0 0', paddingLeft: '1.15rem', fontSize: '0.78rem' }}>
                {[...solveDiagnostics.diagnostics]
                  .sort(
                    (a, b) =>
                      (a.severity === 'ERROR' ? 0 : a.severity === 'WARNING' ? 1 : 2) -
                      (b.severity === 'ERROR' ? 0 : b.severity === 'WARNING' ? 1 : 2)
                  )
                  .slice(0, 3)
                  .map((d, idx) => (
                  <li key={idx} style={{ marginBottom: '0.2rem' }}>
                    <strong>[{d.constraintId}] {d.constraintName}:</strong> {d.explanation}
                    {d.suggestedAction ? ` (${d.suggestedAction})` : ''}
                  </li>
                ))}
              </ul>
            )}
          </div>
        </div>
      )}

      {/* Stale Schedule Notice Alert */}
      {summary?.available && summary?.isStale && (
        <div className="validation-alert-banner is-warning" style={{ margin: '0.75rem 0' }}>
          <div className="validation-alert-banner__icon">
            <AlertTriangle size={18} className="text-gold" />
          </div>
          <div className="validation-alert-banner__content" style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', width: '100%', gap: '1rem', flexWrap: 'wrap' }}>
            <span>
              <strong>Timetable Snapshot is Outdated:</strong> School configuration, subjects, or faculty allocations were modified after this schedule was generated.
            </span>
            <Button
              variant="primary"
              size="sm"
              leftIcon={<Play size={13} />}
              onClick={handleStartSolve}
              isLoading={isLoadingSummary}
            >
              Re-Generate Updated Schedule
            </Button>
          </div>
        </div>
      )}

      {/* 3. Empty State if No Timetable Generated Yet */}
      {!isLoadingSummary && !summary?.available && !isSolving && (
        <EmptyState
          icon={<Calendar size={48} />}
          title="No Generated Timetable in Memory"
          description="Click 'Generate 2026–27 Schedule' to trigger the authoritative Google OR-Tools CP-SAT solver. The backend will reconcile allotments, enforce H1–H10 hard constraints and optimize evaluated soft objectives (S1, S2, S4), and produce verified class and teacher matrices."
          actionText="Generate 2026–27 Schedule"
          onAction={handleStartSolve}
        />
      )}

      {/* 4. Active Timetable Grid View */}
      {summary?.available && activeTab === 'grid' && (
        <div className="grid-container-card">
          {/* Header */}
          <div className="grid-header-bar">
            <div className="grid-title-cluster">
              <h2>{currentGrid?.title ?? 'TIMETABLE GRID'}</h2>
              <p>{currentGrid?.subtitle ?? 'All instructional periods and breaks'}</p>
            </div>

            <div className="grid-meta-cluster">
              <Badge
                variant={(summary.totalHardViolations ?? 0) === 0 ? 'jade' : 'crimson'}
                size="sm"
                icon={(summary.totalHardViolations ?? 0) === 0 ? <CheckCircle2 size={12} /> : <AlertTriangle size={12} />}
              >
                {summary.totalHardViolations ?? 0} Hard Violations
              </Badge>
              <Badge variant="gold" size="sm" icon={<Award size={12} />}>
                Quality: {typeof summary.qualityIndex === 'number' ? summary.qualityIndex.toFixed(1) : '—'} / 100
              </Badge>
            </div>
          </div>

          {/* Edit success synchronization notice */}
          {editSuccessNotice && (
            <div
              className="validation-alert-banner is-pass"
              role="status"
              data-testid="edit-success-notice"
              style={{ marginBottom: '1rem', justifyContent: 'space-between' }}
            >
              <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
                <CheckCircle2 size={18} className="text-jade" />
                <span>{editSuccessNotice}</span>
              </div>
              <div style={{ display: 'flex', alignItems: 'center', gap: '0.4rem' }}>
                {lastAppliedWasRepair && historyStatus.canUndo && (
                  <Button
                    variant="outline"
                    size="sm"
                    leftIcon={<Undo2 size={13} />}
                    onClick={handleUndo}
                    disabled={isApplyingEdit}
                  >
                    Undo Applied Repair
                  </Button>
                )}
                <Button variant="ghost" size="sm" onClick={() => setEditSuccessNotice(null)}>
                  <X size={14} />
                </Button>
              </div>
            </div>
          )}

          {/* Edit Mode Instruction Bar */}
          {isEditMode && (
            <div className="edit-mode-bar">
              <div className="edit-mode-bar__info" style={{ flexDirection: 'column', alignItems: 'flex-start', gap: '0.25rem' }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
                  <Info size={16} className="text-gold" />
                  <span>
                    <strong>Smart Schedule Editing:</strong> Select an instructional or free period as Slot 1 to inspect valid destinations, conflict warnings, and ranked suggestions. Changes are previewed before committing.
                  </span>
                </div>
                {selectedSourceSlot && (
                  <div className="dest-legend-row">
                    <span>Destination Highlights:</span>
                    <span className="dest-legend-chip">
                      <span className="dest-swatch is-valid" /> Valid
                    </span>
                    <span className="dest-legend-chip">
                      <span className="dest-swatch is-warning" /> Warning / Penalty
                    </span>
                    <span className="dest-legend-chip">
                      <span className="dest-swatch is-invalid" /> Blocked (Hard Conflict)
                    </span>
                    {isLoadingDestinations && <LoadingSpinner size="sm" />}
                  </div>
                )}
              </div>
              <div className="edit-mode-bar__actions">
                {protectionCounts.totalConfigured > 0 && (
                  <Badge variant="neutral" size="sm">
                    {protectionCounts.hardLockCount} Locked · {protectionCounts.protectedCount} Protected
                  </Badge>
                )}
                {historyStatus.undoDepth > 0 && (
                  <Badge variant="gold" size="sm">
                    {historyStatus.undoDepth} Edit{historyStatus.undoDepth > 1 ? 's' : ''} in History
                  </Badge>
                )}
                {(summary?.totalHardViolations ?? 0) > 0 && (
                  <Button
                    variant="primary"
                    size="sm"
                    leftIcon={<Wrench size={13} />}
                    onClick={() => handlePreviewRepair('REPAIR_CONFLICTS')}
                    isLoading={isRunningRepair}
                  >
                    Repair Existing Conflicts
                  </Button>
                )}
                {selectedSourceSlot && (
                  <Button variant="outline" size="sm" leftIcon={<X size={12} />} onClick={handleCancelSelection}>
                    Deselect
                  </Button>
                )}
              </div>
            </div>
          )}

          {/* Multi-Class Diagnostic Navigation Banner */}
          {violationContextBanner && (
            <div className="validation-alert-banner is-warning" style={{ margin: '0.5rem 1.25rem' }}>
              <AlertTriangle size={16} className="text-gold" />
              <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', flexWrap: 'wrap', flex: 1 }}>
                <span>
                  <strong>{violationContextBanner.constraintId} ({violationContextBanner.title}):</strong> Conflict spans multiple classes — inspect:
                </span>
                {violationContextBanner.classIds.map((cid) => (
                  <Button
                    key={cid}
                    variant={selectedClass === cid ? 'primary' : 'outline'}
                    size="sm"
                    onClick={() => {
                      setSelectedClass(cid);
                      setHighlightedCells(violationContextBanner.slots);
                    }}
                  >
                    Class {cid}
                  </Button>
                ))}
              </div>
              <Button
                variant="ghost"
                size="sm"
                onClick={() => {
                  setViolationContextBanner(null);
                  setHighlightedCells([]);
                }}
              >
                <X size={14} />
              </Button>
            </div>
          )}

          {/* Slot 1 Selection Prompt + Smart Replacement Suggestions */}
          {isEditMode && selectedSourceSlot && !selectedTargetSlot && (
            <>
              <div className="validation-alert-banner" style={{ margin: '0.5rem 1.25rem', borderColor: 'var(--color-gold)' }}>
                <Info size={16} className="text-gold" />
                <span>
                  Slot 1 selected: <strong>{selectedSourceSlot.label}</strong>. Click any highlighted grid slot or choose a ranked suggestion below to preview before applying.
                </span>
                <Button variant="ghost" size="sm" onClick={handleCancelSelection} style={{ marginLeft: 'auto' }}>
                  Cancel
                </Button>
              </div>

              {/* Assignment Protection Level Selector for Selected Slot */}
              {(() => {
                const currentProt = getSlotProtectionLevel(
                  protectionsMap,
                  selectedClass,
                  selectedSourceSlot.day,
                  selectedSourceSlot.period
                );
                return (
                  <div className="protection-selector-bar">
                    <div style={{ fontSize: '0.77rem', color: 'var(--color-text-secondary)' }}>
                      <strong>Assignment Protection ({selectedSourceSlot.day} P{selectedSourceSlot.period}):</strong>{' '}
                      <span>
                        {currentProt === 'HARD_LOCK'
                          ? 'Hard Lock — cannot move during manual edits or adaptive repair.'
                          : currentProt === 'PROTECTED'
                          ? 'Protected — repair moves this slot only when strictly necessary (50x penalty).'
                          : 'Flexible — standard minimal-disruption priority.'}
                      </span>
                    </div>
                    <div className="protection-selector-group">
                      <button
                        type="button"
                        className={`protection-pill-btn ${currentProt === 'FLEXIBLE' ? 'is-active-flexible' : ''}`}
                        onClick={() =>
                          handleSetSlotProtection(selectedSourceSlot.day, selectedSourceSlot.period, 'FLEXIBLE')
                        }
                      >
                        <Unlock size={12} /> Flexible
                      </button>
                      <button
                        type="button"
                        className={`protection-pill-btn ${currentProt === 'PROTECTED' ? 'is-active-protected' : ''}`}
                        onClick={() =>
                          handleSetSlotProtection(selectedSourceSlot.day, selectedSourceSlot.period, 'PROTECTED')
                        }
                      >
                        <Shield size={12} /> Protected
                      </button>
                      <button
                        type="button"
                        className={`protection-pill-btn ${currentProt === 'HARD_LOCK' ? 'is-active-hard-lock' : ''}`}
                        onClick={() =>
                          handleSetSlotProtection(selectedSourceSlot.day, selectedSourceSlot.period, 'HARD_LOCK')
                        }
                      >
                        <Lock size={12} /> Hard Lock
                      </button>
                    </div>
                  </div>
                );
              })()}

              <div className="suggestions-panel">
                <div className="suggestions-panel__header">
                  <div className="suggestions-panel__title">
                    <Sparkles size={15} className="text-gold" />
                    <span>Smart Replacement Suggestions</span>
                    {suggestionsOutcome && (
                      <Badge variant="jade" size="sm">
                        {suggestionsOutcome.totalValidCount} Valid / {suggestionsOutcome.totalEvaluatedCount} Evaluated
                      </Badge>
                    )}
                  </div>

                  <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', flexWrap: 'wrap' }}>
                    <input
                      type="text"
                      value={suggestionSubjectFilter}
                      onChange={(e) => setSuggestionSubjectFilter(e.target.value)}
                      onKeyDown={(e) => {
                        if (e.key === 'Enter' && selectedSourceSlot) {
                          loadSmartAssistForSource(selectedSourceSlot.day, selectedSourceSlot.period, suggestionSubjectFilter);
                        }
                      }}
                      placeholder="Filter by subject (e.g. ENGLISH)"
                      className="suggestions-filter-input"
                    />
                    <Button
                      variant="secondary"
                      size="sm"
                      onClick={() => {
                        if (selectedSourceSlot) {
                          loadSmartAssistForSource(selectedSourceSlot.day, selectedSourceSlot.period, suggestionSubjectFilter);
                        }
                      }}
                      isLoading={isLoadingSuggestions}
                    >
                      Refresh
                    </Button>
                  </div>
                </div>

                {suggestionsOutcome && Object.keys(suggestionsOutcome.rejectedCountsByRule || {}).length > 0 && (
                  <div style={{ fontSize: '0.73rem', color: 'var(--color-text-tertiary)' }}>
                    Hard-constraint filters excluded conflicting moves (
                    {Object.entries(suggestionsOutcome.rejectedCountsByRule)
                      .map(([rule, cnt]) => `${rule}: ${cnt}`)
                      .join(', ')}
                    ).
                  </div>
                )}
                {suggestionsOutcome && suggestionsOutcome.contextNotes && suggestionsOutcome.contextNotes.length > 0 && (
                  <div style={{ fontSize: '0.73rem', color: 'var(--color-text-secondary)' }}>
                    {suggestionsOutcome.contextNotes.join(' ')}
                  </div>
                )}

                {isLoadingSuggestions ? (
                  <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', fontSize: '0.78rem' }}>
                    <LoadingSpinner size="sm" />
                    <span>Evaluating hard constraints H1–H10 and active soft objectives (S1, S2, S4)...</span>
                  </div>
                ) : suggestionsOutcome && suggestionsOutcome.suggestions.length > 0 ? (
                  <div className="suggestions-list">
                    {suggestionsOutcome.suggestions.map((s) => (
                      <button
                        type="button"
                        key={`${s.targetLocation.day}-${s.targetLocation.period}`}
                        className="suggestion-card"
                        onClick={() => handleSelectSuggestion(s)}
                      >
                        <div className="suggestion-card__top">
                          <strong>
                            #{s.rank} • {s.proposedAssignmentAtSource.isFree ? 'Free Period' : s.proposedAssignmentAtSource.subject}
                            {s.proposedAssignmentAtSource.teacherCode ? ` (${s.proposedAssignmentAtSource.teacherCode})` : ''}
                          </strong>
                          <Badge
                            variant={s.softPenaltyDelta <= 0 ? 'jade' : 'gold'}
                            size="sm"
                          >
                            {s.softPenaltyDelta === 0
                              ? 'Neutral'
                              : s.softPenaltyDelta < 0
                              ? `Improves (${s.qualityDelta >= 0 ? `+${s.qualityDelta.toFixed(1)}` : s.qualityDelta.toFixed(1)})`
                              : `+${s.softPenaltyDelta} Penalty`}
                          </Badge>
                        </div>
                        <div className="suggestion-card__meta">
                          {s.operation === 'MOVE' ? 'Move' : 'Swap'} with <strong>{s.targetLocation.day} P{s.targetLocation.period}</strong>
                          {s.targetLocation.timing ? ` (${s.targetLocation.timing})` : ''}
                          {s.newWarnings.length > 0 && ` • ${s.newWarnings.length} new warning(s)`}
                        </div>
                        {s.reasons[0] && (
                          <div className="suggestion-card__reason">{s.reasons[0]}</div>
                        )}
                      </button>
                    ))}
                  </div>
                ) : (
                  <div style={{ fontSize: '0.76rem', color: 'var(--color-text-tertiary)' }}>
                    {suggestionsOutcome?.contextNotes?.join(' ') ||
                      'No feasible replacement suggestions match all H1–H10 constraints for this slot.'}
                  </div>
                )}
              </div>
            </>
          )}

          {/* Swap / Move Before-and-After Validation Preview Card */}
          {isEditMode && selectedSourceSlot && selectedTargetSlot && (
            <div className="swap-preview-card">
              <div className="swap-preview-header">
                <div className="swap-preview-title">
                  <ArrowLeftRight size={16} className="text-terracotta" />
                  <span>Before &amp; After Edit Preview</span>
                </div>
                <Button variant="ghost" size="sm" onClick={handleCancelSelection}>
                  <X size={14} />
                </Button>
              </div>

              {editValidation?.preview ? (
                <>
                  <div className="swap-preview-diff-grid">
                    {editValidation.preview.affectedEntries.map((entry, idx) => (
                      <div key={idx} className="swap-diff-card">
                        <div className="swap-diff-card__header">
                          <span>{entry.day} • Period {entry.period}</span>
                          {entry.timing && <span style={{ fontWeight: 400 }}>{entry.timing}</span>}
                        </div>
                        <div className="swap-diff-flow">
                          <span className="swap-diff-before">
                            Before: {entry.before.isFree ? 'FREE' : `${entry.before.subject} (${entry.before.teacherCode})`}
                          </span>
                          <span className="swap-diff-after">
                            After: {entry.after.isFree ? 'FREE' : `${entry.after.subject} (${entry.after.teacherCode})`}
                          </span>
                        </div>
                      </div>
                    ))}
                  </div>

                  <div className="swap-impact-metrics">
                    <span>
                      <strong>Quality:</strong> {editValidation.preview.qualityBefore.toFixed(1)} → {editValidation.preview.qualityAfter.toFixed(1)}{' '}
                      ({editValidation.preview.qualityDelta >= 0 ? '+' : ''}{editValidation.preview.qualityDelta.toFixed(1)})
                    </span>
                    <span>•</span>
                    <span>
                      <strong>Soft Penalty Δ:</strong>{' '}
                      {editValidation.preview.softPenaltyDelta > 0 ? '+' : ''}
                      {editValidation.preview.softPenaltyDelta}
                    </span>
                    {editValidation.preview.affectedTeachers.length > 0 && (
                      <>
                        <span>•</span>
                        <span>
                          <strong>Teachers Touched:</strong>{' '}
                          {editValidation.preview.affectedTeachers.map((t) => t.teacherCode).join(', ')}
                        </span>
                      </>
                    )}
                  </div>

                  {/* S1-S6 Soft Objective Impact Breakdown */}
                  {editValidation.preview.softObjectiveImpacts &&
                    editValidation.preview.softObjectiveImpacts.length > 0 && (
                      <div className="soft-impacts-panel">
                        <div className="soft-impacts-panel__header">
                          <strong>Soft Objectives Breakdown (S1–S6)</strong>
                          <span>Evaluated metrics drive Δ; unimplemented advisory stubs (S3, S5, S6) are excluded.</span>
                        </div>
                        <div className="soft-impacts-grid">
                          {editValidation.preview.softObjectiveImpacts.map((imp) => {
                            let statusLabel = 'Not Evaluated (Stub)';
                            let statusClass = 'is-unevaluated';
                            if (imp.evaluated) {
                              if (imp.penaltyDelta > 0) {
                                statusLabel = `+${imp.penaltyDelta} Penalty`;
                                statusClass = 'is-violated';
                              } else if (imp.penaltyDelta < 0) {
                                statusLabel = `${imp.penaltyDelta} Improved`;
                                statusClass = 'is-improved';
                              } else {
                                statusLabel = `Evaluated (0 Δ • ${imp.penaltyAfter} pen)`;
                                statusClass = 'is-evaluated';
                              }
                            }
                            return (
                              <div key={imp.constraintId} className={`soft-impact-row ${statusClass}`} title={imp.note}>
                                <div className="soft-impact-row__main">
                                  <code>{imp.constraintId}</code>
                                  <span>{imp.name}</span>
                                </div>
                                <span className={`soft-impact-badge ${statusClass}`}>{statusLabel}</span>
                              </div>
                            );
                          })}
                        </div>
                      </div>
                    )}
                </>
              ) : (
                <div className="swap-slots-comparison">
                  <div className="swap-slot-box">
                    <span className="swap-slot-label">Slot 1</span>
                    <span className="swap-slot-time">{selectedSourceSlot.day} • Period {selectedSourceSlot.period}</span>
                    <span className="swap-slot-detail">
                      <strong>{selectedSourceSlot.cell.mainText}</strong> {selectedSourceSlot.cell.subText && `(${selectedSourceSlot.cell.subText})`}
                    </span>
                  </div>

                  <div className="swap-icon-divider">
                    <ArrowLeftRight size={20} />
                  </div>

                  <div className="swap-slot-box">
                    <span className="swap-slot-label">Slot 2</span>
                    <span className="swap-slot-time">{selectedTargetSlot.day} • Period {selectedTargetSlot.period}</span>
                    <span className="swap-slot-detail">
                      <strong>{selectedTargetSlot.cell.mainText}</strong> {selectedTargetSlot.cell.subText && `(${selectedTargetSlot.cell.subText})`}
                    </span>
                  </div>
                </div>
              )}

              {editValidation && (
                <>
                  <div className={`swap-validation-result ${editValidation.checking ? '' : editValidation.isValid ? 'is-valid' : 'is-invalid'}`}>
                    {editValidation.checking ? (
                      <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
                        <LoadingSpinner size="sm" />
                        <span>Checking OR-Tools CP-SAT H1–H10 hard constraints...</span>
                      </div>
                    ) : editValidation.isValid ? (
                      <div>
                        <div style={{ display: 'flex', alignItems: 'center', gap: '0.4rem', fontWeight: 600 }}>
                          <Check size={16} className="text-jade" />
                          <span>Hard Constraints Passed: Proposed edit satisfies all H1–H10 rules.</span>
                        </div>
                        {editValidation.qualityScore !== undefined && (
                          <div style={{ marginTop: '0.25rem', fontSize: '0.75rem', opacity: 0.9 }}>
                            Projected Schedule Quality Index: {editValidation.qualityScore.toFixed(1)} / 100
                          </div>
                        )}
                      </div>
                    ) : (
                      <div>
                        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: '0.6rem', flexWrap: 'wrap' }}>
                          <div style={{ display: 'flex', alignItems: 'center', gap: '0.4rem', fontWeight: 700 }}>
                            <AlertTriangle size={16} className="text-crimson" />
                            <span>Hard Constraint Violation: Direct swap cannot be applied.</span>
                          </div>
                          <div style={{ display: 'flex', alignItems: 'center', gap: '0.4rem' }}>
                            {isRunningRepair ? (
                              <Button
                                variant="danger"
                                size="sm"
                                leftIcon={<StopCircle size={13} />}
                                onClick={handleCancelRepair}
                              >
                                Cancel Repair
                              </Button>
                            ) : (
                              <Button
                                variant="primary"
                                size="sm"
                                leftIcon={<Wrench size={13} />}
                                onClick={() => handlePreviewRepair('SWAP')}
                                disabled={isApplyingRepair}
                              >
                                Preview Repair
                              </Button>
                            )}
                          </div>
                        </div>
                        <ul className="swap-violation-list">
                          {editValidation.errors.map((err, i) => (
                            <li key={i}>{err}</li>
                          ))}
                        </ul>
                      </div>
                    )}
                  </div>

                  {/* Newly Introduced Soft Warnings Attributable to This Edit */}
                  {!editValidation.checking &&
                    ((editValidation.preview?.newWarnings && editValidation.preview.newWarnings.length > 0) ||
                      (!editValidation.preview && editValidation.warnings && editValidation.warnings.length > 0)) && (
                      <div className="swap-validation-warnings">
                        <div style={{ display: 'flex', alignItems: 'center', gap: '0.4rem', fontWeight: 700 }}>
                          <AlertTriangle size={15} className="text-gold" />
                          <span>
                            New Edit Warnings (
                            {editValidation.preview?.newWarnings?.length ?? editValidation.warnings.length})
                          </span>
                        </div>
                        <ul className="swap-violation-list">
                          {(editValidation.preview?.newWarnings ?? editValidation.warnings)
                            .slice(0, 6)
                            .map((warn, i) => (
                              <li key={i}>{warn}</li>
                            ))}
                        </ul>
                      </div>
                    )}

                  {/* Resolved Soft Warnings Summary */}
                  {!editValidation.checking &&
                    editValidation.preview?.resolvedWarnings &&
                    editValidation.preview.resolvedWarnings.length > 0 && (
                      <div className="swap-resolved-warnings">
                        <Check size={15} className="text-jade" />
                        <span>
                          Resolves {editValidation.preview.resolvedWarnings.length} existing soft warning(s) involving affected slots.
                        </span>
                      </div>
                    )}

                  {/* Relevant Pre-Existing Warnings (Informational — not introduced by edit) */}
                  {!editValidation.checking &&
                    editValidation.preview &&
                    ((editValidation.preview.relevantExistingWarnings &&
                      editValidation.preview.relevantExistingWarnings.length > 0) ||
                      (editValidation.preview.otherExistingWarningsCount ?? 0) > 0) && (
                      <details className="swap-existing-warnings">
                        <summary>
                          <Info size={14} />
                          <span>
                            Pre-Existing Warnings (Not Introduced by This Edit):{' '}
                            {editValidation.preview.relevantExistingWarnings?.length ?? 0} involving{' '}
                            {editValidation.preview.classDisplayName || 'this class'}/touched teachers
                            {(editValidation.preview.otherExistingWarningsCount ?? 0) > 0
                              ? ` • ${editValidation.preview.otherExistingWarningsCount} unrelated across other classes`
                              : ''}
                          </span>
                        </summary>
                        {editValidation.preview.relevantExistingWarnings &&
                          editValidation.preview.relevantExistingWarnings.length > 0 && (
                            <ul className="swap-violation-list">
                              {editValidation.preview.relevantExistingWarnings.slice(0, 6).map((warn, i) => (
                                <li key={i}>{warn}</li>
                              ))}
                            </ul>
                          )}
                      </details>
                    )}
                </>
              )}

              <div className="swap-preview-actions">
                <Button variant="outline" size="sm" onClick={handleCancelSelection} disabled={isApplyingEdit || isRunningRepair}>
                  Cancel
                </Button>
                <Button
                  variant="primary"
                  size="sm"
                  leftIcon={<Check size={14} />}
                  onClick={handleApplySwap}
                  disabled={!editValidation?.isValid || editValidation?.checking || isApplyingEdit || isRunningRepair}
                  isLoading={isApplyingEdit}
                >
                  Confirm & Apply Edit
                </Button>
              </div>
            </div>
          )}

          {/* Adaptive Conflict Repair Preview & Approval Panel */}
          {isEditMode && (isRunningRepair || repairPreview) && (
            <div className="repair-preview-panel" data-testid="adaptive-repair-preview-panel">
              {isRunningRepair && !repairPreview ? (
                <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: '0.75rem' }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: '0.6rem' }}>
                    <LoadingSpinner size="sm" />
                    <div>
                      <strong>Running Hybrid Adaptive Conflict Repair...</strong>
                      <div style={{ fontSize: '0.74rem', color: 'var(--color-text-tertiary)' }}>
                        Executing Strategy A (Local Repair) → Strategy B (Neighbour Expansion) → Strategy C (Global Re-Optimization) with independent H1–H10 check.
                      </div>
                    </div>
                  </div>
                  <Button variant="danger" size="sm" leftIcon={<StopCircle size={13} />} onClick={handleCancelRepair}>
                    Cancel Repair
                  </Button>
                </div>
              ) : repairPreview ? (
                <>
                  <div className="repair-preview-header">
                    <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', flexWrap: 'wrap' }}>
                      <Wrench size={17} className="text-terracotta" />
                      <strong>Adaptive Conflict Repair Proposal</strong>
                      <Badge
                        variant={
                          repairPreview.repairStatus === 'OPTIMAL' || repairPreview.repairStatus === 'FEASIBLE'
                            ? 'jade'
                            : repairPreview.repairStatus === 'CANCELLED'
                            ? 'gold'
                            : 'crimson'
                        }
                        size="sm"
                      >
                        {repairPreview.repairStatus}
                      </Badge>
                      <Badge variant="neutral" size="sm">
                        {formatRepairStrategyLabel(repairPreview.strategyUsed)}
                      </Badge>
                      {repairPreview.independentValidationPassed && (
                        <Badge variant="jade" size="sm">
                          Independently Validated (H1–H10)
                        </Badge>
                      )}
                    </div>
                    <span style={{ fontSize: '0.74rem', color: 'var(--color-text-tertiary)' }}>
                      {repairPreview.totalElapsedMs} ms • Base Rev {repairPreview.baseRevision}
                    </span>
                  </div>

                  <div
                    className={`validation-alert-banner ${
                      repairPreview.canApply ? 'is-pass' : 'is-fail'
                    }`}
                    style={{ margin: 0 }}
                  >
                    {repairPreview.canApply ? (
                      <CheckCircle2 size={16} className="text-jade" />
                    ) : (
                      <AlertTriangle size={16} className="text-crimson" />
                    )}
                    <span>{repairPreview.message}</span>
                  </div>

                  {/* Conflict Classification Record (Pre-Existing vs Introduced vs Resolved vs Remaining) */}
                  <div className="repair-conflict-summary-grid">
                    <div className="repair-stat-tile">
                      <div className="repair-stat-tile__label">Pre-Existing Conflicts</div>
                      <div className="repair-stat-tile__value">
                        {repairPreview.conflicts.preExistingCount}
                      </div>
                    </div>
                    <div className="repair-stat-tile">
                      <div className="repair-stat-tile__label">Introduced By Edit</div>
                      <div className="repair-stat-tile__value text-crimson">
                        {repairPreview.conflicts.introducedByEditCount}
                      </div>
                    </div>
                    <div className="repair-stat-tile">
                      <div className="repair-stat-tile__label">Resolved By Repair</div>
                      <div className="repair-stat-tile__value text-jade">
                        {repairPreview.conflicts.resolvedCount}
                      </div>
                    </div>
                    <div className="repair-stat-tile">
                      <div className="repair-stat-tile__label">Remaining After Repair</div>
                      <div
                        className={`repair-stat-tile__value ${
                          repairPreview.conflicts.remainingCount === 0 ? 'text-jade' : 'text-crimson'
                        }`}
                      >
                        {repairPreview.conflicts.remainingCount}
                      </div>
                    </div>
                    <div className="repair-stat-tile">
                      <div className="repair-stat-tile__label">Changed Assignments</div>
                      <div className="repair-stat-tile__value">
                        {repairPreview.metrics.changedAssignmentsCount}
                        <span style={{ fontSize: '0.7rem', fontWeight: 400, marginLeft: '0.3rem', color: 'var(--color-text-tertiary)' }}>
                          ({repairPreview.metrics.protectedAssignmentsMovedCount} Prot / {repairPreview.metrics.flexibleAssignmentsMovedCount} Flex)
                        </span>
                      </div>
                    </div>
                    <div className="repair-stat-tile">
                      <div className="repair-stat-tile__label">Quality Impact</div>
                      <div className="repair-stat-tile__value text-gold">
                        {repairPreview.metrics.qualityBefore.toFixed(1)} → {repairPreview.metrics.qualityAfter.toFixed(1)}
                        <span style={{ fontSize: '0.72rem', marginLeft: '0.25rem' }}>
                          ({repairPreview.metrics.qualityDelta >= 0 ? '+' : ''}
                          {repairPreview.metrics.qualityDelta.toFixed(1)})
                        </span>
                      </div>
                    </div>
                  </div>

                  {/* Scope & Soft Objectives Summary */}
                  <div className="swap-impact-metrics">
                    <span>
                      <strong>Affected Classes ({repairPreview.affectedClasses.length}):</strong>{' '}
                      {repairPreview.affectedClasses.join(', ') || 'None'}
                    </span>
                    <span>•</span>
                    <span>
                      <strong>Affected Teachers ({repairPreview.affectedTeachers.length}):</strong>{' '}
                      {repairPreview.affectedTeachers.join(', ') || 'None'}
                    </span>
                    <span>•</span>
                    <span>
                      <strong>Soft Δ (S1/S2/S4):</strong>{' '}
                      {repairPreview.metrics.softPenaltyDelta > 0 ? '+' : ''}
                      {repairPreview.metrics.softPenaltyDelta} (S1 {repairPreview.metrics.s1Delta >= 0 ? `+${repairPreview.metrics.s1Delta}` : repairPreview.metrics.s1Delta}, S2 {repairPreview.metrics.s2Delta >= 0 ? `+${repairPreview.metrics.s2Delta}` : repairPreview.metrics.s2Delta}, S4 {repairPreview.metrics.s4Delta >= 0 ? `+${repairPreview.metrics.s4Delta}` : repairPreview.metrics.s4Delta}; S3/S5/S6 Not Evaluated)
                    </span>
                  </div>

                  {/* All Moved Assignments Table (Before & After across all affected classes) */}
                  {repairPreview.movedAssignments.length > 0 && (
                    <div style={{ overflowX: 'auto' }}>
                      <table className="repair-delta-table">
                        <thead>
                          <tr>
                            <th>Class</th>
                            <th>Slot</th>
                            <th>Before</th>
                            <th>After</th>
                            <th>Protection</th>
                            <th>Role</th>
                          </tr>
                        </thead>
                        <tbody>
                          {repairPreview.movedAssignments.map((delta, idx) => (
                            <tr key={idx}>
                              <td><strong>{delta.classDisplayName}</strong></td>
                              <td>
                                {delta.day} P{delta.period}
                                {delta.timing ? (
                                  <span style={{ display: 'block', fontSize: '0.69rem', color: 'var(--color-text-tertiary)' }}>
                                    {delta.timing}
                                  </span>
                                ) : null}
                              </td>
                              <td>
                                {delta.previousAssignment.isFree
                                  ? 'FREE'
                                  : `${delta.previousAssignment.subject} (${delta.previousAssignment.teacherCode})`}
                              </td>
                              <td>
                                <strong>
                                  {delta.proposedAssignment.isFree
                                    ? 'FREE'
                                    : `${delta.proposedAssignment.subject} (${delta.proposedAssignment.teacherCode})`}
                                </strong>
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
                                  {delta.protectionLevel}
                                </Badge>
                              </td>
                              <td>
                                <Badge variant={delta.role === 'REQUESTED_EDIT' ? 'jade' : 'neutral'} size="sm">
                                  {delta.role === 'REQUESTED_EDIT' ? 'Requested Edit' : 'Repair Move'}
                                </Badge>
                              </td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  )}

                  {/* Conflict & Solver Diagnostic Details */}
                  {(repairPreview.conflicts.introducedByEditConflicts.length > 0 ||
                    repairPreview.conflicts.preExistingConflicts.length > 0 ||
                    repairPreview.attemptHistory.length > 0) && (
                    <details className="swap-existing-warnings">
                      <summary>
                        <Info size={14} />
                        <span>
                          Inspect Conflict Classification &amp; Solver Strategy Trace ({repairPreview.attemptHistory.length} stage(s))
                        </span>
                      </summary>
                      <div style={{ marginTop: '0.5rem', display: 'flex', flexDirection: 'column', gap: '0.45rem' }}>
                        {repairPreview.conflicts.introducedByEditConflicts.map((c, i) => (
                          <div key={`intro-${i}`}>
                            <strong>[Introduced • {c.constraintId}]</strong> {c.day} P{c.period} • {c.className} • {c.teacher}: {c.reason}
                          </div>
                        ))}
                        {repairPreview.conflicts.preExistingConflicts.map((c, i) => (
                          <div key={`pre-${i}`}>
                            <strong>[Pre-Existing • {c.constraintId}]</strong> {c.day} P{c.period} • {c.className}: {c.reason}
                          </div>
                        ))}
                        {repairPreview.attemptHistory.map((att, i) => (
                          <div key={`att-${i}`} style={{ color: 'var(--color-text-tertiary)' }}>
                            <strong>{formatRepairStrategyLabel(att.strategy)}:</strong> {att.status} ({att.elapsedMs} ms, {att.unlockedSlotsCount} unlocked slots, {att.variablesCount} vars) — {att.detail}
                          </div>
                        ))}
                      </div>
                    </details>
                  )}

                  {/* Explicit Approval Controls */}
                  <div className="swap-preview-actions">
                    <Button
                      variant="outline"
                      size="sm"
                      leftIcon={<X size={14} />}
                      onClick={handleRejectRepair}
                      disabled={isApplyingRepair}
                    >
                      Reject Repair
                    </Button>
                    <Button
                      variant="primary"
                      size="sm"
                      leftIcon={<Check size={14} />}
                      onClick={handleApplyRepair}
                      disabled={!repairPreview.canApply || !repairPreview.independentValidationPassed || isApplyingRepair}
                      isLoading={isApplyingRepair}
                    >
                      Apply Repair
                    </Button>
                  </div>
                </>
              ) : null}
            </div>
          )}

          {/* Grid Content */}
          {isLoadingGrid ? (
            <div style={{ padding: '2rem' }}>
              <LoadingSkeleton height="3rem" width="100%" className="mb-2" />
              <LoadingSkeleton height="15rem" width="100%" />
            </div>
          ) : currentGrid ? (
            <div className="grid-table-wrapper">
              <table className="timetable-table">
                <thead>
                  <tr>
                    {currentGrid.headers.map((h, i) => (
                      <th
                        key={i}
                        className={i === 0 ? 'th-day' : h.toLowerCase().includes('recess') ? 'th-recess' : ''}
                      >
                        {h}
                      </th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {currentGrid.rowLabels.map((dayLabel, rIdx) => {
                    const rowCells = currentGrid.cells[rIdx] || [];
                    return (
                      <tr key={dayLabel}>
                        {/* Day Label Column */}
                        <td className="td-day-label">{dayLabel}</td>

                        {/* Period & Break Columns */}
                        {rowCells.map((cell, cIdx) => {
                          const isRecess = cell.isRecess;
                          const isFree = cell.isFree;
                          const periodNum = getPeriodNumber(
                            rowCells,
                            cIdx,
                            currentGrid.headers,
                            summary?.dailyPeriods,
                            dayLabel
                          );
                          const isHighlighted = isCellHighlighted(highlightedCells, dayLabel, periodNum);

                          const dayUpper = dayLabel.trim().toUpperCase();
                          const isSource =
                            selectedSourceSlot !== null &&
                            selectedSourceSlot.day === dayUpper &&
                            selectedSourceSlot.period === periodNum;
                          const isTarget =
                            selectedTargetSlot !== null &&
                            selectedTargetSlot.day === dayUpper &&
                            selectedTargetSlot.period === periodNum;

                          const isEditable = isEditMode && viewMode === 'class' && !isRecess && periodNum !== null;
                          const destEval =
                            isEditMode &&
                            selectedSourceSlot !== null &&
                            !isSource &&
                            !isTarget &&
                            periodNum !== null
                              ? destinationsMap[buildSlotKey(dayUpper, periodNum)]
                              : undefined;

                          let destClass = '';
                          let destPillText: string | null = null;
                          let destPillKind = '';
                          if (destEval) {
                            if (destEval.classification === 'VALID') {
                              destClass = 'is-dest-valid';
                              destPillKind = 'is-valid';
                              destPillText = destEval.softPenaltyDelta < 0 ? `Valid (${destEval.qualityDelta >= 0 ? `+${destEval.qualityDelta.toFixed(1)}` : destEval.qualityDelta.toFixed(1)})` : 'Valid';
                            } else if (destEval.classification === 'VALID_WITH_WARNING') {
                              destClass = 'is-dest-warning';
                              destPillKind = 'is-warning';
                              destPillText = 'Warning';
                            } else if (destEval.classification === 'VALID_WITH_PENALTY') {
                              destClass = 'is-dest-penalty';
                              destPillKind = 'is-penalty';
                              destPillText = `+${destEval.softPenaltyDelta} Pen`;
                            } else if (destEval.classification === 'INVALID') {
                              destClass = 'is-dest-invalid';
                              destPillKind = 'is-invalid';
                              destPillText = 'Conflict';
                            } else if (destEval.classification === 'NO_OP') {
                              destPillKind = 'is-neutral';
                              destPillText = 'Same';
                            }
                          }

                          let catClass = 'cell--core';
                          if (isRecess) catClass = 'cell--recess';
                          else if (isFree) catClass = 'cell--free';
                          else if (cell.category === 'ACTIVITY') catClass = 'cell--activity';
                          else if (cell.category === 'SPECIAL_CURRICULAR') catClass = 'cell--special';
                          else if (cell.category === 'LAB') catClass = 'cell--lab';

                          const protLevel =
                            viewMode === 'class' && periodNum !== null
                              ? getSlotProtectionLevel(protectionsMap, selectedClass, dayUpper, periodNum)
                              : 'FLEXIBLE';
                          const protClass =
                            protLevel === 'HARD_LOCK'
                              ? 'is-hard-locked'
                              : protLevel === 'PROTECTED'
                              ? 'is-protected'
                              : '';

                          const tooltipText = destEval
                            ? `${cell.fullText}\nProtection: ${protLevel}\n${destEval.summaryReason}`
                            : isEditable
                            ? `${cell.fullText}\nProtection: ${protLevel}\n(Click to select for swap/move or change protection)`
                            : cell.fullText;

                          return (
                            <td key={cIdx}>
                              <div
                                className={`timetable-cell ${catClass} ${isHighlighted ? 'is-highlighted' : ''} ${
                                  isEditable ? 'is-editable' : ''
                                } ${isRecess ? 'is-recess-locked' : ''} ${isSource ? 'is-source-selected' : ''} ${
                                  isTarget ? 'is-target-selected' : ''
                                } ${destClass} ${protClass}`}
                                title={tooltipText}
                                onClick={() => handleCellClick(dayLabel, cIdx, cell, rowCells)}
                              >
                                <span className="cell-main">{cell.mainText}</span>
                                {cell.subText && <span className="cell-sub">{cell.subText}</span>}
                                {protLevel === 'HARD_LOCK' && (
                                  <span className="cell-prot-badge is-hard-lock">
                                    <Lock size={9} /> Hard Lock
                                  </span>
                                )}
                                {protLevel === 'PROTECTED' && (
                                  <span className="cell-prot-badge is-protected">
                                    <Shield size={9} /> Protected
                                  </span>
                                )}
                                {destPillText && (
                                  <span className={`cell-dest-pill ${destPillKind}`}>{destPillText}</span>
                                )}
                              </div>
                            </td>
                          );
                        })}
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          ) : (
            <div style={{ padding: '2rem', textAlign: 'center' }}>
              <LoadingSpinner size="md" label="Loading grid matrix..." />
            </div>
          )}
        </div>
      )}

      {/* 5. Diagnostics & Validation Inspector Tab */}
      {summary?.available && activeTab === 'diagnostics' && (
        <div className="diagnostics-section">
          {/* Summary Cards */}
          <div className="diagnostics-cards-grid">
            <div className="diag-stat-card">
              <div className="diag-stat-title">Overall Quality Index</div>
              <div className="diag-stat-val text-gold">
                {validation ? validation.overallQualityIndex.toFixed(1) : typeof summary.qualityIndex === 'number' ? summary.qualityIndex.toFixed(1) : '—'}
                <span style={{ fontSize: '0.9rem', color: 'var(--color-ivory-dim)' }}> / 100</span>
              </div>
            </div>

            <div className="diag-stat-card">
              <div className="diag-stat-title">Hard Constraints Status (H1–H10)</div>
              <div className="diag-stat-val text-jade">
                {validation?.allHardConstraintsPassed ? 'PASS (0 Violations)' : 'VIOLATIONS'}
              </div>
            </div>

            <div className="diag-stat-card">
              <div className="diag-stat-title">Evaluated Soft Penalty (S1, S2, S4)</div>
              <div className="diag-stat-val text-terracotta">
                {validation?.totalSoftPenalty ?? summary.totalSoftPenalty ?? 0} Penalty Units
              </div>
            </div>

            <div className="diag-stat-card">
              <div className="diag-stat-title">Solve Duration</div>
              <div className="diag-stat-val">
                {summary.solveTimeSeconds ? summary.solveTimeSeconds.toFixed(2) : '—'}s
              </div>
            </div>
          </div>

          {/* Hard / Soft Constraint Checks Table */}
          <Card
            title={
              <span className="card-title-cluster">
                <ShieldCheck size={18} className="text-jade" />
                <span>Institutional Rules & Constraints Verification</span>
              </span>
            }
            subtitle="Verified independently against SIES academic timetable requirements"
            accentBorder="jade"
          >
            <table className="diag-violations-table">
              <thead>
                <tr>
                  <th>Rule ID</th>
                  <th>Constraint Name</th>
                  <th>Type</th>
                  <th>Status</th>
                  <th>Violations</th>
                  <th>Penalty</th>
                </tr>
              </thead>
              <tbody>
                {validation?.checks.map((chk) => (
                  <tr key={chk.constraintId}>
                    <td><code>{chk.constraintId}</code></td>
                    <td>
                      <div>{chk.name}</div>
                      {chk.definitionNote && (
                        <div style={{ fontSize: '0.72rem', color: 'var(--color-text-tertiary)', marginTop: '0.15rem' }}>
                          {chk.definitionNote}
                        </div>
                      )}
                    </td>
                    <td>
                      <Badge variant={chk.type === 'HARD' ? 'crimson' : 'gold'} size="sm">
                        {chk.type === 'HARD' ? 'Mandatory Rule' : 'Preference Rule'}
                      </Badge>
                    </td>
                    <td>
                      <Badge
                        variant={
                          chk.status === 'PASS'
                            ? 'jade'
                            : chk.status === 'OPTIMIZED'
                            ? chk.penaltyScore === 0
                              ? 'jade'
                              : 'gold'
                            : chk.status === 'NOT_EVALUATED' || chk.status === 'DISABLED'
                            ? 'neutral'
                            : 'crimson'
                        }
                        size="sm"
                      >
                        {chk.implementationStatus === 'NOT_IMPLEMENTED' || chk.status === 'NOT_EVALUATED'
                          ? 'NOT EVALUATED'
                          : chk.status}
                      </Badge>
                    </td>
                    <td>{chk.implementationStatus === 'NOT_IMPLEMENTED' ? '—' : chk.violationCount}</td>
                    <td>{chk.implementationStatus === 'NOT_IMPLEMENTED' ? '— (0)' : chk.penaltyScore}</td>
                  </tr>
                )) ?? (
                  <tr><td colSpan={6}>No validation checks loaded.</td></tr>
                )}
              </tbody>
            </table>
          </Card>

          {/* Granular Violations List with Navigation */}
          {validation && validation.violations && validation.violations.length > 0 && (
            <Card
              title={
                <span className="card-title-cluster">
                  <AlertTriangle size={18} className="text-terracotta" />
                  <span>Flagged Schedule Items ({validation.violations.length})</span>
                </span>
              }
              subtitle="Click any item to jump directly to the relevant period in the timetable matrix"
              accentBorder="terracotta"
            >
              <table className="diag-violations-table">
                <thead>
                  <tr>
                    <th>Rule</th>
                    <th>Class</th>
                    <th>Teacher</th>
                    <th>Slot</th>
                    <th>Subject</th>
                    <th>Reason</th>
                  </tr>
                </thead>
                <tbody>
                  {validation.violations.map((v, i) => (
                    <tr
                      key={i}
                      className="diag-row-clickable"
                      onClick={() => handleNavigateToViolation(v)}
                      title="Click to view in schedule matrix"
                    >
                      <td><code>{v.constraintId}</code></td>
                      <td><strong>{v.className || '—'}</strong></td>
                      <td>{v.teacher || '—'}</td>
                      <td>{v.day} {v.period ? `P${v.period}` : ''}</td>
                      <td>{v.subject || '—'}</td>
                      <td>{v.reason}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </Card>
          )}
        </div>
      )}

      {/* 5B. Scheduling Intelligence & Analytics Insights View */}
      {summary?.available && activeTab === 'insights' && (
        <SchedulingInsightsPanel
          client={client}
          revision={summary.revision ?? 1}
          summary={summary}
          selectedClassId={selectedClass}
          selectedTeacherCode={selectedTeacher}
          onInspectClass={(classId) => {
            const resolved = resolveClassIdFromList(classId, summary.classes || []);
            setSelectedClass(resolved || classId);
            setViewMode('class');
            setActiveTab('grid');
          }}
          onInspectTeacher={(teacherCode) => {
            setSelectedTeacher(teacherCode);
            setViewMode('teacher');
            setActiveTab('grid');
          }}
        />
      )}

      {/* 6. Production Exporters Action Panel */}
      {summary?.available && (
        <div className="exporters-action-bar">
          <div className="exporters-action-bar__info">
            <div style={{ display: 'flex', alignItems: 'center', gap: '0.6rem', flexWrap: 'wrap' }}>
              <strong>Production Document Exporters</strong>
              <Badge
                variant={exportStatus && !exportStatus.exportsSynced ? 'gold' : 'jade'}
                size="sm"
              >
                {exportStatus && !exportStatus.exportsSynced
                  ? 'Export Sync Pending'
                  : `Exports Synced (Rev ${summary.revision ?? 1})`}
              </Badge>
            </div>
            <p>Download generated Excel workbooks, verified CSV datasets, or formatted class PDF timetables. Downloads automatically reflect the latest committed edits.</p>
          </div>

          {exportNotice && (
            <div
              style={{
                width: '100%',
                padding: '0.6rem 0.85rem',
                borderRadius: 'var(--radius-sm)',
                fontSize: 'var(--text-xs)',
                fontWeight: 600,
                backgroundColor: exportNotice.type === 'success' ? 'var(--color-emerald-light, #ecfdf5)' : 'var(--color-danger-light, #fef2f2)',
                color: exportNotice.type === 'success' ? 'var(--color-emerald, #059669)' : 'var(--color-danger, #dc2626)',
                border: `1px solid ${exportNotice.type === 'success' ? '#a7f3d0' : '#fecaca'}`,
                display: 'flex',
                alignItems: 'center',
                gap: '0.5rem',
              }}
            >
              <span>{exportNotice.message}</span>
            </div>
          )}

          {folderOpenNotice && (
            <div
              style={{
                width: '100%',
                padding: '0.5rem 0.85rem',
                borderRadius: 'var(--radius-sm)',
                fontSize: 'var(--text-xs)',
                backgroundColor: 'var(--color-bg-secondary, #f8fafc)',
                color: 'var(--color-text-secondary, #475569)',
                border: '1px solid var(--color-border, #cbd5e1)',
              }}
            >
              {folderOpenNotice}
            </div>
          )}

          <div className="export-buttons-group">
            <Button
              variant={exportStatus && !exportStatus.exportsSynced ? 'primary' : 'outline'}
              size="sm"
              leftIcon={<RotateCcw size={14} />}
              onClick={handleSyncExports}
              isLoading={isSyncingExports}
            >
              Sync Exports Now
            </Button>
            {/* Master Excel */}
            <Button
              variant="primary"
              size="sm"
              leftIcon={<FileSpreadsheet size={14} />}
              isLoading={exportingType === 'excel'}
              disabled={exportingType !== null}
              onClick={() => handleExportDownload('excel')}
            >
              Master Excel (.xlsx)
            </Button>

            {/* Class PDF */}
            <Button
              variant="secondary"
              size="sm"
              leftIcon={<FileText size={14} />}
              isLoading={exportingType === 'pdf'}
              disabled={exportingType !== null || !selectedClass}
              onClick={() => handleExportDownload('pdf', selectedClass)}
            >
              Class {selectedClass || '—'} PDF
            </Button>

            {/* Student CSV */}
            <Button
              variant="secondary"
              size="sm"
              leftIcon={<Users size={14} />}
              isLoading={exportingType === 'student_csv'}
              disabled={exportingType !== null}
              onClick={() => handleExportDownload('student_csv')}
            >
              Student CSV
            </Button>

            {/* Teacher CSV */}
            <Button
              variant="secondary"
              size="sm"
              leftIcon={<User size={14} />}
              isLoading={exportingType === 'teacher_csv'}
              disabled={exportingType !== null}
              onClick={() => handleExportDownload('teacher_csv')}
            >
              Teacher CSV
            </Button>

            {/* Open Folder in Windows Explorer */}
            <Button
              variant="outline"
              size="sm"
              leftIcon={<FolderOpen size={14} />}
              isLoading={isOpeningFolder}
              disabled={isOpeningFolder}
              onClick={handleOpenFolder}
            >
              Output Folder
            </Button>
          </div>
        </div>
      )}
    </div>
  );
};

export default TimetableStudioView;
