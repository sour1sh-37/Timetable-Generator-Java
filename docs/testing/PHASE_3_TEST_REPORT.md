# SIES Timetable Generator — Phase 3 Test & Installer Verification Report (v1.3.0)

**Version Audited:** `v1.3.0`  
**Build & Runtime Environment Note:** Tests and packaging executed on Windows with Java `25.0.1` compiling with Maven `<release>21</release>` bytecode target (no standalone JDK 21 installation present on host; private runtime bundled via `jdk-25` `jlink`).

---

## 1. Automated Verification Summary

| Suite | Command / Runner | Executed After Final Code & Version Edit | Result | Notes |
| :--- | :--- | :--- | :--- | :--- |
| **Backend Full Suite** | `.\mvnw.cmd clean test package` | Yes (`task-480`) | **110 / 110 Passed** (`0` fail, `0` error, `0` skip) | All 18 JUnit test classes green; built `target/timetable-generator-1.3.0.jar`. |
| **Frontend Lint (`oxlint`)** | `npm run lint` | Yes (`task-480`) | **0 Errors** (`5` pre-existing warnings) | Zero new warnings in modified UI/API/utils files. |
| **Frontend Build (`tsc -b && vite build`)** | `npm run build` | Yes (`task-480`) | **Passed (`530 ms`)** | Clean bundle emitted in `frontend/dist/`. |
| **Frontend Unit Tests** | `node --test tests/studioUtils.test.mjs` | Yes (`task-480`) | **7 / 7 Passed** | Includes new Phase 3 protection key & strategy label tests. |
| **Windows Packaging** | `scripts/build_desktop.ps1` | Yes (`task-488`) | **Passed (`4m 42s` Cargo release)** | Produced `SIES Timetable Generator_1.3.0_x64-setup.exe` (`58.83 MiB`). |
| **Installed App Verification** | Clean NSIS `/S /D=...` + 12-check script | Yes (`task-509`) | **12 / 12 Checks Passed** | Private JRE launch (`JAVA_HOME=""`), live solve, repair, undo, export, Job Object kill, uninstall. |

---

## 2. Backend JUnit Breakdown (`110 Tests Across 18 Classes`)

Observed directly in `steps/480/output.txt`:
- `AdaptiveRepairSolverTest`: **8 / 8 Passed** (`45.04 s`)
  - Strategy A (`LOCAL_REPAIR`) resolves 2-class `H4` teacher clash while keeping unrelated Class 5-C untouched & keeping preview immutable.
  - Strategy B (`PROGRESSIVE_EXPANSION_RING_1`) escalates automatically when Strategy A's local days/periods are `HARD_LOCK`ed (`LOCAL_REPAIR -> INFEASIBLE`, `RING_1 -> OPTIMAL`).
  - Strategy C (`GLOBAL_REOPTIMIZATION`) resolves disconnected `H5` Computer Lab dependency when A & B prove `INFEASIBLE`.
  - Protection hierarchy (`HARD_LOCK`, `PROTECTED`, `FLEXIBLE`) & documented weights + `S3/S5/S6` strictly `NOT_EVALUATED`.
  - Conflict origin classification separating unrelated pre-existing `H1` conflict from newly introduced `H4` conflict, plus `REPAIR_CONFLICTS` mode clearing pre-existing violations.
  - Transactional apply, reject, stale revision (`ConcurrentEditException`), pre-apply independent validator rejection override gate, multi-class `Undo` / `Redo`, and CSV export sync.
  - Explicit failure/status mappings (`INFEASIBLE`, `MODEL_INVALID`, `TIMEOUT`, `UNKNOWN`, `CANCELLED`, `INVALID_INPUT`), `PLACE` repair trigger, and live cancellation responsiveness (`304 ms`).
- `HttpServerIntegrationTest`: **17 / 17 Passed** (`4.414 s`) — covers `/api/health` (`apiVersion: "1.3.0"`), Smart Replacement no-op/duplicate HTTP verification, `/api/schedule/protections`, `/api/schedule/repair/{preview,apply,reject,cancel}`, stale `409`, and `/api/schedule/edit/{undo,redo}`.
- `ScheduleEditorServiceTest`: **8 / 8 Passed** (`3.572 s`) — includes `testSmartReplacementExcludesSelfAndNoOpsAndDeduplicatesCombinations` & `testUnevaluatedSoftObjectivesAndUnrelatedWarningAttribution`.
- `SolverPerformanceBenchmarkTest`: **3 / 3 Passed** (`44.06 s`)
- All remaining Phase 1 & Phase 2 suites (`ConstraintConfigurationTest` 7/7, `DocumentExporterEndToEndTest` 8/8, `DynamicStructureSolverTest` 2/2, `EndToEndSolverTest` 1/1, `ExcelTimetableExporterTest` 1/1, `NormalizationTest` 2/2, `OptionalHardConstraintToggleTest` 8/8, `ReconciliationTest` 5/5, `ScheduleAnalyticsServiceTest` 4/4, `ScheduleValidatorTest` 4/4, `SoftObjectiveTransparencyTest` 3/3, `SolverDiagnosticsServiceTest` 6/6, `TeachingPeriodsFlowTest` 20/20, `TimetableServiceTest` 3/3): **100% Pass**.

---

## 3. Observed Timing Benchmarks (v1.3.0)

Measured during `task-480` and `task-509`:

| Scenario / Scale | Classes | Slots | Strategy / Phase | Observed Latency |
| :--- | :--- | :--- | :--- | :--- |
| **Small Conflict Repair** (`AdaptiveRepairSolverTest`) | 3 | 135 | `LOCAL_REPAIR` (`OPTIMAL`) | **289 ms** (4 slots moved) |
| **Medium Conflict Repair** (`AdaptiveRepairSolverTest`) | 10 | 450 | `LOCAL_REPAIR` (`OPTIMAL`) | **317 ms** (5 slots moved) |
| **Full Production Repair** (`AdaptiveRepairSolverTest`) | 26 | 1,248 | `LOCAL_REPAIR` (`OPTIMAL`) | **382 ms** (7 slots across 2 classes, 1 conflict resolved) |
| **Live Installed Binary Repair** (`app.exe v1.3.0`) | 26 | 1,248 | `LOCAL_REPAIR` (`OPTIMAL`) | **402 ms** (7 slots moved, validated `true`) |
| **Full Schedule Generation (Small Benchmark 1)** | 4 | 160 req | Phase 1 + Phase 2 CP-SAT | **3.0020 s** (`1,232` vars, `1,183` constraints) |
| **Full Schedule Generation (Production Benchmark 2)** | 26 | 1,248 | Phase 1 (`7.017 s`) + Phase 2 (`30.412 s`) | **37.6380 s** (`18,864` vars, `12,361` constraints; no slowdown vs baseline `39.0420 s`) |
| **Full Solve Cancel Responsiveness** | 26 | 1,248 | `CpSatTimetableSolver.cancelActiveSolve()` | **150 ms** |

---

## 4. Windows NSIS Installer (`v1.3.0`) Verification Log

- **Artifact:** `SIES Timetable Generator_1.3.0_x64-setup.exe` (`61,684,331` bytes / `58.83 MiB`)
- **SHA-256:** `132391704E1A4663FA8764F37A1A0D105D742A64D10E40A8F8CEC736D507058A`
- **Live Verification Executed (`task-509`) with `JAVA_HOME=""` & Minimal System `PATH`:**
  1. Silent install (`/S /D=...`) succeeded cleanly (`ExitCode = 0`); verified `app.exe` (`ProductVersion=1.3.0`, `FileVersion=1.3.0`, `9,056,768` bytes).
  2. Verified `resources\jre\bin\java.exe`, `resources\backend\timetable-generator-1.3.0.jar` (`582,785` bytes), `ortools-win32-x86-64-9.11.4210.jar`, and `resources\defaults\`.
  3. Launched `app.exe`; confirmed automatic private JRE backend spawn bound strictly to `127.0.0.1:8080`.
  4. Verified `/api/health` returned `apiVersion: "1.3.0"`, `status: "UP"`, `solver.status: "AVAILABLE"`.
  5. Verified `/api/config` loaded seeded school config (`Sample High School (8 periods/day)`).
  6. Executed live full 26-class CP-SAT solve (`COMPLETED` in `40.63 s`, `Quality = 88.32`, `HardViolations = 0`).
  7. Verified Smart Replacement suggestions (`/api/schedule/edit/suggestions`: `1` unique non-self suggestion, `noOpExcluded = 6`, `dupRemoved = 1`).
  8. Verified Slot Protection (`POST /api/schedule/protections`) + Live Adaptive Repair Preview (`402 ms`, `OPTIMAL`, `LOCAL_REPAIR`, `moved = 7`).
  9. Applied Repair (`rev = 2`) -> Undid Applied Repair (`rev = 3`).
  10. Synchronized & downloaded exports (`excel = 30,520` bytes, `student_csv = 23,160` bytes).
  11. Closed `app.exe`; confirmed child `java.exe` (`PID = 19328`) terminated automatically via Windows Job Object with zero orphan processes.
  12. Uninstalled cleanly via `uninstall.exe /S`.
