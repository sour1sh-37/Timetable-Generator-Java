# PHASE 4: ADMINISTRATOR EXPERIENCE & USABILITY IMPLEMENTATION REPORT

**Project:** SIES Timetable Generator (`v1.3.0`)  
**Branch:** `adaptive_scheduling_conflict_repair`  
**Phase Scope:** Usability, Progressive Disclosure, Terminology Stratification & Frontend Performance  

---

## 1. Architectural Overview & Core Principles

Phase 4 transforms the SIES Timetable Generator interface into an intuitive, administrator-friendly desktop application **without duplicating the React application, removing technical capabilities, or altering backend CP-SAT solver behavior**.

All usability enhancements follow four strict engineering principles:
1. **Single Codebase, Dual Experience Modes:** One unified React component tree renders both **Administrator Mode (default)** and **Advanced Mode** via `ExperienceModeProvider` (`frontend/src/context/ExperienceModeContext.tsx`) and pure helpers (`frontend/src/utils/experienceMode.ts`, `frontend/src/utils/plainLanguage.ts`).
2. **Progressive Disclosure Over Deletion:** Technical diagnostics (H1–H10 IDs, S1–S6 objective penalty scores, strategy trace Logs A/B/C, variable counts, raw JSON diagnostics, 3-level lock semantics `HARD_LOCK` / `PROTECTED` / `FLEXIBLE`) remain completely accessible via expandable `<details>` sections or by switching to **Advanced Mode**.
3. **Honesty About Unscored Rules:** S3, S5, and S6 remain strictly disabled and transparently marked **`Inactive (Not Scored)`** in Administrator Mode and **`NOT EVALUATED`** in Advanced Mode. Plain language never implies active optimization for unimplemented objectives.
4. **Transactional Safety Unchanged:** All manual edits and adaptive repairs continue to require explicit administrator approval, independent H1–H10 validation (`independentValidationPassed`), schedule revision matching (`expectedRevision`), transactional Undo/Redo, and background export synchronization.

---

## 2. Interface Experience Modes (Administrator Default vs. Advanced)

### Files Added / Modified
- **`frontend/src/utils/experienceMode.ts`** *(New)*
  - Defines `ExperienceMode = 'admin' | 'advanced'` persisted in `localStorage` (`sies.experienceMode.v1`), defaulting cleanly to `'admin'`.
- **`frontend/src/context/experienceModeStore.ts`** & **`frontend/src/context/ExperienceModeContext.tsx`** *(New)*
  - React Context (`ExperienceModeProvider`) and hook (`useExperienceMode()`) cleanly separated for React Fast Refresh compatibility (`oxlint`).
- **`frontend/src/main.tsx`**
  - Wraps `<App />` in `<ExperienceModeProvider>`.
- **`frontend/src/components/layout/TopNavigation.tsx`** & **`layout.css`**
  - Adds a compact segmented pill toggle (`Admin View | Advanced`) in the global header bar plus cleaner engine status badges (`Ready` / `Service Paused` vs `Engine Online` / `Engine Offline`).
- **`frontend/src/views/SettingsModal.tsx`**
  - Adds an **Interface View Level** selector card inside **Appearance & Mode**, explaining Administrator Mode vs Advanced Mode clearly.
- **`frontend/src/components/layout/Sidebar.tsx`** & **`FooterBar.tsx`**
  - Dynamically renders `Mandatory Rules` & `Scheduling Preferences` (Admin Mode) vs `Hard Constraints (H1–H10)` & `Soft Objectives (S1–S6)` (Advanced Mode), and simplifies bottom service telemetry (`Scheduling Service: Ready` vs `Optimizer Engine: Online`).

---

## 3. Priority Redesign: Forced Changes / Adaptive Conflict Repair

### Component Extracted
- **`frontend/src/components/studio/ConflictRepairPanel.tsx`** *(New)*
- **`frontend/src/utils/plainLanguage.ts`** *(New)* — specifically `buildRepairAdminViewModel`, `formatRepairOutcomeStatus`, `formatStrategyPlainExplanation`, `formatConflictEntryPlain`.

### How Forced Changes Now Answers the 5 Administrator Questions
Instead of leading with solver statuses (`OPTIMAL`), strategy traces (`Strategy B (Ring 1)`), six abbreviated stat tiles (`0 Prot / 3 Flex`), and raw enums (`REQUESTED_EDIT`, `HARD_LOCK`), **Administrator Mode** displays an ordered narrative:

1. **Header & Headline:** Displays `"Changes Needed to Fix the Timetable"` (when solvable) or clear problem headline (e.g., `"Automatic Fix Not Possible Without Breaking Rules"`, `"Automatic Search Timed Out"`, `"Automatic Adjustment Cancelled"`) with plain status badges (`Ready to Apply`, `Valid Fix Found`, `No Valid Fix`).
2. **1. Problem Identified (What happened & Why did it happen?):**
   - Summarizes the actual conflict in school terms (class, teacher, period, reason).
   - Explicitly states whether the conflict was **caused directly by the requested change** or **already existed in the timetable before this edit**, preventing false blame.
3. **2. What We Recommend:**
   - Translates the repair scope into plain English (`"Adjusted only nearby classes and periods directly connected to this edit"` vs `"Expanded search slightly..."`), showing the number of affected classes, teachers, and period slots, and reassuring the administrator that the active timetable will not change unless approved.
4. **3. What Will Change:**
   - Displays affected classes (clickable to jump to the class grid) and teachers, plus a clean table labeled **`Your Requested Edit`** vs **`Needed Adjustment`** showing `Day & Period`, `Current Period`, and `Proposed New Period`.
5. **4. Impact on the Timetable (Will it still be valid?):**
   - Plain checklist confirming:
     - **Validity:** All mandatory school rules remain satisfied (`independentValidationPassed && remainingCount === 0`).
     - **Conflicts:** Count resolved and remaining (`0 scheduling conflicts remain`).
     - **Protected Periods:** Whether any protected periods had to move.
     - **Schedule Quality:** Direction (`improved slightly`, `stayed the same`, or `dipped slightly`) with actual before/after scores.
6. **5. Administrator Actions & Progressive Disclosure:**
   - Clear buttons: **`Review Changes`** (toggles full period table visibility), **`Reject Changes`**, and **`Apply Changes`** (with post-apply **`Undo Applied Repair`** banner/button preserved).
   - Expandable **`Technical Details`** `<details>` panel (collapsed by default in Admin Mode, expanded by default in Advanced Mode) retains all constraint IDs (`H1–H10`), pre-existing vs introduced trace records, solver status, elapsed ms, variable counts, `Prot / Flex` breakdown, and `S1 / S2 / S4` deltas (with `S3, S5, S6` explicitly marked `NOT EVALUATED`).

---

## 4. Simplified Timetable Editing & Rule Language Across Views

- **`frontend/src/views/TimetableStudioView.tsx`** & **`TimetableGridCell.tsx`** *(New)*
  - **2-Step Edit Guide:** Clear instruction banner (`Step 1 — Select a Period` -> `Step 2 — Choose Replacement`).
  - **Familiar Subject Dropdown:** Added a `<select>` (`All Class Subjects` + subjects in the active class) alongside the search box in Suggested Replacements.
  - **Simplified Period Protection Control:** Admin Mode offers **`Allow Moving If Needed`** (`FLEXIBLE`) and **`Lock Period (Never Move)`** (`HARD_LOCK`) cleanly (showing `Avoid Moving` when `PROTECTED` is already active), while Advanced Mode retains the full 3-button (`Flexible`, `Protected`, `Hard Lock`) bar with penalty explanation.
  - **Plain Destination & Suggestion Badges:** `Great Fit`, `Available`, `Caution`, `Minor Trade-off`, `Clash (Fixable)`, `Improves Balance`, `Good Choice`; prominent **`Fix Automatically`** button replaces `Preview Repair` when a swap conflicts directly.
  - **Expandable Breakdown:** `Soft Objectives Breakdown (S1–S6)` sits inside an expandable `Technical Details` toggle in Admin Mode and displays inline in Advanced Mode.
  - **Exporters & Rule Verification Tab:** Uses plain titles (`Mandatory School Rules`, `Download & Print Timetables`) in Admin Mode and full H1–H10/S1–S6 IDs/penalties in Advanced Mode.

- **`frontend/src/components/insights/SchedulingInsightsPanel.tsx`** & **`views.css`**
  - Adds **`What This Means For Your School`** card using `buildPlainInsightsFindings(...)` — derives factual takeaways (rule validity, uneven daily teacher loads, mid-day waiting gaps suitable for cover/substitution, repeated same-day class subjects) with **Finding**, **Why it matters**, and one-click section navigation buttons.
  - Gates raw CP-SAT telemetry strip (`Phase 1`, `vars`, `Obj / Bound`), `σ` std dev, and `S4 Penalty` column to **Advanced Mode**.

- **`frontend/src/views/CommandCenterView.tsx`**, **`GenerateTimetableView.tsx`**, **`TimetableRulesView.tsx`**, **`SchoolSetupView.tsx`**
  - Adapted headings, readiness cards, solver progress banners, generation completion summaries, and H1–H10 / S1–S6 descriptions via `getHardRuleCopy` / `getSoftRuleCopy` based on active Experience Mode.
  - Moved `DEFAULT_CONSTRAINTS` into `frontend/src/utils/constraintDefaults.ts` *(New)* so `SchoolSetupView.tsx` exports only components cleanly.

---

## 5. Frontend Performance & Layout Optimization (`<1280px`)

1. **Route-Level Code Splitting (`frontend/src/App.tsx`):**
   - Converted `SchoolSetupView`, `TimetableRulesView`, `GenerateTimetableView`, `TimetableStudioView`, and `SettingsModal` to `React.lazy(...)` + `<Suspense>`, keeping initial startup (`CommandCenterView`) fast.
   - Reduced main entry JS bundle from **`536.73 kB`** (`140.54 kB` gzip, with Vite chunk-size warning) down to **`278.34 kB`** (`84.75 kB` gzip, **-48.1%**, zero chunk-size warnings).
2. **Grid Cell Memoization (`TimetableGridCell.tsx`):**
   - Extracted timetable cells into `React.memo(TimetableGridCell)` paired with memoized `useCallback` `handleCellClick` and `useMemo` subject list, eliminating redundant cell re-renders during notice timers, suggestion filtering, and repair panel interactions.
3. **Small Viewport Responsiveness (`layout.css`, `studio.css`, `rules.css`, `generate.css`):**
   - Added media rules below `1180px–1280px` so the header actions bar, mode switcher pill, Studio toolbar, grid header badges, export bar, Rules navigation tabs, and Generate steps wrap cleanly without horizontal clipping.
