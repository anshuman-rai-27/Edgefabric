# ============================================================
# PRE-HOOK: protect-core-libs
# Blocks any direct file write/edit to hashing-core or
# consistent-hashing-core — shared library modules.
# Exit 2 = block the tool call and show message to Claude.
# ============================================================

$rawInput = [Console]::In.ReadToEnd()

try {
    $toolInput = $rawInput | ConvertFrom-Json
} catch {
    exit 0
}

$filePath = ""
if ($toolInput.PSObject.Properties["file_path"]) { $filePath = $toolInput.file_path }
elseif ($toolInput.PSObject.Properties["path"])  { $filePath = $toolInput.path }

if (-not $filePath) { exit 0 }

$normalizedPath = $filePath -replace "\\", "/"
$protectedModules = @("hashing-core/", "consistent-hashing-core/")

foreach ($module in $protectedModules) {
    if ($normalizedPath -like "*$module*") {
        Write-Host ""
        Write-Host "╔══════════════════════════════════════════════════════════════╗"
        Write-Host "║  🚫  PRE-HOOK BLOCKED: Core Library Protection              ║"
        Write-Host "╠══════════════════════════════════════════════════════════════╣"
        Write-Host "║  File   : $normalizedPath"
        Write-Host "║  Module : $module"
        Write-Host "║                                                              ║"
        Write-Host "║  WHY BLOCKED:                                                ║"
        Write-Host "║  hashing-core and consistent-hashing-core are shared JARs.  ║"
        Write-Host "║  Breaking changes cascade to all downstream modules:        ║"
        Write-Host "║    -> load-balancer-service                                 ║"
        Write-Host "║    -> cache-node-service                                    ║"
        Write-Host "║    -> service-registry                                      ║"
        Write-Host "║                                                              ║"
        Write-Host "║  TO PROCEED: Say 'I confirm this core lib change is safe'   ║"
        Write-Host "╚══════════════════════════════════════════════════════════════╝"
        Write-Host ""
        exit 2
    }
}

exit 0

