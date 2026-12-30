# Phase 4 Correction Audit — Repository, Dual-Mode UI & Usability Overhaul

**Project:** SIES Timetable Generator (`v1.3.0`)  
**Branch:** `adaptive_scheduling_conflict_repair`  
**Audit Baseline Commit:** `5629c4c` (`Phase 4: Update final report with rebuilt v1.3.0 NSIS desktop package details`)  
**Working Tree Note:** Only `config/school-config.yaml` shows CRLF stat metadata (`M` with empty whitespace-ignored diff).

---

## 1. Executive Summary of Audit Findings

An end-to-end inspection of the current codebase, Git history (`5629c4c`, `5cb10ec`, `15827e4`, `e170b40`, `a66dc13`), frontend React modules, and Java CP-SAT / validator / HTTP layers identified **two primary defect groups** that must be corrected cleanly without rebuilding the application:

1. **Failed Dual-Mode UX Architecture (`Administrator Mode` vs `Advanced Mode`):**
   - Previous Phase 4 (`5cb10ec`) split labels, controls, status badges, validation explanations, protection buttons, and technical diagnostics behind an `ExperienceModeContext` toggle (`Admin View | Advanced`) persisted in `localStorage` (`sies.experienceMode.v1`).
   - Instead of producing one intuitive product, this created split terminology across 12 components (`TopNavigation`, `Sidebar`, `FooterBar`, `SettingsModal`, `CommandCenterView`, `GenerateTimetableView`, `SchoolSetupView`, `TimetableRulesView`, `TimetableStudioView`, `ConflictRepairPanel`, `TimetableGridCell`, `SchedulingInsightsPanel`), hid the `Protected` (`Avoid Moving`) assignment level when not already active (`TimetableStudioView.tsx:1423`), hid `S1/S2/S4` per-objective breakdown in Admin View unless expanded in one panel while keeping technical metrics/badges gated in other views, and introduced confusing duplicate view switches in both the top navigation bar and Settings modal.
   - **Corrective Direction:** Remove the dual-mode system (`experienceMode.ts`, `experienceModeStore.ts`, `ExperienceModeContext.tsx`, mode toggle pills, Settings View Level selector, and all `isAdvancedMode` / `experienceMode` conditionals) completely. Deliver **one unified school-administration interface** that speaks plain, clear language in primary workflows while keeping technical diagnostics (`H1–H10`, `S1–S6`, solver telemetry, penalty deltas, independent validation trace, methodology notes, and all 3 lock levels) accessible contextually through collapsed-by-default expandable sections (`Technical Details`, `Constraint Information`, `Solver Diagnostics`, `Optimization Impact`).

2. **Soft-Constraint End-to-End Pipeline Defects (`S1–S6`):**
   - Several concrete bugs affect priority-to-enablement synchronization, reset synchronization, API guardrails, validator status clarity (`Disabled` vs `Not Evaluated`), workspace-mode solve consistency, and an observed intermittent solver-to-validator discrepancy (`ScheduleAnalyticsServiceTest.java:378`, failing both in earlier `task-808` and baseline `task-1051`). Full findings are documented in [PHASE_4_SOFT_CONSTRAINT_AUDIT.md](file:///C:/Users/souri/.gemini/antigravity/worktrees/Time%20Table%20generator-GIT/adaptive_scheduling_conflict_repair/PHASE_4_SOFT_CONSTRAINT_AUDIT.md).

---

## 2. Inventory of Dual-Mode Code to Remove / Unify

| File | Current Dual-Mode Mechanism | Action Required |
|---|---|---|
| `frontend/src/utils/experienceMode.ts` | Defines `ExperienceMode = 'admin' \| 'advanced'`, `localStorage` persistence `sies.experienceMode.v1` | **Delete file** |
| `frontend/src/context/experienceModeStore.ts` | React Context store & `useExperienceMode()` hook | **Delete file** |
| `frontend/src/context/ExperienceModeContext.tsx` | `ExperienceModeProvider` wrapper | **Delete file** |
| `frontend/src/main.tsx` | Wraps `<App />` in `<ExperienceModeProvider>` | Remove provider wrapper |
| `frontend/src/components/layout/TopNavigation.tsx` & `layout.css` | Renders `.mode-switcher-pill` (`Admin View \| Advanced`), `isAdvancedMode` status/action wording | Remove pill switcher, `.mode-switcher-pill` CSS, and `isAdvancedMode` conditionals; unify on clear institutional terms (`Service Ready` / `Service Paused`, `Start Service`) |
| `frontend/src/views/SettingsModal.tsx` | `Appearance & Mode` tab with `Interface View Level` 2-card selector + duplicate JVM version line (`lines 524-527`) | Remove `Interface View Level` card, rename tab `Appearance`, fix duplicate JVM line |
| `frontend/src/components/layout/Sidebar.tsx` | Switches `Mandatory Rules` vs `Hard Constraints (H1–H10)`, `Scheduling Preferences` vs `Soft Objectives (S1–S6)`, `Solving...` vs `Creating...`, `Optimizer Engine` vs `Scheduling Service` | Unify to clear school terms (`Mandatory Rules`, `Scheduling Preferences`, `Scheduling Service`) |
| `frontend/src/components/layout/FooterBar.tsx` | Forks online/offline labels by `isAdvancedMode` | Unify cleanly while retaining `v1.3.0` & sync timestamp |
| `frontend/src/utils/plainLanguage.ts` | Accepts `mode: ExperienceMode` on `getHardRuleCopy`, `getSoftRuleCopy`, `formatProtectionDisplay`, `formatDestinationDisplay`, `formatSuggestionImpactBadge`, `formatStrategyPlainExplanation`, `formatRepairOutcomeStatus`, `buildRepairAdminViewModel` | Remove `mode` parameter everywhere; return unified plain-language primary labels paired with optional technical subtitles/details where helpful |
| `frontend/src/views/CommandCenterView.tsx` | Forks readiness cards and hub wording by `isAdvancedMode` | Unify copy cleanly; keep technical summary contextual |
| `frontend/src/views/GenerateTimetableView.tsx` | Forks step labels, solver card title, result KPIs; `<details>` telemetry already present | Unify copy cleanly; keep `<details className="solver-telemetry-details">` collapsed by default |
| `frontend/src/views/SchoolSetupView.tsx` | Forks KPI labels, hard/soft titles, `S3/S5/S6` conflict banners, `/ 6 Active` vs `/ 3 Active` denominator bug | Unify card headers, status badges (`Active`, `Inactive`, `Not Evaluated`), fix handlers & reset sync |
| `frontend/src/views/TimetableRulesView.tsx` | Same `isAdvancedMode` forks across Hard/Soft tabs and footer bar; weight=0 re-enable bug & reset desync bug | Unify tabs, status pills, expandable Technical Details where helpful, fix weight=0 and reset sync |
| `frontend/src/views/TimetableStudioView.tsx` | Forks quality/violations badges, slot highlights, hides `Protected` button unless active, gates rejection rule breakdown & `Soft Objectives Breakdown` inline vs `<details>`, Rule Verification columns | Unify language, expose all 3 protection levels clearly (`Flexible`, `Protected`, `Hard Lock`), place technical rule breakdown & soft-penalty delta inside collapsed-by-default `<details>` sections |
| `frontend/src/components/studio/TimetableGridCell.tsx` | Accepts `mode: ExperienceMode` prop | Remove `mode` prop; render consistent cell pills & tooltips |
| `frontend/src/components/studio/ConflictRepairPanel.tsx` | Forks headline/status/buttons (`Reject Repair` vs `Reject Changes`), auto-expands `<details>` in Advanced, hides `Protection` column in Admin | Unify onto administrator-friendly 6-section flow (`Your Requested Edit`, `Problem Identified`, `Changes Needed to Fix the Timetable`, `Other Affected Classes and Teachers`, `Before and After`, `Review Changes`) with collapsed-by-default `Technical Details` |
| `frontend/src/components/insights/SchedulingInsightsPanel.tsx` | Forks KPI cards, hides `σ`, `S4 Penalty` column, `CP-SAT` strip behind `isAdvancedMode` | Unify cards & plain-language findings (`What This Means For Your School`), expose CP-SAT telemetry strip inside a collapsed-by-default `<details>` section, keep `Active / Inactive / Not Evaluated` status truthful |
| `frontend/tests/plainLanguage.test.mjs` | Imports `experienceMode.ts` & tests dual-mode outputs | Update tests for unified single-mode helpers and add objective status / soft-constraint state helpers |

---

## 3. Additional Usability & Forced Changes Gaps Identified

1. **Forced Changes Section Clarity (`ConflictRepairPanel.tsx`):**
   - Requirement asks for explicit, easily scannable sections: `Your Requested Edit`, `Problem Identified`, `Changes Needed to Fix the Timetable`, `Other Affected Classes and Teachers`, `Before and After`, and `Review Changes`.
   - Currently `ConflictRepairPanel` uses numbered `1. Problem Identified`, `2. What We Recommend`, `3. What Will Change`, `4. Impact on the Timetable`, and merges the requested edit with cascade moves inside a single table instead of highlighting **Your Requested Edit** and **Other Affected Classes and Teachers** cleanly alongside **Before and After**.
   - **Plan:** Restructure the panel's unified layout cleanly so administrators immediately see all 6 sections in plain school language, explicitly distinguishing `Conflicts introduced by your edit` vs `Conflicts that already existed`, `Conflicts resolved`, and `Remaining conflicts`, with expandable `Technical Details` collapsed by default.

2. **Assignment Protection Clarity (`TimetableStudioView.tsx` & `ConflictRepairPanel.tsx`):**
   - Previous Admin Mode hid the `Protected (Avoid Moving)` option unless already set (`line 1423`). All three protection semantics (**Flexible**, **Protected — Avoid Moving**, **Hard Lock — Never Move**) should be visible in one unified control bar with concise plain explanations of what happens during automatic repair.

3. **Responsive Behaviour (<1280px):**
   - Must verify cleanly at `1366x800`, `1150x740`, and `1024x768`, ensuring header badges, Studio toolbars, Rules cards, Constraints sliders, and Forced Changes delta tables fit without clipping or horizontal overflow.

---

## 4. Phased Correction Execution Plan

1. **Phase 1 (Dual-Mode Removal):** Delete `experienceMode.ts`, `experienceModeStore.ts`, `ExperienceModeContext.tsx`; remove provider & all `isAdvancedMode` / `mode: ExperienceMode` conditionals across the 15 frontend files; update `plainLanguage.test.mjs`.
2. **Phase 3 (Soft-Constraint Overhaul — Backend & Frontend):** Fix all audited defects in `ScheduleValidator`, `ScheduleEditorService`, `AdaptiveRepairSolver`, `CpSatTimetableSolver`, `TimetableHttpServer`, `SchoolConfig`, `ManualTimetableModel`, `TimetableRulesView`, `SchoolSetupView`, `SchedulingInsightsPanel`, `TimetableStudioView`, and `constraintDefaults.ts`. Add comprehensive JUnit and Node unit tests covering all 12 mandatory soft-constraint checks.
3. **Phases 2, 4 & 5 (Unified UX, Forced Changes, Responsiveness):** Polish plain language, button hierarchy, contextual explanations, collapsed-by-default Technical Details panels, restructured Forced Changes workflow, and responsive CSS rules tested live at `1366x800`, `1150x740`, and `1024x768`.
4. **Phases 6 & 7 (Full Regression, Live App Validation, Packaging & Reports):** Execute full Maven tests, frontend lint/tests/build, live browser verification with screenshots, rebuild Windows NSIS `v1.3.0` package if feasible, verify runtime, and complete all Phase 4 reports cleanly.
