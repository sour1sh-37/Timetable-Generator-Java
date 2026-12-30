# SIES TIMETABLE GENERATOR — MASTER CYCLE RELIABILITY AUDIT & REPORT

**Cycle Phase:** Phase 4 — Full Application Reliability Audit & Fixes  
**Repository State:** Branch `adaptive_scheduling_conflict_repair`  

---

## 1. End-to-End Reliability Audit & Fixes Implemented

### 1.1 Atomic & Synchronized YAML Persistence (`ManualTimetableModel.java`)
- **Defect Found:** `persistScheduleToConfigFile(File)` opened an unsynchronized `FileWriter` directly against `config/school-config.yaml` with the JVM default charset. Concurrent HTTP handler calls (`ConstraintsHandler`, `SetupModelHandler`, `SetupResetHandler`) or a mid-write crash could interleave or truncate `school-config.yaml`.
- **Fix Implemented:**
  - Marked `persistScheduleToConfigFile(File)` `synchronized`.
  - Switched to explicit UTF-8 `BufferedWriter` writing to a sibling temporary file (`Files.createTempFile`), followed by `Files.move(..., REPLACE_EXISTING, ATOMIC_MOVE)` with `AtomicMoveNotSupportedException` fallback and `finally { Files.deleteIfExists(tmpPath); }`.

### 1.2 HTTP Payload Type Safety & Model Synchronization (`TimetableHttpServer.java`, `TimetableService.java`)
- **Defect Found:**
  - `ConstraintsHandler` and `SetupModelHandler` cast `((Number) val).intValue()`, causing `ClassCastException` / `NullPointerException` when payloads contained `null`, strings (`"abc"`), or non-integer values — caught by `Exception` and returned as HTTP `500 Internal Server Error` instead of `400 Bad Request`.
  - `ConstraintsHandler`, `SetupModelHandler`, `SetupResetHandler`, `SetupValidateHandler`, and `SolveStartHandler` accessed mutable `activeModel` collections across virtual HTTP threads without monitor synchronization.
  - `SolveStartHandler` workspace mode loaded `"config/school-config.yaml"` from CWD rather than preferring the active desktop `activeConfigFile`.
- **Fix Implemented:**
  - Added `TimetableHttpServer.requireInt(Object, String)` throwing `IllegalArgumentException` (mapped to HTTP `400 Bad Request`).
  - Added `synchronized (activeModel)` across setup/constraint handlers and across `TimetableService.generate(ManualTimetableModel, ...)` pre-solve Steps 1–3 (`validate`, `buildSchoolConfig`, `toReconciliationResult`), leaving long-running CP-SAT solving outside the lock.
  - Updated workspace mode in `SolveStartHandler` to check `activeConfigFile` before falling back to relative `"config/school-config.yaml"`.
- **Verification:** Extended `HttpServerIntegrationTest` confirming HTTP `400` responses on `"weight": "abc"`, `"weight": null`, and `"startStandard": "five"` (17/17 tests pass).

### 1.3 Setup Allocation Filter Reset Bug (`frontend/src/views/SchoolSetupView.tsx`)
- **Defect Found:** `loadSetupModel` listed `allocClassFilter` in its `useCallback` dependency array (`[client, allocClassFilter]`). Whenever an administrator changed the class filter dropdown in Weekly Allocations (`setAllocClassFilter`), `useEffect` recreated and re-ran `loadSetupModel()`, reloading server state and discarding unsaved form edits.
- **Fix Implemented:** Removed `allocClassFilter` from `loadSetupModel`'s dependency array and initialized via functional updater `setAllocClassFilter((prev) => prev || res.model.classes[0])`.

### 1.4 Tauri Dynamic Port Handover & Settings Sync (`src-tauri/src/lib.rs`, `frontend/src/views/SettingsModal.tsx`)
- **Defect Found:**
  - `lib.rs` injected `window.__SIES_BACKEND_URL__` using the pre-start local `port` variable (`8080`) even if `app_state.do_start()` shifted to a fallback ephemeral port (`bound_port`).
  - `SettingsModal.tsx` initialized `urlInput` from initial `currentBaseUrl` state without refreshing when opened after a Tauri port resolution update.
- **Fix Implemented:**
  - `lib.rs` now reads `*app.state::<AppState>().bound_port.lock().unwrap()` after `do_start()`.
  - `SettingsModal.tsx` refreshes `urlInput` cleanly to `currentBaseUrl` when opened and resets shutdown confirmation state cleanly.

### 1.5 Silent Constraint Auto-Sync Failure & Polling Storms (`TimetableRulesView.tsx`, `SchoolSetupView.tsx`, `GenerateTimetableView.tsx`, `CommandCenterView.tsx`)
- **Defect Found:**
  - Background constraint auto-sync (`queueConstraintSync`) only logged `console.warn` on API failure, giving administrators zero feedback while UI toggles looked saved.
  - `GenerateTimetableView` and `CommandCenterView` kept re-fetching `/api/schedule/summary` and `/api/solve/diagnostics` every 7–8 seconds after completion/failure.
- **Fix Implemented:**
  - Auto-sync failures now mark `isDirty = true` and show an explicit error alert instructing the administrator to click Save/Retry; successful sync clears transient sync errors.
  - Polling intervals now run continuously only while `status === 'RUNNING'` or while initial status is unresolved (`null`).

---

## 2. Export & Recovery Reliability

- **Export Synchronization:** Applied Studio swaps, adaptive repairs, and Undo/Redo edits synchronize background CSV/Excel/PDF exports (`exportStatus` revision tracking + manual `Sync Exports Now`).
- **Failed Edit / Repair Recovery:** Rejected or failed repairs (`409` stale revision, `INFEASIBLE`, `CANCELLED`, validation failure) leave active `Schedule` and revision state unmodified; stale conflicts surface inline error notices and refresh latest state without blocking native `alert()` dialogs (`TimetableStudioView.tsx`).
