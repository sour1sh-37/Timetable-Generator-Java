# Project Structure Guide — SIES Timetable Generator (v1.4.4)

This guide explains the repository layout, where new code and documentation belong, how to run and package the application locally, and which folders are generated and reproducible.

---

## 1. Repository Layout

```text
SIES_Timetable_Generator_Restored/
├── .mvn/                         # Maven Wrapper metadata
├── mvnw, mvnw.cmd                # Maven Wrapper scripts (Java 21)
├── pom.xml                       # Maven backend manifest & dependencies
├── src/
│   ├── main/java/com/sies/timetable/
│   │   ├── config/               # SchoolConfig YAML model & defaults
│   │   ├── exporter/             # Excel, PDF, Student CSV, Teacher CSV exporters
│   │   ├── model/                # Domain models (Schedule, Subject, SynchronizedActivity, etc.)
│   │   ├── parser/               # Spreadsheet/CSV ingestion & normalization
│   │   ├── reconciliation/       # Dual-source demand vs. supply reconciliation
│   │   ├── server/               # Embedded loopback TimetableHttpServer
│   │   ├── service/              # TimetableService, editor, analytics, diagnostics
│   │   ├── solver/               # CP-SAT solver, HardConstraintBuilder, SoftConstraintBuilder, AdaptiveRepairSolver
│   │   ├── ui/                   # Legacy Swing GUI entry/views
│   │   └── validator/            # InputValidator (pre-solve) & ScheduleValidator (independent post-solve)
│   └── test/java/com/sies/timetable/  # JUnit 5 unit, solver, exporter & HTTP API tests
├── frontend/
│   ├── public/                   # Static public assets (favicon.svg)
│   ├── src/                      # React 19 + TypeScript UI (api, components, utils, views, assets)
│   ├── tests/                    # Node test-runner unit tests (*.test.mjs)
│   ├── package.json              # Frontend dependencies & scripts
│   ├── tsconfig*.json            # TypeScript build configuration
│   └── vite.config.ts            # Vite bundler configuration
├── src-tauri/
│   ├── src/                      # Rust Tauri v2 shell, backend daemon lifecycle, Win32 Job Object
│   ├── icons/                    # Multi-platform Tauri app icons
│   ├── Cargo.toml, Cargo.lock    # Rust crate manifest & lockfile
│   └── tauri.conf.json           # Tauri window & NSIS installer configuration
├── config/
│   ├── school-config.yaml        # Active default school configuration (H1–H13, S1–S9, synchronized_activities)
│   └── school-config.example.yaml# Template reference configuration
├── sample-data/                  # Baseline Excel & CSV allotment/constraint sample fixtures
├── scripts/
│   ├── build_desktop.ps1         # Full Windows packaging pipeline (Maven → jlink → Vite → Tauri NSIS)
│   ├── prepare_resources.py      # Builds private JRE and stages JARs/defaults into src-tauri/resources/
│   ├── test_color_math.js        # Theme color math utility check
│   ├── tools/                    # Screenshot capture helper scripts
│   └── presentation/             # Slide generation & export helper scripts (non-runtime)
├── docs/
│   ├── architecture/             # System design, API reference, data flow, engine explanations
│   ├── constraints/              # Hard/soft constraint specs & CP-SAT mathematical formulation
│   ├── development/              # This guide, build/test guide, roadmap, known limitations, handover
│   ├── testing/                  # Test reports, validation reports, runtime verification
│   ├── releases/                 # Release reports (v1.4.2, v1.4.3, v1.4.4, Windows build & exporter reports)
│   ├── history/                  # Archived Phase 1–5 & Master Cycle plans, audits, and implementation logs
│   ├── screenshots/              # Visual documentation screenshots (including v1.4.2/ & release-v1.3/)
│   └── presentation/             # Presentation notes, claim verification, slide previews & images
├── .gitignore                    # Excludes generated build outputs, secrets, and installers
├── PROJECT_STRUCTURE_AUDIT.md    # Pre-cleanup audit, file inventory, and deduplication log
└── README.md                     # Project overview, quick start, and documentation index
```

> **Note:** Maven (`pom.xml`, `src/`, `mvnw*`) intentionally stays at the repository root rather than inside a nested `backend/` directory so Maven Wrapper, IDEs, relative runtime paths (`config/`, `sample-data/`, `output/`), and packaging scripts work without indirection.

---

## 2. Where Things Belong

| Artifact Type | Location |
|---|---|
| Java backend services, API handlers, models, exporters | `src/main/java/com/sies/timetable/` |
| Solver hard constraints (`H1–H13`) | `src/main/java/com/sies/timetable/solver/HardConstraintBuilder.java` |
| Solver soft objectives (`S1–S9`) | `src/main/java/com/sies/timetable/solver/SoftConstraintBuilder.java` |
| Independent pre-solve / post-solve validation | `src/main/java/com/sies/timetable/validator/` |
| Backend JUnit tests | `src/test/java/com/sies/timetable/` |
| React components, views, API client, theme assets | `frontend/src/` (canonical logo: `frontend/src/assets/sies-logo.png`) |
| Frontend unit tests | `frontend/tests/` |
| Tauri Rust shell & installer config | `src-tauri/` |
| School configuration YAML | `config/school-config.yaml` (example template: `config/school-config.example.yaml`) |
| Sample input spreadsheets & test fixtures | `sample-data/` |
| Packaging & staging scripts | `scripts/` (`build_desktop.ps1`, `prepare_resources.py`) |
| Presentation helper scripts | `scripts/presentation/` |
| Architecture, constraints, dev & test docs | `docs/{architecture,constraints,development,testing}/` |
| Release reports | `docs/releases/` |
| Historical phase/audit records | `docs/history/` (see [docs/history/README.md](../history/README.md)) |
| Windows installer deliverables (gitignored) | Repository root (produced by `scripts/build_desktop.ps1`) and `src-tauri/target/release/bundle/nsis/` |

---

## 3. Running Locally

### Backend HTTP Daemon (Terminal 1)
```powershell
.\mvnw.cmd clean compile
.\mvnw.cmd exec:java -Dexec.mainClass="com.sies.timetable.Main" -Dexec.args="--server 8080"
```
Health check: `http://127.0.0.1:8080/api/health`

### Frontend Dev Server (Terminal 2)
```powershell
cd frontend
npm.cmd ci
npm.cmd run dev
```
Open `http://localhost:5173`.

### Running Tests & Checks
```powershell
# Complete Java backend + solver + API suite
.\mvnw.cmd test

# Frontend lint, unit tests, TypeScript check & production build
cd frontend
npm.cmd run lint
node --test tests/*.test.mjs
npm.cmd run build
```

---

## 4. Building the Windows Desktop Installer

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\build_desktop.ps1
```

Pipeline stages:
1. Maven packages `target/timetable-generator-1.4.4.jar` and copies runtime dependencies to `target/lib/`.
2. `scripts/prepare_resources.py` builds a private Java 21 JRE via `jlink` and stages backend JARs, `config/`, and `sample-data/` into `src-tauri/resources/`.
3. `npm.cmd run build` compiles TypeScript and bundles the React frontend into `frontend/dist/`.
4. `npx.cmd @tauri-apps/cli build` compiles the Rust shell and builds the NSIS installer at `src-tauri/target/release/bundle/nsis/`.
5. Copies `SIES Timetable Generator_<version>_x64-setup.exe` and `SIES-Timetable-Generator-<version>-Setup.exe` to the repository root.

---

## 5. Generated Folders (Safe to Regenerate; Never Commit)

All folders below are excluded in `.gitignore` and reproduced automatically by builds:

| Folder / Pattern | Produced By | Safe to Delete for Clean Rebuild? |
|---|---|---|
| `target/` | Maven (`mvnw package` / `test`) | Yes |
| `output/` | Solver exports (`xlsx`, `csv`, `pdf`) | Yes (re-generated on solve/export) |
| `frontend/node_modules/` | `npm ci` | Yes |
| `frontend/dist/` | `npm run build` | Yes |
| `src-tauri/target/` | Cargo / Tauri build | Yes |
| `src-tauri/resources/` | `python scripts/prepare_resources.py` | Yes |
| `*-setup.exe`, `*.exe`, `*.msi` | `scripts/build_desktop.ps1` | **No — preserve release installers unless explicitly approved** |

> Never delete user data in `%APPDATA%\com.sies.timetable.desktop\` or historical release backups/installers.
