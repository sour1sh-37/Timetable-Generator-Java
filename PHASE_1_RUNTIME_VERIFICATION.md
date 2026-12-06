# Phase 1 Final Runtime Verification Report

## 1. Java Version & Build/Runtime Environment

- **Host JDK / Runtime Available:** No Java 21 JDK is installed on this Windows host (verified across `C:\Program Files` and `C:\Users\souri`). Installed Java runtimes/compilers found:
  - `C:\Program Files\Java\jdk-25` — **Java `25.0.1` LTS** (`Java(TM) SE Runtime Environment build 25.0.1+8-LTS-27`)
  - `C:\Program Files\Java\jre-1.8` — JRE 1.8
  - IDE extension embedded JRE `25.0.4.1` (`redhat.java`)
- **Bytecode Target:** `pom.xml` configures `<maven.compiler.source>21</maven.compiler.source>`, `<maven.compiler.target>21</maven.compiler.target>`, and `<maven.compiler.release>21</maven.compiler.release>`.
- **Build Result:** `mvn package -DskipTests` (with `JAVA_HOME=C:\Program Files\Java\jdk-25`) succeeded in `4.910 s`, producing `target/timetable-generator-1.0.0.jar` and dependency libraries in `target/lib/`.
- **Frontend Production Bundle:** `frontend/dist` built via `npm run build` (`vite v8.3.4`, `tsc -b`) and served via `vite preview --host 127.0.0.1 --port 5173 --strictPort`.

---

## 2. Runtime Execution Setup

1. **Packaged Java Backend Daemon** (using the exact launch flags from `src-tauri/src/lib.rs` `spawn_java_backend`):
   - Command: `C:\Program Files\Java\jdk-25\bin\java.exe --enable-native-access=ALL-UNNAMED -Djava.awt.headless=true -jar target\timetable-generator-1.0.0.jar --server 8080`
   - Bound strictly to `http://127.0.0.1:8080`.
2. **Frontend Production Preview:** `http://127.0.0.1:5173/` (`vite preview`).
3. **Interactive UI Verification:** Executed via browser automation against `http://127.0.0.1:5173/` (`BROWSER_HOST_FACTS`: visited origin `http://127.0.0.1:5173`, zero blocked origins, zero browser console errors).
4. **Direct Live API & Export Verification:** Executed via HTTP REST calls against `http://127.0.0.1:8080` and direct inspection of generated files in `output/`.

---

## 3. Workflow Verification Results

### 1. Application Startup, Generation & Studio Baseline
- **Result:** **PASS (under Java 25.0.1 running Java-21 bytecode target)**
- Landing page loaded HTTP `200`, displayed `Engine Online` (`Optimizer Engine: Online`), `26 Classes` (Standards 5–10), `44 Teachers`, `25 Subjects`, `48 Periods/Wk`, and `0 Blocking Issues`.
- Clicking **Generate 2026–27 Schedule** ran the 7-step Google OR-Tools CP-SAT solve (`Phase 1` feasibility in `5.133 s`; full generation `36.11 s`), producing a valid 26-class timetable with `0 Hard Violations` and `Quality: 83.0 / 100`.

### 2. Smart Replacement Suggestions Workflow
- **Result:** **PASS**
- **UI Workflow (`Class V/C`, Monday Period 3 — `MUSIC · SL`):**
  - Displayed `Smart Replacement Suggestions` with `5 Valid / 47 Evaluated` and filter summary `Hard-constraint filters excluded conflicting moves (H4: 59, H1: 5, H2: 8, H8: 5)`.
  - Ranked suggestions spanned `#1 • HINDI (YP) Improves (+0.3)` (`WEDNESDAY P5`) through `#5 • MARATHI (PI) +200 Penalty` (`FRIDAY P3`).
  - Subject context filter (`Filter by subject`) tested on Saturday Period 5 (`COMPUTER · NM`, `9 Valid / 47 Evaluated`): entering `MATHS` and clicking `Refresh` re-ranked all `MATHS (NN)` candidates to ranks `#1–#3` ahead of `COMPUTER` (`#4`) and `ART` (`#5`); clearing and refreshing restored default ranking.
- **API Verification (`POST /api/schedule/edit/suggestions` on `VC`, `MONDAY Period 3`):**
  - Confirmed `Evaluated=47`, `Valid=5`, `RejectedRules={"H4":59,"H1":5,"H2":8,"H8":5}`.
  - Every returned suggestion had `isValid=True`, non-empty `reasons`, accurate `softPenaltyDelta` (`-160`, `-90`, `-80`, `+120`, `+200`), and full `preview`. No hard-constraint-violating candidates were returned.

### 3. Destination Classification & Highlighting
- **Result:** **PASS**
- **UI Verification:** Clicking Monday Period 3 annotated 54 active slots across the grid with legend chips (`Valid`, `Warning / Penalty`, `Blocked (Hard Conflict)`), cell badges (`Conflict`, `Warning`, `+120 Pen`, `+200 Pen`), and diagnostic hover tooltips (e.g., `[H4] Teacher Clash`, `[H2] Max Continuous Lectures Exceeded`).
- **API Verification (`POST /api/schedule/edit/destinations` on `VC`, `MONDAY Period 3`):**
  - Observed classification distribution: `INVALID=42, SOURCE=1, VALID_WITH_PENALTY=2, VALID_WITH_WARNING=3`.
  - Wednesday Period 5 returned `classification=VALID_WITH_WARNING`, `softBefore=8500`, `softAfter=8340`, `softDelta=-160`, `qualDelta=0.3199999999999932`. *(See Defect 2 regarding why `VALID_WITH_WARNING` triggers when existing school-wide warnings remain.)*

### 4. Before-and-After Previews & Quality/Penalty/S3-S5-S6 Inspection
- **Result:** **PASS (with minor reporting defect noted below)**
- Selecting Wednesday Period 5 (`HINDI · YP`) for Monday Period 3 (`MUSIC · SL`) rendered Before/After diffs for `MONDAY • Period 3` and `WEDNESDAY • Period 5`, `Quality: 83.0 → 83.3 (+0.3)`, `Soft Penalty Δ: -160`, `Teachers Touched: SL, YP`, and `Projected Schedule Quality Index: 83.3 / 100`.
- **Direct Preview API (`POST /api/schedule/edit/validate`) Soft Objective Breakdown (`softObjectiveImpacts`):**
  - `S1 (Subject Lectures Evenly Distributed)`: `evaluated=True`, `before=0`, `after=0`, `delta=0` (`Daily distribution excess periods: 0 (Penalty: 0)`)
  - `S2 (Two-Period Non-Consecutive Days)`: `evaluated=True`, `before=2340`, `after=2340`, `delta=0` (`Consecutive day occurrences for 2-period subjects: 26 (Penalty: 2340)`)
  - **`S3 (Core Subjects Morning Placement)`**: **`evaluated=False`**, `before=0`, `after=0`, `delta=0`, `note=Advisory soft preference (weight: 50).`
  - `S4 (Teacher Daily Workload Balance)`: `evaluated=True`, `before=6160`, `after=6000`, `delta=-160` (`Workload distribution deviations: 150 (Penalty: 6000)`)
  - **`S5 (Preferred Teacher Time Window)`**: **`evaluated=False`**, `before=0`, `after=0`, `delta=0`, `note=Advisory soft preference (weight: 30).`
  - **`S6 (Activity Subject Afternoon Placement)`**: **`evaluated=False`**, `before=0`, `after=0`, `delta=0`, `note=Advisory soft preference (weight: 20).`
- **Verification conclusion on S3, S5, S6:** The preview quality delta (`83.0 -> 83.32`, `-160` penalty) comes solely from implemented soft objective `S4`. Stubbed objectives `S3`, `S5`, and `S6` report `evaluated=false` and `0` before/after/delta scores in the preview API, so they are **not** presented or summed as calculated improvements.

### 5. Cancellation Leaves Original Schedule Unchanged
- **Result:** **PASS**
- **UI Verification:** After opening the Preview for Monday P3 ↔ Wednesday P5, clicking `Cancel` dismissed the preview and deselected Slot 1; `Quality` remained `83.0 / 100` and Monday P3 / Wednesday P5 retained `MUSIC · SL` / `HINDI · YP`.
- **API Verification:** Calling `/api/schedule/edit/destinations`, `/suggestions`, and `/validate` left `summary.revision` unchanged (`before=5, afterValidate=5`).

### 6. Applying an Edit Updates the Correct Schedule
- **Result:** **PASS**
- Applying Monday P3 ↔ Wednesday P5 (`VC`) updated only Monday P3 (`HINDI · YP`) and Wednesday P5 (`MUSIC · SL`), updated Quality to `83.3 / 100`, incremented `revision` (`Rev 5 -> Rev 6`), and left unrelated slots such as Monday P1 (`EVS II · SM`) untouched.

### 7. Existing Slot Swapping & Undo / Redo
- **Result:** **PASS**
- Manually clicking Monday P3 (`MUSIC · SL`) and Wednesday P5 (`HINDI · YP`) in Edit Mode validated cleanly and applied the swap (`1 Edit in Session`).
- Clicking `Undo` reverted `Mon P3` to `MUSIC · SL`, `Wed P5` to `HINDI · YP`, and Quality to `83.0 / 100`.
- Clicking `Redo` reapplied `Mon P3` to `HINDI · YP`, `Wed P5` to `MUSIC · SL`, Quality to `83.3 / 100`, and displayed `✓ Redo applied: Slot positions reapplied. Background export refresh queued.`
- Clicking Saturday Period 5 selected `Saturday Period 5 (COMPUTER - NM)` (not Period 6), clicking `RECESS · BREAK` did not select anything, and `Deselect` cleared selection.

### 8. Concurrent Generation and Editing Protection
- **Result:** **PASS**
- **Optimistic Revision Guard:** `POST /api/schedule/edit/apply` with stale `expectedRevision` (`rev + 99`) returned **HTTP `409`** (`{"status":"CONFLICT","error":"The timetable changed since this preview was calculated. Please re-validate before applying."}`).
- **In-Flight Generation Lock:** Started a new solve via `POST /api/solve/start` (`status=ACCEPTED`, confirmed `RUNNING step=5` in `/api/solve/status`), and issued concurrent requests to all four edit endpoints:
  - `POST /api/schedule/edit/destinations` -> **HTTP `409 CONFLICT`** (`"Timetable generation is currently in progress."`)
  - `POST /api/schedule/edit/suggestions` -> **HTTP `409 CONFLICT`** (`"Timetable generation is currently in progress."`)
  - `POST /api/schedule/edit/validate` -> **HTTP `409 CONFLICT`** (`"Timetable generation is currently in progress. Wait for generation to finish before editing."`)
  - `POST /api/schedule/edit/apply` -> **HTTP `409 CONFLICT`** (`"Cannot apply timetable edits while timetable generation is in progress."`)
- Cancelling via `POST /api/solve/cancel` aborted the solve (`FAILED` solve state) while preserving the active committed schedule (`scheduleAvail=True`, `rev=6`, `exportsSynced=True`).

### 9. Export Synchronization After Edits
- **Result:** **PASS**
- `POST /api/schedule/edit/apply` returned immediately with `rev=6`, `exportsSynced=False`, `exportsPending=True`.
- `Sync Exports Now` button in UI transitioned badge from `Export Sync Pending` to `Exports Synced (Rev 4)` / `Exports Synced (Rev 5)`.
- Calling `POST /api/export/sync` confirmed `exportsSynced=True, currentRevision=6, exportedRevision=6`.
- `GET /api/export/download?type=student_csv` returned HTTP `200` containing the swapped slot (`5,C,V/C,Monday,"EVS II (SM)","MARATHI (PI)","HINDI (YP)",...`), `GET /api/export/download?type=pdf&class=VC` returned HTTP `200` (`4747` bytes), and `output/student_timetable.csv` & `output/teacher_timetable.csv` on disk matched the latest schedule.

### 10. Class & Faculty Timetable Views and Violation Navigation
- **Result:** **PASS**
- Class dropdown (`V/A`..`X/A`) and Faculty dropdown (all `44` teachers including `AAK`) rendered cleanly across switches.
- In `Rule Verification` diagnostics (`46` flagged items), clicking `S2 | V/C | Teacher AM (AM) | Friday & Saturday P2 & P4 | P.E` switched back to `Schedule Matrix` on `V/C` and highlighted **only** `Friday Period 2` and `Saturday Period 4` (`is-highlighted`), with no full-row highlighting.

---

## 4. Logs & Artifacts Captured

- **Live Backend Daemon Log:** `C:\Users\souri\.gemini\antigravity\brain\a897bcc8-3575-4f27-a37b-0bd934e44089\.system_generated\tasks\task-417.log` (shows startup on `127.0.0.1:8080`, 26-class CP-SAT Phase 1 solve `5.133s`, concurrent solve start/cancel, and clean `POST /api/admin/shutdown` termination).
- **Frontend Vite Preview Log:** `C:\Users\souri\.gemini\antigravity\brain\a897bcc8-3575-4f27-a37b-0bd934e44089\.system_generated\tasks\task-415.log`.
- **Tauri Rust Check Log:** `C:\Users\souri\.gemini\antigravity\brain\a897bcc8-3575-4f27-a37b-0bd934e44089\.system_generated\tasks\task-435.log`.
- **Browser Subagent Evidence:** Visited `http://127.0.0.1:5173` (`BROWSER_HOST_FACTS` reported `latest_screenshot` path `C:/Users/souri/.gemini/antigravity/brain/a897bcc8-3575-4f27-a37b-0bd934e44089/browser_evidence/27b787e7-e621-4f27-a37b-0bd934e44089/final_step_63.png`; the transient file could not be read back from disk after subagent exit).

---

## 5. Remaining Defects Observed

1. **Stubbed `S3`/`S5`/`S6` Advisory Text & Missing Breakdown UI:**
   - While `ScheduleEditorService.buildPreview` sets `evaluated: false` and `penaltyDelta: 0` for `S3`, `S5`, and `S6`, `ScheduleValidator` still labels them `status: "OPTIMIZED"` and `details: "Advisory soft preference (weight: ...)."` (shown in Rule Verification and copied into `softObjectiveImpacts[*].note`), rather than explicitly stating they are unscored stubs. Furthermore, the Preview card in `TimetableStudioView.tsx` does not display the per-objective `S1`–`S6` breakdown list.
2. **Pre-Existing School-Wide Soft Warnings Counted in `VALID_WITH_WARNING` and Preview Warnings Box:**
   - In `ScheduleEditorService.evaluateDestinations`, swaps with `newWarnings.isEmpty()` still classify as `VALID_WITH_WARNING` whenever `!warnings.isEmpty()` (pre-existing S2/S4 soft warnings elsewhere in the 26-class schedule). Similarly, `TimetableStudioView.tsx` falls back to `editValidation.warnings` (`46` school-wide warnings) in the amber warnings box even when `preview.newWarnings.length === 0`.
3. **Inconsistent Success Banner After `Confirm & Apply Edit`:**
   - During browser verification, `Redo` left a visible green confirmation banner (`✓ Redo applied...`), whereas clicking `Confirm & Apply Edit` updated the grid and revision without leaving an observable green banner in the DOM snapshot after the post-apply fetch cycle.
4. **Preset Period vs. Recess Header Timing Discrepancy (`config/school-config.yaml`):**
   - Rendered grid headers display `Period 4 (09:00 - 09:30)`, `RECESS (09:55 - 10:15)`, `Period 5 (09:50 - 10:25)`, differing from the `07:30` start schedule timings configured under Timetable Rules (`Period 5: 10:15 - 10:50`).
5. **Unrounded Double `qualityDelta` in Raw API JSON:**
   - Preview/Suggestion/Destination JSON responses emit raw floating-point subtraction differences such as `0.3199999999999932` (formatted cleanly to `1` decimal place in the React UI).

---

## 6. Limitations Preventing Full Verification

1. **Java 21 JDK Unavailable on Host:**
   - `pom.xml` compiles Java 21 target bytecode (`<maven.compiler.release>21</maven.compiler.release>`), but this machine only has Java `25.0.1 LTS` (plus JRE `1.8`). Runtime verification ran under Java `25.0.1` rather than an actual JDK 21 runtime.
2. **Native Tauri Desktop Window & Installer Execution Unavailable:**
   - `cargo check --manifest-path src-tauri\Cargo.toml` failed at `tauri_build::build()` (`glob pattern resources/**/* path not found or didn't match any files`) because desktop resources/private JRE staging (`scripts/prepare_resources.py` / `scripts/build_desktop.ps1`) had not been run, and native Win32/WebView2 GUI interaction cannot be driven by CLI/browser tooling. Desktop IPC commands (`get_backend_url` etc.) were approximated by launching the exact Java JAR command used by `src-tauri/src/lib.rs` paired with the production Vite preview of `frontend/dist`.
3. **Default Config Uses Saturday Recess (`8` Periods):**
   - Because `config/school-config.yaml` enables Saturday Recess (`8` periods) in the default workspace preset, the `NO BREAK` / `---` non-recess day path was verified via unit/integration tests (`ScheduleEditorServiceTest` and `studioUtils.test.mjs`) rather than interactively triggered in the live workspace preset UI without altering workspace config.
