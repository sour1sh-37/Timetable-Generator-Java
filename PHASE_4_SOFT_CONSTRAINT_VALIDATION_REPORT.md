# Phase 4 Soft-Constraint Validation Report (S1–S6)

**Project:** SIES Timetable Generator (`v1.3.0`)  
**Branch:** `adaptive_scheduling_conflict_repair`  
**Audit Basis:** [PHASE_4_SOFT_CONSTRAINT_AUDIT.md](file:///C:/Users/souri/.gemini/antigravity/worktrees/Time%20Table%20generator-GIT/adaptive_scheduling_conflict_repair/PHASE_4_SOFT_CONSTRAINT_AUDIT.md)

---

## 1. End-to-End S1–S6 Status & Mathematical Definition Summary

| ID | Implemented & Evaluated? | Canonical Mathematical Formulation (CP-SAT == Independent Validator) | Default Weight | Runtime UI State Mapping |
|---|---|---|---|---|
| **S1** | **Yes** (`IMPLEMENTED_AND_EVALUATED`) | For each class $c$ and allocation $a$ with $K > 1$ weekly periods: $targetMax = 1$ if $K \le numDays$ else $2$. Daily load $L_{c,a,d} = \sum_p x_{c,d,p,a}$. Excess $E_{c,a,d} = \max(0, L_{c,a,d} - targetMax)$. Penalty $= \sum E_{c,a,d} \times w_{S1}$. | `100` (preset YAML: `120`) | `Active` when `enabled && weight > 0`, `Inactive` when off or `weight == 0` |
| **S2** | **Yes** (`IMPLEMENTED_AND_EVALUATED`) | For each class $c$, allocation $a$ with $K = 2$ weekly periods, and consecutive days $(d, d+1)$: $hasDay_{c,a,d} \iff (\sum_p x_{c,d,p,a} \ge 1)$, $adj_{c,a,d} \ge hasDay_{c,a,d} + hasDay_{c,a,d+1} - 1$. Penalty $= \sum adj_{c,a,d} \times w_{S2}$. | `80` (preset YAML: `90`) | `Active` when `enabled && weight > 0`, `Inactive` when off or `weight == 0` |
| **S3** | **No** (`NOT_IMPLEMENTED` / `NOT_EVALUATED`) | Reconciled as unimplemented (`docs/CONSTRAINTS.md` specifies repeated-lecture spacing while legacy DTOs/UI named `Core Subjects Morning Placement`). Excluded from `SoftConstraintBuilder`, `AdaptiveRepairSolver`, `ScheduleValidator`, and quality scoring. | `0` (locked `false`) | `Not Evaluated` (toggle/input/slider disabled) |
| **S4** | **Yes** (`IMPLEMENTED_AND_EVALUATED`) | For each teacher $t$ with weekly assignments $W_t > 0$: rounded target daily mean $\bar{L}_t = \text{round}(W_t / numDays)$. Daily deviation $\Delta_{t,d} = | \sum_{c,p,a \in t} x_{c,d,p,a} - \bar{L}_t |$. Penalty $= \sum \Delta_{t,d} \times w_{S4}$ (integer L1 linear model established in Phase 2.2). | `40` (preset YAML: `40`) | `Active` when `enabled && weight > 0`, `Inactive` when off or `weight == 0` |
| **S5** | **No** (`NOT_IMPLEMENTED` / `NOT_EVALUATED`) | Unreconciled (`docs/CONSTRAINTS.md` specifies Teacher Idle Gap Minimization while legacy DTOs named `Preferred Teacher Time Window`). Excluded completely. | `0` (locked `false`) | `Not Evaluated` (toggle/input/slider disabled) |
| **S6** | **No** (`NOT_IMPLEMENTED` / `NOT_EVALUATED`) | Unreconciled (`docs/CONSTRAINTS.md` specifies Class Academic Variety & Sequencing while legacy DTOs named `Activity Subject Afternoon Placement`). Excluded completely. | `0` (locked `false`) | `Not Evaluated` (toggle/input/slider disabled) |

---

## 2. Pipeline Defects Fixed (End-to-End)

### A. CP-SAT Objective & Multi-Worker Scalar Synchronization ([CpSatTimetableSolver.java](file:///C:/Users/souri/.gemini/antigravity/worktrees/Time%20Table%20generator-GIT/adaptive_scheduling_conflict_repair/src/main/java/com/sies/timetable/solver/CpSatTimetableSolver.java))
- **Finding:** During Phase 0 baseline testing (`task-1051`, `task-1173`), evaluating OR-Tools `SoftConstraintBuilder` expressions directly from the extracted solution `x` matched `ScheduleValidator.totalSoftPenalty()` 100% bit-for-bit (e.g., `39920 == 39920`), whereas multi-worker `numSearchWorkers=8` wall-clock timeout stops (`FEASIBLE`) could return a slightly stale `CpSolver.objectiveValue()` scalar (`40040.0`).
- **Fix:** Added `evaluateBuiltObjective(optModel, optSolver)` to evaluate the actual `CpObjectiveProto` variable-coefficient inner product directly over `optSolver.response().getSolution(...)`, guaranteeing exact consistency between the built CP-SAT objective reported in solver telemetry and `ScheduleValidator.totalSoftPenalty()`.

### B. HTTP API Guardrails & Workspace Solve Overlay ([TimetableHttpServer.java](file:///C:/Users/souri/.gemini/antigravity/worktrees/Time%20Table%20generator-GIT/adaptive_scheduling_conflict_repair/src/main/java/com/sies/timetable/server/TimetableHttpServer.java))
- Out-of-range weights (`< 0` or `> 500`) on `POST /api/constraints` now fail explicitly with `400 Bad Request` instead of being swallowed or persisted inconsistently.
- Attempting to activate `S3`, `S5`, or `S6` (`enabled: true` / non-zero weight) via HTTP is normalized/enforced to `enabled=false, weight=0, activeInSolver=false, implementationStatus="NOT_IMPLEMENTED"`.
- Toggling a supported constraint (`S1`, `S2`, `S4`) with `weight=0` keeps `enabled` consistent (`false` -> inactive); workspace-mode solves (`mode="workspace"`) overlay `activeModel` constraint settings onto loaded config so in-memory edits take effect uniformly.

### C. Validator, Edit Preview & Repair Preview Distinction ([ScheduleValidator.java](file:///C:/Users/souri/.gemini/antigravity/worktrees/Time%20Table%20generator-GIT/adaptive_scheduling_conflict_repair/src/main/java/com/sies/timetable/validator/ScheduleValidator.java), [ScheduleEditorService.java](file:///C:/Users/souri/.gemini/antigravity/worktrees/Time%20Table%20generator-GIT/adaptive_scheduling_conflict_repair/src/main/java/com/sies/timetable/service/ScheduleEditorService.java), [AdaptiveRepairSolver.java](file:///C:/Users/souri/.gemini/antigravity/worktrees/Time%20Table%20generator-GIT/adaptive_scheduling_conflict_repair/src/main/java/com/sies/timetable/solver/AdaptiveRepairSolver.java))
- Supported disabled rules (`S1`, `S2`, `S4` when off or `weight == 0`) explicitly report `status = "DISABLED"`, `evaluated = false`, `penalty = 0`.
- Unsupported rules (`S3`, `S5`, `S6`) unconditionally report `status = "NOT_EVALUATED"`, `implementationStatus = "NOT_IMPLEMENTED"`, `activeInSolver = false`, `evaluated = false`, `penalty = 0`, including `"not scored"` copy in `ScheduleEditorService` for unambiguous API consumers.
- Quality Floor Truthfulness (`ScheduleValidator:761`): On high-penalty 26-class configurations (`overallQualityIndex = Math.max(50.0, 100.0 - totalSoftPenalty / 500.0)`), swaps or repairs can alter evaluated penalty (`softPenaltyDelta != 0`) while balance index stays clamped at `50.0`. Both API impacts (`softPenaltyDelta`) and frontend summary helpers ([plainLanguage.ts](file:///C:/Users/souri/.gemini/antigravity/worktrees/Time%20Table%20generator-GIT/adaptive_scheduling_conflict_repair/frontend/src/utils/plainLanguage.ts)) now inspect both metrics rather than falsely claiming no preference change occurred.

### D. Frontend State & Persistence Fixes ([softObjectiveState.ts](file:///C:/Users/souri/.gemini/antigravity/worktrees/Time%20Table%20generator-GIT/adaptive_scheduling_conflict_repair/frontend/src/utils/softObjectiveState.ts), [TimetableRulesView.tsx](file:///C:/Users/souri/.gemini/antigravity/worktrees/Time%20Table%20generator-GIT/adaptive_scheduling_conflict_repair/frontend/src/views/TimetableRulesView.tsx), [SchoolSetupView.tsx](file:///C:/Users/souri/.gemini/antigravity/worktrees/Time%20Table%20generator-GIT/adaptive_scheduling_conflict_repair/frontend/src/views/SchoolSetupView.tsx), [constraintDefaults.ts](file:///C:/Users/souri/.gemini/antigravity/worktrees/Time%20Table%20generator-GIT/adaptive_scheduling_conflict_repair/frontend/src/utils/constraintDefaults.ts))
- Fixed `weight = 0` re-enable lockout (`enabled: clampedWeight > 0`).
- Preserved pause/resume configured weights while toggling off/on.
- Wired `handleResetConstraints` in both Rules and Setup views through `queueConstraintSync` so backend YAML stays synchronized cleanly.
- Enforced handler-level immutability guards on `S3`, `S5`, `S6` and aligned `DEFAULT_CONSTRAINTS` defaults (`S3/S5/S6: enabled=false, weight=0`).

---

## 3. Priority-to-Weight, Trade-Off & Persistence Validation ([SoftConstraintSystemTest.java](file:///C:/Users/souri/.gemini/antigravity/worktrees/Time%20Table%20generator-GIT/adaptive_scheduling_conflict_repair/src/test/java/com/sies/timetable/SoftConstraintSystemTest.java) & Live Run)

All 12 soft-constraint test criteria are verified:
1. **Priority-to-weight translation:** `CpModel` `ProtoObjective` variable coefficients verified programmatically (`250`, `150`, `95`, zero terms for `S3/S5/S6`). **Tested (`SoftConstraintSystemTest`)**.
2. **Enabling/disabling & `weight=0` exclusion:** Disabling `S1`/`S2`/`S4` removes their proto terms from `SoftConstraintBuilder`; setting `S1: 120 -> 0 -> 150` in UI switches `Active -> Inactive -> Active` cleanly. **Tested & Verified in Running App**.
3. **Deterministic competing-preference flip:** On a constrained 2-day (`K=2` MATHS + `K=2` ENGLISH) model where avoiding day clustering (`S1`) and avoiding back-to-back days for a 2-period subject (`S2`) compete, raising `S1` weight above `S2` vs `S2` weight above `S1` flips the optimal solver assignment as mathematically expected while matching `ScheduleValidator` identically. **Tested (`SoftConstraintSystemTest`)**.
4. **Unevaluated (`S3/S5/S6`) exclusion:** Even with JSON/config weights `500`, `S3/S5/S6` emit `0` objective variables in CP-SAT, `NOT_EVALUATED` in validator/previews, and disabled UI controls (`spinDisabled = [false, false, true, false, true, true]`). **Tested & Verified in Running App**.
5. **YAML Persistence & Page Reload:** Updating `S1=150` (`Save Rules` -> `PUT /api/setup/model` HTTP `204`) followed by full `page.reload()` preserved `spinValues = ["150", "90", "0", "40", "0", "0"]`. **Tested (`SoftConstraintSystemTest`) & Verified in Running App**.
6. **Repair Hierarchy Preservation (`AdaptiveRepairSolver.java`):** Lexical dominance (`HARD_LOCK` > `W_MOVE_PROTECTED = 2,500,000` > `W_MOVE_FLEXIBLE = 50,000` > `W_TEACHER_DISRUPTED = 15,000` > `W_CLASS_DISRUPTED = 10,000` > active `S1/S2/S4` penalties `<= 500` > slot tie-breakers `W_PLACEMENT_DAY_SHIFT=3, W_PLACEMENT_PERIOD_SHIFT=1`) audited and preserved without regression across all 8 repair tests in `AdaptiveRepairSolverTest`. **Tested**.
