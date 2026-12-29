# SIES TIMETABLE GENERATOR — MASTER CYCLE REGRESSION & VALIDATION REPORT

**Cycle Phase:** Phase 7 — Complete Regression, Live Application & Desktop Installer Verification  
**Application Version:** `1.3.0`  
**Branch:** `adaptive_scheduling_conflict_repair`  

---

## 1. Automated Backend Verification (Executed After Final Java & Test Edits)

**Command:** `.\mvnw.cmd clean package` (`JAVA_HOME=C:\Program Files\Java\jdk-25`, Maven compiler release `21`)  
**Result:** **BUILD SUCCESS — 116 Tests Run, 0 Failures, 0 Errors, 0 Skipped** (`05:23 min`)

| JUnit 5 Test Class | Tests Run | Failed | Skipped | Duration | Scope Covered |
|---|---|---|---|---|---|
| `AdaptiveRepairSolverTest` | 9 | 0 | 0 | `51.14 s` | 3-tier repair (`LOCAL_REPAIR`, `RING_1`, `RING_2`, `GLOBAL`), `HARD_LOCK`/`PROTECTED`/`FLEXIBLE`, max-weight move dominance (`S1=S2=S4=500`), conflict classification, cancel, stale `409`, 3/10/26-class benchmarks |
| `ConstraintConfigurationTest` | 7 | 0 | 0 | `0.020 s` | `SchoolConfig` YAML & rule defaults (`H1`–`H10`, `S1`–`S6`) |
| `DocumentExporterEndToEndTest` | 8 | 0 | 0 | `2.284 s` | Excel, Student CSV, Teacher CSV, per-class PDF exports |
| `DynamicStructureSolverTest` | 2 | 0 | 0 | `3.823 s` | Non-preset class divisions & daily period counts |
| `EndToEndSolverTest` | 1 | 0 | 0 | `38.52 s` | Full 26-class Excel-to-schedule pipeline |
| `ExcelTimetableExporterTest` | 1 | 0 | 0 | `37.75 s` | Formatted Excel workbook output verification |
| `HttpServerIntegrationTest` | 17 | 0 | 0 | `3.957 s` | Health (`1.3.0`), config, solve, studio grids, repair lifecycle, `409` stale revision, HTTP `400` malformed numeric/null constraint & setup types |
| `NormalizationTest` | 2 | 0 | 0 | `0.003 s` | Subject & teacher code normalization |
| `OptionalHardConstraintToggleTest` | 8 | 0 | 0 | `15.92 s` | Mandatory (`H3`, `H4`, `H9`) protection + optional rule toggles |
| `ReconciliationTest` | 5 | 0 | 0 | `0.739 s` | Granular allocation reconciliation |
| `ScheduleAnalyticsServiceTest` | 4 | 0 | 0 | `23.45 s` | Overview, class/faculty/subject analytics, substitutions |
| `ScheduleEditorServiceTest` | 8 | 0 | 0 | `2.714 s` | Smart Replacement self/no-op/duplicate filter, swaps, undo/redo, export sync |
| `ScheduleValidatorTest` | 4 | 0 | 0 | `35.59 s` | Independent `H1`–`H10` and `S1`/`S2`/`S4` verification |
| `SoftConstraintSystemTest` | 5 | 0 | 0 | `0.704 s` | Priority-to-weight CP-SAT coefficients, S1 vs S2 deterministic flip, S1 `k <= targetMax` variable pruning parity, inactive/unevaluated exclusion |
| `SoftObjectiveTransparencyTest` | 3 | 0 | 0 | `0.867 s` | S2 coupling fix, S4 penalty attribution, S3/S5/S6 `NOT_EVALUATED` |
| `SolverDiagnosticsServiceTest` | 6 | 0 | 0 | `1.529 s` | Input checks, assumption-core `INFEASIBLE` diagnostics, cancel telemetry |
| `SolverPerformanceBenchmarkTest` | 3 | 0 | 0 | `43.77 s` | Small (`3.786 s`), Production 26-class (`36.874 s`, `18,864` vars, `11,065` constraints), Cancel (`67 ms`) |
| `TeachingPeriodsFlowTest` | 20 | 0 | 0 | `9.563 s` | Dynamic working days & bell period validation (`400` on invalid counts) |
| `TimetableServiceTest` | 3 | 0 | 0 | `36.57 s` | Full service orchestration & diagnostics |

---

## 2. Automated Frontend Verification (Executed After Final TSX & CSS Edits)

| Check | Command | Result | Details |
|---|---|---|---|
| TypeScript | `npx tsc -b` | **PASS** (exit 0) | Strict zero-error build |
| Linter | `npm run lint` (`oxlint`) | **PASS** (**0 warnings, 0 errors**) | Down from 4 warnings at baseline; 35 files, 116 rules (`667 ms`) |
| Unit Tests | `node --test tests/*.test.mjs` | **PASS** (**13 / 13**, 0 fail, 0 skip) | `plainLanguage.test.mjs` & `studioUtils.test.mjs` (`332.1 ms`) |
| Production Bundle | `npm run build` (`vite build`) | **PASS** (exit 0) | 1949 modules transformed (`784 ms` in standalone check, `852 ms` inside `build_desktop.ps1`); main chunk `275.54 kB` |
| Rust/Tauri Release Build | `cargo check` / `npx @tauri-apps/cli build` | **PASS** (exit 0) | Compiled `app v1.3.0` release binary + NSIS setup bundle |

---

## 3. Live Web + HTTP API Verification Summary

- Verified running `target/timetable-generator-1.3.0.jar` (`127.0.0.1:8080`) + `vite preview` (`127.0.0.1:4173`) via browser automation across 10 administrative scenarios (`0` console errors, `0` page errors, `0` blocking alerts).
- Confirmed plain-language toast (`"Timetable generation started in the background."`), Step 5 generation progress (`"Finding conflict-free schedules and optimizing active preferences..."`), plain-language Undo summary (`"Reverted: Local Repair: 6 slot(s) adjusted across 2 class(es)..."`), `S1`/`S2`/`S4` active vs `S3`/`S5`/`S6` `Not Evaluated` UI locks, Smart Replacement valid ordering, `ConflictRepairPanel` before/after preview & apply/undo, Scheduling Insights faculty table, and Excel workbook download (`SIES_Master_Timetable.xlsx`, `30,496` bytes).
- Confirmed multi-viewport rendering at `1366×800`, `1150×740`, and `1024×768`.

---

## 4. Windows `v1.3.0` NSIS Desktop Release Verification (Standalone Outside Source Tree)

**Packaging Command:** `powershell -ExecutionPolicy Bypass -File scripts\build_desktop.ps1`  
**Produced Installer:** `SIES Timetable Generator_1.3.0_x64-setup.exe` (`61,719,368` bytes / `58.86 MiB`)  
**Private JRE Runtime Disclosed:** Built via `jlink` from `C:\Program Files\Java\jdk-25` (Oracle JDK `25.0.1`), compiling `--release 21`. Standalone JDK 21 runtime verification remains contingent on installing JDK 21 locally.

| Verification Check | Observed Outcome (Isolated Directory Install) |
|---|---|
| Silent Install (`/S /D=...\scratch\installed_sies_v130`) | **PASS** (`INSTALL_EXIT=0`, `app.exe` and `resources\jre\bin\java.exe` present) |
| Installed Launch & Bundled Private JRE Spawn | **PASS** (`app.exe` spawned `...\installed_sies_v130\resources\jre\bin\java.exe` with `timetable-generator-1.3.0.jar --server 8080`) |
| Loopback Health Check (`GET /api/health`) | **PASS** (`status=UP`, `port=8080`, `apiVersion=1.3.0`, `jvm=25.0.1`, `solver.engine=Google OR-Tools CP-SAT`) |
| Live Offline 26-Class Solve in Installed App | **PASS** (`COMPLETED`, `isSuccess=True`, `elapsed=40.577s`, `26` classes, `0` hard violations) |
| Adaptive Repair Endpoint in Installed App | **PASS** (`status=SUCCESS`, `independentValidationPassed=True`) |
| Excel Export Download (`GET /api/export/download?type=excel`) | **PASS** (`30,249` bytes written cleanly) |
| Graceful Shutdown & Clean Uninstall (`uninstall.exe /S`) | **PASS** (`UNINSTALL_EXIT=0`, `POST_UNINSTALL_DIR_EXISTS=False`) |
