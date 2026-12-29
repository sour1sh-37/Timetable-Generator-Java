# Project Structure Audit — SIES Timetable Generator v1.4.4

**Date:** 2026-12-29  
**Target Branch / Worktree:** `release/v1.4.4` (`C:\Users\Sourish K Rai\.gemini\antigravity\worktrees\SIES_Timetable_Generator_Restored\sies_v1_4_4`)  
**Starting Commit / Tag:** `46abbbe` (`tag: v1.4.4`)  
**Scope:** Structural cleanup of `v1.4.4` without modifying `v1.4.2`, `v1.4.3`, `v1.5.0`, `v1.5.1`, historical installers, backups, or unrelated SIES projects.

---

## 1. Executive Summary

Prior to cleanup, the repository root of `release/v1.4.4` contained **57 tracked/untracked entries**, including **47 loose Markdown reports/guides**, a duplicate `logo.png`, a separate `release-documentation/` directory, a top-level `presentation/` directory, and presentation scripts mixed directly beside core desktop build scripts in `scripts/`. Meanwhile, framework-required paths (`pom.xml`, `.mvn/`, `mvnw*`, `src/`, `frontend/`, `src-tauri/`, `config/`, `sample-data/`) were already healthy and correctly laid out.

### Key Architectural Decision
Per the cleanup specification (*"preserve framework-required locations and root-level files"*), **`pom.xml`, `src/`, `frontend/`, `src-tauri/`, `config/`, `sample-data/`, `.mvn/`, `mvnw`, and `mvnw.cmd` remain in their native root locations** rather than moving Maven into a nested `backend/` directory. Moving Maven would break Maven Wrapper expectations, IDE auto-detection, relative runtime paths (`config/`, `sample-data/`, `output/`), and packaging scripts for zero functional benefit.

---

## 2. Complete Repository Categorization

### A. Active Source Code & Framework Roots (Keep in Place)
| Path | Category | Decision | Reason |
|---|---|---|---|
| `pom.xml`, `.mvn/`, `mvnw`, `mvnw.cmd` | Backend build / Maven config | Keep at root | Native Maven layout required by tooling & IDEs |
| `src/main/java/com/sies/timetable/` | Backend source code (Java 21 + CP-SAT) | Keep at root | Standard Maven source root |
| `src/test/java/com/sies/timetable/` | Backend JUnit 5 tests (23 classes) | Keep at root | Standard Maven test root |
| `frontend/src/`, `frontend/public/`, `frontend/tests/` | Frontend React 19 + TS + Vite app & tests | Keep at root | Referenced by `src-tauri/tauri.conf.json` (`../frontend/dist`) and `scripts/build_desktop.ps1` |
| `frontend/package.json`, `package-lock.json`, `tsconfig*.json`, `vite.config.ts`, `index.html` | Frontend manifests & config | Keep in `frontend/` | Framework-required |
| `src-tauri/src/`, `src-tauri/icons/`, `Cargo.toml`, `Cargo.lock`, `tauri.conf.json`, `build.rs` | Tauri v2 Rust shell & NSIS packaging | Keep at root | Framework-required |
| `config/school-config.yaml`, `config/school-config.example.yaml` | Active & example school configuration | Keep at root | Referenced by `Main`, `SchoolConfig`, `TimetableHttpServer`, `scripts/prepare_resources.py` |
| `sample-data/*.xlsx`, `sample-data/sample-constraints.csv` | Baseline sample datasets & test fixtures | Keep at root | Referenced by `config/school-config.yaml`, `scripts/prepare_resources.py`, and end-to-end tests |
| `scripts/build_desktop.ps1`, `scripts/prepare_resources.py` | Active Windows packaging pipeline | Keep in `scripts/` | Core build/packaging entry points |
| `scripts/test_color_math.js`, `scripts/tools/take_app_screenshots.js` | Active utility/screenshot scripts | Keep in `scripts/` | Developer utilities |
| `.gitignore`, `README.md` | Repo hygiene & entry documentation | Keep at root | Updated concisely for v1.4.4 |
| `PROJECT_STRUCTURE_AUDIT.md` | Pre-cleanup audit record (this file) | Keep at root | Explicitly required deliverable |

### B. Documentation & Reports (Organize via `git mv` into `docs/` — Zero Deletions)
All 47 root Markdown files have **distinct SHA256 hashes** (zero duplicate `.md` files). Every document is preserved with full Git history.

| Target Folder | Count | Files Moved / Kept |
|---|---|---|
| `docs/architecture/` | 8 | `SYSTEM_ARCHITECTURE.md`, `FRONTEND_BACKEND_DATA_FLOW.md`, `API_REFERENCE.md`, `SCHEDULING_ENGINE_EXPLAINED.md`, `ADAPTIVE_REPAIR_EXPLAINED.md`, `docs/PROJECT_ANALYSIS.md`, `SMART_EDITOR_ARCHITECTURE_AUDIT.md`, `SCHEDULING_INTELLIGENCE_AUDIT.md` |
| `docs/constraints/` | 3 | `HARD_AND_SOFT_CONSTRAINTS.md`, `CP_SAT_MODEL_EXPLAINED.md`, `docs/CONSTRAINTS.md` |
| `docs/development/` | 6 | `PROJECT_STRUCTURE_GUIDE.md` (new), `TESTING_AND_BUILD_GUIDE.md`, `DEVELOPER_HANDOVER.md`, `KNOWN_LIMITATIONS_AND_FUTURE_WORK.md`, `IMPLEMENTATION_ROADMAP.md`, `VISIBLE_APPLICATION_CHANGES.md` |
| `docs/testing/` | 6 | `PHASE_1_RUNTIME_VERIFICATION.md`, `PHASE_3_TEST_REPORT.md`, `PHASE_4_TEST_REPORT.md`, `PHASE_4_REGRESSION_TEST_REPORT.md`, `PHASE_4_SOFT_CONSTRAINT_VALIDATION_REPORT.md`, `MASTER_CYCLE_REGRESSION_REPORT.md` |
| `docs/releases/` | 5 | `V1.4.4_RELEASE_REPORT.md`, `V1.4.3_RELEASE_REPORT.md`, `V1.4.2_RELEASE_REPORT.md`, `WINDOWS_RELEASE_BUILD_REPORT.md`, `docs/EXPORTER_AUDIT_AND_PACKAGE_REPORT.md` |
| `docs/history/` | 25 | Historical phase & master-cycle plans/audits/implementation reports + `docs/history/README.md` index: `MASTER_CYCLE_IMPLEMENTATION_PLAN.md`, `PHASE_3_ARCHITECTURE_AND_LEARNING_GUIDE.md`, `MASTER_CYCLE_BASELINE_AUDIT.md`, `PHASE_3_BASELINE_AUDIT.md`, `PHASE_4_CORRECTION_AUDIT.md`, `PHASE_4_SOFT_CONSTRAINT_AUDIT.md`, `PHASE_4_USABILITY_AUDIT.md`, `PHASE_1_1_DEFECT_FIX_REPORT.md`, `PHASE_1_IMPLEMENTATION_REPORT.md`, `PHASE_2_0_WORKTREE_CONSOLIDATION_REPORT.md`, `PHASE_2_1_SOLVER_DIAGNOSTICS_REPORT.md`, `PHASE_2_2_OBJECTIVE_CORRECTNESS_REPORT.md`, `PHASE_2_3_ANALYTICS_BACKEND_REPORT.md`, `PHASE_2_4_SCHEDULING_INSIGHTS_REPORT.md`, `PHASE_2_FINAL_INTEGRATION_REPORT.md`, `PHASE_3_FINAL_INTEGRATION_REPORT.md`, `PHASE_3_IMPLEMENTATION_REPORT.md`, `PHASE_4_FINAL_INTEGRATION_REPORT.md`, `PHASE_4_IMPLEMENTATION_REPORT.md`, `PHASE_4_UNIFIED_UX_IMPLEMENTATION_REPORT.md`, `PHASE_5_SOFT_CONSTRAINT_RECOVERY_REPORT.md`, `MASTER_CYCLE_ARCHITECTURE_REPORT.md`, `MASTER_CYCLE_FINAL_INTEGRATION_REPORT.md`, `MASTER_CYCLE_OBJECTIVE_RECOVERY_REPORT.md`, `MASTER_CYCLE_RELIABILITY_REPORT.md`, `MASTER_CYCLE_SCHEDULING_INTELLIGENCE_REPORT.md`, `MASTER_CYCLE_USABILITY_REPORT.md` *(27 files + README)* |
| `docs/screenshots/` | 22 PNGs + 1 MD | Existing `docs/screenshots/` (5 PNGs) + `docs/screenshots/v1.4.2/` (7 PNGs) + moved `release-documentation/screenshots/` → `docs/screenshots/release-v1.3/` (10 PNGs + `README.md`) |
| `docs/presentation/` | 33 files | Moved from `presentation/` (`CLAIM_VERIFICATION_REPORT.md`, `Presentation_Notes.md`, `preview/*.png`, `slide_images/*.PNG`) |

### C. Presentation Scripts (Group into `scripts/presentation/`)
| Old Path | New Path | Reference Updated |
|---|---|---|
| `scripts/build_presentation_slides.py` | `scripts/presentation/build_presentation_slides.py` | Grouped away from core packaging scripts |
| `scripts/export_presentation_artifacts.ps1` | `scripts/presentation/export_presentation_artifacts.ps1` | Updated `slide_images` output path → `docs\presentation\slide_images` |
| `scripts/generate_presentation.py` | `scripts/presentation/generate_presentation.py` | Updated `logo_path` → `frontend/src/assets/sies-logo.png`, `out_dir` → `docs/presentation` |
| `scripts/prepare_presentation_skeleton.ps1` | `scripts/presentation/prepare_presentation_skeleton.ps1` | Grouped away from core packaging scripts |

### D. Verified Duplicate Files
| Duplicate File | Authoritative Copy | SHA256 | Action |
|---|---|---|---|
| `logo.png` (root) | `frontend/src/assets/sies-logo.png` | `23A219D56128C87C5217698C3058D79E43A1A6A6582049D41507FD0FFA26D8E3` | Removed root copy after updating `scripts/presentation/generate_presentation.py` |
| `src-tauri/icons/ios/AppIcon-*.png` (5 pairs) | Tauri icon bundle | Matches sibling sizes | **Kept** — managed/generated by Tauri icon pipeline |

### E. Questionable / Left-in-Place Items
- `frontend/src/assets/hero.png`, `frontend/src/assets/react.svg`, `frontend/src/assets/vite.svg`, `frontend/public/icons.svg` — appear to be unused Vite starter template assets (no references found in `frontend/src/` or `index.html`). Left in place pending confirmation to avoid unintended asset removal.
- `scripts/build_presentation_slides.py` and `scripts/prepare_presentation_skeleton.ps1` reference external PowerPoint template files (`SE Project PresentationTemplate.pptx`, `presentation_skeleton.pptx`) not tracked in Git (`*.pptx` is gitignored). Left preserved inside `scripts/presentation/`.

### F. Generated, Reproducible & Gitignored Artifacts (Do NOT Commit; Do NOT Delete Installers)
| Path | Size (approx.) | Git Status | Decision |
|---|---|---|---|
| `target/` | `112.88 MiB` | Ignored | Generated Maven build output (safe to regenerate) |
| `output/` | `0.46 MiB` | Ignored | Generated timetable CSV/XLSX/PDF outputs (safe to regenerate) |
| `frontend/node_modules/` | `119.10 MiB` | Ignored | Reproducible via `npm ci` |
| `frontend/dist/` | `0.74 MiB` | Ignored | Reproducible via `npm run build` |
| `src-tauri/target/` | `1,537.62 MiB` | Ignored | Reproducible via Tauri/Cargo build |
| `src-tauri/resources/` | `122.80 MiB` | Ignored | Reproducible via `python scripts/prepare_resources.py` |
| `SIES-Timetable-Generator-1.4.4-Setup.exe` | `58.99 MiB` | Ignored (`*-setup.exe`) | **Preserved** release installer |
| `SIES Timetable Generator_1.4.4_x64-setup.exe` | `58.99 MiB` | Ignored (`*-setup.exe`) | **Preserved** release installer |

---

## 3. Read-Only Observation: Authoritative Desktop Directory (`v1.5.1` Checkout)

For visibility (no files were modified or deleted outside `release/v1.4.4`):
- `C:\Users\Sourish K Rai\Desktop\SIES_Timetable_Generator_Restored` currently has branch `adaptive_scheduling_conflict_repair` (`v1.5.1`, `9183cb0`) checked out with uncommitted edits in several Markdown docs.
- It contains **10 preserved Windows installers** (`1.3.0`, `1.4.0`, `1.4.1`, `1.4.2`, `1.4.3` ×2, `1.4.4` ×2, `1.5.0`, `1.5.1`), `v1.5.0`/`v1.5.1` reports, `.docx` project/login reports, `RESTORATION_REPORT.md`, and `WORKSPACE_SYNCHRONISATION_REPORT.md`.
- Organizing that branch's root clutter should be performed separately on `adaptive_scheduling_conflict_repair` / `sies_auth_rbac_windows` when working on `v1.5.x`, without altering `v1.4.4`.
