package com.sies.timetable.solver;

import com.google.ortools.Loader;
import com.google.ortools.sat.*;
import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * High-performance Two-Phase Constraint Programming (CP-SAT) solver for the SIES timetable:
 * Phase 1: Constraint satisfaction finding a conflict-free feasible baseline (H1–H10).
 * Phase 2: Warm-started optimization minimizing soft constraint penalty objectives (S1–S6).
 *
 * Phase 2.1 additions:
 * - Accurate solver outcome classification (OPTIMAL, FEASIBLE, INFEASIBLE, TIMEOUT, UNKNOWN, MODEL_INVALID, CANCELLED)
 * - Authentic OR-Tools telemetry capture (wall time, conflicts, branches, objective value & bound)
 * - Post-failure assumption-based UNSAT core extraction without slowing normal solves
 */
public class CpSatTimetableSolver {

    public record SolverProfiling(
            double modelBuild1Seconds,
            double phase1SolveSeconds,
            double modelBuild2Seconds,
            double phase2SolveSeconds,
            double totalDurationSeconds,
            double memoryUsedMb,
            long phase1Variables,
            long phase2Constraints,
            CpSolverStatus phase1Status,
            CpSolverStatus phase2Status
    ) {}

    public record SolverTelemetry(
            String outcomeClassification,
            String phase1Status,
            String phase2Status,
            double phase1WallTimeSeconds,
            double phase2WallTimeSeconds,
            double totalDurationSeconds,
            long phase1Variables,
            long phase1Constraints,
            long phase2Variables,
            long phase2Constraints,
            long phase1Conflicts,
            long phase1Branches,
            long phase2Conflicts,
            long phase2Branches,
            Double objectiveValue,
            Double bestObjectiveBound,
            Double optimalityGapPercent,
            String modelValidationError
    ) {}

    public record SolverResult(
            Schedule schedule,
            CpSolverStatus status,
            double solveTimeSeconds,
            double objectiveValue,
            long totalVariables,
            long totalConstraints,
            SolverProfiling profiling,
            SolverTelemetry telemetry
    ) {
        public SolverResult(Schedule schedule, CpSolverStatus status, double solveTimeSeconds, double objectiveValue, long totalVariables, long totalConstraints) {
            this(schedule, status, solveTimeSeconds, objectiveValue, totalVariables, totalConstraints, null, null);
        }

        public SolverResult(Schedule schedule, CpSolverStatus status, double solveTimeSeconds, double objectiveValue, long totalVariables, long totalConstraints, SolverProfiling profiling) {
            this(schedule, status, solveTimeSeconds, objectiveValue, totalVariables, totalConstraints, profiling, null);
        }
    }

    public record AssumptionDiagnosticEntry(
            int varIndex,
            String constraintId,
            String constraintName,
            String entityLabel,
            String entityType
    ) {}

    public record InfeasibilityCoreResult(
            boolean analyzed,
            String status,
            List<AssumptionDiagnosticEntry> sufficientAssumptions,
            String note
    ) {}

    public static class SolverFailedException extends IllegalStateException {
        private final String outcomeClassification;
        private final CpSolverStatus satStatus;
        private final SolverProfiling profiling;
        private final SolverTelemetry telemetry;

        public SolverFailedException(
                String message,
                String outcomeClassification,
                CpSolverStatus satStatus,
                SolverProfiling profiling,
                SolverTelemetry telemetry
        ) {
            super(message);
            this.outcomeClassification = outcomeClassification;
            this.satStatus = satStatus;
            this.profiling = profiling;
            this.telemetry = telemetry;
        }

        public String getOutcomeClassification() {
            return outcomeClassification;
        }

        public CpSolverStatus getSatStatus() {
            return satStatus;
        }

        public SolverProfiling getProfiling() {
            return profiling;
        }

        public SolverTelemetry getTelemetry() {
            return telemetry;
        }
    }

    private static volatile CpSolver activeSolverInstance = null;
    private static volatile AtomicBoolean activeCancelFlag = null;

    public static void cancelActiveSolve() {
        AtomicBoolean flag = activeCancelFlag;
        if (flag != null) {
            flag.set(true);
        }
        CpSolver current = activeSolverInstance;
        if (current != null) {
            current.stopSearch();
        }
    }

    public static SolverResult solve(AllocationReconciler.ReconciliationResult recResult, SchoolConfig config) throws Exception {
        Loader.loadNativeLibraries();

        long tStart = System.currentTimeMillis();
        AtomicBoolean cancelFlag = new AtomicBoolean(false);
        activeCancelFlag = cancelFlag;

        int numClasses = recResult.classes().size();
        int numDays = config.getDays().size();

        Map<Integer, List<TeachingAllocation>> classAllocMap = buildClassAllocMap(recResult);

        try {
            // =============================================================
            // PHASE 1: Find Feasible Schedule Baseline (H1 through H13)
            // =============================================================
            System.out.println("  [Phase 1] Solving pure hard constraint satisfaction baseline (H1–H13)...");
            long tBuild1Start = System.currentTimeMillis();
            CpModel satModel = new CpModel();
            IntVar[][][][] xSat = new IntVar[numClasses][numDays][][];
            long varCount = 0;

            for (int c = 0; c < numClasses; c++) {
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                xSat[c] = new IntVar[numDays][][];
                for (int d = 0; d < numDays; d++) {
                    int numPeriodsForDay = config.getDailyPeriods(config.getDays().get(d));
                    xSat[c][d] = new IntVar[numPeriodsForDay][allocs.size()];
                    for (int p = 0; p < numPeriodsForDay; p++) {
                        xSat[c][d][p] = new IntVar[allocs.size()];
                        for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                            xSat[c][d][p][aIdx] = satModel.newBoolVar(String.format("xs_c%d_d%d_p%d_a%d", c, d, p, aIdx));
                            varCount++;
                        }
                    }
                }
            }

            HardConstraintBuilder.HardConstraintBuildResult satBuild =
                    HardConstraintBuilder.applyHardConstraintsWithTeacherVarsAndSync(satModel, xSat, recResult, config);
            List<HardConstraintBuilder.SyncActivityVarEntry> satSyncEntries = satBuild.syncActivityVars();
            double build1Seconds = (System.currentTimeMillis() - tBuild1Start) / 1000.0;
            long phase1TotalVars = satModel.model().getVariablesCount();
            long phase1Constraints = satModel.model().getConstraintsCount();

            CpSolver satSolver = new CpSolver();
            satSolver.getParameters().setMaxTimeInSeconds(config.getTimeLimitSeconds());
            satSolver.getParameters().setNumSearchWorkers(config.getNumSearchWorkers());
            satSolver.getParameters().setRandomSeed(config.getRandomSeed());

            activeSolverInstance = satSolver;
            long tSatStart = System.currentTimeMillis();
            CpSolverStatus satStatus;
            try {
                satStatus = satSolver.solve(satModel);
            } finally {
                activeSolverInstance = null;
            }
            double satDuration = (System.currentTimeMillis() - tSatStart) / 1000.0;

            double satWallTime = safeWallTime(satSolver, satDuration);
            long satConflicts = safeConflicts(satSolver);
            long satBranches = safeBranches(satSolver);

            if (satStatus != CpSolverStatus.OPTIMAL && satStatus != CpSolverStatus.FEASIBLE) {
                double totalFailDuration = (System.currentTimeMillis() - tStart) / 1000.0;
                String modelErr = (satStatus == CpSolverStatus.MODEL_INVALID) ? safeModelValidate(satModel) : null;
                String classification = classifyFailureStatus(satStatus, satWallTime, config.getTimeLimitSeconds(), cancelFlag.get());

                SolverProfiling failProfiling = new SolverProfiling(
                        build1Seconds, satDuration, 0.0, 0.0, totalFailDuration, currentMemoryMb(),
                        varCount, phase1Constraints, satStatus, null
                );
                SolverTelemetry failTelemetry = new SolverTelemetry(
                        classification,
                        satStatus.name(),
                        null,
                        satWallTime,
                        0.0,
                        totalFailDuration,
                        phase1TotalVars,
                        phase1Constraints,
                        0L,
                        0L,
                        satConflicts,
                        satBranches,
                        0L,
                        0L,
                        null,
                        null,
                        null,
                        modelErr
                );

                throw new SolverFailedException(
                        "Phase 1 satisfaction solve failed (" + classification + ", OR-Tools status: " + satStatus + ").",
                        classification,
                        satStatus,
                        failProfiling,
                        failTelemetry
                );
            }
            System.out.printf("  ✓ [Phase 1] Feasible baseline found in %.3f seconds (build: %.3fs).\n", satDuration, build1Seconds);

            if (cancelFlag.get() || Thread.currentThread().isInterrupted()) {
                double totalFailDuration = (System.currentTimeMillis() - tStart) / 1000.0;
                SolverProfiling cancelProfiling = new SolverProfiling(
                        build1Seconds, satDuration, 0.0, 0.0, totalFailDuration, currentMemoryMb(),
                        varCount, phase1Constraints, satStatus, null
                );
                SolverTelemetry cancelTelemetry = new SolverTelemetry(
                        "CANCELLED",
                        satStatus.name(),
                        null,
                        satWallTime,
                        0.0,
                        totalFailDuration,
                        phase1TotalVars,
                        phase1Constraints,
                        0L,
                        0L,
                        satConflicts,
                        satBranches,
                        0L,
                        0L,
                        null,
                        null,
                        null,
                        null
                );
                throw new SolverFailedException(
                        "Timetable generation was cancelled by user.",
                        "CANCELLED",
                        satStatus,
                        cancelProfiling,
                        cancelTelemetry
                );
            }

            // =============================================================
            // PHASE 2: Optimization with Soft Constraints & Warm Start Hints
            // =============================================================
            System.out.println("  [Phase 2] Optimizing soft constraints with warm start (S1–S9 configurable objectives)...");
            long tBuild2Start = System.currentTimeMillis();
            CpModel optModel = new CpModel();
            IntVar[][][][] xOpt = new IntVar[numClasses][numDays][][];

            for (int c = 0; c < numClasses; c++) {
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                xOpt[c] = new IntVar[numDays][][];
                for (int d = 0; d < numDays; d++) {
                    int numPeriodsForDay = config.getDailyPeriods(config.getDays().get(d));
                    xOpt[c][d] = new IntVar[numPeriodsForDay][allocs.size()];
                    for (int p = 0; p < numPeriodsForDay; p++) {
                        xOpt[c][d][p] = new IntVar[allocs.size()];
                        for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                            xOpt[c][d][p][aIdx] = optModel.newBoolVar(String.format("xo_c%d_d%d_p%d_a%d", c, d, p, aIdx));

                            // Add search hint from Phase 1 solution
                            long hintVal = satSolver.value(xSat[c][d][p][aIdx]);
                            optModel.addHint(xOpt[c][d][p][aIdx], hintVal);
                        }
                    }
                }
            }

            HardConstraintBuilder.HardConstraintBuildResult optBuild =
                    HardConstraintBuilder.applyHardConstraintsWithTeacherVarsAndSync(optModel, xOpt, recResult, config);
            IntVar[][][] optIsTeaching = optBuild.isTeaching();
            List<HardConstraintBuilder.SyncActivityVarEntry> optSyncEntries = optBuild.syncActivityVars();
            // Add warm-start hints for synchronized activity variables too
            for (int i = 0; i < Math.min(satSyncEntries.size(), optSyncEntries.size()); i++) {
                optModel.addHint(optSyncEntries.get(i).var(), satSolver.value(satSyncEntries.get(i).var()));
            }
            LinearExpr objective = SoftConstraintBuilder.buildObjective(optModel, xOpt, optIsTeaching, recResult, config);
            optModel.minimize(objective);
            double build2Seconds = (System.currentTimeMillis() - tBuild2Start) / 1000.0;
            long phase2Vars = optModel.model().getVariablesCount();
            long phase2Constraints = optModel.model().getConstraintsCount();

            CpSolver optSolver = new CpSolver();
            optSolver.getParameters().setMaxTimeInSeconds(Math.max(15, config.getTimeLimitSeconds() / 2));
            optSolver.getParameters().setNumSearchWorkers(config.getNumSearchWorkers());
            optSolver.getParameters().setRandomSeed(config.getRandomSeed());

            activeSolverInstance = optSolver;
            if (cancelFlag.get() || Thread.currentThread().isInterrupted()) {
                optSolver.stopSearch();
            }
            long tOptStart = System.currentTimeMillis();
            CpSolverStatus optStatus;
            try {
                optStatus = optSolver.solve(optModel);
            } finally {
                activeSolverInstance = null;
            }
            double optDuration = (System.currentTimeMillis() - tOptStart) / 1000.0;
            double totalDuration = (System.currentTimeMillis() - tStart) / 1000.0;

            double optWallTime = safeWallTime(optSolver, optDuration);
            long optConflicts = safeConflicts(optSolver);
            long optBranches = safeBranches(optSolver);

            if (cancelFlag.get() || Thread.currentThread().isInterrupted()) {
                SolverProfiling cancelProfiling = new SolverProfiling(
                        build1Seconds, satDuration, build2Seconds, optDuration, totalDuration, currentMemoryMb(),
                        varCount, phase2Constraints, satStatus, optStatus
                );
                SolverTelemetry cancelTelemetry = new SolverTelemetry(
                        "CANCELLED",
                        satStatus.name(),
                        optStatus.name(),
                        satWallTime,
                        optWallTime,
                        totalDuration,
                        phase1TotalVars,
                        phase1Constraints,
                        phase2Vars,
                        phase2Constraints,
                        satConflicts,
                        satBranches,
                        optConflicts,
                        optBranches,
                        null,
                        null,
                        null,
                        null
                );
                throw new SolverFailedException(
                        "Timetable generation was cancelled by user during Phase 2 optimization.",
                        "CANCELLED",
                        optStatus,
                        cancelProfiling,
                        cancelTelemetry
                );
            }

            boolean optSucceeded = (optStatus == CpSolverStatus.OPTIMAL || optStatus == CpSolverStatus.FEASIBLE);
            CpSolver activeSolver = optSucceeded ? optSolver : satSolver;
            IntVar[][][][] activeVars = optSucceeded ? xOpt : xSat;
            List<HardConstraintBuilder.SyncActivityVarEntry> activeSyncEntries = optSucceeded ? optSyncEntries : satSyncEntries;
            CpSolverStatus finalStatus = optSucceeded ? optStatus : satStatus;

            // Extract Schedule from Best Solution
            List<ScheduleAssignment> assignments = new ArrayList<>();
            for (int c = 0; c < numClasses; c++) {
                SchoolClass sc = recResult.classes().get(c);
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());

                for (int d = 0; d < numDays; d++) {
                    Day day = config.getDays().get(d);
                    int numPeriodsForDay = config.getDailyPeriods(day);
                    for (int p = 0; p < numPeriodsForDay; p++) {
                        Period period = config.getPeriods().get(p + 1);
                        TimeSlot slot = new TimeSlot(day, period);

                        for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                            if (activeSolver.value(activeVars[c][d][p][aIdx]) == 1) {
                                TeachingAllocation alloc = allocs.get(aIdx);
                                assignments.add(new ScheduleAssignment(
                                        sc,
                                        slot,
                                        alloc.getTeacher(),
                                        alloc.getSubject(),
                                        alloc
                                ));
                                break;
                            }
                        }
                    }
                }
            }

            // Extract Standard-Wide Synchronized Activity Assignments (H13)
            for (HardConstraintBuilder.SyncActivityVarEntry se : activeSyncEntries) {
                if (activeSolver.value(se.var()) == 1) {
                    SynchronizedActivity act = se.activity();
                    Day day = config.getDays().get(se.dayIdx());
                    Subject fallbackSyncSubj = act.toSubject();
                    Teacher fallbackSynthetic = act.createSyntheticTeacher();
                    for (SchoolClass sc : se.participatingClasses()) {
                        TeachingAllocation linkedAlloc = null;
                        if (act.isLinkedToAllocation()) {
                            for (TeachingAllocation ta : recResult.allocations()) {
                                if (sc.equals(ta.getSchoolClass()) && act.matchesAllocation(ta)) {
                                    linkedAlloc = ta;
                                    break;
                                }
                            }
                        }
                        Subject resolvedSubj = linkedAlloc != null ? linkedAlloc.getSubject() : fallbackSyncSubj;
                        String instCode = act.resolveInstructorCodeForClass(sc);
                        Teacher resolvedTeacher = linkedAlloc != null
                                ? (instCode != null && recResult.teacherMap().containsKey(instCode.toUpperCase())
                                    ? recResult.teacherMap().get(instCode.toUpperCase())
                                    : linkedAlloc.getTeacher())
                                : ((instCode != null && recResult.teacherMap().containsKey(instCode.toUpperCase()))
                                    ? recResult.teacherMap().get(instCode.toUpperCase())
                                    : fallbackSynthetic);
                        for (int off = 0; off < act.getSessionDurationPeriods(); off++) {
                            Period period = config.getPeriods().get(se.startPeriod1Based() + off);
                            assignments.add(new ScheduleAssignment(
                                    sc,
                                    new TimeSlot(day, period),
                                    resolvedTeacher,
                                    resolvedSubj,
                                    linkedAlloc,
                                    act.getId()
                            ));
                        }
                    }
                }
            }

            Schedule schedule = new Schedule(assignments);
            double memoryUsedMb = currentMemoryMb();

            SolverProfiling profiling = new SolverProfiling(
                    build1Seconds,
                    satDuration,
                    build2Seconds,
                    optDuration,
                    totalDuration,
                    memoryUsedMb,
                    varCount,
                    phase2Constraints,
                    satStatus,
                    optStatus
            );

            Double objValue = null;
            Double bestBound = null;
            Double optGapPct = null;
            if (optSucceeded) {
                double rawObj = optSolver.objectiveValue();
                Double evaluatedProtoObj = evaluateBuiltObjective(optModel, optSolver);
                if (evaluatedProtoObj != null) {
                    objValue = evaluatedProtoObj;
                } else if (Double.isFinite(rawObj)) {
                    objValue = rawObj;
                }
                double rawBound = optSolver.bestObjectiveBound();
                if (Double.isFinite(rawBound)) {
                    bestBound = rawBound;
                }
                if (objValue != null && bestBound != null) {
                    if (objValue == 0.0 && bestBound == 0.0) {
                        optGapPct = 0.0;
                    } else if (objValue > 0.0 && bestBound >= 0.0 && bestBound <= objValue + 1e-6) {
                        optGapPct = Math.max(0.0, Math.round(((objValue - bestBound) / objValue) * 10000.0) / 100.0);
                    }
                }
            }

            String outcomeClassification = (finalStatus == CpSolverStatus.OPTIMAL) ? "OPTIMAL" : "FEASIBLE";
            SolverTelemetry telemetry = new SolverTelemetry(
                    outcomeClassification,
                    satStatus.name(),
                    optStatus.name(),
                    satWallTime,
                    optWallTime,
                    totalDuration,
                    phase1TotalVars,
                    phase1Constraints,
                    phase2Vars,
                    phase2Constraints,
                    satConflicts,
                    satBranches,
                    optConflicts,
                    optBranches,
                    objValue,
                    bestBound,
                    optGapPct,
                    null
            );

            return new SolverResult(
                    schedule,
                    finalStatus,
                    totalDuration,
                    optSucceeded ? (objValue != null ? objValue : optSolver.objectiveValue()) : 0.0,
                    varCount,
                    phase2Constraints,
                    profiling,
                    telemetry
            );
        } finally {
            activeCancelFlag = null;
            activeSolverInstance = null;
        }
    }

    /**
     * Runs only on an INFEASIBLE Phase 1 failure to extract a sufficient set of conflicting
     * optional constraints (and entity scopes) via OR-Tools assumption literals.
     * Note: CP-SAT returns a sufficient unsatisfiable assumption subset (not guaranteed minimal).
     */
    public static InfeasibilityCoreResult diagnoseInfeasibilityWithAssumptions(
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config,
            double timeLimitSeconds
    ) {
        if (recResult == null || config == null) {
            return new InfeasibilityCoreResult(false, "SKIPPED", Collections.emptyList(), "Missing model inputs.");
        }

        try {
            Loader.loadNativeLibraries();
            int numClasses = recResult.classes().size();
            int numDays = config.getDays().size();
            int numTeachers = recResult.teachers().size();
            Map<Integer, List<TeachingAllocation>> classAllocMap = buildClassAllocMap(recResult);

            CpModel diagModel = new CpModel();
            IntVar[][][][] x = new IntVar[numClasses][numDays][][];
            for (int c = 0; c < numClasses; c++) {
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                x[c] = new IntVar[numDays][][];
                for (int d = 0; d < numDays; d++) {
                    int pDay = config.getDailyPeriods(config.getDays().get(d));
                    x[c][d] = new IntVar[pDay][allocs.size()];
                    for (int p = 0; p < pDay; p++) {
                        for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                            x[c][d][p][aIdx] = diagModel.newBoolVar(String.format("dx_c%d_d%d_p%d_a%d", c, d, p, aIdx));
                        }
                    }
                }
            }

            // Mandatory H3 (Class capacity) and H9 (Allotment fulfillment)
            for (int c = 0; c < numClasses; c++) {
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                int totalReq = allocs.stream().mapToInt(TeachingAllocation::getPeriodCount).sum();
                int totalAvail = config.getTotalWeeklyPeriods();
                for (int d = 0; d < numDays; d++) {
                    int pDay = config.getDailyPeriods(config.getDays().get(d));
                    for (int p = 0; p < pDay; p++) {
                        LinearExprBuilder slotSum = LinearExpr.newBuilder();
                        for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                            slotSum.add(x[c][d][p][aIdx]);
                        }
                        if (totalReq >= totalAvail) {
                            diagModel.addEquality(slotSum.build(), 1);
                        } else {
                            diagModel.addLessOrEqual(slotSum.build(), 1);
                        }
                    }
                }
                for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                    TeachingAllocation a = allocs.get(aIdx);
                    LinearExprBuilder allocSum = LinearExpr.newBuilder();
                    for (int d = 0; d < numDays; d++) {
                        int pDay = config.getDailyPeriods(config.getDays().get(d));
                        for (int p = 0; p < pDay; p++) {
                            allocSum.add(x[c][d][p][aIdx]);
                        }
                    }
                    diagModel.addEquality(allocSum.build(), a.getPeriodCount());
                }
            }

            // Mandatory H4 linkage (isTeaching[t][d][p] == sum <= 1)
            IntVar[][][] isTeaching = new IntVar[numTeachers][numDays][];
            for (int tIdx = 0; tIdx < numTeachers; tIdx++) {
                Teacher teacher = recResult.teachers().get(tIdx);
                for (int d = 0; d < numDays; d++) {
                    int pDay = config.getDailyPeriods(config.getDays().get(d));
                    isTeaching[tIdx][d] = new IntVar[pDay];
                    for (int p = 0; p < pDay; p++) {
                        isTeaching[tIdx][d][p] = diagModel.newBoolVar("dw_" + teacher.getCode() + "_d" + d + "_p" + p);
                        LinearExprBuilder teacherSum = LinearExpr.newBuilder();
                        for (int c = 0; c < numClasses; c++) {
                            List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                            for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                                if (allocs.get(aIdx).getTeacher().equals(teacher)) {
                                    teacherSum.add(x[c][d][p][aIdx]);
                                }
                            }
                        }
                        diagModel.addEquality(isTeaching[tIdx][d][p], teacherSum.build());
                    }
                }
            }

            Map<Integer, AssumptionDiagnosticEntry> assumptionMap = new LinkedHashMap<>();

            // H2 assumption per teacher
            if (config.isHardConstraintEnabled("H2")) {
                int baseMax = config.getH2MaxContinuousLectures();
                for (int tIdx = 0; tIdx < numTeachers; tIdx++) {
                    Teacher teacher = recResult.teachers().get(tIdx);
                    int maxCont = (teacher.getTotalWorkload() <= 30) ? baseMax : Math.max(baseMax, baseMax + 1);
                    BoolVar lit = diagModel.newBoolVar("assume_H2_" + teacher.getCode());
                    boolean addedAny = false;
                    for (int d = 0; d < numDays; d++) {
                        Day day = config.getDays().get(d);
                        int pDay = config.getDailyPeriods(day);
                        boolean hasRecess = config.isRecessEnabled(day);
                        int recessP = hasRecess ? config.getRecessAfterPeriod(day) : 0;
                        if (hasRecess && recessP > 0 && recessP < pDay) {
                            addedAny |= addConsecutiveAssumption(diagModel, isTeaching[tIdx][d], 0, recessP, maxCont, lit);
                            addedAny |= addConsecutiveAssumption(diagModel, isTeaching[tIdx][d], recessP, pDay, maxCont, lit);
                        } else {
                            addedAny |= addConsecutiveAssumption(diagModel, isTeaching[tIdx][d], 0, pDay, maxCont, lit);
                        }
                    }
                    if (addedAny) {
                        diagModel.addAssumption(lit);
                        assumptionMap.put(lit.getIndex(), new AssumptionDiagnosticEntry(
                                lit.getIndex(), "H2", "Max Continuous Lectures Per Teacher",
                                teacher.getFullName() + " (" + teacher.getCode() + ")", "TEACHER"
                        ));
                    }
                }
            }

            // H1 assumption per class
            if (config.isHardConstraintEnabled("H1")) {
                for (int c = 0; c < numClasses; c++) {
                    SchoolClass sc = recResult.classes().get(c);
                    ClassTeacherMapping ctm = recResult.classTeacherMappings().get(sc);
                    if (ctm != null && ctm.getClassTeacher() != null) {
                        Teacher ct = ctm.getClassTeacher();
                        List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                        List<Integer> ctIndices = new ArrayList<>();
                        int totalCtPeriods = 0;
                        for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                            if (allocs.get(aIdx).getTeacher().equals(ct)) {
                                ctIndices.add(aIdx);
                                totalCtPeriods += allocs.get(aIdx).getPeriodCount();
                            }
                        }
                        if (!ctIndices.isEmpty()) {
                            BoolVar lit = diagModel.newBoolVar("assume_H1_" + sc.getCanonicalName());
                            int activeDaysWithP1 = 0;
                            LinearExprBuilder p1Sum = LinearExpr.newBuilder();
                            for (int d = 0; d < numDays; d++) {
                                if (config.getDailyPeriods(config.getDays().get(d)) > 0) {
                                    activeDaysWithP1++;
                                    LinearExprBuilder dayP1 = LinearExpr.newBuilder();
                                    for (int aIdx : ctIndices) {
                                        p1Sum.add(x[c][d][0][aIdx]);
                                        dayP1.add(x[c][d][0][aIdx]);
                                    }
                                    diagModel.addLessOrEqual(dayP1.build(), 1).onlyEnforceIf(lit);
                                }
                            }
                            int targetP1 = Math.min(activeDaysWithP1, totalCtPeriods);
                            diagModel.addEquality(p1Sum.build(), targetP1).onlyEnforceIf(lit);
                            diagModel.addAssumption(lit);
                            assumptionMap.put(lit.getIndex(), new AssumptionDiagnosticEntry(
                                    lit.getIndex(), "H1", "Class Teacher First Period Allocation",
                                    sc.getDisplayName() + " (CT: " + ct.getCode() + ")", "CLASS"
                            ));
                        }
                    }
                }
            }

            // H5 global Computer Lab exclusivity assumption
            if (config.isHardConstraintEnabled("H5")) {
                int maxLab = config.getH5MaxConcurrentLabClasses();
                BoolVar lit = diagModel.newBoolVar("assume_H5_lab");
                boolean anyComp = false;
                for (int d = 0; d < numDays; d++) {
                    int pDay = config.getDailyPeriods(config.getDays().get(d));
                    for (int p = 0; p < pDay; p++) {
                        LinearExprBuilder labSum = LinearExpr.newBuilder();
                        boolean slotHasComp = false;
                        for (int c = 0; c < numClasses; c++) {
                            List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                            for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                                if (allocs.get(aIdx).isComputer()) {
                                    labSum.add(x[c][d][p][aIdx]);
                                    slotHasComp = true;
                                }
                            }
                        }
                        if (slotHasComp) {
                            anyComp = true;
                            diagModel.addLessOrEqual(labSum.build(), maxLab).onlyEnforceIf(lit);
                        }
                    }
                }
                if (anyComp) {
                    diagModel.addAssumption(lit);
                    assumptionMap.put(lit.getIndex(), new AssumptionDiagnosticEntry(
                            lit.getIndex(), "H5", "Computer Lab Exclusivity",
                            "Computer Lab (max " + maxLab + " concurrent)", "RESOURCE"
                    ));
                }
            }

            // H6 per class PE prohibited period
            if (config.isHardConstraintEnabled("H6")) {
                int prohibitedIdx = config.getH6ProhibitedPeriod() - 1;
                if (prohibitedIdx >= 0) {
                    for (int c = 0; c < numClasses; c++) {
                        SchoolClass sc = recResult.classes().get(c);
                        List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                        BoolVar lit = diagModel.newBoolVar("assume_H6_" + sc.getCanonicalName());
                        boolean added = false;
                        for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                            if (allocs.get(aIdx).isPhysicalEducation()) {
                                for (int d = 0; d < numDays; d++) {
                                    if (config.getDailyPeriods(config.getDays().get(d)) > prohibitedIdx) {
                                        diagModel.addEquality(x[c][d][prohibitedIdx][aIdx], 0).onlyEnforceIf(lit);
                                        added = true;
                                    }
                                }
                            }
                        }
                        if (added) {
                            diagModel.addAssumption(lit);
                            assumptionMap.put(lit.getIndex(), new AssumptionDiagnosticEntry(
                                    lit.getIndex(), "H6", "Physical Education Prohibited in Period " + config.getH6ProhibitedPeriod(),
                                    sc.getDisplayName(), "CLASS"
                            ));
                        }
                    }
                }
            }

            // H7 per class PE immediately after recess
            if (config.isHardConstraintEnabled("H7")) {
                for (int c = 0; c < numClasses; c++) {
                    SchoolClass sc = recResult.classes().get(c);
                    List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                    BoolVar lit = diagModel.newBoolVar("assume_H7_" + sc.getCanonicalName());
                    boolean added = false;
                    for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                        if (allocs.get(aIdx).isPhysicalEducation()) {
                            for (int d = 0; d < numDays; d++) {
                                Day day = config.getDays().get(d);
                                if (config.isRecessEnabled(day)) {
                                    int pDay = config.getDailyPeriods(day);
                                    int recessP = config.getRecessAfterPeriod(day);
                                    if (recessP > 0 && recessP < pDay) {
                                        diagModel.addEquality(x[c][d][recessP][aIdx], 0).onlyEnforceIf(lit);
                                        added = true;
                                    }
                                }
                            }
                        }
                    }
                    if (added) {
                        diagModel.addAssumption(lit);
                        assumptionMap.put(lit.getIndex(), new AssumptionDiagnosticEntry(
                                lit.getIndex(), "H7", "Physical Education Prohibited After Recess",
                                sc.getDisplayName(), "CLASS"
                        ));
                    }
                }
            }

            // H8 per class max daily activity periods
            if (config.isHardConstraintEnabled("H8")) {
                int maxAct = config.getH8MaxActivityPeriodsPerDay();
                for (int c = 0; c < numClasses; c++) {
                    SchoolClass sc = recResult.classes().get(c);
                    List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                    boolean hasAct = allocs.stream().anyMatch(TeachingAllocation::isActivity);
                    if (hasAct) {
                        BoolVar lit = diagModel.newBoolVar("assume_H8_" + sc.getCanonicalName());
                        for (int d = 0; d < numDays; d++) {
                            int pDay = config.getDailyPeriods(config.getDays().get(d));
                            LinearExprBuilder actSum = LinearExpr.newBuilder();
                            for (int p = 0; p < pDay; p++) {
                                for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                                    if (allocs.get(aIdx).isActivity()) {
                                        actSum.add(x[c][d][p][aIdx]);
                                    }
                                }
                            }
                            diagModel.addLessOrEqual(actSum.build(), maxAct).onlyEnforceIf(lit);
                        }
                        diagModel.addAssumption(lit);
                        assumptionMap.put(lit.getIndex(), new AssumptionDiagnosticEntry(
                                lit.getIndex(), "H8", "Maximum Daily Activity Periods",
                                sc.getDisplayName() + " (max " + maxAct + "/day)", "CLASS"
                        ));
                    }
                }
            }

            // H10 per class PE & Computer partition
            if (config.isHardConstraintEnabled("H10")) {
                for (int c = 0; c < numClasses; c++) {
                    SchoolClass sc = recResult.classes().get(c);
                    List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                    List<Integer> peIdx = new ArrayList<>();
                    List<Integer> compIdx = new ArrayList<>();
                    for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                        if (allocs.get(aIdx).isPhysicalEducation()) peIdx.add(aIdx);
                        if (allocs.get(aIdx).isComputer()) compIdx.add(aIdx);
                    }
                    if (!peIdx.isEmpty() && !compIdx.isEmpty()) {
                        BoolVar lit = diagModel.newBoolVar("assume_H10_" + sc.getCanonicalName());
                        for (int d = 0; d < numDays; d++) {
                            Day day = config.getDays().get(d);
                            int pDay = config.getDailyPeriods(day);
                            boolean hasRecess = config.isRecessEnabled(day);
                            int recessP = hasRecess ? config.getRecessAfterPeriod(day) : 0;
                            if (hasRecess && recessP > 0 && recessP < pDay) {
                                LinearExprBuilder preSum = LinearExpr.newBuilder();
                                LinearExprBuilder postSum = LinearExpr.newBuilder();
                                for (int p = 0; p < recessP; p++) {
                                    for (int aIdx : peIdx) preSum.add(x[c][d][p][aIdx]);
                                    for (int aIdx : compIdx) preSum.add(x[c][d][p][aIdx]);
                                }
                                for (int p = recessP; p < pDay; p++) {
                                    for (int aIdx : peIdx) postSum.add(x[c][d][p][aIdx]);
                                    for (int aIdx : compIdx) postSum.add(x[c][d][p][aIdx]);
                                }
                                diagModel.addLessOrEqual(preSum.build(), 1).onlyEnforceIf(lit);
                                diagModel.addLessOrEqual(postSum.build(), 1).onlyEnforceIf(lit);
                            } else {
                                LinearExprBuilder daySum = LinearExpr.newBuilder();
                                for (int p = 0; p < pDay; p++) {
                                    for (int aIdx : peIdx) daySum.add(x[c][d][p][aIdx]);
                                    for (int aIdx : compIdx) daySum.add(x[c][d][p][aIdx]);
                                }
                                diagModel.addLessOrEqual(daySum.build(), 1).onlyEnforceIf(lit);
                            }
                        }
                        diagModel.addAssumption(lit);
                        assumptionMap.put(lit.getIndex(), new AssumptionDiagnosticEntry(
                                lit.getIndex(), "H10", "P.E. & Computer Same-Day Partition",
                                sc.getDisplayName(), "CLASS"
                        ));
                    }
                }
            }

            // H11 per class repeated daily regular subject separated by recess
            if (config.isHardConstraintEnabled("H11")) {
                for (int c = 0; c < numClasses; c++) {
                    SchoolClass sc = recResult.classes().get(c);
                    List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                    Map<String, List<Integer>> regularMap = HardConstraintBuilder.groupRegularSubjectAllocs(allocs, config);
                    if (!regularMap.isEmpty()) {
                        BoolVar lit = diagModel.newBoolVar("assume_H11_" + sc.getCanonicalName());
                        for (List<Integer> subjIndices : regularMap.values()) {
                            for (int d = 0; d < numDays; d++) {
                                Day day = config.getDays().get(d);
                                int pDay = config.getDailyPeriods(day);
                                boolean hasRecess = config.isRecessEnabled(day);
                                int recessP = hasRecess ? config.getRecessAfterPeriod(day) : 0;
                                if (hasRecess && recessP > 0 && recessP < pDay) {
                                    LinearExprBuilder preSum = LinearExpr.newBuilder();
                                    LinearExprBuilder postSum = LinearExpr.newBuilder();
                                    for (int p = 0; p < recessP; p++) {
                                        for (int aIdx : subjIndices) preSum.add(x[c][d][p][aIdx]);
                                    }
                                    for (int p = recessP; p < pDay; p++) {
                                        for (int aIdx : subjIndices) postSum.add(x[c][d][p][aIdx]);
                                    }
                                    diagModel.addLessOrEqual(preSum.build(), 1).onlyEnforceIf(lit);
                                    diagModel.addLessOrEqual(postSum.build(), 1).onlyEnforceIf(lit);
                                } else {
                                    LinearExprBuilder daySum = LinearExpr.newBuilder();
                                    for (int p = 0; p < pDay; p++) {
                                        for (int aIdx : subjIndices) daySum.add(x[c][d][p][aIdx]);
                                    }
                                    diagModel.addLessOrEqual(daySum.build(), 1).onlyEnforceIf(lit);
                                }
                            }
                        }
                        diagModel.addAssumption(lit);
                        assumptionMap.put(lit.getIndex(), new AssumptionDiagnosticEntry(
                                lit.getIndex(), "H11", "Repeated Daily Lectures Separated by Recess",
                                sc.getDisplayName(), "CLASS"
                        ));
                    }
                }
            }

            // S7 (HARD mode) per class consecutive regular subject prohibition
            if (config.isSameSubjectConsecutiveHard()) {
                for (int c = 0; c < numClasses; c++) {
                    SchoolClass sc = recResult.classes().get(c);
                    List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                    Map<String, List<Integer>> regularMap = HardConstraintBuilder.groupRegularSubjectAllocs(allocs, config);
                    if (!regularMap.isEmpty()) {
                        BoolVar lit = diagModel.newBoolVar("assume_S7_" + sc.getCanonicalName());
                        boolean added = false;
                        for (List<Integer> subjIndices : regularMap.values()) {
                            for (int d = 0; d < numDays; d++) {
                                Day day = config.getDays().get(d);
                                int pDay = config.getDailyPeriods(day);
                                boolean hasRecess = config.isRecessEnabled(day);
                                int recessP = hasRecess ? config.getRecessAfterPeriod(day) : 0;
                                for (int p = 0; p < pDay - 1; p++) {
                                    if (hasRecess && recessP > 0 && (p + 1) == recessP) continue;
                                    LinearExprBuilder pairSum = LinearExpr.newBuilder();
                                    for (int aIdx : subjIndices) {
                                        pairSum.add(x[c][d][p][aIdx]);
                                        pairSum.add(x[c][d][p + 1][aIdx]);
                                    }
                                    diagModel.addLessOrEqual(pairSum.build(), 1).onlyEnforceIf(lit);
                                    added = true;
                                }
                            }
                        }
                        if (added) {
                            diagModel.addAssumption(lit);
                            assumptionMap.put(lit.getIndex(), new AssumptionDiagnosticEntry(
                                    lit.getIndex(), "S7", "No Consecutive Same-Subject Lectures (Hard Mode)",
                                    sc.getDisplayName(), "CLASS"
                            ));
                        }
                    }
                }
            }

            // H12 per class exact daily theory subject distribution (1-5/wk -> max 1/day, 6+/wk -> max 2/day)
            if (config.isHardConstraintEnabled("H12")) {
                for (int c = 0; c < numClasses; c++) {
                    SchoolClass sc = recResult.classes().get(c);
                    List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                    Map<String, List<Integer>> theoryMap = HardConstraintBuilder.groupRegularTheorySubjectAllocs(allocs, config);
                    if (!theoryMap.isEmpty()) {
                        BoolVar lit = diagModel.newBoolVar("assume_H12_" + sc.getCanonicalName());
                        for (List<Integer> subjIndices : theoryMap.values()) {
                            int weeklyK = 0;
                            for (int aIdx : subjIndices) weeklyK += allocs.get(aIdx).getPeriodCount();
                            if (weeklyK <= 0) continue;
                            int maxPerDay = (weeklyK <= 5) ? 1 : 2;
                            for (int d = 0; d < numDays; d++) {
                                int pDay = config.getDailyPeriods(config.getDays().get(d));
                                LinearExprBuilder daySum = LinearExpr.newBuilder();
                                for (int p = 0; p < pDay; p++) {
                                    for (int aIdx : subjIndices) daySum.add(x[c][d][p][aIdx]);
                                }
                                diagModel.addLessOrEqual(daySum.build(), maxPerDay).onlyEnforceIf(lit);
                            }
                        }
                        diagModel.addAssumption(lit);
                        assumptionMap.put(lit.getIndex(), new AssumptionDiagnosticEntry(
                                lit.getIndex(), "H12", "Exact Daily Theory Subject Distribution",
                                sc.getDisplayName(), "CLASS"
                        ));
                    }
                }
            }

            CpSolver diagSolver = new CpSolver();
            diagSolver.getParameters().setMaxTimeInSeconds(Math.max(1.0, Math.min(5.0, timeLimitSeconds)));
            diagSolver.getParameters().setNumSearchWorkers(1);
            diagSolver.getParameters().setRandomSeed(config.getRandomSeed());

            CpSolverStatus status = diagSolver.solve(diagModel);
            if (status == CpSolverStatus.INFEASIBLE) {
                List<Integer> rawCore = diagSolver.sufficientAssumptionsForInfeasibility();
                List<AssumptionDiagnosticEntry> resolved = new ArrayList<>();
                if (rawCore != null) {
                    for (Integer idx : rawCore) {
                        AssumptionDiagnosticEntry entry = assumptionMap.get(idx);
                        if (entry != null) {
                            resolved.add(entry);
                        }
                    }
                }
                String note = resolved.isEmpty()
                        ? "Infeasibility persists under mandatory structural constraints (H3 Class Capacity, H4 Teacher Availability, H9 Allotment Totals) even with optional constraints relaxed."
                        : "OR-Tools identified a sufficient unsatisfiable subset of constraints (not guaranteed minimal). Relaxing or resolving at least one item in this subset removes this specific conflict.";
                return new InfeasibilityCoreResult(true, "INFEASIBLE_CORE_EXTRACTED", resolved, note);
            }
            return new InfeasibilityCoreResult(false, status.name(), Collections.emptyList(),
                    "Assumption diagnostic solve returned " + status + " within diagnostic budget.");
        } catch (Exception e) {
            return new InfeasibilityCoreResult(false, "DIAGNOSTIC_ERROR", Collections.emptyList(),
                    "Assumption core extraction could not complete: " + e.getMessage());
        }
    }

    private static boolean addConsecutiveAssumption(CpModel model, IntVar[] dayTeaching, int startIdx, int endIdx, int maxCont, Literal lit) {
        int length = endIdx - startIdx;
        int window = maxCont + 1;
        boolean added = false;
        if (length >= window) {
            for (int s = startIdx; s <= endIdx - window; s++) {
                LinearExprBuilder windowSum = LinearExpr.newBuilder();
                for (int k = 0; k < window; k++) {
                    windowSum.add(dayTeaching[s + k]);
                }
                model.addLessOrEqual(windowSum.build(), maxCont).onlyEnforceIf(lit);
                added = true;
            }
        }
        return added;
    }

    private static Map<Integer, List<TeachingAllocation>> buildClassAllocMap(AllocationReconciler.ReconciliationResult recResult) {
        Map<Integer, List<TeachingAllocation>> classAllocMap = new HashMap<>();
        for (TeachingAllocation a : recResult.allocations()) {
            int cIdx = recResult.classes().indexOf(a.getSchoolClass());
            classAllocMap.computeIfAbsent(cIdx, k -> new ArrayList<>()).add(a);
        }
        return classAllocMap;
    }

    public static String classifyFailureStatus(CpSolverStatus status, double wallTime, int timeLimitSeconds, boolean cancelled) {
        if (cancelled || Thread.currentThread().isInterrupted()) {
            return "CANCELLED";
        }
        if (status == CpSolverStatus.INFEASIBLE) {
            return "INFEASIBLE";
        }
        if (status == CpSolverStatus.MODEL_INVALID) {
            return "MODEL_INVALID";
        }
        if (status == CpSolverStatus.UNKNOWN) {
            if (timeLimitSeconds > 0 && wallTime >= Math.max(0.5, timeLimitSeconds * 0.85)) {
                return "TIMEOUT";
            }
            return "UNKNOWN";
        }
        return status != null ? status.name() : "UNKNOWN";
    }

    private static Double evaluateBuiltObjective(CpModel model, CpSolver solver) {
        try {
            var protoObj = model.model().getObjective();
            var sol = solver.response();
            if (sol.getSolutionCount() <= 0) {
                return null;
            }
            double sum = protoObj.getOffset();
            for (int i = 0; i < protoObj.getVarsCount(); i++) {
                int varIdx = protoObj.getVars(i);
                long coeff = protoObj.getCoeffs(i);
                if (varIdx >= 0 && varIdx < sol.getSolutionCount()) {
                    sum += coeff * sol.getSolution(varIdx);
                }
            }
            double factor = protoObj.getScalingFactor();
            if (factor != 0.0) {
                sum *= factor;
            }
            return Double.isFinite(sum) ? sum : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static double safeWallTime(CpSolver solver, double fallback) {
        try {
            double wt = solver.wallTime();
            return Double.isFinite(wt) && wt >= 0 ? wt : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    private static long safeConflicts(CpSolver solver) {
        try {
            return Math.max(0L, solver.numConflicts());
        } catch (Exception e) {
            return 0L;
        }
    }

    private static long safeBranches(CpSolver solver) {
        try {
            return Math.max(0L, solver.numBranches());
        } catch (Exception e) {
            return 0L;
        }
    }

    private static String safeModelValidate(CpModel model) {
        try {
            String msg = model.validate();
            return (msg != null && !msg.isBlank()) ? msg : null;
        } catch (Exception e) {
            return e.getMessage();
        }
    }

    private static double currentMemoryMb() {
        Runtime rt = Runtime.getRuntime();
        return (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0);
    }
}
