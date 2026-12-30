# Frontend ↔ Backend Data Flow & Lifecycle

## 1. Discovery & Endpoint Resolution (`App.tsx` + `src-tauri/src/lib.rs`)

1. On Windows desktop startup (`src-tauri/src/lib.rs`), Rust runs `app_state.do_start()` (checking `8080`, shifting to an ephemeral port if busy and saving `*app_state.bound_port.lock().unwrap()`), spawns bundled Java with `--server --port=<actual_port>`, polls `GET /api/health` up to 25 seconds, and injects `window.__SIES_BACKEND_URL__ = 'http://127.0.0.1:<actual_port>'` into the WebView.
2. In React (`App.tsx`), `useState` reads `window.__SIES_BACKEND_URL__` first, falling back to `localStorage.sies_api_base_url` or `DEFAULT_API_BASE_URL` (`http://127.0.0.1:8080`). On mount inside Tauri (`'__TAURI_INTERNALS__' in window`), `invoke('get_backend_url')` authoritatively syncs the active port.
3. All API traffic routes through `TimetableApiClient` (`frontend/src/api/client.ts`), raising structured `ApiError(message, statusCode, payload)`.

---

## 2. Configuration & Persistence Flow

1. **Setup / Rules Edits (`SchoolSetupView.tsx`, `TimetableRulesView.tsx`):**
   - Changes to active rules (`H1`–`H10`, `S1`–`S6`) enqueue serialized updates via `queueConstraintSync()` -> `POST /api/constraints`.
   - Switching allocation class filters (`allocClassFilter`) is purely client-side and never reloads or discards unsaved setup edits.
   - If auto-sync fails (network/validation error), `isDirty` stays `true` and an inline error banner alerts the administrator.
   - Explicit clicks on **Save & Validate Configuration** invoke `POST /api/setup/model` (`SetupModelHandler`).
2. **Backend State & YAML Atomic Save (`ManualTimetableModel.java`, `TimetableHttpServer.java`):**
   - HTTP mutation handlers lock `synchronized (activeModel)` cleanly, validate integers via `requireInt(...)`, update `ManualTimetableModel`, call `persistScheduleToConfigFile(activeConfigFile)` (atomic UTF-8 write -> `ATOMIC_MOVE` onto `config/school-config.yaml`), and mark the active generated timetable stale (`editorService.markScheduleStale()`).
   - Both `GenerateTimetableView` and `TimetableStudioView` surface stale-schedule notices whenever rules/setup changed after the last solve.

---

## 3. Transactional Edits, Undo/Redo & Export Sync (`ScheduleEditorService.java`)

Every manual swap, Smart Replacement suggestion, or Adaptive Repair follows strict optimistic concurrency:
- Read responses carry current `revision`.
- Mutations (`/api/schedule/edit/apply`, `/api/schedule/repair/apply`, `/api/schedule/edit/undo`, `/api/schedule/edit/redo`) include `expectedRevision`.
- If another operation incremented `currentRevision`, Java throws `ConcurrentEditException` -> HTTP `409 Conflict` -> frontend clears stale selection and refreshes the live schedule with an inline alert.
- Upon valid commit inside `synchronized (scheduleLock)`, `currentRevision` increments, undo/redo stacks update (`HistoryStatus`), and background export generation refreshes `.xlsx`, student/teacher `.csv`, and class `.pdf` outputs so downloaded files always match the active revision (`ExportSyncHandler` provides on-demand immediate regeneration).
