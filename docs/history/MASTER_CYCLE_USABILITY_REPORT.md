# SIES TIMETABLE GENERATOR — MASTER CYCLE USABILITY REPORT

**Cycle Phase:** Phase 3 — Product Usability, Unified UX Walkthrough & Responsive Verification  
**Application State:** Unified interface (`v1.3.0`), `0` Administrator/Advanced mode toggles, live verification against `http://127.0.0.1:4173` & `http://127.0.0.1:8080`

---

## 1. Usability Improvements Applied in This Cycle

1. **Fixed Setup Class Filter Reset (`SchoolSetupView.tsx`):** Removed `allocClassFilter` from `loadSetupModel` hook dependencies so filtering allocations by class (`5-A` -> `5-B` -> `5-C`) never reloads server state or discards draft edits.
2. **Stale-Schedule Warning in Generate View (`GenerateTimetableView.tsx`):** Added an explicit notice banner whenever school rules or setup change after the last generated schedule.
3. **Eliminated Solver & Enum Jargon in Live Toast Notifications:**
   - Generation launch toast: `"Timetable generation started in the background."` (`GenerateTimetableView.tsx`).
   - Generation Step 5 progress message: `"Finding conflict-free schedules and optimizing active preferences..."` (`TimetableService.java`).
   - Undo summary toast: `"Reverted: Local Repair: 6 slot(s) adjusted across 2 class(es)..."` instead of raw `"Adaptive repair (LOCAL_REPAIR)"` (`ScheduleEditorService.java`).
4. **Replaced Blocking `window.alert` Popups with Inline Banners (`TimetableStudioView.tsx`):** Converted 14 edit, repair, undo, redo, export, and folder error alerts into dismissable `role="alert"` banners (`editErrorNotice`).
5. **Surfaced Failed Background Constraint Auto-Sync (`TimetableRulesView.tsx`, `SchoolSetupView.tsx`):** Errors during auto-sync now preserve `isDirty` and inform the administrator instead of silently failing in `console.warn`.
6. **Responsive Flex/Table Containment (`common.css`, `studio.css`):** Added `min-width: 0; max-width: 100%;` containment across cards, `grid-container-card`, `repair-preview-panel`, and `insights-container`, plus `@media (max-width: 1280px)` timetable scaling (`min-width: 780px`), keeping inner tables cleanly inside their local scroll wrappers with `0` horizontal page shift on wheel tests.

---

## 2. Live 10-Task Walkthrough Results (Automated Browser Session)

Executed end-to-end across `1366×800`, `1150×740`, and `1024×768` viewports (**0 console errors, 0 page errors, 0 blocking alert dialogs**):

| # | Task Scenario | Starting View | Actual Observed Result | Outcome |
|---|---|---|---|---|
| 1 | Open app & verify unified shell | Home (`1366×800`) | `Service Ready`, footer `v1.3.0`, `26 Classes`, `44 Teachers`, `25 Subjects`, `48 Periods/Wk`, `0 Blocking Issues`, zero mode switchers. | **PASS (Verified Live)** |
| 2 | Switch Weekly Allocations class filter | School Setup -> Allocations | `5-A` -> `5-B` -> `5-C` updated table immediately without reloading spinner or resetting edits. | **PASS (Verified Live)** |
| 3 | Configure preferences (`S1–S6`), save/sync | Timetable Rules -> Preferences (`1150×740`) | `S1`, `S2`, `S4` active (`100`, `80`, `40`); `S3`, `S5`, `S6` locked `Not Evaluated` with disabled sliders & spinbuttons. | **PASS (Verified Live)** |
| 4 | Generate full timetable | Generate Timetable (`1366×800` & `1024×768`) | Plain toast `"Timetable generation started in the background."`, plain Step 5 progress copy, completed (`36.41s`–`37.38s`, `26` classes, `0` conflicts, `88.0–89.3 / 100`). | **PASS (Verified Live)** |
| 5 | Inspect Class Grid & Rule Verification | Timetable Studio | Class `V/A` rendered cleanly; `Rule Verification` showed `H1–H10` `PASS`, `S1`/`S2`/`S4` `Active`, `S3`/`S5`/`S6` `Not Evaluated`. | **PASS (Verified Live)** |
| 6 | Edit Mode & Smart Replacement suggestions | Schedule Matrix (`1024×768`) | Selecting `Monday P2` listed valid non-duplicate alternatives (`HINDI`, `EVS I`); self/no-op entries filtered out. | **PASS (Verified Live)** |
| 7 | Preview Adaptive Conflict Repair | Schedule Matrix (`1024×768`) | Selecting conflicting swap surfaced `[H2]`/`[H4]` rule issue + `Fix Automatically`; `ConflictRepairPanel` displayed plain 5-section Before & After & collapsed Technical Details. | **PASS (Verified Live)** |
| 8 | Apply & Undo Applied Repair | `ConflictRepairPanel` (`1024×768`) | `Apply Changes` updated affected classes & bumped revision (`Rev 2`); `Undo Applied Repair` restored baseline (`Rev 3`) with plain `"Local Repair"` toast and `0` alerts. | **PASS (Verified Live)** |
| 9 | Inspect Teacher Workload & Insights | Scheduling Insights (`1024×768`) | `Overview & Objectives` and 9-column `Teacher Workload & Gaps (44)` table rendered cleanly with `0` overlapping text. | **PASS (Verified Live)** |
| 10 | Export timetable | Timetable Studio footer actions | `Master Excel (.xlsx)` downloaded `SIES_Master_Timetable.xlsx` (`30,496` bytes) with inline confirmation banner. | **PASS (Verified Live)** |

### Multi-Viewport Responsiveness Summary
- **`1366×800` (Command Center, Generate):** Exact fit (`1366px <= 1366px`), zero clipping.
- **`1150×740` (Timetable Rules — Scheduling Preferences):** Exact fit (`1150px <= 1150px`), zero clipping.
- **`1024×768` (Home, Schedule Matrix + ConflictRepairPanel, Scheduling Insights):** All visible navigation buttons, footer status, `ConflictRepairPanel` Before/After table (`713.91px` inside `799.66px`), and 9-column Workload table (`754.41px` inside `761.41px`) fit inside viewport bounds with `0px` horizontal mouse-wheel scrolling and `0` text overlaps (wide 9-column timetable grid `903.73px` scrolls inside its own `.grid-table-wrapper`). Note: `Technical Details` inside `Rule Verification` / `Insights` objective breakdown still retains intentional references like `docs/CONSTRAINTS.md` inside expandable/reference notes.

---

## 3. External Non-Technical Human Testing (Pending)

> **Transparency Statement:** All checks above were performed programmatically and via automated browser verification by the engineering run. **External human usability testing with a non-technical school coordinator has NOT yet occurred and remains PENDING.**

### Practical Script for Non-Technical Coordinator Testing (10–15 Minutes)
1. **Home Check:** *"Look at the Home screen. Without clicking anything first, tell me if the school data is ready to build a timetable and what the app suggests doing next."*
2. **Preferences:** *"Open Timetable Rules → Scheduling Preferences. Try turning off a rule and changing Teacher Workload Balance priority to 60. Can you tell which rules are inactive vs. not available yet?"*
3. **Generate & View Class:** *"Generate a timetable and open Class 6-A in Timetable Studio. Is it clear when recess takes place?"*
4. **Conflict Edit & Auto-Fix:** *"Turn on Edit Mode for 5-A, pick Monday Period 2, then pick a red-highlighted conflicting slot and click Fix Automatically. In your own words, what will change and how many classes are affected?"*
5. **Apply, Undo & Export:** *"Apply the fix, undo it right away, check a teacher's total weekly periods in Scheduling Insights, and download the Class PDF / Master Excel."*
- Record hesitation points, misread labels, or unanswered questions before final school onboarding.
