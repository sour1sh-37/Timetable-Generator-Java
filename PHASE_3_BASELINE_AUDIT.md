# Phase 3 Baseline Audit — SIES Timetable Generator

**Target Version:** `v1.3.0`  
**Current Branch:** `adaptive_scheduling_conflict_repair`  
**Baseline Commit:** `9051132` (`Release v1.2.0: Windows NSIS packaging config, visible changes audit, build report, and screenshots`)  
**Audit Date:** 2026-12-07

---

## 1. Repository & Branch Consolidation Finding

During mandatory pre-execution inspection, the worktree `adaptive_scheduling_conflict_repair` originally pointed to `9f7f459` (an ancestor commit predating Phase 1, Phase 1.1, and Phase 2), while all completed Phase 1, Phase 1.1, Phase 2 (2.0–2.4 + Final Integration), and Release v1.2.0 work resided on `phase_two_scheduling_intelligence_audit` (`9051132`).

- Verified `git merge-base --is-ancestor 9f7f459 9051132` returned `True`.
- Fast-forwarded `adaptive_scheduling_conflict_repair` (`git merge --ff-only phase_two_scheduling_intelligence_audit`) to `9051132` without altering or discarding any existing work.
- Left all sibling worktrees untouched.

---

## 2. Baseline Environment, Build & Test Results

| Check | Command | Outcome | Observed Details |
| :--- | :--- | :--- | :--- |
| **Java / JDK Toolchain** | `java -version` | `25.0.1` LTS | Installed at `C:\Program Files\Java\jdk-25`. Maven compiles targeting Java 21 bytecode (`<release>21</release>`). No native JDK 21 installation exists on this host. |
| **Node / Cargo / Rust** | `node -v`, `cargo --version` | `v24.16.0` / `1.99.0` | `npm 11.13.0`, `rustc 1.99.0`. |
| **Backend Full Suite** | `.\mvnw.cmd test` (`JAVA_HOME=jdk-25`) | **100 / 100 Passed** (`04:22 min`) | All 17 JUnit 5 test classes passed with 0 failures, 0 errors, 0 skipped. `SolverPerformanceBenchmarkTest`: 26-class generation `39.0420 s` (Build1 `0.1090s`, Phase 1 `8.3190s`, Phase 2 `30.4530s`, `18,864` vars, `12,361` constraints); small 4-class `3.2540 s`; cancellation `54 ms`. |
| **Backend Packaging** | `.\mvnw.cmd package -DskipTests` | **BUILD SUCCESS** (`2.727 s`) | Built `target/timetable-generator-1.0.0.jar` and copied runtime dependencies (including OR-Tools `9.11.4210`) to `target/lib/`. |
| **Frontend Lint** | `npm run lint` (`oxlint`) | **0 errors** (`436 ms`) | 5 pre-existing warnings across `SettingsModal.tsx`, `CommandCenterView.tsx`, `GenerateTimetableView.tsx`, `TimetableRulesView.tsx`, `SchoolSetupView.tsx` across 29 files. |
| **Frontend Production Build** | `npm run build` (`tsc -b && vite build`) | **Passed** (`1.60 s`) | Clean TypeScript check + bundle in `frontend/dist/`. |
| **Frontend Unit Tests** | `node --test tests/studioUtils.test.mjs` | **6 / 6 Passed** (`211.7 ms`) | Verified `getPeriodNumber`, entity resolution, violation navigation, cell highlighting, bell schedule timeline, and analytics sorting/filtering. |

---

## 3. Version References Inventory

- `src-tauri/tauri.conf.json`: `"version": "1.2.0"`, `"productName": "SIES Timetable Generator"`.
- `src-tauri/Cargo.toml`: `version = "0.1.0"`, `description = "SIES Timetable Generator"`.
- `frontend/package.json`: `"version": "0.0.0"`.
- `pom.xml`: `<version>1.0.0</version>` (produces `timetable-generator-1.0.0.jar`).
- `src-tauri/src/lib.rs` & `scripts/prepare_resources.py`: reference `timetable-generator-1.0.0.jar` directly (must stay synchronized if JAR filename changes, or resolve dynamically/consistently).
- `src/main/java/com/sies/timetable/server/TimetableHttpServer.java`: `HealthHandler` returns `"apiVersion": "1.0.0"`.
- No dedicated visible application version badge currently appears in `FooterBar.tsx` or `SettingsModal.tsx` — adding consistent `v1.3.0` visibility in UI metadata (`SettingsModal` / `FooterBar` / `/api/health`) will align runtime display with packaged metadata.

---

## 4. Exact Location of Smart Replacement Pipeline & Root Cause of Duplicate / Self-Suggestion Defect

- **Backend entry:** `TimetableHttpServer.ScheduleEditSuggestionsHandler` (`POST /api/schedule/edit/suggestions`) -> `ScheduleEditorService.suggestReplacements(...)` (`ScheduleEditorService.java:632-828`).
- **Frontend consumer:** `TimetableStudioView.tsx` (`loadSmartAssistForSource` at lines `416-461`, rendered at lines `1158-1256`).
- **Root Cause Confirmed:**
  1. `suggestReplacements` loops over every active slot `(d2, p2Num)` of `targetClass` (skipping only `d1 == d2 && p1 == p2Num` and `sa1 == null && sa2 == null`).
  2. When a subject such as `SANSKRIT` has multiple weekly periods for the same class/teacher/allocation, swapping `sa1` with another slot `sa2` of the **exact same assignment** (`sa1.allocation == sa2.allocation` or identical `(subject, teacher)`) passes all hard constraints `H1–H10`, yields `softPenaltyDelta = 0`, `newWarnings = 0`, and if `preferredSubject` matches or sorts near the top, gets ranked **#1** — literally recommending `SANSKRIT` as the top replacement for `SANSKRIT` while producing **zero net timetable change**.
  3. Multiple valid slots carrying the exact same replacement `(subject, teacher)` (e.g., 6–11 periods of `ENGLISH` or `SOCIAL STUDIES`) all pass individually without deduplication, flooding the suggestions list with duplicate equivalent cards instead of distinct alternatives.
  4. `evaluateDestinations` (`ScheduleEditorService.java:485-630`) also classifies self-equivalent swaps as `VALID` instead of distinguishing no-change swaps.

---

## 5. Solver Integration, Schedule Revision, Export Sync & Protection Audit

1. **Solver Integration (`CpSatTimetableSolver.java`, `HardConstraintBuilder.java`, `SoftConstraintBuilder.java`):**
   - Two-phase CP-SAT (`Phase 1` feasibility, `Phase 2` soft optimization with `S1`, `S2`, `S4` active and `S3`, `S5`, `S6` intentionally unimplemented/unscored).
   - Supports static `cancelActiveSolve()` via `AtomicBoolean` + `CpSolver.stopSearch()`.
   - Classifies solver outcomes explicitly (`OPTIMAL`, `FEASIBLE`, `INFEASIBLE`, `TIMEOUT`, `UNKNOWN`, `MODEL_INVALID`, `CANCELLED`).
   - Independent validation is performed by `ScheduleValidator.validate(...)`.
2. **Schedule State, Revisions & Exports (`ScheduleEditorService.java`, `TimetableHttpServer.java`):**
   - `ScheduleEditorService` holds `latestResult`, `currentRevision`, `exportedRevision`, `scheduleStale`, `generationInProgress`, and `cachedAnalytics` guarded by `scheduleLock` and `exportLock`.
   - Optimistic concurrency checks `expectedRevision != currentRevision` -> `ConcurrentEditException` (HTTP `409`).
   - `applySwapEdit` commits only single-class 2-slot swaps, increments `currentRevision`, invalidates `cachedAnalytics`, and triggers async background export refresh (`triggerAsyncExportSync()`).
   - **Limitation 1:** On conflict, `validateSwapEdit` / `applySwapEdit` strictly reject; there is no adaptive multi-class/neighbourhood conflict-repair solver, no repair preview/proposal workflow, and no pre-existing vs newly-introduced hard conflict classifier.
   - **Limitation 2:** `undoStack` and `redoStack` live solely in `TimetableStudioView.tsx` React state for 2-slot intra-class swaps (`ScheduleEditRequest`); navigating away wipes them, and they cannot represent or undo multi-assignment / cross-class repairs.
3. **Assignment Protection / Lock Semantics:**
   - Currently, lock semantics exist only at the **rule** level (`H3`, `H4`, `H9` mandatory in `SchoolConfig`) and **recess cell** level (`is-recess-locked` in `TimetableStudioView.tsx`).
   - No per-assignment protection level (`HARD_LOCK`, `PROTECTED`, `FLEXIBLE`) exists yet; Phase 3 will introduce a single unified protection model in `ScheduleEditorService` synchronized with edits, repairs, undo/redo, and the Studio grid UI.

---

## 6. Baseline Preservation Readiness

All 100 backend unit/integration tests, 6 frontend unit tests, lint checks, production Vite bundle, and Maven package build pass cleanly on commit `9051132`. Ready to proceed to Phase 1 (Smart Replacement Correctness Fix).
