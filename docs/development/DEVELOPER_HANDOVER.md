# SIES Timetable Generator — Developer Handover Guide

**Application:** SIES High School & Junior College — Academic Timetable Generator  
**Version:** `1.3.0`  
**Branch:** `adaptive_scheduling_conflict_repair`  
**Architecture:** Local-first, offline Windows desktop application (React + TypeScript + Vite frontend, Java 21 backend API on `127.0.0.1`, Google OR-Tools CP-SAT engine, Tauri v2 desktop wrapper)

---

## 1. Welcome & Mental Model

This application generates, validates, inspects, repairs, and exports school-wide weekly timetables for SIES High School & Junior College (by default Standards 5–10 across 26 class divisions, ~35 faculty members, and 1,248 weekly slots in full preset mode, or custom structures configured in School Setup).

There are **zero cloud dependencies, zero external databases, and zero external APIs**. Everything executes locally:
1. **React Frontend (`frontend/`):** Runs either inside the Tauri WebView (`tauri.conf.json`) or via Vite dev/preview during development. Talks to Java over loopback HTTP (`127.0.0.1:8080`, or an ephemeral fallback port assigned by Tauri if `8080` is busy).
2. **Java Backend (`src/main/java/com/sies/timetable/`):** Embedded `com.sun.net.httpserver.HttpServer` backed by Java 21 virtual threads (`TimetableHttpServer`). Holds the authoritative in-memory `ManualTimetableModel` and `ScheduleEditorService` state and persists bell schedule + constraint configurations atomically to `config/school-config.yaml`.
3. **OR-Tools CP-SAT Solver (`solver/`):** Runs both full 2-phase timetable generation (`CpSatTimetableSolver`) and 3-tier hybrid conflict repair (`AdaptiveRepairSolver`).
4. **Independent Validator & Exporters (`validator/`, `exporter/`):** Independently re-verifies every candidate and active schedule against hard constraints (`H1`–`H10`) and soft objectives (`S1`, `S2`, `S4`), and exports Excel (`.xlsx`), per-class PDFs (`.pdf`), and Student/Teacher CSVs.

---

## 2. Repository Map

| Directory / File | Purpose |
|---|---|
| `src/main/java/com/sies/timetable/Main.java` | Backend CLI / daemon entrypoint (`--server --port <N>`, `--cli <yaml>`) |
| `src/main/java/com/sies/timetable/config/SchoolConfig.java` | YAML loader (`school-config.yaml`), bell schedule computation, constraint toggles & weights |
| `src/main/java/com/sies/timetable/model/` | Core domain records/classes (`Day`, `Period`, `TimeSlot`, `Subject`, `Teacher`, `SchoolClass`, `TeachingAllocation`, `Schedule`, `ManualTimetableModel`) |
| `src/main/java/com/sies/timetable/parser/` | Excel/CSV parsers (`StandardwiseParser`, `TeacherwiseParser`, `ClassTeacherListParser`, `ConstraintsCsvParser`, `NormalizationDictionary`) |
| `src/main/java/com/sies/timetable/reconciliation/AllocationReconciler.java` | Reconciles class/subject/teacher allotments into atomic `TeachingAllocation` lists |
| `src/main/java/com/sies/timetable/validator/` | `InputValidator` (pre-solve) & `ScheduleValidator` (post-solve independent check) |
| `src/main/java/com/sies/timetable/solver/` | `HardConstraintBuilder`, `SoftConstraintBuilder`, `CpSatTimetableSolver`, `AdaptiveRepairSolver` |
| `src/main/java/com/sies/timetable/service/` | `TimetableService`, `ScheduleEditorService`, `ScheduleAnalyticsService`, `SolverDiagnosticsService` |
| `src/main/java/com/sies/timetable/exporter/` | `ExcelTimetableExporter`, `PdfTimetableExporter`, `StudentTimetableCsvExporter`, `TeacherTimetableCsvExporter`, `IntermediateDataExporter` |
| `src/main/java/com/sies/timetable/server/TimetableHttpServer.java` | 34 loopback HTTP endpoints (`127.0.0.1`) |
| `src/test/java/com/sies/timetable/` | 19 JUnit 5 test suites (118 unit, solver, objective parity, repair, API, exporter & benchmark tests) |
| `frontend/src/` | React 19 + TypeScript 6 + Vite 8 application (one unified interface; zero mode toggles) |
| `frontend/tests/` | Node unit tests (`plainLanguage.test.mjs`, `studioUtils.test.mjs`) |
| `src-tauri/` | Rust Tauri v2 desktop wrapper (`src/lib.rs`, `tauri.conf.json`, bundled private JRE + JAR + config resources) |
| `scripts/` | Build automation (`build_desktop.ps1`, `prepare_resources.py`) |
| `config/` | Default institutional config (`school-config.yaml`) and example template |
| `sample-data/` | Sample Excel allotments and `sample-constraints.csv` |

---

## 3. Essential Commands for Everyday Work

| Task | Command |
|---|---|
| Run all backend tests | `$env:JAVA_HOME='C:\Program Files\Java\jdk-25'; .\mvnw.cmd test` |
| Run a single Java test suite | `.\mvnw.cmd test "-Dtest=AdaptiveRepairSolverTest"` |
| Package backend JAR + `target/lib/` | `.\mvnw.cmd clean package` |
| Start Java HTTP server locally | `java --enable-native-access=ALL-UNNAMED -cp "target/timetable-generator-1.3.0.jar;target/lib/*" com.sies.timetable.Main --server --port 8080` |
| Frontend typecheck, lint & tests | `cd frontend; npx tsc -b; npm run lint; node --test tests/*.test.mjs` |
| Frontend dev server | `cd frontend; npm run dev` |
| Full Windows NSIS desktop installer | `powershell -ExecutionPolicy Bypass -File scripts\build_desktop.ps1` |

---

## 4. Reading Order for Deep Mastery

1. [`SYSTEM_ARCHITECTURE.md`](SYSTEM_ARCHITECTURE.md) — Runtime topology, process ownership, startup & shutdown lifecycle.
2. [`SCHEDULING_ENGINE_EXPLAINED.md`](SCHEDULING_ENGINE_EXPLAINED.md) — Two-phase generation pipeline, failure diagnostics, and cancellation.
3. [`CP_SAT_MODEL_EXPLAINED.md`](CP_SAT_MODEL_EXPLAINED.md) — Exact decision variables (`x[c][d][p][a]`), constraints, and objective construction.
4. [`HARD_AND_SOFT_CONSTRAINTS.md`](HARD_AND_SOFT_CONSTRAINTS.md) — `H1`–`H10` invariants, `S1`/`S2`/`S4` math, and `S3`/`S5`/`S6` `NOT_EVALUATED` rationale.
5. [`ADAPTIVE_REPAIR_EXPLAINED.md`](ADAPTIVE_REPAIR_EXPLAINED.md) — 3-strategy repair escalation, protection levels, conflict classification, and transactional edits.
6. [`FRONTEND_BACKEND_DATA_FLOW.md`](FRONTEND_BACKEND_DATA_FLOW.md) — Unified React UX, revision checks, YAML atomic persistence, and export sync.
7. [`API_REFERENCE.md`](API_REFERENCE.md) — Complete HTTP endpoint table (`127.0.0.1`).
8. [`TESTING_AND_BUILD_GUIDE.md`](TESTING_AND_BUILD_GUIDE.md) & [`KNOWN_LIMITATIONS_AND_FUTURE_WORK.md`](KNOWN_LIMITATIONS_AND_FUTURE_WORK.md).
