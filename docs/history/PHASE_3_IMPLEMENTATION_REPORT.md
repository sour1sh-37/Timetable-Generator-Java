# SIES Timetable Generator — Phase 3 Implementation Report (v1.3.0)

**Target Release:** `v1.3.0`  
**Branch:** `adaptive_scheduling_conflict_repair`  
**Execution Status:** Completed & Verified

---

## 1. Executive Summary

Phase 3 transforms SIES Timetable Generator's interactive scheduling experience from a simple reject-on-conflict manual swapper into a full **Hybrid Adaptive Conflict Repair, Assignment Protection, and Transactional Editing** platform while fixing the Smart Replacement defect surfaced after Phase 2.

Key delivered capabilities:
1. **Smart Replacement Correctness Fix:** Excludes self/original slot assignments, rejects net no-op moves, collapses duplicate `(subject|teacherCode)` combinations without any hardcoded subject exceptions, marks equivalent swap cells as `"NO_OP"`, and fixes day-level `warningKey` attribution for `S1`, `S2`, and `S4`.
2. **Hybrid Adaptive Repair Engine (`AdaptiveRepairSolver.java`):** Progressive CP-SAT repair pipeline spanning **Strategy A (`LOCAL_REPAIR`)**, **Strategy B (`PROGRESSIVE_EXPANSION_RING_1` / `RING_2`)**, and **Strategy C (`GLOBAL_REOPTIMIZATION`)**.
3. **Unified Assignment Protection Semantics (`ProtectionLevel` + `SlotKey`):** Single authoritative protection store supporting `HARD_LOCK`, `PROTECTED`, and `FLEXIBLE`, honored identically across manual editing, Smart Suggestions, and Adaptive Repair, and preserved across Undo/Redo.
4. **Conflict Classification & Explicit Solver Outcomes:** Separates `preExistingConflicts`, `introducedByEditConflicts`, `resolvedConflicts`, and `remainingConflicts`; handles `OPTIMAL`, `FEASIBLE`, `INFEASIBLE`, `TIMEOUT`, `UNKNOWN`, `MODEL_INVALID`, `CANCELLED`, and `INVALID_INPUT`; enforces independent `ScheduleValidator` verification before any candidate can be presented or applied.
5. **Smart Editor Integration & Transactional Undo/Redo:** Complete repair preview, approval (`Apply Repair`), dismissal (`Reject Repair`), cancellation (`Cancel Repair`), and backend transactional `Undo` / `Redo` preserving multi-class repairs and synchronizing exports.
6. **Consistent Release Packaging (`v1.3.0`):** Unified versioning across Maven, Tauri, Cargo, Frontend, HTTP `/api/health`, UI footer/diagnostics, Windows installer (`SIES Timetable Generator_1.3.0_x64-setup.exe`), and dynamic JAR discovery in `src-tauri/src/lib.rs` and `scripts/prepare_resources.py`.

---

## 2. Smart Replacement Suggestions Defect & Fix

### Root Causes Identified
1. **Missing self/no-op filtering:** In `ScheduleEditorService.suggestReplacements(...)` and `evaluateDestinations(...)`, swapping `(d1, p1)` holding multi-period subject `X` (e.g., `SANSKRIT`) with `(d2, p2)` also holding `X` under the same `TeachingAllocation`/teacher produced zero net schedule difference (`sa1` and `sa2` effectively identical) yet passed hard checks cleanly with `softDelta == 0`, ranking self-replacement at #1.
2. **Combinatorial suggestion bloat:** Distinct destination periods holding identical `(subject|teacherCode)` combinations (e.g., 8 slots of `ENGLISH`) appeared repeatedly in the top-N card list, crowding out alternative subjects.
3. **Period-keyed day-level soft warnings (`warningKey`):** For `S4` (Teacher Daily Workload Balance), `warningKey(ViolationDetail)` previously included `v.period()`. Moving a teacher within the same day changed `"P3"` to `"P4"` without altering daily workload or penalty, causing clean swaps to misclassify existing `S4` rounding variance as brand-new warnings once self-swaps were excluded.

### Implemented Solution
- **`ScheduleEditorService.java`:**
  - Added `isSameEffectiveAssignment(sa1, sa2)`, `hasEffectiveScheduleChange(before, after)`, and `buildSuggestionCombinationKey(Suggestion)`.
  - Updated `evaluateDestinations(...)` to classify net-zero swaps as `"NO_OP"` (`isValid = false`, non-blocking neutral indicator).
  - Updated `suggestReplacements(...)` to skip identical effective assignments (`noOpExcludedCount`), confirm schedule mutation via `hasEffectiveScheduleChange`, hard-exclude `HARD_LOCK` destinations, rank valid non-no-op swaps deterministically, and deduplicate equivalent `(subject|teacherCode)` / `FREE` combinations (`rawValidCount`, `duplicatesRemovedCount`).
  - Updated `warningKey(ViolationDetail)` so `S4` keys on `constraintId|day|teacher|penaltyScore` and `S1`/`S2` key on `constraintId|day|className|teacher|subject|penaltyScore` (preserving period sensitivity for all hard constraints and worsens-by-penalty soft cases).
- **HTTP & Frontend (`TimetableHttpServer.java`, `types.ts`, `TimetableStudioView.tsx`, `studio.css`):**
  - Exposed `rawValidCount`, `noOpExcludedCount`, and `duplicatesRemovedCount` in `/api/schedule/edit/suggestions`.
  - Added neutral `'NO_OP'` destination cell badge (`Same`) and de-duplication count context in Smart Editor.

---

## 3. Hybrid Adaptive Repair Architecture (`AdaptiveRepairSolver.java`)

### Three-Stage Progressive Escalation Ladder
| Stage | Strategy Enum | Unlocked Scope | Default Time Cap | Behavior on Failure |
| :--- | :--- | :--- | :--- | :--- |
| **A** | `LOCAL_REPAIR` | All non-`HARD_LOCK` slots of edited class + affected day/period cross-slices of directly conflicting classes | `min(3s, remaining)` | If `INFEASIBLE`/`TIMEOUT`, escalate to Ring 1 |
| **B1** | `PROGRESSIVE_EXPANSION_RING_1` | Full weeks of edited class + direct conflicting classes + 1-hop teacher/lab-connected classes | `min(4s, remaining)` | If `INFEASIBLE`/`TIMEOUT`, escalate to Ring 2 |
| **B2** | `PROGRESSIVE_EXPANSION_RING_2` | 2-hop teacher/lab graph + pre-existing H3/H9 conflicting classes | `min(4s, remaining)` | If `INFEASIBLE`/`TIMEOUT`, escalate to Global |
| **C** | `GLOBAL_REOPTIMIZATION` | All non-`HARD_LOCK` slots across entire school with warm-start hints & preservation penalties | `remaining` (up to `12s` default / `30s` max) | Terminal status reported explicitly |

**Boundary Isolation Without False Infeasibility:** When solving Strategy A or B, frozen classes outside the active neighbourhood do not emit frozen-vs-frozen constraints against each other; instead, frozen teacher/lab counts act as upper-bound boundary conditions on unlocked decision variables (`x[c][d][p][a]`). Consequently, an unrelated pre-existing conflict in a frozen class never artificially forces Strategy A into false `INFEASIBLE`, while the full `ScheduleValidator` still independently inspects and classifies the entire candidate schedule afterward.

---

## 4. Assignment Protection Levels (`ProtectionLevel`)

Defined cleanly in `com.sies.timetable.model.ProtectionLevel` and indexed by `SlotKey(classId, day, period)` in a single synchronized map inside `ScheduleEditorService`:
- **`HARD_LOCK`**: Slot decision variable fixed at baseline; manual swaps touching the slot, replacement suggestions targeting it, and adaptive repair requests attempting to relocate it are rejected without altering the slot.
- **`PROTECTED`**: Slot may move during adaptive repair only when no valid pure-`FLEXIBLE` solution exists (`W_MOVE_PROTECTED = 50,000` vs `W_MOVE_FLEXIBLE = 1,000`). On repair commit, `PROTECTED` markers follow their moved allocation (`remapProtectionsAfterRepair`), and full snapshots restore on Undo/Redo.
- **`FLEXIBLE`** (default): Allowed to adjust during edits and repairs with standard minimal-disruption weighting.

---

## 5. Documented Objective Hierarchy & Scaling

All hard rules (`H1`–`H10`) and `HARD_LOCK` assignments are modeled as strict feasibility constraints (Priority 1). Over feasible solutions, `AdaptiveRepairSolver` minimizes a linear integer objective structured strictly above baseline soft weights (`S1=100`, `S2=80`, `S4=40`):

| Priority | Term | Weight | Justification |
| :--- | :--- | :--- | :--- |
| **1** | Hard Constraints H1–H10 & `HARD_LOCK` | Strict Constraints | Zero hard violations permitted inside solver domain. |
| **2** | `PROTECTED` Slot Displacement (`W_MOVE_PROTECTED`) | `50,000` / slot | `50x` flexible penalty; protects marked assignments until 50 flexible moves cannot resolve conflicts. |
| **3** | `FLEXIBLE` Slot Displacement (`W_MOVE_FLEXIBLE`) | `1,000` / slot | Strictly `>` max single-slot `S1+S2+S4` swing so unrelated slots are never shuffled solely for soft tweaks tie-breaking. |
| **4a** | Distinct Disrupted Teachers (`W_TEACHER_DISRUPTED`) | `500` / teacher | Concentrates repairs onto fewer faculty members. |
| **4b** | Teacher Daily Workload Shift (`W_TEACHER_DAY_LOAD_DELTA`) | `400` / period | `10x wS4`; preserves each teacher's baseline daily period count where possible. |
| **5** | Distinct Disrupted Classes (`W_CLASS_DISRUPTED`) | `300` / class | Prefers localized resolution over multi-class ripple moves. |
| **6** | Evaluated Soft Objectives (`S1`, `S2`, `S4`) | `wS1=100`, `wS2=80`, `wS4=40` | Reuses exact `SoftConstraintBuilder` definitions at `1x` scale; `S3`, `S5`, `S6` remain `NOT_EVALUATED` (`weight = 0`). |
| **7** | Subject Placement Tie-Breaker | `+15` day / `+5` period shift | Strictly `< wS4=40`; breaks equal-penalty ties toward original day/period slot habits. |

---

## 6. Conflict Classification & Transactional Integrity

1. **Before/After Conflict Attribution:** `AdaptiveRepairSolver` compares `baselineValidation` hard violations (`preExistingConflicts`) against `rawProposedValidation` (`introducedByEditConflicts = proposed \ preExisting` via multiset identity key `hardConflictIdentityKey`), and compares both against `candidateValidation` (`resolvedConflicts`, `remainingConflicts`). Pre-existing problems remain cleanly separated and are never attributed to the administrator's proposed edit.
2. **Mandatory Independent Validation:** Every `OPTIMAL` or `FEASIBLE` candidate produced by OR-Tools is validated via `ScheduleValidator.validate(...)` inside `AdaptiveRepairSolver.repair(...)` **and** re-validated immediately before commit inside `ScheduleEditorService.applyRepair(...)`.
3. **HTTP API Surface Added (`TimetableHttpServer`):**
   - `GET / POST /api/schedule/protections`
   - `POST /api/schedule/repair/preview`
   - `POST /api/schedule/repair/cancel`
   - `POST /api/schedule/repair/apply` (optimistic locking on `proposalId` + `expectedRevision` returning `409 Conflict` if stale)
   - `POST /api/schedule/repair/reject`
   - `POST /api/schedule/edit/undo` and `POST /api/schedule/edit/redo` (atomic schedule, validation, and protection snapshot restoration with queued async export refresh)
4. **Smart Editor UI (`TimetableStudioView.tsx`):** Integrated Protection selector pills (`Flexible`, `Protected`, `Hard Lock`), cell badges, inline `Preview Repair` / `Repair Existing Conflicts` / `Cancel Repair` triggers, unified `RepairProposal` review card (before/after moved assignments table, conflict origin tiles, Strategy A/B/C trace, S1–S6 breakdown), explicit `Apply Repair` / `Reject Repair` controls, and backend transactional `Undo Applied Repair` / `Redo` controls.
