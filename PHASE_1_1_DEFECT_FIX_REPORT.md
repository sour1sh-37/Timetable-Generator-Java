# Phase 1.1 Defect Fix Report

This report documents the corrective fixes addressing the defects identified in `PHASE_1_RUNTIME_VERIFICATION.md`. No new Phase 2 features or unrelated refactoring were introduced, and existing CP-SAT solver logic and scoring formulas remain unchanged.

---

## 1. Root Causes & Fixes Implemented

### Defect 1: Unevaluated Soft Objectives (`S3`, `S5`, `S6`) Labeled `OPTIMIZED` & Omitted Breakdown UI
- **Root Cause:**
  1. `ScheduleValidator.validate` emitted `status = "OPTIMIZED"` and `details = "Advisory soft preference (weight: ...)."` for enabled `S3`, `S5`, and `S6` checks even though no penalty/violation scoring exists for those three objectives in `ScheduleValidator`.
  2. `ScheduleEditorService.buildPreview` copied `a.details()` verbatim into `softObjectiveImpacts[*].note`.
  3. `TimetableStudioView.tsx` mapped any check status other than `'PASS'` or `'DISABLED'` to `'crimson'` in the Rule Verification table, and did not display the `S1`–`S6` breakdown inside the Preview card.
- **Fixes Implemented:**
  - `src/main/java/com/sies/timetable/validator/ScheduleValidator.java`: Changed enabled `S3`, `S5`, and `S6` checks to `status = "NOT_EVALUATED"` with details `"Advisory preference only — not scored by validator (weight: ...)."`. Preserved `S1`, `S2`, and `S4` scoring completely.
  - `src/main/java/com/sies/timetable/service/ScheduleEditorService.java`: Explicitly treats `"NOT_EVALUATED"` checks as `evaluated = false`, forces zero `penaltyBefore`/`penaltyAfter`/`penaltyDelta`, and sets `note` to `"Not scored by validator or preview (advisory preference only; excluded from calculated penalty and quality deltas)."`.
  - `frontend/src/api/types.ts`, `frontend/src/views/TimetableStudioView.tsx`, `frontend/src/views/studio.css`: Updated `ConstraintCheckItem.status` typing, styled `NOT_EVALUATED` with a neutral badge in Rule Verification (`OPTIMIZED` uses `jade`/`gold`), and rendered a dedicated **Soft Objectives Breakdown (S1–S6)** section inside `.swap-preview-card` distinguishing `Improved`, `Penalty`, `Evaluated (0 Δ)`, and `Not Evaluated (Stub)`.

### Defect 2: Soft Warning Attribution & False `VALID_WITH_WARNING` Classification
- **Root Cause:**
  1. `ScheduleEditorService.evaluateDestinations` classified any valid destination with `!warnings.isEmpty()` as `VALID_WITH_WARNING` and set `hasWarnings = !warnings.isEmpty()`, causing pre-existing school-wide soft warnings (`S2`/`S4` in other classes) to turn clean swaps in unaffected classes amber.
  2. `ScheduleEditorService.toValidationOutcome` returned all `candVal.getSoftViolations()` (46 school-wide warnings in the 26-class preset) in `EditValidationOutcome.warnings`.
  3. `TimetableStudioView.tsx` fell back to `editValidation.warnings` when `newWarnings` was empty, presenting unrelated pre-existing warnings under a warning banner on the proposed edit.
- **Fixes Implemented:**
  - `src/main/java/com/sies/timetable/service/ScheduleEditorService.java`:
    - Added `isWarningRelevantToEdit(...)` to separate warnings touching the edited class or touched teachers from unrelated school-wide warnings.
    - Added `relevantExistingWarnings` and `otherExistingWarningsCount` to `EditPreview`, and rounded `qualityScore`, `qualityBefore`, `qualityAfter`, and `qualityDelta` to 2 decimals (`round2`).
    - Updated `evaluateDestinations` so `classification = "VALID_WITH_WARNING"` and `hasWarnings = true` trigger **only** when `!newWarnings.isEmpty()`.
    - Updated `toValidationOutcome` so `warnings` returns `preview.newWarnings()` exclusively.
  - `frontend/src/views/TimetableStudioView.tsx`, `frontend/src/views/studio.css`: Display **New Edit Warnings** only when `newWarnings.length > 0`; display resolved count in `.swap-resolved-warnings`; and render pre-existing warnings separately inside a collapsible informational disclosure (`Pre-Existing Warnings (Not Introduced by This Edit)`).

### Defect 3: Authoritative Timetable Timing Configuration & Recess Indexing
- **Root Cause:**
  1. `SchoolConfig.createDefault()` populated a hardcoded `07:10–09:30 / 09:50–12:10` `periodTimingsMap` and cached `periods`, and `ManualTimetableModel.buildSchoolConfig()` modified `schoolStartTime` (`07:30`), `saturdayStartTime` (`08:00`), `recessDuration`, etc. without rebuilding `periodTimingsMap` or `periods`. Meanwhile `TimetableService.getClassGrid` / `getTeacherGrid` read Period labels from `config.getPeriods()` while reading Recess timing dynamically from `config.getRecessTiming(Day.MONDAY)`, producing misaligned headers (`Period 4: 09:00-09:30`, `RECESS: 09:55-10:15`, `Period 5: 09:50-10:25`).
  2. `TimetableService` unconditionally queried `Day.MONDAY` for `getRecessAfterPeriod(Day.MONDAY)` (breaking if Monday disabled recess) and fell back to a hardcoded `"09:30 - 09:50"` recess string.
  3. `TimetableRulesView.tsx` hardcoded its preview strip to Monday only and used simplified frontend duration math instead of sharing the full bell timing calculation used in `SchoolSetupView.tsx` and `SchoolConfig.java`.
- **Fixes Implemented:**
  - `src/main/java/com/sies/timetable/config/SchoolConfig.java`: Added `recomputePeriodsFromConfig()`, removed hardcoded timing strings from `createDefault()`, prioritized `timing_config` recomputation in `SchoolConfig.load`, and hooked timing/recess setters to `recomputePeriodsFromConfig()`.
  - `src/main/java/com/sies/timetable/model/ManualTimetableModel.java`: Added `cfg.recomputePeriodsFromConfig()` in `buildSchoolConfig()`.
  - `src/main/java/com/sies/timetable/service/TimetableService.java`: Updated `getClassGrid` and `getTeacherGrid` to compute headers from `config.computePeriodTimings(Day.MONDAY)`, resolve `resolveGridRecessReferenceDay(config)` cleanly across enabled recess days (omitting break column when all days disable recess, rendering `NO BREAK` on non-recess days otherwise), and eliminate hardcoded `"09:30 - 09:50"`.
  - `src/main/java/com/sies/timetable/server/TimetableHttpServer.java`: Added `dayPeriodTimings` and `dayRecessTimings` to `/api/schedule/summary`.
  - `frontend/src/utils/studioUtils.ts`, `frontend/src/views/TimetableRulesView.tsx`, `frontend/src/views/SchoolSetupView.tsx`: Consolidated frontend bell timeline calculation into `computeDayBellTimeline(bell, day)` (eliminating duplicate timing logic and the pre-existing `exhaustive-deps` lint warning), and added a Weekday (`Mon–Fri`) / `Saturday` toggle to the Timeline Preview in `TimetableRulesView.tsx`.

### Defect 4: Edit Confirmation Banner Consistency (`Confirm & Apply Edit` vs `Redo`)
- **Root Cause:** Unmanaged `setTimeout(..., ...)` calls across apply/undo/redo/sync actions allowed earlier timers to clear subsequent notices prematurely, and `handleApplySwap` triggered the banner before awaiting post-apply `fetchGrid`/`fetchSummary`/`fetchValidation` state transitions.
- **Fix Implemented:** Added a ref-tracked `showEditSuccessNotice(message, durationMs)` helper in `TimetableStudioView.tsx` (cancelling pending timers before scheduling new ones), invoked it consistently after async post-edit fetches settle in `handleApplySwap`, `handleUndo`, `handleRedo`, and `handleSyncExports`, and added `data-testid="edit-success-notice"` with a manual dismiss button.

---

## 2. Files Modified

- `src/main/java/com/sies/timetable/validator/ScheduleValidator.java`
- `src/main/java/com/sies/timetable/service/ScheduleEditorService.java`
- `src/main/java/com/sies/timetable/config/SchoolConfig.java`
- `src/main/java/com/sies/timetable/model/ManualTimetableModel.java`
- `src/main/java/com/sies/timetable/service/TimetableService.java`
- `src/main/java/com/sies/timetable/server/TimetableHttpServer.java`
- `src/test/java/com/sies/timetable/ScheduleEditorServiceTest.java`
- `frontend/src/api/types.ts`
- `frontend/src/utils/studioUtils.ts`
- `frontend/src/views/TimetableStudioView.tsx`
- `frontend/src/views/TimetableRulesView.tsx`
- `frontend/src/views/SchoolSetupView.tsx`
- `frontend/src/views/studio.css`
- `frontend/tests/studioUtils.test.mjs`
- `PHASE_1_1_DEFECT_FIX_REPORT.md`

---

## 3. Verification Results (Post-Final-Edit)

### Automated Suites
- **Maven Full Test Suite (`mvn test` on JDK `25.0.1 LTS`, Java 21 release target):**
  - **79 tests run, 0 failures, 0 errors, 0 skipped — BUILD SUCCESS** (`03:54 min`).
  - Newly added regression tests in `ScheduleEditorServiceTest` (7/7 total in class):
    - `testUnevaluatedSoftObjectivesAndUnrelatedWarningAttribution`: confirms `S3`/`S5`/`S6` return `status="NOT_EVALUATED"` in `ScheduleValidator`, `evaluated=false` and `0` delta in preview, Class B's pre-existing `S2` warning does not mark clean Class A swaps as `VALID_WITH_WARNING`, and `warnings` remains empty on Class A's clean swap while `otherExistingWarningsCount >= 1`.
    - `testAuthoritativeTimingConsistencyAndNonRecessSaturdayGrid`: confirms `SchoolConfig.getPeriods()` matches `computePeriodTimings(Day.MONDAY)` (`07:30 - 08:10`, `09:20 - 09:55`, recess `09:55 - 10:15`, `10:15 - 10:50`), Saturday without recess starts at `08:00` (`Period 4: 09:50 - 10:25`, `Period 5: 10:25 - 11:00`), and grid headers + `NO BREAK` cells match cleanly.
- **Maven Package (`mvn package -DskipTests`):** `BUILD SUCCESS` (`4.824 s`), built `target/timetable-generator-1.0.0.jar`.
- **Frontend Lint (`npm run lint` / `oxlint`):** Exit code `0` — `0 errors`, `5 pre-existing warnings` (reduced from 6; none in Phase 1 / Phase 1.1 modified code).
- **Frontend Production Build (`npm run build` / `tsc -b && vite build`):** Exit code `0` — built cleanly in `614 ms`.
- **Frontend Utility Tests (`node --test frontend/tests/studioUtils.test.mjs`):** `5 tests run, 5 passed, 0 failed` (including `computeDayBellTimeline` regression covering Weekday recess + Saturday `08:00` non-recess schedule).

### Live Runtime & Browser UI Checks (`http://127.0.0.1:8080` + `http://127.0.0.1:5173/`)
- **Browser UI Verification (`BROWSER_HOST_FACTS`: `http://127.0.0.1:5173`, `0` blocked origins, `0` console errors, `0` failed requests across `50` requests):**
  - **Timetable Rules -> Bell Schedule:** Confirmed Weekday (`Period 1: 07:30 – 08:10`, `Period 4: 09:20 – 09:55`, `Recess: 09:55 – 10:15`, `Period 5: 10:15 – 10:50`) and Saturday toggle (`Period 1: 08:00 – 08:40`, `Period 4: 09:50 – 10:25`, `Recess: 10:25 – 10:45`, `Period 5: 10:45 – 11:20`).
  - **Timetable Studio Headers:** Matched Timetable Rules Weekday (`09:20 - 09:55` | `RECESS 09:55 - 10:15` | `10:15 - 10:50`).
  - **Rule Verification Table:** `S3`, `S5`, and `S6` rendered **`NOT EVALUATED`** badges with `0` penalty; `S1`, `S2`, and `S4` rendered `OPTIMIZED`.
  - **Destination Highlighting & Preview (`VC` Mon P3 ↔ Wed P5):** Destinations classified cleanly (`INVALID=41, SOURCE=1, VALID=3, VALID_WITH_PENALTY=3`, green `Valid (+0.3)` pills on Wed P5 / Fri P2 / Tue P7); Preview showed `Quality: 82.8 → 83.1 (+0.3)`, `Soft Penalty Δ: -160`, **`S3`/`S5`/`S6` as `Not Evaluated (Stub)`**, absent `New Edit Warnings`, and `Pre-Existing Warnings (Not Introduced by This Edit): 4 involving V/C/touched teachers • 40 unrelated across other classes` in a separate collapsed disclosure.
  - **Edit Notices:** `Confirm & Apply Edit`, `Undo`, and `Redo` all rendered `[data-testid="edit-success-notice"]` banners consistently.
- **Direct API & Export Sync Verification:**
  - `POST /api/schedule/edit/validate` returned `qualityScore=82.76, qualityDelta=-0.32, warningsCount=0, relExisting=4, otherExisting=40`, with `S3`/`S5`/`S6` `evaluated=False, delta=0`.
  - `POST /api/export/sync` confirmed `exportsSynced=True, currentRevision=4, exportedRevision=4`, and `output/student_timetable.csv` exported matching headers `Period 4 (09:20-09:55),RECESS,Period 5 (10:15-10:50)`.

---

## 4. Remaining Limitations

1. **Host Java Version:** Verification compiled targeting Java 21 bytecode (`maven.compiler.release=21`) and executed under JDK `25.0.1 LTS`, as no JDK 21 installation is present on this host.
2. **Native Tauri Window Execution:** Runtime checks executed against the live packaged JAR backend (`--enable-native-access=ALL-UNNAMED -Djava.awt.headless=true -jar target/timetable-generator-1.0.0.jar --server 8080`) and `vite preview` bundle rather than inside an automated native Win32/WebView2 desktop window.
3. **S3, S5, and S6 Objectives Remain Unimplemented in Solver Validator:** As intended for Phase 1.1, scoring algorithms for `S3`, `S5`, and `S6` were not invented or added; they remain clearly labeled as `NOT_EVALUATED` / stubs excluded from delta calculations.
