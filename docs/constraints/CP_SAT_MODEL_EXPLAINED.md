# CP-SAT Mathematical Model Explained

This guide documents the exact Google OR-Tools CP-SAT decision variables, hard-constraint linearizations, and soft-objective expressions implemented in `HardConstraintBuilder.java`, `SoftConstraintBuilder.java`, and `CpSatTimetableSolver.java`.

---

## 1. Decision Variables

Let:
- $C$ be the ordered list of classes (`recResult.classes()`), indexed $c \in \{0 \dots |C|-1\}$.
- $D$ be active working days (`config.getDays()`), indexed $d \in \{0 \dots |D|-1\}$.
- $P_d$ be teaching periods on day $d$ (`config.getDailyPeriods(day)`), indexed $p \in \{0 \dots P_d-1\}$ (corresponding to 1-based Period `p + 1`).
- $A_c$ be the list of atomic `TeachingAllocation` records assigned to class $c$, indexed $a \in \{0 \dots |A_c|-1\}$, each with `(teacher t, subject s, weeklyCount K)`.

For every $(c, d, p, a)$, the solver allocates one Boolean decision variable (`BoolVar` with domain $\{0, 1\}$):

$$x_{c,d,p,a} \in \{0, 1\}$$

where $x_{c,d,p,a} = 1$ means allocation $a$ (subject $s$, teacher $t$) is scheduled in class $c$ on day $d$, period $p+1$.

In the 26-class production preset (`18,864` base Boolean variables before auxiliary variables), total variable count equals $\sum_{c} (\text{totalWeeklyPeriods} \times |A_c|)$.

---

## 2. Hard Constraints (`HardConstraintBuilder.java`)

- **H3 (Single Assignment Per Class Slot — Mandatory):**
  If class $c$'s total required periods $\sum_{a \in A_c} K_a \ge \text{totalAvailable}$, enforce exact fill $\sum_{a \in A_c} x_{c,d,p,a} = 1$; otherwise $\le 1$ (allowing intentional free periods).
- **H9 (Exact Curriculum Allotment — Mandatory):**
  For every allocation $a \in A_c$: $\sum_{d} \sum_{p} x_{c,d,p,a} = K_a$.
- **H4 (Single Class Per Teacher Slot — Mandatory):**
  For every teacher $t$ and time slot $(d, p)$, define/sum teacher activity `tLoad`:
  $$\sum_{c} \sum_{a \in A_c : \text{teacher}(a)=t} x_{c,d,p,a} \le 1$$
  Exact auxiliary Boolean `teach_{t}_{d}_{p}` links `isTeaching == tLoad`.
- **H1 (Class Teacher Period 1 — Optional):**
  For any class $c$ with mapped class teacher $t_{CT}$ who has allocated lectures in $c$: up to $\min(|D|, \text{totalCtPeriodsInClass})$, forbid $t_{CT}$ from teaching in $c$ outside Period 1 if slots exist, keeping Period 1 aligned to the class teacher.
- **H2 (Maximum Continuous Lectures Per Teacher — Optional):**
  Let $m_t = \text{baseMax}$ if $\text{workload}_t \le 30$, else $\max(\text{baseMax}, \text{baseMax}+1)$ (`baseMax = 2` default). Recess on day $d$ splits the day into Session 1 (`1..recessAfter`) and Session 2 (`recessAfter+1..P_d`). Within each continuous session, every sliding window of width $m_t + 1$ enforces $\sum \text{isTeaching}_{t,d,p+k} \le m_t$.
- **H5 (Computer Lab Exclusivity — Optional):**
  For each $(d, p)$: $\sum_{c} \sum_{a \in \text{Lab}(c)} x_{c,d,p,a} \le \text{h5MaxConcurrentLabClasses}$ (default `1`).
- **H6 (Physical Education Prohibited in Period `h6ProhibitedPeriod` — Optional):**
  Zeroes variables for P.E. allocations at $p + 1 = \text{h6ProhibitedPeriod}$ (default `1`).
- **H7 (Physical Education Prohibited Immediately After Recess — Optional):**
  When day $d$ has recess after `rec`, zeroes P.E. variables at period index `rec + 1`.
- **H8 (Maximum Daily Activity Periods Per Class — Optional):**
  For every $(c, d)$: $\sum_{p} \sum_{a \in \text{Activity}(c)} x_{c,d,p,a} \le \text{h8MaxActivityPeriodsPerDay}$ (default `2`).
- **H10 (P.E. & Computer Same-Day Recess Partition — Optional):**
  On recess-enabled days where class $c$ has both P.E. and Computer allocations: sum of P.E. + Computer in `[1..recess]` $\le 1$ AND sum in `[recess+1..P_d]` $\le 1$, forcing at most one before recess and at most one after recess.

---

## 3. Evaluated Soft Objectives (`SoftConstraintBuilder.java`)

Only `S1`, `S2`, and `S4` are constructed when `enabled && weight > 0`:

1. **`S1` — Weekly Subject Distribution (`excess`):**
   - For each $(c, a)$ with $K_a > \text{targetMax}$ where $\text{targetMax} = 1$ if $K_a \le |D|$ else $2$:
     (Allocations with $K_a \le \text{targetMax}$ cannot exceed $\text{targetMax}$ in any valid schedule and are safely skipped without generating dead variables.)
   - For each day $d$: $\text{dayLoad} = \sum_{p} x_{c,d,p,a}$, $\text{excess} = \max(0, \text{dayLoad} - \text{targetMax})$, adding $w_{S1} \cdot \text{excess}$ to `objective`.
2. **`S2` — Non-Consecutive Days for 2-Period Subjects (`hasDay`, `adj`):**
   - When $K_a = 2$, bi-directional coupling defines $\text{hasDay}_d \in \{0,1\}$: $\sum_p x_{c,d,p,a} \ge \text{hasDay}_d$ and $\sum_p x_{c,d,p,a} \le P_d \cdot \text{hasDay}_d$.
   - For adjacent day pairs $(d, d+1)$: $\text{adj}_d \ge \text{hasDay}_d + \text{hasDay}_{d+1} - 1$ (and upper bounds $\text{adj}_d \le \text{hasDay}_d$, $\text{adj}_d \le \text{hasDay}_{d+1}$), adding $w_{S2} \cdot \text{adj}_d$.
3. **`S4` — Teacher Daily Workload Balance (`dev`):**
   - Precomputes `teacherAllocIndices` once in $O(|A|)$.
   - For each teacher $t$ with weekly load $L_t > |D|$: $\text{avgDaily}_t = \text{round}(L_t / |D|)$.
   - For each day $d$: `dev` $= |\text{tDayLoad}_{t,d} - \text{avgDaily}_t|$ via `model.addAbsEquality`, adding $w_{S4} \cdot \text{dev}$.

Because Phase 2 minimizes exact linear penalty terms matching `ScheduleValidator.validate(...)` formulas 1:1, whenever Phase 2 terminates `OPTIMAL` or `FEASIBLE`, `Math.round(solverResult.objectiveValue()) == validationResult.totalSoftPenalty()`.
