# Hard and Soft Constraints Reference

This guide summarizes all mandatory hard rules (`H1`–`H10`), evaluated soft optimization preferences (`S1`, `S2`, `S4`), and unevaluated placeholders (`S3`, `S5`, `S6`).

---

## 1. Hard Constraints (`H1` – `H10`)

Hard constraints never bend for preferences. Whenever any enabled hard rule is violated, both full generation and adaptive repair classify the schedule as invalid/conflicting.

| ID | Institutional Name | Mandatory? | Configurable Parameter | Implementation (`HardConstraintBuilder` & `ScheduleValidator`) |
|---|---|---|---|---|
| **H1** | Class Teacher First Period Allocation | Optional | — | Assigns class teacher to Period 1 on active days up to their allocated lectures in that class. |
| **H2** | Max Continuous Lectures Per Teacher | Optional | `maxContinuousLectures` (`2`) | Prevents `> maxCont` consecutive teaching periods (`maxCont = baseMax` if workload $\le 30$, else `baseMax + 1`); recess resets consecutive streaks. |
| **H3** | Single Assignment Per Class Slot | **Mandatory** | — | Every class period receives at most 1 assignment (exactly 1 when weekly required == weekly available slots). Cannot be disabled. |
| **H4** | Single Class Per Teacher Slot | **Mandatory** | — | No teacher may teach 2 classes simultaneously in the same `(day, period)`. Cannot be disabled. |
| **H5** | Computer Lab Exclusivity | Optional | `maxConcurrentLabClasses` (`1`) | Caps simultaneous computer/lab classes in any period slot. |
| **H6** | Physical Education Prohibited in Morning Period | Optional | `prohibitedPeriod` (`1`) | Forbids scheduling P.E. in Period 1 (or configured period). |
| **H7** | Physical Education Prohibited Immediately After Recess | Optional | — | Forbids scheduling P.E. at Period `recessAfter + 1` on recess-enabled days. |
| **H8** | Max Daily Activity Periods Per Class | Optional | `maxActivityPeriodsPerDay` (`2`) | Caps `ACTIVITY`-category periods per class per day. |
| **H9** | Exact Granular Allotment Fulfillment | **Mandatory** | — | Guarantees each `(class, subject, teacher)` allocation meets its exact weekly period quota $K$. Cannot be disabled. |
| **H10** | P.E. & Computer Same-Day Recess Partition | Optional | — | When a class has both P.E. and Computer on a recess-enabled day, one must fall before recess and one after recess. |

Notice: Enabling/disabling optional hard constraints or parameters is guarded by `SchoolConfig.isHardConstraintMandatory(id)`. Attempting to disable `H3`, `H4`, or `H9` throws `IllegalArgumentException` and returns HTTP `400 Bad Request`.

---

## 2. Evaluated Soft Objectives (`S1`, `S2`, `S4`)

Active soft constraints are summed in `SoftConstraintBuilder` and independently recomputed in `ScheduleValidator` (`0..500` integer weights; setting `enabled=false` or `weight=0` excludes an objective cleanly):

| ID | Rule Title | Default Weight | Exact Penalty Formula |
|---|---|---|---|
| **S1** | Spread Each Subject Evenly Across the Week | `100` | $\text{targetMax} = (K \le \|D\|) ? 1 : 2$; penalizes $\sum \max(0, \text{dayLoad}_{c,a,d} - \text{targetMax}) \times w_{S1}$. Allocations with $K \le \text{targetMax}$ produce zero excess and are skipped in CP-SAT. |
| **S2** | Avoid Back-to-Back Days for Two-Period Subjects | `80` | For allocations with $K = 2$, bi-directional `hasDay` flags penalize adjacent active days $\sum \text{adj}_{c,a,d} \times w_{S2}$. |
| **S4** | Keep Each Teacher's Daily Workload Balanced | `40` | For teachers with weekly load $L_t > \|D\|$, $\text{avgDaily}_t = \text{round}(L_t / \|D\|)$; penalizes $\sum \|\text{tDayLoad}_{t,d} - \text{avgDaily}_t\| \times w_{S4}$. |

### Overall Quality Index Formula
Computed identically in `ScheduleValidator` and surfaced in UI analytics/badges:

$$\text{overallQualityIndex} = \max\left(0.0,\ 100.0 - \frac{\text{totalSoftPenalty}}{500.0}\right)$$

---

## 3. Unevaluated Placeholders (`S3`, `S5`, `S6`)

`S3`, `S5`, and `S6` are explicitly marked **`NOT_EVALUATED`** (`implementationStatus = "NOT_IMPLEMENTED"`, solver weight `0`, UI controls disabled):

- **S3:** `docs/CONSTRAINTS.md` / `sample-constraints.csv` specify *Spacing Between Repeated Subject Lectures*, whereas legacy UI DTO metadata names it *Core Subjects Morning Placement*.
- **S5:** `docs/CONSTRAINTS.md` specifies *Teacher Idle Gap Minimization*, whereas legacy UI DTO metadata names it *Preferred Teacher Time Window* (no per-teacher time window data exists in allotments).
- **S6:** `docs/CONSTRAINTS.md` specifies *Class Academic Variety & Sequencing (>3 consecutive heavy academic periods)*, whereas legacy UI DTO metadata names it *Activity Subject Afternoon Placement* — a direct contradiction, with `"linguistic break"` also undefined against `SubjectCategory`.

Because no stakeholder resolution exists in the repository, these three IDs remain excluded from both CP-SAT objectives and `overallQualityIndex` rather than guessing weights or optimizing unverified rules.
