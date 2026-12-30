# SIES Timetable Generator — Phase 3 Architecture & Learning Guide (v1.3.0)

This guide explains how Adaptive Conflict Repair, Assignment Protection, Smart Replacement Filtering, and Transactional Editing work together in `v1.3.0`, and how future maintainers should safely extend them.

---

## 1. End-to-End Hybrid Repair & Transactional Lifecycle

```mermaid
flowchart TD
    Edit["Admin proposes Swap / Place / Repair Existing Conflicts"] --> Check{"Manual Validation H1..H10 + HARD_LOCK"}
    Check -- "Valid (0 hard conflicts)" --> ApplySwap["Confirm & Apply Manual Swap (Rev+1)"]
    Check -- "Hard Conflict (e.g. H4 Clash)" --> PreviewReq["POST /api/schedule/repair/preview"]
    PreviewReq --> StageA["Strategy A: LOCAL_REPAIR (Primary class + affected slices)"]
    StageA -- "INFEASIBLE / TIMEOUT" --> StageB1["Strategy B (Ring 1): 1-Hop Teachers & Lab Classes"]
    StageB1 -- "INFEASIBLE / TIMEOUT" --> StageB2["Strategy B (Ring 2): 2-Hop Connected Subgraph"]
    StageB2 -- "INFEASIBLE / TIMEOUT" --> StageC["Strategy C: GLOBAL_REOPTIMIZATION Fallback"]
    StageA -- "OPTIMAL / FEASIBLE" --> IndepVal["Mandatory ScheduleValidator.validate()"]
    StageB1 -- "OPTIMAL / FEASIBLE" --> IndepVal
    StageB2 -- "OPTIMAL / FEASIBLE" --> IndepVal
    StageC -- "OPTIMAL / FEASIBLE" --> IndepVal
    StageC -- "INFEASIBLE / TIMEOUT / CANCELLED" --> ReportFail["Show Explicit Failure Status (Timetable Untouched)"]
    IndepVal -- "Verified & Classified" --> Pending["Store pendingRepairProposals (proposalId + baseRevision)"]
    Pending --> Decision{"Administrator Decision"}
    Decision -- "Reject Repair" --> Reject["POST /api/schedule/repair/reject (Dismissed)"]
    Decision -- "Apply Repair" --> PreCommit{"Check expectedRevision == currentRevision & Pre-Apply Validator & HARD_LOCK"}
    PreCommit -- "Stale (409) or Validation Fail" --> Abort["Reject Commit (Timetable Untouched)"]
    PreCommit -- "Valid" --> Commit["Atomic Swap in scheduleLock: Push Undo Snapshot + Remap PROTECTED + Rev+1 + Async Export"]
```

---

## 2. Key Architectural Design Principles & Lessons Learned

### Why Frozen Boundary Constraints Are Used in Strategies A and B
If a school timetable already contains an unrelated pre-existing hard conflict (say `Class 6A` & `Class 6B` double-booking a teacher on Friday Period 4), passing the full school grid into `HardConstraintBuilder` while freezing `6A` & `6B` causes OR-Tools to construct `0..1 BoolVar == 2`, instantly returning `INFEASIBLE` for an unrelated edit in `Class 5A`.

`AdaptiveRepairSolver.solveSubproblem(...)` solves this cleanly:
1. Decision variables `x[c][d][p][a]` are instantiated **only** for unlocked `(class, day, period)` cells whose allocation still has unassigned remaining capacity (`a.periodCount - frozenCount(a) > 0`).
2. Frozen cells outside the unlocked neighbourhood contribute only boundary constraints (`frozenTeacherCount`, `frozenLabCount`, `frozenAct`, `frozenCtP1`, `frozenSpecials`) onto unlocked variables.
3. Because frozen-to-frozen contradictions do not generate contradictory constraints inside Strategy A, local repairs succeed in ~`300–400 ms` across 26 classes without touching unrelated classrooms.
4. Immediately afterward, `ScheduleValidator.validate(...)` independently audits the **entire** candidate schedule and classifies conflicts accurately into:
   - `preExistingConflicts`
   - `introducedByEditConflicts`
   - `resolvedConflicts`
   - `remainingConflicts`

### Why Day-Level Soft Keys Should Ignore Intra-Day Period Index
For `S4` (Teacher Daily Workload Balance), `ScheduleValidator` records the list of periods taught on that day (e.g., `"P3"`). Swapping `SAT P3` with `SAT P4` keeps the teacher's daily lecture count identical (`softPenaltyDelta = 0`), yet including `period` inside `warningKey` previously fooled `evaluateDestinations` into treating a period move on the same day as a brand-new `S4` warning. Scoping `S4`'s identity key to `constraintId|day|teacher|penaltyScore` ensures period moves do not create false warnings while true workload degradation (`penaltyScore` increase) still surfaces immediately.

### Transactional Multi-Class Undo/Redo
Prior to `v1.3.0`, undo/redo lived in React component state as 2-slot swaps inside a single class. Because Adaptive Conflict Repair legitimately moves assignments across 2+ classes cleanly to clear a cascade, undo/redo was elevated to `ScheduleEditorService`'s synchronized `HistoryEntry` stack (`undoStack` / `redoStack`, bounded to 50 entries). Every undo/redo atomically restores `Schedule`, `ScheduleValidationResult`, and `slotProtections`, increments `currentRevision`, invalidates analytics cache, and triggers asynchronous export regeneration (`timetable.xlsx`, CSVs, PDFs).

---

## 3. Contributor Checklist for Future Changes

1. **Before Enabling `S3`, `S5`, or `S6`:** Conflicting historical definitions exist between `docs/CONSTRAINTS.md` and legacy UI tooltips. Any implementation must reconcile definitions in both `SoftConstraintBuilder`, `ScheduleValidator`, and `AdaptiveRepairSolver.buildRepairObjective` simultaneously and update `SoftObjectiveTransparencyTest` and `AdaptiveRepairSolverTest`.
2. **Never Bypass `ScheduleValidator`:** Both `AdaptiveRepairSolver.repair` and `ScheduleEditorService.applyRepair` enforce independent validation. Never treat `CpSolverStatus.FEASIBLE` or `OPTIMAL` alone as sufficient proof.
3. **Never Hardcode JAR Version Paths in Scripts/Rust:** Both `scripts/prepare_resources.py` and `src-tauri/src/lib.rs` dynamically discover `timetable-generator-*.jar` (preferring `1.3.0`) so backend artifact updates do not silently desync desktop launchers.
