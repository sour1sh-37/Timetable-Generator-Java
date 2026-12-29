# Phase 2.1 Completion Report — Solver Failure Diagnostics & Telemetry

**Phase:** 2.1 (Solver Failure Diagnostics & Telemetry)
**Branch:** `phase_two_scheduling_intelligence_audit`
**Date:** 2026-12-06

---

## 1. Summary of Implemented Changes

### Backend Solver Telemetry & Outcome Classification
1. **`src/main/java/com/sies/timetable/solver/CpSatTimetableSolver.java`**
   - Added `SolverTelemetry` record capturing real Google OR-Tools CP-SAT execution statistics (`outcomeClassification`, `phase1Status`, `phase2Status`, `phase1WallTimeSeconds`, `phase2WallTimeSeconds`, `totalDurationSeconds`, `phase1Variables`, `phase1Constraints`, `phase2Variables`, `phase2Constraints`, `phase1Conflicts`, `phase1Branches`, `phase2Conflicts`, `phase2Branches`, `objectiveValue`, `bestObjectiveBound`, `optimalityGapPercent`, and `modelValidationError`).
   - Added `SolverFailedException` (preserving status, profiling, telemetry, and outcome classification) and deterministic `classifyFailureStatus(...)` mapping `OPTIMAL`, `FEASIBLE`, `INFEASIBLE`, `TIMEOUT`, `UNKNOWN`, `MODEL_INVALID`, and `CANCELLED`.
   - Added `activeCancelFlag` cancellation tracking so user-triggered cancellations remain classified as `CANCELLED` across both Phase 1 and Phase 2 without being reported as failures or solver bugs.
   - Added post-failure assumption-based UNSAT core extraction (`diagnoseInfeasibilityWithAssumptions`, `AssumptionDiagnosticEntry`, `InfeasibilityCoreResult`) using OR-Tools `onlyEnforceIf`, `addAssumption`, and `sufficientAssumptionsForInfeasibility()` **only when Phase 1 finishes as `INFEASIBLE`** (zero runtime overhead added to normal feasible solves).
   - Preserved all existing `SolverProfiling` and `SolverResult` constructors.

### Pre-Solve Combinatorial & Configuration Validation
2. **`src/main/java/com/sies/timetable/validator/InputValidator.java`**
   - Fixed the hardcoded `"SEEMA L"` placeholder on missing Class Teacher checks to report `"Unassigned (" + sc.getDisplayName() + ")"`.
   - Added structured feasibility diagnostics with plain-English remediation hints for:
     - `Invalid_Period_Configuration` (0-period bell schedules), `Invalid_Allocation_Reference`, and `Invalid_Allocation_Periods`
     - `H1_Class_Teacher_Contention` (same Class Teacher required in Period 1 across multiple classes beyond available days)
     - `H1_H6_Period1_Conflict` (Class Teacher whose sole allocation in the class is Physical Education while H1 requires Period 1 and H6 prohibits P.E. in Period 1)
     - `H2_Continuous_Lecture_Capacity` (pigeonhole ceiling via `computeWeeklyMaxUnderH2` before/after recess)
     - `H6_H7_PE_Slot_Capacity`, `PE_Teacher_Slot_Capacity`, `H8_Daily_Activity_Capacity`, and `H10_PE_Computer_Partition_Capacity`

### Diagnostics Orchestration & Service Layer
3. **`src/main/java/com/sies/timetable/service/SolverDiagnosticsService.java`** (new)
   - Added `ConstraintDiagnosticItem` and `SolverDiagnosticsReport` records and pure builder methods (`buildFromModelValidation`, `buildFromInputValidation`, `buildSuccessDiagnostics`, `buildFailureDiagnostics`).
   - Combines `InputValidator` failures, combinatorial resource/constraint bottlenecks, reconciliation discrepancies, OR-Tools sufficient assumption core subsets, and stack-trace sanitization.
4. **`src/main/java/com/sies/timetable/service/TimetableService.java`**
   - Extended `GenerationResult` (retaining both legacy constructors) with `profiling`, `telemetry`, `inputChecks`, and `diagnosticsReport`.
   - Populates `SolverDiagnosticsService` reports on success and all failure paths across both `generate(FolderDetectionResult, ...)` and `generate(ManualTimetableModel, ...)`.
5. **`src/main/java/com/sies/timetable/service/ScheduleEditorService.java`**
   - Added thread-safe storage for `latestDiagnostics`, automatically clearing stale failure diagnostics when a new generation starts while preserving any existing valid generated schedule if a subsequent re-generation fails or is cancelled.
   - Preserved new `GenerationResult` metadata across `applySwapEdit`, undo, and redo mutations.

### HTTP API & Frontend Diagnostics Integration
6. **`src/main/java/com/sies/timetable/server/TimetableHttpServer.java`**
   - Extended `SolverJobStatus` (retaining legacy constructor) with `outcomeClassification` and `hasDiagnostics`.
   - Added `GET /api/solve/diagnostics` (`SolveDiagnosticsHandler`).
   - Fixed race handling between `SolveStartHandler` and `SolveCancelHandler` so cancelled runs retain `CANCELLED` status and diagnostics.
   - Extended `GET /api/schedule/summary` with `outcomeClassification` and `telemetry`.
   - Updated `GET /api/health` OR-Tools version detection (`CpSolver.class.getPackage().getImplementationVersion()`, fallback `"9.11.4210"` instead of hardcoded `"9.8.3296"`).
7. **`frontend/src/api/types.ts`, `frontend/src/api/client.ts`, `frontend/src/views/generate.css`, `frontend/src/views/GenerateTimetableView.tsx`, `frontend/src/views/TimetableStudioView.tsx`**
   - Added TypeScript contracts and `TimetableApiClient.getSolveDiagnostics()`.
   - Updated `GenerateTimetableView.tsx`: fixed `isCompleted` mask bug when a re-generation fails while a prior schedule remains loaded, replaced static KPIs with real telemetry/summary metrics, and rendered the failure/cancellation diagnostics panel (`data-testid="solver-failure-diagnostics"`) plus progressive-disclosure OR-Tools telemetry panels.
   - Updated `TimetableStudioView.tsx`: added inline failure/cancellation banner (`data-testid="studio-solver-failure-banner"`) when Studio runs fail or cancel, refreshed summary automatically after re-generation completion, and fixed header badges to display actual `summary.totalHardViolations ?? 0` and `'—'` fallback instead of hardcoded `0 Hard Violations` / `'98.4'`.

---

## 2. Verification & Regression Test Results

| Check / Suite | Scope | Result | Notes |
| --- | --- | --- | --- |
| `SolverDiagnosticsServiceTest` (Maven Surefire) | 6 unit + HTTP integration tests | **6 / 6 Passed** | Verified valid solve telemetry, missing CT fix (`Unassigned(...)`, zero `"SEEMA L"`), `H1` contention, `H1+H6` PE CT conflict, `H2` pigeonhole ceiling, `H8`/`H10` budgets, pure CP-SAT `INFEASIBLE` UNSAT core extraction, outcome boundary logic, `/api/health` (`9.11.4210`), `/api/solve/cancel`, `/api/solve/diagnostics`, and `/api/schedule/summary`. |
| Full Maven Test Suite (`mvn test`) | All 15 backend test classes | **93 / 93 Passed** (0 failures, 0 errors, 0 skipped, `03:36 min`) | Includes `SolverPerformanceBenchmarkTest` (`0.089s` model build / `6.059s` Phase 1 / `30.472s` Phase 2 on 26 classes; cancel in `13 ms`). |
| Frontend Lint (`npm run lint`) | `oxlint` over 28 files | **0 errors** (5 pre-existing warnings) | Pre-existing warnings only (`SettingsModal`, `CommandCenterView`, `TimetableRulesView`, `GenerateTimetableView`, `SchoolSetupView`). |
| Frontend Build (`npm run build`) | `tsc -b && vite build` | **Passed** (`510 ms`) | Clean TypeScript compile and production bundle. |
| Frontend Unit Tests (`node --test tests/studioUtils.test.mjs`) | Studio utility unit suite | **5 / 5 Passed** | Clean pass. |

---

## 3. Unresolved Items & Limitations Carried Forward

- **Soft Objective S2 Bug & S3/S5/S6 Transparency (Phase 2.2 scope):** UI copy in `TimetableStudioView.tsx` and `GenerateTimetableView.tsx` mentioning `S1 to S6` / `S1–S6` will be corrected alongside `SoftConstraintBuilder.java` (`S2` coupling bug) and `ScheduleValidator` / `TimetableRulesView` honesty updates in **Phase 2.2**.
- **Target Runtime Parity:** Automated checks ran on JDK 25 compiling to `--release 21`; native JDK 21 runtime verification and Tauri Windows installer UI testing remain scheduled for **Phase 2 Final Integration**.

**Gate Status:** **PASSED.** Safe to proceed to **Phase 2.2 (Soft Objective Correctness & Transparency)**.
