# Scheduling Intelligence & Solver Diagnostics — Architecture Audit

**Document Scope:** Phase 0 Architecture Audit — Part C (Solver Diagnostics, Validation, and Analytics) & Intelligence-Scoped Architecture/Dependencies (Part D)  
**Target Repository:** SIES Timetable Generator (`smart_editor_architecture_audit`)  
**Audit Mode:** Read-only source inspection (no source code, solver rules, H1–H10, or S1–S6 modified)

> **Evidence Classification Key**
> - **[CONFIRMED]**: Directly observed in repository source files, configuration, or tests.
> - **[ASSUMPTION]**: Analytical expectation or operational requirement inferred where existing code is silent.
> - **[RECOMMENDATION]**: Proposed implementation design built strictly on observed codebase primitives.

---

## 1. Executive Summary

**[CONFIRMED]** The backend possesses strong foundational verification primitives (`InputValidator`, `ScheduleValidator`, `AllocationReconciler`, and `CpSatTimetableSolver.SolverProfiling`), **yet most of their diagnostic richness never reaches the UI or HTTP API**:
1. **Solver infeasibility is opaque**: When Phase 1 fails (`satStatus != OPTIMAL && satStatus != FEASIBLE`), `CpSatTimetableSolver` throws a single string `"Phase 1 satisfaction solve failed. Status: " + satStatus` (`CpSatTimetableSolver.java:113`), without OR-Tools assumption tracking, response stats, or bottleneck explanation. Moreover, **`GenerateTimetableView.tsx` does not render a failure banner when `solverStatus?.status === 'FAILED'`**.
2. **`SolverProfiling`, `InputValidator` checks, and `ReconciliationReport` discrepancies are dropped**: `CpSatTimetableSolver.SolverProfiling` is omitted from `TimetableService.GenerationResult`; `InputValidator` and `ReconciliationReport` records are written only to CSV files on disk (`output/input_validation_report.csv`, `output/reconciliation_discrepancies.csv`) and are not exposed over HTTP.
3. **Half of the soft objectives (S3, S5, S6) are unimplemented stubs**: `SoftConstraintBuilder.java` reads weights `wS3`, `wS5`, `wS6` (lines 30, 32, 33) and never uses them; `ScheduleValidator.java` stubs S3, S5, and S6 with `violationCount = 0, penaltyScore = 0` (`lines 622-629, 671-687`). Furthermore, S3/S5/S6 names and definitions in `sample-constraints.csv` / `docs/CONSTRAINTS.md` diverge from those in `TimetableHttpServer.buildConstraintsDto`, `SchoolSetupView.DEFAULT_CONSTRAINTS`, and `ScheduleValidator.java`.
4. **Post-solve workload, distribution, free-period, and balance analytics do not exist**: Aside from S1, S2, and S4 penalty counts, there are no endpoints or services computing per-teacher daily load arrays, idle gaps, free-teacher slot availability, subject-by-day matrices, or class cognitive balance scores.

---

## 2. Part C: Audit of Existing Diagnostics, Validation & Analytics (Source-Verified)

### 2.1 How Generation Failures Are Currently Reported

- **[CONFIRMED]** **Pre-solve Manual Model Validation (`ManualTimetableModel.validate()`, `ManualTimetableModel.java:548-656`)**:
  - Produces `ValidationReport(isValid, errors, warnings, notices, totalAvailablePeriods, weeklyRequiredPeriods, totalClasses, totalProfessors, totalSubjects)`.
  - Exposed via `GET /api/setup/model`, `POST /api/setup/model`, `POST /api/setup/reset`, and `GET|POST /api/setup/validate`.
  - Displayed in `GenerateTimetableView.tsx` (lines 349–432), `CommandCenterView.tsx` (lines 234–318), and Swing `ReviewSummaryPanel.java` (lines 289–311).
- **[CONFIRMED]** **Service-Layer Generation Pipeline (`TimetableService.generate`, `TimetableService.java:170-346`)**:
  - Runs `InputValidator.validate(recResult, config)` (lines 201, 287) and writes `output/input_validation_report.csv`.
  - If `failedAxioms > 0`, returns `GenerationResult(false, "Pre-solve input validation failed. Check input_validation_report.csv.", ...)` (line 206) or `"Pre-solve feasibility check failed. Check input_validation_report.csv."` (line 292) — **discarding the structured `List<ValidationCheckResult>`**!
  - Calls `CpSatTimetableSolver.solve(recResult, config)`. If `IllegalStateException` or any `Exception` is thrown, `catch (Exception e)` (`lines 255-259, 341-345`) returns `GenerationResult(false, "Timetable generation failed: " + errorMsg, ...)` with all `recResult`, `config`, and intermediate details set to `null`.
- **[CONFIRMED]** **HTTP & UI Surfacing (`TimetableHttpServer.SolveStartHandler`, `TimetableHttpServer.java:533-544`)**:
  - Copies `result.errorMessage()` into `SolverJobStatus.message` and `SolverJobStatus.error` (`status = "FAILED"`, `percent = 100`).
  - **UI Defect**: `GenerateTimetableView.tsx` polls `solverStatus` (`lines 79-95`) and checks `status === 'FAILED'`, **but has no JSX block rendering `solverStatus?.status === 'FAILED'` or `solverStatus.error`** (`lines 437-621` only render `isSolving` and `isCompleted`)! Similarly, `TimetableStudioView.tsx` renders only `isSolving` (`lines 589-610`). In the web app, an asynchronous solver failure fails silently without an inline failure explanation card. (Only Swing `ReviewSummaryPanel.onGenerationComplete`, `lines 368-377`, shows a `JOptionPane` error dialog.)

### 2.2 Whether the Solver Exposes Infeasibility Information

- **[CONFIRMED]** **No infeasibility diagnostics are exposed by `CpSatTimetableSolver.java`**:
  - Line 112–114:
    ```java
    if (satStatus != CpSolverStatus.OPTIMAL && satStatus != CpSolverStatus.FEASIBLE) {
        throw new IllegalStateException("Phase 1 satisfaction solve failed. Status: " + satStatus);
    }
    ```
  - **Available in OR-Tools (`ortools-java 9.11.4210`), currently unused**:
    - `CpSolverStatus` values (`INFEASIBLE`, `MODEL_INVALID`, `UNKNOWN` timeout) are flattened into a string without distinguishing timeout vs true mathematical infeasibility vs invalid model.
    - `satSolver.responseStats()`, `satSolver.wallTime()`, `satSolver.numConflicts()`, `satSolver.numBranches()` are not captured.
    - Assumption-based unsat core extraction (`CpModel.addAssumption` + `CpSolver.sufficientAssumptionsForInfeasibility()`) is **not implemented** anywhere in `HardConstraintBuilder` or `CpSatTimetableSolver`.
  - **Discarded Solver Telemetry**:
    - `CpSatTimetableSolver.SolverResult` captures `SolverProfiling` (build times, Phase 1/2 solve durations, variable count, constraint count, heap MB, Phase 1 & Phase 2 `CpSolverStatus`), **yet `TimetableService.GenerationResult` omits `SolverResult.profiling()`, `status`, `objectiveValue`, `totalVariables`, and `totalConstraints`**.
  - **Minor Health Version Drift**:
    - `TimetableHttpServer.HealthHandler` (`line 207`) hardcodes `"version": "9.8.3296"`, whereas `pom.xml:19` uses `ortools-java` `9.11.4210`.

### 2.3 How H1–H10 Hard Constraints Are Evaluated

**[CONFIRMED]** Evaluated in two independent locations:
1. **CP-SAT Encoding (`HardConstraintBuilder.applyHardConstraints`, `HardConstraintBuilder.java:18-330`)**: Enforces H1–H10 mathematically as linear boolean constraints on `x[c][d][p][aIdx]`.
2. **Post-Solve / Post-Edit Independent Audit (`ScheduleValidator.validate`, `ScheduleValidator.java:100-526`)**: Evaluates a `Schedule` object and emits `ConstraintCheck` summaries + `ViolationDetail` records.

| Rule | Description in Code | Mandatory / Toggleable | Specific Confirmed Nuances |
| :--- | :--- | :--- | :--- |
| **H1** | Class Teacher Period 1 | Toggleable (`H1`) | Checks `actualP1 == min(activeDaysWithP1, totalCtAllocInClass)`. (`ScheduleValidator.java:231-275`, `HardConstraintBuilder.java:137-176`) |
| **H2** | Max Continuous Lectures | Toggleable (`H2`, `h2MaxContinuousLectures`) | Partitioned across recess; **silently grants `+1` consecutive period (`Math.max(baseMax, baseMax + 1)`) when `t.getTotalWorkload() > 30`** (`HardConstraintBuilder.java:112`, `ScheduleValidator.java:287`). |
| **H3** | Single Assignment Per Class Slot | **Mandatory (Locked)** | Checks total count, per-class count, and empty slots when `classExpectedPeriods >= totalWeeklyPeriods`. (`ScheduleValidator.java:102-155`) |
| **H4** | Single Class Per Teacher Slot | **Mandatory (Locked)** | Checks `tAssigns.size() > 1` at every `(Teacher, Day, Period)` slot. (`ScheduleValidator.java:191-226`) |
| **H5** | Computer Lab Exclusivity | Toggleable (`H5`, `h5MaxConcurrentLabClasses`) | **Filters by `ScheduleAssignment::isComputer` (`COMPUTER`/`COMP`), ignoring `Subject.isRequiresLab()`** (`HardConstraintBuilder.java:190`, `ScheduleValidator.java:327`). |
| **H6** | PE Prohibited Period | Toggleable (`H6`, `h6ProhibitedPeriod`) | Checks `sa.isPhysicalEducation() && sa.getPeriodIndex() == prohibitedP`. (`ScheduleValidator.java:359-383`) |
| **H7** | PE Prohibited After Recess | Toggleable (`H7`) | Checks `sa.isPhysicalEducation() && sa.getPeriodIndex() == recessP + 1` on recess-enabled days. (`ScheduleValidator.java:388-416`) |
| **H8** | Max Daily Activity Periods | Toggleable (`H8`, `h8MaxActivityPeriodsPerDay`) | Sums `ScheduleAssignment::isActivity` per class/day <= `maxAct`. (`ScheduleValidator.java:421-458`) |
| **H9** | Exact Granular Allotment Fulfillment | **Mandatory (Locked)** | Matches `a.allocation().equals(alloc)` (`TeachingAllocation.id`) == `alloc.getPeriodCount()`. **Throws NPE if `allocation == null`**. (`ScheduleValidator.java:159-186`) |
| **H10** | PE & Computer Same-Day Partition | Toggleable (`H10`) | When both PE & Computer appear on day `d` for class `c`, enforces pre-recess / post-recess split (and forbids both on non-recess days). (`ScheduleValidator.java:463-526`) |

### 2.4 How S1–S6 Soft Objectives Are Evaluated

**[CONFIRMED]** There is a **major confirmed gap and specification divergence** across `SoftConstraintBuilder.java`, `ScheduleValidator.java`, `TimetableHttpServer.java` / `SchoolSetupView.tsx`, and `sample-constraints.csv` / `docs/CONSTRAINTS.md`:

| ID | `sample-constraints.csv` & `docs/CONSTRAINTS.md` | UI (`TimetableHttpServer.buildConstraintsDto` & `SchoolSetupView.DEFAULT_CONSTRAINTS`) | Solver (`SoftConstraintBuilder.java`) | Validator (`ScheduleValidator.java`) |
| :--- | :--- | :--- | :--- | :--- |
| **S1** | Subject Distribution Across Week | Even Weekly Subject Distribution | **Implemented** (`lines 47-72`): penalizes `excess > targetMax` (`1` if `k<=numDays`, else `2`) | **Implemented** (`lines 532-572`): exact match; emits `ViolationDetail` per excess day. |
| **S2** | Non-Consecutive Days for 2-Period Subjects | Non-Consecutive Days for 2-Period Subjects | **Implemented with formulation quirk** (`lines 77-105`): `dSum >= hasDay[d]` (`line 91`) permits `hasDay[d]=0` even when `dSum >= 1` | **Implemented** (`lines 575-620`): accurately detects adjacent days in `dayMap`; emits `ViolationDetail`. |
| **S3** | Spacing Between Repeated Subject Lectures | **Core Subjects Morning Placement** | **NOT IMPLEMENTED** (`wS3` read on line 30, unused) | **STUBBED** (`lines 622-629`): always `0` violations, `0` penalty (`"Advisory soft preference"`). |
| **S4** | Teacher Daily Workload Balance | Teacher Daily Workload Balance | **Implemented** (`lines 110-141`): `abs(tDayLoad - round(weeklyLoad/numDays))` for `weeklyLoad > numDays` | **Implemented** (`lines 632-669`): sums all `dev`, **but only emits `ViolationDetail` for `dev >= 2`**. |
| **S5** | Teacher Idle Gap Minimization | **Preferred Teacher Time Window** (desc mentions idle gaps) | **NOT IMPLEMENTED** (`wS5` read on line 32, unused) | **STUBBED** (`lines 671-678`): always `0` violations, `0` penalty. |
| **S6** | Class Academic Variety and Sequencing | **Activity Subject Afternoon Placement** | **NOT IMPLEMENTED** (`wS6` read on line 33, unused) | **STUBBED** (`lines 680-687`): always `0` violations, `0` penalty. |

- **[CONFIRMED]** **Quality Index Formula (`ScheduleValidator.java:689`)**:
  ```java
  double qualityIndex = (totalHardViolations == 0) ? Math.max(50.0, 100.0 - (totalSoftPenalty / 500.0)) : 0.0;
  ```
  - Only `S1`, `S2`, and `S4` contribute to `totalSoftPenalty`.

### 2.5 Whether Individual Constraint Violations Can Be Identified

- **[CONFIRMED]** **Yes, for H1–H10, S1, S2, and S4 (`dev >= 2`)**:
  - `ScheduleValidator.ViolationDetail` (`ScheduleValidator.java:21-54`) records exact `constraintId`, `constraintName`, `severity`, `day`, `period`, `className`, `teacher`, `subject`, `resource`, `conflictingAssignments`, `reason`, and `penaltyScore`.
  - Exposed via `GET /api/schedule/validation`, `POST /api/schedule/edit/validate`, `output/validation_report.csv`, Swing `ValidationReportDialog`, and React `TimetableStudioView` (`diagnostics` tab).
- **[CONFIRMED]** **Limitations in Identification**:
  - S3, S5, and S6 never produce `ViolationDetail` records.
  - S4 hides single-period deviations (`dev == 1`) from `violations`, even though they add `1 * wS4` to `totalSoftPenalty`.
  - **Studio Navigation Bug (`TimetableStudioView.tsx:250-272 & 840-842`)**: Clicking a violation row sets `highlightedCell = { day, periodIndex }`, but `isHighlighted` (`line 840-842`) only checks `day`, highlighting the entire day row rather than the specific period cell. Moreover, `handleNavigateToViolation` passes `v.className` (which can be `"V/A, V/B"` on H4/H5) and `v.teacher` (`"Teacher AAK (AAK)"`) raw into `setSelectedClass` / `setSelectedTeacher`, failing to match dropdown options.

### 2.6 How Teacher Workloads Are Calculated

- **[CONFIRMED]** **Pre-Solve Weekly Totals**:
  - `ManualTimetableModel.ProfessorEntry.calculateTotalWorkload()` (`ManualTimetableModel.java:1177-1183`) sums `targetClasses.size() * weeklyLectures`.
  - `ManualTimetableModel.validate()` (`lines 619-628`) flags `workload > totalAvailable` as `error` and `workload >= 33` as `warning`.
  - `InputValidator.validate()` (`lines 107-145`) re-checks `recResult.allocations()` totals per teacher (`FAIL` if `> totalWeeklySlots`, `WARNING` if `>= 33`).
- **[CONFIRMED]** **Post-Solve Workload Analytics**:
  - `ScheduleValidator` computes `dLoad = schedule.getAssignmentsForTeacherAndDay(t, d).size()` transiently inside the S4 loop (`line 642-643`) and discards it.
  - `ScheduleSummaryHandler` (`TimetableHttpServer.java:619-628`) returns only static `{ code, name, totalWorkload, isFreeTeacher }`.
  - **Missing**: Daily load array per teacher (`Mon..Sat`), peak day vs min day, daily variance/std-dev, consecutive lecture runs (`1`, `2`, `3` continuous), idle gaps between first and last lecture, morning vs afternoon lecture split, and substitution/free-teacher coverage capacity.

### 2.7 Whether Subject Distribution and Free Periods Can Be Analysed

- **[CONFIRMED]** **Subject Distribution**:
  - Internally checked only for S1 (daily counts > `targetMax`) and S2 (2-period adjacent days). No full `Class × Subject × Day` count matrix, gap spacing report, or morning-vs-afternoon distribution summary is computed or returned.
- **[CONFIRMED]** **Free Periods**:
  - `TimetableService.getTeacherGrid` (`lines 489-530`) and `TeacherTimetableCsvExporter` label unscheduled slots as `"FREE"`, and `getClassGrid` labels spare slots `"---"` (`isFree = true`).
  - `ManualTimetableModel.validate()` (`line 585`) computes total class spare slots (`totalAvailable - weeklyRequired`).
  - **Missing**: No API or service summarizes free periods per teacher, free periods by `(day, period)` across the faculty (crucial for substitution planning), idle gap counts (free periods *between* first and last teaching slot vs leading/trailing free periods), or where class spare slots fall.

### 2.8 Whether Timetable Imbalances Can Be Detected

- **[CONFIRMED]** **Only partially**:
  - S1 flags excess lectures of the same subject on one day.
  - S4 flags teacher daily load imbalance (`dev >= 2`).
  - **Missing**: Detection of consecutive heavy core-academic runs (e.g., 4+ Math/Science/English in a row without an activity/language break — defined in `CONSTRAINTS.md` as S6 but unimplemented), clustering of activities on one day (up to `H8` limit), morning-vs-afternoon skew per class or teacher, Saturday overload/underload relative to daily period count, and peak-period teacher scarcity (slots where almost all teachers are busy).

### 2.9 Whether Existing APIs Expose Sufficient Diagnostic Information

- **[CONFIRMED]** **No.** Comparison of existing vs missing diagnostics:
  - **Currently Exposed**: `/api/schedule/summary` (overall counts, `qualityIndex`, `totalHardViolations`, `totalSoftPenalty`, `solveTimeSeconds`, flat teacher `totalWorkload`), `/api/schedule/validation` (`checks` + `violations`), `/api/setup/validate` (`errors`, `warnings`, `notices`, entity counts).
  - **Currently Unexposed**:
    1. `InputValidator.ValidationCheckResult` list (written only to `output/input_validation_report.csv`).
    2. `ReconciliationReport.DiscrepancyItem` list (written only to `output/reconciliation_discrepancies.csv`).
    3. `CpSatTimetableSolver.SolverProfiling` telemetry (discarded by `TimetableService.GenerationResult`).
    4. Structured solver failure diagnostics / infeasibility explanations.
    5. Per-teacher, per-class, and per-subject post-solve analytics.

---

## 3. Evaluation of Proposed Scheduling Intelligence Improvements (Part C)

> **Constraint Preservation Note:** Per project rules (*"Do not modify the solver. Do not modify H1–H10 or S1–S6."*), diagnostic explanations and analytics services must **observe, analyze, and explain** the existing solver inputs, constraints, and schedules — **without altering CP-SAT decision logic or changing H1–H10 / S1–S6 scoring rules**.

### 3.1 Human-Readable Solver Failure Explanations
- **Available Today**: `ManualTimetableModel.validate()` errors; `InputValidator` CSV checks (not returned in API); raw `CpSolverStatus` exception message (`"Phase 1 satisfaction solve failed. Status: " + satStatus`).
- **Requires Additional Implementation**:
  - Expose structured `InputValidator` checks and `ReconciliationReport` discrepancies in `GenerationResult`, `SolverJobStatus`, and `GET /api/solve/diagnostics`.
  - Build a **Pre-Solve & Post-Failure Bottleneck Analyzer (`SolverDiagnosticsService`)** (read-only Java analyzer run when pre-solve fails or *only after* Phase 1 returns `INFEASIBLE` / `UNKNOWN` / `MODEL_INVALID` — zero modification to `CpSatTimetableSolver`'s solving path!):
    - Distinguishes **Model Invalid**, **Timeout (`UNKNOWN`)**, and **Mathematical Infeasibility (`INFEASIBLE`)**.
    - Audits **combinatorial bottlenecks** directly from `ReconciliationResult` + `SchoolConfig`:
      - *Period 1 Class Teacher contention (H1)*: e.g., same teacher designated Class Teacher for >1 class (already checked in `ManualTimetableModel`, cross-check against `allocations`), or Period 1 PE conflict if H6 enabled and CT teaches only PE!
      - *Lab / PE capacity pressure (H5, H6, H7, H10)*: e.g., total `COMPUTER` demand vs `usableSlots * maxLab`, or PE demand vs `(totalWeeklySlots - prohibitedSlots)` when H6/H7/H10 restrict eligible periods per day.
      - *Teacher availability tightness (H2, H4)*: e.g., teacher total load vs max teachable periods per day given `H2` continuous limit (`floor` / pigeonhole bound: with `maxCont=2` and recess after P4 in an 8-period day, max lectures/day for a teacher is `6` unless recess splits evenly, or `4` if `maxCont=2` without recess!).
      - *Shadow relaxation probe (optional on failure)*: Run a diagnostic-only copy with toggleable rules (`H1, H2, H5, H6, H7, H8, H10`) relaxed one-by-one or penalized in a diagnostic model to pinpoint *which rule interaction* caused infeasibility, producing actionable human explanations (e.g., *"Disabling H10 or increasing H5 lab capacity from 1 to 2 makes the schedule feasible"*).
  - Render a dedicated **Failure Diagnostics Card** in `GenerateTimetableView.tsx` (fixing the missing `FAILED` UI state) and `TimetableStudioView.tsx`.

### 3.2 Constraint Violation Explanations
- **Available Today**: `ScheduleValidator.ViolationDetail` with `constraintId`, `day`, `period`, `className`, `teacher`, `subject`, `conflictingAssignments`, `reason`.
- **Requires Additional Implementation**:
  - Enrich `ViolationDetail` (or wrap in `ExplainedViolationDto`) with:
    - Exact canonical `classIds: string[]` and `teacherCodes: string[]` and `periodIndex: number` so clicking a violation navigates accurately (fixing the whole-row highlight bug and `"Teacher X (X)"` mismatch in `TimetableStudioView.tsx`).
    - **Plain-English Context & Remediation Hints**: Explain *why* the rule fired (including hidden config rules like H2's `>30` workload +1 continuous bonus!) and link directly to either the Studio editor (post-solve) or Rules/Setup tab (pre-solve).

### 3.3 Soft-Objective Penalty Explanations
- **Available Today**: Total penalty score per check (`S1, S2, S4`) and `ViolationDetail`s for S1, S2, and S4 (`dev >= 2`).
- **Requires Additional Implementation**:
  - Surface S4 `dev == 1` contributions in an expandable breakdown so `sum(item penalties) == check.penaltyScore` reconciles 100% (currently `dev == 1` adds to `s4Penalty` without appearing in `violations`).
  - Surface a **Quality Score Waterfall** explaining `overallQualityIndex = max(50.0, 100.0 - totalSoftPenalty / 500.0)`: e.g., *"Base 100.0 − 1.6 (S1: 800 pts) − 0.48 (S2: 240 pts) − 1.28 (S4: 640 pts) = 96.64 / 100"*.
  - **[CONFIRMED RISK / DISCREPANCY TO ADDRESS]**: Explicitly annotate in the UI and analytics layer that **S3, S5, and S6 are currently configured weights in UI/YAML but not scored in `SoftConstraintBuilder` or `ScheduleValidator`** — compute S3/S5/S6 *advisory* diagnostics in `ScheduleAnalyticsService` separately so users get full visibility into morning placement, teacher idle gaps, and academic variety without altering S1–S6 validator behavior.

### 3.4 Teacher Workload Analytics
- **Available Today**: Static weekly `totalWorkload`, `isFreeTeacher` flag, `totalBundles`.
- **Requires Additional Implementation** (`ScheduleAnalyticsService.analyzeTeachers(schedule, recResult, config)`):
  - Per-teacher weekly & daily metrics computed deterministically from `Schedule`:
    - `dailyLoads: Map<Day, int>` (Mon–Sat counts), `minDailyLoad`, `maxDailyLoad`, `meanDailyLoad`, `stdDevDailyLoad`.
    - `idleGapsPerDay: Map<Day, int>` and `totalWeeklyIdleGaps` (unassigned periods strictly between a teacher's first and last class on each day).
    - `maxConsecutiveRun`, `continuousBlocks` (`>= 2` back-to-back periods), `singlePeriodDays` (days with only 1 lecture).
    - `morningPeriods` (pre-recess) vs `afternoonPeriods` (post-recess) ratio.
    - `distinctClassesCount`, `distinctSubjectsCount`, `utilizationPercent` (`assigned / totalWeeklySlots`).
  - Highlight workload outliers (e.g., `>= 33` periods/wk, high daily variance, `>= 3` idle gaps/wk).

### 3.5 Subject Distribution Analytics
- **Available Today**: S1 daily excess counts and S2 consecutive-day pairs for 2-period subjects.
- **Requires Additional Implementation** (`ScheduleAnalyticsService.analyzeSubjectDistribution(...)`):
  - Per-class × per-subject matrix (`Map<Day, List<Integer>> periodsScheduled`):
    - Same-day clustering count (`daysWithMultiplePeriods`).
    - Average & minimum day-spacing (`minDayGap`) between sessions.
    - Morning vs afternoon placement ratio per subject (especially Core Academic vs Activity/Lab).
    - School-wide subject heatmap (e.g., which periods host `MATHS`, `SCIENCE`, `COMPUTER`, `P.E`).

### 3.6 Free-Period Analysis
- **Available Today**: `"FREE"` cell markers in `getTeacherGrid`, spare period count in `ManualTimetableModel.validate()`.
- **Requires Additional Implementation** (`ScheduleAnalyticsService.analyzeFreePeriods(...)`):
  - **Slot-Level Substitution Coverage Matrix**: For every `(Day, Period)` across the week, list all free teachers (`allTeachers - busyTeachersAtSlot`), separated into `designatedFreeTeachers` (`isFreeTeacher == true` or `ClassTeacherMapping.freeTeachers`) and `regularFreeTeachers`, plus remaining `H2`-safe substitute capacity (teachers who wouldn't exceed `maxCont` if covering that slot!).
  - **Teacher Idle-Gap vs Edge-Free Breakdown**: Distinguish *internal idle gaps* (wasted waiting time between classes) from *edge free periods* (arriving after P1 or finishing early).
  - **Class Spare-Slot Distribution**: Where any class spare slots (`totalAvailable > weeklyRequired`) land across the week.

### 3.7 Class Timetable Balance Analysis
- **Available Today**: Total scheduled count per class (`48`), class-level S1/S2 violations.
- **Requires Additional Implementation** (`ScheduleAnalyticsService.analyzeClassBalance(...)`):
  - Per-class × per-day cognitive profile:
    - Count of `CORE_ACADEMIC`, `ACTIVITY`, `LAB`, `SPECIAL_CURRICULAR` periods per day.
    - Maximum consecutive `CORE_ACADEMIC` streak per day (detecting >3 heavy academic periods in a row).
    - Pre-recess vs post-recess core/activity mix.
    - Daily variety index (unique subjects / total periods per day).
    - Saturday balance comparison (if Saturday is active with 4 or 8 periods).

### 3.8 Scheduling Recommendations
- **Available Today**: Pre-solve deep-link buttons in `GenerateTimetableView.tsx` (`"Fix in School Setup"`, `"Fix in Timetable Rules"`, lines 383–412) based on simple string matching (`includes('teacher')`, `includes('recess')`).
- **Requires Additional Implementation** (`RecommendationEngine` in `ScheduleAnalyticsService`):
  - **Pre-solve recommendations** (from `InputValidator` + bottleneck analyzer):
    - e.g., *"Lab utilization is 100% (48/48 slots); consider enabling H5=2 or reducing Computer periods if solver times out."*
    - e.g., *"Class Teacher SL for V/D has 0 teaching periods in V/D (DATA_DEFECT); assign at least 1 period in V/D if H1 coverage is desired."*
  - **Post-solve actionable recommendations** (linking directly to Editor Smart Suggestions!):
    - Top workload/gap/distribution improvements ranked by impact: e.g., *"Teacher RI has 2 idle gaps on Tuesday (P2, P5); swapping V/B English (Tue P4) with Wed P2 reduces gaps from 2 to 0 with 0 hard violations."*
    - Verified via `ScheduleValidator` before presenting!

### 3.9 Explainable Timetable Decisions
- **Available Today**: Raw `AllocationReconciler` CSVs, `ConstraintSpec` CSV metadata, and post-solve `ConstraintCheck` pass/fail rows.
- **Requires Additional Implementation**:
  - **Slot Placement Explainer (`GET /api/analytics/explain-slot?classId=...&day=...&period=...`)**:
    - Given any scheduled slot `(c, d, p)`, explain *why* it sits there and *which rules constrain moving it*:
      - e.g., *"Placed in Period 1 because Teacher TP is designated Class Teacher for X/C (H1 active)."*
      - e.g., *"Cannot move to Period 1 or Period 5 because Subject is P.E. (H6 & H7 active)."*
      - e.g., *"Constrained by Computer Lab capacity (1/1 lab used at Wed P3, H5 active)."*
      - e.g., *"Alternative valid slots for this lecture: Tue P6 (+0.2 quality), Thu P3 (-0.1 quality)."*
  - **Solver Run Summary**: Expose `SolverProfiling` (`Phase 1 duration`, `Phase 2 duration`, `totalVariables`, `totalConstraints`, `Phase 1/2 CpSolverStatus`, `objectiveValue`) in `GET /api/schedule/summary` and `GenerateTimetableView` Results KPIs (currently `GenerateTimetableView` hardcodes `0` Violations / `0` Clashes / `100%` Quotas visually on lines 592–612 instead of reading live `validationResult` and `profiling`!).

---

## 4. Intelligence Architecture & Dependency Alignment (Part D)

### 4.1 Frontend Components to Extend
- **[RECOMMENDATION]** **`frontend/src/views/GenerateTimetableView.tsx`**:
  - Add **Solver Failure Diagnostics Panel** when `solverStatus?.status === 'FAILED'` (displaying structured `InputValidator` failures, `ReconciliationReport` defects, and bottleneck explanations).
  - Replace hardcoded result KPIs (`0`, `0`, `100%` at `lines 590-617`) with live values from `scheduleSummary` + `SolverProfiling` (`phase1SolveSeconds`, `phase2SolveSeconds`, `totalVariables`, `totalConstraints`).
- **[RECOMMENDATION]** **`frontend/src/views/TimetableStudioView.tsx`**:
  - Fix `isHighlighted` (`lines 840-842`) to match both `day` and `periodIndex`, and parse canonical `classId` / `teacherCode` in `handleNavigateToViolation` (`lines 250-257`).
  - Extend the `diagnostics` sub-tab (or add an `Analytics & Intelligence` sub-tab alongside `Schedule Matrix` and `Rule Verification`) using pure CSS/SVG charts (horizontal stacked bars, workload distribution heatmaps, substitution coverage grid) consistent with `tokens.css` and `studio.css`.
  - Add a `"Why here?"` inspector action on any slot calling `/api/analytics/explain-slot`.

### 4.2 Java Services & Models to Extend / Introduce
- **[RECOMMENDATION]** **`TimetableService.GenerationResult` (`TimetableService.java:39-62`)**:
  - Extend record (with backward-compatible constructor overload) to retain `CpSatTimetableSolver.SolverProfiling`, `CpSolverStatus`, `List<InputValidator.ValidationCheckResult>`, and `SolverFailureReport` (when failed).
- **[RECOMMENDATION]** **New `com.sies.timetable.analytics` / `service` classes**:
  - `ScheduleAnalyticsService`: Pure read-only analysis over `(Schedule, ReconciliationResult, SchoolConfig, ScheduleValidationResult)` producing `TeacherWorkloadReport`, `SubjectDistributionReport`, `FreePeriodAnalysis`, `ClassBalanceReport`, `SlotExplanation`, and `SchedulingRecommendations`.
  - `SolverDiagnosticsService`: Read-only pre-solve & post-failure bottleneck analysis + non-invasive diagnostic reporting.
- **[CONFIRMED]** **No edits to `HardConstraintBuilder`, `SoftConstraintBuilder`, or `ScheduleValidator` H1–H10/S1–S6 rules**: All new analytics and explanations wrap and read existing models/results without mutating constraint semantics.

### 4.3 API Endpoints to Modify or Create

| Endpoint | Status | Purpose |
| :--- | :--- | :--- |
| `GET /api/solve/status` | **Modify (Additive)** | Include structured `failureDiagnostics` (`category`, `failedInputChecks`, `bottlenecks`, `suggestedFixes`) when `status === 'FAILED'`, plus `profiling` when `COMPLETED`. |
| `GET /api/schedule/summary` | **Modify (Additive)** | Include `solverProfiling`, `reconciliationSummary` (`discrepancyCount`), and quality breakdown (`penaltyByRule`). |
| `GET /api/schedule/validation` | **Modify (Additive)** | Include normalized `classIds`, `teacherCodes`, `periodIndex` on violations, plus `qualityBreakdown` and explicit annotation of active vs advisory soft rules. |
| `GET /api/analytics/overview` | **New** | Combined teacher workload metrics, free-period summary, class balance summary, and top recommendations. |
| `GET /api/analytics/teachers` | **New** | Per-teacher daily load matrix, idle gaps, consecutive streaks, morning/afternoon ratio. |
| `GET /api/analytics/free-periods` | **New** | `(Day, Period)` free-teacher substitution availability matrix + `H2`-safe substitute eligibility. |
| `GET /api/analytics/subjects` | **New** | Class × Subject × Day distribution, spacing, and clustering analytics. |
| `GET /api/analytics/classes` | **New** | Per-class daily core/activity/lab composition, consecutive core streaks, and spare slots. |
| `GET /api/analytics/explain-slot` | **New** | Explainable constraint pins and valid alternative positions for a specific `(classId, day, period)`. |
| `GET /api/solve/diagnostics` | **New** | Detailed `InputValidator` checks, `ReconciliationReport` discrepancies, and pre-solve/post-failure bottleneck report. |

### 4.4 Dependencies & Technical Risks
- **[CONFIRMED]** **Zero new dependencies needed**: Java Streams/collections handle `26 classes × 48 slots = 1,248` items in single-digit milliseconds; React + SVG/CSS handles all bars, heatmaps, and distribution cards without Chart.js/Recharts/D3.
- **[CONFIRMED] Risk — S3/S5/S6 Documentation vs Code Drift**: Users see `S3` ("Core Subjects Morning Placement"), `S5` ("Preferred Teacher Time Window"), and `S6` ("Activity Subject Afternoon Placement") sliders in `TimetableRulesView.tsx`, yet `SoftConstraintBuilder` ignores them and `ScheduleValidator` reports `0` penalty. Intelligence analytics MUST clearly label solver-enforced (`S1, S2, S4`) vs advisory/unscored (`S3, S5, S6`) metrics so administrators are not misled by `0` penalty rows.
- **[CONFIRMED] Risk — `CpSatTimetableSolver` static `activeSolverInstance`**: Keep `SolverDiagnosticsService` read-only by default; if optional relaxation probing is ever triggered on infeasibility, guard it under the solver lock so it never interferes with active solves or `cancelActiveSolve()`.
