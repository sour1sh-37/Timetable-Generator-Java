# Testing and Build Guide

## 1. Environment Prerequisites

- **Java:** JDK 21+ (Project compiles with Maven `--release 21`. Local verification environment tested with Oracle JDK 25.0.1 at `C:\Program Files\Java\jdk-25`; if packaging/testing on JDK 21 directly, set `JAVA_HOME` to JDK 21).
- **Node.js & npm:** Node 20+ / 24+ (for TypeScript `tsc`, `oxlint`, Node `node --test`, Vite 8 build).
- **Rust / Tauri v2 + Cargo + Python 3 + Windows NSIS (`makensis`):** Needed when building the native Windows desktop installer via `scripts/build_desktop.ps1`.

---

## 2. Backend Verification (Maven / JUnit 5)

```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk-25'
$env:Path="$env:JAVA_HOME\bin;$env:Path"

# Full test suite (all 19 JUnit classes)
.\mvnw.cmd test

# Targeted suites (fast feedback on objectives, repair, and HTTP API)
.\mvnw.cmd test "-Dtest=SoftConstraintSystemTest,SoftObjectiveTransparencyTest,AdaptiveRepairSolverTest,HttpServerIntegrationTest"

# Build fat/shaded & dependency-copied backend artifacts in target/
.\mvnw.cmd clean package -DskipTests
```

---

## 3. Frontend Verification (TypeScript, Oxlint, Unit Tests, Vite)

```powershell
cd frontend
npx tsc -b
npm run lint
node --test tests/*.test.mjs
npm run build
```

All four must pass with **0 TypeScript errors, 0 Oxlint warnings/errors, 13/13 Node unit tests passing, and clean `dist/` generation**.

---

## 4. Running Live Web + API Locally (Development / Walkthrough)

Terminal 1 (Java backend on `127.0.0.1:8080`):
```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk-25'
.\mvnw.cmd clean package -DskipTests
& "$env:JAVA_HOME\bin\java.exe" --enable-native-access=ALL-UNNAMED -cp "target\timetable-generator-1.3.0.jar;target\lib\*" com.sies.timetable.Main --server --port 8080
```

Terminal 2 (Production Vite preview):
```powershell
cd frontend
npm run preview -- --host 127.0.0.1 --port 4173 --strictPort
```

Open `http://127.0.0.1:4173` (or connect Settings -> Endpoint to `http://127.0.0.1:8080`). Stop gracefully via `POST http://127.0.0.1:8080/api/admin/shutdown`.

---

## 5. Building the Windows Desktop NSIS Installer

```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk-25'
$env:Path="$env:JAVA_HOME\bin;$env:Path"
powershell -ExecutionPolicy Bypass -File scripts\build_desktop.ps1
```

What `build_desktop.ps1` does:
1. Runs `.\mvnw.cmd clean package -DskipTests`.
2. Runs `python scripts/prepare_resources.py` to build the private `jlink` JRE in `src-tauri/resources/jre`, stage `target/timetable-generator-1.3.0.jar` + Windows OR-Tools natives, prune non-Windows OR-Tools JARs (`linux`/`darwin`), and copy `config/` & `sample-data/` defaults.
3. Builds `frontend/dist` (`npm run build`).
4. Runs `npx @tauri-apps/cli build` and copies `src-tauri/target/release/bundle/nsis/SIES Timetable Generator_1.3.0_x64-setup.exe` to repository root.
