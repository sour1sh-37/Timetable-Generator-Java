# SIES Timetable Generator — Soft Constraint Recovery (S3, S5, S6) & v1.4.0 Release Engineering Report

**Project:** SIES Timetable Generator  
**Version:** `1.4.0` (upgraded from `1.3.0`; preserved v1.3.0 installer untouched)  
**Git Branch:** `adaptive_scheduling_conflict_repair`  
**Base Commit (Pre-Recovery Checkpoint):** `b433cdce839ced0c7bffc3bdca2bc37e555c2983`  
**Implementation Commit:** `a3f18a49f5c395bdf4bf7e6ec694323cf4fe7cd6` (`a3f18a4`)  

---

## 1. Executive Summary

All six soft optimization objectives (`S1`–`S6`) are now formally defined, implemented inside the authoritative Java OR-Tools CP-SAT backend, evaluated consistently across initial timetable generation (`CpSatTimetableSolver`), adaptive conflict repair (`AdaptiveRepairSolver`), independent post-solve validation (`ScheduleValidator`), analytics (`ScheduleAnalyticsService`), YAML/API persistence (`SchoolConfig`, `ManualTimetableModel`, `TimetableHttpServer`), and interactive React controls (`TimetableRulesView`, `SchoolSetupView`, `ConflictRepairPanel`, `SchedulingInsightsPanel`), with all hard constraints `H1`–`H10` remaining strictly enforced.

No constraint remains hidden behind `NOT_EVALUATED` or zero-weight placeholders.

---

## 2. Backup & Recovery Point (Phase 0 Gate)

Before any source code modifications were made, an independent full repository and filesystem backup was created and verified outside the workspace:

- **Backup Location:** `C:\Users\souri\sies-backups\sies-pre-s3s5s6-20261215\`
- **Git Bundle:** `C:\Users\souri\sies-backups\sies-pre-s3s5s6-20261215\sies-repo-all.bundle` (`10,635,208` bytes, SHA-256 `f7e7599d98a7a92e69834baada87d6bfd003959887565dd457a33c2811a95fe8`), verified with `git bundle verify` (`16` refs including `b433cdce839ced0c7bffc3bdca2bc37e555c2983`).
- **Workspace Snapshot:** `workspace_snapshot\` (`12,481` files, `3,263,267,736` bytes), including preserved `SIES Timetable Generator_1.3.0_x64-setup.exe` (`61,719,368` bytes, SHA-256 `8088C9524367E20C3C4E6DC4C697BD7F9EC8C30FDEECAC1A1BA5896F4D88F987`).
- **Manifest & Recovery Guide:** `BACKUP_MANIFEST.sha256.tsv` (`12,485` lines: header + `12,484` file hashes, `3,273,906,164` bytes), `RECOVERY_INSTRUCTIONS.md`, `git_state_info.txt`, and `working_tree.diff`.
- **Recovery Commands:**
  - Clone cleanly from bundle: `git clone C:\Users\souri\sies-backups\sies-pre-s3s5s6-20261215\sies-repo-all.bundle restored-sies`
  - Or verify snapshot integrity against `BACKUP_MANIFEST.sha256.tsv` and restore directory state directly.

---

## 3. Evidence-Based Recovery & Mathematical Definitions (S1–S6)

### Why Previous Mappings Conflicted
Investigation across Git history (`c35e91a`, `51bf1bb`, `228cefc`, `b433cdc`), `docs/CONSTRAINTS.md`, `sample-data/sample-constraints.csv`, `config/school-config.yaml`, `ScheduleAnalyticsService`, and UI DTOs (`TimetableHttpServer`, `constraintDefaults.ts`) showed that `c35e91a` (`CONSTRAINTS.md` + `sample-constraints.csv`) established the authoritative institutional specifications for `S3`, `S5`, and `S6`, whereas a later UI refactor (`228cefc`) introduced mismatched DTO titles/weights without solver implementations or backing inputs (e.g., per-teacher preferred arrival/departure windows). Following the evidence hierarchy (institutional specification + domain model + existing analytics + Git history):

| ID | Objective Title | Default Weight | Mathematical Definition & Applicability |
|---|---|---|---|
| **S1** | Even Weekly Subject Distribution | `120` in `school-config.yaml` (`100` class default) | Minimization. For each `(class, subject)` with weekly periods $K$, penalizes daily excess above daily cap $1$ (if $K \le |D|$) or $2$ (if $K > |D|$). |
| **S2** | Non-Consecutive Days for 2-Period Subjects | `90` in `school-config.yaml` (`80` class default) | Minimization. For $K = 2$, penalizes consecutive active day pairs $(d, d+1)$ where the subject meets on both days. |
| **S3** | Spacing Between Repeated Subject Lectures | `50` | Minimization. Orthogonal to S2 (`K = 2` excluded). For `3 <= K < |D|`, computes balanced pigeonhole run bound $L^*(K, |D|) = \lceil K / (|D| - K + 1) \rceil$ and window length $W = L^* + 1$; penalizes each consecutive $W$-day window exceeding $L^*$ lectures (`getS3WindowLength`, `getS3DayThreshold`). For $K > |D|$ with $\text{rem} = K \bmod |D| \in [2, |D|-1]$, applies the same spacing bound to double-lecture days ($\text{dayLoad} \ge \lfloor K/|D| \rfloor + 1$). |
| **S4** | Teacher Daily Workload Balance | `40` | Minimization. Penalizes daily L1 deviation $|\text{dayLoad}_{t,d} - \text{round}(\mu_t)|$ around each teacher's rounded weekly mean load. |
| **S5** | Teacher Idle Gap Minimization | `30` | Minimization. Matches `ScheduleAnalyticsService` `internalIdleGaps` (`span - dLoad`). For teachers with weekly load $L_t \ge 2$ on days with $P_d \ge 3$, penalizes interior unassigned periods strictly between the first active period and last active period of day $d$ (`p_first < p < p_last` where teacher is free). No fabricated per-teacher clock windows are invented. |
| **S6** | Class Academic Variety & Sequencing | `20` | Minimization (`S6_MAX_CONSECUTIVE_HEAVY = 3`, window length `4`). Penalizes every 4-period sliding window within a day where all 4 periods are heavy quantitative/academic (`CORE_ACADEMIC` or `LAB`, excluding configurable `subjects.linguistic` language breaks and `ACTIVITY`/`SPECIAL_CURRICULAR`). |

---

## 4. Implementation & Optimization Architecture

### 4.1 Configurable Linguistic Schema & Migration (`S6`)
- Added `boolean linguistic` to `Subject`, propagated through `AllocationReconciler`, `ManualTimetableModel`, `TimetableHttpServer` (`/api/setup/model` `isLinguistic` and `linguisticSubjects`), and `SchoolSetupView` (`Linguistic Break (S6)` checkbox & badge).
- Added `DEFAULT_LINGUISTIC_SUBJECTS` (`[ENGLISH, MARATHI, HINDI, SANSKRIT]`) and `subjects.linguistic` YAML serialization/migration in `SchoolConfig`: legacy YAML configs missing `subjects.linguistic` automatically default to `[ENGLISH, MARATHI, HINDI, SANSKRIT]` (`isLinguisticSubject`, `isHeavyAcademicSubject`), while explicit custom lists (including empty lists) override cleanly.

### 4.2 Solver & Linearization Optimization (`CpSatTimetableSolver`, `SoftConstraintBuilder`, `HardConstraintBuilder`)
- Added `HardConstraintBuilder.applyHardConstraintsWithTeacherVars(...)` returning shared `isTeaching[t][d][p]` variables for direct reuse in `S4` and `S5`, avoiding redundant teacher-slot summation variables.
- **Pure Linear S5 Reformulation:** Initial integration with `addMaxEquality` (`LinMax`) prefix/suffix maxima generated excessive `kLinMax` expressions and stalled 26-class LNS Phase 2 convergence around `~50,630` penalty. Replacing `LinMax` with pure linear Boolean prefix/suffix OR-chains (`hasBefore`, `hasAfter`, `s5Gap` implied when `hasBefore && hasAfter && !isTeaching[t][d][p]`), sharing `isTeaching`, and caching `s6h` heavy-slot indicators cut total 26-class penalty by ~45% to `~27,890–29,350` within the standard 30s Phase 2 window.
- **Exact Validator, Repair & Analytics Parity:**
  - `AdaptiveRepairSolver` preserves hard-lock/protection dominance hierarchy (`W_MOVE_PROTECTED = 25_000_000`, `W_MOVE_FLEXIBLE = 500_000`, `W_TEACHER_DISRUPTED = 250_000`, `W_TEACHER_DAY_LOAD_DELTA = 200_000`, `W_CLASS_DISRUPTED = 150_000`, `SOFT_OBJECTIVE_SCALE = 25`), folds frozen assignment indicators as constants during local/neighbourhood repair, reports `s3Delta`, `s5Delta`, `s6Delta` in `RepairObjectiveMetrics`, and honors `S1`–`S6` uniformly in `ScheduleEditorService`.
  - `ScheduleValidator` evaluates `S1`–`S6` independently with exact parity (`Math.round(result.objectiveValue()) == val.totalSoftPenalty()`).
  - `ScheduleAnalyticsService` reports `totalS3ClusteredWindows`, `totalS5IdleGaps`, and `totalS6HeavyAcademicRuns`.

### 4.3 Unified Frontend UX & Responsive Fixes
- Removed obsolete `NOT_EVALUATED` gating across `TimetableRulesView`, `softObjectiveState.ts`, `constraintDefaults.ts`, `plainLanguage.ts`, `GenerateTimetableView`, `TimetableStudioView`, `ConflictRepairPanel`, and `SchedulingInsightsPanel`.
- Updated `Scheduling Preferences` tab pill from `{activeSoftCount}/3` to `{activeSoftCount}/6` (`TimetableRulesView.tsx`), fixed 1024px horizontal card/timeline expansion in `rules.css` (`width: 100%; max-width: min(1400px, 100%); min-width: 0`), and scoped `.validation-alert-banner__content > strong` in `views.css` so inline `<strong>` badges render inline.

---

## 5. Files Modified & Added (`45` files in commit `a3f18a4`)

- **Backend Core (`12`):** `Subject.java`, `SchoolConfig.java`, `ManualTimetableModel.java`, `AllocationReconciler.java`, `HardConstraintBuilder.java`, `SoftConstraintBuilder.java`, `CpSatTimetableSolver.java`, `AdaptiveRepairSolver.java`, `ScheduleValidator.java`, `ScheduleEditorService.java`, `ScheduleAnalyticsService.java`, `TimetableHttpServer.java`
- **Backend Tests (`6`):** `RecoveredSoftConstraintsTest.java` *(new)*, `SoftConstraintSystemTest.java`, `SoftObjectiveTransparencyTest.java`, `AdaptiveRepairSolverTest.java`, `ScheduleEditorServiceTest.java`, `HttpServerIntegrationTest.java`
- **Frontend (`15`):** `types.ts`, `constraintDefaults.ts`, `softObjectiveState.ts`, `plainLanguage.ts`, `SchedulingInsightsPanel.tsx`, `ConflictRepairPanel.tsx`, `TimetableRulesView.tsx`, `SchoolSetupView.tsx`, `GenerateTimetableView.tsx`, `TimetableStudioView.tsx`, `SettingsModal.tsx`, `rules.css`, `views.css`, `package.json`, `package-lock.json`
- **Frontend Tests (`1`):** `frontend/tests/plainLanguage.test.mjs`
- **Config, Docs & Packaging (`11`):** `config/school-config.yaml`, `config/school-config.example.yaml`, `docs/CONSTRAINTS.md`, `HARD_AND_SOFT_CONSTRAINTS.md`, `KNOWN_LIMITATIONS_AND_FUTURE_WORK.md`, `pom.xml`, `scripts/prepare_resources.py`, `src-tauri/Cargo.toml`, `src-tauri/Cargo.lock`, `src-tauri/tauri.conf.json`, `src-tauri/src/lib.rs`

---

## 6. Automated Test & Verification Results (v1.4.0)

- **Backend Full Maven Suite (`.\mvnw.cmd clean package`):**
  - **Result:** `BUILD SUCCESS` (`07:38 min`)
  - **Tests:** **`125` run, `0` failures, `0` errors, `0` skipped** across all **20 JUnit suites**, including:
    - `RecoveredSoftConstraintsTest`: **`9/9` passed** (S3/S5/S6 dedicated optimization & non-applicability tests, zero-weight exclusion, invalid weight bounds, legacy YAML & HTTP linguistic persistence, adaptive repair deltas, full 26-class S1–S6 solve with 1:1 `objectiveValue == totalSoftPenalty` parity).
    - `AdaptiveRepairSolverTest`: **`9/9` passed**
    - `SolverPerformanceBenchmarkTest`: **`3/3` passed**
    - `HttpServerIntegrationTest`: **`17/17` passed** (including `apiVersion == "1.4.0"`)
    - `SoftConstraintSystemTest` (`5/5`), `SoftObjectiveTransparencyTest` (`3/3`), `ScheduleValidatorTest` (`4/4`), `ScheduleAnalyticsServiceTest` (`4/4`), `ScheduleEditorServiceTest` (`8/8`), `OptionalHardConstraintToggleTest` (`8/8`), `TeachingPeriodsFlowTest` (`20/20`), `DocumentExporterEndToEndTest` (`8/8`), `ConstraintConfigurationTest` (`7/7`), `ReconciliationTest` (`5/5`), `DynamicStructureSolverTest` (`2/2`), `NormalizationTest` (`2/2`), `EndToEndSolverTest` (`1/1`), `ExcelTimetableExporterTest` (`1/1`), `SolverDiagnosticsServiceTest` (`6/6`), `TimetableServiceTest` (`3/3`).
- **Frontend Verification (post-final CSS fix):**
  - `npx tsc -b`: `0` TypeScript errors.
  - `npm run lint` (`oxlint`): `0` warnings, `0` errors (`35` files, `116` rules).
  - `node --test tests/*.test.mjs`: **`13/13` passed** (`0` failed, `0` skipped).
  - `npm run build` (`vite v8.3.4`): production bundle built in `703 ms`.

---

## 7. Performance Comparison (Pre-Recovery Baseline vs. v1.4.0 S1–S6)

| Benchmark Metric | Baseline (`b433cdc`, `S1+S2+S4`) | v1.4.0 Recovered (`S1`–`S6` Active) | Delta / Notes |
|---|---|---|---|
| **26-Class Model Build (Phase 1 / Phase 2)** | `0.2610 s` / `0.1210 s` | `0.0720 s` / `0.1690 s` | +`0.0480 s` Phase 2 build |
| **26-Class Phase 1 Feasibility Solve** | `5.1260 s` | `4.7760 s` | Normal seed/OS variance |
| **26-Class Phase 2 Optimization Solve** | `30.3580 s` | `30.3890 s` | Bounded within 30s Phase 2 limit |
| **26-Class Total Generation Time** | `35.8830 s` | `35.4220 s` | Parity maintained |
| **26-Class Phase 1 Vars / Total Constraints** | `18,864` / `11,065` | `18,864` (`33,367` Ph.2 vars) / `34,159` | Linearized S3/S5/S6 constraints |
| **26-Class Heap Footprint / Cancel Latency** | `509.52 MB` / `79 ms` | `330.27 MB` / `190 ms` | Well under `<1,000 ms` cancel gate |
| **4-Class Small Total Generation Time** | `3.6730 s` | `15.1820 s` | Bounded by 15s cap as S4/S5/S6 optimize |
| **Repair Latency: Small / Medium / 26-Class** | `417 ms` / `527 ms` / `515 ms` | `686 ms` / `701 ms` / `539 ms` | `+24 ms` on 26-class repair (`LOCAL_REPAIR`) |
| **Repair Cancel Responsiveness Test** | `591 ms` | `733 ms` | `< 1,000 ms` |

---

## 8. Windows Desktop Release & Verification (v1.4.0)

- **Packaged NSIS Installer:** `SIES Timetable Generator_1.4.0_x64-setup.exe` (`61,738,082` bytes / `58.88 MiB`, SHA-256: `C9FCBDD6EF0647B0F592C8AB511B37FE3B4B797FD737DBD4FCB6F9B745DA5AD5`).
- **Preserved Previous Installer:** `SIES Timetable Generator_1.3.0_x64-setup.exe` (`61,719,368` bytes, SHA-256: `8088C9524367E20C3C4E6DC4C697BD7F9EC8C30FDEECAC1A1BA5896F4D88F987`) left intact.
- **Isolated Install & Runtime Verification (`C:\Users\souri\sies-v140-verify\app.exe`, launched from `%TEMP%` with zero dev server):**
  1. `/api/health` returned `apiVersion=1.4.0`, `Google OR-Tools CP-SAT 9.11.4210`, `jvm=25.0.1` (`PID 12996`). Process inspection confirmed execution from `C:\Users\souri\sies-v140-verify\resources\jre\bin\java.exe` running `timetable-generator-1.4.0.jar`.
  2. `/api/constraints` verified all `S1`–`S6` report `IMPLEMENTED_AND_EVALUATED`, `activeInSolver=true`, `hasDefinitionConflict=false`.
  3. `/api/setup/model` confirmed automatic migration of existing pre-1.4.0 `%APPDATA%\com.sies.timetable.desktop\config\school-config.yaml` to `linguisticSubjects: [ENGLISH, MARATHI, HINDI, SANSKRIT]`.
  4. Full 26-class solve completed in `36.944 s`: `hardPassed=True`, `totalSoftPenalty=29290` (`S1=0`, `S2=0`, `S3=6850`, `S4=6880`, `S5=15300`, `S6=260`).
  5. Adaptive repair `VA` swap returned `OPTIMAL` (`LOCAL_REPAIR`, `canApply=True`, `valid=True`), applied cleanly (`rev=2`), and undid cleanly (`rev=3`).
  6. Exports generated cleanly (`timetable.xlsx` `30,512` bytes; `student_timetable.csv` `23,082` bytes).
  7. Graceful window shutdown (`CloseMainWindow`) terminated both `app.exe` and the bundled Java process cleanly (`port8080Listening=False`, `backendJavaRunning=False`).
  8. Silent uninstall (`uninstall.exe /S`) exited cleanly (`exitCode=0`, `appExeRemaining=False`).
- **Live Browser Walkthrough (`http://127.0.0.1:4173` paired with packaged v1.4.0 backend on `127.0.0.1:8080`):** Verified FooterBar/Settings `v1.4.0`, S1–S6 persistence & reload, `Linguistic Break (S6)` setup UI, live generation, Scheduling Insights, Forced Changes repair + undo, CSV export download, `6/6` sub-tab badge fix, and `1024x768` responsive layout with zero horizontal overflow (`body=1024px`, `main=812px`).

---

## 9. Known Limitations

1. **Private JRE 25.0.1 vs. Java 21 Target:** Bytecode is compiled with `<maven.compiler.release>21</maven.compiler.release>`, while `jlink` bundled a `25.0.1` private runtime from the host `C:\Program Files\Java\jdk-25` (JDK 21 was not installed locally).
2. **Quality Index Floor on Full 26-Class Combined S1–S6:** `ScheduleValidator` retains `Math.max(50.0, 100.0 - totalSoftPenalty / 500.0)` for backward compatibility with existing scoring assertions; under all six constraints active on 26 classes, combined penalty (`~28k–29k`) hits the `50.0` floor while raw `totalSoftPenalty` and per-constraint counts track exact improvements.
3. **External Coordinator UAT Pending:** Automated UI/API walkthroughs are complete; live testing by an external school coordinator remains pending.
