# Phase 4 Soft-Constraint Pipeline Audit (S1–S6)

**Project:** SIES Timetable Generator (`v1.3.0`)  
**Branch:** `adaptive_scheduling_conflict_repair`  
**Audit Scope:** End-to-end audit across `Frontend Configuration → API Payload → Java Config Model → CP-SAT Objective Construction → Solver Execution → Post-Solve Validation → Quality Score → UI Reporting`

---

## 1. S1–S6 Objective Audit Matrix

| ID | Canonical Spec (`docs/CONSTRAINTS.md` & `sample-constraints.csv`) | Legacy UI / DTO Title (`TimetableHttpServer`, `constraintDefaults.ts`) | Implemented in CP-SAT? | Included in `ScheduleValidator`? | Current Status & Audit Verdict |
|---|---|---|---|---|---|
| **S1** | Evenly spaced weekly lectures (`<=1/day` if `K<=days`, `<=2/day` if `K>days`; linear excess penalty `sum max(0, dayLoad - targetMax) * wS1`; default `100`) | Even Weekly Subject Distribution | **Yes** (`SoftConstraintBuilder:57-84`, `AdaptiveRepairSolver:1491-1518`) | **Yes** (`ScheduleValidator:582-623`) | **Verified & Preserved** (`ACTIVE` when `enabled && weight > 0`, else `INACTIVE`) |
| **S2** | Non-consecutive days for `K=2` weekly subjects (`sum adj[d] * wS2` with bi-directional `hasDay[d]` coupling; default `80`) | Non-Consecutive Days for 2-Period Subjects | **Yes** (`SoftConstraintBuilder:89-123`, `AdaptiveRepairSolver:1520-1548`) | **Yes** (`ScheduleValidator:625-672`) | **Verified & Preserved** (`ACTIVE` when `enabled && weight > 0`, else `INACTIVE`) |
| **S3** | *Spacing / Gap Between Repeated Subject Lectures* (weight `50`, no formal inequality spec beyond spacing repeated lectures) | *Core Subjects Morning Placement* (prefer pre-recess morning slots for Core subjects) | **No** (never implemented in any commit since `c35e91a`) | **No** (`NOT_EVALUATED`, penalty `0`, excluded) | **Keep `NOT_EVALUATED`** — direct definition conflict between `docs/CONSTRAINTS.md` and UI DTOs; cannot invent formula reliably |
| **S4** | Teacher Daily Workload Balance around rounded mean (`round(weeklyLoad / numDays)`, L1 linear deviation `sum |dLoad - avgDaily| * wS4`; default `40`, minor `+/-1` + major `>=2` both attributed) | Teacher Daily Workload Balance | **Yes** (`SoftConstraintBuilder:128-158`, `AdaptiveRepairSolver:1550-1575`) | **Yes** (`ScheduleValidator:687-733`) | **Verified & Preserved** (`ACTIVE` when `enabled && weight > 0`, else `INACTIVE`; minor note: `docs/CONSTRAINTS.md` displays squared prose formula while codebase intentionally established L1 in Phase 2.2 `a66dc13` / `e170b40`) |
| **S5** | *Teacher Idle Gap Minimization* (compact schedule, minimize gaps between first and last class of day; weight `30`) | *Preferred Teacher Time Window* (preferred teacher slots / compact windows) | **No** (never implemented in any commit since `c35e91a`) | **No** (`NOT_EVALUATED`, penalty `0`, excluded) | **Keep `NOT_EVALUATED`** — conflicting definitions between `docs/CONSTRAINTS.md` and legacy DTO/UI (`Preferred Teacher Time Window`) |
| **S6** | *Class Academic Variety & Sequencing* (avoid `>3` consecutive rigorous academic periods; weight `20`) | *Activity Subject Afternoon Placement* (prefer afternoons for Co-Curricular activities) | **No** (never implemented in any commit since `c35e91a`) | **No** (`NOT_EVALUATED`, penalty `0`, excluded) | **Keep `NOT_EVALUATED`** — opposite domain intent between `docs/CONSTRAINTS.md` and legacy UI (`Activity Subject Afternoon Placement`) |

**Reconciliation Note on S3, S5, S6:** Git history verification (`git log -p SoftConstraintBuilder.java`) confirms that `S3`, `S5`, and `S6` were **never implemented in any commit** from the initial commit `c35e91a` onward, while two mutually incompatible rule names/definitions existed simultaneously in the repo (`docs/CONSTRAINTS.md` / `sample-constraints.csv` vs `TimetableHttpServer.java` / `SchoolSetupView` legacy DTOs). Per Phase 4 requirements (`Keep them explicitly marked NOT EVALUATED`, `Ensure they are excluded from optimization`, `Do not invent mathematical definitions`), `S3`, `S5`, and `S6` remain explicitly **`NOT_EVALUATED`** with zero CP-SAT influence and zero penalty contribution.

---

## 2. Specific Pipeline Defects Found in Audit

### Defect 1 — Frontend Weight=0 Lockout Trap (`TimetableRulesView.tsx:249-251`, `SchoolSetupView.tsx:463-465`)
In both `TimetableRulesView.handleSoftWeightChange` and `SchoolSetupView.handleSoftWeightChange`:
```ts
weight: clampedWeight,
enabled: clampedWeight > 0 ? target.enabled : false,
```
When an administrator moves a soft objective's slider/input down to `0`, `enabled` is set to `false`. When the administrator subsequently raises the weight back to `100`, `target.enabled` remains `false`, silently leaving the objective **disabled in CP-SAT** (`!config.isSoftConstraintEnabled(id)`) even though the input/slider displays `weight: 100` (`High`).
- **Fix:** When the user sets `clampedWeight > 0` on a supported objective (and previously `target.weight === 0` or `!target.enabled` because of a zero-weight slide), auto-restore `enabled: true` cleanly (or set `enabled: clampedWeight > 0` on direct weight adjustment so explicit toggle and positive weight always agree!), while toggling `Off` preserves the configured positive weight (or displays clearly that weight is paused).

### Defect 2 — Frontend Reset Fails to Sync Backend (`TimetableRulesView.tsx:263-277`, `SchoolSetupView.tsx:476-490`) & Handler Guard Missing
Clicking **Reset Defaults** replaces React state with `DEFAULT_CONSTRAINTS` (`setModel(...)`, `setIsDirty(true)`), **but unlike `handleToggleSoftConstraint` and `handleSoftWeightChange`, it does NOT call `queueConstraintSync(...)`**. If the administrator clicks **Reset Defaults** and then goes straight to **Generate Timetable** (without noticing they also need **Save**), `/api/constraints` on the backend still holds the old custom weights!
Additionally:
- `SchoolSetupView.tsx` (`handleToggleSoftConstraint`, `handleSoftWeightChange`) did not check `isImplementedSoft(target)` inside the handler (only in JSX).
- `DEFAULT_CONSTRAINTS` in `frontend/src/utils/constraintDefaults.ts` marks `S3, S5, S6` as `enabled: true` (`weight: 50, 30, 20`) instead of `enabled: false, weight: 0` (or clearly non-active), and `TimetableRulesView` uses hardcoded `S1=100, S2=80, S4=40` whereas `config/school-config.yaml` currently has `S1=120, S2=90, S4=40`! Let's check & align default expectations transparently: `docs/CONSTRAINTS.md`, `sample-constraints.csv`, `SchoolConfig`, `ManualTimetableModel` constructor, and `DEFAULT_CONSTRAINTS` all specify `S1=100, S2=80, S4=40`, whereas `config/school-config.yaml` stores an institution-tuned preset (`120, 90, 40`). Wait — if Reset resets constraints to SIES defaults (`100, 80, 40`), syncing immediately via `queueConstraintSync` ensures backend YAML and UI match 100%, and `POST /api/constraints` should refuse enabling or activating unevaluated `S3, S5, S6` (or keep their `activeInSolver = false`, `implementationStatus = "NOT_IMPLEMENTED"` invariant intact!).

### Defect 3 — Unevaluated (`NOT_EVALUATED`) vs Supported-Off (`DISABLED` / `INACTIVE`) Confusion in Backend & UI
- In `ScheduleValidator.java` lines `676-685`, `737-746`, `750-759`:
  If `S3`, `S5`, or `S6` has `enabled=false` or `weight=0`, `ScheduleValidator` sets `status = "DISABLED"` even though `implementationStatus = "NOT_IMPLEMENTED"`. Then `TimetableHttpServer` (`S3/S5/S6` defaults `enabled=true`), `ScheduleValidator`, `ScheduleAnalyticsService`, `TimetableRulesView`, and `SchedulingInsightsPanel` inconsistently mix `"DISABLED"`, `"NOT_EVALUATED"`, and `"Inactive"`.
- In `TimetableHttpServer.java:1804-1814` (`applyConstraintsMap` on `POST /api/constraints`):
  A client can POST `{ softConstraints: { S3: { enabled: true, weight: 200 } } }` and `/api/constraints` persists `S3.weight = 200, S3.enabled = true` to `school-config.yaml` without warning or normalization! While CP-SAT ignores `S3`, storing/accepting `enabled: true` for an unimplemented objective is misleading (`enabled` should never make an unevaluated objective appear `Active`; better to keep `S3/S5/S6` `NOT_IMPLEMENTED` / `activeInSolver: false`, return `status: "NOT_EVALUATED"` in `ScheduleValidator` consistently regardless of stored dummy flags, and clearly expose `state` = `ACTIVE` | `INACTIVE` | `NOT_EVALUATED`).
- In `ScheduleEditorService.java:1222-1234` (`buildPreview` `softObjectiveImpacts`):
  Check whether `evaluated` handles `S1/S2/S4` when disabled cleanly (`status: "DISABLED"`, `note: "Disabled (Inactive)..."`) vs `S3/S5/S6` (`status: "NOT_EVALUATED"`, `note: "Not evaluated in solver or scoring..."`). Right now line 1222 checks `("S1".equals(id) || "S2".equals(id) || "S4".equals(id)) && ...`, which relies on `a.status()`, meaning if `S3` had `status = "DISABLED"`, line 1230 labeled `S3` as `"Disabled by administrator configuration"` instead of `"Not evaluated"`!

### Defect 4 — Workspace-Mode Solve Path Bypasses Unpersisted In-Memory Constraints (`TimetableHttpServer.java:548-565`)
In `SolveStartHandler`, `mode="workspace"` calls `TimetableService.generate(detection, listener)` which loads `SchoolConfig.load("config/school-config.yaml")` directly rather than passing `activeModel`'s configured constraints (`buildSchoolConfig()`), creating a divergence if `activeConfigFile` is custom/null or edited via `ManualTimetableModel` directly. While the UI calls `startSolve('preset')`, unifying workspace solves to apply `activeModel`'s current constraint weights/flags guarantees zero split-brain behavior across both solve entry points.

### Defect 5 — Weight-to-Objective Scaling Audit (`SoftConstraintBuilder`, `CpSatTimetableSolver`, `AdaptiveRepairSolver`, `ScheduleValidator`)
- **Priority-to-Weight Translation (`wS1`, `wS2`, `wS4`):**
  - `SoftConstraintBuilder`: Uses exact unscaled integer weights `wS1` (default 100), `wS2` (default 80), `wS4` (default 40), disabled cleanly when `!config.isSoftConstraintEnabled(id) || weight == 0`.
  - `ScheduleValidator`: Uses the **exact same weights** (`wS1`, `wS2`, `wS4`) and **exact same disable condition** (`!config.isSoftConstraintEnabled(id) || weight == 0`). Zero double counting; zero rounding error.
  - `AdaptiveRepairSolver.java:1320-1328` & `1491-1575`: Uses documented lexical dominance hierarchy:
    - Hard constraints (`H1–H10`, `HARD_LOCK`) strict
    - `W_MOVE_PROTECTED = 2_500_000` (`50x` flexible)
    - `W_MOVE_FLEXIBLE = 50_000`
    - `W_TEACHER_DISRUPTED = 15_000`
    - `W_CLASS_DISRUPTED = 10_000`
    - Active soft objectives `S1` (`wS1 <= 500`), `S2` (`wS2 <= 500`), `S4` (`wS4 <= 500`) + tiny placement tie-breakers (`W_PLACEMENT_DAY_SHIFT = 3`, `W_PLACEMENT_PERIOD_SHIFT = 1` < `wS1/wS2/wS4`). Note: Verify adaptive repair `documentHierarchy` & check when `wS4` is small (say `weight = 1` vs `dayShift = 3`): setting placement tie-breakers `W_PLACEMENT_DAY_SHIFT = 2`, `W_PLACEMENT_PERIOD_SHIFT = 1` or scaling only tie-breaks below min active soft weight `>= 1` ensures soft objectives always outrank sub-unit tie-breaks or clearly stay bounded! Wait — actually check what happens if `wS1 = 5` vs `wS4 = 5` vs `W_PLACEMENT_DAY_SHIFT = 3`: shifting 1 slot adds `3` to day shift + `1` to period shift = `4`, compared to `wS4 = 5` (so default `>= 40` safely outranks tie-breakers, and even `step=5` outranks `4`, though if user sets custom weight `1..4`, tie-breaker could outweigh a weight `<= 4`! Scaling or gating tie-breakers cleanly guarantees strict soft dominance!).
- **Baseline Regression Caught (`ScheduleAnalyticsServiceTest.java:378`):**
  - Baseline run `task-1051` failed `testProduction26ClassAnalyticsCompletesWithinBudgetAndHoldsInvariants:378` (`expected:<34030> but was:<37390>`), reproducing earlier `task-808` (`25630` vs `28870`), while `task-1105` saw `valTotal=31310` vs `obj=33950.0` (`diff=2640`).
  - Controlled isolated experiments (`task-1124`, `task-1173`, `task-1198`, `task-1207`, `task-1218`) proved mathematically that:
    1. When `S1`, `S2`, and `S4` run individually (`task-1124`) or finish within timeout cleanly (`task-1198: 35370`, `task-1207: 22330 & 41070`, `task-1218: 8300`), CP-SAT objective and `ScheduleValidator.totalSoftPenalty()` match **100% bit-for-bit (`0` difference)**.
    2. Even in `task-1173`, recomputing `fromX(x)` directly from OR-Tools' returned decision variables `x[c][d][p][aIdx]` yielded `S1=28560, S2=2160, S4=9200` (`sum=39920`) matching `ScheduleValidator` (`39920`) 100%, yet OR-Tools `CpSolver.objectiveValue()` scalar returned `40040.0` (`+120`) on 8-worker wall-clock timeout interruption (`FEASIBLE`).
  - **Root Fix (`CpSatTimetableSolver.java`):** Evaluate the exact built CP-SAT objective `LinearExpr` / proto objective over the extracted variable solution (`activeSolver`) AND preserve raw solver metadata if ever different, ensuring `SolverResult.objectiveValue()` / `SolverTelemetry.objectiveValue` accurately reflects the actual extracted solution's CP-SAT objective value on multi-worker `FEASIBLE` timeouts without ever disguising validator checks! Let's also verify `evalProtoObj` vs `fromX` so both match `valTotal` 100% deterministically.

- **Quality Index Floor (`ScheduleValidator.java:761`):**
  - Formula: `double qualityIndex = (totalHardViolations == 0) ? Math.max(50.0, 100.0 - (totalSoftPenalty / 500.0)) : 0.0;`
  - Audit note: On the 26-class preset with `totalSoftPenalty = 31310` (high `S1=120, S2=90`), `100 - 31310/500 = 37.38`, which clamps at `50.0`. Notice that when hard violations = 0, small single-slot swaps on a 26-class preset starting above `25,000` soft penalty clamp `qualityBefore = 50.0` and `qualityAfter = 50.0` (`qualityDelta = 0.0`) unless penalty drops below `25,000`! That's preserved existing behavior (Phase 2), so we MUST continue displaying actual `totalSoftPenalty` / direction clearly (`S1/S2/S4` penalty deltas) without altering existing `qualityIndex` math unless documented, OR verify how UI displays quality vs soft penalty improvement (`softPenaltyDelta < 0` even when `qualityIndex` is clamped at 50.0!). Checking `TimetableStudioView.tsx:1671` & `ConflictRepairPanel.tsx` & `ScheduleEditorService.java`: notice when `softPenaltyDelta != 0`, `ConflictRepairPanel` previously looked ONLY at `qualityDelta` (`> 0.05` vs `< -0.05`), which misses improvements when `qualityIndex` is clamped at `50.0`! Fixing `qualityEffectText` to report both balance/score AND actual evaluated preference change fixes misleading `"stayed the same"` claims!

---

## 3. Summary of Required Corrections

1. **Frontend Sync & State (`TimetableRulesView.tsx`, `SchoolSetupView.tsx`, `constraintDefaults.ts`):**
   - Fix `handleSoftWeightChange` so raising weight above `0` from `0` enables the supported objective cleanly (`enabled: clampedWeight > 0` when weight slider changes, plus separate pause toggle).
   - Sync `handleResetConstraints` immediately with `/api/constraints` via `queueConstraintSync`.
   - Enforce unimplemented-objective locks directly inside handlers (not just in JSX) and derive `implemented` cleanly from `implementationStatus !== 'NOT_IMPLEMENTED'` with `S3/S5/S6` fallback.
   - Distinguish **Active** (`IMPLEMENTED_AND_EVALUATED`), **Inactive** (`DISABLED` — supported, paused by user), and **Not Evaluated** (`NOT_IMPLEMENTED` — unimplemented/unscored) unambiguously across Rules, Setup, Studio Validation, Insights, and Repair Preview.
2. **Backend Accuracy & Tests (`TimetableHttpServer.java`, `ScheduleValidator.java`, `ScheduleEditorService.java`, `CpSatTimetableSolver.java`, `AdaptiveRepairSolver.java`):**
   - In `POST /api/constraints`, do not allow `S3/S5/S6` to be falsely marked `activeInSolver: true`; normalize or preserve their `NOT_IMPLEMENTED` contract cleanly.
   - In `ScheduleValidator.java`, emit uniform `"NOT_EVALUATED"` status with `implementationStatus = "NOT_IMPLEMENTED"`, `activeInSolver = false`, `penaltyScore = 0` for `S3/S5/S6`, and consistent `"DISABLED"` metadata for disabled `S1/S2/S4`.
   - In `ScheduleEditorService.java`, distinguish `DISABLED` (inactive supported preference) vs `NOT_EVALUATED` (`S3/S5/S6`) in `softObjectiveImpacts`.
   - In `TimetableHttpServer.java` workspace solve mode, overlay active constraint configuration from `activeModel` onto loaded workspace `SchoolConfig` so API/UI constraint edits are never bypassed.
   - In `CpSatTimetableSolver.java`, extract exact CP-SAT objective from `optModel` evaluated on the returned `activeSolver` solution when multi-worker timeout produces a stale protobuf scalar `objectiveValue()`, while keeping `SoftConstraintBuilder` equations untouched.
   - Add a comprehensive JUnit test suite (`SoftConstraintSystemTest.java`) covering all 12 mandatory soft-constraint test criteria.
