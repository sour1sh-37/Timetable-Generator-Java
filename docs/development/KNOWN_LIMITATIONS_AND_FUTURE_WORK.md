# Known Limitations & Future Work

This document records verified boundaries, intentionally deferred work, and environment limitations as of version `1.4.0`.

---

## 1. Soft Constraints (`S1`–`S6`) Resolution & Modeling Boundaries (Resolved in v1.4.0)
- **Resolved Status:** Soft objectives `S3` (Repeated Subject Lecture Spacing), `S5` (Teacher Internal Idle Gap Minimization), and `S6` (Class Academic Variety & Sequencing) were recovered from institutional documentation (`docs/CONSTRAINTS.md`, `sample-constraints.csv`), domain analytics (`ScheduleAnalyticsService`), and configurable YAML schema (`subjects.linguistic`), and are **active and evaluated** alongside `S1`, `S2`, and `S4` in v1.4.0.
- **Data-Model Boundaries:** `S5` minimizes interior idle periods strictly between a teacher's first and last active class on each day rather than unprovided per-teacher preferred start/end clock windows. `S6` treats `CORE_ACADEMIC` and `LAB` subjects outside `subjects.linguistic` (`[ENGLISH, MARATHI, HINDI, SANSKRIT]` by default, configurable via UI/API/YAML) as heavy academic subjects.
- **Quality Index Display Scale:** `ScheduleValidator` computes `overallQualityIndex = Math.max(50.0, 100.0 - totalSoftPenalty / 500.0)` (capped at `[50.0, 100.0]`). With all six objectives `S1`–`S6` enabled on the full 26-class school dataset (~28k–29k combined penalty units, dominated by unavoidable S5/S4/S3 tradeoffs against H1–H10), the legacy `/ 500.0` formula saturates at the `50.0` floor, while raw `totalSoftPenalty` and per-constraint breakdowns track exact improvements.

---

## 2. Runtime Verification on JDK 25 vs. Target Java 21
- **Current Environment:** Maven compiles strictly with `<maven.compiler.release>21</maven.compiler.release>`, ensuring Java 21 bytecode compatibility. However, this machine provides **Oracle JDK 25.0.1** (`C:\Program Files\Java\jdk-25`) and no local JDK 21 binary; `jlink` inside `prepare_resources.py` therefore packages a JDK 25.0.1 private runtime (`java version "25.0.1" 2025-10-21 LTS`).
- **Implication:** Execution on a clean JDK 21 JRE has not been directly run in this environment (bytecode compatibility only). Run final certification on an Eclipse Temurin / Oracle JDK 21 installation if institutional policy mandates an LTS JDK 21 binary.

---

## 3. Pending External Non-Technical Human Testing
- UI usability walkthroughs and viewport responsiveness tests (`1366×800`, `1024×768`) were verified programmatically and via live browser automation on the running v1.4.0 application, alongside full E2E API/lifecycle verification of the installed Windows desktop binary. Structured end-user acceptance testing by an external non-technical school coordinator remains **pending** (see test script in `MASTER_CYCLE_USABILITY_REPORT.md`).

---

## 4. Intentional Monolithic Files & Single-Instance State
- **Single-User Local Desktop Model:** `TimetableHttpServer` maintains one active `ManualTimetableModel` and one `ScheduleEditorService` session per process. It is intentionally designed for single-coordinator offline desktop workflows rather than multi-tenant simultaneous network editing.
- **Large Single-File Modules:** `TimetableHttpServer.java` (~2,970 lines) and `SchoolSetupView.tsx` (~3,560 lines) aggregate handlers and tab panels in single modules. Modular decomposition into domain-specific route controllers/sub-components is a safe future cleanup candidate.
- **Unsaved Client Edits Across Browser Refresh:** Draft edits inside `SchoolSetupView` live in React state until explicitly synced/saved to the backend API (switching allocation class filters now preserves unsaved edits locally).
