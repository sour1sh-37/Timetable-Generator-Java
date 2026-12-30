# SIES TIMETABLE GENERATOR — MASTER CYCLE OBJECTIVE RECOVERY REPORT

**Cycle Phase:** Phase 1 — S3, S5 & S6 Objective Recovery and Full S1–S6 Consistency Audit  
**Repository State Evaluated:** Branch `adaptive_scheduling_conflict_repair` (baseline `fde91bd`)  
**Decision Summary:** **Keep `S3`, `S5`, and `S6` formally `NOT_EVALUATED` / `NOT_IMPLEMENTED` (solver weight `0`, UI controls disabled). Retain verified `S1`, `S2`, and `S4` intact.**

---

## 1. Historical & Source-Backed Recovery Investigation (S3, S5, S6)

Every available artifact in the repository and Git history was examined from the initial commit (`c35e91a`) through the latest commit (`fde91bd`):

- `docs/CONSTRAINTS.md` (and root `CONSTRAINTS.md`)
- `sample-data/sample-constraints.csv`
- `src/main/java/com/sies/timetable/solver/SoftConstraintBuilder.java`
- `src/main/java/com/sies/timetable/validator/ScheduleValidator.java`
- `src/main/java/com/sies/timetable/server/TimetableHttpServer.java`
- `frontend/src/utils/softObjectiveState.ts` & `frontend/src/utils/plainLanguage.ts`
- `src/test/java/com/sies/timetable/SoftConstraintSystemTest.java` & `SoftObjectiveTransparencyTest.java`

### 1.1 Provenance Findings by Objective

#### S3
- **Documentation (`docs/CONSTRAINTS.md`, `sample-constraints.csv`, default weight `50`):**
  > *"Spacing / Gap Between Repeated Subject Lectures: Reward balanced spacing and penalize tight clustering of repeated subject sessions across the week."* (`minimize clustering penalty between successive lecture days`)
- **HTTP API / UI Definition (`TimetableHttpServer.java:1693`):**
  > *"Core Subjects Morning Placement: Prefers placing core academic subjects (Maths, Science, English) in morning high-attention periods."*
- **Historical Implementation Reality:** Never implemented in `SoftConstraintBuilder.java` or `ScheduleValidator.java` in `c35e91a` or any subsequent commit.
- **Why Unrecoverable Without Stakeholder Specification:**
  1. Two mutually incompatible optimization goals exist under the `S3` identifier (inter-day repetition gap spacing vs. time-of-day morning placement).
  2. For repetition spacing, no formal formula exists defining how `K` weekly sessions (e.g., `K=2, 3, 4, 5, 6, 7+`) differ from `S1` (daily cap variance) and `S2` (non-consecutive days for `K=2`).
  3. For morning placement, there is no specification stating which morning periods qualify (`1..3`, `1..4`, pre-recess vs post-recess, Saturday vs weekday) or whether `SPECIAL_CURRICULAR` subjects count alongside `CORE_ACADEMIC`.

#### S5
- **Documentation (`docs/CONSTRAINTS.md`, `sample-data/sample-constraints.csv`, default weight `30`):**
  > *"Teacher Idle Gap Minimization: Minimize unassigned gap periods occurring between a teacher's first and last period of each day."* (`minimize sum_{t,d} idle_gaps(t,d)`)
- **HTTP API / UI Definition (`TimetableHttpServer.java:1701`):**
  > *"Preferred Teacher Time Window"* (whose description actually mixes `"Minimizes idle waiting gaps and promotes compact instructional blocks"` while naming it *"Preferred Teacher Time Window"*).
- **Data & Implementation Reality:**
  1. `Teacher` / `ProfessorEntry` has no preferred time-window data model, and none of the Excel input workbooks (`sample-standardwise-allotment.xlsx`, `sample-teacherwise-allotment.xlsx`, `sample-classteacher-list.xlsx`) supply per-teacher availability windows.
  2. Never implemented in `SoftConstraintBuilder` or `ScheduleValidator`. (`ScheduleAnalyticsService` reports an advisory `internalIdleGaps` count for faculty analytics, not an active CP-SAT penalty.)
- **Decision:** Leaving `S5` `NOT_EVALUATED` prevents silently optimizing a metric whose UI label (*Preferred Teacher Time Window*) and specification (*Idle Gap Minimization*) disagree and avoids breaking feasible teacher spread without institutional sign-off.

#### S6
- **Documentation (`docs/CONSTRAINTS.md`, `sample-constraints.csv`, default weight `20`):**
  > *"Class Academic Variety & Sequencing: Avoid clustering more than 3 consecutive heavy academic periods without a co-curricular or linguistic break."* (`minimize heavy academic runs > 3`)
- **HTTP API / UI Definition (`TimetableHttpServer.java:1705`):**
  > *"Activity Subject Afternoon Placement: Prefers scheduling co-curricular arts, music, and craft activities during afternoon sessions."*
- **Why Unrecoverable Without Stakeholder Specification:**
  1. The two definitions directly contradict each other (maximizing inter-mixed academic/co-curricular cadence throughout the day vs. pushing activity subjects to afternoon slots).
  2. In `docs/CONSTRAINTS.md`, the term *"linguistic break"* is not modeled in `SubjectCategory` (`CORE_ACADEMIC`, `ACTIVITY`, `SPECIAL_CURRICULAR`, `LAB`), making `"heavy academic"` classification ambiguous across language subjects (`ENGLISH`, `HINDI`, `MARATHI`, `SANSKRIT`).

### 1.2 Formal Recovery Decision Matrix

| ID | Documentation Definition (`docs/CONSTRAINTS.md`) | UI DTO Definition (`TimetableHttpServer.java`) | Conflict? | Missing Data / Formula? | Resolution |
|---|---|---|---|---|---|
| **S3** | Repetition Spacing | Core Morning Placement | **Yes** | Formula (`S3` vs `S1/S2`) OR morning window definition | **NOT_EVALUATED** (weight `0` in solver) |
| **S5** | Teacher Idle Gap Minimization | Preferred Teacher Time Window | **Yes** | Per-teacher time window schema absent; semantic mismatch | **NOT_EVALUATED** (weight `0` in solver) |
| **S6** | Class Academic Variety (`>3` consecutive) | Activity Afternoon Placement | **Yes** | Direct goal contradiction; `"linguistic break"` category undefined | **NOT_EVALUATED** (weight `0` in solver) |

---

## 2. Full End-to-End S1–S6 Consistency Audit

### 2.1 Mathematical Specifications Verified for `S1`, `S2`, and `S4`

1. **`S1` — Subject Lectures Evenly Distributed Throughout the Week**
   - Default weight `100` (allowed integer range `0..500`, active when `enabled && wS1 > 0`).
   - For each class $c$, allocation $a$ with weekly count $K$, and day $d \in D$:
     - $\text{targetMax} = 1$ if $K \le |D|$, else $2$.
     - $\text{excess}_{c,a,d} = \max(0, \text{dayLoad}_{c,a,d} - \text{targetMax})$.
     - Contribution to CP-SAT and `ScheduleValidator`: $w_{S1} \cdot \sum_{c,a,d} \text{excess}_{c,a,d}$.
   - **Parity Status:** `SoftConstraintBuilder`, `ScheduleValidator`, `AdaptiveRepairSolver`, `ScheduleAnalyticsService`, and `EditPreview` agree 1:1.

2. **`S2` — Non-Consecutive Days for 2-Period Subjects**
   - Default weight `80` (allowed integer range `0..500`, active when `enabled && wS2 > 0`).
   - For each class $c$ and allocation $a$ with $K = 2$:
     - Bi-directional coupling $\text{hasDay}_{c,a,d} \in \{0,1\}$ (`dayCount >= hasDay` and `dayCount <= P_d * hasDay`).
     - Adjacent day pair penalty $\text{adj}_{c,a,d} \in \{0,1\}$ where $\text{adj} \ge \text{hasDay}_d + \text{hasDay}_{d+1} - 1$.
     - Contribution to CP-SAT and `ScheduleValidator`: $w_{S2} \cdot \sum_{c,a,d<|D|-1} \text{adj}_{c,a,d}$.
   - **Parity Status:** Verified 1:1 by `SoftObjectiveTransparencyTest.testS2CouplingEliminatesConsecutiveDaysAndMatchesValidatorParity` and `SoftConstraintSystemTest`.

3. **`S4` — Teacher Daily Workload Balance**
   - Default weight `40` (allowed integer range `0..500`, active when `enabled && wS4 > 0`).
   - For each teacher $t$ whose weekly workload $L_t > |D|$:
     - $\text{avgDaily}_t = \text{round}(L_t / |D|)$.
     - $\text{dev}_{t,d} = |\text{teacherDayLoad}_{t,d} - \text{avgDaily}_t|$.
     - Contribution to CP-SAT and `ScheduleValidator`: $w_{S4} \cdot \sum_{t: L_t > |D|, d} \text{dev}_{t,d}$.
   - **Parity Status:** Verified 1:1 including per-day `ViolationDetail` penalty reconciliation (`Minor +/-1` and `Major >=2`).

### 2.2 End-to-End Trace Verification

| Pipeline Stage | S1, S2, S4 | S3, S5, S6 | Notes |
|---|---|---|---|
| Frontend Config (`softObjectiveState.ts`, `TimetableRulesView.tsx`, `SchoolSetupView.tsx`) | Active/Inactive toggle + weight slider (`1..500`) | Locked `NOT_EVALUATED`, weight clamped `0`, controls disabled | Audited clean; auto-sync failure banner to be improved in Phase 3/4 |
| HTTP Serialization (`TimetableHttpServer.java`) | Enforces `0..500`, updates `ManualTimetableModel` + persists YAML | Forces `enabled=false, weight=0`, adds `hasDefinitionConflict=true` | Non-numeric weight JSON cast issue (`500` instead of `400`) queued for Phase 4 fix |
| Full CP-SAT Solver (`SoftConstraintBuilder.java`) | Exact `S1`, `S2`, `S4` terms (`objectiveValue == totalSoftPenalty`) | Zero variables, zero objective terms | Safe pruning optimization (`K <= targetMax`) identified for Phase 2 |
| Repair CP-SAT Solver (`AdaptiveRepairSolver.java`) | Exact delta terms included in repair objective | Excluded (`0` weight) | **Scaling defect identified in Phase 0:** high weights can outweigh `W_MOVE_FLEXIBLE=1000` and low weights (`<20`) lose to placement tie-breakers (`15+5`). Addressed in Phase 2 |
| Independent Validator (`ScheduleValidator.java`) & Analytics (`ScheduleAnalyticsService.java`) | Computes penalty from scratch (`overallQualityIndex = max(0, 100 - totalSoftPenalty/500)`) | Explicitly `NOT_EVALUATED`, `penaltyScore = 0` | Tested 1:1 in `SoftConstraintSystemTest` & `SoftObjectiveTransparencyTest` |
