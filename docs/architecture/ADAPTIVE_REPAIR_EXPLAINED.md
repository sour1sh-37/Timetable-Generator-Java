# Adaptive Conflict Repair Explained (`AdaptiveRepairSolver.java`)

When an administrator edits a slot (moving or swapping lessons) or clicks **Fix Conflicts Automatically**, a naive swap often collides with teacher availability (`H4`), continuous-lecture breaks (`H2`), lab exclusivity (`H5`), or P.E. rules (`H6`/`H7`/`H10`). Instead of rejecting the change, `AdaptiveRepairSolver` attempts to generate a minimal, conflict-free adjustment while keeping as much of the existing timetable intact as possible.

---

## 1. Progressive 3-Strategy Hybrid Repair Pipeline

1. **Strategy A — Local Repair (`LOCAL_REPAIR`):**
   Unlocks only the edited class plus the affected day/period window of classes/teachers directly colliding with the requested move. Fast (`~370–480 ms` even on 26 classes).
2. **Strategy B — Progressive Neighbourhood Expansion (`PROGRESSIVE_EXPANSION_RING_1`, `PROGRESSIVE_EXPANSION_RING_2`):**
   If local repair is `INFEASIBLE`, expands to 1-hop (`RING_1`) and 2-hop (`RING_2`) connected teacher/lab classes while keeping unrelated classes frozen (`HARD_LOCK` respected at every ring).
3. **Strategy C — Global Re-Optimization Fallback (`GLOBAL_REOPTIMIZATION`):**
   If both progressive rings fail, unlocks all non-`HARD_LOCK` slots across the school, uses baseline assignments as warm-start hints, and minimizes disruption weights so unaffected slots remain untouched wherever possible.

If all strategies prove infeasible (`INFEASIBLE`), exceed the time limit (`TIMEOUT`), or are stopped (`CANCELLED`), no mutation occurs.

---

## 2. Protection Semantics (`ProtectionLevel`)

Stored per slot in `ScheduleEditorService` (`SlotKey` -> level):

| Protection Level | Solver Behaviour | Intended Use |
|---|---|---|
| **`HARD_LOCK`** | Never added to unlocked variable domain (`slot == baseline`). | Fixed periods that must never move. |
| **`PROTECTED`** | Unlocked only if needed; penalized by `W_MOVE_PROTECTED = 12_500_000` (50x flexible cost). | Important periods moved only when no pure-flexible repair exists. |
| **`FLEXIBLE`** (default) | Unlocked within active neighborhood; penalized by `W_MOVE_FLEXIBLE = 250_000`. | Normal lessons moved minimally to resolve clashes. |

---

## 3. Documented Objective Hierarchy (`buildRepairObjective`)

1. **H1–H10 & `HARD_LOCK`:** Strictly mandatory feasibility constraints (zero violations allowed unless preserving an unrelated frozen pre-existing defect).
2. **`W_MOVE_PROTECTED` (`12_500_000`):** Avoid disturbing `PROTECTED` periods.
3. **`W_MOVE_FLEXIBLE` (`250_000`):** Avoid extra `FLEXIBLE` slot moves (`> 5x` max single-slot scaled soft swing so `w=500` preferences never trigger unnecessary churn).
4. **`W_TEACHER_DISRUPTED` (`125_000`) & `W_TEACHER_DAY_LOAD_DELTA` (`100_000`):** Concentrate adjustments onto minimal teachers and preserve daily teaching counts.
5. **`W_CLASS_DISRUPTED` (`75_000`):** Keep adjustments within already-affected classes when possible.
6. **Evaluated Soft Objectives (`S1`, `S2`, `S4` × `SOFT_OBJECTIVE_SCALE = 25`):** Active preferences weighted `1..500` outrank placement tie-breakers cleanly (e.g., weight `1` -> `25 > 20`). `S3`/`S5`/`S6` remain `0` (`NOT_EVALUATED`).
7. **Placement Tie-Breakers (`W_PLACEMENT_DAY_SHIFT = 15`, `W_PLACEMENT_PERIOD_SHIFT = 5`):** Prefer matching baseline day/period patterns among equal-cost solutions.

---

## 4. Mandatory Conflict Classification & Transactional Approval

Every repair preview runs `ScheduleValidator.validate(...)` independently on baseline and candidate schedules (`RepairPreviewOutcome`):

- **`preExistingHard`:** Conflicts that already existed before the edit (never blamed on the administrator's edit).
- **`introducedByEdit`:** Conflicts caused specifically by the requested change.
- **`resolved` & `remaining`:** Exact diff showing conflicts solved and whether zero new hard conflicts remain.
- **Explicit Approval & Stale Protection:** Proposals are staged in `pendingRepairProposals` under `proposalId` and `baseRevision`. Calling `/api/schedule/repair/apply` re-runs immediate independent validation (`ScheduleValidator.validate`), verifies `expectedRevision == currentRevision` (returning `409 Conflict` if stale), records Undo/Redo snapshots atomically under `scheduleLock`, and queues Excel/CSV/PDF export synchronization.
