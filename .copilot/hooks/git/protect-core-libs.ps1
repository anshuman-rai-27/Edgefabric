# ============================================================
# GIT PRE-COMMIT: protect-core-libs
# Warns when staged files touch hashing-core or
# consistent-hashing-core (shared library JARs).
# Adapted from .claude/hooks/pre-tool-use/protect-core-libs.ps1
# ============================================================

$ErrorActionPreference = "Stop"

$protectedPrefixes = @("hashing-core/", "consistent-hashing-core/")

$staged = git diff --cached --name-only --diff-filter=ACMR 2>$null
if (-not $staged) { exit 0 }

$hits = @()
foreach ($file in $staged) {
    if (-not $file) { continue }
    $norm = $file -replace "\\", "/"
    foreach ($p in $protectedPrefixes) {
        if ($norm -like ($p + "*")) {
            $hits += $norm
            break
        }
    }
}

if ($hits.Count -eq 0) { exit 0 }

Write-Host ""
Write-Host "================================================================"
Write-Host "  [PRE-COMMIT WARNING] Core Library Change Detected"
Write-Host "================================================================"
Write-Host "  Files staged in shared library modules:"
foreach ($h in $hits) { Write-Host ("    - " + $h) }
Write-Host ""
Write-Host "  hashing-core and consistent-hashing-core are shared JARs."
Write-Host "  Breaking changes cascade to ALL downstream modules:"
Write-Host "    -> load-balancer-service"
Write-Host "    -> cache-node-service"
Write-Host "    -> service-registry"
Write-Host ""
Write-Host "  Make sure you have:"
Write-Host "    [ ] Run a full multi-module build (mvn install)"
Write-Host "    [ ] Verified no public API signatures changed (or bumped major)"
Write-Host "    [ ] Added/updated tests for the new behavior"
Write-Host "================================================================"

$interactive = $false
try {
    if ([Environment]::UserInteractive -and -not [Console]::IsInputRedirected) {
        $interactive = $true
    }
} catch { $interactive = $false }

if (-not $interactive) {
    Write-Host "  (non-interactive shell - allowing commit; review carefully)"
    Write-Host ""
    exit 0
}

Write-Host ""
$answer = Read-Host "  Type 'CONFIRM' to proceed, anything else to abort"
Write-Host ""
if ($answer -ne "CONFIRM") {
    Write-Host "  Commit aborted."
    exit 1
}

exit 0
