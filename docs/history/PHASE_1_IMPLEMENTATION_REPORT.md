# Phase 1 Implementation Report — Smart Interactive Timetable Editor Foundations

## 1. Summary of Scope Delivered

Phase 1 upgrades the SIES Timetable Generator interactive editing capabilities while preserving all existing solver logic (`CpSatTimetableSolver`), hard/soft constraint definitions (`H1`–`H10`, `S1`–`S6`), two-slot swapping, session Undo/Redo, Class & Faculty views, and export formats (`.xlsx`, CSV, PDF).

Features outside Phase 1 scope (drag-and-drop editing, multi-slot batch edits, persistent edit history, what-if simulation mode, and Scheduling Intelligence analytics) were intentionally deferred to later phases.

---

## 2. Defects Fixed

### A. Non-Recess Day Period Indexing (`frontend/src/utils/studioUtils.ts`, `frontend/src/views/TimetableStudioView.tsx`)
- **Root Cause**: `TimetableService.getClassGrid` inserts a placeholder cell (`mainText: "---"`, `subText: "NO BREAK"`, `fullText: "NO BREAK"`, `isRecess: false`, `isFree: true`) at the recess column when `config.isRecessEnabled(day)` is `false`, and `"---"` placeholders for periods exceeding `config.getDailyPeriods(day)`. Previously, `getPeriodNumber` in `TimetableStudioView.tsx` checked only `c.isRecess`, shifting post-recess periods on non-recess days (such as Saturday) off by `+1` and failing to ignore inactive trailing periods.
- **Fix**: Extracted `getPeriodNumber(rowCells, cIdx, headers, dailyPeriods, dayLabel)` into `frontend/src/utils/studioUtils.ts`. It returns `null` for recess/break placeholders (`isRecess`, `"RECESS"`, `"NO BREAK"`) and inactive slots, resolves exact 1-indexed periods from `headers[cIdx + 1]` (`Period <N>`), provides a break-column-counting structural fallback, and caps against `dailyPeriods[day]`.

### B. Diagnostic Violation Navigation & Cell Highlighting (`frontend/src/utils/studioUtils.ts`, `frontend/src/views/TimetableStudioView.tsx`, `ScheduleEditorService.java`, `TimetableHttpServer.java`)
- **Root Cause**: `isHighlighted` checked only `highlightedCell.day` (ignoring `periodIndex`, highlighting an entire day row); `handleNavigateToViolation` failed on display names vs. canonical class IDs (`"V/A"` vs. `"VA"` vs. `"5-A"`), comma-separated multi-class conflicts (`"V/A, V/B"`), range period strings (`"P2-P4"`), and `"Full Name (CODE)"` teacher labels; and `fetchGrid` cleared `highlightedCell` immediately upon grid fetch after navigation.
- **Fix**:
  - Backend `ScheduleEditorService.enrichValidationViolations` attaches `affectedClassIds`, `affectedTeacherCodes`, and `affectedSlots` (`day`, `dayEnum`, `period`) to `/api/schedule/validation` violation items.
  - Frontend `parseViolationTargets`, `resolveClassIdFromList`, `resolveTeacherCodeFromList`, and `isCellHighlighted` match exact `(day, periodIndex)` pairs, fix `selectedClass` initialization against canonical `summary.classes`, avoid clearing highlights inside `fetchGrid`, and render a switchable multi-class banner (`violationContextBanner`) when a violation spans multiple classes.

### C. Null-Safe Allotment Validation (`src/main/java/com/sies/timetable/validator/ScheduleValidator.java`)
- **Root Cause**: `ScheduleValidator.validate` dereferenced `sa.allocation().equals(alloc)` inside H9, S1, and S2 checks, risking a `NullPointerException` on synthetic or incomplete `ScheduleAssignment` instances with `allocation == null`.
- **Fix**: Replaced repeated filter passes with a single-pass `scheduledCountsByAlloc` accumulation in H9, explicitly collecting assignments with `saAlloc == null || !expectedAllocs.contains(saAlloc)` into `unlinkedAssignments` and reporting structured `H9` `ViolationDetail` items (`"Unlinked Assignment Allotment"`). Updated S1 and S2 checks to use `Objects.equals(sa.allocation(), a)`.
- **Regression Test**: Added `ScheduleValidatorTest.testNullAndUnknownAllocationDoesNotThrowNpeAndReportsH9`.

### D. Validation Warnings Exposure (`frontend/src/views/TimetableStudioView.tsx`, `frontend/src/views/studio.css`)
- **Fix**: Added a distinct amber `.swap-validation-warnings` panel beneath the hard-constraint validation result in the review card so `editValidation.warnings`, `preview.newWarnings`, and `preview.resolvedWarnings` are always displayed to administrators instead of being silently discarded.

---

## 3. Backend Editing Architecture & Decoupled Exports

### `ScheduleEditorService` (`src/main/java/com/sies/timetable/service/ScheduleEditorService.java`)
- Centralized interactive editing, state lifecycle (`latestResult`, `scheduleStale`, `generationInProgress`, `currentRevision`, `exportedRevision`), locking (`scheduleLock` and `exportLock`), destination evaluation, smart replacement suggestions, and immutable before-and-after previews.
- **Concurrency Safety**:
  - Edit operations (`validateSwapEdit`, `applySwapEdit`, `evaluateDestinations`, `suggestReplacements`) acquire `scheduleLock` and reject edits with `ConcurrentEditException` (HTTP `409 Conflict`) whenever `generationInProgress` is `true` or when `applySwapEdit` receives a stale `expectedRevision`.
  - Candidate evaluations operate on immutable schedule copies produced by `buildSwappedSchedule(...)`, leaving the committed `latestResult` untouched until `applySwapEdit` succeeds and all hard constraints pass.
- **Decoupled Export Synchronization**:
  - `applySwapEdit` commits the validated schedule in memory, increments `currentRevision`, submits an asynchronous refresh on a dedicated single-thread `exportExecutor` (`triggerAsyncExportSync()`), and returns immediately with `revision`, `exportsSynced: false`, `exportsPending: true`, and full `EditPreview`.
  - `ensureExportsSynced()` synchronizes under `exportLock` using `exportedRevision` vs. `currentRevision`, guaranteeing that `ExportDownloadHandler` (`GET /api/export/download`), `ExportOpenFolderHandler` (`POST /api/export/open-folder`), and `ExportSyncHandler` (`POST /api/export/sync`) always serve exports matching the latest committed revision.
  - `TimetableService.exportAll` now uses `atomicReplaceFile` (`ATOMIC_MOVE` with `REPLACE_EXISTING` fallback) when swapping temp files into `student_timetable.csv`, `teacher_timetable.csv`, and `timetable.xlsx`, preventing transient delete/move races on Windows while background export refreshes run; it also invokes `ScheduleValidator.exportReports` when `valResult != null`.

### HTTP Endpoints (`src/main/java/com/sies/timetable/server/TimetableHttpServer.java`)
- Refactored `ScheduleSummaryHandler`, `ScheduleClassGridHandler`, `ScheduleTeacherGridHandler`, `ScheduleValidationHandler`, `ScheduleEditValidateHandler`, `ScheduleEditApplyHandler`, `SolveStartHandler`, `ExportDownloadHandler`, and `ExportOpenFolderHandler` to coordinate through `ScheduleEditorService`.
- **New Endpoints**:
  - `POST /api/schedule/edit/destinations` — Evaluates every active destination slot for `(classId, source)` using `ScheduleValidator.validate` and classifies each as `SOURCE`, `VALID`, `VALID_WITH_WARNING`, `VALID_WITH_PENALTY`, or `INVALID` with `summaryReason`, `errors`, `warnings`, `newWarnings`, and deltas.
  - `POST /api/schedule/edit/suggestions` — Evaluates candidate swaps/moves for `(classId, source)` with optional `preferredSubject`, `preferredTeacherCode`, and `limit`, filters out all hard-constraint violations (tracking counts in `rejectedCountsByRule`), ranks valid candidates using context match, new warnings resolved/added, soft penalty delta, and quality delta, and attaches `reasons` and full `EditPreview` per candidate.
  - `GET /api/export/status` — Returns `ExportStatus` (`available`, `exportsSynced`, `syncing`, `currentRevision`, `exportedRevision`, `lastError`).
  - `POST /api/export/sync` — Synchronously ensures exports on disk match `currentRevision`.
- **Enriched Responses**:
  - `POST /api/schedule/edit/validate` and `POST /api/schedule/edit/apply` include a structured `preview` (`EditPreview`) detailing `affectedEntries`, `affectedTeachers`, `qualityBefore`/`After`/`Delta`, `softPenaltyBefore`/`After`/`Delta`, `softObjectiveImpacts`, `newWarnings`, and `resolvedWarnings`, plus optimistic concurrency `expectedRevision` support (`409` on mismatch).
  - `GET /api/schedule/summary`, `GET /api/schedule/class`, and `GET /api/schedule/teacher` expose `revision` and `dailyPeriods` (plus `exportsSynced` and `exportSyncing` on summary).

---

## 4. Frontend Smart Editor Integration

- **API Types & Client** (`frontend/src/api/types.ts`, `frontend/src/api/client.ts`):
  - Added typed Phase 1 DTOs (`EditPreview`, `DestinationEvaluation`, `DestinationsResponse`, `ReplacementSuggestion`, `SuggestionsResponse`, `ExportStatus`, enriched `ViolationDetailItem` & `ScheduleSummaryResponse`).
  - Added `ApiError` carrying HTTP status codes (`409` conflict handling) and configurable request timeouts (`60s` for `syncExports`).
- **Studio Workflow** (`frontend/src/views/TimetableStudioView.tsx`, `frontend/src/views/studio.css`):
  - Selecting Slot 1 in Edit Mode fetches `/api/schedule/edit/destinations` and `/api/schedule/edit/suggestions` in parallel with `AbortController` cancellation on deselection or view/class changes.
  - Renders conflict-aware destination CSS highlights (`is-dest-valid`, `is-dest-warning`, `is-dest-penalty`, `is-dest-invalid`), concise delta badges, explanatory tooltips, and a color legend bar.
  - Displays ranked **Smart Replacement Suggestions** with subject filter input (`Filter by subject`); clicking a suggestion opens the validation review card with **Before & After Edit Preview** and requires explicit confirmation before applying.
  - Displays export sync badge and `"Sync Exports Now"` action in the Exporters panel while preserving Undo/Redo, Class/Faculty toggle, and download links.

---

## 5. Modified and Created Files

### Created
- `src/main/java/com/sies/timetable/service/ScheduleEditorService.java`
- `src/test/java/com/sies/timetable/ScheduleEditorServiceTest.java`
- `frontend/src/utils/studioUtils.ts`
- `frontend/tests/studioUtils.test.mjs`
- `PHASE_1_IMPLEMENTATION_REPORT.md`

### Modified
- `src/main/java/com/sies/timetable/validator/ScheduleValidator.java`
- `src/main/java/com/sies/timetable/service/TimetableService.java`
- `src/main/java/com/sies/timetable/server/TimetableHttpServer.java`
- `src/test/java/com/sies/timetable/ScheduleValidatorTest.java`
- `src/test/java/com/sies/timetable/HttpServerIntegrationTest.java`
- `frontend/src/api/types.ts`
- `frontend/src/api/client.ts`
- `frontend/src/views/TimetableStudioView.tsx`
- `frontend/src/views/studio.css`

---

## 6. Verification Results (Executed After Final Source Edits)

### Backend (`mvn test`)
- Command: `mvn test` (with `JAVA_HOME=C:\Program Files\Java\jdk-25`)
- Result: **77 tests run, 0 failures, 0 errors, 0 skipped — BUILD SUCCESS** (`03:34 min`):
  - `ConstraintConfigurationTest`: 7/7 passed
  - `DynamicStructureSolverTest`: 2/2 passed
  - `EndToEndSolverTest`: 1/1 passed
  - `ExcelTimetableExporterTest`: 1/1 passed
  - `HttpServerIntegrationTest`: 16/16 passed (includes Phase 1 endpoints, `409` revision conflict, `/api/export/sync`, `/api/export/download?type=student_csv`, enriched violations)
  - `NormalizationTest`: 2/2 passed
  - `OptionalHardConstraintToggleTest`: 8/8 passed
  - `ReconciliationTest`: 5/5 passed
  - `ScheduleEditorServiceTest`: 5/5 passed (suggestions filtering/ranking, destination classification, immutable preview & non-recess Saturday period bounds, concurrency locking & revision conflict, decoupled apply + export sync)
  - `ScheduleValidatorTest`: 4/4 passed (includes null/unlinked `allocation` H9 regression test)
  - `SolverPerformanceBenchmarkTest`: 3/3 passed
  - `TeachingPeriodsFlowTest`: 20/20 passed
  - `TimetableServiceTest`: 3/3 passed

### Frontend Lint, Build & Unit Tests
- `npm run lint` (`oxlint`): Exit code `0` — `0 errors`, `6 pre-existing warnings` (none in files added or modified in Phase 1).
- `npm run build` (`tsc -b && vite build`): Exit code `0` — clean production bundle built in `576 ms`.
- `node --test frontend/tests/studioUtils.test.mjs`: Exit code `0` — `4 tests run, 4 passed, 0 failed` (verifies recess vs. `NO BREAK` period resolution, class/teacher identifier normalization, multi-class/range violation parsing, and exact `(day, periodIndex)` highlighting).
