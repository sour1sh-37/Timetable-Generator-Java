# SIES Timetable Generator — Scheduling Engine Explained

This document explains how `TimetableService` and `CpSatTimetableSolver` generate a full weekly school timetable from scratch, handle infeasibility, and respond cleanly to cancellation.

---

## 1. End-to-End 7-Step Generation Pipeline (`TimetableService.java`)

When `/api/solve/start` is triggered (either `"preset"` mode from `ManualTimetableModel` or `"workspace"` mode from uploaded Excel files), a virtual thread runs `TimetableService.generate(...)`:

1. **Validate Manual Structure / Load Config (`Step 1`):** Confirms valid working days, daily period counts (`1..12`), recess bounds, exact class weekly slot sums (`48` by default), teacher workloads, and unique class teachers. For `"preset"` mode, Steps 1–3 are enclosed inside `synchronized (manualModel)` so concurrent UI setup edits never tear lists mid-snapshot.
2. **Build `SchoolConfig` (`Step 2`):** Translates model rules into immutable daily periods, recess slots, lab resource mappings, enabled flags (`H1`–`H10`, `S1`, `S2`, `S4`), and soft weights.
3. **Reconcile Allocations (`Step 3`):** Produces `AllocationReconciler.ReconciliationResult` containing indexed `SchoolClass`, `Teacher`, `Subject`, and atomic `TeachingAllocation` objects (every allocation represents a single `(class, subject, teacher, weeklyCount)` unit).
4. **Pre-Solve Axiom Checks (`Step 4`):** `InputValidator.validate(recResult, config)` verifies axioms before touching CP-SAT and writes `intermediate_*.csv` + `input_validation_report.csv`. If any blocking check fails, generation returns early with actionable diagnostics (`INVALID_INPUT`).
5. **Two-Phase CP-SAT Solve (`Step 5`):** Calls `CpSatTimetableSolver.solve(recResult, config)`.
6. **Independent Post-Solve Verification (`Step 6`):** Calls `ScheduleValidator.validate(...)` from scratch (zero shared solver variables) to confirm `H1`–`H10` pass and compute authoritative `S1`, `S2`, `S4` penalty and `overallQualityIndex`.
7. **Artifact Export (`Step 7`):** Writes `student_timetable.csv`, `teacher_timetable.csv`, `timetable.xlsx`, and per-class PDFs into `output/pdf/`, then commits the result into `ScheduleEditorService`.

---

## 2. Why Two-Phase CP-SAT Solving?

Solving pure feasibility and multi-objective soft optimization in a single cold CP-SAT pass risks hitting the time limit before finding any valid timetable when hard constraints are tight. Splitting into two phases eliminates that risk:

### Phase 1 — Pure Hard-Constraint Satisfaction Baseline
- Constructs Boolean variables `xs_c{c}_d{d}_p{p}_a{a}` and enforces enabled `H1`–`H10` constraints via `HardConstraintBuilder.applyHardConstraints(...)`.
- Runs `satSolver.solve(satModel)` with `timeLimitSeconds`, `numSearchWorkers`, and `randomSeed` from `SchoolConfig`.
- **Fail Fast:** If `satStatus` is `INFEASIBLE`, `MODEL_INVALID`, `UNKNOWN`, or cancelled, Phase 2 is skipped immediately and diagnostic telemetry (conflicts, branches, wall time) is returned.

### Phase 2 — Warm-Started Soft Objective Optimization
- Checks `cancelFlag` and thread interruption cleanly before constructing `optModel` (preventing Phase 2 from launching after a mid-transition cancel click).
- Builds Boolean variables `xo_c{c}_d{d}_p{p}_a{a}`, transfers every variable assignment from Phase 1 as an OR-Tools **search hint** (`optModel.addHint(xOpt[...], satSolver.value(xSat[...]))`), applies identical `H1`–`H10` constraints, and minimizes `SoftConstraintBuilder.buildObjective(...)`.
- Budget for Phase 2 is `Math.max(15, config.getTimeLimitSeconds() / 2)`.
- If Phase 2 finds `OPTIMAL` or `FEASIBLE`, the optimized schedule is returned; if Phase 2 times out without an improved solution or is not better than fallback, Phase 1's verified valid timetable remains available unless the user explicitly cancelled (`CANCELLED`).

---

## 3. Cancellation & Infeasibility Diagnosis

- **Immediate Cancellation:** `TimetableHttpServer` cancels via `CpSatTimetableSolver.cancelActiveSolve()`, which sets `activeCancelFlag` atomically AND calls `current.stopSearch()` on the live `CpSolver` instance. Both Phase 1 and Phase 2 check `cancelFlag` before solving and right after publishing `activeSolverInstance` so cancellation completes well under `1,000 ms` (measured `58 ms` in Phase 2 benchmarks).
- **Assumption-Literal Failure Explanation:** On `INFEASIBLE` failures, `CpSatTimetableSolver.diagnoseInfeasibilityWithAssumptions(...)` creates a secondary CP-SAT model where optional constraints (`H1`, `H2`, `H5`, `H6`, `H7`, `H8`, `H10`) are gated by Boolean assumption literals (`onlyEnforceIf(lit)` + `addAssumptions(...)`). Calling `sufficientAssumptionsForInfeasibility()` returns the conflicting rules directly to `SolverDiagnosticsService` so administrators see which rule combination prevented generation.
