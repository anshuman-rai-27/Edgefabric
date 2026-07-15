# ============================================================
# POST-HOOK: log-file-changes
# Appends a timestamped entry to change-log.txt every time
# Claude successfully writes or edits any file.
# ============================================================

$rawInput = [Console]::In.ReadToEnd()

try {
    $toolInput = $rawInput | ConvertFrom-Json
} catch {
    exit 0
}

# Claude Code wraps payload: { tool_name, tool_input: { file_path, ... } }
$toolName = if ($toolInput.PSObject.Properties["tool_name"]) { $toolInput.tool_name } else { "unknown" }
$inner    = if ($toolInput.PSObject.Properties["tool_input"]) { $toolInput.tool_input } else { $toolInput }

$filePath = ""
if ($inner.PSObject.Properties["file_path"]) { $filePath = $inner.file_path }
elseif ($inner.PSObject.Properties["path"])  { $filePath = $inner.path }

if (-not $filePath) { exit 0 }

# Normalize to relative path from repo root
$repoRoot     = "C:\Users\JakkaAbhilashReddy\Desktop\Epam3\edgefabric"
$relativePath = $filePath -replace [regex]::Escape($repoRoot), "" -replace "\\", "/" -replace "^/", ""

# Detect which Atlas module was touched
$module = "root"
if     ($relativePath -like "hashing-core/*")            { $module = "hashing-core" }
elseif ($relativePath -like "consistent-hashing-core/*") { $module = "consistent-hashing-core" }
elseif ($relativePath -like "load-balancer-service/*")   { $module = "load-balancer-service" }
elseif ($relativePath -like "cache-node-service/*")      { $module = "cache-node-service" }
elseif ($relativePath -like "service-registry/*")        { $module = "service-registry" }
elseif ($relativePath -like ".claude/*")                 { $module = ".claude" }

$timestamp = Get-Date -Format "yyyy-MM-dd HH:mm:ss"
$logLine   = "[$timestamp]  $($toolName.PadRight(12))  [$($module.PadRight(25))]  $relativePath"

$logFile = Join-Path $repoRoot ".claude\hooks\change-log.txt"
Add-Content -Path $logFile -Value $logLine -Encoding UTF8

exit 0

