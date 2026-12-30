package com.sies.timetable.solver;

import com.google.ortools.Loader;
import com.google.ortools.sat.*;
import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;
import com.sies.timetable.validator.ScheduleValidator;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Hybrid adaptive conflict-repair solver built on Google OR-Tools CP-SAT.
 *
 * <p>Progressive 3-strategy execution pipeline:
 * <ol>
 *   <li><b>Strategy A — Local Repair ({@code LOCAL_REPAIR}):</b> Unlocks only the target class and
 *       the affected days/periods of directly conflicting classes (minimal variable footprint, fast response).</li>
 *   <li><b>Strategy B — Progressive Neighbourhood Expansion ({@code PROGRESSIVE_EXPANSION_RING_1},
 *       {@code PROGRESSIVE_EXPANSION_RING_2}):</b> Incrementally expands to 1-hop and 2-hop teacher / lab
 *       connected classes while keeping unrelated classes frozen.</li>
 *   <li><b>Strategy C — Global Re-Optimization Fallback ({@code GLOBAL_REOPTIMIZATION}):</b> Unlocks all
 *       non-{@code HARD_LOCK} slots across the timetable using baseline assignments as warm-start hints
 *       and strong preservation preferences.</li>
 * </ol>
 *
 * <p><b>Documented Objective Hierarchy & Penalty Scaling (strict radix over configured soft weights S1–S6 in 1..500):</b>
 * <ul>
 *   <li>Priority 1 — Hard Constraints H1–H10 & {@code HARD_LOCK}: Enforced as strict solver feasibility constraints.</li>
 *   <li>Priority 2/3 — Protection & Minimal Disruption:
 *       {@code W_MOVE_PROTECTED = 25_000_000} per moved {@code PROTECTED} slot (50x flexible weight),
 *       {@code W_MOVE_FLEXIBLE = 500_000} per moved {@code FLEXIBLE} slot (&gt; max scaled S1–S6 swing even at max weight=500 so
 *       soft optimization never causes unnecessary churn).</li>
 *   <li>Priority 4 — Teacher Workload & Roster Stability:
 *       {@code W_TEACHER_DISRUPTED = 250_000} per additional teacher whose schedule changes,
 *       {@code W_TEACHER_DAY_LOAD_DELTA = 200_000} per period shift in a teacher's daily lecture count.</li>
 *   <li>Priority 5 — Class Stability:
 *       {@code W_CLASS_DISRUPTED = 150_000} per additional class disturbed beyond the edited class.</li>
 *   <li>Priority 6/7 — Evaluated Soft Objectives & Tie-Breaking Placement Quality:
 *       Actual {@code S1}–{@code S6} penalties scaled by {@code SOFT_OBJECTIVE_SCALE = 25}
 *       so even minimum weight {@code 1} ({@code 25}) outranks placement tie-breakers ({@code +15} day shift,
 *       {@code +5} period shift; max single-slot {@code 20}), while reported metrics reflect unscaled validator units.</li>
 * </ul>
 */
public class AdaptiveRepairSolver {

    // Documented integer objective weights (overflow-safe in int64: worst case < 1e10 << 9e18)
    public static final int W_MOVE_PROTECTED = 25_000_000;
    public static final int W_MOVE_FLEXIBLE = 500_000;
    public static final int W_TEACHER_DISRUPTED = 250_000;
    public static final int W_TEACHER_DAY_LOAD_DELTA = 200_000;
    public static final int W_CLASS_DISRUPTED = 150_000;
    public static final int SOFT_OBJECTIVE_SCALE = 25;
    public static final int W_PLACEMENT_DAY_SHIFT = 15;
    public static final int W_PLACEMENT_PERIOD_SHIFT = 5;

    public static final int DEFAULT_TIME_LIMIT_SECONDS = 12;

    public enum RepairStrategy {
        NONE,
        LOCAL_REPAIR,
        DIRECT_CONFLICT_CLASSES,
        PROGRESSIVE_EXPANSION_RING_1,
        PROGRESSIVE_EXPANSION_RING_2,
        GLOBAL_REOPTIMIZATION
    }

    public enum RepairStatus {
        OPTIMAL,
        FEASIBLE,
        INFEASIBLE,
        TIMEOUT,
        UNKNOWN,
        MODEL_INVALID,
        CANCELLED,
        INVALID_INPUT
    }

    public enum RepairTrigger {
        SWAP,
        MOVE,
        PLACE,
        REPAIR_CONFLICTS
    }

    public record SlotCoordinateRef(String day, int period, String timing) {}

    public record AssignmentRef(
            String classId,
            String classDisplayName,
            String subject,
            String category,
            String teacherCode,
            String teacherName,
            Integer allocationId,
            boolean isFree
    ) {}

    public record RepairRequest(
            RepairTrigger trigger,
            String classId,
            Day sourceDay,
            Integer sourcePeriod,
            Day targetDay,
            Integer targetPeriod,
            Integer targetAllocationId,
            int timeLimitSeconds
    ) {}

    public record AssignmentDelta(
            String classId,
            String classDisplayName,
            String day,
            int period,
            String timing,
            AssignmentRef previousAssignment,
            AssignmentRef proposedAssignment,
            String protectionLevel,
            String role
    ) {}

    public record ConflictEntry(
            String constraintId,
            String constraintName,
            String severity,
            String day,
            String period,
            String className,
            String teacher,
            String subject,
            String conflictingAssignments,
            String reason
    ) {}

    public record ConflictClassification(
            int preExistingCount,
            int introducedByEditCount,
            int resolvedCount,
            int resolvedPreExistingCount,
            int resolvedIntroducedCount,
            int remainingCount,
            int remainingPreExistingCount,
            int remainingIntroducedCount,
            List<ConflictEntry> preExistingConflicts,
            List<ConflictEntry> introducedByEditConflicts,
            List<ConflictEntry> resolvedConflicts,
            List<ConflictEntry> remainingConflicts
    ) {}

    public record SoftImpactSummary(
            String constraintId,
            String name,
            boolean evaluated,
            int penaltyBefore,
            int penaltyAfter,
            int penaltyDelta,
            String statusAfter,
            String note
    ) {}

    public record TeacherWorkloadChange(
            String teacherCode,
            String teacherName,
            int slotsMovedCount,
            Map<String, Integer> dailyDelta
    ) {}

    public record ObjectiveHierarchyDoc(
            String name,
            int weight,
            String priority,
            String rationale
    ) {}

    public record RepairObjectiveMetrics(
            int changedAssignmentsCount,
            int protectedAssignmentsMovedCount,
            int flexibleAssignmentsMovedCount,
            int affectedTeachersCount,
            int affectedClassesCount,
            int softPenaltyBefore,
            int softPenaltyAfter,
            int softPenaltyDelta,
            int s1Delta,
            int s2Delta,
            int s3Delta,
            int s4Delta,
            int s5Delta,
            int s6Delta,
            List<SoftImpactSummary> softObjectiveImpacts,
            List<TeacherWorkloadChange> teacherWorkloadChanges,
            List<ObjectiveHierarchyDoc> objectiveHierarchy
    ) {}

    public record RepairAttemptLog(
            RepairStrategy strategy,
            RepairStatus status,
            long elapsedMs,
            long variablesCount,
            long constraintsCount,
            int unlockedSlotsCount,
            String detail
    ) {}

    public record RepairResult(
            RepairStatus status,
            RepairStrategy strategyUsed,
            boolean canApply,
            boolean independentValidationPassed,
            Schedule repairedSchedule,
            ScheduleValidator.ScheduleValidationResult repairedValidation,
            String message,
            RepairTrigger trigger,
            String classId,
            SlotCoordinateRef source,
            SlotCoordinateRef target,
            List<AssignmentDelta> movedAssignments,
            List<String> affectedTeachers,
            List<String> affectedClasses,
            List<String> affectedPeriods,
            ConflictClassification conflicts,
            RepairObjectiveMetrics metrics,
            List<RepairAttemptLog> attemptHistory,
            long totalElapsedMs,
            String modelValidationError
    ) {}

    private static volatile CpSolver activeSolverInstance = null;
    private static volatile AtomicBoolean activeCancelFlag = null;

    /**
     * Requests immediate cancellation of the active adaptive repair solve (if any).
     */
    public static boolean cancelActiveRepair() {
        AtomicBoolean flag = activeCancelFlag;
        boolean signaled = false;
        if (flag != null) {
            flag.set(true);
            signaled = true;
        }
        CpSolver solver = activeSolverInstance;
        if (solver != null) {
            solver.stopSearch();
            signaled = true;
        }
        return signaled;
    }

    public static boolean isRepairRunning() {
        return activeSolverInstance != null;
    }

    /**
     * Executes the progressive hybrid repair pipeline without modifying caller state.
     */
    public static RepairResult repair(
            Schedule baseline,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config,
            Map<SlotKey, ProtectionLevel> protections,
            RepairRequest request
    ) {
        long tStart = System.currentTimeMillis();
        Map<SlotKey, ProtectionLevel> protMap = new LinkedHashMap<>();
        if (protections != null) protMap.putAll(protections);
        // Protect all synchronized standard-wide activity slots from single-division displacement during repair
        if (baseline != null) {
            for (ScheduleAssignment sa : baseline.getAssignments()) {
                if (sa.isSynchronizedActivity()) {
                    protMap.put(SlotKey.of(sa.schoolClass(), sa.getDay(), sa.getPeriodIndex()), ProtectionLevel.HARD_LOCK);
                }
            }
        }

        if (baseline == null || recResult == null || config == null || request == null || request.trigger() == null) {
            return invalidInputResult(tStart, request, "Missing required schedule, configuration, or repair request parameters.");
        }

        try {
            Loader.loadNativeLibraries();
        } catch (Throwable t) {
            return invalidInputResult(tStart, request, "Failed to initialize OR-Tools native libraries: " + t.getMessage());
        }

        // Parse & validate coordinates and requested operation
        SchoolClass targetClass = null;
        if (request.trigger() != RepairTrigger.REPAIR_CONFLICTS) {
            targetClass = resolveClass(recResult, request.classId());
            if (targetClass == null) {
                return invalidInputResult(tStart, request, "Target class not found in active schedule: " + request.classId());
            }
        }

        EditPlan editPlan;
        try {
            editPlan = buildEditPlan(baseline, recResult, config, protMap, request, targetClass);
        } catch (IllegalArgumentException ex) {
            return invalidInputResult(tStart, request, ex.getMessage());
        }

        // Compute mandatory pre-edit and proposed-edit validations for conflict classification
        ScheduleValidator.ScheduleValidationResult baselineVal =
                ScheduleValidator.validate(baseline, recResult, config, Collections.emptyList());
        Schedule rawProposed = editPlan.rawProposedSchedule();
        ScheduleValidator.ScheduleValidationResult rawProposedVal = (rawProposed == baseline)
                ? baselineVal
                : ScheduleValidator.validate(rawProposed, recResult, config, Collections.emptyList());

        List<ScheduleValidator.ViolationDetail> preExistingHard = baselineVal.getHardViolations();
        List<ScheduleValidator.ViolationDetail> proposedHard = rawProposedVal.getHardViolations();
        List<ScheduleValidator.ViolationDetail> introducedHard = subtractByMultiset(proposedHard, preExistingHard);

        // Fast path: proposed schedule (or current schedule) already has zero hard violations and preserves valid rules
        if (proposedHard.isEmpty()) {
            long elapsed = System.currentTimeMillis() - tStart;
            ConflictClassification cleanConflicts = buildConflictClassification(preExistingHard, introducedHard, proposedHard);
            return buildFinalResult(
                    RepairStatus.OPTIMAL,
                    RepairStrategy.NONE,
                    true,
                    true,
                    rawProposed,
                    baseline,
                    baselineVal,
                    rawProposedVal,
                    recResult,
                    config,
                    protMap,
                    request,
                    targetClass,
                    cleanConflicts,
                    List.of(new RepairAttemptLog(RepairStrategy.NONE, RepairStatus.OPTIMAL, elapsed, 0, 0, 0,
                            "Proposed change introduces no hard scheduling conflicts.")),
                    elapsed,
                    null,
                    request.trigger() == RepairTrigger.REPAIR_CONFLICTS
                            ? "Active timetable already satisfies all hard constraints with zero conflicts."
                            : "Proposed change introduces zero hard conflicts and passed full validation."
            );
        }

        // Execute progressive hybrid strategy pipeline
        AtomicBoolean cancelFlag = new AtomicBoolean(false);
        activeCancelFlag = cancelFlag;
        List<RepairAttemptLog> attempts = new ArrayList<>();

        int totalBudgetSeconds = request.timeLimitSeconds() > 0
                ? Math.min(30, request.timeLimitSeconds())
                : DEFAULT_TIME_LIMIT_SECONDS;

        try {
            Map<SchoolClass, List<TeachingAllocation>> classAllocMap = buildClassAllocMap(recResult);
            List<RepairStrategy> ladder = List.of(
                    RepairStrategy.LOCAL_REPAIR,
                    RepairStrategy.DIRECT_CONFLICT_CLASSES,
                    RepairStrategy.PROGRESSIVE_EXPANSION_RING_1,
                    RepairStrategy.PROGRESSIVE_EXPANSION_RING_2,
                    RepairStrategy.GLOBAL_REOPTIMIZATION
            );

            Set<SlotKey> previousUnlocked = null;
            boolean previousUseLean = false;
            RepairStatus lastFailureStatus = RepairStatus.INFEASIBLE;
            int previousTimeoutSec = 0;
            String lastFailureDetail = "No repair could satisfy all hard constraints without violating locked assignments.";
            String lastModelError = null;
            int allNonLockedCount = countAllNonLockedSlots(recResult, config, protMap);

            for (RepairStrategy strategy : ladder) {
                if (cancelFlag.get() || Thread.currentThread().isInterrupted()) {
                    return cancelledResult(tStart, request, targetClass, config, preExistingHard, introducedHard,
                            baselineVal, baseline, recResult, protMap, attempts);
                }

                long elapsedSoFarSec = (System.currentTimeMillis() - tStart) / 1000L;
                int remainingBudget = (int) Math.max(1L, totalBudgetSeconds - elapsedSoFarSec);
                int strategyTimeout = strategyBudgetSeconds(strategy, remainingBudget);

                Set<SlotKey> unlocked = buildUnlockedScope(
                        strategy, baseline, recResult, config, protMap, editPlan,
                        introducedHard, preExistingHard
                );
                boolean useLeanObjective = shouldUseLeanObjective(strategy, unlocked.size());

                // Avoid re-running an identical scope that already proved infeasible, or already timed out with >= budget under the same objective
                if (previousUnlocked != null && unlocked.equals(previousUnlocked) && previousUseLean == useLeanObjective) {
                    if (lastFailureStatus == RepairStatus.INFEASIBLE) {
                        attempts.add(new RepairAttemptLog(
                                strategy, RepairStatus.INFEASIBLE, 0L, 0L, 0L, unlocked.size(),
                                "Skipped because neighbourhood is identical to prior infeasible stage (all non-locked slots already explored)."
                        ));
                        continue;
                    }
                    if (lastFailureStatus == RepairStatus.TIMEOUT && strategyTimeout <= previousTimeoutSec) {
                        attempts.add(new RepairAttemptLog(
                                strategy, RepairStatus.TIMEOUT, 0L, 0L, 0L, unlocked.size(),
                                "Skipped duplicate timed-out scope (identical unlocked slots and objective with no additional time budget)."
                        ));
                        continue;
                    }
                }
                previousUnlocked = unlocked;
                previousUseLean = useLeanObjective;
                previousTimeoutSec = strategyTimeout;

                AttemptOutcome attempt = solveSubproblem(
                        strategy, unlocked, useLeanObjective, baseline, recResult, config, classAllocMap,
                        protMap, editPlan, preExistingHard, strategyTimeout, cancelFlag
                );
                attempts.add(attempt.log());

                if (attempt.status() == RepairStatus.CANCELLED) {
                    return cancelledResult(tStart, request, targetClass, config, preExistingHard, introducedHard,
                            baselineVal, baseline, recResult, protMap, attempts);
                }
                if (attempt.status() == RepairStatus.MODEL_INVALID) {
                    lastFailureStatus = RepairStatus.MODEL_INVALID;
                    lastModelError = attempt.modelValidationError();
                    lastFailureDetail = "CP-SAT reported MODEL_INVALID during " + strategy.name()
                            + (lastModelError != null ? ": " + lastModelError : ".");
                    // Do not hide a model error; stop immediately so caller sees MODEL_INVALID explicitly
                    return failureResult(
                            RepairStatus.MODEL_INVALID, strategy, baseline, baselineVal, recResult, config, protMap,
                            request, targetClass, config, preExistingHard, introducedHard, preExistingHard,
                            attempts, System.currentTimeMillis() - tStart, lastFailureDetail, lastModelError
                    );
                }

                if ((attempt.status() == RepairStatus.OPTIMAL || attempt.status() == RepairStatus.FEASIBLE)
                        && attempt.candidateSchedule() != null) {
                    // Mandatory independent validation via ScheduleValidator — never trust solver status alone!
                    ScheduleValidator.ScheduleValidationResult candVal = ScheduleValidator.validate(
                            attempt.candidateSchedule(), recResult, config, Collections.emptyList()
                    );
                    List<ScheduleValidator.ViolationDetail> candHard = candVal.getHardViolations();
                    List<ScheduleValidator.ViolationDetail> newlyIntroducedAfterRepair = subtractByMultiset(candHard, preExistingHard);

                    boolean acceptable;
                    if (editPlan.trigger() == RepairTrigger.REPAIR_CONFLICTS) {
                        acceptable = candVal.allHardConstraintsPassed()
                                || (strategy == RepairStrategy.GLOBAL_REOPTIMIZATION && candHard.size() < preExistingHard.size());
                    } else if (baselineVal.allHardConstraintsPassed()) {
                        acceptable = candVal.allHardConstraintsPassed();
                    } else {
                        acceptable = newlyIntroducedAfterRepair.isEmpty() && candHard.size() <= preExistingHard.size();
                    }

                    if (acceptable) {
                        ConflictClassification conflicts = buildConflictClassification(preExistingHard, introducedHard, candHard);
                        long totalMs = System.currentTimeMillis() - tStart;
                        String summaryMsg = buildSuccessMessage(strategy, attempt.status(), conflicts, attempt.candidateSchedule(), baseline, protMap, recResult);
                        return buildFinalResult(
                                attempt.status(),
                                strategy,
                                true,
                                true,
                                attempt.candidateSchedule(),
                                baseline,
                                baselineVal,
                                candVal,
                                recResult,
                                config,
                                protMap,
                                request,
                                targetClass,
                                conflicts,
                                attempts,
                                totalMs,
                                null,
                                summaryMsg
                        );
                    } else {
                        // Independent validator caught remaining or introduced hard violations despite solver FEASIBLE!
                        attempts.set(attempts.size() - 1, new RepairAttemptLog(
                                strategy, attempt.status(), attempt.log().elapsedMs(),
                                attempt.log().variablesCount(), attempt.log().constraintsCount(), unlocked.size(),
                                "Independent validator rejected solver candidate (" + candHard.size()
                                        + " hard violation(s) remaining; escalating)."
                        ));
                        lastFailureStatus = RepairStatus.INFEASIBLE;
                        lastFailureDetail = "Independent validator detected unfixed hard violations in " + strategy.name() + " candidate.";
                    }
                } else {
                    lastFailureStatus = attempt.status();
                    lastFailureDetail = attempt.log().detail();
                }

                // If global scope already failed with INFEASIBLE or reached budget cap cleanly, finish
                if (unlocked.size() >= allNonLockedCount && lastFailureStatus == RepairStatus.INFEASIBLE) {
                    break;
                }
                if ((System.currentTimeMillis() - tStart) >= totalBudgetSeconds * 1000L) {
                    lastFailureStatus = RepairStatus.TIMEOUT;
                    lastFailureDetail = "Repair budget of " + totalBudgetSeconds + "s exhausted after " + strategy.name() + ".";
                    break;
                }
            }

            // Build honest failure detail clearly distinguishing TIMEOUT vs INFEASIBLE vs UNKNOWN
            if (lastFailureStatus == RepairStatus.TIMEOUT) {
                lastFailureDetail = String.format(
                        "Adaptive repair timed out after %ds before finding a valid conflict-free adjustment (timeout does not prove no solution exists). Active timetable remains untouched.",
                        Math.max(1L, (System.currentTimeMillis() - tStart) / 1000L)
                );
            } else if (lastFailureStatus == RepairStatus.INFEASIBLE && unlockedScopeCoversAll(previousUnlocked, allNonLockedCount)) {
                lastFailureDetail = "No feasible repair exists within all non-locked slots without violating mandatory H1–H13 rules or hard-locked periods. Active timetable remains untouched.";
            }

            // IMPORTANT: Because the repair was NOT applied, active remaining conflicts equal preExistingHard (NOT proposedHard)!
            return failureResult(
                    lastFailureStatus, RepairStrategy.GLOBAL_REOPTIMIZATION, baseline, baselineVal, recResult, config, protMap,
                    request, targetClass, config, preExistingHard, introducedHard, preExistingHard,
                    attempts, System.currentTimeMillis() - tStart, lastFailureDetail, lastModelError
            );
        } finally {
            activeCancelFlag = null;
            activeSolverInstance = null;
        }
    }

    // -----------------------------------------------------------------
    // Edit Planning & Hard Pinning
    // -----------------------------------------------------------------

    private record EditPlan(
            RepairTrigger trigger,
            SchoolClass primaryClass,
            Day sourceDay,
            Period sourcePeriod,
            ScheduleAssignment sourceAssign,
            Day targetDay,
            Period targetPeriod,
            ScheduleAssignment targetAssign,
            TeachingAllocation pinnedAtTargetAlloc,
            TeachingAllocation pinnedAtSourceAlloc,
            boolean forceTargetFree,
            boolean forbidSourceKeepingOriginal,
            Schedule rawProposedSchedule
    ) {}

    private static EditPlan buildEditPlan(
            Schedule baseline,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config,
            Map<SlotKey, ProtectionLevel> protMap,
            RepairRequest req,
            SchoolClass targetClass
    ) {
        if (req.trigger() == RepairTrigger.REPAIR_CONFLICTS) {
            return new EditPlan(
                    RepairTrigger.REPAIR_CONFLICTS, null, null, null, null,
                    null, null, null, null, null, false, false, baseline
            );
        }

        if (req.targetDay() == null || req.targetPeriod() == null) {
            throw new IllegalArgumentException("targetDay and targetPeriod are required for repair.");
        }
        Period pTarget = resolveActivePeriod(config, req.targetDay(), req.targetPeriod());
        SlotKey targetKey = SlotKey.of(targetClass, req.targetDay(), pTarget.getIndex());
        ScheduleAssignment saTarget = baseline.getAssignment(targetClass, req.targetDay(), pTarget);

        if (protMap.getOrDefault(targetKey, ProtectionLevel.FLEXIBLE) == ProtectionLevel.HARD_LOCK) {
            throw new IllegalArgumentException(String.format(
                    "Target slot (%s %s P%d) is HARD_LOCKED and cannot be modified unless unlocked.",
                    targetClass.getDisplayName(), req.targetDay().getDisplayName(), pTarget.getIndex()
            ));
        }

        if (req.trigger() == RepairTrigger.PLACE) {
            if (req.targetAllocationId() == null) {
                throw new IllegalArgumentException("targetAllocationId is required for PLACE repair.");
            }
            TeachingAllocation desiredAlloc = recResult.allocations().stream()
                    .filter(a -> a.getId() == req.targetAllocationId() && a.getSchoolClass().equals(targetClass))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Allocation #" + req.targetAllocationId() + " does not belong to class " + targetClass.getDisplayName()
                    ));
            if (saTarget != null && Objects.equals(saTarget.allocation(), desiredAlloc)) {
                throw new IllegalArgumentException("Target slot already holds the requested subject and teacher allocation (no-op).");
            }
            // Find any existing non-HARD_LOCK slot holding desiredAlloc to form a representative rawProposed swap
            ScheduleAssignment donor = baseline.getAssignmentsForClass(targetClass).stream()
                    .filter(sa -> Objects.equals(sa.allocation(), desiredAlloc))
                    .filter(sa -> protMap.getOrDefault(SlotKey.of(targetClass, sa.getDay(), sa.getPeriodIndex()), ProtectionLevel.FLEXIBLE) != ProtectionLevel.HARD_LOCK)
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "All existing periods of " + desiredAlloc.getSubject().getNormalizedName()
                                    + " in " + targetClass.getDisplayName() + " are HARD_LOCKED and cannot be relocated."
                    ));
            Schedule raw = buildSwappedSchedule(baseline, donor, donor.getDay(), donor.timeSlot().period(), saTarget, req.targetDay(), pTarget);
            return new EditPlan(
                    RepairTrigger.PLACE, targetClass, donor.getDay(), donor.timeSlot().period(), donor,
                    req.targetDay(), pTarget, saTarget, desiredAlloc, null, false, false, raw
            );
        }

        if (req.trigger() == RepairTrigger.MOVE) {
            if (req.sourceDay() == null || req.sourcePeriod() == null) {
                throw new IllegalArgumentException("sourceDay and sourcePeriod are required for MOVE repair.");
            }
            Period pSource = resolveActivePeriod(config, req.sourceDay(), req.sourcePeriod());
            if (req.sourceDay() == req.targetDay() && pSource.getIndex() == pTarget.getIndex()) {
                throw new IllegalArgumentException("Source and target slots are identical.");
            }
            SlotKey sourceKey = SlotKey.of(targetClass, req.sourceDay(), pSource.getIndex());
            if (protMap.getOrDefault(sourceKey, ProtectionLevel.FLEXIBLE) == ProtectionLevel.HARD_LOCK) {
                throw new IllegalArgumentException(String.format(
                        "Source slot (%s %s P%d) is HARD_LOCKED and cannot be moved unless unlocked.",
                        targetClass.getDisplayName(), req.sourceDay().getDisplayName(), pSource.getIndex()
                ));
            }
            ScheduleAssignment saSource = baseline.getAssignment(targetClass, req.sourceDay(), pSource);
            if (saSource == null) {
                throw new IllegalArgumentException("Source slot is empty; nothing to move.");
            }
            if (saTarget != null) {
                throw new IllegalArgumentException("Destination slot is occupied. Select an empty period for MOVE, or switch to SWAP to exchange both periods.");
            }
            Schedule raw = buildSwappedSchedule(baseline, saSource, req.sourceDay(), pSource, null, req.targetDay(), pTarget);
            return new EditPlan(
                    RepairTrigger.MOVE, targetClass, req.sourceDay(), pSource, saSource,
                    req.targetDay(), pTarget, null, saSource.allocation(), null, false, true, raw
            );
        }

        // SWAP trigger
        if (req.sourceDay() == null || req.sourcePeriod() == null) {
            throw new IllegalArgumentException("sourceDay and sourcePeriod are required for SWAP repair.");
        }
        Period pSource = resolveActivePeriod(config, req.sourceDay(), req.sourcePeriod());
        if (req.sourceDay() == req.targetDay() && pSource.getIndex() == pTarget.getIndex()) {
            throw new IllegalArgumentException("Source and target slots are identical.");
        }
        SlotKey sourceKey = SlotKey.of(targetClass, req.sourceDay(), pSource.getIndex());
        if (protMap.getOrDefault(sourceKey, ProtectionLevel.FLEXIBLE) == ProtectionLevel.HARD_LOCK) {
            throw new IllegalArgumentException(String.format(
                    "Source slot (%s %s P%d) is HARD_LOCKED and cannot be moved unless unlocked.",
                    targetClass.getDisplayName(), req.sourceDay().getDisplayName(), pSource.getIndex()
            ));
        }

        ScheduleAssignment saSource = baseline.getAssignment(targetClass, req.sourceDay(), pSource);
        if (isSameEffective(saSource, saTarget)) {
            throw new IllegalArgumentException("Source and target carry the identical subject and teacher (no-op change).");
        }

        Schedule raw = buildSwappedSchedule(baseline, saSource, req.sourceDay(), pSource, saTarget, req.targetDay(), pTarget);

        TeachingAllocation pinTarget = saSource != null ? saSource.allocation() : null;
        TeachingAllocation pinSource = null;
        boolean forceTargetFree = (saSource == null);
        if (saSource == null && saTarget != null) {
            // Moving target into empty source slot
            pinSource = saTarget.allocation();
        }
        boolean forbidSourceSame = (saSource != null);

        return new EditPlan(
                RepairTrigger.SWAP, targetClass, req.sourceDay(), pSource, saSource,
                req.targetDay(), pTarget, saTarget, pinTarget, pinSource, forceTargetFree, forbidSourceSame, raw
        );
    }

    // -----------------------------------------------------------------
    // Neighbourhood Selection (Strategies A -> B1 -> B2 -> C)
    // -----------------------------------------------------------------

    private static Set<SlotKey> buildUnlockedScope(
            RepairStrategy strategy,
            Schedule baseline,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config,
            Map<SlotKey, ProtectionLevel> protMap,
            EditPlan plan,
            List<ScheduleValidator.ViolationDetail> introducedHard,
            List<ScheduleValidator.ViolationDetail> preExistingHard
    ) {
        Set<SlotKey> scope = new LinkedHashSet<>();
        if (strategy == RepairStrategy.GLOBAL_REOPTIMIZATION) {
            for (SchoolClass sc : recResult.classes()) {
                addAllNonLockedForClass(scope, sc, config, protMap);
            }
            return scope;
        }

        // Seed classes & slots from edit plan and introduced hard conflicts
        Set<SchoolClass> directClasses = new LinkedHashSet<>();
        Set<Day> focusDays = new LinkedHashSet<>();
        Set<Integer> focusPeriods = new LinkedHashSet<>();
        Set<Teacher> focusTeachers = new LinkedHashSet<>();

        if (plan.primaryClass() != null) {
            directClasses.add(plan.primaryClass());
        }
        if (plan.sourceDay() != null) focusDays.add(plan.sourceDay());
        if (plan.sourcePeriod() != null) focusPeriods.add(plan.sourcePeriod().getIndex());
        if (plan.targetDay() != null) focusDays.add(plan.targetDay());
        if (plan.targetPeriod() != null) focusPeriods.add(plan.targetPeriod().getIndex());
        if (plan.sourceAssign() != null) focusTeachers.add(plan.sourceAssign().teacher());
        if (plan.targetAssign() != null) focusTeachers.add(plan.targetAssign().teacher());

        List<ScheduleValidator.ViolationDetail> targetViolations = (plan.trigger() == RepairTrigger.REPAIR_CONFLICTS)
                ? preExistingHard
                : introducedHard;

        for (ScheduleValidator.ViolationDetail v : targetViolations) {
            addViolationEntities(v, recResult, config, directClasses, focusDays, focusPeriods, focusTeachers);
        }

        if (directClasses.isEmpty() && !recResult.classes().isEmpty()) {
            directClasses.add(recResult.classes().get(0));
        }

        if (strategy == RepairStrategy.LOCAL_REPAIR) {
            // Strategy A: All non-locked slots of the primary edited class, plus day/period cross-slices of directly conflicting classes
            if (plan.primaryClass() != null) {
                addAllNonLockedForClass(scope, plan.primaryClass(), config, protMap);
            }
            for (SchoolClass dc : directClasses) {
                if (dc.equals(plan.primaryClass())) continue;
                for (Day d : config.getDays()) {
                    int maxP = config.getDailyPeriods(d);
                    for (int p = 1; p <= maxP; p++) {
                        if (focusDays.contains(d) || focusPeriods.contains(p)) {
                            addSlotIfUnlocked(scope, SlotKey.of(dc, d, p), protMap);
                        }
                    }
                }
            }
            return scope;
        }

        if (strategy == RepairStrategy.DIRECT_CONFLICT_CLASSES) {
            // Strategy A+: Full non-locked schedules of the primary class and every directly conflicting class
            for (SchoolClass dc : directClasses) {
                addAllNonLockedForClass(scope, dc, config, protMap);
            }
            return scope;
        }

        // Expand neighbor graph through shared teachers & Computer Lab (H5)
        Set<SchoolClass> ring1Classes = new LinkedHashSet<>(directClasses);
        for (TeachingAllocation a : recResult.allocations()) {
            if (focusTeachers.contains(a.getTeacher())) {
                ring1Classes.add(a.getSchoolClass());
            }
        }
        if (targetViolations.stream().anyMatch(v -> "H5".equals(v.constraintId()) || "H10".equals(v.constraintId()))) {
            for (TeachingAllocation a : recResult.allocations()) {
                if (a.isComputer() || a.isPhysicalEducation()) {
                    ring1Classes.add(a.getSchoolClass());
                }
            }
        }

        if (strategy == RepairStrategy.PROGRESSIVE_EXPANSION_RING_1) {
            for (SchoolClass sc : ring1Classes) {
                addAllNonLockedForClass(scope, sc, config, protMap);
            }
            return scope;
        }

        // Strategy B2: 2-hop teacher component + any pre-existing H9 deficit/over-allocated classes
        Set<Teacher> ring2Teachers = new LinkedHashSet<>(focusTeachers);
        for (TeachingAllocation a : recResult.allocations()) {
            if (ring1Classes.contains(a.getSchoolClass())) {
                ring2Teachers.add(a.getTeacher());
            }
        }
        Set<SchoolClass> ring2Classes = new LinkedHashSet<>(ring1Classes);
        for (TeachingAllocation a : recResult.allocations()) {
            if (ring2Teachers.contains(a.getTeacher())) {
                ring2Classes.add(a.getSchoolClass());
            }
        }
        // Include any pre-existing conflicting classes if needed so frozen conflicts don't block repair
        for (ScheduleValidator.ViolationDetail v : preExistingHard) {
            if ("H3".equals(v.constraintId()) || "H9".equals(v.constraintId())) {
                addViolationEntities(v, recResult, config, ring2Classes, focusDays, focusPeriods, ring2Teachers);
            }
        }
        for (SchoolClass sc : ring2Classes) {
            addAllNonLockedForClass(scope, sc, config, protMap);
        }
        return scope;
    }

    // -----------------------------------------------------------------
    // Subproblem CP-SAT Formulation & Solve
    // -----------------------------------------------------------------

    private record AttemptOutcome(
            RepairStatus status,
            Schedule candidateSchedule,
            RepairAttemptLog log,
            String modelValidationError
    ) {}

    private static boolean shouldUseLeanObjective(RepairStrategy strategy, int unlockedCount) {
        return unlockedCount > 250
                || strategy == RepairStrategy.PROGRESSIVE_EXPANSION_RING_2
                || strategy == RepairStrategy.GLOBAL_REOPTIMIZATION;
    }

    private static boolean unlockedScopeCoversAll(Set<SlotKey> unlocked, int allNonLockedCount) {
        return unlocked != null && unlocked.size() >= allNonLockedCount;
    }

    private static AttemptOutcome solveSubproblem(
            RepairStrategy strategy,
            Set<SlotKey> unlocked,
            boolean useLeanObjective,
            Schedule baseline,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config,
            Map<SchoolClass, List<TeachingAllocation>> classAllocMap,
            Map<SlotKey, ProtectionLevel> protMap,
            EditPlan plan,
            List<ScheduleValidator.ViolationDetail> preExistingHard,
            int timeoutSeconds,
            AtomicBoolean cancelFlag
    ) {
        long tBuild = System.currentTimeMillis();
        CpModel model = new CpModel();

        List<Day> days = config.getDays();
        int numDays = days.size();
        int numClasses = recResult.classes().size();
        Map<SchoolClass, Integer> classIndexMap = new HashMap<>();
        for (int c = 0; c < numClasses; c++) {
            classIndexMap.put(recResult.classes().get(c), c);
        }

        // Identify unlocked classes and per-class remaining allocation requirements in unlocked slots
        Set<Integer> unlockedClasses = new LinkedHashSet<>();
        for (SlotKey sk : unlocked) {
            for (int c = 0; c < numClasses; c++) {
                if (recResult.classes().get(c).getCanonicalName().equalsIgnoreCase(sk.classId())) {
                    unlockedClasses.add(c);
                    break;
                }
            }
        }

        // Variables indexed by (c, d, p, allocIdxInClass) — ONLY created for unlocked (c, d, p) & active allocs!
        @SuppressWarnings("unchecked")
        Map<Integer, BoolVar>[][][] vars = new Map[numClasses][numDays][];
        int[][] frozenCountsByClassAlloc = new int[numClasses][];
        int[][] activeTargetsByClassAlloc = new int[numClasses][];
        Map<String, ScheduleAssignment> baselineSlotMap = new HashMap<>();
        for (ScheduleAssignment sa : baseline.getAssignments()) {
            baselineSlotMap.put(SlotKey.of(sa.schoolClass(), sa.getDay(), sa.getPeriodIndex()).toCompactString(), sa);
        }

        for (int c : unlockedClasses) {
            SchoolClass sc = recResult.classes().get(c);
            List<TeachingAllocation> allocs = classAllocMap.getOrDefault(sc, Collections.emptyList());
            frozenCountsByClassAlloc[c] = new int[allocs.size()];

            vars[c] = new Map[numDays][];
            for (int d = 0; d < numDays; d++) {
                Day day = days.get(d);
                int pCount = config.getDailyPeriods(day);
                vars[c][d] = new Map[pCount];
                for (int p = 0; p < pCount; p++) {
                    SlotKey sk = SlotKey.of(sc, day, p + 1);
                    if (!unlocked.contains(sk)) {
                        ScheduleAssignment sa = baselineSlotMap.get(sk.toCompactString());
                        if (sa != null && sa.allocation() != null) {
                            int aIdx = allocs.indexOf(sa.allocation());
                            if (aIdx >= 0) {
                                frozenCountsByClassAlloc[c][aIdx]++;
                            }
                        }
                    }
                }
            }

            activeTargetsByClassAlloc[c] = new int[allocs.size()];
            for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                int rem = allocs.get(aIdx).getPeriodCount() - frozenCountsByClassAlloc[c][aIdx];
                if (rem < 0) {
                    // Frozen over-allocation in class prevents local feasibility; let wider strategy unlock more
                    return new AttemptOutcome(
                            RepairStatus.INFEASIBLE, null,
                            new RepairAttemptLog(strategy, RepairStatus.INFEASIBLE,
                                    System.currentTimeMillis() - tBuild, 0, 0, unlocked.size(),
                                    "Frozen slots exceed allocated count for " + allocs.get(aIdx).getSubject().getNormalizedName()
                                            + " in " + sc.getDisplayName() + "; expanding neighbourhood."),
                            null
                    );
                }
                activeTargetsByClassAlloc[c][aIdx] = rem;
            }
        }

        // Precompute frozen resource occupancies across all classes NOT in unlocked(c,d,p)
        int numTeachers = recResult.teachers().size();
        Map<Teacher, Integer> teacherIndexMap = new HashMap<>();
        for (int t = 0; t < numTeachers; t++) {
            teacherIndexMap.put(recResult.teachers().get(t), t);
        }
        int[][][] frozenTeacherCount = new int[numTeachers][numDays][];
        int[][] frozenLabCount = new int[numDays][];
        for (int d = 0; d < numDays; d++) {
            int pCount = config.getDailyPeriods(days.get(d));
            frozenLabCount[d] = new int[pCount];
            for (int t = 0; t < numTeachers; t++) {
                frozenTeacherCount[t][d] = new int[pCount];
            }
        }
        Set<String> seenFrozenSyncSessions = new HashSet<>();
        for (ScheduleAssignment sa : baseline.getAssignments()) {
            SlotKey sk = SlotKey.of(sa.schoolClass(), sa.getDay(), sa.getPeriodIndex());
            if (!unlocked.contains(sk)) {
                int dIdx = days.indexOf(sa.getDay());
                int pIdx = sa.getPeriodIndex() - 1;
                if (dIdx >= 0 && pIdx >= 0 && pIdx < frozenLabCount[dIdx].length) {
                    Integer tIdx = teacherIndexMap.get(sa.teacher());
                    if (tIdx != null) {
                        if (sa.isSynchronizedActivity()) {
                            String syncKey = tIdx + "|" + dIdx + "|" + pIdx + "|" + sa.synchronizedActivityId();
                            if (seenFrozenSyncSessions.add(syncKey)) {
                                frozenTeacherCount[tIdx][dIdx][pIdx]++;
                            }
                        } else {
                            frozenTeacherCount[tIdx][dIdx][pIdx]++;
                        }
                    }
                    if (sa.isComputer()) {
                        frozenLabCount[dIdx][pIdx]++;
                    }
                }
            }
        }

        boolean enforceH6 = config.isHardConstraintEnabled("H6");
        int h6Period = config.getH6ProhibitedPeriod();
        boolean enforceH7 = config.isHardConstraintEnabled("H7");
        boolean enforceH5 = config.isHardConstraintEnabled("H5");
        int h5MaxLab = config.getH5MaxConcurrentLabClasses();

        // Create variables ONLY for unlocked slots and active allocations, pruning direct H4/H5/H6/H7 impossibilities
        for (int c : unlockedClasses) {
            SchoolClass sc = recResult.classes().get(c);
            List<TeachingAllocation> allocs = classAllocMap.getOrDefault(sc, Collections.emptyList());

            for (int d = 0; d < numDays; d++) {
                Day day = days.get(d);
                int pCount = config.getDailyPeriods(day);
                boolean hasRecess = config.isRecessEnabled(day);
                int recessAfter = hasRecess ? config.getRecessAfterPeriod(day) : 0;

                for (int p = 0; p < pCount; p++) {
                    SlotKey sk = SlotKey.of(sc, day, p + 1);
                    if (!unlocked.contains(sk)) continue;

                    Map<Integer, BoolVar> slotVars = new LinkedHashMap<>();
                    vars[c][d][p] = slotVars;
                    ScheduleAssignment baseAtSlot = baselineSlotMap.get(sk.toCompactString());

                    for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                        if (activeTargetsByClassAlloc[c][aIdx] <= 0) continue;
                        TeachingAllocation alloc = allocs.get(aIdx);

                        // Domain tightening on static frozen exclusions (never affects pins below unless pin itself impossible)
                        Integer tIdx = teacherIndexMap.get(alloc.getTeacher());
                        if (tIdx != null && frozenTeacherCount[tIdx][d][p] > 0) {
                            continue;
                        }
                        if (enforceH5 && alloc.isComputer() && frozenLabCount[d][p] >= h5MaxLab) {
                            continue;
                        }
                        if (enforceH6 && alloc.isPhysicalEducation() && (p + 1) == h6Period) {
                            continue;
                        }
                        if (enforceH7 && alloc.isPhysicalEducation() && hasRecess && recessAfter > 0 && (p + 1) == recessAfter + 1) {
                            continue;
                        }

                        BoolVar v = model.newBoolVar(String.format("r_c%d_d%d_p%d_a%d", c, d, p, aIdx));
                        slotVars.put(aIdx, v);

                        // Warm-start hint preserving baseline where possible
                        boolean matchBase = baseAtSlot != null && Objects.equals(baseAtSlot.allocation(), alloc);
                        model.addHint(v, matchBase ? 1L : 0L);
                    }
                }
            }
        }

        // Enforce Administrator Requested Pins (SWAP / PLACE)
        if (plan.trigger() != RepairTrigger.REPAIR_CONFLICTS && plan.primaryClass() != null) {
            int pc = classIndexMap.get(plan.primaryClass());
            List<TeachingAllocation> allocs = classAllocMap.getOrDefault(plan.primaryClass(), Collections.emptyList());

            if (plan.pinnedAtTargetAlloc() != null) {
                int td = days.indexOf(plan.targetDay());
                int tp = plan.targetPeriod().getIndex() - 1;
                int aIdx = allocs.indexOf(plan.pinnedAtTargetAlloc());
                BoolVar pinVar = vars[pc][td][tp] != null ? vars[pc][td][tp].get(aIdx) : null;
                if (pinVar == null) {
                    return new AttemptOutcome(
                            RepairStatus.INFEASIBLE, null,
                            new RepairAttemptLog(strategy, RepairStatus.INFEASIBLE,
                                    System.currentTimeMillis() - tBuild, 0, 0, unlocked.size(),
                                    "Requested placement violates hard static rule (teacher frozen clash / H5 lab / H6 / H7)."),
                            null
                    );
                }
                model.addEquality(pinVar, 1);
            } else if (plan.forceTargetFree()) {
                int td = days.indexOf(plan.targetDay());
                int tp = plan.targetPeriod().getIndex() - 1;
                if (vars[pc][td][tp] != null) {
                    for (BoolVar bv : vars[pc][td][tp].values()) {
                        model.addEquality(bv, 0);
                    }
                }
            }

            if (plan.pinnedAtSourceAlloc() != null && plan.sourceDay() != null && plan.sourcePeriod() != null) {
                int sd = days.indexOf(plan.sourceDay());
                int sp = plan.sourcePeriod().getIndex() - 1;
                int aIdx = allocs.indexOf(plan.pinnedAtSourceAlloc());
                BoolVar pinSrcVar = vars[pc][sd][sp] != null ? vars[pc][sd][sp].get(aIdx) : null;
                if (pinSrcVar == null) {
                    return new AttemptOutcome(
                            RepairStatus.INFEASIBLE, null,
                            new RepairAttemptLog(strategy, RepairStatus.INFEASIBLE,
                                    System.currentTimeMillis() - tBuild, 0, 0, unlocked.size(),
                                    "Requested move into source slot violates hard static constraint."),
                            null
                    );
                }
                model.addEquality(pinSrcVar, 1);
            }

            if (plan.forbidSourceKeepingOriginal() && plan.sourceAssign() != null && plan.sourceDay() != null && plan.sourcePeriod() != null) {
                int sd = days.indexOf(plan.sourceDay());
                int sp = plan.sourcePeriod().getIndex() - 1;
                int aIdx = allocs.indexOf(plan.sourceAssign().allocation());
                if (vars[pc][sd][sp] != null && vars[pc][sd][sp].containsKey(aIdx)) {
                    model.addEquality(vars[pc][sd][sp].get(aIdx), 0);
                }
            }
        }

        // -------------------------------------------------------------
        // Apply Exact Local + Boundary Hard Constraints (H1..H10)
        // -------------------------------------------------------------

        // H3 & H9
        int totalAvailablePerClass = config.getTotalWeeklyPeriods();
        for (int c : unlockedClasses) {
            SchoolClass sc = recResult.classes().get(c);
            List<TeachingAllocation> allocs = classAllocMap.getOrDefault(sc, Collections.emptyList());
            int totalReqForClass = allocs.stream().mapToInt(TeachingAllocation::getPeriodCount).sum();

            for (int d = 0; d < numDays; d++) {
                int pCount = config.getDailyPeriods(days.get(d));
                for (int p = 0; p < pCount; p++) {
                    Map<Integer, BoolVar> slotVars = vars[c][d][p];
                    if (slotVars == null) continue;
                    LinearExprBuilder slotSum = LinearExpr.newBuilder();
                    slotVars.values().forEach(slotSum::add);
                    if (totalReqForClass >= totalAvailablePerClass) {
                        model.addEquality(slotSum.build(), 1);
                    } else {
                        model.addLessOrEqual(slotSum.build(), 1);
                    }
                }
            }

            for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                int targetRem = activeTargetsByClassAlloc[c][aIdx];
                if (targetRem == 0) continue;
                LinearExprBuilder allocSum = LinearExpr.newBuilder();
                for (int d = 0; d < numDays; d++) {
                    int pCount = config.getDailyPeriods(days.get(d));
                    for (int p = 0; p < pCount; p++) {
                        Map<Integer, BoolVar> slotVars = vars[c][d][p];
                        if (slotVars != null && slotVars.containsKey(aIdx)) {
                            allocSum.add(slotVars.get(aIdx));
                        }
                    }
                }
                model.addEquality(allocSum.build(), targetRem);
            }
        }

        // H4 (Teacher Clash among unlocked slots) + H2 linkage
        Map<String, IntVar> freeTeachVarMap = new HashMap<>(); // "t_d_p" -> BoolVar if unlocked slots can hold teacher t
        Set<Integer> affectedTeachersInScope = new LinkedHashSet<>();

        for (int tIdx = 0; tIdx < numTeachers; tIdx++) {
            Teacher teacher = recResult.teachers().get(tIdx);
            for (int d = 0; d < numDays; d++) {
                int pCount = config.getDailyPeriods(days.get(d));
                for (int p = 0; p < pCount; p++) {
                    List<BoolVar> tVarsAtSlot = new ArrayList<>();
                    for (int c : unlockedClasses) {
                        Map<Integer, BoolVar> slotVars = vars[c][d][p];
                        if (slotVars == null) continue;
                        List<TeachingAllocation> allocs = classAllocMap.getOrDefault(recResult.classes().get(c), Collections.emptyList());
                        for (Map.Entry<Integer, BoolVar> entry : slotVars.entrySet()) {
                            if (allocs.get(entry.getKey()).getTeacher().equals(teacher)) {
                                tVarsAtSlot.add(entry.getValue());
                            }
                        }
                    }
                    if (!tVarsAtSlot.isEmpty()) {
                        affectedTeachersInScope.add(tIdx);
                        IntVar isTeach = model.newBoolVar(String.format("rt_t%d_d%d_p%d", tIdx, d, p));
                        LinearExprBuilder tSum = LinearExpr.newBuilder();
                        tVarsAtSlot.forEach(tSum::add);
                        model.addEquality(isTeach, tSum.build());
                        freeTeachVarMap.put(tIdx + "_" + d + "_" + p, isTeach);
                    }
                }
            }
        }

        // H2 (Max continuous lectures per teacher respecting frozen teaching sessions)
        if (config.isHardConstraintEnabled("H2")) {
            int baseMax = config.getH2MaxContinuousLectures();
            for (int tIdx : affectedTeachersInScope) {
                Teacher teacher = recResult.teachers().get(tIdx);
                int maxCont = (teacher.getTotalWorkload() <= 30) ? baseMax : Math.max(baseMax, baseMax + 1);

                for (int d = 0; d < numDays; d++) {
                    Day day = days.get(d);
                    int pCount = config.getDailyPeriods(day);
                    boolean hasRecess = config.isRecessEnabled(day);
                    int recessP = hasRecess ? config.getRecessAfterPeriod(day) : 0;

                    if (hasRecess && recessP > 0 && recessP < pCount) {
                        applyConsecutiveWithFrozen(model, tIdx, d, 0, recessP, maxCont, frozenTeacherCount, freeTeachVarMap);
                        applyConsecutiveWithFrozen(model, tIdx, d, recessP, pCount, maxCont, frozenTeacherCount, freeTeachVarMap);
                    } else {
                        applyConsecutiveWithFrozen(model, tIdx, d, 0, pCount, maxCont, frozenTeacherCount, freeTeachVarMap);
                    }
                }
            }
        }

        // H1 (Class Teacher First Period Allocation)
        if (config.isHardConstraintEnabled("H1")) {
            for (int c : unlockedClasses) {
                SchoolClass sc = recResult.classes().get(c);
                ClassTeacherMapping ctm = recResult.classTeacherMappings().get(sc);
                if (ctm == null || ctm.getClassTeacher() == null) continue;
                Teacher ct = ctm.getClassTeacher();
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(sc, Collections.emptyList());

                List<Integer> ctAllocIndices = new ArrayList<>();
                int totalCtPeriods = 0;
                for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                    if (allocs.get(aIdx).getTeacher().equals(ct)) {
                        ctAllocIndices.add(aIdx);
                        totalCtPeriods += allocs.get(aIdx).getPeriodCount();
                    }
                }
                if (ctAllocIndices.isEmpty()) continue;

                int activeDaysWithP1 = 0;
                int frozenCtP1 = 0;
                LinearExprBuilder unlockedCtP1 = LinearExpr.newBuilder();
                boolean hasAnyUnlockedP1 = false;

                for (int d = 0; d < numDays; d++) {
                    Day day = days.get(d);
                    if (config.getDailyPeriods(day) > 0) {
                        activeDaysWithP1++;
                        SlotKey p1Key = SlotKey.of(sc, day, 1);
                        if (!unlocked.contains(p1Key)) {
                            ScheduleAssignment saP1 = baselineSlotMap.get(p1Key.toCompactString());
                            if (saP1 != null && saP1.teacher().equals(ct)) {
                                frozenCtP1++;
                            }
                        } else {
                            hasAnyUnlockedP1 = true;
                            Map<Integer, BoolVar> p1Vars = vars[c][d][0];
                            if (p1Vars != null) {
                                for (int aIdx : ctAllocIndices) {
                                    if (p1Vars.containsKey(aIdx)) {
                                        unlockedCtP1.add(p1Vars.get(aIdx));
                                    }
                                }
                            }
                        }
                    }
                }
                int targetP1 = Math.min(activeDaysWithP1, totalCtPeriods);
                int remainingCtP1 = targetP1 - frozenCtP1;
                if (hasAnyUnlockedP1) {
                    if (remainingCtP1 < 0) {
                        return new AttemptOutcome(
                                RepairStatus.INFEASIBLE, null,
                                new RepairAttemptLog(strategy, RepairStatus.INFEASIBLE,
                                        System.currentTimeMillis() - tBuild, 0, 0, unlocked.size(),
                                        "Frozen Period-1 assignments conflict with H1 target; expanding."),
                                null
                        );
                    }
                    model.addEquality(unlockedCtP1.build(), remainingCtP1);
                }
            }
        }

        // H5 (Computer Lab Exclusivity across unlocked classes)
        if (enforceH5) {
            for (int d = 0; d < numDays; d++) {
                int pCount = config.getDailyPeriods(days.get(d));
                for (int p = 0; p < pCount; p++) {
                    List<BoolVar> compVars = new ArrayList<>();
                    for (int c : unlockedClasses) {
                        Map<Integer, BoolVar> slotVars = vars[c][d][p];
                        if (slotVars == null) continue;
                        List<TeachingAllocation> allocs = classAllocMap.getOrDefault(recResult.classes().get(c), Collections.emptyList());
                        for (Map.Entry<Integer, BoolVar> entry : slotVars.entrySet()) {
                            if (allocs.get(entry.getKey()).isComputer()) {
                                compVars.add(entry.getValue());
                            }
                        }
                    }
                    if (!compVars.isEmpty()) {
                        int remLab = Math.max(0, h5MaxLab - frozenLabCount[d][p]);
                        LinearExprBuilder labSum = LinearExpr.newBuilder();
                        compVars.forEach(labSum::add);
                        model.addLessOrEqual(labSum.build(), remLab);
                    }
                }
            }
        }

        // H8 (Max Activity Periods per class per day)
        if (config.isHardConstraintEnabled("H8")) {
            int maxAct = config.getH8MaxActivityPeriodsPerDay();
            for (int c : unlockedClasses) {
                SchoolClass sc = recResult.classes().get(c);
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(sc, Collections.emptyList());
                for (int d = 0; d < numDays; d++) {
                    Day day = days.get(d);
                    int pCount = config.getDailyPeriods(day);
                    int frozenAct = 0;
                    List<BoolVar> unlockedActVars = new ArrayList<>();

                    for (int p = 0; p < pCount; p++) {
                        SlotKey sk = SlotKey.of(sc, day, p + 1);
                        if (!unlocked.contains(sk)) {
                            ScheduleAssignment sa = baselineSlotMap.get(sk.toCompactString());
                            if (sa != null && sa.isActivity()) frozenAct++;
                        } else if (vars[c][d][p] != null) {
                            for (Map.Entry<Integer, BoolVar> entry : vars[c][d][p].entrySet()) {
                                if (allocs.get(entry.getKey()).isActivity()) {
                                    unlockedActVars.add(entry.getValue());
                                }
                            }
                        }
                    }
                    if (!unlockedActVars.isEmpty()) {
                        int remAct = Math.max(0, maxAct - frozenAct);
                        LinearExprBuilder actSum = LinearExpr.newBuilder();
                        unlockedActVars.forEach(actSum::add);
                        model.addLessOrEqual(actSum.build(), remAct);
                    }
                }
            }
        }

        // H10 (PE & Computer Same-Day Partition Around Recess)
        if (config.isHardConstraintEnabled("H10")) {
            for (int c : unlockedClasses) {
                SchoolClass sc = recResult.classes().get(c);
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(sc, Collections.emptyList());
                boolean hasPe = allocs.stream().anyMatch(TeachingAllocation::isPhysicalEducation);
                boolean hasComp = allocs.stream().anyMatch(TeachingAllocation::isComputer);
                if (!hasPe || !hasComp) continue;

                for (int d = 0; d < numDays; d++) {
                    Day day = days.get(d);
                    int pCount = config.getDailyPeriods(day);
                    boolean hasRecess = config.isRecessEnabled(day);
                    int recessP = hasRecess ? config.getRecessAfterPeriod(day) : 0;

                    if (hasRecess && recessP > 0 && recessP < pCount) {
                        addH10BucketConstraint(model, sc, day, 0, recessP, unlocked, baselineSlotMap, vars[c][d], allocs);
                        addH10BucketConstraint(model, sc, day, recessP, pCount, unlocked, baselineSlotMap, vars[c][d], allocs);
                    } else {
                        addH10BucketConstraint(model, sc, day, 0, pCount, unlocked, baselineSlotMap, vars[c][d], allocs);
                    }
                }
            }
        }

        // H11 (Repeated Daily Regular Subject Lectures Separated by Recess; practical/lab exempt)
        if (config.isHardConstraintEnabled("H11")) {
            for (int c : unlockedClasses) {
                SchoolClass sc = recResult.classes().get(c);
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(sc, Collections.emptyList());
                Map<String, List<Integer>> regularMap = HardConstraintBuilder.groupRegularSubjectAllocs(allocs, config);

                for (Map.Entry<String, List<Integer>> entry : regularMap.entrySet()) {
                    String subjKey = entry.getKey();
                    Set<Integer> idxSet = new HashSet<>(entry.getValue());
                    for (int d = 0; d < numDays; d++) {
                        Day day = days.get(d);
                        int pCount = config.getDailyPeriods(day);
                        boolean hasRecess = config.isRecessEnabled(day);
                        int recessP = hasRecess ? config.getRecessAfterPeriod(day) : 0;
                        if (hasRecess && recessP > 0 && recessP < pCount) {
                            addRegularSubjectBucketLimit(model, sc, day, 0, recessP, subjKey, idxSet, unlocked, baselineSlotMap, vars[c][d], config);
                            addRegularSubjectBucketLimit(model, sc, day, recessP, pCount, subjKey, idxSet, unlocked, baselineSlotMap, vars[c][d], config);
                        } else {
                            addRegularSubjectBucketLimit(model, sc, day, 0, pCount, subjKey, idxSet, unlocked, baselineSlotMap, vars[c][d], config);
                        }
                    }
                }
            }
        }

        // S7 (HARD mode): Block Consecutive Regular Lectures of the Same Subject
        if (config.isSameSubjectConsecutiveHard()) {
            for (int c : unlockedClasses) {
                SchoolClass sc = recResult.classes().get(c);
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(sc, Collections.emptyList());
                Map<String, List<Integer>> regularMap = HardConstraintBuilder.groupRegularSubjectAllocs(allocs, config);

                for (Map.Entry<String, List<Integer>> entry : regularMap.entrySet()) {
                    String subjKey = entry.getKey();
                    Set<Integer> idxSet = new HashSet<>(entry.getValue());
                    for (int d = 0; d < numDays; d++) {
                        Day day = days.get(d);
                        int pCount = config.getDailyPeriods(day);
                        boolean hasRecess = config.isRecessEnabled(day);
                        int recessP = hasRecess ? config.getRecessAfterPeriod(day) : 0;
                        for (int p = 0; p < pCount - 1; p++) {
                            if (hasRecess && recessP > 0 && (p + 1) == recessP) continue;
                            int frozen = 0;
                            List<BoolVar> free = new ArrayList<>();
                            for (int off = 0; off <= 1; off++) {
                                int pp = p + off;
                                SlotKey sk = SlotKey.of(sc, day, pp + 1);
                                if (!unlocked.contains(sk)) {
                                    ScheduleAssignment sa = baselineSlotMap.get(sk.toCompactString());
                                    if (sa != null && !sa.isSynchronizedActivity()
                                            && !config.isPracticalOrLab(sa.subject())
                                            && sa.subject().getNormalizedName().toUpperCase().trim().equals(subjKey)) {
                                        frozen++;
                                    }
                                } else if (vars[c][d][pp] != null) {
                                    for (Map.Entry<Integer, BoolVar> ve : vars[c][d][pp].entrySet()) {
                                        if (idxSet.contains(ve.getKey())) free.add(ve.getValue());
                                    }
                                }
                            }
                            if (!free.isEmpty()) {
                                int allowed = Math.max(0, 1 - frozen);
                                LinearExprBuilder sum = LinearExpr.newBuilder();
                                free.forEach(sum::add);
                                model.addLessOrEqual(sum.build(), allowed);
                            }
                        }
                    }
                }
            }
        }

        // H12 (Exact Daily Theory Subject Distribution: 1-5/wk -> max 1/day, 6+/wk -> max 2/day)
        if (config.isHardConstraintEnabled("H12")) {
            for (int c : unlockedClasses) {
                SchoolClass sc = recResult.classes().get(c);
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(sc, Collections.emptyList());
                Map<String, List<Integer>> theoryMap = HardConstraintBuilder.groupRegularTheorySubjectAllocs(allocs, config);

                for (Map.Entry<String, List<Integer>> entry : theoryMap.entrySet()) {
                    String subjKey = entry.getKey();
                    Set<Integer> idxSet = new HashSet<>(entry.getValue());
                    int weeklyK = 0;
                    for (int aIdx : idxSet) weeklyK += allocs.get(aIdx).getPeriodCount();
                    if (weeklyK <= 0) continue;
                    int maxPerDay = (weeklyK <= 5) ? 1 : 2;
                    for (int d = 0; d < numDays; d++) {
                        Day day = days.get(d);
                        int pCount = config.getDailyPeriods(day);
                        int frozen = 0;
                        List<BoolVar> free = new ArrayList<>();
                        for (int p = 0; p < pCount; p++) {
                            SlotKey sk = SlotKey.of(sc, day, p + 1);
                            if (!unlocked.contains(sk)) {
                                ScheduleAssignment sa = baselineSlotMap.get(sk.toCompactString());
                                if (sa != null && !sa.isSynchronizedActivity()
                                        && config.isRegularTheorySubject(sa.subject())
                                        && sa.subject().getNormalizedName().toUpperCase().trim().equals(subjKey)) {
                                    frozen++;
                                }
                            } else if (vars[c][d][p] != null) {
                                for (Map.Entry<Integer, BoolVar> ve : vars[c][d][p].entrySet()) {
                                    if (idxSet.contains(ve.getKey())) free.add(ve.getValue());
                                }
                            }
                        }
                        if (!free.isEmpty()) {
                            int remAllowed = Math.max(0, maxPerDay - frozen);
                            LinearExprBuilder sum = LinearExpr.newBuilder();
                            free.forEach(sum::add);
                            model.addLessOrEqual(sum.build(), remAllowed);
                        }
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // Build Documented Hierarchical Repair Objective
        // -------------------------------------------------------------
        LinearExpr objective = buildRepairObjective(
                model, useLeanObjective, unlockedClasses, unlocked, baseline, recResult, config, classAllocMap,
                protMap, baselineSlotMap, vars, frozenCountsByClassAlloc, activeTargetsByClassAlloc,
                frozenTeacherCount, freeTeachVarMap, affectedTeachersInScope,
                days, plan
        );
        model.minimize(objective);

        long varsCount = model.model().getVariablesCount();
        long constraintsCount = model.model().getConstraintsCount();

        CpSolver solver = new CpSolver();
        solver.getParameters().setMaxTimeInSeconds(Math.max(1, timeoutSeconds));
        solver.getParameters().setNumSearchWorkers(Math.max(1, config.getNumSearchWorkers()));
        solver.getParameters().setRandomSeed(config.getRandomSeed());

        activeSolverInstance = solver;
        if (cancelFlag.get() || Thread.currentThread().isInterrupted()) {
            solver.stopSearch();
        }
        long tSolveStart = System.currentTimeMillis();
        CpSolverStatus satStatus;
        try {
            satStatus = solver.solve(model);
        } finally {
            activeSolverInstance = null;
        }
        long totalAttemptMs = System.currentTimeMillis() - tBuild;
        double solveWall = Math.max((System.currentTimeMillis() - tSolveStart) / 1000.0, solver.wallTime());

        if (cancelFlag.get() || Thread.currentThread().isInterrupted()) {
            return new AttemptOutcome(
                    RepairStatus.CANCELLED, null,
                    new RepairAttemptLog(strategy, RepairStatus.CANCELLED, totalAttemptMs,
                            varsCount, constraintsCount, unlocked.size(), "Repair cancelled by administrator."),
                    null
            );
        }

        if (satStatus == CpSolverStatus.MODEL_INVALID) {
            String modelErr = safeModelValidate(model);
            return new AttemptOutcome(
                    RepairStatus.MODEL_INVALID, null,
                    new RepairAttemptLog(strategy, RepairStatus.MODEL_INVALID, totalAttemptMs,
                            varsCount, constraintsCount, unlocked.size(),
                            "OR-Tools reported MODEL_INVALID" + (modelErr != null ? ": " + modelErr : ".")),
                    modelErr
            );
        }

        if (satStatus != CpSolverStatus.OPTIMAL && satStatus != CpSolverStatus.FEASIBLE) {
            RepairStatus mapped = mapFailureStatus(satStatus, solveWall, timeoutSeconds, cancelFlag.get());
            String msg = switch (mapped) {
                case TIMEOUT -> strategy.name() + " timed out after " + timeoutSeconds + "s before finding a feasible repair.";
                case INFEASIBLE -> strategy.name() + " proved infeasible inside unlocked scope (" + unlocked.size() + " slots).";
                default -> strategy.name() + " ended with solver status " + satStatus + ".";
            };
            return new AttemptOutcome(
                    mapped, null,
                    new RepairAttemptLog(strategy, mapped, totalAttemptMs, varsCount, constraintsCount, unlocked.size(), msg),
                    null
            );
        }

        // Reconstruct complete candidate Schedule combining frozen baseline + solved unlocked vars
        List<ScheduleAssignment> candidateList = new ArrayList<>(baseline.getAssignments().size());
        for (int c = 0; c < numClasses; c++) {
            SchoolClass sc = recResult.classes().get(c);
            List<TeachingAllocation> allocs = classAllocMap.getOrDefault(sc, Collections.emptyList());
            for (int d = 0; d < numDays; d++) {
                Day day = days.get(d);
                int pCount = config.getDailyPeriods(day);
                for (int p = 0; p < pCount; p++) {
                    SlotKey sk = SlotKey.of(sc, day, p + 1);
                    if (!unlocked.contains(sk) || !unlockedClasses.contains(c)) {
                        ScheduleAssignment sa = baselineSlotMap.get(sk.toCompactString());
                        if (sa != null) {
                            candidateList.add(sa);
                        }
                    } else if (vars[c][d][p] != null) {
                        for (Map.Entry<Integer, BoolVar> entry : vars[c][d][p].entrySet()) {
                            if (solver.value(entry.getValue()) == 1L) {
                                TeachingAllocation alloc = allocs.get(entry.getKey());
                                Period period = config.getPeriods().get(p + 1);
                                candidateList.add(new ScheduleAssignment(
                                        sc, new TimeSlot(day, period), alloc.getTeacher(), alloc.getSubject(), alloc
                                ));
                            }
                        }
                    }
                }
            }
        }

        Schedule candidate = new Schedule(candidateList);
        RepairStatus mappedSuccess = (satStatus == CpSolverStatus.OPTIMAL) ? RepairStatus.OPTIMAL : RepairStatus.FEASIBLE;
        return new AttemptOutcome(
                mappedSuccess, candidate,
                new RepairAttemptLog(strategy, mappedSuccess, totalAttemptMs, varsCount, constraintsCount, unlocked.size(),
                        strategy.name() + " succeeded with status " + mappedSuccess.name() + " in " + totalAttemptMs + " ms."),
                null
        );
    }

    private static LinearExpr buildRepairObjective(
            CpModel model,
            boolean useLeanObjective,
            Set<Integer> unlockedClasses,
            Set<SlotKey> unlocked,
            Schedule baseline,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config,
            Map<SchoolClass, List<TeachingAllocation>> classAllocMap,
            Map<SlotKey, ProtectionLevel> protMap,
            Map<String, ScheduleAssignment> baselineSlotMap,
            Map<Integer, BoolVar>[][][] vars,
            int[][] frozenCountsByClassAlloc,
            int[][] activeTargetsByClassAlloc,
            int[][][] frozenTeacherCount,
            Map<String, IntVar> freeTeachVarMap,
            Set<Integer> affectedTeachersInScope,
            List<Day> days,
            EditPlan plan
    ) {
        LinearExprBuilder obj = LinearExpr.newBuilder();
        int numDays = days.size();

        // Precompute each class's baseline subject placement sets for tie-breaking placement quality
        Map<String, Set<Day>> baselineDaysByClassAlloc = new HashMap<>();
        Map<String, Set<Integer>> baselinePeriodsByClassAlloc = new HashMap<>();
        for (ScheduleAssignment sa : baseline.getAssignments()) {
            if (sa.allocation() == null) continue;
            String k = sa.schoolClass().getCanonicalName() + "|" + sa.allocation().getId();
            baselineDaysByClassAlloc.computeIfAbsent(k, x -> new HashSet<>()).add(sa.getDay());
            baselinePeriodsByClassAlloc.computeIfAbsent(k, x -> new HashSet<>()).add(sa.getPeriodIndex());
        }

        // Priority 2, 3, 5, 6 tie-breakers per unlocked class
        Map<Integer, List<IntVar>> changedByTeacher = new HashMap<>();

        for (int c : unlockedClasses) {
            SchoolClass sc = recResult.classes().get(c);
            List<TeachingAllocation> allocs = classAllocMap.getOrDefault(sc, Collections.emptyList());
            List<IntVar> classChangedVars = new ArrayList<>();

            for (int d = 0; d < numDays; d++) {
                Day day = days.get(d);
                int pCount = config.getDailyPeriods(day);
                for (int p = 0; p < pCount; p++) {
                    SlotKey sk = SlotKey.of(sc, day, p + 1);
                    if (!unlocked.contains(sk) || vars[c][d][p] == null) continue;

                    ScheduleAssignment baseAtSlot = baselineSlotMap.get(sk.toCompactString());
                    ProtectionLevel level = protMap.getOrDefault(sk, ProtectionLevel.FLEXIBLE);
                    int moveWeight = (level == ProtectionLevel.PROTECTED) ? W_MOVE_PROTECTED : W_MOVE_FLEXIBLE;

                    BoolVar slotChanged = model.newBoolVar(String.format("chg_c%d_d%d_p%d", c, d, p));
                    if (baseAtSlot != null && baseAtSlot.allocation() != null) {
                        int baseAllocIdx = allocs.indexOf(baseAtSlot.allocation());
                        BoolVar sameVar = (baseAllocIdx >= 0) ? vars[c][d][p].get(baseAllocIdx) : null;
                        if (sameVar != null) {
                            // changed = 1 - sameVar
                            model.addEquality(LinearExpr.newBuilder().add(slotChanged).add(sameVar).build(), 1);
                        } else {
                            model.addEquality(slotChanged, 1);
                        }
                    } else {
                        // Baseline was empty: changed iff any var == 1
                        LinearExprBuilder anyFill = LinearExpr.newBuilder();
                        vars[c][d][p].values().forEach(anyFill::add);
                        model.addEquality(slotChanged, anyFill.build());
                    }

                    // Exclude the admin's requested destination slot itself from move penalty so it acts as fixed datum
                    boolean isPrimaryTarget = plan.primaryClass() != null
                            && sc.equals(plan.primaryClass())
                            && day == plan.targetDay()
                            && plan.targetPeriod() != null
                            && (p + 1) == plan.targetPeriod().getIndex();
                    if (!isPrimaryTarget) {
                        obj.addTerm(slotChanged, moveWeight);
                        if (plan.primaryClass() == null || !sc.equals(plan.primaryClass())) {
                            classChangedVars.add(slotChanged);
                        }
                    }

                    // Link changed slots to baseline/new teachers for teacher-disruption objective
                    if (baseAtSlot != null) {
                        int btIdx = recResult.teachers().indexOf(baseAtSlot.teacher());
                        if (btIdx >= 0) {
                            changedByTeacher.computeIfAbsent(btIdx, k -> new ArrayList<>()).add(slotChanged);
                        }
                    }
                    for (Map.Entry<Integer, BoolVar> entry : vars[c][d][p].entrySet()) {
                        TeachingAllocation alloc = allocs.get(entry.getKey());
                        if (baseAtSlot == null || !Objects.equals(baseAtSlot.allocation(), alloc)) {
                            int ntIdx = recResult.teachers().indexOf(alloc.getTeacher());
                            if (ntIdx >= 0) {
                                changedByTeacher.computeIfAbsent(ntIdx, k -> new ArrayList<>()).add(entry.getValue());
                            }
                            // Tie-breaking subject placement preservation (Priority 6 < wS4)
                            String k = sc.getCanonicalName() + "|" + alloc.getId();
                            if (!baselineDaysByClassAlloc.getOrDefault(k, Collections.emptySet()).contains(day)) {
                                obj.addTerm(entry.getValue(), W_PLACEMENT_DAY_SHIFT);
                            }
                            if (!baselinePeriodsByClassAlloc.getOrDefault(k, Collections.emptySet()).contains(p + 1)) {
                                obj.addTerm(entry.getValue(), W_PLACEMENT_PERIOD_SHIFT);
                            }
                        }
                    }
                }
            }

            if (!classChangedVars.isEmpty()) {
                BoolVar classDisrupted = model.newBoolVar("clsDis_" + c);
                for (IntVar cv : classChangedVars) {
                    model.addLessOrEqual(cv, classDisrupted);
                }
                obj.addTerm(classDisrupted, W_CLASS_DISRUPTED);
            }
        }

        // Priority 4a: Distinct disrupted teachers
        for (Map.Entry<Integer, List<IntVar>> entry : changedByTeacher.entrySet()) {
            BoolVar tDisrupted = model.newBoolVar("tDis_" + entry.getKey());
            for (IntVar tv : entry.getValue()) {
                model.addLessOrEqual(tv, tDisrupted);
            }
            obj.addTerm(tDisrupted, W_TEACHER_DISRUPTED);
        }

        // Priority 4b & Priority 6 (S4 & S5): Teacher Daily Workload Stability + S4 + S5 Idle Gaps
        // In wide scopes (useLeanObjective), skip heavy auxiliary S1–S9 objective variables to avoid model explosion
        // and keep solve times bounded while still preserving minimal disruption and validating all rules independently.
        if (useLeanObjective) {
            return obj.build();
        }
        int wS4 = config.getWeight("S4", 40);
        boolean evalS4 = config.isSoftConstraintEnabled("S4") && wS4 > 0;
        int wS5 = config.getWeight("S5", 30);
        boolean evalS5 = config.isSoftConstraintEnabled("S5") && wS5 > 0;

        for (int tIdx : affectedTeachersInScope) {
            Teacher teacher = recResult.teachers().get(tIdx);
            int weeklyLoad = teacher.getTotalWorkload();
            int avgDaily = Math.round((float) weeklyLoad / Math.max(1, numDays));

            for (int d = 0; d < numDays; d++) {
                Day day = days.get(d);
                int pCount = config.getDailyPeriods(day);
                int frozenOnDay = 0;
                int baselineTotalOnDay = countDistinctTeacherSessionsOnDay(baseline, teacher, day);
                List<IntVar> freeTVarsOnDay = new ArrayList<>();

                for (int p = 0; p < pCount; p++) {
                    frozenOnDay += frozenTeacherCount[tIdx][d][p];
                    IntVar ft = freeTeachVarMap.get(tIdx + "_" + d + "_" + p);
                    if (ft != null) {
                        freeTVarsOnDay.add(ft);
                    }
                }
                if (freeTVarsOnDay.isEmpty()) continue;

                IntVar tDayLoad = model.newIntVar(0, pCount, String.format("rtDay_t%d_d%d", tIdx, d));
                LinearExprBuilder tDayExpr = LinearExpr.newBuilder().add(frozenOnDay);
                freeTVarsOnDay.forEach(tDayExpr::add);
                model.addEquality(tDayLoad, tDayExpr.build());

                // Daily load shift from baseline (Priority 4)
                IntVar loadDelta = model.newIntVar(0, pCount, String.format("rtShift_t%d_d%d", tIdx, d));
                model.addAbsEquality(loadDelta, LinearExpr.newBuilder().add(tDayLoad).add(-baselineTotalOnDay).build());
                obj.addTerm(loadDelta, W_TEACHER_DAY_LOAD_DELTA);

                // S4 deviation from average daily load (Priority 6)
                if (evalS4 && weeklyLoad > numDays) {
                    IntVar s4Dev = model.newIntVar(0, pCount, String.format("rs4_t%d_d%d", tIdx, d));
                    model.addAbsEquality(s4Dev, LinearExpr.newBuilder().add(tDayLoad).add(-avgDaily).build());
                    obj.addTerm(s4Dev, (long) wS4 * SOFT_OBJECTIVE_SCALE);
                }

                // S5 teacher internal idle gaps on day d (Priority 6)
                if (evalS5 && weeklyLoad >= 2 && pCount >= 3) {
                    LinearArgument[] uArg = new LinearArgument[pCount];
                    boolean[] canBe = new boolean[pCount];
                    boolean[] mustBe = new boolean[pCount];
                    for (int p = 0; p < pCount; p++) {
                        if (frozenTeacherCount[tIdx][d][p] > 0) {
                            uArg[p] = LinearExpr.constant(1);
                            canBe[p] = true;
                            mustBe[p] = true;
                        } else {
                            IntVar ft = freeTeachVarMap.get(tIdx + "_" + d + "_" + p);
                            if (ft != null) {
                                uArg[p] = ft;
                                canBe[p] = true;
                            } else {
                                uArg[p] = LinearExpr.constant(0);
                            }
                        }
                    }

                    LinearArgument[] hasBefore = new LinearArgument[pCount];
                    boolean[] preCan = new boolean[pCount];
                    boolean[] preMust = new boolean[pCount];
                    preCan[0] = canBe[0];
                    preMust[0] = mustBe[0];
                    hasBefore[0] = uArg[0];
                    for (int p = 1; p <= pCount - 3; p++) {
                        preCan[p] = preCan[p - 1] || canBe[p];
                        preMust[p] = preMust[p - 1] || mustBe[p];
                        if (preMust[p]) {
                            hasBefore[p] = LinearExpr.constant(1);
                        } else if (!preCan[p]) {
                            hasBefore[p] = LinearExpr.constant(0);
                        } else if (!preCan[p - 1]) {
                            hasBefore[p] = uArg[p];
                        } else if (!canBe[p]) {
                            hasBefore[p] = hasBefore[p - 1];
                        } else {
                            IntVar hb = model.newBoolVar(String.format("rs5hb_t%d_d%d_p%d", tIdx, d, p));
                            model.addGreaterOrEqual(hb, hasBefore[p - 1]);
                            model.addGreaterOrEqual(hb, uArg[p]);
                            model.addLessOrEqual(hb, LinearExpr.newBuilder().add(hasBefore[p - 1]).add(uArg[p]).build());
                            hasBefore[p] = hb;
                        }
                    }

                    LinearArgument[] hasAfter = new LinearArgument[pCount];
                    boolean[] sufCan = new boolean[pCount];
                    boolean[] sufMust = new boolean[pCount];
                    sufCan[pCount - 1] = canBe[pCount - 1];
                    sufMust[pCount - 1] = mustBe[pCount - 1];
                    hasAfter[pCount - 1] = uArg[pCount - 1];
                    for (int p = pCount - 2; p >= 2; p--) {
                        sufCan[p] = sufCan[p + 1] || canBe[p];
                        sufMust[p] = sufMust[p + 1] || mustBe[p];
                        if (sufMust[p]) {
                            hasAfter[p] = LinearExpr.constant(1);
                        } else if (!sufCan[p]) {
                            hasAfter[p] = LinearExpr.constant(0);
                        } else if (!sufCan[p + 1]) {
                            hasAfter[p] = uArg[p];
                        } else if (!canBe[p]) {
                            hasAfter[p] = hasAfter[p + 1];
                        } else {
                            IntVar ha = model.newBoolVar(String.format("rs5ha_t%d_d%d_p%d", tIdx, d, p));
                            model.addGreaterOrEqual(ha, hasAfter[p + 1]);
                            model.addGreaterOrEqual(ha, uArg[p]);
                            model.addLessOrEqual(ha, LinearExpr.newBuilder().add(hasAfter[p + 1]).add(uArg[p]).build());
                            hasAfter[p] = ha;
                        }
                    }

                    for (int p = 1; p <= pCount - 2; p++) {
                        if (!preCan[p - 1] || !sufCan[p + 1] || mustBe[p]) {
                            continue; // gap always 0
                        }
                        if (preMust[p - 1] && sufMust[p + 1] && !canBe[p]) {
                            continue; // constant gap == 1 (unmovable without changing boundary)
                        }
                        BoolVar gap = model.newBoolVar(String.format("rs5_t%d_d%d_p%d", tIdx, d, p));
                        model.addLessOrEqual(gap, hasBefore[p - 1]);
                        model.addLessOrEqual(gap, hasAfter[p + 1]);
                        model.addLessOrEqual(LinearExpr.newBuilder().add(gap).add(uArg[p]).build(), 1);
                        model.addGreaterOrEqual(
                                gap,
                                LinearExpr.newBuilder()
                                        .add(hasBefore[p - 1])
                                        .add(hasAfter[p + 1])
                                        .addTerm(uArg[p], -1)
                                        .add(-1)
                                        .build()
                        );
                        obj.addTerm(gap, (long) wS5 * SOFT_OBJECTIVE_SCALE);
                    }
                }
            }
        }

        // Priority 6 (S1, S2, S3, S6): Class-level Evaluated Soft Objectives
        int wS1 = config.getWeight("S1", 100);
        boolean evalS1 = config.isSoftConstraintEnabled("S1") && wS1 > 0;
        int wS2 = config.getWeight("S2", 80);
        boolean evalS2 = config.isSoftConstraintEnabled("S2") && wS2 > 0;
        int wS3 = config.getWeight("S3", 50);
        boolean evalS3 = config.isSoftConstraintEnabled("S3") && wS3 > 0;
        int wS6 = config.getWeight("S6", 20);
        boolean evalS6 = config.isSoftConstraintEnabled("S6") && wS6 > 0;

        for (int c : unlockedClasses) {
            SchoolClass sc = recResult.classes().get(c);
            List<TeachingAllocation> allocs = classAllocMap.getOrDefault(sc, Collections.emptyList());

            for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                TeachingAllocation a = allocs.get(aIdx);
                int k = a.getPeriodCount();

                // Check whether allocation has any unlocked variables in this class
                if (evalS1) {
                    int targetMax = (k <= numDays) ? 1 : 2;
                    if (k > targetMax) {
                        for (int d = 0; d < numDays; d++) {
                            int pCount = config.getDailyPeriods(days.get(d));
                            int frozenDayAlloc = 0;
                            List<BoolVar> freeDayAlloc = new ArrayList<>();
                            for (int p = 0; p < pCount; p++) {
                                SlotKey sk = SlotKey.of(sc, days.get(d), p + 1);
                                if (!unlocked.contains(sk)) {
                                    ScheduleAssignment sa = baselineSlotMap.get(sk.toCompactString());
                                    if (sa != null && Objects.equals(sa.allocation(), a)) {
                                        frozenDayAlloc++;
                                    }
                                } else if (vars[c][d][p] != null && vars[c][d][p].containsKey(aIdx)) {
                                    freeDayAlloc.add(vars[c][d][p].get(aIdx));
                                }
                            }
                            if (!freeDayAlloc.isEmpty()) {
                                IntVar dLoad = model.newIntVar(0, pCount, String.format("rs1L_c%d_a%d_d%d", c, aIdx, d));
                                LinearExprBuilder dSum = LinearExpr.newBuilder().add(frozenDayAlloc);
                                freeDayAlloc.forEach(dSum::add);
                                model.addEquality(dLoad, dSum.build());

                                IntVar excess = model.newIntVar(0, pCount, String.format("rs1E_c%d_a%d_d%d", c, aIdx, d));
                                model.addMaxEquality(excess, new LinearArgument[]{
                                        LinearExpr.constant(0),
                                        LinearExpr.newBuilder().add(dLoad).add(-targetMax).build()
                                });
                                obj.addTerm(excess, (long) wS1 * SOFT_OBJECTIVE_SCALE);
                            }
                        }
                    }
                }

                if (evalS2 && k == 2 && activeTargetsByClassAlloc[c][aIdx] > 0) {
                    IntVar[] hasDay = new IntVar[numDays];
                    for (int d = 0; d < numDays; d++) {
                        int pCount = config.getDailyPeriods(days.get(d));
                        int frozenDayAlloc = 0;
                        List<BoolVar> freeDayAlloc = new ArrayList<>();
                        for (int p = 0; p < pCount; p++) {
                            SlotKey sk = SlotKey.of(sc, days.get(d), p + 1);
                            if (!unlocked.contains(sk)) {
                                ScheduleAssignment sa = baselineSlotMap.get(sk.toCompactString());
                                if (sa != null && Objects.equals(sa.allocation(), a)) {
                                    frozenDayAlloc++;
                                }
                            } else if (vars[c][d][p] != null && vars[c][d][p].containsKey(aIdx)) {
                                freeDayAlloc.add(vars[c][d][p].get(aIdx));
                            }
                        }
                        if (freeDayAlloc.isEmpty()) {
                            hasDay[d] = model.newConstant(frozenDayAlloc > 0 ? 1 : 0);
                        } else {
                            hasDay[d] = model.newBoolVar(String.format("rhd_c%d_a%d_d%d", c, aIdx, d));
                            LinearExprBuilder dExpr = LinearExpr.newBuilder().add(frozenDayAlloc);
                            freeDayAlloc.forEach(dExpr::add);
                            LinearExpr totalOnDay = dExpr.build();
                            if (frozenDayAlloc > 0) {
                                model.addEquality(hasDay[d], 1);
                            } else {
                                model.addGreaterOrEqual(totalOnDay, hasDay[d]);
                                model.addLessOrEqual(totalOnDay, LinearExpr.term(hasDay[d], Math.max(1, pCount)));
                            }
                        }
                    }
                    for (int d = 0; d < numDays - 1; d++) {
                        IntVar adj = model.newBoolVar(String.format("radj_c%d_a%d_d%d", c, aIdx, d));
                        model.addLessOrEqual(adj, hasDay[d]);
                        model.addLessOrEqual(adj, hasDay[d + 1]);
                        model.addGreaterOrEqual(
                                LinearExpr.newBuilder().add(adj).add(1).build(),
                                LinearExpr.newBuilder().add(hasDay[d]).add(hasDay[d + 1]).build()
                        );
                        obj.addTerm(adj, (long) wS2 * SOFT_OBJECTIVE_SCALE);
                    }
                }

                // S3: Spacing Between Repeated Subject Lectures (K >= 3)
                if (evalS3 && numDays >= 2 && activeTargetsByClassAlloc[c][aIdx] > 0) {
                    int windowLen = SoftConstraintBuilder.getS3WindowLength(k, numDays);
                    int threshold = SoftConstraintBuilder.getS3DayThreshold(k, numDays);
                    if (windowLen > 0 && threshold > 0 && windowLen <= numDays) {
                        IntVar[] s3Flag = new IntVar[numDays];
                        boolean[] canFlag = new boolean[numDays];
                        boolean[] mustFlag = new boolean[numDays];
                        for (int d = 0; d < numDays; d++) {
                            int pCount = config.getDailyPeriods(days.get(d));
                            int frozenDayAlloc = 0;
                            List<BoolVar> freeDayAlloc = new ArrayList<>();
                            for (int p = 0; p < pCount; p++) {
                                SlotKey sk = SlotKey.of(sc, days.get(d), p + 1);
                                if (!unlocked.contains(sk)) {
                                    ScheduleAssignment sa = baselineSlotMap.get(sk.toCompactString());
                                    if (sa != null && Objects.equals(sa.allocation(), a)) {
                                        frozenDayAlloc++;
                                    }
                                } else if (vars[c][d][p] != null && vars[c][d][p].containsKey(aIdx)) {
                                    freeDayAlloc.add(vars[c][d][p].get(aIdx));
                                }
                            }
                            if (pCount < threshold || frozenDayAlloc + freeDayAlloc.size() < threshold) {
                                s3Flag[d] = model.newConstant(0);
                            } else if (frozenDayAlloc >= threshold) {
                                s3Flag[d] = model.newConstant(1);
                                canFlag[d] = true;
                                mustFlag[d] = true;
                            } else {
                                canFlag[d] = true;
                                IntVar fl = model.newBoolVar(String.format("rs3f_c%d_a%d_d%d", c, aIdx, d));
                                LinearExprBuilder dExpr = LinearExpr.newBuilder().add(frozenDayAlloc);
                                freeDayAlloc.forEach(dExpr::add);
                                LinearExpr totalOnDay = dExpr.build();
                                model.addGreaterOrEqual(totalOnDay, LinearExpr.term(fl, threshold));
                                model.addLessOrEqual(
                                        totalOnDay,
                                        LinearExpr.newBuilder()
                                                .add(threshold - 1)
                                                .addTerm(fl, pCount - threshold + 1)
                                                .build()
                                );
                                s3Flag[d] = fl;
                            }
                        }

                        for (int d = 0; d <= numDays - windowLen; d++) {
                            boolean possible = true;
                            boolean allFixed = true;
                            for (int off = 0; off < windowLen; off++) {
                                if (!canFlag[d + off]) {
                                    possible = false;
                                    break;
                                }
                                if (!mustFlag[d + off]) {
                                    allFixed = false;
                                }
                            }
                            if (!possible || allFixed) {
                                continue;
                            }
                            IntVar clust = model.newBoolVar(String.format("rs3_c%d_a%d_d%d", c, aIdx, d));
                            LinearExprBuilder winSum = LinearExpr.newBuilder();
                            for (int off = 0; off < windowLen; off++) {
                                model.addLessOrEqual(clust, s3Flag[d + off]);
                                winSum.add(s3Flag[d + off]);
                            }
                            winSum.add(-(windowLen - 1));
                            model.addGreaterOrEqual(clust, winSum.build());
                            obj.addTerm(clust, (long) wS3 * SOFT_OBJECTIVE_SCALE);
                        }
                    }
                }
            }

            // S6: Class Academic Variety & Sequencing (> 3 consecutive heavy periods)
            if (evalS6) {
                int runWindow = SoftConstraintBuilder.S6_MAX_CONSECUTIVE_HEAVY + 1;
                Set<Integer> heavyIdx = new HashSet<>();
                int totalHeavyK = 0;
                for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                    TeachingAllocation a = allocs.get(aIdx);
                    if (config.isHeavyAcademicSubject(a.getSubject())) {
                        heavyIdx.add(aIdx);
                        totalHeavyK += a.getPeriodCount();
                    }
                }
                if (!heavyIdx.isEmpty() && totalHeavyK >= runWindow) {
                    for (int d = 0; d < numDays; d++) {
                        Day day = days.get(d);
                        int pCount = config.getDailyPeriods(day);
                        if (pCount < runWindow) continue;

                        boolean anyUnlockedOnDay = false;
                        for (int p = 0; p < pCount; p++) {
                            if (unlocked.contains(SlotKey.of(sc, day, p + 1))) {
                                anyUnlockedOnDay = true;
                                break;
                            }
                        }
                        if (!anyUnlockedOnDay) continue;

                        LinearArgument[] heavyExpr = new LinearArgument[pCount];
                        boolean[] canHeavy = new boolean[pCount];
                        boolean[] mustHeavy = new boolean[pCount];
                        for (int p = 0; p < pCount; p++) {
                            SlotKey sk = SlotKey.of(sc, day, p + 1);
                            if (!unlocked.contains(sk)) {
                                ScheduleAssignment sa = baselineSlotMap.get(sk.toCompactString());
                                boolean h = sa != null && config.isHeavyAcademicSubject(sa.subject());
                                canHeavy[p] = h;
                                mustHeavy[p] = h;
                                heavyExpr[p] = LinearExpr.constant(h ? 1 : 0);
                            } else if (vars[c][d][p] != null) {
                                LinearExprBuilder hSum = LinearExpr.newBuilder();
                                int terms = 0;
                                for (Map.Entry<Integer, BoolVar> e : vars[c][d][p].entrySet()) {
                                    if (heavyIdx.contains(e.getKey())) {
                                        hSum.add(e.getValue());
                                        terms++;
                                    }
                                }
                                if (terms > 0) {
                                    canHeavy[p] = true;
                                    heavyExpr[p] = hSum.build();
                                } else {
                                    heavyExpr[p] = LinearExpr.constant(0);
                                }
                            } else {
                                heavyExpr[p] = LinearExpr.constant(0);
                            }
                        }

                        for (int p = 0; p <= pCount - runWindow; p++) {
                            boolean possible = true;
                            boolean allFixed = true;
                            for (int off = 0; off < runWindow; off++) {
                                if (!canHeavy[p + off]) {
                                    possible = false;
                                    break;
                                }
                                if (!mustHeavy[p + off]) {
                                    allFixed = false;
                                }
                            }
                            if (!possible || allFixed) continue;

                            BoolVar run4 = model.newBoolVar(String.format("rs6_c%d_d%d_p%d", c, d, p));
                            LinearExprBuilder winSum = LinearExpr.newBuilder();
                            for (int off = 0; off < runWindow; off++) {
                                model.addLessOrEqual(run4, heavyExpr[p + off]);
                                winSum.add(heavyExpr[p + off]);
                            }
                            winSum.add(-(runWindow - 1));
                            model.addGreaterOrEqual(run4, winSum.build());
                            obj.addTerm(run4, (long) wS6 * SOFT_OBJECTIVE_SCALE);
                        }
                    }
                }
            }

            // S7 (SOFT mode): Same-Subject Consecutive Periods
            if (config.isSameSubjectConsecutiveSoft()) {
                int wS7 = config.getWeight("S7", 70);
                Map<String, List<Integer>> regularMap = HardConstraintBuilder.groupRegularSubjectAllocs(allocs, config);
                for (Map.Entry<String, List<Integer>> entry : regularMap.entrySet()) {
                    String subjKey = entry.getKey();
                    Set<Integer> idxSet = new HashSet<>(entry.getValue());
                    int totalK = 0;
                    for (int idx : idxSet) totalK += allocs.get(idx).getPeriodCount();
                    if (totalK < 2) continue;

                    for (int d = 0; d < numDays; d++) {
                        Day day = days.get(d);
                        int pCount = config.getDailyPeriods(day);
                        if (pCount < 2) continue;
                        boolean hasRecess = config.isRecessEnabled(day);
                        int recessP = hasRecess ? config.getRecessAfterPeriod(day) : 0;

                        LinearArgument[] subjExpr = new LinearArgument[pCount];
                        boolean[] canSubj = new boolean[pCount];
                        boolean[] mustSubj = new boolean[pCount];
                        boolean anyUnlockedOnDay = false;
                        for (int p = 0; p < pCount; p++) {
                            SlotKey sk = SlotKey.of(sc, day, p + 1);
                            if (!unlocked.contains(sk)) {
                                ScheduleAssignment sa = baselineSlotMap.get(sk.toCompactString());
                                boolean match = sa != null && !config.isPracticalOrLab(sa.subject())
                                        && sa.subject().getNormalizedName().toUpperCase().trim().equals(subjKey);
                                canSubj[p] = match;
                                mustSubj[p] = match;
                                subjExpr[p] = LinearExpr.constant(match ? 1 : 0);
                            } else if (vars[c][d][p] != null) {
                                anyUnlockedOnDay = true;
                                LinearExprBuilder sSum = LinearExpr.newBuilder();
                                int terms = 0;
                                for (Map.Entry<Integer, BoolVar> ve : vars[c][d][p].entrySet()) {
                                    if (idxSet.contains(ve.getKey())) {
                                        sSum.add(ve.getValue());
                                        terms++;
                                    }
                                }
                                if (terms > 0) {
                                    canSubj[p] = true;
                                    subjExpr[p] = sSum.build();
                                } else {
                                    subjExpr[p] = LinearExpr.constant(0);
                                }
                            } else {
                                subjExpr[p] = LinearExpr.constant(0);
                            }
                        }
                        if (!anyUnlockedOnDay) continue;

                        for (int p = 0; p < pCount - 1; p++) {
                            if (hasRecess && recessP > 0 && (p + 1) == recessP) continue;
                            if (!canSubj[p] || !canSubj[p + 1] || (mustSubj[p] && mustSubj[p + 1])) continue;
                            BoolVar adj = model.newBoolVar(String.format("rs7_c%d_d%d_p%d_%s", c, d, p, subjKey.replaceAll("[^A-Z0-9]", "")));
                            model.addLessOrEqual(adj, subjExpr[p]);
                            model.addLessOrEqual(adj, subjExpr[p + 1]);
                            model.addGreaterOrEqual(
                                    LinearExpr.newBuilder().add(adj).add(1).build(),
                                    LinearExpr.newBuilder().add(subjExpr[p]).add(subjExpr[p + 1]).build()
                            );
                            obj.addTerm(adj, (long) wS7 * SOFT_OBJECTIVE_SCALE);
                        }
                    }
                }
            }

            // S8: Language Subject Distribution
            int wS8 = config.getWeight("S8", 45);
            if (config.isSoftConstraintEnabled("S8") && wS8 > 0) {
                boolean avoidConsecLang = config.isS8AvoidConsecutiveLanguages();
                int maxLangPerDaySoft = config.getS8MaxLanguagesPerDaySoft();
                Set<Integer> langIdx = new HashSet<>();
                int totalLangK = 0;
                for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                    if (config.isLinguisticSubject(allocs.get(aIdx).getSubject())) {
                        langIdx.add(aIdx);
                        totalLangK += allocs.get(aIdx).getPeriodCount();
                    }
                }
                if (!langIdx.isEmpty() && totalLangK >= 2) {
                    for (int d = 0; d < numDays; d++) {
                        Day day = days.get(d);
                        int pCount = config.getDailyPeriods(day);
                        boolean hasRecess = config.isRecessEnabled(day);
                        int recessP = hasRecess ? config.getRecessAfterPeriod(day) : 0;
                        boolean anyUnlockedOnDay = false;
                        int frozenLang = 0;
                        List<BoolVar> freeLang = new ArrayList<>();
                        LinearArgument[] langExpr = new LinearArgument[pCount];
                        boolean[] canLang = new boolean[pCount];
                        boolean[] mustLang = new boolean[pCount];

                        for (int p = 0; p < pCount; p++) {
                            SlotKey sk = SlotKey.of(sc, day, p + 1);
                            if (!unlocked.contains(sk)) {
                                ScheduleAssignment sa = baselineSlotMap.get(sk.toCompactString());
                                boolean isL = sa != null && config.isLinguisticSubject(sa.subject());
                                if (isL) frozenLang++;
                                canLang[p] = isL;
                                mustLang[p] = isL;
                                langExpr[p] = LinearExpr.constant(isL ? 1 : 0);
                            } else if (vars[c][d][p] != null) {
                                anyUnlockedOnDay = true;
                                LinearExprBuilder lSum = LinearExpr.newBuilder();
                                int terms = 0;
                                for (Map.Entry<Integer, BoolVar> ve : vars[c][d][p].entrySet()) {
                                    if (langIdx.contains(ve.getKey())) {
                                        lSum.add(ve.getValue());
                                        freeLang.add(ve.getValue());
                                        terms++;
                                    }
                                }
                                if (terms > 0) {
                                    canLang[p] = true;
                                    langExpr[p] = lSum.build();
                                } else {
                                    langExpr[p] = LinearExpr.constant(0);
                                }
                            } else {
                                langExpr[p] = LinearExpr.constant(0);
                            }
                        }
                        if (!anyUnlockedOnDay) continue;

                        if (avoidConsecLang && pCount >= 2) {
                            for (int p = 0; p < pCount - 1; p++) {
                                if (hasRecess && recessP > 0 && (p + 1) == recessP) continue;
                                if (!canLang[p] || !canLang[p + 1] || (mustLang[p] && mustLang[p + 1])) continue;
                                BoolVar adj = model.newBoolVar(String.format("rs8a_c%d_d%d_p%d", c, d, p));
                                model.addLessOrEqual(adj, langExpr[p]);
                                model.addLessOrEqual(adj, langExpr[p + 1]);
                                model.addGreaterOrEqual(
                                        LinearExpr.newBuilder().add(adj).add(1).build(),
                                        LinearExpr.newBuilder().add(langExpr[p]).add(langExpr[p + 1]).build()
                                );
                                obj.addTerm(adj, (long) wS8 * SOFT_OBJECTIVE_SCALE);
                            }
                        }

                        if (!freeLang.isEmpty() && totalLangK > maxLangPerDaySoft && pCount > maxLangPerDaySoft) {
                            LinearExprBuilder lDay = LinearExpr.newBuilder();
                            lDay.add(frozenLang);
                            freeLang.forEach(lDay::add);
                            IntVar load = model.newIntVar(0, pCount, String.format("rs8l_c%d_d%d", c, d));
                            model.addEquality(load, lDay.build());
                            IntVar exc = model.newIntVar(0, pCount, String.format("rs8e_c%d_d%d", c, d));
                            model.addMaxEquality(exc, new LinearArgument[]{
                                    LinearExpr.constant(0),
                                    LinearExpr.newBuilder().add(load).add(-maxLangPerDaySoft).build()
                            });
                            obj.addTerm(exc, (long) wS8 * SOFT_OBJECTIVE_SCALE);
                        }
                    }
                }
            }

            // S9: General Weekly Subject Spread (missing days when non-lab K >= numDays)
            int wS9 = config.getWeight("S9", 35);
            if (config.isSoftConstraintEnabled("S9") && wS9 > 0 && numDays >= 2) {
                Map<String, List<Integer>> regularMap = HardConstraintBuilder.groupRegularSubjectAllocs(allocs, config);
                for (Map.Entry<String, List<Integer>> entry : regularMap.entrySet()) {
                    String subjKey = entry.getKey();
                    Set<Integer> idxSet = new HashSet<>(entry.getValue());
                    int totalK = 0;
                    for (int idx : idxSet) totalK += allocs.get(idx).getPeriodCount();
                    if (totalK < numDays) continue;

                    for (int d = 0; d < numDays; d++) {
                        Day day = days.get(d);
                        int pCount = config.getDailyPeriods(day);
                        int frozenCount = 0;
                        List<BoolVar> freeVars = new ArrayList<>();
                        for (int p = 0; p < pCount; p++) {
                            SlotKey sk = SlotKey.of(sc, day, p + 1);
                            if (!unlocked.contains(sk)) {
                                ScheduleAssignment sa = baselineSlotMap.get(sk.toCompactString());
                                if (sa != null && !config.isPracticalOrLab(sa.subject())
                                        && sa.subject().getNormalizedName().toUpperCase().trim().equals(subjKey)) {
                                    frozenCount++;
                                }
                            } else if (vars[c][d][p] != null) {
                                for (Map.Entry<Integer, BoolVar> ve : vars[c][d][p].entrySet()) {
                                    if (idxSet.contains(ve.getKey())) freeVars.add(ve.getValue());
                                }
                            }
                        }
                        if (frozenCount > 0 || freeVars.isEmpty()) continue;
                        BoolVar miss = model.newBoolVar(String.format("rs9m_c%d_d%d_%s", c, d, subjKey.replaceAll("[^A-Z0-9]", "")));
                        LinearExprBuilder sum = LinearExpr.newBuilder();
                        freeVars.forEach(sum::add);
                        sum.add(miss);
                        model.addGreaterOrEqual(sum.build(), 1);
                        obj.addTerm(miss, (long) wS9 * SOFT_OBJECTIVE_SCALE);
                    }
                }
            }
        }

        return obj.build();
    }

    // -----------------------------------------------------------------
    // Constraint Helpers
    // -----------------------------------------------------------------

    private static void applyConsecutiveWithFrozen(
            CpModel model,
            int tIdx,
            int dayIdx,
            int startIdx,
            int endIdx,
            int maxCont,
            int[][][] frozenTeacherCount,
            Map<String, IntVar> freeTeachVarMap
    ) {
        int window = maxCont + 1;
        if (endIdx - startIdx < window) return;

        for (int s = startIdx; s <= endIdx - window; s++) {
            int frozenInWindow = 0;
            List<IntVar> freeInWindow = new ArrayList<>();
            for (int k = 0; k < window; k++) {
                int p = s + k;
                if (frozenTeacherCount[tIdx][dayIdx][p] > 0) {
                    frozenInWindow++;
                }
                IntVar fv = freeTeachVarMap.get(tIdx + "_" + dayIdx + "_" + p);
                if (fv != null) {
                    freeInWindow.add(fv);
                }
            }
            if (!freeInWindow.isEmpty()) {
                int allowedFree = Math.max(0, maxCont - frozenInWindow);
                LinearExprBuilder wSum = LinearExpr.newBuilder();
                freeInWindow.forEach(wSum::add);
                model.addLessOrEqual(wSum.build(), allowedFree);
            }
        }
    }

    private static void addH10BucketConstraint(
            CpModel model,
            SchoolClass sc,
            Day day,
            int startIdx,
            int endIdx,
            Set<SlotKey> unlocked,
            Map<String, ScheduleAssignment> baselineSlotMap,
            Map<Integer, BoolVar>[] dayVars,
            List<TeachingAllocation> allocs
    ) {
        int frozenSpecials = 0;
        List<BoolVar> freeSpecials = new ArrayList<>();
        for (int p = startIdx; p < endIdx; p++) {
            SlotKey sk = SlotKey.of(sc, day, p + 1);
            if (!unlocked.contains(sk)) {
                ScheduleAssignment sa = baselineSlotMap.get(sk.toCompactString());
                if (sa != null && (sa.isPhysicalEducation() || sa.isComputer())) {
                    frozenSpecials++;
                }
            } else if (dayVars[p] != null) {
                for (Map.Entry<Integer, BoolVar> entry : dayVars[p].entrySet()) {
                    TeachingAllocation alloc = allocs.get(entry.getKey());
                    if (alloc.isPhysicalEducation() || alloc.isComputer()) {
                        freeSpecials.add(entry.getValue());
                    }
                }
            }
        }
        if (!freeSpecials.isEmpty()) {
            int remAllowed = Math.max(0, 1 - frozenSpecials);
            LinearExprBuilder sum = LinearExpr.newBuilder();
            freeSpecials.forEach(sum::add);
            model.addLessOrEqual(sum.build(), remAllowed);
        }
    }

    private static void addRegularSubjectBucketLimit(
            CpModel model,
            SchoolClass sc,
            Day day,
            int startIdx,
            int endIdx,
            String subjKey,
            Set<Integer> idxSet,
            Set<SlotKey> unlocked,
            Map<String, ScheduleAssignment> baselineSlotMap,
            Map<Integer, BoolVar>[] dayVars,
            SchoolConfig config
    ) {
        int frozen = 0;
        List<BoolVar> free = new ArrayList<>();
        for (int p = startIdx; p < endIdx; p++) {
            SlotKey sk = SlotKey.of(sc, day, p + 1);
            if (!unlocked.contains(sk)) {
                ScheduleAssignment sa = baselineSlotMap.get(sk.toCompactString());
                if (sa != null && !sa.isSynchronizedActivity()
                        && !config.isPracticalOrLab(sa.subject())
                        && sa.subject().getNormalizedName().toUpperCase().trim().equals(subjKey)) {
                    frozen++;
                }
            } else if (dayVars[p] != null) {
                for (Map.Entry<Integer, BoolVar> entry : dayVars[p].entrySet()) {
                    if (idxSet.contains(entry.getKey())) {
                        free.add(entry.getValue());
                    }
                }
            }
        }
        if (!free.isEmpty()) {
            int remAllowed = Math.max(0, 1 - frozen);
            LinearExprBuilder sum = LinearExpr.newBuilder();
            free.forEach(sum::add);
            model.addLessOrEqual(sum.build(), remAllowed);
        }
    }

    // -----------------------------------------------------------------
    // Diff, Conflict Classification & Metrics Builders
    // -----------------------------------------------------------------

    private static ConflictClassification buildUnappliedConflictClassification(
            List<ScheduleValidator.ViolationDetail> preExistingHard,
            List<ScheduleValidator.ViolationDetail> introducedByEditHard
    ) {
        return new ConflictClassification(
                preExistingHard.size(),
                introducedByEditHard.size(),
                0,
                0,
                0,
                preExistingHard.size(),
                preExistingHard.size(),
                0,
                toConflictEntries(preExistingHard),
                toConflictEntries(introducedByEditHard),
                Collections.emptyList(),
                toConflictEntries(preExistingHard)
        );
    }

    private static ConflictClassification buildConflictClassification(
            List<ScheduleValidator.ViolationDetail> preExistingHard,
            List<ScheduleValidator.ViolationDetail> introducedByEditHard,
            List<ScheduleValidator.ViolationDetail> remainingHard
    ) {
        List<ScheduleValidator.ViolationDetail> resolvedPre = subtractByMultiset(preExistingHard, remainingHard);
        List<ScheduleValidator.ViolationDetail> resolvedIntro = subtractByMultiset(introducedByEditHard, remainingHard);
        List<ScheduleValidator.ViolationDetail> allResolved = new ArrayList<>(resolvedPre.size() + resolvedIntro.size());
        allResolved.addAll(resolvedPre);
        allResolved.addAll(resolvedIntro);

        List<ScheduleValidator.ViolationDetail> remPre = intersectByMultiset(remainingHard, preExistingHard);
        List<ScheduleValidator.ViolationDetail> remIntro = subtractByMultiset(remainingHard, remPre);

        return new ConflictClassification(
                preExistingHard.size(),
                introducedByEditHard.size(),
                allResolved.size(),
                resolvedPre.size(),
                resolvedIntro.size(),
                remainingHard.size(),
                remPre.size(),
                remIntro.size(),
                toConflictEntries(preExistingHard),
                toConflictEntries(introducedByEditHard),
                toConflictEntries(allResolved),
                toConflictEntries(remainingHard)
        );
    }

    private static List<ConflictEntry> toConflictEntries(List<ScheduleValidator.ViolationDetail> details) {
        List<ConflictEntry> list = new ArrayList<>(details.size());
        for (ScheduleValidator.ViolationDetail v : details) {
            list.add(new ConflictEntry(
                    v.constraintId(),
                    v.constraintName(),
                    v.severity(),
                    v.day(),
                    v.period(),
                    v.className(),
                    v.teacher(),
                    v.subject(),
                    v.conflictingAssignments(),
                    v.reason()
            ));
        }
        return list;
    }

    private static String hardConflictIdentityKey(ScheduleValidator.ViolationDetail v) {
        return String.join("|",
                nullToEmpty(v.constraintId()),
                nullToEmpty(v.day()),
                nullToEmpty(v.period()),
                nullToEmpty(v.className()),
                nullToEmpty(v.teacher()),
                nullToEmpty(v.subject()),
                nullToEmpty(v.conflictingAssignments())
        );
    }

    private static List<ScheduleValidator.ViolationDetail> subtractByMultiset(
            List<ScheduleValidator.ViolationDetail> source,
            List<ScheduleValidator.ViolationDetail> toRemove
    ) {
        Map<String, Integer> remCounts = new HashMap<>();
        for (ScheduleValidator.ViolationDetail v : toRemove) {
            remCounts.merge(hardConflictIdentityKey(v), 1, Integer::sum);
        }
        List<ScheduleValidator.ViolationDetail> diff = new ArrayList<>();
        for (ScheduleValidator.ViolationDetail v : source) {
            String key = hardConflictIdentityKey(v);
            int c = remCounts.getOrDefault(key, 0);
            if (c > 0) {
                remCounts.put(key, c - 1);
            } else {
                diff.add(v);
            }
        }
        return diff;
    }

    private static List<ScheduleValidator.ViolationDetail> intersectByMultiset(
            List<ScheduleValidator.ViolationDetail> source,
            List<ScheduleValidator.ViolationDetail> filter
    ) {
        Map<String, Integer> fCounts = new HashMap<>();
        for (ScheduleValidator.ViolationDetail v : filter) {
            fCounts.merge(hardConflictIdentityKey(v), 1, Integer::sum);
        }
        List<ScheduleValidator.ViolationDetail> result = new ArrayList<>();
        for (ScheduleValidator.ViolationDetail v : source) {
            String key = hardConflictIdentityKey(v);
            int c = fCounts.getOrDefault(key, 0);
            if (c > 0) {
                fCounts.put(key, c - 1);
                result.add(v);
            }
        }
        return result;
    }

    private static RepairResult buildFinalResult(
            RepairStatus status,
            RepairStrategy strategy,
            boolean canApply,
            boolean independentValidationPassed,
            Schedule candidate,
            Schedule baseline,
            ScheduleValidator.ScheduleValidationResult baselineVal,
            ScheduleValidator.ScheduleValidationResult candVal,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config,
            Map<SlotKey, ProtectionLevel> protMap,
            RepairRequest req,
            SchoolClass targetClass,
            ConflictClassification conflicts,
            List<RepairAttemptLog> attempts,
            long elapsedMs,
            String modelError,
            String message
    ) {
        List<AssignmentDelta> deltas = new ArrayList<>();
        Set<String> affectedTeachersSet = new LinkedHashSet<>();
        Set<String> affectedClassesSet = new LinkedHashSet<>();
        Set<String> affectedPeriodsSet = new LinkedHashSet<>();
        Map<String, Teacher> teacherByCode = new HashMap<>();
        for (Teacher t : recResult.teachers()) {
            teacherByCode.put(t.getCode(), t);
        }

        int protectedMoved = 0;
        int flexibleMoved = 0;

        for (SchoolClass sc : recResult.classes()) {
            boolean classTouched = false;
            for (Day d : config.getDays()) {
                int maxP = config.getDailyPeriods(d);
                for (int p = 1; p <= maxP; p++) {
                    Period period = config.getPeriods().get(p);
                    ScheduleAssignment saBefore = baseline.getAssignment(sc, d, period);
                    ScheduleAssignment saAfter = candidate.getAssignment(sc, d, period);
                    if (isSameEffective(saBefore, saAfter)) continue;

                    SlotKey sk = SlotKey.of(sc, d, p);
                    ProtectionLevel lvl = protMap.getOrDefault(sk, ProtectionLevel.FLEXIBLE);
                    boolean isReqSlot = targetClass != null
                            && sc.equals(targetClass)
                            && ((d == req.targetDay() && Integer.valueOf(p).equals(req.targetPeriod()))
                                    || (d == req.sourceDay() && Integer.valueOf(p).equals(req.sourcePeriod())));
                    String role = isReqSlot ? "REQUESTED_EDIT" : "REPAIR_MOVE";

                    if (lvl == ProtectionLevel.PROTECTED) protectedMoved++;
                    else flexibleMoved++;

                    deltas.add(new AssignmentDelta(
                            sc.getCanonicalName(),
                            sc.getDisplayName(),
                            d.name(),
                            p,
                            formatTiming(config, d, p, period),
                            toAssignmentRef(sc, saBefore),
                            toAssignmentRef(sc, saAfter),
                            lvl.name(),
                            role
                    ));

                    classTouched = true;
                    affectedClassesSet.add(sc.getDisplayName());
                    affectedPeriodsSet.add(d.getDisplayName() + " P" + p);
                    if (saBefore != null) affectedTeachersSet.add(saBefore.teacher().getCode());
                    if (saAfter != null) affectedTeachersSet.add(saAfter.teacher().getCode());
                }
            }
            if (classTouched && targetClass != null && !sc.equals(targetClass)) {
                // Already included in affectedClassesSet
            }
        }

        // Compute per-teacher daily workload changes & disrupted counts
        List<TeacherWorkloadChange> teacherWorkloadChanges = new ArrayList<>();
        for (String tCode : affectedTeachersSet) {
            Teacher t = teacherByCode.get(tCode);
            if (t == null) continue;
            Map<String, Integer> dayDeltas = new LinkedHashMap<>();
            for (Day d : config.getDays()) {
                int beforeCount = baseline.getAssignmentsForTeacherAndDay(t, d).size();
                int afterCount = candidate.getAssignmentsForTeacherAndDay(t, d).size();
                int diff = afterCount - beforeCount;
                if (diff != 0) {
                    dayDeltas.put(d.getDisplayName(), diff);
                }
            }
            int movedSlotsForT = (int) deltas.stream()
                    .filter(delta -> tCode.equals(delta.previousAssignment().teacherCode())
                            || tCode.equals(delta.proposedAssignment().teacherCode()))
                    .count();
            teacherWorkloadChanges.add(new TeacherWorkloadChange(tCode, t.getFullName(), movedSlotsForT, dayDeltas));
        }

        // Compute soft objective impacts across all 9 evaluated objectives S1–S9
        Map<String, ScheduleValidator.ConstraintCheck> beforeChecks = indexChecks(baselineVal);
        Map<String, ScheduleValidator.ConstraintCheck> afterChecks = indexChecks(candVal);
        List<SoftImpactSummary> softImpacts = new ArrayList<>();
        int s1Delta = 0, s2Delta = 0, s3Delta = 0, s4Delta = 0, s5Delta = 0, s6Delta = 0;

        for (String cid : List.of("S1", "S2", "S3", "S4", "S5", "S6", "S7", "S8", "S9")) {
            ScheduleValidator.ConstraintCheck bc = beforeChecks.get(cid);
            ScheduleValidator.ConstraintCheck ac = afterChecks.get(cid);
            boolean evaluated = (ac != null && ac.activeInSolver()) || (bc != null && bc.activeInSolver());
            int pBefore = evaluated && bc != null ? bc.penaltyScore() : 0;
            int pAfter = evaluated && ac != null ? ac.penaltyScore() : 0;
            int pDelta = pAfter - pBefore;
            switch (cid) {
                case "S1" -> s1Delta = pDelta;
                case "S2" -> s2Delta = pDelta;
                case "S3" -> s3Delta = pDelta;
                case "S4" -> s4Delta = pDelta;
                case "S5" -> s5Delta = pDelta;
                case "S6" -> s6Delta = pDelta;
            }

            String name = ac != null ? ac.name() : (bc != null ? bc.name() : cid);
            String st = ac != null ? ac.status() : "DISABLED";
            String note = ac != null && ac.definitionNote() != null
                    ? ac.definitionNote()
                    : (evaluated
                        ? "Evaluated in CP-SAT and ScheduleValidator."
                        : "Inactive (disabled by administrator; excluded from optimization).");
            softImpacts.add(new SoftImpactSummary(cid, name, evaluated, pBefore, pAfter, pDelta, st, note));
        }

        int penBefore = baselineVal.totalSoftPenalty();
        int penAfter = candVal.totalSoftPenalty();

        RepairObjectiveMetrics metrics = new RepairObjectiveMetrics(
                deltas.size(),
                protectedMoved,
                flexibleMoved,
                affectedTeachersSet.size(),
                affectedClassesSet.size(),
                penBefore,
                penAfter,
                penAfter - penBefore,
                s1Delta,
                s2Delta,
                s3Delta,
                s4Delta,
                s5Delta,
                s6Delta,
                softImpacts,
                teacherWorkloadChanges,
                documentedHierarchy()
        );

        SlotCoordinateRef srcRef = req.sourceDay() != null && req.sourcePeriod() != null
                ? new SlotCoordinateRef(req.sourceDay().name(), req.sourcePeriod(),
                        formatTiming(config, req.sourceDay(), req.sourcePeriod(), config.getPeriods().get(req.sourcePeriod())))
                : null;
        SlotCoordinateRef tgtRef = req.targetDay() != null && req.targetPeriod() != null
                ? new SlotCoordinateRef(req.targetDay().name(), req.targetPeriod(),
                        formatTiming(config, req.targetDay(), req.targetPeriod(), config.getPeriods().get(req.targetPeriod())))
                : null;

        return new RepairResult(
                status,
                strategy,
                canApply,
                independentValidationPassed,
                candidate,
                candVal,
                message,
                req.trigger(),
                targetClass != null ? targetClass.getCanonicalName() : null,
                srcRef,
                tgtRef,
                deltas,
                new ArrayList<>(affectedTeachersSet),
                new ArrayList<>(affectedClassesSet),
                new ArrayList<>(affectedPeriodsSet),
                conflicts,
                metrics,
                attempts,
                elapsedMs,
                modelError
        );
    }

    // -----------------------------------------------------------------
    // Status & Result Factory Helpers
    // -----------------------------------------------------------------

    private static RepairResult invalidInputResult(long tStart, RepairRequest req, String message) {
        return new RepairResult(
                RepairStatus.INVALID_INPUT,
                RepairStrategy.NONE,
                false,
                false,
                null,
                null,
                message,
                req != null ? req.trigger() : null,
                req != null ? req.classId() : null,
                null,
                null,
                Collections.emptyList(),
                Collections.emptyList(),
                Collections.emptyList(),
                Collections.emptyList(),
                emptyConflictClassification(),
                emptyMetrics(null),
                Collections.emptyList(),
                System.currentTimeMillis() - tStart,
                null
        );
    }

    private static RepairResult cancelledResult(
            long tStart,
            RepairRequest req,
            SchoolClass targetClass,
            SchoolConfig config,
            List<ScheduleValidator.ViolationDetail> preExistingHard,
            List<ScheduleValidator.ViolationDetail> introducedHard,
            ScheduleValidator.ScheduleValidationResult baseVal,
            Schedule baseline,
            AllocationReconciler.ReconciliationResult recResult,
            Map<SlotKey, ProtectionLevel> protMap,
            List<RepairAttemptLog> attempts
    ) {
        ConflictClassification cc = buildUnappliedConflictClassification(preExistingHard, introducedHard);
        return new RepairResult(
                RepairStatus.CANCELLED,
                attempts.isEmpty() ? RepairStrategy.NONE : attempts.get(attempts.size() - 1).strategy(),
                false,
                false,
                null,
                null,
                "Adaptive repair was cancelled before completion; active schedule remains untouched.",
                req.trigger(),
                targetClass != null ? targetClass.getCanonicalName() : null,
                req.sourceDay() != null && req.sourcePeriod() != null
                        ? new SlotCoordinateRef(req.sourceDay().name(), req.sourcePeriod(),
                                formatTiming(config, req.sourceDay(), req.sourcePeriod(), config.getPeriods().get(req.sourcePeriod())))
                        : null,
                req.targetDay() != null && req.targetPeriod() != null
                        ? new SlotCoordinateRef(req.targetDay().name(), req.targetPeriod(),
                                formatTiming(config, req.targetDay(), req.targetPeriod(), config.getPeriods().get(req.targetPeriod())))
                        : null,
                Collections.emptyList(),
                Collections.emptyList(),
                Collections.emptyList(),
                Collections.emptyList(),
                cc,
                emptyMetrics(baseVal),
                attempts,
                System.currentTimeMillis() - tStart,
                null
        );
    }

    private static RepairResult failureResult(
            RepairStatus status,
            RepairStrategy lastStrategy,
            Schedule baseline,
            ScheduleValidator.ScheduleValidationResult baseVal,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig cfg,
            Map<SlotKey, ProtectionLevel> protMap,
            RepairRequest req,
            SchoolClass targetClass,
            SchoolConfig config,
            List<ScheduleValidator.ViolationDetail> preExistingHard,
            List<ScheduleValidator.ViolationDetail> introducedHard,
            List<ScheduleValidator.ViolationDetail> remainingIfDirect,
            List<RepairAttemptLog> attempts,
            long elapsedMs,
            String detail,
            String modelError
    ) {
        ConflictClassification cc = buildUnappliedConflictClassification(preExistingHard, introducedHard);
        return new RepairResult(
                status,
                lastStrategy,
                false,
                false,
                null,
                null,
                detail,
                req.trigger(),
                targetClass != null ? targetClass.getCanonicalName() : null,
                req.sourceDay() != null && req.sourcePeriod() != null
                        ? new SlotCoordinateRef(req.sourceDay().name(), req.sourcePeriod(),
                                formatTiming(config, req.sourceDay(), req.sourcePeriod(), config.getPeriods().get(req.sourcePeriod())))
                        : null,
                req.targetDay() != null && req.targetPeriod() != null
                        ? new SlotCoordinateRef(req.targetDay().name(), req.targetPeriod(),
                                formatTiming(config, req.targetDay(), req.targetPeriod(), config.getPeriods().get(req.targetPeriod())))
                        : null,
                Collections.emptyList(),
                Collections.emptyList(),
                Collections.emptyList(),
                Collections.emptyList(),
                cc,
                emptyMetrics(baseVal),
                attempts,
                elapsedMs,
                modelError
        );
    }

    private static ConflictClassification emptyConflictClassification() {
        return new ConflictClassification(
                0, 0, 0, 0, 0, 0, 0, 0,
                Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), Collections.emptyList()
        );
    }

    private static RepairObjectiveMetrics emptyMetrics(ScheduleValidator.ScheduleValidationResult baseVal) {
        int pen = baseVal != null ? baseVal.totalSoftPenalty() : 0;
        return new RepairObjectiveMetrics(
                0, 0, 0, 0, 0, pen, pen, 0, 0, 0, 0, 0, 0, 0,
                Collections.emptyList(), Collections.emptyList(), documentedHierarchy()
        );
    }

    private static List<ObjectiveHierarchyDoc> documentedHierarchy() {
        return List.of(
                new ObjectiveHierarchyDoc("H1–H13 & HARD_LOCK", 0, "1 (Strict)",
                        "All hard scheduling constraints (including H11 recess separation, H12 daily theory limits, H13 synchronized activities, and S7 when HARD) and HARD_LOCK slots enforced as strict feasibility requirements."),
                new ObjectiveHierarchyDoc("PROTECTED Slot Displacement", W_MOVE_PROTECTED, "2 (50x Flexible)",
                        "Prevents moving PROTECTED assignments unless no pure-FLEXIBLE repair exists."),
                new ObjectiveHierarchyDoc("FLEXIBLE Slot Displacement", W_MOVE_FLEXIBLE, "3 (> Max Soft Swing)",
                        "Strongly prefers minimal slot changes; strictly dominates even w=500 S1–S9 deltas so unaffected slots remain intact."),
                new ObjectiveHierarchyDoc("Distinct Teachers Disrupted", W_TEACHER_DISRUPTED, "4a",
                        "Concentrates adjustments onto as few teachers as possible."),
                new ObjectiveHierarchyDoc("Teacher Daily Load Shift", W_TEACHER_DAY_LOAD_DELTA, "4b",
                        "Minimizes shifts in each teacher's daily lecture count relative to baseline."),
                new ObjectiveHierarchyDoc("Distinct Classes Disrupted", W_CLASS_DISRUPTED, "5",
                        "Prefers keeping repair moves inside already-affected classes."),
                new ObjectiveHierarchyDoc("Evaluated Soft Objectives (S1–S9)", SOFT_OBJECTIVE_SCALE, "6 (25x Weight Scale)",
                        "Preserves or improves all active evaluated soft objectives (S1–S9) across configured weights (0..500)."),
                new ObjectiveHierarchyDoc("Subject Placement Tie-Breaker", W_PLACEMENT_DAY_SHIFT, "7 (< Scaled Soft)",
                        "Breaks ties among equal-disruption repairs by preferring original subject day/period alignment.")
        );
    }

    // -----------------------------------------------------------------
    // Small Shared Utilities
    // -----------------------------------------------------------------

    private static int strategyBudgetSeconds(RepairStrategy strategy, int remainingBudget) {
        return switch (strategy) {
            case LOCAL_REPAIR -> Math.min(2, Math.max(1, remainingBudget));
            case DIRECT_CONFLICT_CLASSES -> Math.min(2, Math.max(1, remainingBudget));
            case PROGRESSIVE_EXPANSION_RING_1 -> Math.min(2, Math.max(1, remainingBudget));
            case PROGRESSIVE_EXPANSION_RING_2 -> Math.min(2, Math.max(1, remainingBudget));
            default -> Math.max(1, remainingBudget);
        };
    }

    public static RepairStatus mapFailureStatus(CpSolverStatus status, double wallTime, int timeoutSec, boolean cancelled) {
        if (cancelled) return RepairStatus.CANCELLED;
        if (status == CpSolverStatus.INFEASIBLE) return RepairStatus.INFEASIBLE;
        if (status == CpSolverStatus.MODEL_INVALID) return RepairStatus.MODEL_INVALID;
        if (status == CpSolverStatus.UNKNOWN) {
            return wallTime >= (timeoutSec * 0.85) ? RepairStatus.TIMEOUT : RepairStatus.UNKNOWN;
        }
        return RepairStatus.UNKNOWN;
    }

    private static String safeModelValidate(CpModel model) {
        try {
            String err = model.validate();
            return (err != null && !err.isBlank()) ? err : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String buildSuccessMessage(
            RepairStrategy strategy,
            RepairStatus status,
            ConflictClassification conflicts,
            Schedule candidate,
            Schedule baseline,
            Map<SlotKey, ProtectionLevel> protMap,
            AllocationReconciler.ReconciliationResult recResult
    ) {
        int changes = 0;
        for (ScheduleAssignment sa : candidate.getAssignments()) {
            ScheduleAssignment b = baseline.getAssignment(sa.schoolClass(), sa.timeSlot());
            if (!isSameEffective(sa, b)) changes++;
        }
        return String.format("%s found a validated %s repair (%d resolved conflict(s), %d slot change(s) pending approval).",
                strategy.name(), status.name(), conflicts.resolvedCount(), changes);
    }

    private static int countAllNonLockedSlots(
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config,
            Map<SlotKey, ProtectionLevel> protMap
    ) {
        int count = 0;
        for (SchoolClass sc : recResult.classes()) {
            for (Day d : config.getDays()) {
                int maxP = config.getDailyPeriods(d);
                for (int p = 1; p <= maxP; p++) {
                    if (protMap.getOrDefault(SlotKey.of(sc, d, p), ProtectionLevel.FLEXIBLE) != ProtectionLevel.HARD_LOCK) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    private static void addAllNonLockedForClass(
            Set<SlotKey> scope, SchoolClass sc, SchoolConfig config, Map<SlotKey, ProtectionLevel> protMap
    ) {
        for (Day d : config.getDays()) {
            int maxP = config.getDailyPeriods(d);
            for (int p = 1; p <= maxP; p++) {
                addSlotIfUnlocked(scope, SlotKey.of(sc, d, p), protMap);
            }
        }
    }

    private static void addSlotIfUnlocked(Set<SlotKey> scope, SlotKey sk, Map<SlotKey, ProtectionLevel> protMap) {
        if (protMap.getOrDefault(sk, ProtectionLevel.FLEXIBLE) != ProtectionLevel.HARD_LOCK) {
            scope.add(sk);
        }
    }

    private static void addViolationEntities(
            ScheduleValidator.ViolationDetail v,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config,
            Set<SchoolClass> classesOut,
            Set<Day> daysOut,
            Set<Integer> periodsOut,
            Set<Teacher> teachersOut
    ) {
        if (v.className() != null) {
            for (String token : v.className().split(",")) {
                String clean = token.trim();
                for (SchoolClass sc : recResult.classes()) {
                    if (sc.getDisplayName().equalsIgnoreCase(clean)
                            || sc.getCanonicalName().equalsIgnoreCase(clean)
                            || sc.getStandardDivisionName().equalsIgnoreCase(clean)) {
                        classesOut.add(sc);
                    }
                }
            }
        }
        if (v.day() != null) {
            for (String token : v.day().split("[&,]")) {
                String clean = token.trim();
                for (Day d : config.getDays()) {
                    if (d.name().equalsIgnoreCase(clean) || d.getDisplayName().equalsIgnoreCase(clean)) {
                        daysOut.add(d);
                    }
                }
            }
        }
        if (v.period() != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)").matcher(v.period());
            while (m.find()) {
                periodsOut.add(Integer.parseInt(m.group(1)));
            }
        }
        if (v.teacher() != null) {
            for (String token : v.teacher().split(",")) {
                String clean = token.trim();
                for (Teacher t : recResult.teachers()) {
                    if (t.getCode().equalsIgnoreCase(clean) || t.getFullName().equalsIgnoreCase(clean)
                            || clean.contains("(" + t.getCode() + ")")) {
                        teachersOut.add(t);
                    }
                }
            }
        }
    }

    private static Map<SchoolClass, List<TeachingAllocation>> buildClassAllocMap(AllocationReconciler.ReconciliationResult recResult) {
        Map<SchoolClass, List<TeachingAllocation>> map = new LinkedHashMap<>();
        for (SchoolClass sc : recResult.classes()) {
            map.put(sc, new ArrayList<>());
        }
        for (TeachingAllocation alloc : recResult.allocations()) {
            map.computeIfAbsent(alloc.getSchoolClass(), k -> new ArrayList<>()).add(alloc);
        }
        return map;
    }

    private static SchoolClass resolveClass(AllocationReconciler.ReconciliationResult recResult, String classId) {
        if (classId == null || classId.isBlank()) return null;
        String clean = classId.trim();
        for (SchoolClass sc : recResult.classes()) {
            if (sc.getCanonicalName().equalsIgnoreCase(clean)
                    || sc.getDisplayName().equalsIgnoreCase(clean)
                    || sc.getStandardDivisionName().equalsIgnoreCase(clean)) {
                return sc;
            }
        }
        return null;
    }

    private static Period resolveActivePeriod(SchoolConfig config, Day day, int periodNum) {
        int maxForDay = config.getDailyPeriods(day);
        if (periodNum < 1 || periodNum > maxForDay) {
            throw new IllegalArgumentException(
                    String.format("Period %d is outside configured periods (1..%d) for %s.",
                            periodNum, maxForDay, day.getDisplayName())
            );
        }
        Period p = config.getPeriods().get(periodNum);
        if (p == null) {
            throw new IllegalArgumentException("Invalid period index: " + periodNum);
        }
        return p;
    }

    private static int countDistinctTeacherSessionsOnDay(Schedule schedule, Teacher teacher, Day day) {
        int distinct = 0;
        Set<String> seenSync = new HashSet<>();
        for (ScheduleAssignment sa : schedule.getAssignmentsForTeacherAndDay(teacher, day)) {
            if (sa.isSynchronizedActivity()) {
                String key = sa.getPeriodIndex() + "|" + sa.synchronizedActivityId();
                if (seenSync.add(key)) {
                    distinct++;
                }
            } else {
                distinct++;
            }
        }
        return distinct;
    }

    private static Schedule buildSwappedSchedule(
            Schedule baseline,
            ScheduleAssignment sa1, Day d1, Period p1,
            ScheduleAssignment sa2, Day d2, Period p2
    ) {
        List<ScheduleAssignment> list = new ArrayList<>(baseline.getAssignments().size());
        for (ScheduleAssignment a : baseline.getAssignments()) {
            if (a.equals(sa1) || a.equals(sa2)) continue;
            list.add(a);
        }
        if (sa1 != null) {
            list.add(new ScheduleAssignment(sa1.schoolClass(), new TimeSlot(d2, p2), sa1.teacher(), sa1.subject(), sa1.allocation(), sa1.synchronizedActivityId()));
        }
        if (sa2 != null) {
            list.add(new ScheduleAssignment(sa2.schoolClass(), new TimeSlot(d1, p1), sa2.teacher(), sa2.subject(), sa2.allocation(), sa2.synchronizedActivityId()));
        }
        return new Schedule(list);
    }

    private static boolean isSameEffective(ScheduleAssignment a, ScheduleAssignment b) {
        if (a == null && b == null) return true;
        if (a == null || b == null) return false;
        if (a.allocation() != null && b.allocation() != null && Objects.equals(a.allocation(), b.allocation())) {
            return true;
        }
        return Objects.equals(a.subject(), b.subject()) && Objects.equals(a.teacher(), b.teacher());
    }

    private static AssignmentRef toAssignmentRef(SchoolClass sc, ScheduleAssignment sa) {
        if (sa == null) {
            return new AssignmentRef(sc.getCanonicalName(), sc.getDisplayName(), "FREE", "OTHER", "", "", null, true);
        }
        return new AssignmentRef(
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

    private static String formatTiming(SchoolConfig config, Day day, int periodNum, Period fallback) {
        Map<Integer, String> timings = config.computePeriodTimings(day);
        if (timings != null && timings.containsKey(periodNum)) {
            return timings.get(periodNum);
        }
        return fallback != null ? fallback.getTiming() : "";
    }

    private static Map<String, ScheduleValidator.ConstraintCheck> indexChecks(ScheduleValidator.ScheduleValidationResult val) {
        Map<String, ScheduleValidator.ConstraintCheck> map = new LinkedHashMap<>();
        if (val != null && val.checks() != null) {
            for (ScheduleValidator.ConstraintCheck c : val.checks()) {
                map.put(c.constraintId(), c);
            }
        }
        return map;
    }

    private static String nullToEmpty(String s) {
        return s != null ? s : "";
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
