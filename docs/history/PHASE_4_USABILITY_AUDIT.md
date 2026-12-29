# PHASE 4: ADMINISTRATOR EXPERIENCE & USABILITY AUDIT

**Project:** SIES Timetable Generator (`v1.3.0`)  
**Branch:** `adaptive_scheduling_conflict_repair`  
**HEAD Commit Audited:** `15827e4` (`Release v1.3.0: Hybrid Adaptive Conflict Repair, Assignment Protections, Approval UI, and Windows Installer`)  
**Audit Date:** 2026-12-09  

---

## 1. Executive Summary & Audit Scope

Following the successful Phase 1–3 engineering releases (authentic CP-SAT integration, objective transparency S1/S2/S4 vs unscored S3/S5/S6, scheduling insights, smart replacement correctness, and hybrid adaptive conflict repair), **every core scheduling and optimization capability works accurately**. However, an audit of every view, label, workflow, and frontend asset confirms that the current interface exposes solver, optimization, and backend terminology directly to non-technical school administrators by default.

**Key Findings:**
1. **Terminology overload in the default path:** Terms like `Google OR-Tools CP-SAT`, `Axioms`, `H1–H10`, `S1–S6`, `INFEASIBLE`, `Adaptive Conflict Repair Proposal`, `Soft Δ (S1/S2/S4)`, `Strategy A/B/C`, `Ring 1/Ring 2`, `HARD_LOCK`, `Vars`, `Obj / Bound`, `σ` standard deviation, and `Penalty Units` appear prominently across Sidebar, Command Center, Timetable Rules, Generate Timetable, Timetable Studio, and Scheduling Insights.
2. **Primary usability bottleneck — "Forced Changes" (`TimetableStudioView.tsx` lines 1742–1996):** When a manual timetable edit triggers a teacher/resource collision and runs automated conflict repair, the proposal card displays raw solver status badges (`OPTIMAL`/`FEASIBLE`), strategy jargon (`Strategy B (Ring 1) — Neighbour Expansion`), technical counters (`0 Prot / 3 Flex`), `Soft Δ (S1/S2/S4)`, raw protection enums (`HARD_LOCK`, `PROTECTED`, `FLEXIBLE`), and `REQUESTED_EDIT` vs `Repair Move` without clearly answering the administrator's five core questions (*What happened? Why? What will change? Will the timetable still be valid? Should I approve it?*).
3. **Lack of experience stratification:** All users see the exact same technical dashboard. There is no default **Administrator Mode** versus opt-in **Advanced Mode**.
4. **Routine editing friction:** Smart Editor cell selection mixes lock/protection controls (`FLEXIBLE`, `PROTECTED (50x penalty)`, `HARD_LOCK`), validation codes (`H1–H10`), and solver math (`+X Pen`, `Soft Penalty Δ`, `S1–S6 Breakdown`) inline rather than separating plain admin actions from expandable technical details.
5. **Scheduling Insights interpretation gap:** Tables and KPIs surface numerical metrics (`internalIdleGaps`, `S4Penalty`, `σ`, `CP-SAT Phase 1 vars`) without plain-language "Why this matters / Suggested next step" guidance.
6. **Frontend bundle & render performance opportunities:**
   - `frontend/src/App.tsx` eagerly imports every view and modal (`SchoolSetupView.tsx` 160 KB, `TimetableStudioView.tsx` 109 KB, `TimetableRulesView.tsx` 55 KB, `GenerateTimetableView.tsx` 40 KB, `CommandCenterView.tsx` 28 KB, `SettingsModal.tsx` 21 KB), producing a monolithic **`536.73 kB`** (`140.54 kB` gzip) initial JS bundle and triggering Vite's `> 500 kB` chunk warning.
   - `TimetableStudioView.tsx` is 2,456 lines long and re-renders every timetable cell (~48–56 `<div>` cells in a `<table>`) inline whenever local UI state (banner, filter text, hover/selection, repair state) changes.
   - `oxlint` reports 5 warnings (4 `react/set-state-in-effect`, 1 `react/only-export-components` in `SchoolSetupView.tsx` line 49).

---

## 2. Verified Technical Baseline (Pre-Phase 4)

Executed before any code modifications:
- **Lint (`cd frontend; npm run lint`):** `oxlint` exited `0` (0 errors, **5 warnings**, 29 files, 116 rules in 352 ms).
- **Frontend Unit Tests (`cd frontend; node --test tests/*.test.mjs`):** **7/7 passed** in 170 ms.
- **Production Build (`cd frontend; npm run build`):** `tsc -b && vite build` exited `0` in 7.02s:
  - `dist/index.html`: `0.88 kB` (`0.52 kB` gzip)
  - `dist/assets/index-CChNX9DW.css`: `98.20 kB` (`14.04 kB` gzip)
  - `dist/assets/index-flJfsIdZ.js`: **`536.73 kB`** (`140.54 kB` gzip) — *Vite chunk size warning (>500 kB)*

---

## 3. Screen-by-Screen Usability & Terminology Audit

### 3.1 Global Chrome (`TopNavigation.tsx`, `Sidebar.tsx`, `FooterBar.tsx`, `AppShell.tsx`)
- **`TopNavigation.tsx`:** Good clean branding (`SIES High School & Junior College`). Currently lacks an **Experience Mode** switcher (`Administrator Mode` vs `Advanced Mode`) and puts technical `"Engine"` wording everywhere.
- **`Sidebar.tsx` (lines 150–170, footer):**
  - Under `Timetable Rules`, sub-navigation hardcodes `Hard Constraints (H1–H10)` and `Soft Objectives (S1–S6)`. In Administrator Mode, these should read `Mandatory Rules` and `Scheduling Preferences`.
  - Bottom info box says `Optimizer Engine: Online/Standby` (`Optimizer` -> `Scheduling System` in Admin Mode).

### 3.2 Command Center (`CommandCenterView.tsx`)
- **What works well:** Clearly shows Classes, Teaching Faculty, Curricular Subjects, Weekly Periods, quick action buttons, and active workspace folder.
- **Usability & language issues:**
  - Quick Status `Q1` exposes `"CP-SAT constraints are verified"` and `"Axioms: 100% Satisfied"`.
  - Quick Status `Q3` displays `"Run CP-SAT Solver"` and `"Solver Optimization Active"`.
  - Shortcut cards show `"H1–H10 / S1, S2, S4"`, `"CP-SAT optimization solver"`, and `"mandatory invariants, and active soft weights (S3, S5, S6 unscored)"`.
  - Footer header copy cites `"Google OR-Tools CP-SAT"`.
  - **Admin need:** Immediately answer *Is the school schedule ready? Any scheduling conflicts right now? When was it last generated? Where do I edit or download timetables?* Internal engine/solver labels belong behind Advanced Mode.

### 3.3 School Setup (`SchoolSetupView.tsx`, 3,706 lines)
- **What works well:** Logical 7-step setup (`Structure`, `Subjects`, `Faculty`, `Allocations`, `Bell Schedule`, `Constraints`, `Review`). Inline timing overrides and capacity balance banner (`Available >= Required`) are very helpful.
- **Usability issues:**
  - Step 6 (`Constraints` tab, lines 2968–3260) exposes `Hard Constraint Axioms Enforced (H1–H10)`, `Mandatory Invariants (H3, H4, H9 Locked)`, `Soft Constraints (Optimization Objectives)`, `Spec Conflict (Excluded from Solver Score)`, and `"weights"`.
  - Step 5 Bell Schedule references `"axioms"` and `"phantom recess slot"`.
  - Exporting `DEFAULT_CONSTRAINTS` alongside the view triggers the `react/only-export-components` lint warning.
  - Note: Preserve exact H1–H10 and S1–S6 semantics (and keep S3, S5, S6 disabled/`NOT EVALUATED`) while simplifying titles/descriptions in Administrator Mode and retaining exact constraint IDs/technical notes in Advanced Mode.

### 3.4 Timetable Rules (`TimetableRulesView.tsx`, 1,312 lines)
- **Usability issues:**
  - Header & summary cards speak of `"mandatory CP-SAT operational invariants (H1–H10)"`, `"soft objective priorities (S1–S6)"`, `"of 3 Evaluated Active"`, and `"Solver weight: X (S3, S5, S6 unscored)"`.
  - Rule cards lead with code badges (`H1`..`H10`, `S1`..`S6`), `"NOT EVALUATED"` / `"IMPLEMENTED"` status pills, and `"Spec Conflict (Excluded from Solver Score)"`.
  - In **Administrator Mode**, the administrator should read plain school rules (*"Class teacher takes Period 1"*, *"Avoid back-to-back periods of the same subject on one day"*, *"Balance teachers' daily periods"*), with a gentle notice on inactive optional preferences (`Not currently active in automatic scheduling`). **Advanced Mode** preserves full `H1–H10`/`S1–S6` badges, solver status pills, weights, and spec notes.

### 3.5 Generate Timetable (`GenerateTimetableView.tsx`, 885 lines)
- **Usability issues:**
  - Header CTA says `"Re-Audit Model"`; Step 3 card says `"CP-SAT Solver Optimization"`, `"Google OR-Tools CP-SAT Scheduling Engine"`, `"Exact constraint propagation & branch-and-bound search"`, and `"Target: Satisfy H1–H10 & optimize evaluated S1, S2, S4"`.
  - Readiness Pillar 4 displays `"Mandatory Invariants: H3, H4, H9 Locked"` and `"Evaluated Soft Objectives: S1, S2, S4 Active (S3/5/6 Unscored)"`.
  - Failure banner surfaces raw classification pills like `INFEASIBLE` or `MODEL_INVALID` and raw `[H4]` constraint codes ahead of plain next steps.
  - Completion card displays `"Evaluated Quality Index"`, `"Soft penalty: X (S1, S2, S4)"`, `"Two-phase OR-Tools CP-SAT"`.
  - **Improvement:** Reframe default copy to `"Automatic Timetable Generator"`, clear readiness status (*Ready to Generate* / *Needs Attention*), plain progress messaging, plain-language problem explanation with an expandable `"Technical Details"` drawer (auto-shown in Advanced Mode).

### 3.6 Timetable Studio & Smart Editor (`TimetableStudioView.tsx`, 2,456 lines)
- **Grid & Editing Toolbar:**
  - Empty state instructs admin to `"trigger the authoritative Google OR-Tools CP-SAT solver... reconcile allotments, enforce H1–H10..."`.
  - Header badges show `0 Hard Violations` and `Quality: 92.4 / 100` instead of school-friendly `No Scheduling Conflicts` / `Timetable Quality: 92.4 / 100`.
  - Toolbar & Edit Mode bar expose `"Protected · Locked"` counts and cram multiple button groups on `<1280px` screens.
- **Slot Selection, Protection & Smart Suggestions (lines 1310–1740):**
  - Protection bar exposes raw enum terms (`Flexible`, `Protected (50x penalty)`, `Hard Lock`) directly to administrators. In Admin Mode, a clear toggle (**"Keep This Period Unchanged"** vs **"Allow Moving If Needed"**) is far clearer, while **Advanced Mode** exposes the full 3-tier `FLEXIBLE / PROTECTED / HARD_LOCK` selector!
  - Smart Suggestions panel displays `"Hard-constraint filters excluded conflicting moves (H4: 12, H6: 2)"`, `"Evaluating hard constraints H1–H10 and active soft objectives (S1, S2, S4)..."`, and badge labels like `+10 Penalty` instead of `Minor Trade-off` / `Improves Schedule` / `Same Quality`.
  - Grid cell destination pills currently show `+10 Pen`, `Conflict`, `Valid (+0.4)`, `Same` and raw tooltips like `Protection: PROTECTED`. Admin Mode should show `Best Fit`, `Valid`, `Minor Trade-off`, `Conflict (Auto-Fix Available)` / `Same Period`.
  - Swap/Move validation preview prints `"Checking OR-Tools CP-SAT H1–H10 hard constraints..."`, `"Hard Constraint Violation: Direct swap cannot be applied"`, and an always-expanded `Soft Objectives Breakdown (S1–S6)` table with `"Evaluated (0 Δ • 12 pen)"` and `"Not Evaluated (Stub)"`. That technical table belongs inside an expandable `"Technical Details"` section in Admin Mode (and directly visible in Advanced Mode).

### 3.7 Priority Diagnosis: Forced Changes / Adaptive Conflict Repair (`TimetableStudioView.tsx` lines 1742–1996)
Why non-technical testers found **Forced Changes** too complicated:
1. **Unclear headline & trigger framing:** Called `"Adaptive Conflict Repair Proposal"` accompanied by `OPTIMAL` / `FEASIBLE` / `Strategy B (Ring 1) — Neighbour Expansion` / `Independently Validated (H1–H10)` / `184 ms • Base Rev 3` right at the top before stating what problem occurred.
2. **Dense, jargon-heavy summary tiles:** Six tiles titled `Pre-Existing Conflicts`, `Introduced By Edit`, `Resolved By Repair`, `Remaining After Repair`, `Changed Assignments (0 Prot / 3 Flex)`, and `Quality Impact` force the user to assemble the story themselves.
3. **Confusing delta table columns:** Shows raw `PROTECTION` enums (`HARD_LOCK`, `PROTECTED`, `FLEXIBLE`) and technical `ROLE` badges (`REQUESTED_EDIT` vs `Repair Move`) instead of explaining *"Your Change"* vs *"Automatic Adjustment Needed"* and *"Before -> After"*.
4. **Soft Δ math clutter:** Inline line `Soft Δ (S1/S2/S4): -20 (S1 -20, S2 +0, S4 +0; S3/S5/S6 Not Evaluated)` appears in the primary summary.
5. **Does not answer the 5 admin questions in order:**
   - **Q1. What happened?** -> Needs a crisp plain-language **Problem Identified** block (e.g., *"Moving Priya Sharma to Period 3 conflicts with Class 6-B, where she is already scheduled."*).
   - **Q2. Why did it happen?** -> Explain clearly (*"A teacher cannot be in two classrooms at the same time — or an existing rule conflict blocked a simple swap."*), plus whether the conflict was caused by the edit or existed earlier.
   - **Q3. What will change?** -> Plain list/table showing **Your Requested Change** separately from **Other Periods Needed to Adjust**, highlighting Teachers, Classes, Subjects, Days/Periods, and Old -> New assignments.
   - **Q4. Will the timetable still be valid?** -> Explicit **Impact & Safety Check** summary (*Conflict resolved? Remaining issues? Were any locked/unchanged periods moved? Overall timetable quality effect?*).
   - **Q5. Do I want to approve?** -> Clear **Apply Changes** / **Reject Changes** (plus **Review Changes** toggle / Undo support), with all solver statuses, strategy trace (`Strategy A/B/C`), `S1/S2/S4` penalty deltas, `vars`, and constraint IDs (`H1–H10`) neatly placed in an expandable **`Technical Details`** disclosure!

### 3.8 Scheduling Insights (`SchedulingInsightsPanel.tsx`, 992 lines)
- **Usability issues:**
  - Header leads with `Rev X`, `OPTIMAL` outcome badge, and a dark technical `insights-telemetry-strip` (`Engine: CP-SAT Phase 1 • Status: OPTIMAL • Vars: ... • Constraints: ... • Obj / Bound: ...`).
  - Overview KPI card shows `S1+S2+S4 penalty`, `σ ... Internal idle gaps`, `H2`, and technical Soft Objective Breakdown (`S1–S6`).
  - **Missing interpretation:** Teacher Workload and Class Distribution tables display raw numbers (`internalIdleGaps`, `edgeFreePeriods`, `s4Penalty`, `maxSameSubjectConsecutivePeriods`) without plain-language takeaways explaining *when a condition is unusual, why it matters for teachers/students, and what next action can help* (e.g., inspecting uneven daily loads or opening an available cover teacher).

### 3.9 Settings Modal (`SettingsModal.tsx`, 508 lines)
- **What works well:** Clean 3-tab modal (`Appearance & Themes`, `Service & Connection`, `Engine Status & Diagnostics`) with JSON already tucked behind `<button>Expand Raw JSON</button>`.
- **Improvement:** Add Experience Mode preference selector (`Administrator Mode` vs `Advanced Mode`) and plain explanations for the scheduling service.

---

## 4. Baseline Non-Technical User Validation (Internal Heuristic Walkthrough)

*Methodology note: This baseline assessment reflects an internal heuristic evaluation walking through the 9 scenarios on the pre-Phase-4 codebase (`HEAD 15827e4`), not testing with external human participants.*

| # | Scenario | Baseline Friction Level | Specific Friction Observed Before Phase 4 |
|---|----------|------------------------|------------------------------------------|
| 1 | Understand application purpose on launch | **Medium** | Command Center & Sidebar immediately reference `CP-SAT`, `Axioms`, `H1–H10`, `S1–S6`. |
| 2 | Find a particular class timetable | **Low** | Easy via `Timetable Studio` -> `Class Timetable` -> `Select Standard & Div`. |
| 3 | Understand an existing scheduling conflict | **High** | Rule Verification & Failure banners lead with `INFEASIBLE`, `[H4]`, `[H2]`, and raw constraint jargon. |
| 4 | Make a simple timetable edit | **Medium** | Clicking `Edit Schedule` reveals dense destination pills (`+10 Pen`), 3-level protection bar (`50x penalty`), and `S1–S6 Breakdown`. |
| 5 | Understand proposed automatic repair | **High** | Panel displays `Adaptive Conflict Repair Proposal`, `OPTIMAL`, `Strategy A/B`, `Soft Δ`, `Prot / Flex` instead of plain What/Why/Changes/Impact. |
| 6 | Review & approve/reject forced changes | **High** | Table columns show `PROTECTION` (`FLEXIBLE`/`PROTECTED`) and `REQUESTED_EDIT` without clear distinction between user request and cascading adjustments. |
| 7 | Configure basic bell schedule | **Low–Medium** | Good visual layout in `Timetable Rules`, though references `"duration axioms"` and lacks a quick plain-English tip summary. |
| 8 | Find teacher workload information | **Medium** | `Scheduling Insights -> Teacher Workload` works well, but exposes `S4 Penalty`, `Internal Idle Gaps vs Edge Free` jargon and no interpretive takeaway. |
| 9 | Export a class timetable | **Low** | Clear buttons at bottom of Studio (`Master Excel`, `Class PDF`, CSVs) and Quick Export in Command Center; toast feedback could be friendlier. |

---

## 5. Frontend Performance & Architecture Findings

1. **Bundle bloat (`536.73 kB` single JS chunk):**
   - `frontend/src/App.tsx` statically imports all 6 route views/modals at startup, meaning users opening `CommandCenterView` parse all 3,706 lines of `SchoolSetupView.tsx` and 2,456 lines of `TimetableStudioView.tsx` up front.
   - Converting route views (`SchoolSetupView`, `TimetableRulesView`, `GenerateTimetableView`, `TimetableStudioView`, `SettingsModal`) to `React.lazy` + `Suspense` will split the main bundle substantially without altering behavior.
2. **Large Studio component & full-grid re-renders:**
   - `TimetableStudioView.tsx` is 2,456 lines and renders the entire timetable grid inline. Extracting a memoized `TimetableGridCell` component (`React.memo`) and extracting a dedicated `ConflictRepairPanel` component keeps state transitions (hover, repair preview, protection badge updates, notice dismissal) fast and maintainable.
3. **Small desktop viewport layout (`<1280px`):**
   - Studio's `.studio-toolbar` has mode toggle, entity selector, 3 view tabs, `Edit Schedule`, `Undo`/`Redo`, and `Generate` horizontally on one row, risking crowding below `1280px`. Adding cleaner wrapping/compact spacing rules ensures comfortable fit at `1024px–1280px`.
4. **Oxlint hygiene:**
   - Moving `DEFAULT_CONSTRAINTS` out of `SchoolSetupView.tsx` into `src/utils/constraintDefaults.ts` resolves the `react/only-export-components` warning cleanly.

---

## 6. Phase 4 Implementation Plan

1. **Experience Mode State (`src/utils/experienceMode.ts`):** Create persistent `ExperienceMode` (`'admin' | 'advanced'`, default `'admin'`) with clean React context/hook + TopNavigation pill toggle + Settings option so there is zero UI duplication.
2. **Terminology & Formatting Helpers (`src/utils/plainLanguage.ts`):** Pure, unit-tested helpers converting solver statuses, strategy codes, protection levels, H1–H10 / S1–S6 labels, and conflict repair summaries into accurate administrator-friendly descriptions (preserving Advanced Mode precision and `S3/S5/S6 NOT_EVALUATED` integrity).
3. **Priority Redesign — Forced Changes / Adaptive Repair (`src/components/studio/ConflictRepairPanel.tsx`):** Present **Problem Identified**, **What We Recommend**, **What Will Change** (Your Requested Change vs Needed Adjustments), **Impact**, clear **Review / Apply Changes / Reject Changes** buttons, and an expandable **Technical Details** disclosure (auto-openable in Advanced Mode).
4. **Simplify Timetable Studio Editing & Performance (`TimetableStudioView.tsx`, `TimetableGridCell.tsx`):** Streamlined 3-step guided edit banner, plain protection control (`Keep This Period Unchanged` in Admin Mode vs 3-tier selector in Advanced Mode), friendly destination labels & filterable Smart Suggestions, expandable Technical Details for `S1–S6` impact breakdown.
5. **Simplify Command Center, Generate Timetable, Timetable Rules, School Setup, Scheduling Insights & Sidebar:** Mode-aware copy, interpretive findings + suggested next steps in Scheduling Insights, clear empty/guidance/export states, and `<1280px` CSS polish.
6. **Code-Splitting & Hygiene:** Lazy-load secondary views/modals in `App.tsx`, extract `constraintDefaults.ts` from `SchoolSetupView.tsx`, add unit tests in `frontend/tests/`, verify lint/typecheck/build/backend regression tests, and perform post-change heuristic evaluation across all 9 scenarios.
