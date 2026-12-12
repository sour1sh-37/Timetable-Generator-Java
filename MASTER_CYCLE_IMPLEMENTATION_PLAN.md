# SIES TIMETABLE GENERATOR — MASTER CYCLE IMPLEMENTATION PLAN

**Target Branch:** `adaptive_scheduling_conflict_repair`  
**Base Commit:** `fde91bd`  
**Target Release:** `v1.3.0` (synchronized across Maven, Vite/React, Cargo, Tauri; increment only if release delta warrants)

---

## Execution Roadmap Across Phases 1–8

### Phase 1 — S3, S5 & S6 Objective Recovery & Consistency Audit
- **Action 1.1:** Document full historical provenance for `S3`, `S5`, and `S6` from `c35e91a` → `228cefc` → `fde91bd` across `docs/CONSTRAINTS.md`, `sample-data/sample-constraints.csv`, `SoftConstraintBuilder.java`, `ScheduleValidator.java`, and `TimetableHttpServer.java`.
- **Action 1.2:** Lock `S3`, `S5`, `S6` as `NOT_EVALUATED` / `NOT_IMPLEMENTED` (due to irreconcilable contradictions across documentation and UI DTOs, plus missing per-teacher window data). Keep weights at `0` in solver optimization and keep UI controls disabled.
- **Action 1.3:** Re-verify `S1`, `S2`, and `S4` end-to-end across HTTP config, YAML persistence, CP-SAT objective, `ScheduleValidator`, `ScheduleAnalyticsService`, and `AdaptiveRepairSolver`.
- **Deliverable:** `MASTER_CYCLE_OBJECTIVE_RECOVERY_REPORT.md`.

### Phase 2 — Scheduling Intelligence & Adaptive Repair Improvements
- **Action 2.1 (`SoftConstraintBuilder.java` & `AdaptiveRepairSolver.java`):** Skip constructing provably zero `excess` variables in `S1` when `k <= targetMax` (`k <= 1`, since `targetMax >= 1`), trimming redundant CP-SAT variables/constraints while proving identical optimal objective values.
- **Action 2.2 (`AdaptiveRepairSolver.java`):** Fix objective weight hierarchy so:
  - `W_MOVE_PROTECTED > W_MOVE_FLEXIBLE > disruption terms > soft objective S1/S2/S4 deltas > tie-breakers`.
  - Active `S1/S2/S4` objective deltas are scaled consistently (e.g., scaling factor guaranteeing `wS * factor > max tie-breaker sum`) so even `weight = 1..19` outranks `W_PLACEMENT_DAY_SHIFT` + `W_PLACEMENT_PERIOD_SHIFT`, while never allowing max `w = 500` soft improvements to cause gratuitous extra slot moves (`W_MOVE_FLEXIBLE`) or protected slot moves (`W_MOVE_PROTECTED`).
  - Keep reported `S1/S2/S4` penalties unscaled (exact match with `ScheduleValidator`).
- **Action 2.3 (Tests & Benchmarks):** Add deterministic regression tests in `SoftConstraintSystemTest` (variable pruning parity & exact S1/S2/S4 equivalence) and `AdaptiveRepairSolverTest` (priority ordering under `wS1=500`, `wS4=5`, minimal-move dominance). Re-run `SolverPerformanceBenchmarkTest` and `AdaptiveRepairSolverTest` and compare against Phase 0 numbers.
- **Deliverable:** `MASTER_CYCLE_SCHEDULING_INTELLIGENCE_REPORT.md`.

### Phase 3 — Real Product Usability
- **Action 3.1:** Fix plain-language copy gap (`GenerateTimetableView.tsx` toast `"CP-SAT optimization solver launched..."` → `"Timetable generation started in background."`), add stale-schedule alert card to `GenerateTimetableView.tsx`, and surface non-blocking inline error banners in `TimetableStudioView.tsx` instead of jarring `window.alert` popups where practical.
- **Action 3.2:** Surface failed background constraint auto-sync clearly in `TimetableRulesView.tsx` and `SchoolSetupView.tsx` (`setFeedbackMsg` + retry clarity).
- **Action 3.3:** Execute live Playwright/browser walkthrough across 10 core admin tasks and responsive viewports `1366×800`, `1150×740`, and `1024×768`; capture real screenshots and write a structured external usability test script (marking human testing explicitly pending).
- **Deliverable:** `MASTER_CYCLE_USABILITY_REPORT.md`.

### Phase 4 — Full Application Reliability Audit & Fixes
- **Action 4.1 (`ManualTimetableModel.java`):** Synchronize `persistScheduleToConfigFile` and write UTF-8 atomically via sibling temporary file + `Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING)` with fallback.
- **Action 4.2 (`TimetableHttpServer.java`):** Add safe integer/number extraction helpers for `ConstraintsHandler` and config payload handlers so missing/non-numeric weights return HTTP `400 Bad Request` rather than `500 Internal Server Error`, and review synchronized guards on `activeModel` mutations.
- **Action 4.3 (`SchoolSetupView.tsx`, `GenerateTimetableView.tsx`, `SettingsModal.tsx`, `App.tsx`, `src-tauri/src/lib.rs`):**
  - Remove `allocClassFilter` from `loadSetupModel` dependencies so switching class filter in Allocations never reloads and wipes unsaved setup edits!
  - Fix redundant 7s post-completion diagnostic/summary re-polling loop in `GenerateTimetableView.tsx`.
  - Inject actual bound port `*app_state.bound_port.lock().unwrap()` in `src-tauri/src/lib.rs`, prioritize Tauri runtime endpoint cleanly in `App.tsx`, and reset `urlInput` in `SettingsModal.tsx` when `currentBaseUrl`/`isOpen` changes.
- **Action 4.4:** Add HTTP/unit reliability tests (`HttpServerIntegrationTest` / `SoftConstraintSystemTest`) for malformed JSON weights (`"abc"`, `null`), atomic config reload safety, and synchronized updates.
- **Deliverable:** `MASTER_CYCLE_RELIABILITY_REPORT.md`.

### Phase 5 — Architecture, Maintainability & Code Quality
- **Action 5.1:** Clean up the 4 `oxlint` `react(set-state-in-effect)` warnings cleanly where safe without altering semantics (zero lint warnings & errors goal).
- **Action 5.2:** Extract shared validation/parsing helper in `TimetableHttpServer` and ensure zero duplicated objective coefficient logic between `SoftConstraintBuilder` and `ScheduleValidator`.
- **Action 5.3:** Document package boundaries, test coverage, dependency hygiene, and complexity metrics.
- **Deliverable:** `MASTER_CYCLE_ARCHITECTURE_REPORT.md`.

### Phase 6 — Developer Handover & Documentation Suite
Produce 10 source-accurate documents rooted strictly in verified code and tests:
1. `DEVELOPER_HANDOVER.md`
2. `SYSTEM_ARCHITECTURE.md`
3. `SCHEDULING_ENGINE_EXPLAINED.md`
4. `CP_SAT_MODEL_EXPLAINED.md`
5. `HARD_AND_SOFT_CONSTRAINTS.md`
6. `ADAPTIVE_REPAIR_EXPLAINED.md`
7. `FRONTEND_BACKEND_DATA_FLOW.md`
8. `API_REFERENCE.md`
9. `TESTING_AND_BUILD_GUIDE.md`
10. `KNOWN_LIMITATIONS_AND_FUTURE_WORK.md`

### Phase 7 — Full Regression & Desktop Release Verification
- **Action 7.1:** Run full backend `.\mvnw.cmd clean package` + complete JUnit test suite, frontend `tsc -b`, `npm run lint`, `node --test`, `npm run build`.
- **Action 7.2:** Launch live backend + frontend server and run automated browser verification across all 10 admin scenarios, repair flow, exports, and viewports (`1366×800`, `1150×740`, `1024×768`).
- **Action 7.3:** Rebuild Windows NSIS installer via `scripts\build_desktop.ps1`, install outside source tree, launch, verify health/solver/repair/exports/offline operation/shutdown, and uninstall cleanly (disclosing JDK 25 runtime).

### Phase 8 — Final Engineering Reports & Git Completion
- Produce `MASTER_CYCLE_REGRESSION_REPORT.md` and `MASTER_CYCLE_FINAL_INTEGRATION_REPORT.md` with clear status classifications and restore any scratch state on `config/school-config.yaml` before committing.
