# SIES Timetable Generator (v1.4.5)

A local Windows desktop school timetable optimization and management application built for **SIES High School & Junior College**.

It pairs an authoritative **Java 21 + Google OR-Tools CP-SAT** scheduling engine with a **React 19 + TypeScript + Vite** interface inside a **Tauri v2** native desktop shell, running 100% offline with a private bundled JRE.

---

## Key Capabilities (v1.4.5)

- **Hard Scheduling Constraints (`H1–H13`)**:
  - Core structural invariants (`H3` class slot coverage, `H4` teacher single-booking, `H9` exact allotment fulfillment — mandatory/locked).
  - Configurable institutional rules (`H1` class teacher Period 1, `H2` max continuous lectures, `H5` computer lab exclusivity, `H6` prohibited P.E. period, `H7` no P.E. after recess, `H8` daily activity cap, `H10` P.E./Computer recess split, `H11` repeated daily lectures separated by recess).
  - **`H12` Exact Daily Theory Subject Distribution** (*new in v1.4.4*): per division & regular theory subject (`1–5/wk → max 1/day`, `6+/wk → max 2/day`; practical/lab blocks and synchronized activities exempt).
  - **`H13` Standard-Wide Synchronized Activities** (*new in v1.4.4*): reusable configurable activities (e.g., Scouts & Guides) scheduled simultaneously across participating divisions via a shared CP-SAT decision variable, blocking theory/practical overlaps, respecting recess, optional shared/per-division instructors, and facility exclusivity.
- **Soft Optimization Objectives (`S1–S9`)**: Subject spread (`S1`), 2-period spacing (`S2`), multi-day clustering (`S3`), teacher daily balance (`S4`), teacher idle gaps (`S5`), heavy academic sequencing (`S6`, with optional `HARD` mode for `S7` consecutive same-subject regular periods), configurable language distribution (`S8`), and weekly subject coverage (`S9`).
- **Interactive Studio & Adaptive Repair**: Visual weekly class/teacher grids, grouped rule verification, explicit **Move (`A → Free`)** vs **Swap (`A ↔ B`)** editing with undo/redo, slot protection levels (`HARD_LOCK`, `PROTECTED`, `FLEXIBLE`), single-division edit locks on synchronized activity slots, and hybrid CP-SAT conflict repair featuring `DIRECT_CONFLICT_CLASSES`, lean wide-scope objectives, honest `TIMEOUT` vs `INFEASIBLE` reporting, and accurate untouched-baseline conflict counts.
- **Faculty Allocation-Linked Synchronized Activities (`H13`)**: Searchable dropdown backed directly by Faculty Allocation — reuses existing subjects, teachers, and weekly allocations with live reconciliation checks and zero double-counting.
- **Aligned `H11`/`H12` Recess & Daily Distribution Capacity**: Exact per-day capacity breakdowns (`recessDays × 2 + nonRecessDays × 1`) allowing valid 7- and 8-period theory allocations whenever recess capacity exists.
- **Production Exports**: Formatted Excel workbooks (`.xlsx`), individual class PDFs (`.pdf`), Student CSV, and Teacher CSV — all preserving synchronized activities.
- **Custom Theme System**: Full-spectrum color picker with Light, Dark, and System display modes.

---

## Quick Start

### End Users (Windows 10/11 x64)
Run `SIES-Timetable-Generator-1.4.5-Setup.exe` (or `SIES Timetable Generator_1.4.5_x64-setup.exe`). Installs per-user with bundled Java 21 runtime and native OR-Tools DLLs; user configuration and exports persist in `%APPDATA%\com.sies.timetable.desktop\`.

### Developers
```powershell
# Run complete backend test suite (24 classes, 150 tests)
.\mvnw.cmd test

# Frontend lint, unit tests, TypeScript check & production build
cd frontend
npm.cmd ci
npm.cmd run lint
node --test tests/*.test.mjs
npm.cmd run build
cd ..

# Build Windows NSIS desktop installer
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\build_desktop.ps1
```

For local dev server commands and detailed folder responsibilities, see **[docs/development/PROJECT_STRUCTURE_GUIDE.md](docs/development/PROJECT_STRUCTURE_GUIDE.md)**.

---

## Documentation Index

| Category | Entry Points |
|---|---|
| **Project Structure & Cleanup** | [PROJECT_STRUCTURE_GUIDE.md](docs/development/PROJECT_STRUCTURE_GUIDE.md) • [PROJECT_STRUCTURE_AUDIT.md](PROJECT_STRUCTURE_AUDIT.md) |
| **Current & Past Releases** | [V1.4.5_RELEASE_REPORT.md](docs/releases/V1.4.5_RELEASE_REPORT.md) • [V1.4.4_RELEASE_REPORT.md](docs/releases/V1.4.4_RELEASE_REPORT.md) • [V1.4.3_RELEASE_REPORT.md](docs/releases/V1.4.3_RELEASE_REPORT.md) • [V1.4.2_RELEASE_REPORT.md](docs/releases/V1.4.2_RELEASE_REPORT.md) • [WINDOWS_RELEASE_BUILD_REPORT.md](docs/releases/WINDOWS_RELEASE_BUILD_REPORT.md) |
| **Architecture & API** | [SYSTEM_ARCHITECTURE.md](docs/architecture/SYSTEM_ARCHITECTURE.md) • [API_REFERENCE.md](docs/architecture/API_REFERENCE.md) • [FRONTEND_BACKEND_DATA_FLOW.md](docs/architecture/FRONTEND_BACKEND_DATA_FLOW.md) • [SCHEDULING_ENGINE_EXPLAINED.md](docs/architecture/SCHEDULING_ENGINE_EXPLAINED.md) • [ADAPTIVE_REPAIR_EXPLAINED.md](docs/architecture/ADAPTIVE_REPAIR_EXPLAINED.md) |
| **Scheduling Constraints** | [HARD_AND_SOFT_CONSTRAINTS.md](docs/constraints/HARD_AND_SOFT_CONSTRAINTS.md) • [CP_SAT_MODEL_EXPLAINED.md](docs/constraints/CP_SAT_MODEL_EXPLAINED.md) • [CONSTRAINTS.md](docs/constraints/CONSTRAINTS.md) |
| **Development & Ops** | [TESTING_AND_BUILD_GUIDE.md](docs/development/TESTING_AND_BUILD_GUIDE.md) • [DEVELOPER_HANDOVER.md](docs/development/DEVELOPER_HANDOVER.md) • [KNOWN_LIMITATIONS_AND_FUTURE_WORK.md](docs/development/KNOWN_LIMITATIONS_AND_FUTURE_WORK.md) • [IMPLEMENTATION_ROADMAP.md](docs/development/IMPLEMENTATION_ROADMAP.md) |
| **Testing & Verification** | [docs/testing/](docs/testing/) |
| **Historical Phase Logs** | [docs/history/README.md](docs/history/README.md) |
| **Screenshots & Slides** | [docs/screenshots/](docs/screenshots/) • [docs/presentation/](docs/presentation/) |

---

## Core Tech Stack & Licensing

| Component | License | Role |
|---|---|---|
| Google OR-Tools CP-SAT (`9.11.4210`) | Apache 2.0 | Constraint satisfaction & optimization |
| Apache POI (`5.2.5`) / OpenPDF (`1.3.39`) | Apache 2.0 / LGPL-MPL | Excel & PDF generation |
| Jackson / SnakeYAML / FlatLaf | Apache 2.0 | JSON API, YAML config, legacy Swing UI |
| Tauri v2 (Rust + WebView2) | Apache 2.0 / MIT | Windows desktop shell & NSIS installer |
| React 19 + TypeScript + Vite | MIT | Frontend UI |
| Lucide Icons | ISC | Iconography |
