# SIES TIMETABLE GENERATOR — MASTER CYCLE SCHEDULING INTELLIGENCE REPORT

**Cycle Phase:** Phase 2 — Scheduling Intelligence Audit, Objective Scaling Correction & Performance Benchmarks  
**Repository State:** Branch `adaptive_scheduling_conflict_repair`  

---

## 1. Scheduling Engine Audit Findings

### 1.1 Redundant `S1` CP-SAT Variables (`SoftConstraintBuilder.java` & `AdaptiveRepairSolver.java`)
- **Finding:** For every teaching allocation with weekly periods $K \le \text{targetMax}$ (where $\text{targetMax} = 1$ if $K \le |D|$ else $2$), H9 bounds daily allocation load $0 \le \text{dayLoad}_{c,a,d} \le K \le \text{targetMax}$. Consequently, $\text{excess}_{c,a,d} = \max(0, \text{dayLoad}_{c,a,d} - \text{targetMax}) \equiv 0$ identically across all feasible solutions.
- **Improvement Implemented:**
  - Added `if (k <= targetMax) continue;` in `SoftConstraintBuilder.buildObjective(...)` and `AdaptiveRepairSolver.buildRepairObjective(...)`.
  - Precomputed `teacherAllocIndices` (`Map<Teacher, List<int[]>>`) once before the `S4` loop in `SoftConstraintBuilder.java` instead of rescanning every class and allocation inside each `(teacher, day)` iteration.
- **Proof of Preservation:** Verified in `SoftConstraintSystemTest.testS1SinglePeriodVariablePruningPreservesExactParity` — `k=1` allocations emit `0` `excess_*` variables while retaining 1:1 CP-SAT Phase 2 objective vs. `ScheduleValidator` parity.

### 1.2 Adaptive Repair Lexical Objective Scaling Defect (`AdaptiveRepairSolver.java`)
- **Problem Identified in Baseline:**
  - `W_MOVE_FLEXIBLE = 1_000` could be exceeded by max valid soft weights (`w <= 500` each on `S1`, `S2`, `S4`), allowing soft-score optimization to move unaffected `FLEXIBLE` slots rather than preserving baseline assignments.
  - Meanwhile, low valid soft weights (`w in [1..19]`, such as `S4 = 5`) were smaller than placement tie-breakers (`W_PLACEMENT_DAY_SHIFT = 15` + `W_PLACEMENT_PERIOD_SHIFT = 5` = `20`), reversing priority 6 vs. priority 7.
- **Improvement Implemented (`AdaptiveRepairSolver.java`):**
  - Introduced `SOFT_OBJECTIVE_SCALE = 25` applied to active `S1`, `S2`, and `S4` penalty variables inside CP-SAT (`25 * 1 = 25 > 20`, guaranteeing any enabled soft weight $w \ge 1$ outranks placement tie-breakers).
  - Rescaled disruption tiers strictly above maximum single-slot soft swing (`<= 50_000` at $w=500$):
    - `W_MOVE_PROTECTED = 12_500_000` (50x `FLEXIBLE`)
    - `W_MOVE_FLEXIBLE = 250_000` (5x max single-slot soft swing)
    - `W_TEACHER_DISRUPTED = 125_000`
    - `W_TEACHER_DAY_LOAD_DELTA = 100_000`
    - `W_CLASS_DISRUPTED = 75_000`
    - `SOFT_OBJECTIVE_SCALE = 25` (`S1/S2/S4` coefficient multiplier in internal solver objective; all externally reported penalties and quality scores remain unscaled exact `ScheduleValidator` units)
    - `W_PLACEMENT_DAY_SHIFT = 15`, `W_PLACEMENT_PERIOD_SHIFT = 5`
- **Verification:** Added `AdaptiveRepairSolverTest.testMinimalMoveDominanceWithMaxSoftWeightsAndHierarchyDoc` pushing `S1=S2=S4=500` simultaneously and confirming minimal swap stability, independent validation, and synchronized `documentedHierarchy()` metadata.

### 1.3 Phase-1 to Phase-2 Solver Cancellation Race (`CpSatTimetableSolver.java` & `AdaptiveRepairSolver.java`)
- **Finding:** If `cancelActiveSolve()` or `cancelActiveRepair()` fired during the brief gap after `finally { activeSolverInstance = null; }` or while constructing Phase 2 `optModel` before `activeSolverInstance = optSolver`, `optSolver.solve(...)` launched anyway.
- **Improvement Implemented:** Added cancellation flag + interrupt checks between Phase 1 completion and Phase 2 setup, and immediately called `stopSearch()` if `cancelFlag` flipped right before `activeSolverInstance` publication.

---

## 2. Measured Performance Comparison (Baseline vs. Post-Phase 2)

Measured on the same machine (`JDK 25.0.1` targeting `--release 21`, OR-Tools `9.11.4210`) running `SoftConstraintSystemTest`, `SoftObjectiveTransparencyTest`, `AdaptiveRepairSolverTest`, and `SolverPerformanceBenchmarkTest` (`20 / 20` tests passing, 0 failures):

| Benchmark Case | Metric | Baseline (`fde91bd`) | Post-Phase 2 | Observed Delta |
|---|---|---|---|---|
| **Full Solve — Production (26 Classes)** | Total Duration | `40.871 s` | `36.844 s` | `-4.027 s` |
| **Full Solve — Production (26 Classes)** | Phase 2 Constraints | `12,361` | `11,065` | **`-1,296` constraints (-10.5%)** |
| **Full Solve — Production (26 Classes)** | Heap Memory Footprint | `428.24 MB` | `393.22 MB` | `-35.02 MB` |
| **Full Solve — Small (4 Classes)** | Total Duration | `8.918 s` | `1.425 s` | `-7.493 s` |
| **Full Solve Cancellation Latency** | Stop Response | `169 ms` | `58 ms` | `-111 ms` |
| **Adaptive Repair — Small (3 Classes)** | Latency (`LOCAL_REPAIR`) | `444 ms` | `371 ms` | `-73 ms` |
| **Adaptive Repair — Medium (10 Classes)** | Latency (`LOCAL_REPAIR`) | `476 ms` | `417 ms` | `-59 ms` |
| **Adaptive Repair — Production (26 Classes)** | Latency (`LOCAL_REPAIR`) | `630 ms` | `480 ms` | `-150 ms` |
| **Repair Cancellation Latency** | Stop Response | `631 ms` | `463 ms` | `-168 ms` |

---

## 3. Adaptive Repair & Analytics Features Verified Without Rewrite

- **3-Tier Adaptive Repair Engine:** Confirmed `LOCAL_REPAIR` → `PROGRESSIVE_EXPANSION_RING_1` / `RING_2` → `GLOBAL_REOPTIMIZATION` escalation, `HARD_LOCK` immutability, `PROTECTED` 50x penalty weighting, `preExisting` vs. `introduced` vs. `resolved` vs. `remaining` conflict classification, and mandatory independent post-solve `ScheduleValidator` validation.
- **Advisory Analytics (`ScheduleAnalyticsService`):** Confirmed substitution finder, faculty `internalIdleGaps`, daily class distribution histograms, and peak teaching-hour load computations read live revision state without fabricating unimplemented objectives.
