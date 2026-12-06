# SIES Timetable Generator — Visible Application Changes Audit (v1.2.0)

**Target Release:** `SIES Timetable Generator v1.2.0` (incorporating **Phase 1: Smart Editor**, **Phase 1.1: Corrective Fixes**, and **Phase 2: Scheduling Intelligence**)  
**Prepared For:** School Administrators & Schedulers  
**Audit Method:** Direct UI & source comparison against the pre-Phase-1 baseline (`9f7f459`) plus live verification against the packaged Windows `v1.2.0` private JRE and React bundle.

---

## Executive Summary: What You Can Do Now That You Could Not Do Before

1. **See *why* timetable generation fails—and exactly what to change to fix it:** Instead of a generic "no solution found" error, the generator pinpoints conflicting rules (`H1`–`H10`), overloaded teachers, insufficient activity/P.E. slots, or OR-Tools conflict subsets with suggested fixes and one-click links back to the exact rule or setup tab.
2. **Edit any timetable safely with conflict-free slot recommendations and Before/After previews:** Selecting any period highlights valid vs. risky vs. blocked destinations directly on the matrix, suggests valid swaps ranked by quality, isolates *newly introduced* warnings from pre-existing school warnings, and updates Excel/CSV/PDF exports automatically in the background.
3. **Understand timetable quality across classes, teachers, subjects, and free periods:** A new **Scheduling Insights** workspace inside Timetable Studio breaks down occupancy, teacher weekly loads, true internal idle waiting gaps vs. start/end-of-day free slots, morning vs. afternoon subject placement, and per-slot substitute teacher availability.
4. **Trust soft-objective scores (`S1–S6`) without misleading numbers:** Active objectives (`S1`, `S2`, `S4`) now optimize accurately—with an S2 bug fixed and tight solver math raising typical 26-class quality index from the high 50s to `~88.6/100`—while unimplemented objectives (`S3`, `S5`, `S6`) are clearly marked **Not Evaluated** with disabled controls so they never pretend to improve the schedule.
5. **Download Excel, CSV, and class-specific PDFs reliably in the desktop app:** Fixed broken download links, mismatched Roman/Arabic class names (`V/A` vs `5-A`), and Windows folder launch so all export buttons work cleanly with confirmation banners.

---

## A. Dashboard & Navigation (Command Center)

| Aspect | Before (`v1.0.0` Baseline) | After (`v1.2.0` Release) | Practical Benefit |
| --- | --- | --- | --- |
| **Rules Shortcut Labeling** | Card badge read `H1–H10 / S1–S6` and description implied all 6 soft weights were active. | Updated to **`H1–H10 / S1, S2, S4`** and explicitly notes `(S3, S5, S6 unscored)`. | Administrators see accurate solver scope right from Home. |
| **Command Center Exports** | Export links used `<a href="..." download><Button>` HTML nesting, which could fail silently inside Tauri WebView2. | Replaced with managed `<Button>` click handlers (`downloadExportFile`) displaying loading states, file size confirmation banners, or clear error notices. | Quick exports from Home reliably download with instant visual feedback. |

- **Change type:** Improved feature & transparency update.
- **Verification:** Runtime verified in live browser ([01_command_center.png](release-documentation/screenshots/01_command_center.png)) and backend integration tests.

---

## B. Timetable Studio & Smart Editor

| Feature | Before | After | Practical Benefit |
| --- | --- | --- | --- |
| **Conflict-Aware Destination Highlighting** | Clicking a cell in Edit Mode gave no visual guidance on where a period could legally move. | Selecting a source slot highlights all destinations on the grid as **Valid** (green), **Warning / Penalty** (gold), or **Blocked (Hard Conflict)** (red) with explanatory tooltips. | Eliminates guesswork and trial-and-error swaps. |
| **Smart Replacement Suggestions** | No replacement recommendations existed. | Automatically displays ranked **Smart Replacement Suggestions** with a **Filter by subject** search box and rule-rejection counts (showing how many candidates `H1`, `H2`, `H4`, etc. filtered out). | Lets coordinators find the best compliant swap in seconds. |
| **Before & After Edit Preview** | Validation showed limited feedback and previously mixed unrelated warnings from other classes. | Full review card shows before/after slot diff, **Quality Delta**, **Soft Penalty Delta**, touched teachers, a 6-card **Soft Objectives Breakdown (`S1–S6`)**, **New Edit Warnings**, **Resolved Warnings**, and a collapsed disclosure for **Pre-Existing Warnings (Not Introduced by This Edit)**. | You see the exact impact before committing—without unrelated noise from other classes turning clean edits amber. |
| **Header Quality & Violation Badges** | Studio header hardcoded `0 Hard Violations` and fell back to `'98.4'` Quality Index if missing. | Displays live `summary.totalHardViolations ?? 0` (crimson badge if `> 0`) and `'—'` when unscored. | Prevents false green badges on invalid or incomplete schedules. |
| **Saturday / Non-Recess Editing** | Clicking post-recess slots on non-recess Saturdays shifted period numbers off by `+1`. | Fixed `getPeriodNumber` to ignore `NO BREAK` and trailing inactive cells identically to recess days. | Safe point-and-click editing on Saturdays and half-days. |
| **Violation Jump-to-Grid & Notices** | Clicking a multi-class/range violation (`V/A, V/B`, `P2-P4`) often highlighted a full day or failed to jump; edit notices could disappear early. | Jumps cleanly to exact `(day, period)` cells, shows a multi-class switch banner when multiple classes are involved, and shows reliable ref-tracked confirmation banners across **Confirm & Apply**, **Undo**, and **Redo**. | Seamless diagnostic navigation and trustworthy edit confirmations. |

- **Change type:** New features + major usability & correctness fixes.
- **Verification:** Tested via automated tests (`ScheduleEditorServiceTest`, `studioUtils.test.mjs`) and live interactive Apply/Undo/Redo browser tests ([05_timetable_studio_grid.png](release-documentation/screenshots/05_timetable_studio_grid.png), [06_smart_editor_preview.png](release-documentation/screenshots/06_smart_editor_preview.png)).

---

## C. Timetable Generation & Solver Diagnostics

| Feature | Before | After | Practical Benefit |
| --- | --- | --- | --- |
| **Failure & Cancellation Explanations** | Failed solves showed only a brief generic error; cancelling could be overwritten as `FAILED`; a missing Class Teacher wrongly displayed hardcoded `"SEEMA L"`. | Dedicated **Solver Failure Diagnostics** card (`Generate Timetable`) and inline banner (`Timetable Studio`) classify outcomes (**`INVALID_INPUT`**, **`INFEASIBLE`**, **`TIMEOUT`**, **`MODEL_INVALID`**, **`UNKNOWN`**, **`CANCELLED`**), show severity-sorted **ERROR → WARNING → INFO** cards with affected class/teacher/subject chips, plain-English explanations, suggested fixes, and **`Adjust Rule →`** / **`Edit Setup →`** buttons. Prior valid schedules remain safely preserved on screen if re-generation fails. | Administrators know *which rule or input* caused failure and can jump straight to fixing it without losing the last valid timetable. |
| **Completion Banner Mask Fix** | Re-generating after a failure kept hiding the failure behind the green `"Successfully Generated"` card whenever a prior schedule existed in memory. | Explicitly distinguishes prior schedule preservation from latest solver run status (`FAILED` / `CANCELLED` banner always surfaces cleanly). | Failed re-generation attempts are never mistaken for successes. |
| **Live Telemetry & Progress Metrics** | Showed static `0 / 0 / 100%` placeholders and vague text. | Shows live schedule metrics (`Quality Index`, evaluated `S1, S2, S4` penalty, `Hard Constraint Violations`), outcome badge (`OPTIMAL` / `FEASIBLE`), and expandable **Technical Solver Telemetry (OR-Tools CP-SAT)** (Phase 1/2 status, wall times, variables, constraints, conflicts, branches, and Objective vs. Bound). | Full auditability of how long OR-Tools took and what it proved. |

- **Change type:** New feature + critical reliability fixes.
- **Verification:** Tested across `SolverDiagnosticsServiceTest` (6/6), HTTP cancellation tests, and live `H8` failure trigger ([04_timetable_generation_telemetry.png](release-documentation/screenshots/04_timetable_generation_telemetry.png), [10_solver_failure_diagnostics.png](release-documentation/screenshots/10_solver_failure_diagnostics.png)).

---

## D. Objective Transparency (`S1–S6`)

| Objective | Before (`v1.0.0`) | After (`v1.2.0`) |
| --- | --- | --- |
| **S1** (Subject Distribution) | Active (loose slack inequality) | **Implemented & Active** — tightened exact constraint (`addMaxEquality`) for 1:1 solver-to-validator parity. |
| **S2** (2-Period Non-Consecutive Days) | **Broken coupling (`hasDay[d] = 0` loophole):** solver could stack 2-period subjects on consecutive days unpenalized. | **Fixed & Active** — bidirectional coupling forces consecutive-day penalties accurately; eliminates adjacent placements when feasible. |
| **S4** (Teacher Daily Workload Balance) | Active, but minor `±1` period daily deviations were billed to `totalSoftPenalty` while omitted from the Violation Details list. | **Fixed & Active** — tightened exact `addAbsEquality` constraint and reports both major (`>=2`) and minor (`±1`) deviations so listed violation penalties reconcile 100% with the total S4 score. |
| **S3, S5, S6** | Displayed active sliders/toggles in Rules & Setup, labeled `Active in Optimization` / `OPTIMIZED`, even though they were never implemented in CP-SAT and had conflicting definitions vs. `CONSTRAINTS.md`. | **Honestly Locked (`NOT EVALUATED`)** — status pills read **`NOT EVALUATED`**, toggles/inputs/sliders are disabled (`0 Solver Impact`), conflict notes explain `docs/CONSTRAINTS.md` vs. UI differences, and active objective counters show `3 of 3 Evaluated Active` instead of `/ 6 Active`. |

- **Change type:** Correctness fix + transparent UI controls.
- **Verification:** Verified by `SoftObjectiveTransparencyTest` (3/3), `ScheduleAnalyticsServiceTest` 26-class parity assertion, and live Rules/Insights UI checks ([03_soft_objectives_transparency.png](release-documentation/screenshots/03_soft_objectives_transparency.png), [08_scheduling_insights_overview.png](release-documentation/screenshots/08_scheduling_insights_overview.png)).

---

## E. Scheduling Insights (`Timetable Studio → Scheduling Insights`)

Entirely new analytics workspace with **5 interactive sub-tabs** updating automatically when edits/undo/redo advance the timetable revision:

1. **Overview & Objectives:** Schedule completeness (`1248 / 1248`, occupancy %, free & unscheduled counts), evaluated quality score (`S1, S2, S4`), active faculty mean/range/std-dev load, total internal idle gaps vs. edge free periods, CP-SAT telemetry strip, full S1–S6 breakdown table, and factual scheduling observations.
2. **Class Distribution (`26` classes):** Per-class switcher with one-click **`Open Class Grid`**, occupancy, period mix (`Core`, `Activity`, `Lab`, `Special`), consecutive/repeated subject counts, daily load & variety bars (`Mon–Sat`), and a complete subject-by-day allocation table.
3. **Teacher Workload & Gaps (`44` faculty):** Weekly load bracket histogram (`0 Reserve`, `1–15`, `16–24`, `25–30`, `31+`), explicit explanation distinguishing **internal idle gaps** (free periods strictly *between* a teacher's first and last lecture on a day) from **edge free periods** (before first / after last / off-days), peak concurrent Computer Lab & P.E. usage, search & sorting (`Weekly Load`, `Internal Idle Gaps`, `S4 Penalty`, `Code`), and per-teacher Mon–Sat load bars + free period slots (`P2, P5...`).
4. **Subject Placement (`25` subjects):** Category filter (`Core Academic`, `Activity`, `Computer / Lab`, `Special Curricular`), search box, pre-recess vs. post-recess visual bars, same-day cluster counts, and S2 adjacent-day counts.
5. **Substitution Finder:** Pick any day and period (`Monday Period 1`, etc.) to list conflict-free available faculty members (`H4`), highlighting Reserve teachers separately from free subject teachers with one-click jump to inspect any teacher's schedule.

- **Change type:** New feature suite.
- **Verification:** Verified by `ScheduleAnalyticsServiceTest` (4/4, `< 100 ms` 26-class calculation) and live interactive browser exploration ([08_scheduling_insights_overview.png](release-documentation/screenshots/08_scheduling_insights_overview.png), [09_scheduling_insights_teachers.png](release-documentation/screenshots/09_scheduling_insights_teachers.png)).

---

## F. Rules & School Setup

- **Weekday vs. Saturday Bell Schedule Timing Alignment:** Fixed config recomputation when start times, durations, or breaks change, eliminated stale hardcoded morning strings (`07:10` / `09:30–09:50`), added a **Weekday / Saturday toggle** to the Timeline Preview in **Timetable Rules**, and unified frontend/backend timing math (`computeDayBellTimeline`).
- **Accurate Non-Recess Day Handling:** Days without recess (e.g., Saturday when disabled) show accurate continuous timings instead of inserting ghost recess breaks into Period 5+.
- **Consistent Soft-Objective Locks:** Both **Timetable Rules** and **School Setup** synchronize the `3 / 3 Evaluated` counter and lock `S3`, `S5`, and `S6` controls identically.
- **Verification:** Verified by `ScheduleEditorServiceTest`, `studioUtils.test.mjs`, and live **Timetable Rules** browser check ([02_rules_bell_schedule.png](release-documentation/screenshots/02_rules_bell_schedule.png), [03_soft_objectives_transparency.png](release-documentation/screenshots/03_soft_objectives_transparency.png)).

---

## G. Exporting (Excel, Student CSV, Teacher CSV, Class PDF, Open Folder)

| Improvement | Before | After |
| --- | --- | --- |
| **Desktop Download Reliability** | Nested `<a download><Button>` failed inside Tauri WebView2 without error messages. | Blob download handler reads `Content-Disposition`, triggers reliable saves, and shows exact filename & file size (`SIES_Master_Timetable.xlsx`, `Class_5-A_Timetable.pdf`, etc.). |
| **Class PDF Resolution** | Requesting `VA` failed to match `5-A_Timetable.pdf` and silently returned `pdfs[0]` (wrong class). | Normalizes `VA`, `5-A`, `V/A`, regenerates missing PDFs on demand, and returns explicit 404 for invalid classes. |
| **Windows Folder Opening** | `Desktop.open()` failed silently in headless daemon mode. | Launches Windows `explorer.exe` directly cleanly from the server process. |
| **Edit-to-Export Sync Status** | Manual edits could leave stale files on disk. | Displays **`Export Sync Pending`** / **`Exports Synced (Rev N)`** badge, refreshes exports automatically in the background using safe atomic file replacement, and ensures downloads always wait for the latest revision. |

- **Verification:** Verified by `DocumentExporterEndToEndTest` (8/8) and live downloads in browser ([07_export_panel.png](release-documentation/screenshots/07_export_panel.png)).

---

## H. Visual Design & Responsiveness

- Preserved the SIES High School maroon/crimson institutional header, sidebar, palette tokens, and card layout without any jarring redesign.
- Added color-coded destination swatches & matrix outlines (`Valid`, `Warning`, `Penalty`, `Blocked`), Before/After soft-objective pill grid, collapsible technical solver telemetry blocks, severity-colored failure diagnostic cards, pure-CSS horizontal workload bars/histograms, and dismissible status banners.
- Updated `1366x860` Studio layout renders with zero clipping; slight horizontal crowding of right-edge badges can still occur if narrowed below `1280px`.

---

## I. Backend-Only & Reliability Improvements (Plain-Language Summary)

These under-the-hood improvements are invisible as separate screens, but directly power what administrators experience:

- **Faster, Higher-Quality Optimization Parity:** Tightening the internal OR-Tools equations for `S1`, `S2`, and `S4` removed phantom slack overhead (`520+` penalty distortion observed during live audit) and allowed the 30-second Phase 2 solver pass on the 26-class dataset to find significantly better schedules (raising Quality Index from `~57.8/100` to `~88.6–88.8/100` in our runtime checks with exact `Objective == Soft Penalty` match).
- **Pre-Solve Mathematical Feasibility Engine:** Catches impossible schedules (duplicate Class Teacher Period 1 demands, P.E.-only Class Teacher vs. Period 1 prohibition, continuous-lecture limits exceeding weekly slots, activity/lab overflows) in milliseconds *before* waiting on OR-Tools.
- **OR-Tools Conflict Subset Analysis:** When an input passes basic checks yet remains structurally impossible inside CP-SAT, a secondary assumption-tracking solve extracts conflicting optional constraints cleanly—adding zero slowdown to normal valid runs.
- **Atomic In-Memory Editing & Analytics Caching:** All edits, Undo/Redo, and exports synchronize under `ScheduleEditorService` with revision locking (`409 Conflict` guard against concurrent generation), and `ScheduleAnalyticsService` caches metrics per revision (`< 100 ms` across 1,248 slots).
- **Updated Engine Metadata & Null Safety:** `/api/health` dynamically reports OR-Tools `9.11.4210`, and `ScheduleValidator` handles unlinked assignments without risking `NullPointerException`.

---

## Incomplete, Deferred, or Unchanged Scope

- **`S3`, `S5`, and `S6` Soft Objectives:** Intentionally left unimplemented and unscored (`NOT_EVALUATED`) until the school confirms whether `docs/CONSTRAINTS.md` or the legacy UI rules should govern them.
- **Multi-Slot Drag-and-Drop / Persistent Undo History Across Restarts:** Two-slot Smart Editor swaps and session-level Undo/Redo are included; multi-slot batch rearrangement and cross-restart edit journals were not part of Phase 1–2.
- **Installer Formats:** Only the **NSIS (`-setup.exe`)** Windows installer is configured in `src-tauri/tauri.conf.json`; MSI packaging is not enabled.
- **Pre-Existing Header Note:** During live browser automation, clicking the top-right `Engine Online` pill opened `System Settings & Appearance`, whereas automated clicks on the adjacent pre-existing `Settings` button did not trigger the modal cleanly.
