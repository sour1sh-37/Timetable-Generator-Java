# PHASE 4: VERIFICATION & REGRESSION TEST REPORT

**Project:** SIES Timetable Generator (`v1.3.0`)  
**Branch:** `adaptive_scheduling_conflict_repair`  
**Verification Scope:** Frontend Lint, TypeScript Compilation, Production Bundle Split, Frontend Unit Tests, Full Backend Maven Regression Suite, Packaging, Live API + Browser UI Verification, and 9-Scenario Heuristic Usability Walkthrough  

---

## 1. Automated Verification Summary

| Suite / Command | Scope | Result | Timing / Metrics |
|---|---|---|---|
| `npm run lint` (`oxlint`) | All 37 frontend source files (116 rules) | **0 errors** (4 pre-existing `set-state-in-effect` warnings; 0 in new files; 1 pre-existing warning eliminated) | 484 ms |
| `node --test tests/*.test.mjs` | `plainLanguage.test.mjs` (6 new tests) + `studioUtils.test.mjs` (7 preserved tests) | **13 / 13 Passed** | 175.5 ms |
| `npm run build` (`tsc -b && vite build`) | Full TypeScript type-check + Vite production bundle | **Passed (0 errors, 0 warnings)** | 519 ms (`vite build`); initial JS reduced `536.73 kB -> 278.34 kB` (`-48.1%`) |
| `.\mvnw.cmd test` (isolated full run) | All 18 Java backend test classes (`H1–H10`, `S1/S2/S4`, Analytics, Adaptive Repair, Exporters, HTTP API) | **110 / 110 Passed** (`0 failures, 0 errors, 0 skipped`) | 04:41 min |
| `.\mvnw.cmd package -DskipTests` | Compiled JAR + runtime dependency copy (`ortools-java-9.11.4210.jar`, etc.) | **Passed** | 3.347 s |
| Live Browser + Backend Verification | React preview (`http://127.0.0.1:4173`) + Java HTTP daemon (`http://127.0.0.1:8080`) | **Passed** across `1366x800` & `1150x740` (`0` UI/console errors) | Interactive subagent session `5c8e497b-69b5-4217-8ad4-b01251553ba0` |

---

## 2. Frontend Bundle Performance Before vs. After Phase 4

| Build Asset | Pre-Phase 4 Baseline (`HEAD 15827e4`) | Post-Phase 4 (`React.lazy` + Extraction) | Delta |
|---|---|---|---|
| Initial JS (`dist/assets/index-*.js`) | `536.73 kB` (`140.54 kB` gzip) — *Vite >500 kB warning* | **`278.34 kB`** (`84.75 kB` gzip) — *No warning* | **-48.1%** (`-258.39 kB` initial download) |
| Initial CSS (`dist/assets/index-*.css`) | `98.20 kB` (`14.04 kB` gzip) | **`30.25 kB`** (`5.82 kB` gzip) | **-69.2%** upfront CSS |
| Lazy Split Chunks | Monolithic (0 route chunks) | `TimetableStudioView` (`94.45 kB`), `SchoolSetupView` (`87.79 kB`), `TimetableRulesView` (`31.25 kB`), `GenerateTimetableView` (`26.58 kB`), `plainLanguage` (`23.17 kB`), `SettingsModal` (`15.56 kB`), `constraintDefaults` (`5.33 kB`) | Loaded on demand per tab/modal |
| `vite build` Duration | `7.02 s` | `519 ms` | Faster rebuilds |

---

## 3. Frontend Unit Test Coverage (`frontend/tests/`)

1. **`frontend/tests/plainLanguage.test.mjs` (6/6 passed):**
   - Experience mode normalization & safe `'admin'` fallback when storage is unavailable or unrecognized.
   - Plain rule translation (`getHardRuleCopy`, `getSoftRuleCopy`) verified for Administrator vs Advanced Mode, explicitly verifying `S3`, `S5`, and `S6` retain accurate **`Inactive`** wording.
   - Protection level, destination pill, and suggestion ranking impact formatting across both modes (`Locked (Never Move)`, `Allow Moving If Needed`, `Minor Trade-off`, `Clash (Fixable)`, `Improves Balance`).
   - Explicit handling of all 8 repair solver outcomes (`OPTIMAL`, `FEASIBLE`, `INFEASIBLE`, `TIMEOUT`, `CANCELLED`, `MODEL_INVALID`, `INVALID_INPUT`, `UNKNOWN`), verifying `FEASIBLE` with failed independent validation surfaces **`Blocked by Rules`**.
   - 5-question Forced Changes view-model (`buildRepairAdminViewModel`): splits `REQUESTED_EDIT` vs `REPAIR_MOVE`, accurately credits edit-caused vs pre-existing conflicts without misattribution, and verifies quality deltas.
   - Factual `Scheduling Insights` findings (`buildPlainInsightsFindings`): generates real, metric-backed summaries without unsupported extrapolation.
2. **`frontend/tests/studioUtils.test.mjs` (7/7 passed):**
   - Preserves all Phase 1–3 tests: recess/non-recess Saturday period numbering, class/teacher code normalization, multi-class diagnostic navigation, cell highlighting, bell timeline generation, analytics sorting/filtering, protection key lookup, and repair strategy labels.

---

## 4. Full Backend Maven Regression Suite Details (`task-837`)

Executed cleanly in isolation using `C:\Program Files\Java\jdk-25` (`--release 21` bytecode target):

| Test Class | Tests Run | Result | Elapsed | Notes |
|---|---|---|---|---|
| `AdaptiveRepairSolverTest` | 8 | **8 Passed** | 45.50 s | Production 26-class repair (`445 ms`, `LOCAL_REPAIR`, `OPTIMAL`), cancellation (`359 ms`), lock protection, conflict classification |
| `ConstraintConfigurationTest` | 7 | **7 Passed** | 0.015 s | Hard/Soft toggles & constraint defaults |
| `DocumentExporterEndToEndTest` | 8 | **8 Passed** | 1.570 s | Excel, PDF, Student/Teacher CSV sync & downloads |
| `DynamicStructureSolverTest` | 2 | **2 Passed** | 2.075 s | Dynamic structural configuration solves |
| `EndToEndSolverTest` | 1 | **1 Passed** | 34.49 s | Full end-to-end generation |
| `ExcelTimetableExporterTest` | 1 | **1 Passed** | 35.63 s | Master Excel formatting verification |
| `HttpServerIntegrationTest` | 17 | **17 Passed** | 2.935 s | HTTP API contracts, smart suggestions, edit validation, revision checks |
| `NormalizationTest` | 2 | **2 Passed** | 0.002 s | Class & subject normalization |
| `OptionalHardConstraintToggleTest` | 8 | **8 Passed** | 8.947 s | H1/H2/H5–H8/H10 optional toggles + H3/H4/H9 mandatory lock guard |
| `ReconciliationTest` | 5 | **5 Passed** | 0.646 s | Teacher/allotment reconciliation |
| `ScheduleAnalyticsServiceTest` | 4 | **4 Passed** | 22.84 s | 26-class analytics `<100 ms`, teacher free/gap accounting |
| `ScheduleEditorServiceTest` | 8 | **8 Passed** | 2.976 s | No-op & duplicate filtering, swap/move validation, transactional undo/redo |
| `ScheduleValidatorTest` | 4 | **4 Passed** | 35.03 s | Hard constraints H1–H10 & soft penalty validation |
| `SoftObjectiveTransparencyTest` | 3 | **3 Passed** | 0.851 s | S1/S2/S4 evaluated parity; S3/S5/S6 `NOT_EVALUATED` metadata |
| `SolverDiagnosticsServiceTest` | 6 | **6 Passed** | 1.460 s | Failure classification & assumption core diagnostics |
| `SolverPerformanceBenchmarkTest` | 3 | **3 Passed** | 40.38 s | Production 26-class solve (`35.342 s`, 18,864 vars, 12,361 constraints), cancellation (`13 ms`) |
| `TeachingPeriodsFlowTest` | 20 | **20 Passed** | 7.854 s | Period timing & dynamic Saturday recess handling |
| `TimetableServiceTest` | 3 | **3 Passed** | 35.44 s | Service generation lifecycle |
| **Total** | **110** | **110 Passed** | **04:41 min** | **0 failures, 0 errors, 0 skipped** |

> **Transparency Note on Earlier Contended Batch (`task-808`):** Prior to the clean full suite above, an initial 8-class targeted batch run while concurrent system processes ran reported `61 / 62`, failing once at `ScheduleAnalyticsServiceTest.testProduction26ClassAnalyticsCompletesWithinBudgetAndHoldsInvariants:378` (`expected: <25630> but was: <28870>` on a 20s time-limited Phase 2 solve). Re-running in isolation (`task-822`, 1/1 passed) and across the clean full 18-class suite (`task-837`, 110/110 passed) confirmed all 110 backend checks pass with 0 modifications to Java code.
> **JDK Runtime Disclosure:** The active JDK on this build machine is Java 25 (`C:\Program Files\Java\jdk-25`) compiling with `--release 21`.

---

## 5. Live Browser & Viewport Verification (`1366x800` & `1150x740`)

Verified via automated Chromium session (`5c8e497b-69b5-4217-8ad4-b01251553ba0`) connected to live Java backend (`127.0.0.1:8080`) serving the production Vite preview bundle (`127.0.0.1:4173`):
1. **Default Administrator Mode:** Header pill showed `Admin View` active; Command Center, Sidebar (`Mandatory Rules`, `Scheduling Preferences`, `Scheduling Service: Ready`), and Footer (`Timetable System Ready`) rendered zero raw solver jargon.
2. **Timetable Rules:** `Mandatory Rules` showed plain titles; `Scheduling Preferences` kept `S3, S5, S6` disabled and clearly labeled `Inactive` (`Optional Preference Currently Inactive`).
3. **Interactive Studio & Transactional Repair Round-Trip:** Generated Class Grid (`Class V/A`, `No Scheduling Conflicts`, `Schedule Balance: 88.0 / 100`), entered `Edit Schedule`, inspected simplified `Keep This Period Unchanged` and `All Class Subjects` dropdown, selected conflicting Monday P3 (`Clash (Fixable)`), clicked **`Fix Automatically`**, verified all 5 Forced Changes sections + collapsed `Technical Details`, expanded `Technical Details`, clicked **`Apply Changes`** (updating Monday P2–P4), and clicked **`Undo Applied Repair`** (cleanly reverting Monday P2–P4).
4. **Scheduling Insights & Mode Toggle:** Verified `What This Means For Your School` findings card & plain `Waiting Gaps` column in Admin View; toggled **`Advanced`** in header and confirmed `CP-SAT Phase 1` telemetry, `S4 Penalty`, and `H1–H10`/`S1–S6` IDs reappeared seamlessly.
5. **Compact Viewport (`1150x740`, `<1280px`):** Checked both **Command Center** (`final_step_43.png`) and **Timetable Studio**: header pill, action buttons, and 3-row toolbar wrapped cleanly with zero overlapping elements or horizontal page clipping.
