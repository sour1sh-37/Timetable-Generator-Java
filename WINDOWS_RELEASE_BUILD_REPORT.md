# SIES Timetable Generator — Windows Release Build Report (v1.2.0)

**Release Date:** 2026-12-06  
**Product Name:** `SIES Timetable Generator` (`com.sies.timetable.desktop`)  
**Release Scope:** Cumulative Windows Release containing **Phase 1 (Smart Editor)**, **Phase 1.1 (Corrective Defect Fixes)**, **Document Exporter Fixes (`3f4f798`)**, and **Phase 2 (Scheduling Intelligence 2.0–2.4)**

---

## 1. Release Artifact Metadata

| Field | Value |
| --- | --- |
| **Desktop Application Version** | `1.2.0` (`src-tauri/tauri.conf.json`) |
| **Backend JAR / API Version** | `1.0.0` (`pom.xml`: `timetable-generator-1.0.0.jar`, preserved for Tauri launcher compatibility) |
| **Git Branch** | `phase_two_scheduling_intelligence_audit` |
| **Code Baseline Commit Tested** | `7dfa209` (Release packaging commit adds `1.2.0` Tauri config bump, dynamic version mirroring in `build_desktop.ps1`, release reports, and screenshots) |
| **Installer Filename** | `SIES Timetable Generator_1.2.0_x64-setup.exe` |
| **Installer Locations** | Root mirror: `.\SIES Timetable Generator_1.2.0_x64-setup.exe` <br> Tauri bundle output: `.\src-tauri\target\release\bundle\nsis\SIES Timetable Generator_1.2.0_x64-setup.exe` |
| **Installer Format** | Windows x64 NSIS Setup Executable (`targets: ["nsis"]`, `installMode: "currentUser"`) — MSI is not configured in `tauri.conf.json` |
| **Installer File Size** | `61,580,043 bytes` (`58.73 MiB`) |
| **Installer SHA-256** | `1FF707B462CEAAFFC88C6FC14F134728B32436DF8A5E092028B8A32D401BE46F` |
| **Desktop Executable (`app.exe`)** | `9,060,352 bytes` (`8.64 MiB`) at `src-tauri\target\release\app.exe` |
| **Bundled Resource Payload** | `192 files`, `126,839,847 bytes` (`120.96 MiB`) inside `src-tauri\resources\` (private `jlink` JRE `25.0.1`, backend JAR + Windows libraries including `ortools-java-9.11.4210.jar` + `ortools-win32-x86-64-9.11.4210.jar`, default `config/` & `sample-data/`) |
| **Prior Installers Preserved** | All existing `1.0.0` installers in `D:\College\SE\Time Table generator-GIT\` were untouched. |

---

## 2. Build & Verification Results

### Backend Build & Regression Tests
- **Command:** `mvn clean package` (run on JDK `25.0.1 LTS` targeting Java 21 bytecode `<release>21</release>`)
- **Result:** **BUILD SUCCESS** (`04:12 min`), built `target/timetable-generator-1.0.0.jar` and copied runtime dependencies to `target/lib/`.
- **Test Summary:** **100 / 100 tests passed, 0 failures, 0 errors, 0 skipped** across all 17 test classes:
  - Core Solver & Constraints: `ConstraintConfigurationTest` (`7/7`), `DynamicStructureSolverTest` (`2/2`), `EndToEndSolverTest` (`1/1`), `OptionalHardConstraintToggleTest`, `TeachingPeriodsFlowTest` (`20/20`), `TimetableServiceTest` (`3/3`), `SolverPerformanceBenchmarkTest` (`3/3`, cancellation `16 ms`)
  - Smart Editor & Exporters: `ScheduleEditorServiceTest` (`7/7`), `DocumentExporterEndToEndTest` (`8/8`), `HttpServerIntegrationTest`
  - Phase 2 Diagnostics, Objectives & Analytics: `SolverDiagnosticsServiceTest` (`6/6`), `SoftObjectiveTransparencyTest` (`3/3`), `ScheduleAnalyticsServiceTest` (`4/4`, `< 100 ms` 26-class benchmark & 26-class `FEASIBLE` objective-to-validator parity check)

### Frontend Checks & Production Bundle
- **Lint (`cd frontend; npm run lint` / `oxlint`):** **0 errors** across 29 files (5 pre-existing non-blocking warnings only).
- **TypeScript & Vite Build (`npm run build` / `tsc -b && vite build`):** **Passed** cleanly in `586 ms` (`frontend/dist/`).
- **Unit Tests (`node --test tests/studioUtils.test.mjs`):** **6 / 6 passed** (`0` failures).

### Resource Staging & Tauri / NSIS Desktop Packaging
- **`python scripts/prepare_resources.py`:** **Succeeded** — generated lightweight private JRE via `C:\Program Files\Java\jdk-25\bin\jlink.exe` (`java.base, java.desktop, java.logging, java.management, java.naming, java.xml, java.sql, jdk.unsupported, jdk.crypto.ec, jdk.httpserver, jdk.zipfs`), staged `timetable-generator-1.0.0.jar`, kept Windows OR-Tools `9.11.4210` JARs (`2,044,644` + `11,482,754` bytes) while pruning Linux/macOS native libs, and staged `config/` + `sample-data/`.
- **`npx --prefix frontend @tauri-apps/cli build`:** **Succeeded** — compiled release `app.exe` in `3m 51s` (`rustc 1.99.0`, `cargo 1.99.0`, `tauri-cli 2.13.0`) and ran `makensis` to produce `SIES Timetable Generator_1.2.0_x64-setup.exe` (`58.73 MiB`).
- **Config Fix Applied During Release:** Bumped `src-tauri/tauri.conf.json` `"version"` from `"1.0.0"` to `"1.2.0"` so upgrades cleanly increment over `1.0.0` without colliding filenames, and updated `scripts/build_desktop.ps1` to dynamically read `$tauriCfg.version` instead of hardcoding `1.0.0`.

---

## 3. Installation & Runtime Verification Checklist

| # | Check Item | Status | Evidence / How Verified |
| --- | --- | --- | --- |
| 1 | NSIS installer generation succeeds | **PASSED** | Generated `SIES Timetable Generator_1.2.0_x64-setup.exe` (`61,580,043 bytes`, SHA-256 verified) with zero errors. |
| 2 | Bundled private JRE starts backend JAR cleanly | **PASSED** | Launched `src-tauri\resources\jre\bin\java.exe --enable-native-access=ALL-UNNAMED -Djava.awt.headless=true -jar src-tauri\resources\backend\timetable-generator-1.0.0.jar --server 8080` inside isolated `%TEMP%\sies-release-verify-1.2.0` (`defaults/` copied) and on port `18080`. |
| 3 | `/api/health` responds successfully | **PASSED** | `200 OK` (`status: "UP"`, `jvm: 25.0.1`, `solver: "Google OR-Tools CP-SAT"`, `version: "9.11.4210"`). |
| 4 | Frontend production bundle loads without blank screen | **PASSED** | Verified live at `http://127.0.0.1:5173` (`vite preview` serving `frontend/dist/`) at `1366x860` with zero console errors. |
| 5 | School configuration & Weekday/Saturday timings work | **PASSED** | Verified `26 Classes`, `44 Teachers`, `25 Subjects`, `48 Periods/Wk`, and **Timetable Rules → Timings & Bell Schedule** (`07:30 AM` Weekday / `08:00 AM` Saturday + live `Timeline Preview`). |
| 6 | Timetable generation & solver diagnostics load | **PASSED** | Ran full 26-class solve (`FEASIBLE`, `35.93s`, `0` hard violations, `Quality: 88.6 / 100`, exact `5720 == 5720` telemetry Objective-to-Validator parity). Temporarily setting `H8=1` verified severity-sorted `Pre-Solve Feasibility Check Failed` (`INVALID_INPUT`) diagnostics cleanly. |
| 7 | Objective transparency & Scheduling Insights work | **PASSED** | Confirmed `S1`, `S2`, `S4` `IMPLEMENTED` and `S3`, `S5`, `S6` locked `NOT EVALUATED`; verified all Scheduling Insights overview, teacher workload, internal idle gaps (`537` internal vs `327` edge free), class distribution, subject placement, and substitution views. |
| 8 | Smart Editor, Preview & Undo/Redo work | **PASSED** | Tested Slot selection (`MONDAY P2`), destination highlighting, Smart Suggestions, Before/After Preview (`+0.2` Quality Delta, `S1–S6` impact split), Apply (`Rev 2`), Undo (`Rev 3`), Redo (`Rev 4`), and revision sync into Insights. |
| 9 | Export sync & file downloads work | **PASSED** | Tested `Sync Exports Now` (`Exports Synced (Rev 4)`), downloaded `SIES_Master_Timetable.xlsx` (`30,517 bytes`) and `Class_5-A_Timetable.pdf` (`4,724 bytes`) cleanly with confirmation banner. |
| 10 | Existing installation & user data preservation | **VERIFIED (Code + Non-Destructive Guard)** | Inspected `src-tauri/src/lib.rs` (`initialize_user_data_dir` only copies defaults when `!dst_path.exists()`), left `%LOCALAPPDATA%\SIES Timetable Generator` and `%APPDATA%\com.sies.timetable.desktop` untouched during automated checks. |
| 11 | Interactive NSIS GUI install click-through & native WebView2 window launch | **NOT AUTOMATED (Documented Limitation)** | Automated desktop UI driving was intentionally not executed over the host machine's existing `%LOCALAPPDATA%\SIES Timetable Generator` and `%APPDATA%\com.sies.timetable.desktop` user installation; verified instead via bundled `jlink` JRE + built `frontend/dist/` runtime. |
| 12 | Native JDK 21 runtime execution | **NOT RUN (Targeted `--release 21` on JDK 25)** | Host environment has JDK `25.0.1 LTS` (bundled into private JRE via `jlink`); compiled targeting Java `21` bytecode. |

---

## 4. Screenshot Documentation Index

Ten live application screenshots are saved under `release-documentation/screenshots/` (with descriptions in [release-documentation/screenshots/README.md](release-documentation/screenshots/README.md)):

1. `01_command_center.png` — Command Center dashboard (`Engine Online`, system readiness, metrics)
2. `02_rules_bell_schedule.png` — Timetable Rules Bell Schedule & Weekday/Saturday Timeline Preview
3. `03_soft_objectives_transparency.png` — Soft Objectives (`S1–S6`) active vs. locked `NOT EVALUATED` controls
4. `04_timetable_generation_telemetry.png` — 26-class Solve Success, Quality Index, and CP-SAT Telemetry (`5720 == 5720`)
5. `05_timetable_studio_grid.png` — Timetable Studio Class `V/A` interactive matrix & header badges
6. `06_smart_editor_preview.png` — Smart Edit Mode suggestions, destination highlights, and Before/After Preview
7. `07_export_panel.png` — Production Document Exporters (`Exports Synced (Rev 4)` + Class PDF download confirmation)
8. `08_scheduling_insights_overview.png` — Scheduling Insights Overview & S1–S6 Breakdown Table
9. `09_scheduling_insights_teachers.png` — Scheduling Insights Teacher Workload Histogram & Internal Idle Gaps detail
10. `10_solver_failure_diagnostics.png` — Live `H8` Pre-Solve Failure Diagnostics (`INVALID_INPUT`, `ERROR` items prioritized)
