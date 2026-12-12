# Known Limitations & Future Work

This document records verified boundaries, intentionally deferred work, and environment limitations as of version `1.3.0`.

---

## 1. Unimplemented Soft Constraints (`S3`, `S5`, `S6`)
- **Current Status:** `NOT_EVALUATED` / `NOT_IMPLEMENTED`, solver weight fixed at `0`, configuration sliders disabled.
- **Reason:** Conflicting specifications exist between institutional docs (`docs/CONSTRAINTS.md`, `sample-constraints.csv`) and legacy UI DTO names (`TimetableHttpServer.java`), and required school inputs (per-teacher preferred time windows, clear language-vs-heavy-academic rules for S6) do not exist in the input spreadsheet schema.
- **Future Resolution Path:** Once school leadership ratifies exact mathematical definitions and any required input columns, implement corresponding terms cleanly inside `SoftConstraintBuilder`, `ScheduleValidator`, `AdaptiveRepairSolver`, and `softObjectiveState.ts` using full objective-parity regression tests.

---

## 2. Runtime Verification on JDK 25 vs. Target Java 21
- **Current Environment:** Maven compiles strictly with `<maven.compiler.release>21</maven.compiler.release>`, ensuring Java 21 bytecode compatibility. However, this machine provides **Oracle JDK 25.0.1** (`C:\Program Files\Java\jdk-25`) and no local JDK 21 binary; `jlink` inside `prepare_resources.py` therefore packages a JDK 25 private runtime.
- **Implication:** Execution on a clean JDK 21 JRE has not been directly run in this environment (bytecode compatibility only). Run final certification on an Eclipse Temurin / Oracle JDK 21 installation if institutional policy mandates an LTS JDK 21 binary.

---

## 3. Pending External Non-Technical Human Testing
- UI usability walkthroughs and viewport responsiveness tests (`1366×800`, `1150×740`, `1024×768`) were verified programmatically and via live browser automation on the running application. Structured end-user acceptance testing by a non-technical school coordinator remains **pending** external human scheduling sessions (see test script in `MASTER_CYCLE_USABILITY_REPORT.md`).

---

## 4. Intentional Monolithic Files & Single-Instance State
- **Single-User Local Desktop Model:** `TimetableHttpServer` maintains one active `ManualTimetableModel` and one `ScheduleEditorService` session per process. It is intentionally designed for single-coordinator offline desktop workflows rather than multi-tenant simultaneous network editing.
- **Large Single-File Modules:** `TimetableHttpServer.java` (~2,970 lines) and `SchoolSetupView.tsx` (~3,560 lines) aggregate handlers and tab panels in single modules. Modular decomposition into domain-specific route controllers/sub-components is a safe future cleanup candidate.
- **Unsaved Client Edits Across Browser Refresh:** Draft edits inside `SchoolSetupView` live in React state until explicitly synced/saved to the backend API (switching allocation class filters now preserves unsaved edits locally).
