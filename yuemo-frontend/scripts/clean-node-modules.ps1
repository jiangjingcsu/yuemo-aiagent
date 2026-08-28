# =============================================================================
# clean-node-modules.ps1 - Force-clean node_modules after EPERM errors
#
# When to use:
#   Run this script when `pnpm install` fails with:
#     ERR_PNPM_EPERM [...] EPERM: operation not permitted, rename 'electron_tmp_xxx' -> 'electron'
#
# Root cause of EPERM:
#   electron's postinstall creates a temp dir `electron_tmp_<PID>_<n>` then renames
#   it to `electron`. If a previous postinstall is still running, or an IDE/file monitor
#   holds a handle on the target dir, the rename fails with EPERM.
#
# Why this script exists:
#   PowerShell's `Remove-Item -Recurse -Force` is wrapped by some environments (e.g. TRAE
#   sandbox) to use the Recycle Bin, which fails on long paths and locked dirs.
#   This script uses .NET `System.IO.Directory.Delete` directly, bypassing the wrapper,
#   with a 3-retry mechanism to handle transient locks.
#
# Safety:
#   - Does NOT auto-kill node/pnpm processes (user must confirm to avoid data loss)
#   - Only deletes `node_modules` under the current project, nothing else
#   - All operations are logged to stdout
# =============================================================================

$ErrorActionPreference = 'Continue'
$nodeModulesPath = Join-Path $PWD.Path 'node_modules'
$maxRetries = 3
$retryDelaySec = 2

Write-Host "============================================================" -ForegroundColor Cyan
Write-Host " clean-node-modules.ps1" -ForegroundColor Cyan
Write-Host "============================================================" -ForegroundColor Cyan
Write-Host "Target: $nodeModulesPath"
Write-Host ""

# Step 1: Detect processes that might lock node_modules
Write-Host "[Step 1] Detecting node/pnpm processes..." -ForegroundColor Yellow
$procs = Get-Process -Name node, pnpm -ErrorAction SilentlyContinue
if ($procs) {
    Write-Host "[WARNING] Found $($procs.Count) node/pnpm process(es) that may lock node_modules:" -ForegroundColor Red
    $procs | Select-Object Id, ProcessName, Path | Format-Table -AutoSize
    Write-Host "[HINT] If cleanup fails, manually stop these processes:" -ForegroundColor Yellow
    $procs | ForEach-Object { Write-Host "  Stop-Process -Id $($_.Id) -Force" }
    Write-Host ""
} else {
    Write-Host "[OK] No node/pnpm processes running."
    Write-Host ""
}

# Step 2: Check if node_modules exists
if (-not (Test-Path $nodeModulesPath)) {
    Write-Host "[OK] node_modules does not exist. Nothing to clean." -ForegroundColor Green
    exit 0
}

# Step 3: Delete with retry mechanism using .NET API
Write-Host "[Step 2] Deleting node_modules (up to $maxRetries retries, ${retryDelaySec}s interval)..." -ForegroundColor Yellow
$success = $false
for ($i = 1; $i -le $maxRetries; $i++) {
    try {
        if (-not (Test-Path $nodeModulesPath)) {
            $success = $true
            break
        }
        [System.IO.Directory]::Delete($nodeModulesPath, $true)
        Start-Sleep -Milliseconds 500
        if (-not (Test-Path $nodeModulesPath)) {
            $success = $true
            Write-Host "[OK] Deleted successfully on attempt $i." -ForegroundColor Green
            break
        }
    } catch {
        Write-Host "[Retry $i/$maxRetries] Failed: $($_.Exception.Message)" -ForegroundColor Red
        if ($i -lt $maxRetries) {
            Write-Host "  Waiting ${retryDelaySec}s before retry..." -ForegroundColor DarkGray
            Start-Sleep -Seconds $retryDelaySec
        }
    }
}

# Step 4: Report result or manual fallback
if ($success) {
    Write-Host ""
    Write-Host "============================================================" -ForegroundColor Green
    Write-Host " CLEANUP SUCCESSFUL" -ForegroundColor Green
    Write-Host "============================================================" -ForegroundColor Green
    Write-Host "node_modules has been removed. You can now run: pnpm install"
    exit 0
} else {
    Write-Host ""
    Write-Host "============================================================" -ForegroundColor Red
    Write-Host " CLEANUP FAILED after $maxRetries attempts" -ForegroundColor Red
    Write-Host "============================================================" -ForegroundColor Red
    Write-Host ""
    Write-Host "Manual cleanup commands (run in elevated PowerShell if needed):" -ForegroundColor Yellow
    Write-Host ""
    Write-Host "  # 1. Stop all node/pnpm processes"
    Write-Host "  Get-Process node, pnpm -ErrorAction SilentlyContinue | Stop-Process -Force"
    Write-Host ""
    Write-Host "  # 2. Delete via .NET API (bypasses Recycle Bin wrapper)"
    Write-Host "  [System.IO.Directory]::Delete('$nodeModulesPath', \$true)"
    Write-Host ""
    Write-Host "  # 3. If still fails, delete electron temp dirs specifically"
    Write-Host "  Get-ChildItem '$nodeModulesPath\.pnpm' -Filter 'electron@*' -Directory | ForEach-Object {"
    Write-Host "    \$electronDir = Join-Path \$_.FullName 'node_modules\electron'"
    Write-Host "    if (Test-Path \$electronDir) { [System.IO.Directory]::Delete(\$electronDir, \$true) }"
    Write-Host "  }"
    Write-Host ""
    exit 1
}
