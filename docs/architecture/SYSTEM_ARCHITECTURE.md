# SIES Timetable Generator — System Architecture

## 1. High-Level Topology

The system operates as a two-process local desktop application inside an isolated loopback trust boundary:

```
┌─────────────────────────────────────────────────────────────────────────┐
│ Tauri Desktop Shell (Windows x64, src-tauri/src/lib.rs)                 │
│  ├─ Initializes AppData dirs (config/, sample-data/, output/)           │
│  ├─ Selects port (8080 or dynamic ephemeral port via find_available_port) │
│  ├─ Spawns private JRE JVM with java.exe + OR-Tools native DLLs         │
│  ├─ Injects window.__SIES_BACKEND_URL__ with actual bound port          │
│  └─ Sends POST /api/admin/shutdown on WebView exit                      │
└───────────────────────────────┬─────────────────────────────────────────┘
                                │ Loopback HTTP + JSON (127.0.0.1 only)
┌───────────────────────────────▼─────────────────────────────────────────┐
│ Java Backend Service (TimetableHttpServer)                              │
│  ├─ JDK 21 Virtual Threads executor (one virtual thread per request)    │
│  ├─ ManualTimetableModel (synchronized active config + YAML persistence) │
│  ├─ TimetableService (pipeline orchestrator & batch export generator)   │
│  ├─ ScheduleEditorService (revision history, protections, Smart Assist) │
│  ├─ Google OR-Tools CP-SAT (full solver & AdaptiveRepairSolver)         │
│  └─ Independent ScheduleValidator + Analytics + Exporters               │
└─────────────────────────────────────────────────────────────────────────┘
```

---

## 2. Backend Module Layers

1. **Configuration & Model (`config/`, `model/`)**
   - `SchoolConfig` parses YAML configuration (`days`, per-day periods, recess overrides, period timings, `H1`–`H10` flags & parameters, `S1`–`S6` weights/enabled flags, solver thread/time limits).
   - `ManualTimetableModel` serves as the live editable model behind the Setup & Rules endpoints. Its `persistScheduleToConfigFile(File)` writes UTF-8 atomically via a sibling temporary file (`ATOMIC_MOVE` with `REPLACE_EXISTING` fallback) while preserving non-managed keys in `school-config.yaml`.

2. **Reconciliation & Pre-Solve Validation (`parser/`, `reconciliation/`, `validator/`)**
   - `AllocationReconciler.reconcile(...)` builds canonical `SchoolClass`, `Subject`, `Teacher`, `TeachingAllocation`, and `ClassTeacherMapping` entities from either parsed Excel sheets (`workspace` mode) or `ManualTimetableModel` (`preset` mode).
   - `InputValidator` verifies feasibility capacity (`totalAvailablePeriods >= weeklyRequiredPeriods`), teacher capacities, lab limits, and allocation integrity before handing off to CP-SAT.

3. **Solver Layer (`solver/`)**
   - `CpSatTimetableSolver`: Two-phase CP-SAT generation with interruptible search cancellation and Phase-1 assumption-literal infeasibility extraction.
   - `AdaptiveRepairSolver`: Hybrid 3-tier conflict repair over frozen vs. unlocked `SlotKey` subsets.

4. **Service & HTTP Layer (`service/`, `server/`)**
   - `TimetableService`: Executes both full generation (`generate(FolderDetectionResult, ...)` and `generate(ManualTimetableModel, ...)`).
   - `ScheduleEditorService`: Owns the active `GenerationResult`, monotonically increasing `revision`, undo/redo snapshots, `Map<SlotKey, ProtectionLevel>`, pending repair proposals, Smart Replacement suggestions, and background export synchronization.
   - `TimetableHttpServer`: Binds strictly to `127.0.0.1`, enables CORS headers for local Vite/Tauri origins, enforces strict type coercion via `requireInt(...)`, and exposes 34 endpoints.

---

## 3. Frontend Architecture (`frontend/src/`)

- **Entry & Shell (`App.tsx`, `components/layout/`)**:
  - `App.tsx` resolves backend URL (`__SIES_BACKEND_URL__` / Tauri IPC `get_backend_url()` > stored manual URL > `http://127.0.0.1:8080`).
  - `AppShell` renders `TopNavigation` (status pill, light/dark toggle, custom accent picker, manual sync, settings modal trigger), `Sidebar` (single unified navigation tree), and `FooterBar` (`v1.3.0`).
- **Lazy-Loaded Functional Views (`views/`)**:
  - `CommandCenterView`: Overview cards, workspace readiness, quick actions, Excel/PDF exports.
  - `SchoolSetupView`: Standards/divisions, subjects, faculty, weekly class allocations (filtering preserves unsaved state).
  - `TimetableRulesView`: Bell timings, mandatory rules `H1`–`H10`, scheduling preferences `S1`–`S6` (`Active` / `Inactive` / `Not Evaluated`).
  - `GenerateTimetableView`: 4-step readiness audit, stale-schedule notice, live solver progress bar, failure diagnostics, quality metrics.
  - `TimetableStudioView`: Class/Faculty matrices, Rule Verification tab, `SchedulingInsightsPanel`, Smart Editor, Slot Protections, `ConflictRepairPanel`, Undo/Redo, Excel/PDF/CSV exports.

---

## 4. Packaging & Native Dependencies

- **Private Java Runtime:** `scripts/prepare_resources.py` invokes `jlink` to produce `src-tauri/resources/jre` containing `java.base`, `java.desktop`, `java.logging`, `java.management`, `java.naming`, `java.xml`, `java.sql`, `jdk.unsupported`, `jdk.crypto.ec`, `jdk.httpserver`, `jdk.zipfs`.
- **Native Libraries:** `ortools-java` (`9.11.4210`) extracts platform C++ CP-SAT natives automatically at runtime; non-Windows OR-Tools platform JARs (`ortools-linux-*`, `ortools-darwin-*`) are pruned during desktop bundling in `prepare_resources.py` to slim the NSIS installer.
- **Writable User Directory:** On Windows (`src-tauri/src/lib.rs`), packaged installers run read-only under Program Files / LocalAppData bundle directories, while user configs, sample workbooks, and `output/` exports copy/write cleanly to Tauri's `app_data_dir()`.
