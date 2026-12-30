# SIES TIMETABLE GENERATOR — MASTER CYCLE BASELINE AUDIT

**Audit Date:** 2026-12-12  
**Branch:** `adaptive_scheduling_conflict_repair`  
**Baseline Commit:** `fde91bd` (dirty stat entry on `config/school-config.yaml`)  
**Application Version:** `1.3.0` (`pom.xml`, `frontend/package.json`, `src-tauri/Cargo.toml`, `src-tauri/tauri.conf.json`)  
**Java Toolchain Observed:** Oracle JDK 25.0.1 (`C:\Program Files\Java\jdk-25`, compiling with `--release 21`)

---

## 1. Executive Summary

At commit `fde91bd`, the SIES Timetable Generator compiles cleanly across Maven, TypeScript, Vite, and Rust/Tauri, and passes all 114 baseline backend JUnit tests and 13 Node frontend unit tests. The failed Phase 4 dual-mode UI (`experienceMode.ts`) has already been removed in `fde91bd`, leaving one unified school-administration interface (`Sidebar`, `TopNavigation`, `CommandCenterView`, `SchoolSetupView`, `TimetableRulesView`, `GenerateTimetableView`, `TimetableStudioView`, `ConflictRepairPanel`, `SchedulingInsightsPanel`, `SettingsModal`).

However, deep code and runtime inspection revealed several concrete defects and improvement opportunities across objective transparency, repair scaling, model/API reliability, frontend state synchronization, and Tauri port handover that justify targeted engineering upgrades before re-verifying a desktop release.

---

## 2. Verified Working Functionality

1. **Unified Interface & Plain Language (`frontend/src/`)**
   - Single navigation model with 5 sidebar destinations (`Home`, `School Setup`, `Timetable Rules`, `Generate Timetable`, `Timetable Studio`) and collapsible sub-navigation items (`Sidebar.tsx`, `TopNavigation.tsx`).
   - Contextual plain-language explanations and collapsible technical details (`plainLanguage.ts`, `ConflictRepairPanel.tsx`).
   - Zero Administrator/Advanced mode toggle or duplicate screens remain.

2. **Two-Phase Google OR-Tools CP-SAT Scheduling Engine (`CpSatTimetableSolver.java`, `HardConstraintBuilder.java`, `SoftConstraintBuilder.java`)**
   - Hard constraints `H1`–`H10` enforced cleanly; mandatory invariants `H3`, `H4`, `H9` cannot be disabled (`SchoolConfig.isHardConstraintMandatory`, `OptionalHardConstraintToggleTest`).
   - Evaluated soft objectives `S1`, `S2`, and `S4` are mathematically consistent between `SoftConstraintBuilder` and `ScheduleValidator`, verified 1:1 by `SoftObjectiveTransparencyTest` and `SoftConstraintSystemTest`.
   - `S3`, `S5`, and `S6` are classified `NOT_EVALUATED` / `NOT_IMPLEMENTED` across API DTOs, validator checks, analytics, and UI (`softObjectiveState.ts`).

3. **Adaptive Hybrid Repair & Smart Replacement (`AdaptiveRepairSolver.java`, `ScheduleEditorService.java`)**
   - Strategy escalation (`LOCAL_REPAIR` Ring-1/Ring-2 → progressive neighbourhood expansion → `GLOBAL_REOPTIMIZATION` fallback) preserves `HARD_LOCK` slots, penalizes `PROTECTED` slots above `FLEXIBLE` slots, classifies `preExisting` vs `introduced` vs `resolved` vs `remaining` conflicts, requires explicit approval, enforces revision concurrency checks (`409 Conflict`), and synchronizes Excel/CSV/PDF export refreshes.
   - Smart Replacement excludes self/no-op slots, deduplicates equivalent allocations, checks hard constraints, and ranks genuine improvements (`ScheduleEditorServiceTest`).

4. **Exports & Desktop Infrastructure (`PdfTimetableExporter.java`, Excel/CSV exporters, `scripts/build_desktop.ps1`, `scripts/prepare_resources.py`)**
   - Loopback HTTP server (`127.0.0.1`, port `8080` default or ephemeral) serves health, config, setup, solve, studio, analytics, repair, and export downloads cleanly (`HttpServerIntegrationTest`, `DocumentExporterEndToEndTest`).

---

## 3. Baseline Test, Lint & Build Measurements

| Check | Command | Result | Details / Timings |
|---|---|---|---|
| Backend Full Suite | `.\mvnw.cmd test` | **PASS** (114 / 114, 0 fail, 0 skip) | 19 test classes; Total time `05:43 min` on JDK 25.0.1 |
| Frontend TypeScript | `npx tsc -b` | **PASS** (exit 0) | Clean compilation |
| Frontend Linter | `npm run lint` (`oxlint`) | **PASS** (0 errors, 4 warnings) | 4 `react(set-state-in-effect)` warnings (`SettingsModal:71`, `CommandCenterView:127`, `TimetableRulesView:126`, `GenerateTimetableView:102`) |
| Frontend Unit Tests | `node --test tests/*.test.mjs` | **PASS** (13 / 13) | `plainLanguage.test.mjs` + `studioUtils.test.mjs` in `437.4 ms` |
| Frontend Production Build | `npm run build` | **PASS** (exit 0) | 1949 modules transformed in `8.19 s`; main bundle `275.51 kB` |

### Baseline Performance Benchmarks (Observed Output)

- **Small Full Generation (4 classes, 1,232 vars, 1,183 constraints):** Total `8.918 s` (P1 build `0.009 s`, P1 solve `0.344 s`, P2 build `0.014 s`, P2 solve `8.549 s`, heap `438.25 MB`).
- **Production Full Generation (26 classes, 18,864 vars, 12,361 constraints):** Total `40.871 s` (P1 build `0.093 s`, P1 solve `9.715 s`, P2 build `0.096 s`, P2 solve `30.949 s`, heap `428.24 MB`).
- **Full Solver Cancellation Latency:** `169 ms` (`< 1,000 ms` threshold).
- **Adaptive Repair Benchmarks (`AdaptiveRepairSolverTest`):**
  - Small (3 classes, 135 slots): `OPTIMAL`, `LOCAL_REPAIR`, `444 ms`, `4` moved slots.
  - Medium (10 classes, 450 slots): `OPTIMAL`, `LOCAL_REPAIR`, `476 ms`, `5` moved slots.
  - Production (26 classes, 1,248 slots): `OPTIMAL`, `LOCAL_REPAIR`, `630 ms`, `4` moved slots, `2` classes touched.
  - Repair Cancellation: `631 ms`.

---

## 4. Concrete Defects, Bottlenecks & Technical Debt Identified

1. **Adaptive Repair Objective Scaling Violation (`AdaptiveRepairSolver.java:49-56`)**
   - `W_MOVE_FLEXIBLE` is `1_000` while individual soft weights `wS1`, `wS2`, `wS4` can reach `500` each (a single slot move shifting multiple days/teachers can change `S1+S2+S4` penalty by `> 1_000`, overriding `W_MOVE_FLEXIBLE` / disruption weights!).
   - Furthermore, `W_PLACEMENT_DAY_SHIFT` (`15`) + `W_PLACEMENT_PERIOD_SHIFT` (`5`) = `20` can exceed small active soft weights (`1..19`, such as `S4=5`), letting heuristic tie-breakers override explicit soft preference priorities.
   - `AdaptiveRepairSolver.documentedHierarchy()` must also match repaired lexicographic scaling cleanly without breaking `S1`/`S2`/`S4` parity reporting.

2. **Redundant `S1` Zero Variables (`SoftConstraintBuilder.java:57-63` & `AdaptiveRepairSolver.java:1495`)**
   - For any allocation with weekly `k <= targetMax` (where `targetMax = (k <= numDays) ? 1 : 2`, so every `k == 1` allocation across 26 classes), `dayLoad` is capped at `1`, so `excess = max(0, dayLoad - targetMax)` is mathematically always `0`. Building `dayLoad` + `excess` variables and `addMaxEquality` constraints adds hundreds of dead CP-SAT variables/constraints without affecting any feasible solution or objective value.

3. **Unintended Model Reset When Filtering Class Allocations (`SchoolSetupView.tsx:185-199, 1741`)**
   - `loadSetupModel` includes `allocClassFilter` in its `useCallback` dependency array (`[client, allocClassFilter]`), and `useEffect` invokes `loadSetupModel()` whenever `loadSetupModel` identity changes. Switching the class dropdown in Weekly Allocations triggers a full server reload and discards unsaved edits!

4. **Non-Atomic YAML Config Persistence (`ManualTimetableModel.java:868-875`)**
   - `persistScheduleToConfigFile()` opens a direct `FileWriter(cfgFile)` without UTF-8 explicit charset, atomic temp-file swap, or synchronization across HTTP handler threads. A crash mid-write or concurrent HTTP call can truncate `school-config.yaml`.

5. **HTTP `500` on Bad Weight Types & Unsynchronized Config Handlers (`TimetableHttpServer.java:1786-1869`)**
   - `ConstraintsHandler` casts `((Number) em.get("weight")).intValue()`, throwing `ClassCastException` or `NullPointerException` on non-numeric/missing JSON weight values -> caught as generic `Exception` returning HTTP `500` instead of `400 Bad Request`.

6. **Silent Auto-Sync Swallowing & Stale State Warnings (`TimetableRulesView.tsx`, `SchoolSetupView.tsx`, `GenerateTimetableView.tsx`)**
   - `queueConstraintSync()` catches errors with `console.warn` only and never alerts the user or preserves retry/dirty state.
   - `GenerateTimetableView.tsx` re-fetches summary/diagnostics every 7 seconds even after completion and lacks a stale-schedule notice when rules/setup change after the last solve; it also still displays `"CP-SAT optimization solver launched in background."` in toast copy.

7. **Stale Port Injection in Tauri & Settings URL Desync (`src-tauri/src/lib.rs:560`, `SettingsModal.tsx:60`, `App.tsx`)**
   - `lib.rs:560` injects the pre-start default `port` variable instead of `*app_state.bound_port.lock().unwrap()`, so if port `8080` was busy and backend bound `8081`, `window.__SIES_BACKEND_URL__` points to the wrong port.
   - `SettingsModal.tsx` initializes `urlInput` from initial `currentBaseUrl` prop without resetting on modal open (`isOpen`), and `App.tsx` can let stale `localStorage` override Tauri's injected dynamic port.

8. **Browser `window.alert` Modals & `oxlint` `set-state-in-effect` Warnings (`TimetableStudioView.tsx`, 4 views)**
   - Critical edit/repair/export error handlers call synchronous `window.alert(...)` instead of clean inline banner feedback.

9. **Java 21 vs JDK 25 Toolchain Reality**
   - Local environment provides JDK 25.0.1; `--release 21` bytecode compatibility is verified, while execution runs on JDK 25 (`jlink` also bundles JDK 25 runtime). This must remain explicitly disclosed unless JDK 21 is installed.

10. **Out of Scope (Explicitly Preserved Unchanged)**
    - Rewriting CP-SAT into a different solver, adding multi-user/cloud DB backends, altering hard constraint definitions `H1`–`H10`, or fabricating unverified definitions for `S3`, `S5`, `S6`.
