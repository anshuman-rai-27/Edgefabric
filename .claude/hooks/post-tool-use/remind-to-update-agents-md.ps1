# ============================================================
# POST-HOOK: remind-to-update-agents-md
# After Claude edits a src/main/java file, checks whether
# the AGENTS.md in that same module was also updated during
# this session. If not, prints a reminder.
# ============================================================

$rawInput = [Console]::In.ReadToEnd()

try {
    $toolInput = $rawInput | ConvertFrom-Json
} catch {
    exit 0
}

$inner = if ($toolInput.PSObject.Properties["tool_input"]) { $toolInput.tool_input } else { $toolInput }

$filePath = ""
if ($inner.PSObject.Properties["file_path"]) { $filePath = $inner.file_path }
elseif ($inner.PSObject.Properties["path"])  { $filePath = $inner.path }

if (-not $filePath) { exit 0 }

$normalizedPath = $filePath -replace "\\", "/"

# Only care about production Java source files
if ($normalizedPath -notlike "*/src/main/java/*.java") { exit 0 }

# Detect module root from path
$moduleRoot = $null
$modules = @("hashing-core", "consistent-hashing-core", "load-balancer-service", "cache-node-service", "service-registry")
foreach ($m in $modules) {
    if ($normalizedPath -like "*/$m/*") {
        $moduleRoot = $m
        break
    }
}

if (-not $moduleRoot) { exit 0 }

$repoRoot   = "C:\Users\JakkaAbhilashReddy\Desktop\Epam3\edgefabric"
$agentsFile = Join-Path $repoRoot "$moduleRoot\AGENTS.md"
$logFile    = Join-Path $repoRoot ".claude\hooks\change-log.txt"

# Check if AGENTS.md for this module was updated in the current session
# (i.e., appears in today's change-log entries)
$agentsUpdatedToday = $false
if (Test-Path $logFile) {
    $today       = Get-Date -Format "yyyy-MM-dd"
    $logContents = Get-Content $logFile -Encoding UTF8
    $agentsRelative = "$moduleRoot/AGENTS.md"
    $agentsUpdatedToday = $logContents | Where-Object { $_ -like "*$today*" -and $_ -like "*$agentsRelative*" }
}

if (-not $agentsUpdatedToday) {
    $changedFile = ($normalizedPath -split "/src/main/java/")[-1]
    Write-Host ""
    Write-Host "================================================================"
    Write-Host "  [POST-HOOK REMINDER] AGENTS.md Not Updated"
    Write-Host "================================================================"
    Write-Host "  You edited : $changedFile"
    Write-Host "  Module     : $moduleRoot"
    Write-Host ""
    Write-Host "  AGENTS.md for this module has NOT been updated in this session."
    Write-Host "  Each module's AGENTS.md is the source of truth for agents."
    Write-Host ""
    Write-Host "  If your change affects:"
    Write-Host "    - Public API / method signatures"
    Write-Host "    - Class responsibilities or behavior"
    Write-Host "    - Configuration properties"
    Write-Host "    - Key design decisions"
    Write-Host "  ...then update $moduleRoot/AGENTS.md to reflect it."
    Write-Host "================================================================"
    Write-Host ""
}

exit 0

