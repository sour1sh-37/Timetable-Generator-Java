# Phase 2.2 Completion Report — Soft Objective Correctness & Transparency

**Phase:** 2.2 (Soft Objective Correctness & Transparency)
**Branch:** `phase_two_scheduling_intelligence_audit`
**Date:** 2026-12-06

---

## 1. S1–S6 Audit & Definition Reconciliation Matrix

| ID | Canonical Spec (`docs/CONSTRAINTS.md` & `sample-data/sample-constraints.csv`) | Legacy UI / DTO Catalog (`TimetableHttpServer` / `SchoolSetupView`) | Solver Implementation (`SoftConstraintBuilder.java`) | Validator Evaluation (`ScheduleValidator.java`) | Phase 2.2 Status |
| --- | --- | --- | --- | --- | --- |
| **S1** | Evenly spaced lectures (`<=1/day` if `K<=days`, `<=2/day` if `K>days`, default weight 100) | Even Weekly Subject Distribution | Implemented (linear excess penalty) | Scored 1:1 with solver | **`IMPLEMENTED_AND_EVALUATED`** (or `DISABLED`) |
| **S2** | Non-consecutive days for `K=2` subjects (default weight 80) | Non-Consecutive Days for 2-Period Subjects | **Fixed:** added `dayCount <= numPeriodsForDay * hasDay[d]` upper coupling | Scored 1:1 with solver | **`IMPLEMENTED_AND_EVALUATED`** (or `DISABLED`) |
| **S3** | Spacing / Gap Between Repeated Subject Lectures (default weight 50) | Core Subjects Morning Placement | Not implemented (weight ignored) | Not scored (`NOT_EVALUATED` / `DISABLED`) | **`NOT_IMPLEMENTED`** (spec conflict preserved unscored) |
| **S4** | Teacher Daily Workload Balance around weekly mean (default weight 40) | Teacher Daily Workload Balance | Implemented (L1 deviation around `round(weeklyLoad/numDays)`) | **Fixed:** `dev == 1` minor variance now emitted in `violations` so details match `penaltyScore` 100% | **`IMPLEMENTED_AND_EVALUATED`** (or `DISABLED`) |
| **S5** | Teacher Idle Gap Minimization between first & last period (default weight 30) | Preferred Teacher Time Window | Not implemented (weight ignored) | Not scored (`NOT_EVALUATED` / `DISABLED`) | **`NOT_IMPLEMENTED`** (spec conflict preserved unscored) |
| **S6** | Class Academic Variety & Sequencing (`>3` consecutive rigorous periods, default weight 20) | Activity Subject Afternoon Placement | Not implemented (weight ignored) | Not scored (`NOT_EVALUATED` / `DISABLED`) | **`NOT_IMPLEMENTED`** (spec conflict preserved unscored) |

**Proposed Canonical Spec Alignment (Deferred Decision):** `docs/CONSTRAINTS.md` and `sample-data/sample-constraints.csv` align across S3, S5, and S6, whereas legacy UI rule names diverged. Per Phase 2 rules, S3, S5, and S6 remain unimplemented and unscored rather than guessing an unapproved definition.

---

## 2. Implemented Changes

### Backend Correctness & Metadata
1. **`src/main/java/com/sies/timetable/solver/SoftConstraintBuilder.java`**
   - Fixed the S2 boolean coupling defect at line 91 by enforcing bidirectional coupling (`dayCount >= hasDay[d]` AND `dayCount <= numPeriodsForDay * hasDay[d]` when `numPeriodsForDay > 0`), eliminating false `hasDay[d] = 0` states during Phase 2 CP-SAT minimization.
   - Updated Javadoc and inline comments to state accurately that S1, S2, and S4 are implemented while S3, S5, and S6 remain unimplemented.
2. **`src/main/java/com/sies/timetable/solver/CpSatTimetableSolver.java`**
   - Updated Phase 2 console log to report `(S1, S2, S4 active; S3, S5, S6 unscored)`.
3. **`src/main/java/com/sies/timetable/validator/ScheduleValidator.java`**
   - Extended `ConstraintCheck` (preserving the 7-argument legacy constructor) with `implementationStatus` (`IMPLEMENTED_AND_EVALUATED`, `NOT_IMPLEMENTED`, `DISABLED`), `activeInSolver`, and `definitionNote`.
   - Set S3, S5, and S6 `implementationStatus` to `NOT_IMPLEMENTED`, `activeInSolver = false`, and populated `definitionNote` documenting the `docs/CONSTRAINTS.md` vs UI DTO mismatch.
   - Fixed S4 penalty attribution so `dev == 1` minor rounding variances emit `"Teacher Daily Workload Imbalance (Minor +/-1)"` violation entries with `dev * wS4` penalty, ensuring `sum(S4 ViolationDetail.penaltyScore)` reconciles 100% with the `S4` `ConstraintCheck.penaltyScore`.
4. **`src/main/java/com/sies/timetable/server/TimetableHttpServer.java`**
   - Extended `addSoftConstraintInfo(...)` on `GET /api/constraints` to return `implementationStatus`, `activeInSolver`, `canonicalDefinition`, `hasDefinitionConflict`, and `specConflictNote` while keeping existing configuration keys intact.

### Frontend Transparency & Deactivated Placeholder Controls
5. **`frontend/src/api/types.ts`**
   - Added `ObjectiveImplementationStatus` and extended `ConstraintCheckItem` and `SoftConstraintConfig`.
6. **`frontend/src/views/TimetableRulesView.tsx` & `frontend/src/views/SchoolSetupView.tsx`**
   - Marked S3, S5, and S6 cards with `NOT EVALUATED` / `Unscored` status badges and conflict explanations; locked their toggles, weight inputs, and sliders so users cannot expect unimplemented weights to change solver output.
   - Scoped `activeSoftCount` and `totalSoftWeight` KPIs strictly to implemented objectives (`S1, S2, S4`).
7. **`frontend/src/views/CommandCenterView.tsx`, `frontend/src/views/GenerateTimetableView.tsx`, `frontend/src/views/TimetableStudioView.tsx`**
   - Removed misleading `"S1 to S6 Configured"` / `"optimize S1–S6"` / `"98.4"` fallback strings.
   - Updated `TimetableStudioView` Rule Verification table to show `definitionNote` on conflicted rules and `—` / `NOT EVALUATED` badges on unscored objectives.

---

## 3. Verification & Regression Test Results

| Check / Suite | Scope | Result | Notes |
| --- | --- | --- | --- |
| `SoftObjectiveTransparencyTest` (Maven Surefire) | 3 new backend + HTTP tests | **3 / 3 Passed** | Verified fixed S2 elimination of consecutive days for 2-period subjects, 1:1 CP-SAT Phase 2 objective vs validator penalty parity, 100% S4 minor+major attribution reconciliation, 0 penalty impact for S3/S5/S6 weights, and `/api/constraints` transparency metadata. |
| Full Maven Test Suite (`mvn test`) | All 16 backend test classes | **96 / 96 Passed** (0 failures, 0 errors, 0 skipped, `03:54 min`) | H1–H10 constraints and all Phase 1/1.1/2.1 regression tests passed; `SolverPerformanceBenchmarkTest` completed with 26-class total time `39.0110 s` (build1 `0.0940 s`, Phase 1 `8.3500 s`, Phase 2 `30.4490 s`). |
| Frontend Lint (`npm run lint`) | `oxlint` over 28 files | **0 errors** (5 pre-existing warnings) | Pre-existing warnings unchanged. |
| Frontend Build (`npm run build`) | `tsc -b && vite build` | **Passed** (`636 ms`) | Clean TypeScript & production bundle. |
| Frontend Unit Tests (`node --test tests/studioUtils.test.mjs`) | Studio utility unit suite | **5 / 5 Passed** | Clean pass. |

---

## 4. Remaining Items Carried Forward

- **Scheduling Analytics Backend (Phase 2.3 scope):** Implement `ScheduleAnalyticsService` and read-only `/api/analytics/*` endpoints.
- **S3/S5/S6 Implementation Decision:** Deferred until product owners formally confirm whether `docs/CONSTRAINTS.md` or legacy UI rule definitions govern future implementation.

**Gate Status:** **PASSED.** Safe to proceed to **Phase 2.3 (Scheduling Analytics Backend)**.
