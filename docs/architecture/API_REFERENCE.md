# SIES Timetable Generator — Local Loopback HTTP API Reference

All routes are served strictly on **`127.0.0.1`** (default port `8080`, or ephemeral port assigned by Tauri / tests) with CORS enabled for local frontend origins. Bad field types or out-of-range constraint values return **HTTP `400`** JSON (`{"status":"ERROR","error":...}`), stale edit/repair revisions return **HTTP `409`**, and missing schedules return **HTTP `404`**.

---

## 1. System, Workspace & Configuration

| Method & Route | Handler (`TimetableHttpServer`) | Description |
|---|---|---|
| `GET /api/health` | `HealthHandler` | JVM runtime stats, OR-Tools version, listening port, status `"UP"`, API version `"1.3.0"`. |
| `GET /api/config` | `ConfigHandler` | Active loaded `SchoolConfig` summary. |
| `POST /api/workspace/detect` | `WorkspaceDetectHandler` | Scans folder `{"path": "..."}` for Excel allotments and `constraints.csv`. |
| `GET /api/model/preset` | `ModelPresetHandler` | Institutional 2026–27 SIES preset metadata. |
| `POST /api/model/validate` | `ModelValidateHandler` | Runs spreadsheet parsing + reconciliation + `InputValidator` checks on workspace path. |
| `GET, POST /api/setup/model` | `SetupModelHandler` | Reads or atomically updates full `ManualTimetableModel` (classes, subjects, faculty, bell schedule, constraints); persists YAML & marks active schedule stale. |
| `POST /api/setup/reset` | `SetupResetHandler` | Resets `ManualTimetableModel` to official SIES 2026–27 preset & persists YAML. |
| `GET, POST /api/setup/validate` | `SetupValidateHandler` | Validates active `ManualTimetableModel` structure, periods, recess, class sums, workloads. |
| `GET, POST /api/constraints` | `ConstraintsHandler` | Reads or updates `H1`–`H10` / `S1`–`S6` configuration (`S1`/`S2`/`S4` weights `0..500`, mandatory invariants guarded, `S3`/`S5`/`S6` clamped to `NOT_IMPLEMENTED` / weight `0`). |
| `POST /api/admin/shutdown` | `ShutdownHandler` | Cancels active solve/repair if needed and cleanly shuts down the loopback server. |

---

## 2. Timetable Solving & Diagnostics

| Method & Route | Handler | Description |
|---|---|---|
| `POST /api/solve/start` | `SolveStartHandler` | Starts background virtual-thread solver (`{"mode": "preset"}` or `{"mode": "workspace", "folder": "..."}`). |
| `GET /api/solve/status` | `SolveStatusHandler` | Live job status (`IDLE`, `RUNNING`, `COMPLETED`, `FAILED`, `CANCELLED`), step `0..7`, percent, elapsed seconds. |
| `POST /api/solve/cancel` | `SolveCancelHandler` | Triggers `CpSatTimetableSolver.cancelActiveSolve()` cleanly. |
| `GET /api/solve/diagnostics` | `SolveDiagnosticsHandler` | Latest solver telemetry, outcome classification, and structured diagnostic items (including assumption-core conflicts on infeasibility). |

---

## 3. Schedule Views, Analytics & Exports

| Method & Route | Handler | Description |
|---|---|---|
| `GET /api/schedule/summary` | `ScheduleSummaryHandler` | Revision number, stale flag, class/teacher lists, `totalHardViolations`, `qualityIndex`, history & export sync status. |
| `GET /api/schedule/class?classId=...` | `ScheduleClassHandler` | Formatted grid rows/cells, per-slot protections for that class, history & export status. |
| `GET /api/schedule/teacher?teacherCode=...` | `ScheduleTeacherHandler` | Faculty timetable grid for specified teacher code. |
| `GET /api/schedule/validation` | `ScheduleValidationHandler` | Independent `ScheduleValidator` report (`checks`, hard/soft `violations`, `overallQualityIndex`). |
| `GET /api/analytics/summary` | `AnalyticsSummaryHandler` | School overview KPIs & objective breakdown (`S1`–`S6`). |
| `GET /api/analytics/classes` | `AnalyticsClassesHandler` | Class-level distribution, free slots, and balance metrics. |
| `GET /api/analytics/teachers` | `AnalyticsTeachersHandler` | Teacher weekly load, daily span, and advisory `internalIdleGaps`. |
| `GET /api/analytics/subjects` | `AnalyticsSubjectsHandler` | Subject weekly counts and spread coverage. |
| `GET /api/analytics/workload` | `AnalyticsWorkloadHandler` | Workload histogram & free-teacher substitution index (`day`, `period` queryable). |
| `GET /api/export/download?type=...` | `ExportDownloadHandler` | Downloads binary `excel`, `pdf` (requires `classId`), `student_csv`, or `teacher_csv` matching latest revision. |
| `POST /api/export/open-folder` | `ExportOpenFolderHandler` | Opens Windows Explorer / desktop file browser on the active output directory. |
| `POST /api/export/sync` | `ExportSyncHandler` | Immediately regenerates Excel, PDFs, and CSVs to match current revision. |
| `GET /api/export/status` | `ExportStatusHandler` | Export synchronization state (`currentRevision`, `exportedRevision`, `exportsSynced`). |

---

## 4. Smart Editor, Protections & Adaptive Conflict Repair

| Method & Route | Handler | Description |
|---|---|---|
| `POST /api/schedule/edit/validate` | `ScheduleEditValidateHandler` | Dry-run validation (`SWAP`, `MOVE`, `PLACE`), returns hard conflicts, affected entities, and `S1`–`S6` deltas. |
| `POST /api/schedule/edit/apply` | `ScheduleEditApplyHandler` | Transactional edit apply with `expectedRevision` (`409` on mismatch); updates undo/redo history & schedules export sync. |
| `POST /api/schedule/edit/undo` | `ScheduleEditUndoHandler` | Reverts latest edit or applied repair (`expectedRevision` check). |
| `POST /api/schedule/edit/redo` | `ScheduleEditRedoHandler` | Re-applies undone edit or repair. |
| `POST /api/schedule/edit/destinations` | `ScheduleEditDestinationsHandler` | Evaluates every destination slot on the selected class grid (`VALID`, `HARD_CONFLICT`, `LOCKED`, `SAME_SUBJECT_NOOP`, etc.). |
| `POST /api/schedule/edit/suggestions` | `ScheduleEditSuggestionsHandler` | Returns ranked valid non-redundant replacement candidates (self/no-op/duplicate allocations filtered out). |
| `GET, POST /api/schedule/protections` | `ScheduleProtectionsHandler` | Queries or sets slot protection level (`FLEXIBLE`, `PROTECTED`, `HARD_LOCK`). |
| `POST /api/schedule/repair/preview` | `ScheduleRepairPreviewHandler` | Executes `AdaptiveRepairSolver` preview (`proposalId`, strategy, moved slots, before/after conflict classification, independent validation). Never mutates active timetable. |
| `POST /api/schedule/repair/cancel` | `ScheduleRepairCancelHandler` | Stops running `AdaptiveRepairSolver` search. |
| `POST /api/schedule/repair/apply` | `ScheduleRepairApplyHandler` | Validates candidate & `expectedRevision` (`409` on stale), commits atomically, syncs exports. |
| `POST /api/schedule/repair/reject` | `ScheduleRepairRejectHandler` | Discards pending proposal without touching active schedule. |
