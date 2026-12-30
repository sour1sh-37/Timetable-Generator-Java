# Phase 4 Regression Test Report

**Project:** SIES Timetable Generator (`v1.3.0`)  
**Branch:** `adaptive_scheduling_conflict_repair`  
**JDK Note:** Compiled via Maven javac with `--release 21`; executed and packaged with local Oracle JDK/JRE **25.0.1** (host has no JDK/JRE 21 installation).

---

## 1. Automated Backend JUnit Suite (`.\mvnw.cmd clean package`)

Executed across all **19 JUnit test classes** after all Phase 4 backend & soft-constraint edits:

- **Command:** `$env:JAVA_HOME='C:\Program Files\Java\jdk-25'; .\mvnw.cmd clean package`
- **Aggregate Result:** **114 / 114 tests passed** (`0` failures, `0` errors, `0` skipped), `BUILD SUCCESS` in `05:15 min`.

| Test Class | Tests | Failures | Errors | Elapsed | Key Verified Coverage |
|---|---|---|---|---|---|
| `AdaptiveRepairSolverTest` | 8 | 0 | 0 | 54.73 s | Local repair, progressive expansion, global fallback, infeasible handling, protection penalties, conflict classification, cancellation |
| `ConstraintConfigurationTest` | 7 | 0 | 0 | 0.031 s | YAML config parsing, default constraint metadata, persistence round-trip |
| `DocumentExporterEndToEndTest` | 8 | 0 | 0 | 2.616 s | Excel, PDF, Student CSV, and Teacher CSV generation & HTTP download headers |
| `DynamicStructureSolverTest` | 2 | 0 | 0 | 3.906 s | Dynamic day counts, standards/divisions, and variable teaching periods |
| `EndToEndSolverTest` | 1 | 0 | 0 | 40.07 s | Full 26-class preset pipeline from sample spreadsheets to valid outputs |
| `ExcelTimetableExporterTest` | 1 | 0 | 0 | 36.85 s | Excel workbook sheet/cell formatting across all divisions & teachers |
| `HttpServerIntegrationTest` | 17 | 0 | 0 | 2.938 s | Health, setup CRUD, edit validation, smart replacements, undo/redo, revision locks, SSE/status endpoints |
| `NormalizationTest` | 2 | 0 | 0 | 0.003 s | Subject/teacher canonical normalization |
| `OptionalHardConstraintToggleTest` | 8 | 0 | 0 | 11.01 s | Optional hard rules H1/H2/H5/H6/H8 toggle behavior + mandatory H3 guard (`400 Bad Request`) |
| `ReconciliationTest` | 5 | 0 | 0 | 0.712 s | Standardwise/teacherwise allocation reconciliation |
| `ScheduleAnalyticsServiceTest` | 4 | 0 | 0 | 21.82 s | Analytics totals, gaps, concurrency, 26-class objective-vs-validator parity (fixed via `evaluateBuiltObjective`) |
| `ScheduleEditorServiceTest` | 8 | 0 | 0 | 2.437 s | Swap/place previews, non-attribution of pre-existing warnings, timing/Saturday grid consistency, S3/S5/S6 `not scored` notes |
| `ScheduleValidatorTest` | 4 | 0 | 0 | 34.70 s | Independent H1–H10 hard checks & S1/S2/S4 soft checks |
| `SoftConstraintSystemTest` | 4 | 0 | 0 | 0.754 s | **New Phase 4 suite:** ProtoObjective priority-to-weight scaling (`1..500`), S1-vs-S2 trade-off flip, S3/S5/S6 zero-term exclusion, HTTP `400` bounds, YAML persistence, repair/edit `DISABLED` vs `NOT_EVALUATED` |
| `SoftObjectiveTransparencyTest` | 3 | 0 | 0 | 0.918 s | Evaluated vs stubbed objectives across solver and HTTP API |
| `SolverDiagnosticsServiceTest` | 6 | 0 | 0 | 1.394 s | Infeasibility diagnostics, bottlenecks, prerequisite deficit reports |
| `SolverPerformanceBenchmarkTest` | 3 | 0 | 0 | 44.22 s | Small (4-class), Production (26-class) solve benchmarks, and rapid cancellation (`18 ms`) |
| `TeachingPeriodsFlowTest` | 20 | 0 | 0 | 7.273 s | Per-day teaching period validation, HTTP `400` on invalid period count (`0`), recess alignment |
| `TimetableServiceTest` | 3 | 0 | 0 | 35.29 s | Service orchestration, preset execution, artifact creation |

### Observed Benchmark & Repair Latency Measurements (`clean package` run)
- **Small Solve (4 classes, 1,232 vars, 1,183 constraints):** Total `2.5690 s` (P1 `0.1220 s`, P2 `2.4370 s`), Heap `535.83 MB`.
- **Production Solve (26 classes, 18,864 vars, 12,361 constraints):** Total `38.8070 s` (P1 `7.8810 s`, P2 `30.7670 s`), Heap `525.82 MB`.
- **Cancellation Latency:** `18 ms` (budget `< 1,000 ms`).
- **Adaptive Repair Benchmarks (`AdaptiveRepairSolverTest`):**
  - Small (3 classes, 135 slots): `500 ms` (`OPTIMAL`, `LOCAL_REPAIR`, 4 moved slots)
  - Medium (10 classes, 450 slots): `536 ms` (`OPTIMAL`, `LOCAL_REPAIR`, 5 moved slots)
  - Production (26 classes, 1,248 slots): `589 ms` (`OPTIMAL`, `LOCAL_REPAIR`, 7 moved slots, 3 classes touched, 2 conflicts resolved)

---

## 2. Automated Frontend Checks & Build (`frontend/`)

Executed after the final responsive CSS edits (`setup.css` & `views.css`):
- **TypeScript Build Check (`npx tsc -b`):** Passed (`0` errors).
- **Linter (`npm run lint` -> `oxlint`):** Passed (`0` errors, `4` pre-existing `react(set-state-in-effect)` warnings across `SettingsModal.tsx`, `CommandCenterView.tsx`, `GenerateTimetableView.tsx`, `TimetableRulesView.tsx`).
- **Node Unit Tests (`node --test tests/*.test.mjs`):** **13 / 13 tests passed** (`0` failures), covering:
  - Unified plain-language rules & `S3/S5/S6` `Not Evaluated` classification (`plainLanguage.test.mjs`)
  - Soft-objective state transitions (`ACTIVE` / `INACTIVE` / `NOT_EVALUATED`, weight `0` re-enable, pause preservation, reset defaults)
  - Forced Changes view model & quality-floor penalty improvement text
  - Period numbering, normalization, violation target parsing, bell timeline, analytics sort/filter, protection key utilities (`studioUtils.test.mjs`)
- **Production Vite Bundle (`npm run build`):** Succeeded in `1.37 s` (1,949 modules transformed; initial JS bundle `index-C1mLj3zc.js` `275.51 kB` / `83.80 kB` gzip + code-split views).

---

## 3. Live Running App & Browser Verification

Verified live against compiled Java backend (`target\timetable-generator-1.3.0.jar --server 8080`) and production Vite preview (`http://127.0.0.1:4173/`) via automated Playwright Chromium checks across `1366x800`, `1150x740`, and `1024x768`:
- Zero failed HTTP calls (`>= 400`) and zero console errors.
- Confirmed zero mode-selector UI in TopNavigation, Sidebar, or Settings Modal (`Appearance`, `Service & Connection`, `Technical Diagnostics`).
- Verified `S1` weight `120 -> 0 (Inactive) -> 150 (Active)` -> `Save Rules` (`PUT /api/setup/model` HTTP `204`) -> full `page.reload()` preserved `150` while `S3/S5/S6` remained disabled with weight `0`.
- Generated full 26-class timetable live (`35.69 s`, `0` conflicts, Balance `89.6 / 100`, Preference penalty `5200 (S1, S2, S4)`), verified collapsed-by-default `Technical Solver Telemetry (OR-Tools CP-SAT)`.
- Verified Smart Replacement non-no-op top choice (`ENGLISH SS` over duplicate/identical options), 3 visible protection pills (`Flexible`, `Protected`, `Hard Lock`), Forced Changes 6-section panel, Apply (`Rev 2`, `Balance 89.3`) & `Undo Applied Repair` (`Rev 3`, `Balance 89.6`).
- Verified Scheduling Insights at `1024x768` (`0` overflow) and all 4 live downloads (`SIES_Master_Timetable.xlsx` `30,530` bytes, `Class_5-A_Timetable.pdf` `4,727` bytes, `student_timetable.csv` `23,160` bytes, `teacher_timetable.csv` `36,012` bytes).

---

## 4. Packaged Windows Installer Verification

- Built fresh NSIS installer via `.\scripts\build_desktop.ps1`: `SIES Timetable Generator_1.3.0_x64-setup.exe` (`61,713,297` bytes, SHA-256 `F181FA09F1816F1DFA160AC70D303F00D675A1867387BF20911F3C8831D36C0A`).
- Installed silently (`/S /D=C:\Users\souri\AppData\Local\Temp\sies-v130-verify`), launched `app.exe` outside the source repository, verified private JRE (`25.0.1`), loopback `/api/health` UP (`OR-Tools CP-SAT 9.11.4210 AVAILABLE`), `/api/constraints` (`S3=False/0/NOT_IMPLEMENTED`), live solve completion (`COMPLETED`), Excel export (`30,544` bytes), clean shutdown (`0` leftover Java processes), and clean uninstallation (`UNINSTALL_EXIT=0`).
