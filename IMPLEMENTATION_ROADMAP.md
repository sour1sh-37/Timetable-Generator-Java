# Smart Interactive Editor & Scheduling Intelligence — Phased Implementation Roadmap

**Document Scope:** Phase 0 Architecture Audit — Part D (Architecture & Dependency Strategy) & Part E (Phased Implementation Plan)  
**Target Repository:** SIES Timetable Generator (`smart_editor_architecture_audit`)  
**Companion Audits:**
- [SMART_EDITOR_ARCHITECTURE_AUDIT.md](file:///C:/Users/souri/.gemini/antigravity/worktrees/Time%20Table%20generator-GIT/smart_editor_architecture_audit/SMART_EDITOR_ARCHITECTURE_AUDIT.md)
- [SCHEDULING_INTELLIGENCE_AUDIT.md](file:///C:/Users/souri/.gemini/antigravity/worktrees/Time%20Table%20generator-GIT/smart_editor_architecture_audit/SCHEDULING_INTELLIGENCE_AUDIT.md)

> **Evidence Classification Key**
> - **[CONFIRMED]**: Directly verified from repository source files, tests, or build scripts.
> - **[ASSUMPTION]**: Operational constraint or product behavior assumed for planning.
> - **[RECOMMENDATION]**: Recommended sequencing, architecture, or verification strategy.

---

## 1. Architectural Assessment & Sequencing Justification

### 1.1 Confirmed Prerequisites & Architectural Constraints
Before expanding features, source inspection identified **four structural bottlenecks** in the existing codebase:
1. **[CONFIRMED] Synchronous Disk Export Inside Edit Apply (`TimetableHttpServer.java:1791`)**: `POST /api/schedule/edit/apply` runs `TimetableService.exportAll(...)` (regenerating `timetable.xlsx`, 2 CSVs, and 26 PDFs) synchronously before responding, while `TimetableApiClient.request()` (`frontend/src/api/client.ts:61`) aborts any request exceeding **10 seconds**. Rapid direct edits, undo/redo, or batch replacements will time out unless exports are decoupled (background/explicit sync or affected-class-only PDF refresh).
2. **[CONFIRMED] Ephemeral Client-Only Undo/Redo (`TimetableStudioView.tsx:103-104`) & Volatile Schedule RAM (`TimetableHttpServer.java:67`)**: Client `undoStack: ScheduleEditRequest[]` only understands `{ classId, source, target }` swaps and is destroyed whenever `App.tsx:410-412` unmounts `TimetableStudioView`. Extending editing to direct cell edits or multi-slot operations *before* moving undo/history to the backend would immediately break existing Undo/Redo.
3. **[CONFIRMED] No `Room` Domain Model (`ScheduleAssignment.java:9-15`) & H9 `null`-Allocation Hazard (`ScheduleValidator.java:162`)**: `ScheduleAssignment` lacks a `room` field, and `ScheduleValidator.java:162` calls `a.allocation().equals(alloc)` without null checks.
4. **[CONFIRMED] Two Existing UI Bugs Affecting Slot Accuracy**:
   - `getPeriodNumber` (`TimetableStudioView.tsx:275-281`) miscalculates post-recess period indices on days where recess is disabled (`NO BREAK` cell has `isRecess: false`).
   - `isHighlighted` (`TimetableStudioView.tsx:840-842`) highlights the whole day row instead of the specific `periodIndex`, and `handleNavigateToViolation` (`lines 250-257`) fails when `v.className` has multiple classes or `v.teacher` includes `"FullName (CODE)"`.

### 1.2 Recommended Sequence Adjustment vs. Prompt Suggested Order

The prompt suggested Phases 1–7 in the order:
*(1) Direct editing & smart suggestions → (2) Conflict-aware validation & change previews → (3) Undo, redo & edit history → (4) Drag-and-drop & multi-slot editing → (5) Scheduling intelligence & workload analytics → (6) What-if simulation & batch operations → (7) Integration, performance & packaging.*

**[RECOMMENDATION]** Preserve the 7-phase scope **with two targeted architectural adjustments** justified directly by codebase dependencies:
1. **Pull Foundation Fixes, Backend Revision/Undo & Conflict-Aware Feasibility Ahead of Direct Cell Mutation (Adjusting Phases 1–3)**:
   - **Why**:
     - You cannot offer *Smart replacement suggestions* (Phase 1) without the *Conflict-aware feasibility evaluator* (Phase 2).
     - You cannot safely add *Direct cell editing / subject-teacher-room changes* (Phase 1) while Undo/Redo is still a volatile React `ScheduleEditRequest[]` swap array (Phase 3) — doing so would immediately break Undo/Redo and leave edits non-persistent.
   - **Adjusted Sequencing**:
     - **Phase 1**: Backend Editor Foundation, Conflict-Aware Destination Engine, Bug Fixes & Smart Suggestions (keeps existing 2-slot swaps working, adds destination highlighting + smart swap/substitute suggestions + before/after previews).
     - **Phase 2**: Backend Undo/Redo, Revision Persistence & Direct Cell Editing (moves Undo/Redo + JSON persistence to `ScheduleEditorService`, decouples heavy disk export, then enables safe direct subject/teacher/optional-room editing with H9 reconciliation).
     - **Phase 3**: Enhanced Impact Analysis, Mode Switcher (`Manual | Assisted`), & Pre-Publish Change Previews (unifies teacher ripple effects, soft-objective deltas, and optimistic revision locking).
     - *(Alternatively, if keeping strict Phase 1/2/3 titles, execute Phase 3's backend command stack & persistence as **Phase 1.0** prerequisite before enabling direct cell edits in **Phase 1.1**.)*
2. **Share Read-Only Analytics Core Early (Phases 3 ↔ 5)**:
   - `ScheduleAnalyticsService` (teacher daily loads, idle gaps, subject spacing, free-teacher matrices) is completely read-only and independent of editing UI. Implementing its core metric calculators in Phase 2/3 lets **Impact Analysis** and **Smart Suggestions** reuse the exact same numbers as **Phase 5 Scheduling Intelligence**, avoiding duplicated logic.

Below, the roadmap maps clearly to **Phases 1–7** showing the exact recommended execution flow, dependencies, reusable components, new work, and verification gates.

---

## 2. Detailed Phased Implementation Plan

### Phase 1: Editor Foundation, Conflict-Aware Feasibility & Smart Suggestions
*Goal: Fix slot-coordinate defects, build the backend feasibility/suggestion engine, add conflict-aware destination highlighting, and establish the `ScheduleEditorService` boundary without altering H1–H10, S1–S6, or `CpSatTimetableSolver`.*

- **Confirmed Reusable Assets**:
  - `Schedule.java` (immutable assignment maps), `ScheduleValidator.java` (H1–H10 & S1/S2/S4 validation), `ClassTeacherMapping.getFreeTeachers()`, `TimetableStudioView.tsx` cell grid & `.swap-preview-card`.
- **Backend Work**:
  1. Extract edit routing out of `TimetableHttpServer.java` into `ScheduleEditorService` + dedicated `ScheduleEditHttpHandler`s.
  2. Synchronize `latestResult` reads/writes under `scheduleLock` across `SolveStartHandler`, `ScheduleEditValidateHandler`, and `ScheduleEditApplyHandler`.
  3. Implement `POST /api/schedule/edit/destinations`: evaluates all slots in the selected class (and optionally candidate free teachers) for swapping/moving the selected `(classId, day, period)` slot, returning `{ feasible, grade, qualityDelta, hardViolationCodes, reason }`.
  4. Implement `POST /api/schedule/edit/suggestions`: ranks top valid intra-class swaps and available/free-teacher replacements with exact `List<SlotChange>` and projected quality delta.
  5. Guard `ScheduleValidator.java:162` against `null` `TeachingAllocation` (or ensure editor service never produces null allocations).
- **Frontend Work**:
  1. Fix `getPeriodNumber` (`TimetableStudioView.tsx:275-281`) to respect fixed column headers / recess column position even on days where recess is disabled (`NO BREAK`).
  2. Fix violation highlight (`isHighlighted` at `lines 840-842`) to check `periodIndex` and resolve canonical `classId`/`teacherCode` in `handleNavigateToViolation`.
  3. Add destination highlighting CSS states (`is-dest-optimal`, `is-dest-warning`, `is-dest-blocked`) on `.timetable-cell.is-editable` when a source slot is picked.
  4. Render `SmartSuggestionsPanel` inside the Studio edit bar and render `editValidation.warnings` (currently dropped at `lines 754-787`).
- **Dependencies & Risks**:
  - Risk of slow destination checks if 48+ full `ScheduleValidator.validate` calls allocate excess objects -> mitigate with fast pre-filter (teacher busy + H6/H7/H10 check) before `ScheduleValidator.validate`.
- **Verification Gate**:
  - `HttpServerIntegrationTest` passes all 15 existing tests + new tests for `/api/schedule/edit/destinations`, `/api/schedule/edit/suggestions`, and non-recess day period indexing.

---

### Phase 2: Backend Undo/Redo, Schedule Persistence, Decoupled Exports & Direct Cell Editing
*Goal: Replace volatile frontend undo stacks with persistent backend revision history, decouple blocking PDF/Excel exports, and enable safe direct cell editing (subject, teacher, and optional room overlay) while upholding H3/H9 and zero silent side effects.*

- **Confirmed Reusable Assets**:
  - `jackson-databind:2.17.2` (`pom.xml:81`), `TimetableService.exportAll` atomic CSV/Excel moves (`TimetableService.java:353-367`), `SchoolConfig.labResources`, `ManualTimetableModel` subject/professor lists.
- **Backend Work**:
  1. Create `SchedulePersistenceService` using Jackson JSON to save/load:
     - `<outputDir>/session/active_schedule.json`
     - `<outputDir>/session/edit_history.json`
     - `<outputDir>/session/setup_model.json`
     Auto-restore on `TimetableHttpServer` startup if files exist and match current config.
  2. Implement `ScheduleRevision` command stack inside `ScheduleEditorService` (`undo()`, `redo()`, `getHistory()`, `revertToRevision(id)`) with endpoints:
     - `POST /api/schedule/edit/undo`
     - `POST /api/schedule/edit/redo`
     - `GET /api/schedule/edit/history`
     - `POST /api/schedule/edit/revert`
  3. Decouple `TimetableService.exportAll` from synchronous edit apply/undo:
     - Update in-memory schedule immediately (<50ms), mark `exportsDirty = true`, refresh CSVs or affected class PDFs quickly, and expose `POST /api/export/sync` + `GET /api/export/status` (while keeping `?syncExports=true` default or backward-compatible flag for `HttpServerIntegrationTest`). Also invoke `ScheduleValidator.exportReports(...)` during export sync so `validation_report.csv` and `quality_report.csv` stay current.
  4. Implement **Direct Cell Editing** (`EditOperation`: `SWAP`, `MOVE`, `REPLACE_TEACHER`, `REPLACE_SUBJECT_AND_TEACHER`, `CLEAR_SLOT`) and optional **Room Overlay**:
     - Add lightweight `RoomRegistry` / `roomOverrides` map (default homerooms e.g. `Std V/A`, plus `COMPUTER_LAB`, `GROUND`, etc.) without breaking `ScheduleAssignment`'s 5-arg signature.
     - For direct subject/teacher replacement: compute explicit H9 allotment delta (`oldAlloc -1`, `newAlloc +1`), suggest compensating slot(s) to preserve H9, and **never** silently alter any other slot.
- **Frontend Work**:
  1. Remove `undoStack` / `redoStack` `useState` from `TimetableStudioView.tsx`; wire Undo/Redo buttons + `Ctrl+Z` / `Ctrl+Y` shortcuts + `EditHistoryDrawer` to backend history endpoints (persists across view navigation and restarts!).
  2. Add `CellEditorPopover` in Studio Edit Mode allowing direct selection of Subject, Teacher (highlighting free/H2-safe teachers), and Room, plus `"Publish / Sync Exports"` badge when `exportsDirty` is true.
  3. Update `TimetableApiClient` timeout strategy (allow configurable/longer timeout for `/api/export/sync` and `/api/solve/*`).
- **Dependencies & Risks**:
  - **Risk**: Direct cell edits creating H9 imbalance if user edits one cell without balancing -> mitigate with clear `"2-step balanced replace"` flow in Assisted mode and explicit H9 delta indicator.
  - **Risk**: Schema evolution of persisted JSON files across builds -> include `schemaVersion` field in JSON snapshots with graceful fallback if incompatible.
- **Verification Gate**:
  - Unit/integration tests confirming: (a) Undo/Redo survives server restart via JSON reload, (b) `Schedule` + `Setup` edits persist across restart, (c) direct replacement never silently modifies unrelated slots, (d) `validation_report.csv` updates after export sync.

---

### Phase 3: Conflict-Aware Change Previews, Impact Analysis & Editor Modes (`Manual | Assisted`)
*Goal: Upgrade validation responses and Studio previews to full before-and-after impact analysis across classes, teachers, and soft objectives, and establish distinct `Manual` and `Assisted` editing modes.*

- **Confirmed Reusable Assets**:
  - `TimetableStudioView.tsx` `.swap-preview-card` (`lines 720-805`), `ScheduleValidator.validate`, `Schedule.getAssignmentsForTeacherAndDay`.
- **Backend Work**:
  1. Build `ImpactAnalysisService.compare(before, after, recResult, config)` producing:
     - `slotDiffs` (exact `before` vs `after` per touched slot),
     - `qualityBefore`, `qualityAfter`, `qualityDelta`,
     - `constraintDeltas` (`H1..H10`, `S1, S2, S4`),
     - `teacherImpacts` (daily load, idle gap, and consecutive-run deltas for every affected teacher),
     - `resolvedViolations` and `introducedViolations`.
  2. Enrich `POST /api/schedule/edit/validate` (backward-compatible) with `EditPreviewDto` including `baseRevisionId` optimistic concurrency token.
  3. Support `editorMode: 'MANUAL' | 'ASSISTED'` behavior flags in `ScheduleEditorService`.
- **Frontend Work**:
  1. Upgrade `.swap-preview-card` into `EditPreviewAndImpactPanel` showing before/after side-by-side cells, affected teacher workload/gap deltas, soft-constraint warnings, and quality score diff.
  2. Add `Manual | Assisted` mode toggle in Studio edit toolbar (with `Simulation` slot added in Phase 6).
  3. Enable **Teacher-view inspection + jump-to-edit** (optional: show teacher-side clash context directly in Studio).
- **Dependencies & Risks**:
  - **Risk**: Confusion between `S1/S2/S4` (enforced by solver & validator) and `S3/S5/S6` (currently advisory stubs in `ScheduleValidator.java`) -> explicitly tag advisory metrics as *"Advisory Balance Metric"* separate from *"Validator Quality Score"*.
- **Verification Gate**:
  - Tests verifying `ImpactAnalysisService` accurately computes teacher daily load deltas, idle gap deltas, and quality score deltas on synthetic swaps.

---

### Phase 4: Drag-and-Drop & Multi-Slot Editing
*Goal: Add zero-dependency native HTML5 Drag-and-Drop on the grid and atomic multi-slot transactions (3-way cycles, multi-cell staging, column/pair swaps).*

- **Confirmed Reusable Assets**:
  - `EditableTimetableGrid` from Phase 1, `POST /api/schedule/edit/destinations`, `EditPreviewAndImpactPanel` from Phase 3.
- **Backend Work**:
  1. Extend `ScheduleEditorService` with `POST /api/schedule/edit/multi/validate` and `POST /api/schedule/edit/multi/apply` accepting `List<EditOperation>` as a single atomic transaction (producing one `ScheduleRevision` entry for single-step Undo/Redo).
  2. Support multi-slot cycle rotations (`A -> B -> C -> A`), paired cross-class swaps (when both classes/slots are explicitly specified by the user), and staged multi-cell edits validated together as one combined `Schedule`.
- **Frontend Work**:
  1. Add native HTML5 DnD (`draggable`, `onDragStart`, `onDragOver`, `onDrop`, `onDragEnd`) to `.timetable-cell.is-editable` using the Phase 1 feasibility map for real-time green/amber/red drop feedback, opening the Phase 3 preview card on drop (or fast-commit toggle in Manual mode with 1-click Undo).
  2. Add multi-slot selection (`Shift+Click` / `"Stage Multi-Slot Edit"` tray) showing all queued slots and combined atomic validation before apply.
- **Dependencies & Risks**:
  - **Risk**: Accidental DnD triggers while scrolling or clicking -> require drag threshold / explicit drag handle icon in Edit Mode and always keep click-to-edit active.
  - **Risk**: Multi-slot stale conflicts -> protected by `baseRevisionId` optimistic check.
- **Verification Gate**:
  - Integration tests for 3-way cycle swaps and two mutually-dependent edits that pass H4/H9 only when validated atomically together.

---

### Phase 5: Scheduling Intelligence, Failure Diagnostics & Workload Analytics
*Goal: Unlock hidden solver, reconciliation, and validation intelligence; fix the silent solver failure UI; and deliver teacher, subject, free-period, class-balance, and explainability dashboards.*

*(Note: Phase 5 can run in parallel with or even ahead of Phase 4 because its backend services are read-only over `Schedule`, `ReconciliationResult`, and `SolverResult`.)*

- **Confirmed Reusable Assets**:
  - `InputValidator.ValidationCheckResult`, `ReconciliationReport.DiscrepancyItem`, `CpSatTimetableSolver.SolverProfiling`, `ScheduleValidator` checks/violations, `ClassTeacherMapping.freeTeachers`.
- **Backend Work**:
  1. Extend `TimetableService.GenerationResult` to carry `SolverProfiling`, `CpSolverStatus`, `List<InputValidator.ValidationCheckResult>`, and `SolverFailureReport`.
  2. Fix hardcoded OR-Tools version string `"9.8.3296"` in `TimetableHttpServer.HealthHandler` (`line 207`) to read dynamically or match `9.11.4210`.
  3. Implement `SolverDiagnosticsService`:
     - Analyzes `InputValidator` failures, `ReconciliationReport` defects, and combinatorial capacity bottlenecks (lab demand vs capacity, H1 class-teacher conflicts, H2 pigeonhole ceiling, H6/H7/H10 PE slot starvation) when a solve fails (`INFEASIBLE`, `UNKNOWN`, `MODEL_INVALID`).
     - Optional diagnostic-only relaxation probe (runs *only after* failure on a cloned config, never touching `CpSatTimetableSolver` normal solve behavior) to report minimal relaxing changes.
  4. Implement `ScheduleAnalyticsService` + endpoints:
     - `GET /api/solve/diagnostics`
     - `GET /api/analytics/overview`
     - `GET /api/analytics/teachers` (daily load distribution, idle gaps, consecutive streaks, single-period days, morning/afternoon ratio)
     - `GET /api/analytics/free-periods` (`(Day, Period)` free-teacher substitution availability matrix + `H2`-safe substitute filter)
     - `GET /api/analytics/subjects` (Class × Subject × Day distribution & gap metrics)
     - `GET /api/analytics/classes` (daily Core/Activity/Lab mix, consecutive Core streaks, spare slots)
     - `GET /api/analytics/explain-slot` (plain-English rule constraints pinning a slot + alternative legal slots)
     - `RecommendationEngine` surfacing top solver-verified improvement swaps linking directly into Studio Phase 1/3 suggestions.
- **Frontend Work**:
  1. Add **Solver Failure Diagnostics Card** in `GenerateTimetableView.tsx` when `solverStatus?.status === 'FAILED'` (fixing missing failure UI) and wire Results KPIs to live `scheduleSummary` + `SolverProfiling` data.
  2. Expand Timetable Studio `Rule Verification` tab / add `Analytics & Intelligence` sub-tab using CSS/SVG charts (teacher workload bars, free-teacher slot heatmap, subject distribution grid, class balance indicators, quality score waterfall) and `"Why here?"` slot explainer button.
- **Dependencies & Risks**:
  - **Risk**: Large payloads on 26 classes × 44 teachers -> keep `/api/analytics/*` split by view (`overview`, `teachers`, `free-periods`, `subjects`, `classes`) and compute on demand or cache per `revisionId`.
- **Verification Gate**:
  - JUnit tests verifying: (a) intentional infeasible config produces structured human-readable bottleneck diagnostics via `/api/solve/diagnostics`, (b) teacher workload & idle gap calculations match manual hand-computed schedules, (c) free-teacher slot availability respects H4 and H2.

---

### Phase 6: What-If Simulation Mode & Batch Operations
*Goal: Enable non-destructive What-If sandboxing (both edit-based and re-solve-based) with live comparison diffs, and safe atomic batch replacements (such as absent-teacher day coverage).*

- **Confirmed Reusable Assets**:
  - `Schedule` immutability, `CpSatTimetableSolver.solve`, `ScheduleEditorService`, `ImpactAnalysisService`.
- **Backend Work**:
  1. Implement `WhatIfSandboxService` + `/api/schedule/sandbox/*` (`create`, `status`, `edit`, `solve`, `compare`, `commit`, `discard`):
     - Isolated `SandboxSession` copies `Schedule`, `ManualTimetableModel`, `SchoolConfig`, and `ReconciliationResult` without mutating `latestResult` or writing any export files.
     - Refactor `CpSatTimetableSolver.activeSolverInstance` (`line 45`) or gate sandbox re-solves behind a solver execution lock so live solves and sandbox solves cannot race or corrupt cancellation handles.
     - `commit` validates `allHardConstraintsPassed == true`, transfers sandbox schedule into `ScheduleEditorService` as a single labeled `ScheduleRevision`, and triggers persistence.
  2. Implement `BatchOperationService` + `POST /api/schedule/edit/batch/preview` & `apply`:
     - Supports scoped bulk operations (e.g., *Teacher Absence Coverage for Day/Slots*, *Bulk Teacher Reassignment*, *Column/Day Shift*).
     - Produces exhaustive `List<SlotChange>` + `unresolvableSlots` + `ScheduleImpactReport`; applies atomically as a single `ScheduleRevision` only upon explicit confirmation.
- **Frontend Work**:
  1. Add `Simulation` mode to Studio (`Manual | Assisted | Simulation`) with prominent non-destructive `"Simulation Sandbox"` banner, side-by-side `"Compare vs Live"` modal/panel, `"Commit to Live"`, and `"Discard"` buttons.
  2. Add `BatchReplacementModal` in Studio with filter criteria, mandatory row-by-row diff review table, and single-click atomic commit/undo.
- **Dependencies & Risks**:
  - **Risk**: User forgetting they are in Simulation mode and expecting exported Excel/PDF files to reflect changes -> show prominent `"SIMULATION — NOT EXPORTED"` indicator and disable export download buttons (or label as `"Live Published Exports"`) until committed or explicitly exported from sandbox.
  - **Risk**: Solver-based What-If taking 30+ seconds -> run asynchronously via job polling (`/api/solve/status?sandboxId=...`) just like `SolveStartHandler`.
- **Verification Gate**:
  - Tests proving sandbox edits and sandbox re-solves leave `latestResult` and `output/` files byte-for-byte untouched until `commit` is invoked; batch replacement rolls back cleanly if any slot violates H4/H5/H9.

---

### Phase 7: Integration Testing, Performance Testing & Desktop Packaging
*Goal: End-to-end verification across Java backend, React frontend, and Tauri v2 Windows desktop installer without regressions.*

- **Confirmed Reusable Assets**:
  - Existing 62-test Maven JUnit 5 suite (`HttpServerIntegrationTest`, `ScheduleValidatorTest`, `SolverPerformanceBenchmarkTest`, `OptionalHardConstraintToggleTest`, etc.), `frontend/package.json` (`npm run build`, `npm run lint`), `scripts/build_desktop.ps1`, `scripts/prepare_resources.py`, `src-tauri/`.
- **Verification & Hardening Scope**:
  1. **Backend Test Expansion (JUnit 5)**:
     - Full regression of all existing tests (verifying H1–H10, S1–S6, and `CpSatTimetableSolver` remain 100% intact).
     - Integration tests for direct editing, destinations, suggestions, backend undo/redo, JSON restart persistence, multi-slot atomic edits, batch operations, what-if sandbox isolation, and analytics/diagnostics endpoints.
  2. **Performance Benchmarking**:
     - Measure latency on the full 26-class / 44-teacher / 1,248-slot dataset:
       - `POST /api/schedule/edit/destinations`: target < 150 ms.
       - `POST /api/schedule/edit/suggestions`: target < 250 ms.
       - `POST /api/schedule/edit/apply` (decoupled from 26-PDF rebuild): target < 100 ms.
       - `GET /api/analytics/*` full computation: target < 100 ms.
       - Background `POST /api/export/sync` (Excel + CSVs + 26 PDFs): verified non-blocking.
  3. **Frontend Verification**:
     - `cd frontend; npm run lint` (`oxlint`) and `npm run build` (`tsc -b && vite build`) with zero errors.
     - Browser/Tauri end-to-end UI verification (Playwright or manual Tauri smoke run) covering all 5 destinations, edit modes, DnD, Undo/Redo across navigation & restart, and failure banners.
  4. **Desktop Packaging Verification (`scripts/build_desktop.ps1`)**:
     - Verify `scripts/prepare_resources.py` (`jlink` module list already includes `java.base, java.desktop, java.logging, java.management, java.naming, java.xml, java.sql, jdk.unsupported, jdk.crypto.ec, jdk.httpserver, jdk.zipfs` — sufficient for Jackson JSON persistence!).
     - Verify Tauri `initialize_user_data_dir` in `src-tauri/src/lib.rs` cleanly creates and preserves `%APPDATA%\com.sies.timetable.desktop\output\session\` across app restarts and upgrades without clobbering user schedules or edit history.

---

## 3. Cross-Cutting Architecture Matrix (Part D Consolidated)

| Area | Reusable Today | Extend / Refactor | New Modules (Zero New Deps) |
| :--- | :--- | :--- | :--- |
| **Backend Core** | `Schedule`, `SchoolConfig`, `ManualTimetableModel`, `AllocationReconciler`, `InputValidator`, `ScheduleValidator`, `CpSatTimetableSolver` | `TimetableService` (decouple exports, expand `GenerationResult`), `TimetableHttpServer` (route extraction + `scheduleLock`), `ScheduleValidator` (null-safe `allocation` guard) | `ScheduleEditorService`, `SchedulePersistenceService`, `ImpactAnalysisService`, `WhatIfSandboxService`, `BatchOperationService`, `ScheduleAnalyticsService`, `SolverDiagnosticsService` |
| **Desktop / Packaging** | `src-tauri/src/lib.rs`, `scripts/prepare_resources.py`, `scripts/build_desktop.ps1` | None required (unless adding dedicated `session/` init directory in `initialize_user_data_dir`) | None (`jackson-databind` + `jlink` modules already present) |
| **Frontend React/TS** | `AppShell`, `Sidebar`, `common/*`, `tokens.css`, `TimetableApiClient`, `TimetableStudioView`, `GenerateTimetableView` | `TimetableStudioView.tsx` (decompose + fix recess/highlight bugs), `GenerateTimetableView.tsx` (failure diagnostics + live KPIs), `client.ts` & `types.ts` (timeouts & DTOs), `App.tsx` (session sync) | `EditableTimetableGrid`, `CellEditorPopover`, `SmartSuggestionsPanel`, `EditPreviewAndImpactPanel`, `EditHistoryDrawer`, `BatchReplacementModal`, `AnalyticsDashboardPanel` |

---

## 4. Assumptions & Open Product Decisions

1. **[ASSUMPTION]** **Direct Edit Policy on H9 (Allotment Quotas)**: When an administrator directly edits a single cell's subject or teacher, the system should default to guiding a paired/balanced change (preserving H9) and require explicit user confirmation if creating an intentional allotment imbalance or temporary teacher substitution.
2. **[ASSUMPTION]** **Room Modeling Scope**: Because `ScheduleAssignment` currently has no room concept (`TimetableService.java:378` derives `"Room: Standard X"` from `SchoolClass`), room editing should be modeled as an optional `RoomOverlay` defaulting to homerooms + `COMPUTER_LAB` so all existing solver tests and 1,248-slot datasets stay valid without requiring room spreadsheets.
3. **[ASSUMPTION]** **Export Synchronization UX**: Administrators prefer instant (<100ms) interactive edits with a clear `"Exports Out of Sync — Sync Excel/PDFs"` trigger (or debounced background export) rather than waiting multiple seconds per click for all 26 PDFs to regenerate.
4. **[ASSUMPTION]** **S3, S5, S6 Soft Objectives**: Until explicitly authorized to modify the solver/validator, S3, S5, and S6 remain disabled/advisory in `SoftConstraintBuilder` and `ScheduleValidator`, while `ScheduleAnalyticsService` reports morning placement, teacher idle gaps, and academic variety transparently as *Scheduling Intelligence Advisory Metrics*.
5. **[ASSUMPTION]** **Single-User Local Desktop Concurrency**: The Tauri desktop app runs locally for one administrator at a time (`127.0.0.1`), so optimistic `baseRevisionId` checks + Jackson JSON file persistence are sufficient without introducing an embedded SQL database.
