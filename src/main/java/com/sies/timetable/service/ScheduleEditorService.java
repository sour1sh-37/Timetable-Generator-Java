package com.sies.timetable.service;

import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;
import com.sies.timetable.solver.AdaptiveRepairSolver;
import com.sies.timetable.validator.ScheduleValidator;

import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;

/**
 * Service layer coordinating interactive timetable editing, concurrency locking,
 * decoupled background export synchronization, conflict-aware destination classification,
 * ranked smart replacement suggestions, and immutable before-and-after edit previews.
 */
public class ScheduleEditorService {

    public static class ConcurrentEditException extends IllegalStateException {
        public ConcurrentEditException(String message) {
            super(message);
        }
    }

    public record SlotCoordinate(String day, int period, String timing) {}

    public record AssignmentSummary(
            String classId,
            String classDisplayName,
            String subject,
            String subjectCategory,
            String teacherCode,
            String teacherName,
            Integer allocationId,
            boolean isFree
    ) {}

    public record AffectedEntry(
            String classId,
            String day,
            int period,
            String timing,
            AssignmentSummary before,
            AssignmentSummary after
    ) {}

    public record TeacherImpact(
            String teacherCode,
            String teacherName,
            Map<String, Integer> dailyLoadsBefore,
            Map<String, Integer> dailyLoadsAfter
    ) {}

    public record SoftObjectiveImpact(
            String constraintId,
            String name,
            boolean evaluated,
            int penaltyBefore,
            int penaltyAfter,
            int penaltyDelta,
            String note,
            String status
    ) {
        public SoftObjectiveImpact(
                String constraintId,
                String name,
                boolean evaluated,
                int penaltyBefore,
                int penaltyAfter,
                int penaltyDelta,
                String note
        ) {
            this(constraintId, name, evaluated, penaltyBefore, penaltyAfter, penaltyDelta, note,
                    evaluated ? "OPTIMIZED" : "NOT_EVALUATED");
        }
    }

    public record EditPreview(
            String classId,
            String classDisplayName,
            String operation,
            long baseRevision,
            SlotCoordinate sourceLocation,
            SlotCoordinate targetLocation,
            AssignmentSummary originalSourceAssignment,
            AssignmentSummary proposedSourceAssignment,
            AssignmentSummary originalTargetAssignment,
            AssignmentSummary proposedTargetAssignment,
            List<AffectedEntry> affectedEntries,
            List<TeacherImpact> affectedTeachers,
            int softPenaltyBefore,
            int softPenaltyAfter,
            int softPenaltyDelta,
            int hardViolationsBefore,
            int hardViolationsAfter,
            List<SoftObjectiveImpact> softObjectiveImpacts,
            List<String> newWarnings,
            List<String> resolvedWarnings,
            List<String> relevantExistingWarnings,
            int otherExistingWarningsCount
    ) {}

    public record EditValidationOutcome(
            boolean isValid,
            int hardViolations,
            List<String> errors,
            List<String> warnings,
            EditPreview preview
    ) {}

    public record EditApplyOutcome(
            boolean accepted,
            String message,
            long revision,
            boolean exportsSynced,
            boolean exportsPending,
            List<String> violations,
            EditPreview preview
    ) {}

    public record DestinationEvaluation(
            String day,
            int period,
            String timing,
            String classification, // SOURCE, VALID, VALID_WITH_WARNING, VALID_WITH_PENALTY, INVALID
            boolean isValid,
            boolean hasSoftPenalty,
            boolean hasWarnings,
            int hardViolations,
            int softPenaltyBefore,
            int softPenaltyAfter,
            int softPenaltyDelta,
            AssignmentSummary currentAssignment,
            List<String> errors,
            List<String> warnings,
            List<String> newWarnings,
            String summaryReason
    ) {}

    public record DestinationsOutcome(
            String classId,
            String classDisplayName,
            SlotCoordinate sourceLocation,
            AssignmentSummary sourceAssignment,
            long revision,
            List<DestinationEvaluation> destinations
    ) {}

    public record ReplacementSuggestion(
            int rank,
            String operation, // SWAP or MOVE
            SlotCoordinate sourceLocation,
            SlotCoordinate targetLocation,
            AssignmentSummary proposedAssignmentAtSource,
            AssignmentSummary movedSourceToTarget,
            boolean matchesContext,
            boolean isValid,
            int hardViolations,
            int softPenaltyBefore,
            int softPenaltyAfter,
            int softPenaltyDelta,
            List<String> warnings,
            List<String> newWarnings,
            List<String> resolvedWarnings,
            List<String> reasons,
            EditPreview preview
    ) {}

    public record SuggestionsOutcome(
            String classId,
            String classDisplayName,
            SlotCoordinate sourceLocation,
            AssignmentSummary sourceAssignment,
            long revision,
            int totalEvaluatedCount,
            int totalValidCount,
            int rawValidCount,
            int noOpExcludedCount,
            int duplicatesRemovedCount,
            Map<String, Integer> rejectedCountsByRule,
            List<String> contextNotes,
            List<ReplacementSuggestion> suggestions
    ) {
        public SuggestionsOutcome(
                String classId,
                String classDisplayName,
                SlotCoordinate sourceLocation,
                AssignmentSummary sourceAssignment,
                long revision,
                int totalEvaluatedCount,
                int totalValidCount,
                Map<String, Integer> rejectedCountsByRule,
                List<String> contextNotes,
                List<ReplacementSuggestion> suggestions
        ) {
            this(classId, classDisplayName, sourceLocation, sourceAssignment, revision,
                    totalEvaluatedCount, totalValidCount, totalValidCount, 0, 0,
                    rejectedCountsByRule, contextNotes, suggestions);
        }
    }

    public record ExportStatus(
            boolean available,
            boolean exportsSynced,
            boolean syncing,
            long currentRevision,
            long exportedRevision,
            String lastError
    ) {}

    public record ProtectionCounts(
            int hardLockCount,
            int protectedCount,
            int totalConfigured
    ) {}

    public record ProtectionsOutcome(
            long revision,
            ProtectionCounts counts,
            Map<String, String> protections
    ) {}

    public record RepairPreviewOutcome(
            String proposalId,
            long baseRevision,
            AdaptiveRepairSolver.RepairResult repair
    ) {}

    public record RepairApplyOutcome(
            boolean accepted,
            String message,
            long revision,
            boolean exportsSynced,
            boolean exportsPending,
            String strategyUsed,
            int changedAssignmentsCount,
            List<String> violations,
            boolean canUndo,
            boolean canRedo,
            int undoDepth,
            int redoDepth,
            Map<String, String> protections
    ) {}

    public record RepairRejectOutcome(
            boolean rejected,
            String proposalId,
            String message,
            long currentRevision
    ) {}

    public record RepairCancelOutcome(
            boolean cancelSignaled,
            boolean repairRunning,
            String message
    ) {}

    public record HistoryStatus(
            boolean canUndo,
            boolean canRedo,
            int undoDepth,
            int redoDepth,
            String lastUndoSummary,
            String lastRedoSummary
    ) {}

    public record HistoryActionOutcome(
            boolean accepted,
            String action, // UNDO or REDO
            String message,
            String appliedSummary,
            long revision,
            boolean exportsSynced,
            boolean exportsPending,
            HistoryStatus history,
            Map<String, String> protections
    ) {}

    private record HistoryEntry(
            Schedule schedule,
            ScheduleValidator.ScheduleValidationResult validationResult,
            Map<SlotKey, ProtectionLevel> protectionsSnapshot,
            String summary,
            String entryType
    ) {}

    private record PendingRepairProposal(
            String proposalId,
            long baseRevision,
            AdaptiveRepairSolver.RepairResult result,
            long createdAtMs
    ) {}

    private record SwapEvaluation(
            SchoolClass targetClass,
            Day d1,
            Period p1,
            Day d2,
            Period p2,
            ScheduleAssignment sa1,
            ScheduleAssignment sa2,
            Schedule baselineSchedule,
            ScheduleValidator.ScheduleValidationResult baselineValidation,
            Schedule candidateSchedule,
            ScheduleValidator.ScheduleValidationResult candidateValidation,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config,
            long baseRevision,
            boolean hardLockBlocked,
            String hardLockMessage,
            String operation
    ) {}

    private final Object scheduleLock = new Object();
    private final Object exportLock = new Object();
    private final ExecutorService exportExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "timetable-export-sync");
        t.setDaemon(true);
        return t;
    });

    private volatile TimetableService.GenerationResult latestResult = null;
    private volatile SolverDiagnosticsService.SolverDiagnosticsReport latestDiagnostics = null;
    private volatile ScheduleAnalyticsService.AnalyticsBundle cachedAnalytics = null;
    private volatile boolean scheduleStale = false;
    private volatile boolean generationInProgress = false;
    private volatile long currentRevision = 0L;
    private volatile long exportedRevision = 0L;
    private final AtomicBoolean exportSyncRunning = new AtomicBoolean(false);
    private volatile String lastExportError = null;

    // Unified protection store, pending repair proposals, and transactional undo/redo history
    private static final int MAX_HISTORY_DEPTH = 50;
    private static final int MAX_PENDING_PROPOSALS = 24;
    private final Map<SlotKey, ProtectionLevel> slotProtections = new LinkedHashMap<>();
    private final Deque<HistoryEntry> undoStack = new ArrayDeque<>();
    private final Deque<HistoryEntry> redoStack = new ArrayDeque<>();
    private final Map<String, PendingRepairProposal> pendingRepairProposals = new LinkedHashMap<>();
    private final AtomicBoolean repairInProgress = new AtomicBoolean(false);
    private volatile BiFunction<Schedule, TimetableService.GenerationResult, ScheduleValidator.ScheduleValidationResult> preApplyValidatorOverride = null;

    public void setGenerationInProgress(boolean inProgress) {
        synchronized (scheduleLock) {
            this.generationInProgress = inProgress;
            if (inProgress) {
                this.latestDiagnostics = null;
            }
        }
    }

    public boolean isGenerationInProgress() {
        return generationInProgress;
    }

    public void commitGeneratedResult(TimetableService.GenerationResult result) {
        synchronized (scheduleLock) {
            this.latestResult = result;
            this.latestDiagnostics = result != null ? result.diagnosticsReport() : null;
            this.cachedAnalytics = null;
            this.scheduleStale = false;
            this.generationInProgress = false;
            this.currentRevision++;
            this.exportedRevision = (result != null && result.isSuccess()) ? this.currentRevision : 0L;
            this.lastExportError = null;
            this.slotProtections.clear();
            this.undoStack.clear();
            this.redoStack.clear();
            this.pendingRepairProposals.clear();
        }
    }

    public void setLatestDiagnostics(SolverDiagnosticsService.SolverDiagnosticsReport diagnostics) {
        synchronized (scheduleLock) {
            this.latestDiagnostics = diagnostics;
        }
    }

    public SolverDiagnosticsService.SolverDiagnosticsReport getLatestDiagnostics() {
        synchronized (scheduleLock) {
            return this.latestDiagnostics;
        }
    }

    public void setLatestResult(TimetableService.GenerationResult result) {
        synchronized (scheduleLock) {
            this.latestResult = result;
            this.latestDiagnostics = result != null ? result.diagnosticsReport() : null;
            this.cachedAnalytics = null;
            this.scheduleStale = false;
            this.currentRevision++;
            this.exportedRevision = (result != null && result.isSuccess()) ? this.currentRevision : 0L;
            this.lastExportError = null;
            this.slotProtections.clear();
            this.undoStack.clear();
            this.redoStack.clear();
            this.pendingRepairProposals.clear();
        }
    }

    public void setLatestResultForTesting(TimetableService.GenerationResult result) {
        setLatestResult(result);
    }

    public TimetableService.GenerationResult getLatestResult() {
        synchronized (scheduleLock) {
            return this.latestResult;
        }
    }

    public void markScheduleStale() {
        synchronized (scheduleLock) {
            this.scheduleStale = true;
            this.cachedAnalytics = null;
        }
    }

    public ScheduleAnalyticsService.AnalyticsBundle getOrComputeAnalytics() {
        TimetableService.GenerationResult snapshot;
        long rev;
        boolean stale;
        synchronized (scheduleLock) {
            if (latestResult == null || !latestResult.isSuccess() || latestResult.schedule() == null) {
                return null;
            }
            if (cachedAnalytics != null && cachedAnalytics.revision() == currentRevision && cachedAnalytics.isStale() == scheduleStale) {
                return cachedAnalytics;
            }
            snapshot = latestResult;
            rev = currentRevision;
            stale = scheduleStale;
        }

        ScheduleAnalyticsService.AnalyticsBundle computed = ScheduleAnalyticsService.analyze(rev, stale, snapshot);
        if (computed != null) {
            synchronized (scheduleLock) {
                if (this.currentRevision == rev && this.scheduleStale == stale && this.latestResult == snapshot) {
                    this.cachedAnalytics = computed;
                }
            }
        }
        return computed;
    }

    public boolean isScheduleStale() {
        return this.scheduleStale;
    }

    public long getCurrentRevision() {
        return this.currentRevision;
    }

    public ExportStatus getExportStatus() {
        synchronized (scheduleLock) {
            boolean avail = latestResult != null && latestResult.isSuccess() && latestResult.schedule() != null;
            boolean synced = avail && exportedRevision >= currentRevision;
            return new ExportStatus(avail, synced, exportSyncRunning.get(), currentRevision, exportedRevision, lastExportError);
        }
    }

    public ExportStatus syncExportsNow() throws Exception {
        ensureExportsSynced();
        return getExportStatus();
    }

    public void triggerAsyncExportSync() {
        if (exportExecutor.isShutdown()) {
            return;
        }
        exportExecutor.submit(() -> {
            try {
                ensureExportsSynced();
            } catch (Exception e) {
                lastExportError = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            }
        });
    }

    public void ensureExportsSynced() throws Exception {
        synchronized (exportLock) {
            while (true) {
                TimetableService.GenerationResult snapshot;
                long targetRevision;
                synchronized (scheduleLock) {
                    if (latestResult == null || !latestResult.isSuccess() || latestResult.schedule() == null) {
                        return;
                    }
                    if (exportedRevision >= currentRevision) {
                        return;
                    }
                    snapshot = latestResult;
                    targetRevision = currentRevision;
                }

                exportSyncRunning.set(true);
                try {
                    TimetableService.exportAll(
                            snapshot.schedule(),
                            snapshot.reconciliationResult(),
                            snapshot.validationResult(),
                            snapshot.config()
                    );
                    synchronized (scheduleLock) {
                        if (targetRevision > exportedRevision) {
                            exportedRevision = targetRevision;
                        }
                        lastExportError = null;
                    }
                } catch (Exception e) {
                    lastExportError = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                    throw e;
                } finally {
                    exportSyncRunning.set(false);
                }

                synchronized (scheduleLock) {
                    if (exportedRevision >= currentRevision) {
                        return;
                    }
                }
            }
        }
    }

    public void shutdown() {
        exportExecutor.shutdown();
        try {
            if (!exportExecutor.awaitTermination(2, TimeUnit.SECONDS)) {
                exportExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            exportExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    public EditValidationOutcome validateSwapEdit(String classId, String sourceDay, int sourcePeriod,
                                                  String targetDay, int targetPeriod) {
        return validateEdit(classId, sourceDay, sourcePeriod, targetDay, targetPeriod, "SWAP");
    }

    public EditValidationOutcome validateEdit(String classId, String sourceDay, int sourcePeriod,
                                              String targetDay, int targetPeriod, String operation) {
        TimetableService.GenerationResult snapshot;
        long rev;
        synchronized (scheduleLock) {
            if (generationInProgress) {
                throw new ConcurrentEditException("Timetable generation is currently in progress. Wait for generation to finish before editing.");
            }
            snapshot = latestResult;
            rev = currentRevision;
        }
        SwapEvaluation eval = evaluateSwapOnSnapshot(snapshot, rev, classId, sourceDay, sourcePeriod, targetDay, targetPeriod, operation);
        return toValidationOutcome(eval);
    }

    public EditApplyOutcome applySwapEdit(String classId, String sourceDay, int sourcePeriod,
                                          String targetDay, int targetPeriod, Long expectedRevision) {
        return applyEdit(classId, sourceDay, sourcePeriod, targetDay, targetPeriod, expectedRevision, "SWAP");
    }

    public EditApplyOutcome applyEdit(String classId, String sourceDay, int sourcePeriod,
                                      String targetDay, int targetPeriod, Long expectedRevision, String operation) {
        SwapEvaluation eval;
        long newRevision;
        synchronized (scheduleLock) {
            if (generationInProgress) {
                throw new ConcurrentEditException("Cannot apply timetable edits while timetable generation is in progress.");
            }
            if (expectedRevision != null && expectedRevision != currentRevision) {
                throw new ConcurrentEditException("The timetable changed since this preview was calculated. Please re-validate before applying.");
            }

            eval = evaluateSwapOnSnapshot(latestResult, currentRevision, classId, sourceDay, sourcePeriod, targetDay, targetPeriod, operation);
            if (eval.hardLockBlocked()) {
                EditPreview preview = buildPreview(eval);
                return new EditApplyOutcome(
                        false,
                        eval.hardLockMessage(),
                        currentRevision,
                        exportedRevision >= currentRevision,
                        false,
                        List.of(eval.hardLockMessage()),
                        preview
                );
            }
            if (!eval.candidateValidation().allHardConstraintsPassed()) {
                List<String> errors = eval.candidateValidation().getHardViolations().stream()
                        .map(ScheduleValidator.ViolationDetail::getFormattedSummary)
                        .toList();
                EditPreview preview = buildPreview(eval);
                return new EditApplyOutcome(
                        false,
                        "Manual edit violates hard constraints and cannot be saved.",
                        currentRevision,
                        exportedRevision >= currentRevision,
                        false,
                        errors,
                        preview
                );
            }

            String opLabel = "MOVE".equals(eval.operation()) ? "move" : "swap";
            String arrow = "MOVE".equals(eval.operation()) ? "->" : "<->";
            String summaryDesc = String.format("Manual %s in %s: %s P%d %s %s P%d",
                    opLabel, eval.targetClass().getDisplayName(), eval.d1().getDisplayName(), eval.p1().getIndex(),
                    arrow, eval.d2().getDisplayName(), eval.p2().getIndex());
            pushUndoSnapshotLocked(summaryDesc, "MOVE".equals(eval.operation()) ? "MANUAL_MOVE" : "MANUAL_SWAP");

            SlotKey sk1 = SlotKey.of(eval.targetClass(), eval.d1(), eval.p1().getIndex());
            SlotKey sk2 = SlotKey.of(eval.targetClass(), eval.d2(), eval.p2().getIndex());
            ProtectionLevel prot1 = slotProtections.getOrDefault(sk1, ProtectionLevel.FLEXIBLE);
            ProtectionLevel prot2 = slotProtections.getOrDefault(sk2, ProtectionLevel.FLEXIBLE);
            setProtectionEntryLocked(sk1, prot2);
            setProtectionEntryLocked(sk2, prot1);

            TimetableService.GenerationResult updatedResult = new TimetableService.GenerationResult(
                    true, null, eval.candidateSchedule(), latestResult.reconciliationResult(),
                    eval.candidateValidation(), latestResult.config(), latestResult.outputDir(),
                    latestResult.excelFile(), latestResult.studentCsvFile(), latestResult.teacherCsvFile(),
                    latestResult.pdfDir(), latestResult.solveTimeSeconds(),
                    latestResult.profiling(), latestResult.telemetry(), latestResult.inputChecks(),
                    latestResult.diagnosticsReport()
            );
            this.latestResult = updatedResult;
            this.cachedAnalytics = null;
            this.currentRevision++;
            newRevision = this.currentRevision;
            pruneStaleProposalsLocked();
        }

        // Decoupled background export synchronization: edit returns immediately without blocking on 26 PDFs.
        triggerAsyncExportSync();

        EditPreview preview = buildPreview(eval);
        return new EditApplyOutcome(
                true,
                "Manual timetable edit applied to schedule; background export sync queued.",
                newRevision,
                false,
                true,
                Collections.emptyList(),
                preview
        );
    }

    public DestinationsOutcome evaluateDestinations(String classId, String sourceDay, int sourcePeriod) {
        TimetableService.GenerationResult snapshot;
        long rev;
        Map<SlotKey, ProtectionLevel> protSnapshot;
        synchronized (scheduleLock) {
            if (generationInProgress) {
                throw new ConcurrentEditException("Timetable generation is currently in progress.");
            }
            snapshot = requireActiveSnapshot(latestResult);
            rev = currentRevision;
            protSnapshot = new LinkedHashMap<>(slotProtections);
        }

        SchoolConfig config = snapshot.config();
        AllocationReconciler.ReconciliationResult recResult = snapshot.reconciliationResult();
        Schedule baseline = snapshot.schedule();
        ScheduleValidator.ScheduleValidationResult baseVal = resolveBaselineValidation(snapshot);

        SchoolClass targetClass = resolveClass(recResult, classId);
        Day d1 = parseDay(sourceDay);
        Period p1 = resolveActivePeriod(config, d1, sourcePeriod);
        ScheduleAssignment sa1 = baseline.getAssignment(targetClass, d1, p1);
        ProtectionLevel srcProtection = protSnapshot.getOrDefault(SlotKey.of(targetClass, d1, p1.getIndex()), ProtectionLevel.FLEXIBLE);
        Set<String> baseWarningKeys = extractSoftWarningKeys(baseVal);
        int baseSoftPenalty = baseVal.totalSoftPenalty();

        List<DestinationEvaluation> evaluations = new ArrayList<>();
        for (Day d2 : config.getDays()) {
            int maxPForDay = config.getDailyPeriods(d2);
            for (int p2Num = 1; p2Num <= maxPForDay; p2Num++) {
                Period p2 = config.getPeriods().get(p2Num);
                if (p2 == null) continue;
                ScheduleAssignment sa2 = baseline.getAssignment(targetClass, d2, p2);
                String timing = formatPeriodTiming(config, d2, p2Num, p2);
                AssignmentSummary currentSummary = toAssignmentSummary(targetClass, sa2);

                if (d1 == d2 && p1.getIndex() == p2Num) {
                    evaluations.add(new DestinationEvaluation(
                            d2.name(), p2Num, timing, "SOURCE", true, false, false,
                            0, baseSoftPenalty, baseSoftPenalty, 0,
                            currentSummary,
                            Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                            "Currently selected slot."
                    ));
                    continue;
                }

                if (sa1 == null && sa2 == null) {
                    evaluations.add(new DestinationEvaluation(
                            d2.name(), p2Num, timing, "INVALID", false, false, false,
                            1, baseSoftPenalty, baseSoftPenalty, 0,
                            currentSummary,
                            List.of("Both source and destination slots are empty spare periods."),
                            Collections.emptyList(), Collections.emptyList(),
                            "Both slots are empty."
                    ));
                    continue;
                }

                if (isSameEffectiveAssignment(sa1, sa2)) {
                    evaluations.add(new DestinationEvaluation(
                            d2.name(), p2Num, timing, "NO_OP", false, false, false,
                            0, baseSoftPenalty, baseSoftPenalty, 0,
                            currentSummary,
                            Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                            "Same subject and teacher as selected slot (produces no net timetable change)."
                    ));
                    continue;
                }

                ProtectionLevel tgtProtection = protSnapshot.getOrDefault(SlotKey.of(targetClass, d2, p2Num), ProtectionLevel.FLEXIBLE);
                if (srcProtection == ProtectionLevel.HARD_LOCK || tgtProtection == ProtectionLevel.HARD_LOCK) {
                    String lockMsg = srcProtection == ProtectionLevel.HARD_LOCK
                            ? "Selected source slot is HARD_LOCKED and cannot be moved unless unlocked."
                            : "Destination slot is HARD_LOCKED and cannot be modified unless unlocked.";
                    evaluations.add(new DestinationEvaluation(
                            d2.name(), p2Num, timing, "INVALID", false, false, false,
                            1, baseSoftPenalty, baseSoftPenalty, 0,
                            currentSummary,
                            List.of(lockMsg),
                            Collections.emptyList(), Collections.emptyList(),
                            lockMsg
                    ));
                    continue;
                }

                Schedule candidate = buildSwappedSchedule(baseline, sa1, d1, p1, sa2, d2, p2);
                ScheduleValidator.ScheduleValidationResult candVal = ScheduleValidator.validate(
                        candidate, recResult, config, Collections.emptyList()
                );

                boolean isValid = candVal.allHardConstraintsPassed();
                int candSoftPenalty = candVal.totalSoftPenalty();
                int softDelta = candSoftPenalty - baseSoftPenalty;

                List<String> errors = new ArrayList<>();
                List<String> relevantExistingWarnings = new ArrayList<>();
                List<String> newWarnings = new ArrayList<>();
                String firstErrorReason = null;

                for (ScheduleValidator.ViolationDetail v : candVal.violations()) {
                    if ("HARD".equalsIgnoreCase(v.severity())) {
                        errors.add(v.getFormattedSummary());
                        if (firstErrorReason == null) {
                            firstErrorReason = String.format("[%s] %s: %s", v.constraintId(), v.constraintName(), v.reason());
                        }
                    } else {
                        String formatted = v.getFormattedSummary();
                        if (!baseWarningKeys.contains(warningKey(v))) {
                            newWarnings.add(formatted);
                        } else if (isWarningRelevantToEdit(v, targetClass, sa1, sa2)) {
                            relevantExistingWarnings.add(formatted);
                        }
                    }
                }

                String classification;
                String summaryReason;
                if (!isValid) {
                    classification = "INVALID";
                    summaryReason = firstErrorReason != null ? firstErrorReason : "Violates hard scheduling constraints.";
                } else if (softDelta > 0) {
                    classification = "VALID_WITH_PENALTY";
                    summaryReason = !newWarnings.isEmpty()
                            ? String.format("Valid swap; introduces %d new scheduling trade-off(s).", newWarnings.size())
                            : "Valid swap; satisfies all hard constraints with a minor preference trade-off.";
                } else if (!newWarnings.isEmpty()) {
                    classification = "VALID_WITH_WARNING";
                    summaryReason = String.format("Valid swap; introduces %d new scheduling warning(s).", newWarnings.size());
                } else {
                    classification = "VALID";
                    summaryReason = softDelta < 0
                            ? "Valid swap; improves scheduling preference balance with no new warnings."
                            : "Valid swap; satisfies all hard constraints with no new warnings.";
                }

                evaluations.add(new DestinationEvaluation(
                        d2.name(),
                        p2Num,
                        timing,
                        classification,
                        isValid,
                        softDelta > 0,
                        !newWarnings.isEmpty(),
                        candVal.totalHardViolations(),
                        baseSoftPenalty,
                        candSoftPenalty,
                        softDelta,
                        currentSummary,
                        errors,
                        relevantExistingWarnings,
                        newWarnings,
                        summaryReason
                ));
            }
        }

        return new DestinationsOutcome(
                targetClass.getCanonicalName(),
                targetClass.getDisplayName(),
                new SlotCoordinate(d1.name(), p1.getIndex(), formatPeriodTiming(config, d1, p1.getIndex(), p1)),
                toAssignmentSummary(targetClass, sa1),
                rev,
                evaluations
        );
    }

    public SuggestionsOutcome suggestReplacements(
            String classId,
            String sourceDay,
            int sourcePeriod,
            String preferredSubject,
            String preferredTeacherCode,
            int limit
    ) {
        TimetableService.GenerationResult snapshot;
        long rev;
        Map<SlotKey, ProtectionLevel> protSnapshot;
        synchronized (scheduleLock) {
            if (generationInProgress) {
                throw new ConcurrentEditException("Timetable generation is currently in progress.");
            }
            snapshot = requireActiveSnapshot(latestResult);
            rev = currentRevision;
            protSnapshot = new LinkedHashMap<>(slotProtections);
        }

        SchoolConfig config = snapshot.config();
        AllocationReconciler.ReconciliationResult recResult = snapshot.reconciliationResult();
        Schedule baseline = snapshot.schedule();
        ScheduleValidator.ScheduleValidationResult baseVal = resolveBaselineValidation(snapshot);

        SchoolClass targetClass = resolveClass(recResult, classId);
        Day d1 = parseDay(sourceDay);
        Period p1 = resolveActivePeriod(config, d1, sourcePeriod);
        ScheduleAssignment sa1 = baseline.getAssignment(targetClass, d1, p1);
        String sourceTiming = formatPeriodTiming(config, d1, p1.getIndex(), p1);
        ProtectionLevel srcProtection = protSnapshot.getOrDefault(SlotKey.of(targetClass, d1, p1.getIndex()), ProtectionLevel.FLEXIBLE);
        if (srcProtection == ProtectionLevel.HARD_LOCK) {
            return new SuggestionsOutcome(
                    targetClass.getCanonicalName(), targetClass.getDisplayName(),
                    new SlotCoordinate(d1.name(), p1.getIndex(), sourceTiming),
                    toAssignmentSummary(targetClass, sa1), rev, 0, 0, 0, 0, 0,
                    Map.of("HARD_LOCK", 1),
                    List.of("Selected slot is HARD_LOCKED. Change protection level to PROTECTED or FLEXIBLE before replacing."),
                    Collections.emptyList()
            );
        }

        Set<String> baseWarningKeys = extractSoftWarningKeys(baseVal);
        Map<String, String> baseWarningMap = extractSoftWarningSummaryMap(baseVal);

        String prefSubjNorm = preferredSubject != null && !preferredSubject.isBlank()
                ? preferredSubject.trim().toUpperCase() : null;
        String prefTeacherNorm = preferredTeacherCode != null && !preferredTeacherCode.isBlank()
                ? preferredTeacherCode.trim().toUpperCase() : null;

        int effectiveLimit = limit > 0 ? Math.min(limit, 50) : 15;
        int evaluatedCount = 0;
        int noOpExcludedCount = 0;
        Map<String, Integer> rejectedByRule = new LinkedHashMap<>();
        List<ReplacementSuggestion> validSuggestions = new ArrayList<>();

        for (Day d2 : config.getDays()) {
            int maxPForDay = config.getDailyPeriods(d2);
            for (int p2Num = 1; p2Num <= maxPForDay; p2Num++) {
                if (d1 == d2 && p1.getIndex() == p2Num) {
                    continue;
                }
                Period p2 = config.getPeriods().get(p2Num);
                if (p2 == null) continue;
                ScheduleAssignment sa2 = baseline.getAssignment(targetClass, d2, p2);
                if (sa1 == null && sa2 == null) {
                    continue;
                }
                if (isSameEffectiveAssignment(sa1, sa2)) {
                    noOpExcludedCount++;
                    continue;
                }
                if (protSnapshot.getOrDefault(SlotKey.of(targetClass, d2, p2Num), ProtectionLevel.FLEXIBLE) == ProtectionLevel.HARD_LOCK) {
                    rejectedByRule.merge("HARD_LOCK", 1, Integer::sum);
                    continue;
                }

                evaluatedCount++;
                Schedule candidate = buildSwappedSchedule(baseline, sa1, d1, p1, sa2, d2, p2);
                if (!hasEffectiveScheduleChange(baseline, candidate)) {
                    noOpExcludedCount++;
                    continue;
                }
                ScheduleValidator.ScheduleValidationResult candVal = ScheduleValidator.validate(
                        candidate, recResult, config, Collections.emptyList()
                );

                if (!candVal.allHardConstraintsPassed()) {
                    for (ScheduleValidator.ViolationDetail v : candVal.getHardViolations()) {
                        rejectedByRule.merge(v.constraintId(), 1, Integer::sum);
                    }
                    continue;
                }

                boolean matchesContext = matchesEditingContext(sa2, prefSubjNorm, prefTeacherNorm);
                String targetTiming = formatPeriodTiming(config, d2, p2Num, p2);
                String op = (sa1 == null || sa2 == null) ? "MOVE" : "SWAP";

                Set<String> candWarningKeys = extractSoftWarningKeys(candVal);
                List<String> relevantExistingWarnings = new ArrayList<>();
                List<String> newWarnings = new ArrayList<>();
                for (ScheduleValidator.ViolationDetail v : candVal.getSoftViolations()) {
                    String formatted = v.getFormattedSummary();
                    if (!baseWarningKeys.contains(warningKey(v))) {
                        newWarnings.add(formatted);
                    } else if (isWarningRelevantToEdit(v, targetClass, sa1, sa2)) {
                        relevantExistingWarnings.add(formatted);
                    }
                }
                List<String> resolvedWarnings = new ArrayList<>();
                for (Map.Entry<String, String> entry : baseWarningMap.entrySet()) {
                    if (!candWarningKeys.contains(entry.getKey())) {
                        resolvedWarnings.add(entry.getValue());
                    }
                }

                int softDelta = candVal.totalSoftPenalty() - baseVal.totalSoftPenalty();
                List<String> reasons = buildSuggestionReasons(
                        sa1, d1, p1, sa2, d2, p2, candidate, config,
                        softDelta, newWarnings.size(), resolvedWarnings.size(), matchesContext
                );

                SwapEvaluation eval = new SwapEvaluation(
                        targetClass, d1, p1, d2, p2, sa1, sa2,
                        baseline, baseVal, candidate, candVal, recResult, config, rev,
                        false, null, op
                );
                EditPreview preview = buildPreview(eval);

                validSuggestions.add(new ReplacementSuggestion(
                        0,
                        op,
                        new SlotCoordinate(d1.name(), p1.getIndex(), sourceTiming),
                        new SlotCoordinate(d2.name(), p2Num, targetTiming),
                        toAssignmentSummary(targetClass, sa2),
                        toAssignmentSummary(targetClass, sa1),
                        matchesContext,
                        true,
                        0,
                        baseVal.totalSoftPenalty(),
                        candVal.totalSoftPenalty(),
                        softDelta,
                        newWarnings,
                        newWarnings,
                        resolvedWarnings,
                        reasons,
                        preview
                ));
            }
        }

        // Evidence-based deterministic ranking:
        // 1) Context filter match, 2) lower soft penalty delta, 3) fewer new warnings,
        // 4) more resolved warnings, 5) lower teacher daily-load disruption,
        // 6) fewer teachers affected, 7) chronological slot order.
        validSuggestions.sort(Comparator
                .comparing((ReplacementSuggestion s) -> !s.matchesContext())
                .thenComparingInt(ReplacementSuggestion::softPenaltyDelta)
                .thenComparingInt(s -> s.newWarnings().size())
                .thenComparingInt(s -> -s.resolvedWarnings().size())
                .thenComparingInt(ScheduleEditorService::computePreviewDisruptionScore)
                .thenComparingInt(s -> s.preview() != null ? s.preview().affectedTeachers().size() : 0)
                .thenComparingInt(s -> Day.valueOf(s.targetLocation().day()).getIndex())
                .thenComparingInt(s -> s.targetLocation().period())
        );

        int rawValidCount = validSuggestions.size();
        // Deduplicate equivalent replacement allocation combinations (retaining the highest-ranked slot per alternative)
        List<ReplacementSuggestion> deduplicated = new ArrayList<>();
        Set<String> seenCombinations = new LinkedHashSet<>();
        int duplicatesRemovedCount = 0;
        for (ReplacementSuggestion s : validSuggestions) {
            String comboKey = buildSuggestionCombinationKey(s);
            if (seenCombinations.add(comboKey)) {
                deduplicated.add(s);
            } else {
                duplicatesRemovedCount++;
            }
        }

        int totalValidCount = deduplicated.size();
        List<ReplacementSuggestion> ranked = new ArrayList<>();
        int cap = Math.min(effectiveLimit, deduplicated.size());
        for (int i = 0; i < cap; i++) {
            ReplacementSuggestion s = deduplicated.get(i);
            ranked.add(new ReplacementSuggestion(
                    i + 1,
                    s.operation(),
                    s.sourceLocation(),
                    s.targetLocation(),
                    s.proposedAssignmentAtSource(),
                    s.movedSourceToTarget(),
                    s.matchesContext(),
                    s.isValid(),
                    s.hardViolations(),
                    s.softPenaltyBefore(),
                    s.softPenaltyAfter(),
                    s.softPenaltyDelta(),
                    s.warnings(),
                    s.newWarnings(),
                    s.resolvedWarnings(),
                    s.reasons(),
                    s.preview()
            ));
        }

        List<String> contextNotes = new ArrayList<>();
        if (noOpExcludedCount > 0 || duplicatesRemovedCount > 0) {
            contextNotes.add(String.format(
                    "Filtered %d identical/no-op slot(s) and collapsed %d duplicate equivalent allocation combination(s).",
                    noOpExcludedCount, duplicatesRemovedCount));
        }
        if (prefSubjNorm != null || prefTeacherNorm != null) {
            long matchCount = deduplicated.stream().filter(ReplacementSuggestion::matchesContext).count();
            if (matchCount == 0) {
                contextNotes.add("No hard-constraint-compliant replacement alternative matched the requested subject/teacher filter; "
                        + "showing distinct valid alternatives from approved allocations for " + targetClass.getDisplayName()
                        + " (self-replacements are excluded and single-slot external substitutions would violate H9 allotment quotas).");
            }
        }
        if (ranked.isEmpty()) {
            contextNotes.add("No valid alternative slot swaps satisfy all active H1–H11 hard constraints for this assignment.");
        }

        return new SuggestionsOutcome(
                targetClass.getCanonicalName(),
                targetClass.getDisplayName(),
                new SlotCoordinate(d1.name(), p1.getIndex(), sourceTiming),
                toAssignmentSummary(targetClass, sa1),
                rev,
                evaluatedCount,
                totalValidCount,
                rawValidCount,
                noOpExcludedCount,
                duplicatesRemovedCount,
                rejectedByRule,
                contextNotes,
                ranked
        );
    }

    public List<Map<String, Object>> enrichValidationViolations(
            ScheduleValidator.ScheduleValidationResult valResult,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config
    ) {
        if (valResult == null || valResult.violations() == null) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> enriched = new ArrayList<>();
        for (ScheduleValidator.ViolationDetail v : valResult.violations()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("constraintId", v.constraintId());
            item.put("constraintName", v.constraintName());
            item.put("severity", v.severity());
            item.put("day", v.day());
            item.put("period", v.period());
            item.put("className", v.className());
            item.put("teacher", v.teacher());
            item.put("subject", v.subject());
            item.put("resource", v.resource());
            item.put("conflictingAssignments", v.conflictingAssignments());
            item.put("reason", v.reason());
            item.put("penaltyScore", v.penaltyScore());

            ScheduleValidator.StructuredViolationInfo s = v.structured();
            List<String> classIds = (s != null && !s.classIds().isEmpty())
                    ? s.classIds()
                    : resolveClassIdsFromViolation(v.className(), recResult);
            List<String> classLabels = (s != null && !s.classLabels().isEmpty())
                    ? s.classLabels()
                    : resolveClassLabelsFromIds(classIds, recResult);
            List<String> teacherCodes = (s != null && !s.teacherCodes().isEmpty())
                    ? s.teacherCodes()
                    : resolveTeacherCodesFromViolation(v.teacher(), recResult);
            List<String> subjectLabels = s != null ? s.subjectLabels() : Collections.emptyList();
            List<String> dayLabels = s != null ? s.days() : Collections.emptyList();
            List<Integer> periodNumbers = s != null ? s.periods() : Collections.emptyList();

            String primaryClassGroup = (classLabels.size() == 1)
                    ? classLabels.get(0)
                    : (classIds.size() == 1 ? classIds.get(0) : "General / Unassigned");
            String primarySubjectGroup = (subjectLabels.size() == 1 && !subjectLabels.get(0).isBlank())
                    ? subjectLabels.get(0)
                    : "General / Unassigned";

            item.put("affectedClassIds", classIds);
            item.put("affectedClassLabels", classLabels);
            item.put("affectedTeacherCodes", teacherCodes);
            item.put("affectedSubjects", subjectLabels);
            item.put("affectedDays", dayLabels);
            item.put("affectedPeriods", periodNumbers);
            item.put("primaryClassGroup", primaryClassGroup);
            item.put("primarySubjectGroup", primarySubjectGroup);
            item.put("affectedSlots", parseDayPeriodTargets(v.day(), v.period(), config));
            enriched.add(item);
        }
        return enriched;
    }

    private List<String> resolveClassLabelsFromIds(List<String> classIds, AllocationReconciler.ReconciliationResult recResult) {
        List<String> labels = new ArrayList<>();
        if (classIds == null || classIds.isEmpty() || recResult == null || recResult.classes() == null) {
            return labels;
        }
        for (String id : classIds) {
            String label = id;
            for (SchoolClass sc : recResult.classes()) {
                if (sc.getCanonicalName().equalsIgnoreCase(id)) {
                    label = sc.getDisplayName();
                    break;
                }
            }
            if (!labels.contains(label)) {
                labels.add(label);
            }
        }
        return labels;
    }

    private SwapEvaluation evaluateSwapOnSnapshot(
            TimetableService.GenerationResult snapshot,
            long revision,
            String classId,
            String sourceDay,
            int sourcePeriod,
            String targetDay,
            int targetPeriod,
            String rawOperation
    ) {
        TimetableService.GenerationResult active = requireActiveSnapshot(snapshot);
        SchoolConfig config = active.config();
        AllocationReconciler.ReconciliationResult recResult = active.reconciliationResult();
        Schedule baseline = active.schedule();
        ScheduleValidator.ScheduleValidationResult baseVal = resolveBaselineValidation(active);

        SchoolClass targetClass = resolveClass(recResult, classId);
        Day d1 = parseDay(sourceDay);
        Period p1 = resolveActivePeriod(config, d1, sourcePeriod);
        Day d2 = parseDay(targetDay);
        Period p2 = resolveActivePeriod(config, d2, targetPeriod);

        if (d1 == d2 && p1.getIndex() == p2.getIndex()) {
            throw new IllegalArgumentException("Source and target time slots must be different.");
        }

        ScheduleAssignment sa1 = baseline.getAssignment(targetClass, d1, p1);
        ScheduleAssignment sa2 = baseline.getAssignment(targetClass, d2, p2);
        if (sa1 == null && sa2 == null) {
            throw new IllegalArgumentException("Both selected time slots are empty.");
        }

        String requestedOp = (rawOperation != null && !rawOperation.isBlank())
                ? rawOperation.trim().toUpperCase(Locale.ROOT)
                : ((sa1 == null || sa2 == null) ? "MOVE" : "SWAP");
        if (!"MOVE".equals(requestedOp) && !"SWAP".equals(requestedOp)) {
            throw new IllegalArgumentException("Unsupported edit operation '" + rawOperation + "'. Expected MOVE or SWAP.");
        }
        if ("MOVE".equals(requestedOp)) {
            if (sa1 == null) {
                throw new IllegalArgumentException("Source slot is empty; nothing to move.");
            }
            if (sa2 != null) {
                throw new IllegalArgumentException("Destination slot is occupied. Select an empty period for MOVE, or switch to SWAP to exchange both periods.");
            }
        }
        String effectiveOp = "MOVE".equals(requestedOp) ? "MOVE" : ((sa1 == null || sa2 == null) ? "MOVE" : "SWAP");

        Schedule candidate = buildSwappedSchedule(baseline, sa1, d1, p1, sa2, d2, p2);
        ScheduleValidator.ScheduleValidationResult candVal = ScheduleValidator.validate(
                candidate, recResult, config, Collections.emptyList()
        );

        ProtectionLevel p1Level;
        ProtectionLevel p2Level;
        synchronized (scheduleLock) {
            p1Level = slotProtections.getOrDefault(SlotKey.of(targetClass, d1, p1.getIndex()), ProtectionLevel.FLEXIBLE);
            p2Level = slotProtections.getOrDefault(SlotKey.of(targetClass, d2, p2.getIndex()), ProtectionLevel.FLEXIBLE);
        }
        boolean lockBlocked = (p1Level == ProtectionLevel.HARD_LOCK || p2Level == ProtectionLevel.HARD_LOCK);
        String lockMsg = null;
        if (p1Level == ProtectionLevel.HARD_LOCK && p2Level == ProtectionLevel.HARD_LOCK) {
            lockMsg = "Both selected slots are HARD_LOCKED and cannot be modified.";
        } else if (p1Level == ProtectionLevel.HARD_LOCK) {
            lockMsg = String.format("Source slot (%s P%d) is HARD_LOCKED and cannot be moved.", d1.getDisplayName(), p1.getIndex());
        } else if (p2Level == ProtectionLevel.HARD_LOCK) {
            lockMsg = String.format("Target slot (%s P%d) is HARD_LOCKED and cannot be moved.", d2.getDisplayName(), p2.getIndex());
        }
        if ((sa1 != null && sa1.isSynchronizedActivity()) || (sa2 != null && sa2.isSynchronizedActivity())) {
            lockBlocked = true;
            lockMsg = "Synchronized standard-wide activity slots cannot be moved for a single division. Edit them under Rules → Synchronized Activities.";
        }

        return new SwapEvaluation(
                targetClass, d1, p1, d2, p2, sa1, sa2,
                baseline, baseVal, candidate, candVal, recResult, config, revision,
                lockBlocked, lockMsg, effectiveOp
        );
    }

    private EditValidationOutcome toValidationOutcome(SwapEvaluation eval) {
        boolean isValid = !eval.hardLockBlocked() && eval.candidateValidation().allHardConstraintsPassed();
        List<String> errors = new ArrayList<>();
        if (eval.hardLockBlocked() && eval.hardLockMessage() != null) {
            errors.add(eval.hardLockMessage());
        }
        for (ScheduleValidator.ViolationDetail v : eval.candidateValidation().violations()) {
            if ("HARD".equalsIgnoreCase(v.severity())) {
                errors.add(v.getFormattedSummary());
            }
        }
        EditPreview preview = buildPreview(eval);
        return new EditValidationOutcome(
                isValid,
                errors.size(),
                errors,
                preview.newWarnings(),
                preview
        );
    }

    private EditPreview buildPreview(SwapEvaluation eval) {
        SchoolClass sc = eval.targetClass();
        SchoolConfig config = eval.config();
        String op = eval.operation();

        String srcTiming = formatPeriodTiming(config, eval.d1(), eval.p1().getIndex(), eval.p1());
        String tgtTiming = formatPeriodTiming(config, eval.d2(), eval.p2().getIndex(), eval.p2());

        AssignmentSummary origSrc = toAssignmentSummary(sc, eval.sa1());
        AssignmentSummary origTgt = toAssignmentSummary(sc, eval.sa2());
        AssignmentSummary propSrc = toAssignmentSummary(sc, eval.sa2());
        AssignmentSummary propTgt = toAssignmentSummary(sc, eval.sa1());

        List<AffectedEntry> affectedEntries = List.of(
                new AffectedEntry(sc.getCanonicalName(), eval.d1().name(), eval.p1().getIndex(), srcTiming, origSrc, propSrc),
                new AffectedEntry(sc.getCanonicalName(), eval.d2().name(), eval.p2().getIndex(), tgtTiming, origTgt, propTgt)
        );

        Map<String, Teacher> involvedTeachers = new LinkedHashMap<>();
        if (eval.sa1() != null) involvedTeachers.put(eval.sa1().teacher().getCode(), eval.sa1().teacher());
        if (eval.sa2() != null) involvedTeachers.put(eval.sa2().teacher().getCode(), eval.sa2().teacher());

        List<TeacherImpact> teacherImpacts = new ArrayList<>();
        for (Teacher t : involvedTeachers.values()) {
            Map<String, Integer> beforeLoads = new LinkedHashMap<>();
            Map<String, Integer> afterLoads = new LinkedHashMap<>();
            Set<Day> daysToReport = new LinkedHashSet<>();
            daysToReport.add(eval.d1());
            daysToReport.add(eval.d2());
            for (Day d : daysToReport) {
                beforeLoads.put(d.name(), eval.baselineSchedule().getAssignmentsForTeacherAndDay(t, d).size());
                afterLoads.put(d.name(), eval.candidateSchedule().getAssignmentsForTeacherAndDay(t, d).size());
            }
            teacherImpacts.add(new TeacherImpact(t.getCode(), t.getFullName(), beforeLoads, afterLoads));
        }

        Map<String, ScheduleValidator.ConstraintCheck> beforeChecks = indexChecks(eval.baselineValidation());
        Map<String, ScheduleValidator.ConstraintCheck> afterChecks = indexChecks(eval.candidateValidation());

        List<SoftObjectiveImpact> softImpacts = new ArrayList<>();
        for (int i = 1; i <= 9; i++) {
            String id = "S" + i;
            ScheduleValidator.ConstraintCheck b = beforeChecks.get(id);
            ScheduleValidator.ConstraintCheck a = afterChecks.get(id);
            boolean supported = id.matches("S[1-9]");
            boolean evaluated = supported
                    && a != null
                    && a.activeInSolver();
            int pb = evaluated && b != null ? b.penaltyScore() : 0;
            int pa = evaluated && a != null ? a.penaltyScore() : 0;
            String st = !supported
                    ? "NOT_EVALUATED"
                    : (evaluated ? "OPTIMIZED" : "DISABLED");
            String note = evaluated && a != null
                    ? a.details()
                    : (supported
                        ? "Inactive (disabled by administrator configuration; excluded from optimization and score deltas)."
                        : "Not evaluated / not scored in CP-SAT or validator (excluded from optimization and quality deltas).");
            String name = a != null ? a.name() : (b != null ? b.name() : id);
            softImpacts.add(new SoftObjectiveImpact(id, name, evaluated, pb, pa, pa - pb, note, st));
        }

        Set<String> baseWarningKeys = extractSoftWarningKeys(eval.baselineValidation());
        Set<String> candWarningKeys = extractSoftWarningKeys(eval.candidateValidation());
        Map<String, String> baseWarningMap = extractSoftWarningSummaryMap(eval.baselineValidation());

        List<String> newWarnings = new ArrayList<>();
        List<String> relevantExistingWarnings = new ArrayList<>();
        int otherExistingWarningsCount = 0;
        for (ScheduleValidator.ViolationDetail v : eval.candidateValidation().getSoftViolations()) {
            if (!baseWarningKeys.contains(warningKey(v))) {
                newWarnings.add(v.getFormattedSummary());
            } else if (isWarningRelevantToEdit(v, sc, eval.sa1(), eval.sa2())) {
                relevantExistingWarnings.add(v.getFormattedSummary());
            } else {
                otherExistingWarningsCount++;
            }
        }
        List<String> resolvedWarnings = new ArrayList<>();
        for (Map.Entry<String, String> entry : baseWarningMap.entrySet()) {
            if (!candWarningKeys.contains(entry.getKey())) {
                resolvedWarnings.add(entry.getValue());
            }
        }

        int spBefore = eval.baselineValidation().totalSoftPenalty();
        int spAfter = eval.candidateValidation().totalSoftPenalty();

        return new EditPreview(
                sc.getCanonicalName(),
                sc.getDisplayName(),
                op,
                eval.baseRevision(),
                new SlotCoordinate(eval.d1().name(), eval.p1().getIndex(), srcTiming),
                new SlotCoordinate(eval.d2().name(), eval.p2().getIndex(), tgtTiming),
                origSrc,
                propSrc,
                origTgt,
                propTgt,
                affectedEntries,
                teacherImpacts,
                spBefore,
                spAfter,
                spAfter - spBefore,
                eval.baselineValidation().totalHardViolations(),
                eval.candidateValidation().totalHardViolations(),
                softImpacts,
                newWarnings,
                resolvedWarnings,
                relevantExistingWarnings,
                otherExistingWarningsCount
        );
    }

    private boolean isWarningRelevantToEdit(
            ScheduleValidator.ViolationDetail v,
            SchoolClass targetClass,
            ScheduleAssignment sa1,
            ScheduleAssignment sa2
    ) {
        if (v == null) return false;
        String clsStr = v.className() != null ? v.className().toUpperCase() : "";
        if (targetClass != null) {
            String disp = targetClass.getDisplayName().toUpperCase();
            String canon = targetClass.getCanonicalName().toUpperCase();
            String stdDiv = targetClass.getStandardDivisionName().toUpperCase();
            if (clsStr.contains(disp) || clsStr.contains(canon) || clsStr.contains(stdDiv) || clsStr.contains("ALL CLASSES")) {
                return true;
            }
        }
        String teacherStr = v.teacher() != null ? v.teacher().toUpperCase() : "";
        if (sa1 != null && sa1.teacher() != null) {
            String code1 = sa1.teacher().getCode().toUpperCase();
            if (!code1.isBlank() && teacherStr.contains(code1)) {
                return true;
            }
        }
        if (sa2 != null && sa2.teacher() != null) {
            String code2 = sa2.teacher().getCode().toUpperCase();
            if (!code2.isBlank() && teacherStr.contains(code2)) {
                return true;
            }
        }
        return false;
    }

    private double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private TimetableService.GenerationResult requireActiveSnapshot(TimetableService.GenerationResult result) {
        if (result == null || !result.isSuccess() || result.schedule() == null || result.reconciliationResult() == null || result.config() == null) {
            throw new IllegalStateException("No active generated timetable available to edit. Please run generation first.");
        }
        return result;
    }

    private ScheduleValidator.ScheduleValidationResult resolveBaselineValidation(TimetableService.GenerationResult snapshot) {
        if (snapshot.validationResult() != null) {
            return snapshot.validationResult();
        }
        return ScheduleValidator.validate(
                snapshot.schedule(), snapshot.reconciliationResult(), snapshot.config(), Collections.emptyList()
        );
    }

    private SchoolClass resolveClass(AllocationReconciler.ReconciliationResult recResult, String classId) {
        if (classId == null || classId.isBlank()) {
            throw new IllegalArgumentException("classId is required.");
        }
        String clean = classId.trim();
        for (SchoolClass sc : recResult.classes()) {
            if (sc.getCanonicalName().equalsIgnoreCase(clean)
                    || sc.getDisplayName().equalsIgnoreCase(clean)
                    || sc.getStandardDivisionName().equalsIgnoreCase(clean)) {
                return sc;
            }
        }
        throw new IllegalArgumentException("Class " + classId + " not found in active schedule.");
    }

    private Day parseDay(String dayStr) {
        if (dayStr == null || dayStr.isBlank()) {
            throw new IllegalArgumentException("day is required.");
        }
        try {
            return Day.valueOf(dayStr.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid day name: " + dayStr);
        }
    }

    private Period resolveActivePeriod(SchoolConfig config, Day day, int periodNum) {
        int maxForDay = config.getDailyPeriods(day);
        if (periodNum < 1 || periodNum > maxForDay) {
            throw new IllegalArgumentException(
                    String.format("Period %d is outside configured instructional periods (1..%d) for %s.",
                            periodNum, maxForDay, day.getDisplayName())
            );
        }
        Period p = config.getPeriods().get(periodNum);
        if (p == null) {
            throw new IllegalArgumentException("Invalid period number: " + periodNum);
        }
        return p;
    }

    private Schedule buildSwappedSchedule(
            Schedule baseline,
            ScheduleAssignment sa1, Day d1, Period p1,
            ScheduleAssignment sa2, Day d2, Period p2
    ) {
        List<ScheduleAssignment> newAssignments = new ArrayList<>(baseline.getAssignments().size());
        for (ScheduleAssignment a : baseline.getAssignments()) {
            if (a.equals(sa1) || a.equals(sa2)) {
                continue;
            }
            newAssignments.add(a);
        }
        if (sa1 != null) {
            newAssignments.add(new ScheduleAssignment(sa1.schoolClass(), new TimeSlot(d2, p2), sa1.teacher(), sa1.subject(), sa1.allocation(), sa1.synchronizedActivityId()));
        }
        if (sa2 != null) {
            newAssignments.add(new ScheduleAssignment(sa2.schoolClass(), new TimeSlot(d1, p1), sa2.teacher(), sa2.subject(), sa2.allocation(), sa2.synchronizedActivityId()));
        }
        return new Schedule(newAssignments);
    }

    private AssignmentSummary toAssignmentSummary(SchoolClass sc, ScheduleAssignment sa) {
        if (sa == null) {
            return new AssignmentSummary(
                    sc.getCanonicalName(), sc.getDisplayName(),
                    "FREE", "OTHER", "", "", null, true
            );
        }
        return new AssignmentSummary(
                sc.getCanonicalName(),
                sc.getDisplayName(),
                sa.subject().getNormalizedName(),
                sa.subject().getCategory() != null ? sa.subject().getCategory().name() : "CORE_ACADEMIC",
                sa.teacher().getCode(),
                sa.teacher().getFullName(),
                sa.allocation() != null ? sa.allocation().getId() : null,
                false
        );
    }

    private String formatPeriodTiming(SchoolConfig config, Day day, int periodNum, Period fallback) {
        Map<Integer, String> timings = config.computePeriodTimings(day);
        if (timings != null && timings.containsKey(periodNum)) {
            return timings.get(periodNum);
        }
        return fallback != null ? fallback.getTiming() : "";
    }

    private static boolean isSameEffectiveAssignment(ScheduleAssignment a, ScheduleAssignment b) {
        if (a == null && b == null) return true;
        if (a == null || b == null) return false;
        if (a.allocation() != null && b.allocation() != null && Objects.equals(a.allocation(), b.allocation())) {
            return true;
        }
        return Objects.equals(a.subject(), b.subject()) && Objects.equals(a.teacher(), b.teacher());
    }

    private static boolean hasEffectiveScheduleChange(Schedule before, Schedule after) {
        if (before == null || after == null) return before != after;
        List<ScheduleAssignment> beforeList = before.getAssignments();
        List<ScheduleAssignment> afterList = after.getAssignments();
        if (beforeList.size() != afterList.size()) return true;
        for (ScheduleAssignment a : beforeList) {
            ScheduleAssignment b = after.getAssignment(a.schoolClass(), a.timeSlot());
            if (!isSameEffectiveAssignment(a, b)) {
                return true;
            }
        }
        return false;
    }

    private static String buildSuggestionCombinationKey(ReplacementSuggestion s) {
        AssignmentSummary proposed = s.proposedAssignmentAtSource();
        if (proposed == null || proposed.isFree()) {
            return "FREE";
        }
        String subj = proposed.subject() != null ? proposed.subject().trim().toUpperCase() : "";
        String teacher = proposed.teacherCode() != null ? proposed.teacherCode().trim().toUpperCase() : "";
        return subj + "|" + teacher;
    }

    private static int computePreviewDisruptionScore(ReplacementSuggestion s) {
        if (s.preview() == null || s.preview().affectedTeachers() == null) return 0;
        int shift = 0;
        for (TeacherImpact ti : s.preview().affectedTeachers()) {
            if (ti.dailyLoadsBefore() == null || ti.dailyLoadsAfter() == null) continue;
            for (String day : ti.dailyLoadsBefore().keySet()) {
                int b = ti.dailyLoadsBefore().getOrDefault(day, 0);
                int a = ti.dailyLoadsAfter().getOrDefault(day, 0);
                shift += Math.abs(a - b);
            }
        }
        return shift;
    }

    private boolean matchesEditingContext(ScheduleAssignment sa2, String prefSubjNorm, String prefTeacherNorm) {
        if (prefSubjNorm == null && prefTeacherNorm == null) {
            return true;
        }
        if (sa2 == null) {
            return false;
        }
        boolean subjOk = prefSubjNorm == null
                || sa2.subject().getNormalizedName().equalsIgnoreCase(prefSubjNorm)
                || sa2.subject().getName().equalsIgnoreCase(prefSubjNorm);
        boolean teachOk = prefTeacherNorm == null
                || sa2.teacher().getCode().equalsIgnoreCase(prefTeacherNorm)
                || sa2.teacher().getFullName().equalsIgnoreCase(prefTeacherNorm);
        return subjOk && teachOk;
    }

    private List<String> buildSuggestionReasons(
            ScheduleAssignment sa1, Day d1, Period p1,
            ScheduleAssignment sa2, Day d2, Period p2,
            Schedule candidate, SchoolConfig config,
            int softDelta,
            int newWarnCount, int resolvedWarnCount, boolean matchesContext
    ) {
        List<String> reasons = new ArrayList<>();
        if (matchesContext && sa2 != null) {
            reasons.add(String.format("Places %s (%s) into %s Period %d from approved class allocations (H9 preserved).",
                    sa2.subject().getNormalizedName(), sa2.teacher().getCode(), d1.getDisplayName(), p1.getIndex()));
        }
        if (sa2 != null) {
            int maxCont = (sa2.teacher().getTotalWorkload() <= 30)
                    ? config.getH2MaxContinuousLectures()
                    : Math.max(config.getH2MaxContinuousLectures(), config.getH2MaxContinuousLectures() + 1);
            reasons.add(String.format("Teacher %s is available at %s Period %d with 0 clashes (H4) and satisfies continuous limit <= %d (H2).",
                    sa2.teacher().getCode(), d1.getDisplayName(), p1.getIndex(), maxCont));
        } else {
            reasons.add(String.format("Target %s Period %d is a free spare slot; %s Period %d becomes spare.",
                    d2.getDisplayName(), p2.getIndex(), d1.getDisplayName(), p1.getIndex()));
        }
        if (sa1 != null) {
            reasons.add(String.format("Teacher %s is available at %s Period %d with 0 clashes (H4).",
                    sa1.teacher().getCode(), d2.getDisplayName(), p2.getIndex()));
        }
        if (softDelta < 0) {
            reasons.add("Improves weekly scheduling preference balance under active rules.");
        } else if (softDelta == 0) {
            reasons.add("Maintains current weekly scheduling preference balance.");
        } else {
            reasons.add("Valid under all mandatory hard constraints with a minor preference trade-off.");
        }
        if (resolvedWarnCount > 0) {
            reasons.add("Resolves " + resolvedWarnCount + " existing soft warning(s).");
        }
        if (newWarnCount > 0) {
            reasons.add("Introduces " + newWarnCount + " new soft warning(s); inspect before confirming.");
        }
        return reasons;
    }

    private Map<String, ScheduleValidator.ConstraintCheck> indexChecks(ScheduleValidator.ScheduleValidationResult val) {
        Map<String, ScheduleValidator.ConstraintCheck> map = new LinkedHashMap<>();
        if (val != null && val.checks() != null) {
            for (ScheduleValidator.ConstraintCheck c : val.checks()) {
                map.put(c.constraintId(), c);
            }
        }
        return map;
    }

    private String warningKey(ScheduleValidator.ViolationDetail v) {
        String id = nullToEmpty(v.constraintId());
        if ("S4".equals(id)) {
            // S4 is teacher daily workload balance (independent of period index/class/subject on that day),
            // keyed with penaltyScore so worsened deviation still surfaces as a new warning.
            return String.join("|", id, nullToEmpty(v.day()), nullToEmpty(v.teacher()), String.valueOf(v.penaltyScore()));
        }
        if ("S1".equals(id) || "S2".equals(id)) {
            // S1 (daily concentration) and S2 (consecutive days) depend on day(s)/allocation, not period shuffle within the day.
            return String.join("|", id, nullToEmpty(v.day()), nullToEmpty(v.className()),
                    nullToEmpty(v.teacher()), nullToEmpty(v.subject()), String.valueOf(v.penaltyScore()));
        }
        return String.join("|",
                id,
                nullToEmpty(v.day()),
                nullToEmpty(v.period()),
                nullToEmpty(v.className()),
                nullToEmpty(v.teacher()),
                nullToEmpty(v.subject())
        );
    }

    private Set<String> extractSoftWarningKeys(ScheduleValidator.ScheduleValidationResult val) {
        Set<String> keys = new LinkedHashSet<>();
        if (val != null) {
            for (ScheduleValidator.ViolationDetail v : val.getSoftViolations()) {
                keys.add(warningKey(v));
            }
        }
        return keys;
    }

    private Map<String, String> extractSoftWarningSummaryMap(ScheduleValidator.ScheduleValidationResult val) {
        Map<String, String> map = new LinkedHashMap<>();
        if (val != null) {
            for (ScheduleValidator.ViolationDetail v : val.getSoftViolations()) {
                map.putIfAbsent(warningKey(v), v.getFormattedSummary());
            }
        }
        return map;
    }

    private String nullToEmpty(String s) {
        return s != null ? s : "";
    }

    private List<String> resolveClassIdsFromViolation(String className, AllocationReconciler.ReconciliationResult recResult) {
        List<String> ids = new ArrayList<>();
        if (className == null || className.isBlank() || recResult == null || recResult.classes() == null) {
            return ids;
        }
        String[] tokens = className.split(",");
        for (String tok : tokens) {
            String trimmed = tok.trim();
            if (trimmed.isEmpty()) continue;
            for (SchoolClass sc : recResult.classes()) {
                if (sc.getDisplayName().equalsIgnoreCase(trimmed)
                        || sc.getCanonicalName().equalsIgnoreCase(trimmed)
                        || sc.getStandardDivisionName().equalsIgnoreCase(trimmed)) {
                    if (!ids.contains(sc.getCanonicalName())) {
                        ids.add(sc.getCanonicalName());
                    }
                    break;
                }
            }
        }
        return ids;
    }

    private List<String> resolveTeacherCodesFromViolation(String teacherStr, AllocationReconciler.ReconciliationResult recResult) {
        List<String> codes = new ArrayList<>();
        if (teacherStr == null || teacherStr.isBlank() || recResult == null || recResult.teachers() == null) {
            return codes;
        }
        String[] tokens = teacherStr.split(",");
        for (String tok : tokens) {
            String trimmed = tok.trim();
            if (trimmed.isEmpty()) continue;
            // Handle "Full Name (CODE)" format as well as bare code
            String parenCode = null;
            int open = trimmed.lastIndexOf('(');
            int close = trimmed.lastIndexOf(')');
            if (open >= 0 && close > open) {
                parenCode = trimmed.substring(open + 1, close).trim();
            }
            for (Teacher t : recResult.teachers()) {
                if (t.getCode().equalsIgnoreCase(trimmed)
                        || (parenCode != null && t.getCode().equalsIgnoreCase(parenCode))
                        || t.getFullName().equalsIgnoreCase(trimmed)) {
                    if (!codes.contains(t.getCode())) {
                        codes.add(t.getCode());
                    }
                    break;
                }
            }
        }
        return codes;
    }

    private List<Map<String, Object>> parseDayPeriodTargets(String dayStr, String periodStr, SchoolConfig config) {
        List<Map<String, Object>> slots = new ArrayList<>();
        if (dayStr == null || dayStr.isBlank() || config == null) {
            return slots;
        }

        List<Day> matchedDays = new ArrayList<>();
        for (String dPart : dayStr.split("[&,]")) {
            String cleanDay = dPart.trim().toUpperCase();
            for (Day d : config.getDays()) {
                if (d.name().equalsIgnoreCase(cleanDay) || d.getDisplayName().equalsIgnoreCase(cleanDay)) {
                    matchedDays.add(d);
                    break;
                }
            }
        }
        if (matchedDays.isEmpty()) {
            return slots;
        }

        if (periodStr == null || periodStr.isBlank() || periodStr.equalsIgnoreCase("N/A") || periodStr.toLowerCase().contains("all")) {
            return slots;
        }

        // Handle "P2 & P4" paired with "Monday & Tuesday"
        if (dayStr.contains("&") && periodStr.contains("&")) {
            String[] pParts = periodStr.split("&");
            for (int i = 0; i < Math.min(matchedDays.size(), pParts.length); i++) {
                List<Integer> nums = extractPeriodIntegers(pParts[i]);
                for (int p : nums) {
                    slots.add(Map.of("day", matchedDays.get(i).getDisplayName(), "dayEnum", matchedDays.get(i).name(), "period", p));
                }
            }
            return slots;
        }

        List<Integer> periodNumbers = extractPeriodIntegers(periodStr);
        for (Day d : matchedDays) {
            int maxForDay = config.getDailyPeriods(d);
            for (int p : periodNumbers) {
                if (p >= 1 && p <= maxForDay) {
                    slots.add(Map.of("day", d.getDisplayName(), "dayEnum", d.name(), "period", p));
                }
            }
        }
        return slots;
    }

    private List<Integer> extractPeriodIntegers(String periodStr) {
        List<Integer> result = new ArrayList<>();
        if (periodStr == null || periodStr.isBlank()) return result;

        // Handle range like "P2-P4"
        java.util.regex.Matcher rangeMatcher = java.util.regex.Pattern.compile("P?(\\d+)\\s*-\\s*P?(\\d+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(periodStr.trim());
        if (rangeMatcher.matches()) {
            int start = Integer.parseInt(rangeMatcher.group(1));
            int end = Integer.parseInt(rangeMatcher.group(2));
            for (int p = Math.min(start, end); p <= Math.max(start, end) && (p - Math.min(start, end)) <= 12; p++) {
                result.add(p);
            }
            return result;
        }

        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)").matcher(periodStr);
        while (m.find()) {
            int val = Integer.parseInt(m.group(1));
            if (!result.contains(val)) {
                result.add(val);
            }
        }
        return result;
    }

    // =========================================================================
    // Assignment Protection, Adaptive Conflict Repair, and Undo / Redo Engine
    // =========================================================================

    public void setPreApplyValidatorOverrideForTesting(
            BiFunction<Schedule, TimetableService.GenerationResult, ScheduleValidator.ScheduleValidationResult> override
    ) {
        this.preApplyValidatorOverride = override;
    }

    public ProtectionsOutcome getProtectionsOutcome(String classIdFilter) {
        synchronized (scheduleLock) {
            String filterNorm = (classIdFilter != null && !classIdFilter.isBlank())
                    ? resolveClass(requireActiveSnapshot(latestResult).reconciliationResult(), classIdFilter).getCanonicalName().toUpperCase()
                    : null;
            return new ProtectionsOutcome(
                    currentRevision,
                    buildProtectionCountsLocked(),
                    buildProtectionsStringMapLocked(filterNorm)
            );
        }
    }

    public ProtectionsOutcome setSlotProtection(String classId, String dayStr, int periodNum, String levelStr) {
        synchronized (scheduleLock) {
            if (generationInProgress) {
                throw new ConcurrentEditException("Cannot modify slot protection while timetable generation is running.");
            }
            TimetableService.GenerationResult active = requireActiveSnapshot(latestResult);
            SchoolClass sc = resolveClass(active.reconciliationResult(), classId);
            Day day = parseDay(dayStr);
            Period p = resolveActivePeriod(active.config(), day, periodNum);
            ProtectionLevel level = ProtectionLevel.parseOrDefault(levelStr, ProtectionLevel.FLEXIBLE);
            SlotKey key = SlotKey.of(sc, day, p.getIndex());
            setProtectionEntryLocked(key, level);
            pruneStaleProposalsLocked();
            return new ProtectionsOutcome(
                    currentRevision,
                    buildProtectionCountsLocked(),
                    buildProtectionsStringMapLocked(null)
            );
        }
    }

    public ProtectionCounts getProtectionCounts() {
        synchronized (scheduleLock) {
            return buildProtectionCountsLocked();
        }
    }

    public HistoryStatus getHistoryStatus() {
        synchronized (scheduleLock) {
            return buildHistoryStatusLocked();
        }
    }

    public RepairPreviewOutcome previewRepair(
            String classId,
            String triggerStr,
            String sourceDayStr,
            Integer sourcePeriod,
            String targetDayStr,
            Integer targetPeriod,
            Integer targetAllocationId,
            Integer timeLimitSeconds
    ) {
        AdaptiveRepairSolver.RepairTrigger trigger = parseRepairTrigger(triggerStr);
        if (!repairInProgress.compareAndSet(false, true)) {
            throw new ConcurrentEditException("An adaptive conflict repair calculation is already running. Cancel or wait before starting another.");
        }

        try {
            TimetableService.GenerationResult snapshot;
            long baseRev;
            Map<SlotKey, ProtectionLevel> protSnapshot;
            synchronized (scheduleLock) {
                if (generationInProgress) {
                    throw new ConcurrentEditException("Timetable generation is currently in progress. Wait before repairing.");
                }
                snapshot = requireActiveSnapshot(latestResult);
                baseRev = currentRevision;
                protSnapshot = new LinkedHashMap<>(slotProtections);
            }

            SchoolConfig cfg = snapshot.config();
            Day srcDay = (sourceDayStr != null && !sourceDayStr.isBlank()) ? parseDay(sourceDayStr) : null;
            Day tgtDay = (targetDayStr != null && !targetDayStr.isBlank()) ? parseDay(targetDayStr) : null;
            int budget = (timeLimitSeconds != null && timeLimitSeconds > 0)
                    ? Math.min(30, timeLimitSeconds)
                    : AdaptiveRepairSolver.DEFAULT_TIME_LIMIT_SECONDS;

            AdaptiveRepairSolver.RepairRequest request = new AdaptiveRepairSolver.RepairRequest(
                    trigger, classId, srcDay, sourcePeriod, tgtDay, targetPeriod, targetAllocationId, budget
            );

            AdaptiveRepairSolver.RepairResult result = AdaptiveRepairSolver.repair(
                    snapshot.schedule(), snapshot.reconciliationResult(), cfg, protSnapshot, request
            );

            String proposalId = null;
            if (result.canApply() && result.repairedSchedule() != null) {
                synchronized (scheduleLock) {
                    if (currentRevision != baseRev) {
                        throw new ConcurrentEditException(
                                "Timetable revision changed while repair was solving (started at rev " + baseRev
                                        + ", now rev " + currentRevision + "). Please run preview again."
                        );
                    }
                    proposalId = "rp-" + UUID.randomUUID().toString().substring(0, 12);
                    pendingRepairProposals.put(proposalId, new PendingRepairProposal(
                            proposalId, baseRev, result, System.currentTimeMillis()
                    ));
                    while (pendingRepairProposals.size() > MAX_PENDING_PROPOSALS) {
                        String oldest = pendingRepairProposals.keySet().iterator().next();
                        pendingRepairProposals.remove(oldest);
                    }
                }
            }

            return new RepairPreviewOutcome(proposalId, baseRev, result);
        } finally {
            repairInProgress.set(false);
        }
    }

    public RepairCancelOutcome cancelRepair() {
        boolean signaled = AdaptiveRepairSolver.cancelActiveRepair();
        boolean running = AdaptiveRepairSolver.isRepairRunning();
        return new RepairCancelOutcome(
                signaled,
                running,
                signaled ? "Cancellation requested for active adaptive repair solve." : "No active repair solve in progress."
        );
    }

    public RepairRejectOutcome rejectRepair(String proposalId) {
        synchronized (scheduleLock) {
            boolean removed = proposalId != null && pendingRepairProposals.remove(proposalId) != null;
            return new RepairRejectOutcome(
                    removed,
                    proposalId,
                    removed ? "Repair proposal dismissed; active timetable untouched." : "Proposal not found or already dismissed.",
                    currentRevision
            );
        }
    }

    public RepairApplyOutcome applyRepair(String proposalId, Long expectedRevision) {
        if (proposalId == null || proposalId.isBlank()) {
            throw new IllegalArgumentException("proposalId is required to apply a repair proposal.");
        }

        PendingRepairProposal proposal;
        TimetableService.GenerationResult currentSnapshot;
        Map<SlotKey, ProtectionLevel> currentProts;
        long applyBaseRev;

        synchronized (scheduleLock) {
            if (generationInProgress) {
                throw new ConcurrentEditException("Cannot apply repair while full timetable generation is running.");
            }
            if (expectedRevision != null && !expectedRevision.equals(currentRevision)) {
                throw new ConcurrentEditException(String.format(
                        "Stale repair proposal: timetable is at revision %d, but request expected revision %d. Please preview repair again.",
                        currentRevision, expectedRevision
                ));
            }
            proposal = pendingRepairProposals.get(proposalId);
            if (proposal == null) {
                throw new ConcurrentEditException(
                        "Repair proposal '" + proposalId + "' is no longer active or already applied/dismissed. Please preview repair again."
                );
            }
            if (proposal.baseRevision() != currentRevision) {
                pendingRepairProposals.remove(proposalId);
                throw new ConcurrentEditException(String.format(
                        "Repair proposal '%s' was computed against revision %d, but active timetable is at revision %d.",
                        proposalId, proposal.baseRevision(), currentRevision
                ));
            }
            currentSnapshot = requireActiveSnapshot(latestResult);
            currentProts = new LinkedHashMap<>(slotProtections);
            applyBaseRev = currentRevision;
        }

        AdaptiveRepairSolver.RepairResult repairRes = proposal.result();
        if (!repairRes.canApply() || repairRes.repairedSchedule() == null) {
            return new RepairApplyOutcome(
                    false,
                    "Repair proposal does not contain a valid applyable schedule.",
                    applyBaseRev,
                    exportedRevision >= applyBaseRev,
                    false,
                    repairRes.strategyUsed().name(),
                    0,
                    List.of("Repair status is " + repairRes.status().name()),
                    false, false, 0, 0, Collections.emptyMap()
            );
        }

        ScheduleValidator.ScheduleValidationResult baseVal = resolveBaselineValidation(currentSnapshot);
        Schedule candidate = repairRes.repairedSchedule();
        ScheduleValidator.ScheduleValidationResult immediateVal = (preApplyValidatorOverride != null)
                ? preApplyValidatorOverride.apply(candidate, currentSnapshot)
                : ScheduleValidator.validate(candidate, currentSnapshot.reconciliationResult(), currentSnapshot.config(), Collections.emptyList());

        List<ScheduleValidator.ViolationDetail> baseHard = baseVal.getHardViolations();
        List<ScheduleValidator.ViolationDetail> candHard = immediateVal.getHardViolations();
        boolean validForApply = baseHard.isEmpty()
                ? immediateVal.allHardConstraintsPassed()
                : (candHard.size() <= baseHard.size());

        long newRevision;
        HistoryStatus histAfter;
        Map<String, String> protsAfterMap;

        synchronized (scheduleLock) {
            if (currentRevision != applyBaseRev || (expectedRevision != null && !expectedRevision.equals(currentRevision))) {
                throw new ConcurrentEditException(
                        "Concurrent timetable modification detected during repair commit. Re-preview repair on latest revision."
                );
            }

            if (!validForApply) {
                List<String> errs = candHard.stream().map(ScheduleValidator.ViolationDetail::getFormattedSummary).toList();
                HistoryStatus hNow = buildHistoryStatusLocked();
                return new RepairApplyOutcome(
                        false,
                        "Immediate pre-apply validation failed; candidate rejected to preserve timetable integrity.",
                        currentRevision,
                        exportedRevision >= currentRevision,
                        false,
                        repairRes.strategyUsed().name(),
                        0,
                        errs,
                        hNow.canUndo(), hNow.canRedo(), hNow.undoDepth(), hNow.redoDepth(),
                        buildProtectionsStringMapLocked(null)
                );
            }

            for (AdaptiveRepairSolver.AssignmentDelta delta : repairRes.movedAssignments()) {
                Day d = Day.valueOf(delta.day());
                SlotKey sk = new SlotKey(delta.classId(), d, delta.period());
                if (slotProtections.getOrDefault(sk, ProtectionLevel.FLEXIBLE) == ProtectionLevel.HARD_LOCK) {
                    throw new ConcurrentEditException(String.format(
                            "Slot %s %s P%d was set to HARD_LOCK after repair preview; re-run preview repair.",
                            delta.classDisplayName(), d.getDisplayName(), delta.period()
                    ));
                }
            }

            String stratDesc = switch (repairRes.strategyUsed()) {
                case LOCAL_REPAIR -> "Local Repair";
                case PROGRESSIVE_EXPANSION_RING_1 -> "Nearby Adjustment (Ring 1)";
                case PROGRESSIVE_EXPANSION_RING_2 -> "Extended Adjustment (Ring 2)";
                case GLOBAL_REOPTIMIZATION -> "Full-Timetable Adjustment";
                default -> "Automatic Adjustment";
            };
            String summaryDesc = String.format("%s: %d slot(s) adjusted across %d class(es)",
                    stratDesc,
                    repairRes.movedAssignments().size(),
                    repairRes.affectedClasses().size());
            pushUndoSnapshotLocked(summaryDesc, "ADAPTIVE_REPAIR");

            Map<SlotKey, ProtectionLevel> remappedProts = remapProtectionsAfterRepair(
                    currentSnapshot.schedule(), candidate, repairRes.movedAssignments(), currentProts
            );
            slotProtections.clear();
            slotProtections.putAll(remappedProts);

            TimetableService.GenerationResult updatedResult = new TimetableService.GenerationResult(
                    true, null, candidate, currentSnapshot.reconciliationResult(),
                    immediateVal, currentSnapshot.config(), currentSnapshot.outputDir(),
                    currentSnapshot.excelFile(), currentSnapshot.studentCsvFile(), currentSnapshot.teacherCsvFile(),
                    currentSnapshot.pdfDir(), currentSnapshot.solveTimeSeconds(),
                    currentSnapshot.profiling(), currentSnapshot.telemetry(), currentSnapshot.inputChecks(),
                    currentSnapshot.diagnosticsReport()
            );
            this.latestResult = updatedResult;
            this.cachedAnalytics = null;
            this.currentRevision++;
            newRevision = this.currentRevision;
            pendingRepairProposals.clear();
            histAfter = buildHistoryStatusLocked();
            protsAfterMap = buildProtectionsStringMapLocked(null);
        }

        triggerAsyncExportSync();

        return new RepairApplyOutcome(
                true,
                "Adaptive conflict repair applied transactionally; background export sync queued.",
                newRevision,
                false,
                true,
                repairRes.strategyUsed().name(),
                repairRes.movedAssignments().size(),
                Collections.emptyList(),
                histAfter.canUndo(),
                histAfter.canRedo(),
                histAfter.undoDepth(),
                histAfter.redoDepth(),
                protsAfterMap
        );
    }

    public HistoryActionOutcome undoLastEdit(Long expectedRevision) {
        return applyHistoryStep(true, expectedRevision);
    }

    public HistoryActionOutcome redoLastEdit(Long expectedRevision) {
        return applyHistoryStep(false, expectedRevision);
    }

    private HistoryActionOutcome applyHistoryStep(boolean isUndo, Long expectedRevision) {
        HistoryStatus histAfter;
        Map<String, String> protsAfter;
        long newRevision;
        String summaryApplied;

        synchronized (scheduleLock) {
            if (generationInProgress) {
                throw new ConcurrentEditException("Cannot " + (isUndo ? "undo" : "redo") + " while generation is running.");
            }
            if (expectedRevision != null && !expectedRevision.equals(currentRevision)) {
                throw new ConcurrentEditException(String.format(
                        "Cannot %s: active revision is %d, expected revision %d.",
                        isUndo ? "undo" : "redo", currentRevision, expectedRevision
                ));
            }
            TimetableService.GenerationResult current = requireActiveSnapshot(latestResult);
            Deque<HistoryEntry> sourceStack = isUndo ? undoStack : redoStack;
            Deque<HistoryEntry> inverseStack = isUndo ? redoStack : undoStack;

            if (sourceStack.isEmpty()) {
                HistoryStatus status = buildHistoryStatusLocked();
                return new HistoryActionOutcome(
                        false, isUndo ? "UNDO" : "REDO",
                        isUndo ? "No changes available to undo." : "No undone changes available to redo.",
                        null, currentRevision,
                        exportedRevision >= currentRevision, false, status,
                        buildProtectionsStringMapLocked(null)
                );
            }

            HistoryEntry entry = sourceStack.pop();
            HistoryEntry inverse = new HistoryEntry(
                    current.schedule(),
                    current.validationResult(),
                    new LinkedHashMap<>(slotProtections),
                    entry.summary(),
                    entry.entryType()
            );
            inverseStack.push(inverse);
            while (inverseStack.size() > MAX_HISTORY_DEPTH) {
                inverseStack.removeLast();
            }

            ScheduleValidator.ScheduleValidationResult restoredVal = entry.validationResult() != null
                    ? entry.validationResult()
                    : ScheduleValidator.validate(entry.schedule(), current.reconciliationResult(), current.config(), Collections.emptyList());

            slotProtections.clear();
            if (entry.protectionsSnapshot() != null) {
                slotProtections.putAll(entry.protectionsSnapshot());
            }

            TimetableService.GenerationResult restoredResult = new TimetableService.GenerationResult(
                    true, null, entry.schedule(), current.reconciliationResult(),
                    restoredVal, current.config(), current.outputDir(),
                    current.excelFile(), current.studentCsvFile(), current.teacherCsvFile(),
                    current.pdfDir(), current.solveTimeSeconds(),
                    current.profiling(), current.telemetry(), current.inputChecks(),
                    current.diagnosticsReport()
            );
            this.latestResult = restoredResult;
            this.cachedAnalytics = null;
            this.currentRevision++;
            newRevision = this.currentRevision;
            summaryApplied = entry.summary();
            pendingRepairProposals.clear();
            histAfter = buildHistoryStatusLocked();
            protsAfter = buildProtectionsStringMapLocked(null);
        }

        triggerAsyncExportSync();

        return new HistoryActionOutcome(
                true,
                isUndo ? "UNDO" : "REDO",
                (isUndo ? "Reverted: " : "Re-applied: ") + summaryApplied,
                summaryApplied,
                newRevision,
                false,
                true,
                histAfter,
                protsAfter
        );
    }

    private void pushUndoSnapshotLocked(String summary, String entryType) {
        if (latestResult == null || latestResult.schedule() == null) return;
        undoStack.push(new HistoryEntry(
                latestResult.schedule(),
                latestResult.validationResult(),
                new LinkedHashMap<>(slotProtections),
                summary,
                entryType
        ));
        while (undoStack.size() > MAX_HISTORY_DEPTH) {
            undoStack.removeLast();
        }
        redoStack.clear();
    }

    private void pruneStaleProposalsLocked() {
        pendingRepairProposals.entrySet().removeIf(e -> e.getValue().baseRevision() != currentRevision);
    }

    private void setProtectionEntryLocked(SlotKey key, ProtectionLevel level) {
        if (level == null || level == ProtectionLevel.FLEXIBLE) {
            slotProtections.remove(key);
        } else {
            slotProtections.put(key, level);
        }
    }

    private ProtectionCounts buildProtectionCountsLocked() {
        int hard = 0;
        int prot = 0;
        for (ProtectionLevel lvl : slotProtections.values()) {
            if (lvl == ProtectionLevel.HARD_LOCK) hard++;
            else if (lvl == ProtectionLevel.PROTECTED) prot++;
        }
        return new ProtectionCounts(hard, prot, hard + prot);
    }

    private Map<String, String> buildProtectionsStringMapLocked(String canonicalClassUpperOrNull) {
        Map<String, String> map = new LinkedHashMap<>();
        for (Map.Entry<SlotKey, ProtectionLevel> entry : slotProtections.entrySet()) {
            SlotKey k = entry.getKey();
            if (canonicalClassUpperOrNull == null || k.classId().equals(canonicalClassUpperOrNull)) {
                map.put(k.toCompactString(), entry.getValue().name());
            }
        }
        return map;
    }

    private HistoryStatus buildHistoryStatusLocked() {
        HistoryEntry topUndo = undoStack.peek();
        HistoryEntry topRedo = redoStack.peek();
        return new HistoryStatus(
                !undoStack.isEmpty(),
                !redoStack.isEmpty(),
                undoStack.size(),
                redoStack.size(),
                topUndo != null ? topUndo.summary() : null,
                topRedo != null ? topRedo.summary() : null
        );
    }

    private Map<SlotKey, ProtectionLevel> remapProtectionsAfterRepair(
            Schedule before,
            Schedule after,
            List<AdaptiveRepairSolver.AssignmentDelta> deltas,
            Map<SlotKey, ProtectionLevel> prior
    ) {
        Map<SlotKey, ProtectionLevel> next = new LinkedHashMap<>(prior);
        if (deltas == null || deltas.isEmpty()) return next;

        List<Map.Entry<String, Integer>> displacedProtectedAllocs = new ArrayList<>();
        for (AdaptiveRepairSolver.AssignmentDelta delta : deltas) {
            SlotKey sk = new SlotKey(delta.classId(), Day.valueOf(delta.day()), delta.period());
            ProtectionLevel prevLvl = prior.getOrDefault(sk, ProtectionLevel.FLEXIBLE);
            if (prevLvl == ProtectionLevel.PROTECTED && delta.previousAssignment() != null && delta.previousAssignment().allocationId() != null) {
                displacedProtectedAllocs.add(Map.entry(delta.classId(), delta.previousAssignment().allocationId()));
                next.remove(sk);
            }
        }

        for (AdaptiveRepairSolver.AssignmentDelta delta : deltas) {
            if (delta.proposedAssignment() == null || delta.proposedAssignment().allocationId() == null) continue;
            Map.Entry<String, Integer> match = Map.entry(delta.classId(), delta.proposedAssignment().allocationId());
            if (displacedProtectedAllocs.remove(match)) {
                SlotKey sk = new SlotKey(delta.classId(), Day.valueOf(delta.day()), delta.period());
                next.put(sk, ProtectionLevel.PROTECTED);
            }
        }
        return next;
    }

    private AdaptiveRepairSolver.RepairTrigger parseRepairTrigger(String raw) {
        if (raw == null || raw.isBlank()) {
            return AdaptiveRepairSolver.RepairTrigger.SWAP;
        }
        String norm = raw.trim().toUpperCase().replace('-', '_').replace(' ', '_');
        return switch (norm) {
            case "SWAP" -> AdaptiveRepairSolver.RepairTrigger.SWAP;
            case "MOVE" -> AdaptiveRepairSolver.RepairTrigger.MOVE;
            case "PLACE", "ASSIGN", "REASSIGN" -> AdaptiveRepairSolver.RepairTrigger.PLACE;
            case "REPAIR_CONFLICTS", "REPAIR_EXISTING", "CONFLICTS" -> AdaptiveRepairSolver.RepairTrigger.REPAIR_CONFLICTS;
            default -> throw new IllegalArgumentException(
                    "Invalid repair trigger '" + raw + "'. Supported: SWAP, MOVE, PLACE, REPAIR_CONFLICTS."
            );
        };
    }
}
