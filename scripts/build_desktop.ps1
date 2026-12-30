# SIES Timetable Generator - Full Windows Desktop Packaging Pipeline
$ErrorActionPreference = "Stop"

Write-Host "================================================================="
Write-Host " SIES Timetable Generator - Windows Desktop Packaging Pipeline"
Write-Host "================================================================="

# Step 1: Maven Backend Compilation & Dependency Bundling
Write-Host ""
Write-Host "[Step 1/4] Building Java backend and copying runtime dependencies..."
if (Test-Path ".\mvnw.cmd") {
    & ".\mvnw.cmd" clean package -DskipTests
} else {
    mvn clean package -DskipTests
}
if ($LASTEXITCODE -ne 0) {
    throw "Maven backend package failed with exit code $LASTEXITCODE"
}

# Step 2: Resource Staging & Private JRE Creation
Write-Host ""
Write-Host "[Step 2/4] Generating private JRE and staging bundled resources..."
python scripts/prepare_resources.py

# Step 3: Frontend Production Build
Write-Host ""
Write-Host "[Step 3/4] Building production React frontend..."
Push-Location frontend
$npmCmd = if (Get-Command npm.cmd -ErrorAction SilentlyContinue) { "npm.cmd" } else { "npm" }
& $npmCmd run build
$feExit = $LASTEXITCODE
Pop-Location
if ($feExit -ne 0) {
    throw "Frontend production build failed with exit code $feExit"
}

# Step 4: Tauri Desktop Packaging & NSIS Installer Generation
Write-Host ""
Write-Host "[Step 4/4] Building Tauri Windows Application and NSIS Installer..."
$npxCmd = if (Get-Command npx.cmd -ErrorAction SilentlyContinue) { "npx.cmd" } else { "npx" }
& $npxCmd @tauri-apps/cli build
if ($LASTEXITCODE -ne 0) {
    throw "Tauri build failed with exit code $LASTEXITCODE"
}

# Step 5: Mirror Installer to Root Directory for Direct Access
$tauriCfg = Get-Content "src-tauri\tauri.conf.json" -Raw | ConvertFrom-Json
$appName = $tauriCfg.productName
$appVersion = $tauriCfg.version
$installerName = "${appName}_${appVersion}_x64-setup.exe"
$installerSrc = "src-tauri\target\release\bundle\nsis\$installerName"

if (Test-Path $installerSrc) {
    Copy-Item $installerSrc $installerName -Force
    Write-Host "   [OK] Staged installer in root project directory: $installerName"
    $namedRelease = "SIES-Timetable-Generator-${appVersion}-Setup.exe"
    Copy-Item $installerSrc $namedRelease -Force
    Write-Host "   [OK] Staged release installer: $namedRelease"
} else {
    throw "Expected NSIS installer was not produced at: $installerSrc"
}

Write-Host ""
Write-Host "================================================================="
Write-Host " [SUCCESS] Desktop packaging completed successfully!"
Write-Host "================================================================="
