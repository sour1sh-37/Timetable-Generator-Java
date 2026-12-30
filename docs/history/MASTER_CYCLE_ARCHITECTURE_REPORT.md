# SIES TIMETABLE GENERATOR — MASTER CYCLE ARCHITECTURE & CODE QUALITY REPORT

**Cycle Phase:** Phase 5 — Architecture, Maintainability and Code Quality Audit  
**Repository State:** Branch `adaptive_scheduling_conflict_repair`  

---

## 1. Subsystem Boundary Assessment

### Backend (`com.sies.timetable`, 51 Java source files, `--release 21`)
- **`model/`**: Domain entities (`Day`, `Period`, `TimeSlot`, `Subject`, `Teacher`, `SchoolClass`, `TeachingAllocation`, `Schedule`, `ManualTimetableModel`) cleanly capture scheduling inputs, assignments, and atomic YAML config serialization.
- **`config/`**: `SchoolConfig` centralizes YAML parsing, bell schedule computation, mandatory vs. optional `H1`–`H10` invariants, and evaluated (`S1`, `S2`, `S4`) vs. unevaluated (`S3`, `S5`, `S6`) soft objective flags.
- **`parser/` & `reconciliation/`**: Spreadsheet ingestion (`StandardwiseParser`, `TeacherwiseParser`, `ClassTeacherListParser`, `ConstraintsCsvParser`) reconciles into canonical `AllocationReconciler.ReconciliationResult`.
- **`solver/`**: Cleanly separates hard feasibility (`HardConstraintBuilder`), soft objective terms (`SoftConstraintBuilder`), two-phase full solver (`CpSatTimetableSolver`), and 3-tier hybrid conflict repair (`AdaptiveRepairSolver`).
- **`validator/` & `service/`**: `ScheduleValidator` and `InputValidator` verify constraints independently from CP-SAT. `TimetableService` orchestrates batch solve + exports; `ScheduleEditorService` manages transactional revisions, undo/redo stacks, slot protection (`FLEXIBLE`, `PROTECTED`, `HARD_LOCK`), smart replacements, and repair proposal lifecycle; `ScheduleAnalyticsService` & `SolverDiagnosticsService` compute pure derived analytics and failure cores.
- **`exporter/` & `server/`**: Exporters (`ExcelTimetableExporter`, `PdfTimetableExporter`, `StudentTimetableCsvExporter`, `TeacherTimetableCsvExporter`) generate print-ready artifacts cleanly. `TimetableHttpServer` exposes 34 loopback endpoints on `127.0.0.1` backed by virtual threads.

### Frontend (`frontend/src/`, 35 TypeScript/CSS modules, Vite 8 + React 19 + TypeScript 6)
- **`api/`**: Typed DTOs (`types.ts`) and unified `TimetableApiClient` + `ApiError` (`client.ts`).
- **`utils/`**: Deterministic pure logic helpers (`softObjectiveState.ts`, `plainLanguage.ts`, `studioUtils.ts`, `constraintDefaults.ts`, `themeManager.ts`, `colorUtils.ts`), covered directly by 13 Node test assertions (`frontend/tests/*.test.mjs`).
- **`components/` & `views/`**: Lazy-loaded heavy workspace views (`SchoolSetupView`, `TimetableRulesView`, `GenerateTimetableView`, `TimetableStudioView`, `SettingsModal`) inside `AppShell` (`Sidebar`, `TopNavigation`, `FooterBar`), keeping main initial JS bundle compact (`275.54 kB`, gzip `83.80 kB`).

### Desktop Layer (`src-tauri/`)
- Embedded launcher (`lib.rs`) extracts/provisions writable `app_data_dir`, selects available loopback port (`8080` or ephemeral fallback), spawns bundled private `jre\bin\java.exe`, polls `/api/health`, injects actual bound port via `window.__SIES_BACKEND_URL__`, and sends `/api/admin/shutdown` cleanly on exit.

---

## 2. Targeted Refactors & Quality Hygiene Performed

1. **Shared Input Coercion Guard (`TimetableHttpServer.requireInt`)**: Replaced fragile raw `((Number) ...).intValue()` casts in `applyConstraintsMap` and `SetupModelHandler` with a strict integer coercion helper checking `Double.isFinite` and whole-integer bounds before mutating `ManualTimetableModel`.
2. **Complexity Reduction in `S4` Builder (`SoftConstraintBuilder.java`)**: Replaced $O(|T| \times |D| \times |C| \times |A|)$ nested loops with a single pre-indexed `Map<Teacher, List<int[]>> teacherAllocIndices` pass ($O(|A|)$).
3. **Eliminated All React Linter Warnings (`oxlint`: `4 -> 0` warnings)**: Updated initial async data loads (`CommandCenterView`, `TimetableRulesView`, `GenerateTimetableView`) and modal state synchronization (`SettingsModal`) to avoid synchronous `setState` inside `useEffect`, achieving `0 warnings, 0 errors` across all 35 files (`681 ms`).
4. **Non-Blocking Studio Error Handling (`TimetableStudioView.tsx`)**: Replaced 14 synchronous `window.alert(...)` error dialogs with a dismissable inline banner (`data-testid="edit-error-notice"`, `role="alert"`), preserving confirmation prompts only for explicit destructive resets (`SchoolSetupView`, `TimetableRulesView`).

---

## 3. Observations Left Unchanged (By Design)

- `TimetableHttpServer.java` (~2,970 lines) and `SchoolSetupView.tsx` (~3,560 lines) remain monolithic single-module handlers/views. Splitting them into multiple files was intentionally deferred because doing so adds high merge churn across all 34 HTTP routes and multi-tab form state without measurable correctness or latency benefit in this release cycle.
- External dependencies (`OR-Tools 9.11.4210`, `POI 5.2.5`, `OpenPDF 1.3.39`, `SnakeYAML 2.2`, `Jackson 2.17.2`, `Tauri 2.12.1`) are unchanged and offline-only.
