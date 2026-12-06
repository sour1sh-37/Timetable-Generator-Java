# Smart Interactive Timetable Editor — Architecture Audit

**Document Scope:** Phase 0 Architecture Audit — Part A (Existing Editing Functionality), Part B (Smart Interactive Editor Feasibility), and Editor-Scoped Architecture & Dependencies (Part D)  
**Target Repository:** SIES Timetable Generator (`smart_editor_architecture_audit`)  
**Audit Mode:** Read-only source inspection (no source code, solver rules, UI layouts, or tests modified)

> **Evidence Classification Key**
> - **[CONFIRMED]**: Directly observed in repository source files, configuration, or tests.
> - **[ASSUMPTION]**: Operational or product-scope premise inferred where existing code is silent.
> - **[RECOMMENDATION]**: Proposed architectural design or engineering decision for implementation.

---

## 1. Executive Summary

**[CONFIRMED]** The existing application already includes a functional first-generation manual slot-swap workflow inside the React **Timetable Studio** view (`frontend/src/views/TimetableStudioView.tsx`), backed by two HTTP endpoints (`POST /api/schedule/edit/validate` and `POST /api/schedule/edit/apply` in `src/main/java/com/sies/timetable/server/TimetableHttpServer.java`) and authoritative full-schedule validation (`ScheduleValidator.validate` in `src/main/java/com/sies/timetable/validator/ScheduleValidator.java`).

However, source inspection reveals significant structural gaps between current capabilities and a Smart Interactive Timetable Editor:
1. **Only two-slot, intra-class swaps exist** — there is no direct cell editing (subject, teacher, or room), no cross-class edit, no teacher-perspective editing, and no multi-slot or batch operation.
2. **No `Room` domain model exists** — `ScheduleAssignment` has `(schoolClass, timeSlot, teacher, subject, allocation)` only; room concepts exist solely as `"Room: Standard X"` display strings and `"COMPUTER": "COMPUTER_LAB"` in `SchoolConfig.labResources`.
3. **Undo/Redo is ephemeral client-side React state** — `undoStack` and `redoStack` in `TimetableStudioView.tsx` are destroyed when navigating to any other tab/view (because `App.tsx` unmounts inactive views) and on application restart.
4. **No schedule persistence across restarts** — `TimetableHttpServer.latestResult` lives exclusively in JVM heap RAM.
5. **Apply/Undo/Redo synchronously rebuilds all disk exports** (`Excel`, `2 CSVs`, and `26 PDFs`) inside the HTTP request, creating latency risks against `TimetableApiClient`'s 10-second `AbortController` timeout.
6. **Two latent frontend bugs & one backend null-safety hazard** exist in the current edit/inspection path (recess-disabled period indexing in `getPeriodNumber`, row-only violation highlighting in `isHighlighted`, and unguarded `a.allocation().equals(alloc)` in `ScheduleValidator`).

---

## 2. Part A: Existing Editing Functionality (Source-Verified)

### 2.1 How Timetable Slots Are Selected and Edited

- **[CONFIRMED]** **React Frontend (`frontend/src/views/TimetableStudioView.tsx`)**:
  - Slot editing is gated by three conditions: `summary?.available` is true, `viewMode === 'class'`, and `activeTab === 'grid'` (`TimetableStudioView.tsx:521`).
  - Switching to `viewMode === 'teacher'` automatically forces `setIsEditMode(false)` (`TimetableStudioView.tsx:117-122`).
  - Clicking `"Edit Schedule"` toggles `isEditMode` and resets selection via `handleCancelSelection()` (`TimetableStudioView.tsx:523-533`).
  - Clicking a grid cell calls `handleCellClick(dayLabel, cIdx, cell, rowCells)` (`TimetableStudioView.tsx:283-345`):
    - Rejects clicks if `!isEditMode || viewMode !== 'class' || cell.isRecess`.
    - Maps column index `cIdx` to 1-indexed period number via `getPeriodNumber(rowCells, cIdx)` (`TimetableStudioView.tsx:275-281`).
    - **First click** populates `selectedSourceSlot` (`{ day, period, label, cell }`). Clicking the exact same slot again deselects (`lines 306-311`).
    - **Second click** populates `selectedTargetSlot` and immediately triggers `client.validateScheduleEdit(...)` (`lines 324-328`).
  - **Pre-solve Setup Editing (`frontend/src/views/SchoolSetupView.tsx`)**: Subject/faculty/allocation CRUD exists only pre-solve via `POST /api/setup/model`, which mutates `activeModel`, marks `scheduleStale = true`, and requires full CP-SAT regeneration.
- **[CONFIRMED]** **Legacy Swing GUI (`src/main/java/com/sies/timetable/gui/TimetableGridPanel.java`)**:
  - `DefaultTableModel.isCellEditable(int row, int column)` returns `false` (`TimetableGridPanel.java:52`). `ClassTimetableDialog.java` and `TeacherTimetableDialog.java` are strictly read-only viewers.

### 2.2 How Slot Swapping Currently Works

- **[CONFIRMED]** Executed in `TimetableHttpServer.computeEditedSchedule(Map<String, Object> req)` (`TimetableHttpServer.java:1627-1704`):
  - Resolves `classId` against `latestResult.reconciliationResult().classes()` by matching `getCanonicalName()`, `getDisplayName()`, or `getStandardDivisionName()`.
  - Parses `source: { day, period }` and `target: { day, period }` into `Day` enum values and `Period` objects from `latestResult.config().getPeriods()`.
  - Looks up `sa1 = latestResult.schedule().getAssignment(targetClass, d1, p1)` and `sa2 = latestResult.schedule().getAssignment(targetClass, d2, p2)`.
  - Throws `IllegalArgumentException` if `sa1 == null && sa2 == null`.
  - Copies all assignments from `latestResult.schedule().getAssignments()` except `sa1` and `sa2` into a new `ArrayList<ScheduleAssignment>()`.
  - Adds `sa1` (if non-null) at `new TimeSlot(d2, p2)` and `sa2` (if non-null) at `new TimeSlot(d1, p1)`, preserving `schoolClass`, `teacher`, `subject`, and `allocation`.
  - Constructs an immutable `new Schedule(newAssignments)`.
- **[CONFIRMED]** **Unused `operation` field**: `ScheduleEditRequest` (`frontend/src/api/types.ts:360-365`) declares `operation?: 'SWAP' | 'MOVE'`, and `HttpServerIntegrationTest.java:239, 318` sends `"operation": "SWAP"`, but `computeEditedSchedule` never reads `req.get("operation")` — it always performs a two-slot swap (which naturally behaves as a move only when one slot is empty/spare).

### 2.3 How Edit Validation Is Performed

- **[CONFIRMED]** **Two-Phase Validation**:
  1. **Preview validation**: `POST /api/schedule/edit/validate` (`ScheduleEditValidateHandler`, `TimetableHttpServer.java:1706-1749`) invokes `computeEditedSchedule(req)`, which executes `ScheduleValidator.validate(candidate, latestResult.reconciliationResult(), latestResult.config(), Collections.emptyList())` (`TimetableHttpServer.java:1699-1701`).
  2. **Commit-time re-validation**: `POST /api/schedule/edit/apply` (`ScheduleEditApplyHandler`, `TimetableHttpServer.java:1751-1810`) re-executes `computeEditedSchedule(req)` inside `synchronized (scheduleLock)`.
- **[CONFIRMED]** **Validation Response Shaping**:
  - `ScheduleEditValidateHandler` splits `res.validationResult().violations()` into `errors` (`severity == "HARD"`) and `warnings` (`severity == "SOFT"`) via `ViolationDetail.getFormattedSummary()`, returning `{ status: "SUCCESS", isValid, hardViolations, errors, warnings, qualityScore }`.
  - If `!res.validationResult().allHardConstraintsPassed()`, `ScheduleEditApplyHandler` rejects the edit with HTTP `400` (`{ status: "REJECTED", error, violations }`).
- **[CONFIRMED]** **Frontend Display Gap**: `TimetableStudioView.tsx:330-336` stores `res.warnings`, **but lines 754-787 never render `editValidation.warnings`**; only `errors` (when invalid) and `qualityScore` (when valid) are displayed.

### 2.4 How Changes Are Committed to the Timetable

- **[CONFIRMED]** `TimetableStudioView.handleApplySwap()` (`TimetableStudioView.tsx:353-388`) calls `client.applyScheduleEdit(req)`.
- **[CONFIRMED]** Backend (`TimetableHttpServer.java:1782-1794`) constructs a replacement `TimetableService.GenerationResult` with the new `Schedule` and `ScheduleValidationResult`, updates `volatile latestResult`, and synchronously executes `TimetableService.exportAll(...)` (`TimetableService.java:348-370`):
  - Writes `student_timetable.csv` (via `.tmp` + atomic `Files.move`),
  - Writes `teacher_timetable.csv` (via `.tmp` + atomic `Files.move`),
  - Writes `timetable.xlsx` (via `.tmp` + atomic `Files.move`),
  - Regenerates all 26 class PDFs in `output/pdf/` (`PdfTimetableExporter.exportAllClasses`).
- **[CONFIRMED]** Frontend then issues 3 sequential `GET` calls: `await fetchGrid()`, `await fetchSummary()`, and `await fetchValidation()` (`TimetableStudioView.tsx:377-379`).

### 2.5 Whether Undo and Redo Already Exist

- **[CONFIRMED]** **Yes, as volatile client-side session stacks for 2-slot swaps only**:
  - `undoStack` and `redoStack` (`useState<ScheduleEditRequest[]>([])`, `TimetableStudioView.tsx:103-104`).
  - `handleApplySwap` pushes the inverse swap `{ classId, source: req.target, target: req.source }` onto `undoStack` and clears `redoStack` (`lines 367-368`).
  - `handleUndo` (`lines 390-414`) and `handleRedo` (`lines 416-440`) replay the swap via `POST /api/schedule/edit/apply` (re-validating and re-exporting all disk files).
- **[CONFIRMED]** **Critical Limitations**:
  - Navigating away from Timetable Studio unmounts `TimetableStudioView` (`App.tsx:410-412`), **permanently wiping `undoStack` and `redoStack`**.
  - `HttpServerIntegrationTest.testScheduleEditAndUndoLifecycle` (`HttpServerIntegrationTest.java:254-373`) explicitly models undo only as a manual reverse-swap HTTP payload; the backend itself has zero undo/redo stack or history store.
  - Undo/Redo buttons are hidden outside `isEditMode && viewMode === 'class' && activeTab === 'grid'` (`TimetableStudioView.tsx:521, 535`).
  - No keyboard shortcuts (`Ctrl+Z` / `Ctrl+Y`), no batch/grouped undo, and no descriptive labels.

### 2.6 How Timetable Data Is Stored and Updated

| Layer | Component / File | Storage Mechanism | Mutability & Lifecycle |
| :--- | :--- | :--- | :--- |
| Domain Schedule | `Schedule.java` | `List<ScheduleAssignment>` + 3 `HashMap` indexes (`classTimeSlotMap`, `teacherTimeSlotMap`, `slotAssignmentsMap`) | **[CONFIRMED]** Immutable after construction; edits construct a brand new `Schedule`. |
| Slot Assignment | `ScheduleAssignment.java` | Java `record(schoolClass, timeSlot, teacher, subject, allocation)` | **[CONFIRMED]** Immutable; **no `room` field**. |
| Active Server State | `TimetableHttpServer.java:67-71` | `volatile GenerationResult latestResult`, `volatile boolean scheduleStale`, `ManualTimetableModel activeModel` | **[CONFIRMED]** In-JVM RAM only; guarded by `scheduleLock` during `/api/schedule/edit/apply`. |
| Config File | `config/school-config.yaml` via `ManualTimetableModel.persistScheduleToConfigFile` (`line 795`) | SnakeYAML write-back of `schedule` and `constraints` sections only | **[CONFIRMED]** Persists bell timings and constraint toggles/weights; **does NOT persist subjects, professors, allocations, or generated `Schedule`**. |
| Export Artifacts | `output/` via `TimetableService.exportAll` (`line 348`) & `ScheduleValidator.exportReports` (`line 743`) | `timetable.xlsx`, `student_timetable.csv`, `teacher_timetable.csv`, `pdf/*.pdf`, `validation_report.csv`, `quality_report.csv` | **[CONFIRMED]** `exportAll` updates Excel, CSVs, and PDFs on edit, **but does NOT refresh `validation_report.csv` or `quality_report.csv`**. |
| Frontend Cache | `App.tsx`, `TimetableStudioView.tsx`, `themeManager.ts` | React state (`currentGrid`, `summary`, `validation`, stacks); `localStorage` for theme & API URL only | **[CONFIRMED]** No schedule or edit history stored in `localStorage` or IndexedDB. |

### 2.7 How the Frontend Communicates Edits to the Java Backend

- **[CONFIRMED]** Loopback HTTP/JSON (`http://127.0.0.1:<port>`) managed by `TimetableApiClient` (`frontend/src/api/client.ts`). In Tauri desktop builds (`src-tauri/src/lib.rs`), Rust assigns `8080` or an ephemeral port, injects `window.__SIES_BACKEND_URL__`, and exposes `get_backend_url`.
- **[CONFIRMED]** Edit endpoints:
  - `TimetableApiClient.validateScheduleEdit` (`client.ts:275-281`) -> `POST /api/schedule/edit/validate`
  - `TimetableApiClient.applyScheduleEdit` (`client.ts:283-289`) -> `POST /api/schedule/edit/apply`
- **[CONFIRMED]** `TimetableApiClient.request()` (`client.ts:58-98`) enforces a hard **10-second `AbortController` timeout** (`line 61`) on every request, including `/api/schedule/edit/apply` (which synchronously regenerates Excel + 26 PDFs before responding).

### 2.8 How Hard Constraints and Soft Objectives Are Evaluated After Edits

- **[CONFIRMED]** Both preview and apply execute full-schedule `ScheduleValidator.validate(candidate, recResult, config, Collections.emptyList())` (`ScheduleValidator.java:83-699`):
  - **Hard constraints H1–H10**: All 10 rules are checked when enabled (H3, H4, H9 mandatory; H1, H2, H5, H6, H7, H8, H10 toggleable).
  - **H5 implementation detail**: `ScheduleValidator.java:327` and `HardConstraintBuilder.java:190` filter lab sessions using `ScheduleAssignment::isComputer` (`COMPUTER` / `COMP`), NOT `Subject.isRequiresLab()`, even though `SchoolConfig.labResources` and `Subject.requiresLab` exist.
  - **H9 implementation detail**: `ScheduleValidator.java:162` filters `a.allocation().equals(alloc)` (`TeachingAllocation.equals` compares integer `id`). Because `ScheduleAssignment` constructor (`ScheduleAssignment.java:16-21`) does not enforce `Objects.requireNonNull(allocation)`, any direct-edit assignment constructed with `allocation == null` would throw a `NullPointerException` during validation.
  - **Soft objectives S1–S6**: `ScheduleValidator` **only evaluates S1, S2, and S4** (`lines 532-669`). **S3, S5, and S6 are not evaluated** — they always emit `status="OPTIMIZED", violationCount=0, penaltyScore=0` (`lines 622-629, 671-687`). `overallQualityIndex` (`line 689`) computes `(totalHardViolations == 0) ? Math.max(50.0, 100.0 - (totalSoftPenalty / 500.0)) : 0.0`.

### 2.9 Whether Edits Persist After Navigation or Application Restart

- **[CONFIRMED]** **After Navigation (within same app session)**:
  - **Schedule state**: Persists in `TimetableHttpServer.latestResult` and is re-fetched when returning to Timetable Studio.
  - **Undo/Redo & Edit Mode**: **Lost immediately** upon navigating away from Timetable Studio (`App.tsx:410-412` unmounts `TimetableStudioView`).
- **[CONFIRMED]** **After Application / Backend Restart**:
  - **Schedule & Edits**: **Do NOT persist.** There is no serialized schedule file or database loaded at startup; `TimetableHttpServer` initializes with `latestResult = null` and `/api/schedule/summary` returns `available: false`. Previously exported files in `output/` remain on disk out of sync with the empty in-memory server state.

### 2.10 Confirmed Limitations & Defects in the Current Editing Workflow

1. **[CONFIRMED] Narrow edit scope**: Only 2-slot intra-class swaps in Class view; no Teacher-view editing, cross-class swaps, subject/teacher/room edits, or multi-slot/batch operations.
2. **[CONFIRMED] Ephemeral Undo/Redo & zero history**: No backend command stack, no persistence, no history timeline.
3. **[CONFIRMED] No restart persistence** for either generated/edited schedules or manual setup edits to subjects/professors/allocations.
4. **[CONFIRMED] Synchronous full-export bottleneck**: Every apply/undo/redo re-exports `timetable.xlsx`, 2 CSVs, and all 26 PDFs synchronously inside the HTTP request, risking the 10-second frontend timeout.
5. **[CONFIRMED] Stale disk validation CSVs**: `validation_report.csv` and `quality_report.csv` are not updated after manual edits.
6. **[CONFIRMED] Period-index bug when recess is disabled (`TimetableStudioView.tsx:275-281`)**: `TimetableService.getClassGrid` (`428-432`) inserts a `"NO BREAK"` cell with `isRecess=false` at the recess column when `isRecessEnabled(day)` is false (e.g., Saturday). `getPeriodNumber` searches for `c.isRecess`; when `-1`, it returns `cIdx + 1` instead of `cIdx` for post-recess columns, causing a +1 period offset on edit requests for non-recess days.
7. **[CONFIRMED] Violation-jump highlight bug (`TimetableStudioView.tsx:840-842`)**: `isHighlighted` checks only `highlightedCell.day` and ignores `highlightedCell.periodIndex`, highlighting the whole day row; additionally `handleNavigateToViolation` (`lines 250-257`) passes comma-joined `v.className` or `"FullName (CODE)"` `v.teacher` strings directly to `selectedClass`/`selectedTeacher` selectors without parsing canonical IDs.
8. **[CONFIRMED] Concurrency hazard on `latestResult`**: `ScheduleEditValidateHandler` (`line 1720`) reads `latestResult` outside `scheduleLock`, and `SolveStartHandler` sets `latestResult` without acquiring `scheduleLock`.
9. **[CONFIRMED] Soft warnings dropped in UI**: `editValidation.warnings` is populated (`line 334`) but never displayed.

---

## 3. Part B: Smart Interactive Editor — Feasibility Evaluation

### Architectural Invariant: Mandatory Protection Against Silent Side Effects

> **Strict Requirement:** *"The application must never silently modify unrelated timetable slots."*  
> **Strict Rule:** *"Do not modify the solver. Do not modify H1–H10 or S1–S6."*

**[RECOMMENDATION]** To uphold both guarantees:
1. **Explicit Operation Manifest**: Every edit operation (single swap, replacement, multi-slot chain, what-if diff, or batch action) must produce an explicit, inspectable `List<SlotChange>` (`classId, day, period, beforeAssignment, afterAssignment`) before commit. No backend handler may alter any slot outside the user-confirmed change list.
2. **H3 / H9 Reconciliation Contract for Direct Cell Edits**:
   - Swaps and cycle rotations preserve `TeachingAllocation` counts automatically, keeping **H9** satisfied.
   - Replacing a cell's subject or teacher *directly* (without a balancing swap) alters weekly period totals and triggers **H9** (and possibly **H3** if cleared) unless the edit is either:
     - **Balanced** by an explicit paired/multi-slot compensating edit shown to the user, OR
     - Performed via an explicit **Curriculum/Substitution Edit** that updates a cloned `ReconciliationResult`/`ManualTimetableModel` allocation or records an explicit temporary substitution (in Simulation / Assisted-Override mode with transparent H9/allocation delta reporting, never silently!).

---

### Feature 1: Direct Timetable Cell Editing (Subject, Teacher, or Clear/Spare)

- **Existing Functionality Reusable**:
  - `TimetableStudioView.tsx` cell click routing (`handleCellClick`), `Schedule` immutable builder pattern, `ScheduleValidator.validate(...)`, `ManualTimetableModel` subject/professor lookup.
- **Backend Changes Required**:
  - New `ScheduleEditorService` supporting typed edit operations (`SWAP`, `MOVE`, `REPLACE_SUBJECT_TEACHER`, `CLEAR_SLOT` when spare capacity exists).
  - Replace hardcoded `latestResult` mutations in `TimetableHttpServer` with `EditorSessionState`.
  - Add `null`-safe guard in `ScheduleValidator` or ensure every direct edit resolves/creates a valid `TeachingAllocation` reference (or maps substitution metadata cleanly).
- **Frontend Changes Required**:
  - Cell-level popover/drawer in `TimetableStudioView` (inside `isEditMode`) showing current assignment (`subject`, `teacher`, `allocation quota: scheduled/required`) and direct edit controls, triggered via click/context action without redesigning the grid.
- **Data Structures Involved**:
  - `EditOperation` (sealed union/DTO: `SwapOp`, `ReplaceCellOp`, `ClearSlotOp`, `MultiSlotOp`), `SlotCoordinate(classId, day, period)`, `SlotChange(coordinate, before, after)`.
- **Validation Requirements**:
  - Full H1–H10 validation via `ScheduleValidator`. Direct subject/teacher replacement *must* explicitly display any resulting H9 quota mismatch (`-1` on old allocation, `+1` on new allocation) and either guide the user to pick a compensating slot or require explicit confirmation to adjust `Allocation` / record a substitution.
- **Implementation Complexity**: **Medium** (the mechanics are straightforward, but preserving H9 quota integrity cleanly requires UX + allocation-tracking precision).
- **Potential Risks**:
  - `ScheduleValidator.java:162` throws `NullPointerException` if `sa.allocation()` is `null`.
  - Silently breaking `ReconciliationResult` totals vs `Schedule` counts if direct edits bypass `TeachingAllocation` reconciliation.

### Feature 2: Changing Subjects, Teachers, and Rooms

- **Existing Functionality Reusable**:
  - Subjects and teachers exist in `ReconciliationResult` (`subjects()`, `teachers()`, `allocations()`).
  - `SchoolConfig.labResources` maps `"COMPUTER" -> "COMPUTER_LAB"`, and `ScheduleValidator` checks H5 (`isComputer()`) and H4 (teacher clashes).
- **Backend Changes Required**:
  - **Subjects & Teachers**: Extend `ScheduleEditorService` to query valid subjects/teachers for a class and construct candidate `ScheduleAssignment`s. Support optional `SubstituteAssignment` or explicit `TeachingAllocation` adjustment when a teacher changes.
  - **Rooms (Currently Missing)**: Introduce a lightweight `Room` / `roomCode` model on `SchoolConfig` (e.g., default homeroom per `SchoolClass` such as `Room 5-A`, plus shared rooms like `COMPUTER_LAB`, `GROUND`, `ART_ROOM`) and optional `room` property on `ScheduleAssignment` (or a parallel `Map<SchoolClass, Map<TimeSlot, String>> roomAssignments` to avoid breaking existing 5-arg `ScheduleAssignment` callers/tests). Add room-collision checking as an **editor-level resource conflict check** alongside H5 (without altering H1–H10 definitions).
- **Frontend Changes Required**:
  - Searchable dropdowns inside the cell editor popover for Subject, Teacher (highlighting `isFreeTeacher` / available teachers at that slot), and Room (once backend room map exists).
  - Extend `TimetableCell` DTO (`TimetableService.java:64-71` & `types.ts:155-162`) with optional `room?: string` and `allocationId?: number` metadata.
- **Data Structures Involved**:
  - `RoomDefinition(code, name, capacity, shared)`, optional `roomCode` in `ScheduleAssignment` or `RoomOverlay`, updated `TimetableCell` DTO.
- **Validation Requirements**:
  - Teacher change: H4 (no double-booking), H1 (class teacher P1), H2 (consecutive lectures), H9 (allotment fulfillment or explicit substitution).
  - Subject change: H5 (lab capacity), H6/H7 (PE restrictions), H8 (daily activity limit), H10 (PE/Comp recess partition), H9.
  - Room change: Room exclusivity check (concurrent assignments <= room capacity).
- **Implementation Complexity**: **Medium–High** (Subject/Teacher is Medium; adding Rooms is High across model, config, exporters, and studio UI because no room entity exists today).
- **Potential Risks**:
  - Changing the `ScheduleAssignment` Java record signature directly breaks existing constructor calls across tests (`ScheduleValidatorTest`, `HttpServerIntegrationTest`) and solver extraction unless an overloaded constructor / default `null` or separate `roomMap` is used.

### Feature 3: Smart Replacement Suggestions

- **Existing Functionality Reusable**:
  - `Schedule.getTeacherAssignment(teacher, slot)` (`Schedule.java:53`), `Schedule.getAssignmentsAtSlot(slot)` (`line 82`), `ClassTeacherMapping.getFreeTeachers()` (`ClassTeacherMapping.java:29`), `ScheduleValidator.validate(...)`.
- **Backend Changes Required**:
  - New `POST /api/schedule/edit/suggestions` endpoint in `TimetableHttpServer` delegating to `ScheduleEditorService.suggestReplacements(schedule, recResult, config, classId, day, period, goal)`.
  - Candidate generator for a given target slot:
    1. **Same-class swap partners**: Every other slot `(d2, p2)` in the same class whose swap passes H1–H10, ranked by soft-score delta (`S1, S2, S4` + new analytics metrics).
    2. **Free/Available replacement teachers** at `(d, p)`: Teachers not teaching at `(d, p)` (prioritizing `isFreeTeacher` or same-subject teachers) who wouldn't violate H2 (consecutive limit).
    3. **3-way swap cycles** (optional Assisted mode): If no direct 2-slot swap exists, find minimal 3-slot intra-class or 2-class cycle swaps and return the **exact list of all slots involved** for explicit confirmation.
- **Frontend Changes Required**:
  - `"Smart Suggestions"` panel inside the Studio edit drawer showing ranked options with badges (`0 Hard Conflicts`, `+Quality Delta`, `Teachers Affected`). Clicking a suggestion populates the preview card (never auto-applies silently).
- **Data Structures Involved**:
  - `ReplacementSuggestion(id, suggestionType, title, changes: List<SlotChange>, hardValid, hardViolations, qualityBefore, qualityAfter, softDeltaBreakdown, rationale)`.
- **Validation Requirements**:
  - Every returned suggestion must be pre-verified by `ScheduleValidator.validate(...)` and guaranteed not to mutate any unlisted slots.
- **Implementation Complexity**: **Medium**.
- **Potential Risks**:
  - Evaluating every possible 2-class or 3-way swap naively across 1,248 slots can become expensive ($O(N^2)$ calls to `ScheduleValidator`); must use fast incremental pre-filtering (teacher availability + H6/H7/H8 bitmasks) before running full `ScheduleValidator.validate` on top candidates.

### Feature 4: Drag-and-Drop Editing

- **Existing Functionality Reusable**:
  - `TimetableStudioView.tsx` table grid (`lines 815-889`), `getPeriodNumber` (once fixed for non-recess days), `/api/schedule/edit/validate` (or batch destination check).
- **Backend Changes Required**:
  - No mandatory new backend endpoint beyond destination feasibility map (Feature 5) + edit validation/apply; however, fast cached destination lookup makes drag-over responsiveness instant (<5ms).
- **Frontend Changes Required**:
  - Attach native HTML5 Drag-and-Drop (`draggable={isEditable}`, `onDragStart`, `onDragOver`, `onDrop`, `onDragEnd`) or Pointer Events onto `.timetable-cell.is-editable` in `TimetableStudioView.tsx`.
  - Keep existing click-to-swap intact for keyboard/accessibility parity!
  - Fix `getPeriodNumber` recess-column bug first so Saturday/non-recess drops hit the exact period.
- **Data Structures Involved**:
  - `DragPayload { sourceClassId, sourceDay, sourcePeriod, assignmentSummary }`, precomputed `DestinationFeasibilityMap`.
- **Validation Requirements**:
  - Drop must **not** skip validation: invalid drops are either blocked visually on `onDragOver` (based on Feature 5 feasibility map) or open the before-and-after preview with exact hard violation reasons.
- **Implementation Complexity**: **Low–Medium** (zero new libraries needed; native HTML5 DnD works in WebView2/Tauri).
- **Potential Risks**:
  - Accidental drops on scroll/touchpads if there is no preview/confirmation gate or easy Undo.
  - Dragging across different classes requires either a master/multi-class split view or dropping onto a staging tray (cannot drag directly onto another class's invisible grid in single-class view).

### Feature 5: Conflict-Aware Destination Highlighting

- **Existing Functionality Reusable**:
  - `ScheduleValidator` rules H1–H10, `Schedule.getTeacherAssignment`, `Schedule.getAssignmentsAtSlot`, CSS classes in `studio.css` (`is-source-selected`, `is-target-selected`, `is-highlighted`).
- **Backend Changes Required**:
  - New `POST /api/schedule/edit/destinations` (or `GET /api/schedule/edit/feasibility?classId=...&day=...&period=...`) returning feasibility status for every slot in the target class (e.g., 48 slots):
    - Evaluates swapping `(d1, p1)` with every `(d2, p2)` in `targetClass`.
    - Returns `{ valid: boolean, severity: 'OPTIMAL' | 'VALID_WITH_PENALTY' | 'BLOCKED', qualityDelta: number, primaryReason: string, violatedConstraints: string[] }` per slot.
  - Performance note: Evaluating 48 swaps of a single class against `ScheduleValidator.validate` is ~48 evaluations (~15–40ms total in Java), or <2ms with fast incremental checks + full validation on feasible slots.
- **Frontend Changes Required**:
  - Trigger `fetchDestinations` on first click (`selectedSourceSlot`) or `onDragStart`.
  - Render CSS visual states on grid cells (`is-dest-optimal` jade, `is-dest-warning` amber, `is-dest-blocked` muted/crimson with lock/conflict tooltip showing `primaryReason`).
- **Data Structures Involved**:
  - `DestinationStatus(day, period, feasible, impactGrade, qualityDelta, hardViolationCodes, summaryReason)`.
- **Validation Requirements**:
  - Feasibility classification must match `ScheduleValidator.validate` 100% — never show a slot as green/valid if `/api/schedule/edit/apply` would reject it.
- **Implementation Complexity**: **Medium**.
- **Potential Risks**:
  - Divergence between fast pre-check logic and `ScheduleValidator` if logic is duplicated; must share a single backend validator or run `ScheduleValidator` directly for the ~48 slots of the active class.

### Feature 6: Multi-Slot Editing

- **Existing Functionality Reusable**:
  - `Schedule` immutable reconstruction pattern, `ScheduleValidator.validate`.
- **Backend Changes Required**:
  - Extend `ScheduleEditorService` to accept an ordered or atomic `List<SlotChange>` / `MultiSlotEditRequest` (e.g., selecting 2+ cells to rotate `A -> B -> C -> A`, swapping an entire day's period column across classes, or staging multiple independent slot edits before validating as one atomic candidate `Schedule`).
- **Frontend Changes Required**:
  - Multi-selection state (`selectedSlots: SlotSelection[]` via `Shift+Click` / `Ctrl+Click` or staging queue) in `TimetableStudioView.tsx`.
  - Staging tray showing queued slot changes and combined validation result.
- **Data Structures Involved**:
  - `MultiSlotEditRequest(operations: List<EditOperation>, previewOnly: boolean)`, `AtomicTransactionResult(changes: List<SlotChange>, validationResult, qualityDelta)`.
- **Validation Requirements**:
  - **Crucial benefit**: Two edits that are individually invalid (e.g., breaking H9 or temporary teacher clash) can become 100% valid when validated *together* as one atomic multi-slot transaction! Validation must run on the **combined post-transaction `Schedule`**, and fail atomically if any hard constraint fails.
- **Implementation Complexity**: **Medium–High**.
- **Potential Risks**:
  - Complex UI selection mental model if not clearly separated from simple 2-slot click-to-swap; invalid partial selection states must never corrupt the live schedule.

### Feature 7: Undo and Redo

- **Existing Functionality Reusable**:
  - `TimetableStudioView.tsx` has client `undoStack`/`redoStack` UI buttons (`lines 537-557`) and `Undo2`/`Redo2` icons.
- **Backend Changes Required**:
  - Move the authoritative Undo/Redo stacks **from React component state to the Java backend (`ScheduleEditorService`)**!
  - Store `Deque<ScheduleRevision>` (snapshots or inverse `List<SlotChange>` + `ScheduleValidationResult` + timestamp + summary) inside the backend session, exposed via `POST /api/schedule/edit/undo` and `POST /api/schedule/edit/redo` and `GET /api/schedule/edit/history`.
  - Persist stacks to JSON (`edit_history.json`) so Undo/Redo survives both view navigation AND application restarts.
  - Decouple heavy file export (`TimetableService.exportAll`) or make PDF regeneration asynchronous/on-demand/affected-class-only so undo/redo completes in <50ms instead of several seconds.
- **Frontend Changes Required**:
  - Remove volatile `useState` stacks in `TimetableStudioView.tsx`; bind Undo/Redo buttons (plus `Ctrl+Z` / `Ctrl+Y` keyboard shortcuts) to backend endpoints and display stack counts across view navigation.
- **Data Structures Involved**:
  - `ScheduleRevision(revisionId, parentRevisionId, timestamp, mode, description, changes: List<SlotChange>, qualityBefore, qualityAfter, scheduleSnapshot)`.
- **Validation Requirements**:
  - Reverting to a prior revision restores its exact `Schedule` and `ScheduleValidationResult` (and if `ReconciliationResult` changed, validates against current `recResult` before restoring).
- **Implementation Complexity**: **Medium**.
- **Potential Risks**:
  - Re-solving or regenerating (`POST /api/solve/start`) must either reset the revision branch or record a `"Regenerated Baseline"` revision checkpoint so Undo doesn't silently apply stale slot edits onto a newly generated schedule.

### Feature 8: Edit History

- **Existing Functionality Reusable**:
  - `ScheduleValidator.ViolationDetail`, `ScheduleEditApplyResponse`, Jackson Databind (already in `pom.xml:81-84`).
- **Backend Changes Required**:
  - Maintain an append-only timeline of `ScheduleRevision` records in `ScheduleEditorService`, persisted via Jackson JSON (`<outputDir>/session/history.json`).
  - Expose `GET /api/schedule/edit/history` and `POST /api/schedule/edit/revert?revisionId=...` (jump back to any checkpoint by creating a revert revision or resetting head cleanly).
- **Frontend Changes Required**:
  - Collapsible `"Edit History"` drawer/panel inside Timetable Studio showing chronological entries (timestamp, human summary e.g. `"Swapped 5-A Mon P3 (MATHS) ↔ Mon P4 (ENG)"`, quality delta `+0.4`, number of slots changed) and `"Restore Checkpoint"` action.
- **Data Structures Involved**:
  - `EditHistoryEntry(revisionId, createdAt, actionType, summary, affectedClasses, affectedTeachers, slotChanges, qualityBefore, qualityAfter, isCurrentHead)`.
- **Validation Requirements**:
  - Restoring an older checkpoint validates compatibility against active `SchoolConfig` / `ReconciliationResult` (in case rules/setup changed after the edit, i.e., `scheduleStale == true`).
- **Implementation Complexity**: **Low–Medium** (once Feature 7's backend revision model is in place).
- **Potential Risks**:
  - Unbounded memory/JSON growth if full 1,248-assignment `Schedule` objects are stored naively per revision; mitigate by storing compact slot diffs (`List<SlotChange>`) + baseline snapshot (or capping history depth e.g. 200 revisions).

### Feature 9: What-If Scheduling

- **Existing Functionality Reusable**:
  - `Schedule` is immutable (`Schedule.java:9-16`).
  - `CpSatTimetableSolver.solve(...)` (`CpSatTimetableSolver.java:54`) takes `(recResult, config)` and returns a new `SolverResult` without mutating inputs.
  - `ManualTimetableModel` can be cloned/serialized via DTO (`buildModelDto`) or copy constructor.
- **Backend Changes Required**:
  - Introduce `WhatIfSandboxManager` managing isolated `SandboxSession(sandboxId, baseSchedule, workingSchedule, sandboxModel, sandboxConfig, validationResult, revisionStack)` completely isolated from `TimetableHttpServer.latestResult` and disk exports!
  - Support two kinds of What-If:
    1. **Edit-based What-If**: Clone current `Schedule` into a sandbox; perform swaps, replacements, multi-slot edits, or batch edits; inspect impact & analytics; then either **Commit to Live Schedule** (`applySandbox`) or **Discard** (`deleteSandbox`).
    2. **Solver-based What-If** ("What if H1 is disabled?" / "What if teacher workload changes?"): Clone `ManualTimetableModel` / `SchoolConfig`, run `CpSatTimetableSolver.solve(...)` into the sandbox, compare metrics side-by-side against live `latestResult`. Note: `CpSatTimetableSolver.activeSolverInstance` is currently a static singleton (`line 45`), so concurrent background live + sandbox solves must be serialized or refactored to an instance-scoped `CpSolver` reference.
- **Frontend Changes Required**:
  - Mode banner in Timetable Studio indicating `"Simulation Sandbox Active — Changes Not Published"`, plus `"Compare vs Live"`, `"Commit to Live Schedule"`, and `"Discard Simulation"` buttons.
- **Data Structures Involved**:
  - `SandboxSession`, `ScheduleComparisonDiff(addedOrModifiedSlots, hardViolationDelta, softPenaltyDelta, qualityDelta, teacherLoadDeltas)`.
- **Validation Requirements**:
  - Sandboxed edits must NEVER write to `output/timetable.xlsx`, CSVs, PDFs, or `config/school-config.yaml` until explicitly committed by the user!
- **Implementation Complexity**: **High** (especially Solver-based What-If with model/config cloning and side-by-side diffing; Edit-based What-If is Medium).
- **Potential Risks**:
  - Accidentally triggering `TimetableService.exportAll` or `persistScheduleToConfigFile` during sandbox operations.
  - Out-of-memory or CPU contention if multiple CP-SAT solver instances run simultaneously.

### Feature 10: Before-and-After Previews

- **Existing Functionality Reusable**:
  - `TimetableStudioView.tsx:720-805` already renders a `.swap-preview-card` comparing Slot 1 and Slot 2!
  - `ScheduleValidator.validate` returns full `ConstraintCheck` and `ViolationDetail` lists for any candidate schedule.
- **Backend Changes Required**:
  - Extend `/api/schedule/edit/validate` (and new preview endpoints) to return a structured `EditPreviewDto`:
    - `slotDiffs`: exact before/after per touched `(class, day, period)` slot,
    - `before` vs `after` `qualityIndex`, `totalHardViolations`, `totalSoftPenalty`,
    - `constraintDeltas`: per-rule `(S1, S2, S4, H1..H10)` penalty/violation change,
    - `resolvedViolations` (violations eliminated by this edit) vs `introducedViolations` (new hard/soft violations),
    - `affectedTeacherGridsDelta` (before/after daily periods & gaps for every teacher involved in the swap/edit).
- **Frontend Changes Required**:
  - Enhance `.swap-preview-card` to render side-by-side `Before -> After` cells (for all affected slots, including affected teacher rows), quality delta pill (`98.4 -> 99.1 (+0.7)`), and previously ignored `warnings` / soft-constraint changes.
- **Data Structures Involved**:
  - `EditPreviewDto`, `SlotDiffItem`, `ConstraintDeltaItem`, `TeacherImpactSummary`.
- **Validation Requirements**:
  - Preview must compute diff deterministically against the exact current head revision (`revisionId` optimistic concurrency check so stale previews cannot be committed blindly).
- **Implementation Complexity**: **Low–Medium**.
- **Potential Risks**:
  - Stale preview if user switches tabs or edits elsewhere before clicking Apply — mitigated via `baseRevisionId` check on Apply.

### Feature 11: Impact Analysis

- **Existing Functionality Reusable**:
  - `ScheduleValidator` checks, `Schedule.getAssignmentsForTeacherAndDay`, `Schedule.getAssignmentsForClassAndDay`.
- **Backend Changes Required**:
  - New `ImpactAnalysisService.compare(Schedule before, Schedule after, ReconciliationResult recResult, SchoolConfig config)` computing:
    1. **Hard constraint delta** (newly broken or resolved H1–H10 rules).
    2. **Soft objective delta** (S1, S2, S4 exact penalty delta + newly measured S3/S5/S6 analytics metrics such as teacher idle gaps, daily load variance, and core-subject clustering).
    3. **Ripple effect summary**: Which teachers' daily schedules changed (e.g., `"Teacher MP: Mon load 5 -> 4, Tue load 4 -> 5, idle gaps 1 -> 0"`), which classes were touched, and whether lab/PE rules were affected.
- **Frontend Changes Required**:
  - Expandable `"Impact Analysis"` breakdown inside the Preview card and Simulation comparison panel.
- **Data Structures Involved**:
  - `ScheduleImpactReport(qualityBefore, qualityAfter, qualityDelta, hardDelta, softPenaltyDelta, teacherImpacts, classImpacts, newViolations, resolvedViolations)`.
- **Validation Requirements**:
  - Must inspect both Class and Teacher perspectives of every touched slot so hidden teacher-side fatigue or idle-gap regressions are surfaced before commit.
- **Implementation Complexity**: **Medium**.
- **Potential Risks**:
  - Confusing users if soft-objective metrics in Impact Analysis conflict with the unimplemented S3/S5/S6 stubs in `ScheduleValidator` — must clearly distinguish authoritative H1–H10 / S1–S2–S4 validation scores from extended advisory analytics!

### Feature 12: Manual, Assisted, and Simulation Editing Modes

- **Existing Functionality Reusable**:
  - `isEditMode` boolean state in `TimetableStudioView.tsx:83`.
- **Backend Changes Required**:
  - Mode-aware validation/execution flags in `ScheduleEditorService`:
    - **MANUAL**: Direct user-driven edits (swap/move/replace) validated strictly against H1–H10; blocks commit on hard violations; minimal hints.
    - **ASSISTED**: Enables conflict-aware destination highlighting (Feature 5), smart replacement suggestions (Feature 3), and impact scoring (Feature 11) for every click/drag; user still confirms every change explicitly.
    - **SIMULATION**: Routes all edits into an isolated `WhatIfSandboxSession` (Feature 9) with non-destructive experimentation, optional constraint-relaxation probing (for testing temporary scenarios without modifying live H1–H10 config), and explicit `Commit` / `Discard` actions.
- **Frontend Changes Required**:
  - Replace binary `Edit Schedule` toggle with a segmented mode selector when editing (`Manual | Assisted | Simulation`) inside the Studio toolbar.
- **Data Structures Involved**:
  - `EditorMode = 'MANUAL' | 'ASSISTED' | 'SIMULATION'`, `EditorSessionState(mode, activeSandboxId, headRevisionId)`.
- **Validation Requirements**:
  - `MANUAL` and `ASSISTED` modes must never allow committing hard-constraint violations to the live schedule. `SIMULATION` mode may allow staging temporary intermediate states (with clear red violation badges) to let users complete multi-step repairs before committing, but **Commit to Live** must still enforce `allHardConstraintsPassed == true`.
- **Implementation Complexity**: **Medium** (orchestration layer tying together Features 3, 5, 9, 10, 11).
- **Potential Risks**:
  - Mode confusion if Simulation mode isn't visually unmistakable from Live editing (risk of user thinking simulated edits were exported).

### Feature 13: Batch Replacement

- **Existing Functionality Reusable**:
  - `Schedule` immutable construction, `ScheduleValidator.validate`, `ClassTeacherMapping.getFreeTeachers()`.
- **Backend Changes Required**:
  - New `POST /api/schedule/edit/batch/preview` and `POST /api/schedule/edit/batch/apply` supporting scoped batch transformations such as:
    - **Teacher Substitution for a Day/Range** (e.g., `"Teacher AAK absent Monday — find valid replacements or move periods across Monday slots"`).
    - **Subject/Teacher Reassignment across Selected Slots** (e.g., replace teacher `T1` with `T2` across specified classes/periods).
    - **Bulk Slot Shift / Swap**.
  - Preview computes the **exact exhaustive `List<SlotChange>`** and full `ScheduleImpactReport`. Nothing outside the previewed list is ever modified.
- **Frontend Changes Required**:
  - `"Batch Operations"` modal/drawer in Studio with target filter (Teacher / Class / Day / Subject), replacement rule, mandatory full-diff preview table with per-conflict badges, and single atomic `"Apply All Valid Changes"` confirmation (recorded as a single atomic `ScheduleRevision` for 1-click Undo!).
- **Data Structures Involved**:
  - `BatchEditRequest(operationType, filterCriteria, replacementParams, allowPartial)`, `BatchEditPreviewResponse(matchedSlots, proposedChanges, unresolvableSlots, impactReport)`.
- **Validation Requirements**:
  - Atomic validation via `ScheduleValidator.validate`; must never partially mutate `latestResult` if rejected, and must clearly report any slots that cannot be replaced without hard-constraint clashes.
- **Implementation Complexity**: **High** (especially automated absence-coverage / teacher-substitution matching).
- **Potential Risks**:
  - Long processing time if batch export (`TimetableService.exportAll`) runs synchronously; requires decoupled/background export and >10s client timeout handling for batch endpoints.
  - High blast radius if users apply bulk replacements without reviewing every row — mandatory diff preview + single-revision Undo mitigates this completely.

---

## 4. Editor Architecture & Dependency Audit Summary (Part D Alignment)

### 4.1 Frontend Components to Extend
- **[RECOMMENDATION]** Split `frontend/src/views/TimetableStudioView.tsx` (currently 1,096 lines) into modular subcomponents while preserving the 5-destination navigation (`AppShell`, `Sidebar`, `tokens.css`):
  - `EditToolbar` (mode selector: `Manual | Assisted | Simulation`, Undo/Redo/History buttons, Publish Exports status)
  - `EditableTimetableGrid` (click + HTML5 DnD, fixed recess period indexing, destination feasibility styling, fixed cell-level violation highlight)
  - `CellEditorPopover` & `SmartSuggestionsPanel`
  - `EditPreviewAndImpactPanel` (before/after cells, quality delta, warnings, teacher ripple effects)
  - `EditHistoryDrawer` & `SimulationBanner`
  - `BatchReplacementModal`
- **[RECOMMENDATION]** Lift `editorSession` / `activeSandbox` awareness into `App.tsx` (or fetch from backend `GET /api/schedule/edit/history` on mount) so navigating away from Studio never destroys Undo/Redo or active Simulation state.
- **[CONFIRMED]** Extend `frontend/src/api/client.ts` and `types.ts`: remove or raise the hardcoded 10-second `AbortController` timeout (`client.ts:61`) for export/batch/what-if calls.

### 4.2 Java Services & Models to Extend / Introduce
- **[CONFIRMED]** Reuse as-is: `Schedule`, `ScheduleValidator`, `InputValidator`, `AllocationReconciler`, `SchoolConfig`, `ManualTimetableModel`, `TimetableService.getClassGrid`, `TimetableService.getTeacherGrid`.
- **[RECOMMENDATION]** Refactor `TimetableHttpServer.java` (currently 1,874 lines) by extracting editor routes into dedicated handlers delegating to new services:
  - `ScheduleEditorService`: manages `EditorSession`, `ScheduleRevision` history, single/direct/multi-slot/batch edit execution, destination feasibility, smart suggestions, and `scheduleLock` synchronization across both solver and editor mutations.
  - `WhatIfSandboxService`: manages isolated `SandboxSession`s without touching `latestResult` or disk exports.
  - `SchedulePersistenceService`: serializes/loads `active_schedule.json` and `edit_history.json` (plus optional `setup_model.json`) via existing Jackson `ObjectMapper`.
- **[RECOMMENDATION]** Extend `TimetableService`:
  - Decouple in-memory edit commit from heavy `exportAll(...)` disk writes (provide fast `exportSingleClassPdf(...)`, asynchronous export refresh, or dirty-export indicator + explicit `"Sync / Export All"` alongside background export) and refresh `validation_report.csv` & `quality_report.csv` via `ScheduleValidator.exportReports(...)` when exporting after edits.
  - Guard `ScheduleAssignment.allocation()` against `null` in `ScheduleValidator.java:162` (or require non-null synthetic/reconciled `TeachingAllocation` in editor service).

### 4.3 API Endpoints to Modify or Create

| Endpoint | Status | Purpose & Required Change |
| :--- | :--- | :--- |
| `POST /api/schedule/edit/validate` | **Modify (Additive)** | Return `before` vs `after` metrics, `slotDiffs`, `teacherImpacts`, `baseRevisionId`, and support generalized `EditOperation` payloads while staying 100% backward-compatible with `{ classId, source, target, operation }`. |
| `POST /api/schedule/edit/apply` | **Modify (Additive)** | Record `ScheduleRevision` in backend undo/history stack, enforce `baseRevisionId` check (optional for legacy callers), decouple blocking 26-PDF export (add `?syncExports=false` or async export flag, defaulting safely for existing tests). |
| `POST /api/schedule/edit/destinations` | **New** | Return feasibility & quality-delta map for all candidate destination slots given a selected slot/cell. |
| `POST /api/schedule/edit/suggestions` | **New** | Return ranked smart replacement / swap suggestions with exact slot diffs. |
| `POST /api/schedule/edit/undo` / `redo` | **New** | Authoritative backend Undo/Redo returning updated summary, revision head, and stack sizes. |
| `GET /api/schedule/edit/history` / `POST /api/schedule/edit/revert` | **New** | Retrieve chronological edit history & restore any revision checkpoint. |
| `POST /api/schedule/edit/batch/preview` & `apply` | **New** | Preview and atomically commit bulk/batch replacements. |
| `/api/schedule/sandbox/*` (`create`, `edit`, `compare`, `commit`, `discard`) | **New** | Isolated What-If simulation lifecycle without altering live timetable or disk outputs. |
| `POST /api/export/sync` / `GET /api/export/status` | **New** | Explicit or background synchronization of Excel/CSVs/26 PDFs + validation CSVs. |

### 4.4 Persistence & Dependencies Assessment
- **[CONFIRMED]** **No new dependencies required**: `pom.xml` already includes `jackson-databind:2.17.2` and `snakeyaml:2.2`; `frontend/package.json` includes React 19, TypeScript 6, and Lucide React. Native HTML5 Drag-and-Drop and Pointer Events eliminate any need for external DnD packages.
- **[RECOMMENDATION]** **JSON file persistence** under the existing writable app-data directory (`%APPDATA%\com.sies.timetable.desktop\` in packaged Tauri mode via `src-tauri/src/lib.rs:281-309`, or `<outputDir>/session/` in dev mode):
  - `active_schedule.json` (serialized assignments + reconciliation snapshot + config reference + revision ID)
  - `edit_history.json` (compact `List<ScheduleRevision>` diffs)
  - `setup_model.json` (full `ManualTimetableModel` snapshot so setup edits to subjects/professors/allocations also survive restarts!)
  - Avoid adding SQLite/H2 unless multi-user concurrent access or complex ad-hoc SQL querying is later required; JSON via Jackson needs zero `jlink` or Maven dependency changes.
