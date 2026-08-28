# =============================================================================
# setup-env.ps1 - One-time setup of user-level environment variables for yuemo-frontend
#
# Purpose:
#   1. ELECTRON_MIRROR / ELECTRON_BUILDER_BINARIES_MIRROR
#      Force electron's postinstall subprocess to download binaries from npmmirror,
#      bypassing the issue where .npmrc cannot be read in pnpm 11 postinstall env.
#   2. COREPACK_HOME
#      Move corepack's pnpm-tool extraction directory from C drive default
#      (C:\Users\<user>\AppData\Local\pnpm\.tools\) to D drive,
#      avoiding _tmp_<PID> temp directories polluting C drive.
#   3. ELECTRON_CACHE
#      Move electron binary cache from C drive default
#      (C:\Users\<user>\AppData\Local\electron\Cache) to D drive,
#      so electron postinstall reuses cached zip without re-downloading.
#
# Idempotent:
#   Uses [Environment]::SetEnvironmentVariable(name, value, 'User') to write user-level
#   environment variables. Multiple runs produce consistent results, no duplicates.
#
# Effect condition:
#   After writing user-level env vars, the CURRENT PowerShell session will NOT pick
#   them up immediately. You must close and reopen PowerShell (or restart IDE / Explorer).
#
# Why PNPM_HOME is not modified:
#   PNPM_HOME is currently C:\Users\Administrator\AppData\Local\pnpm, referenced by PATH.
#   Modifying it would break pnpm executable resolution. Leave it alone, only add COREPACK_HOME.
# =============================================================================

# electron mirror (for electron package postinstall binary download)
$electronMirror = 'https://registry.npmmirror.com/-/binary/electron/'
# electron-builder mirror (for packaging-time toolchain download)
$electronBuilderMirror = 'https://registry.npmmirror.com/-/binary/electron-builder-binaries/'
# corepack cache directory (move pnpm-tool extraction from C drive to D drive)
$corepackHome = 'D:\pnpm-repo\corepack'
# electron binary cache directory (move electron zip cache from C drive to D drive)
$electronCache = 'D:\pnpm-repo\electron-cache'

# Ensure COREPACK_HOME directory exists (corepack does not auto-create parent dirs)
if (-not (Test-Path $corepackHome)) {
    New-Item -ItemType Directory -Path $corepackHome -Force | Out-Null
    Write-Host "[OK] Created directory: $corepackHome"
}

# Ensure ELECTRON_CACHE directory exists (@electron/get does not auto-create parent dirs)
if (-not (Test-Path $electronCache)) {
    New-Item -ItemType Directory -Path $electronCache -Force | Out-Null
    Write-Host "[OK] Created directory: $electronCache"
}

# Write user-level env vars ('User' scope, persisted to registry, visible to all new processes)
[Environment]::SetEnvironmentVariable('ELECTRON_MIRROR', $electronMirror, 'User')
[Environment]::SetEnvironmentVariable('ELECTRON_BUILDER_BINARIES_MIRROR', $electronBuilderMirror, 'User')
[Environment]::SetEnvironmentVariable('COREPACK_HOME', $corepackHome, 'User')
[Environment]::SetEnvironmentVariable('ELECTRON_CACHE', $electronCache, 'User')

# Detect old electron cache on C drive and suggest migration if new cache is empty
$oldElectronCache = "$env:LOCALAPPDATA\electron\Cache"
if ((Test-Path $oldElectronCache) -and (Get-ChildItem $oldElectronCache -ErrorAction SilentlyContinue)) {
    $newCacheFiles = Get-ChildItem $electronCache -ErrorAction SilentlyContinue
    if (-not $newCacheFiles) {
        Write-Host ""
        Write-Host "[MIGRATION HINT] Old electron cache detected at: $oldElectronCache" -ForegroundColor Cyan
        Write-Host "[MIGRATION HINT] New cache is empty: $electronCache" -ForegroundColor Cyan
        Write-Host "[MIGRATION HINT] Run this command to migrate (optional, avoids re-downloading):" -ForegroundColor Cyan
        Write-Host "  Copy-Item -Recurse `"$oldElectronCache\*`" `"$electronCache\`"" -ForegroundColor Cyan
    }
}

Write-Host ""
Write-Host "============================================================" -ForegroundColor Green
Write-Host " User-level environment variables written successfully" -ForegroundColor Green
Write-Host "============================================================" -ForegroundColor Green
Write-Host ""
Write-Host "Variables set by this script:"
Write-Host "  ELECTRON_MIRROR                    = $([Environment]::GetEnvironmentVariable('ELECTRON_MIRROR', 'User'))"
Write-Host "  ELECTRON_BUILDER_BINARIES_MIRROR   = $([Environment]::GetEnvironmentVariable('ELECTRON_BUILDER_BINARIES_MIRROR', 'User'))"
Write-Host "  COREPACK_HOME                      = $([Environment]::GetEnvironmentVariable('COREPACK_HOME', 'User'))"
Write-Host "  ELECTRON_CACHE                     = $([Environment]::GetEnvironmentVariable('ELECTRON_CACHE', 'User'))"
Write-Host ""
Write-Host "Variables NOT modified by this script:"
Write-Host "  PNPM_HOME                          = $([Environment]::GetEnvironmentVariable('PNPM_HOME', 'User'))"
Write-Host ""
Write-Host "[IMPORTANT] Close and reopen PowerShell (or restart IDE) for new variables to take effect." -ForegroundColor Yellow
Write-Host ""
