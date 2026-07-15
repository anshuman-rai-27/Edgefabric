# ============================================================
# PRE-HOOK: no-secrets-in-code
# Scans file content being written for secret patterns:
# hardcoded passwords, tokens, IPs, private keys.
# Exit 2 = block the write and warn Claude.
# ============================================================

$rawInput = [Console]::In.ReadToEnd()

try {
    $toolInput = $rawInput | ConvertFrom-Json
} catch {
    exit 0
}

# Extract content and file path from different tool shapes
$content = ""
if ($toolInput.PSObject.Properties["content"])     { $content = $toolInput.content }
elseif ($toolInput.PSObject.Properties["new_str"]) { $content = $toolInput.new_str }

$filePath = ""
if ($toolInput.PSObject.Properties["file_path"])   { $filePath = $toolInput.file_path }
elseif ($toolInput.PSObject.Properties["path"])    { $filePath = $toolInput.path }

if (-not $content) { exit 0 }

# Normalize path and skip test files / markdown
$normalizedPath = $filePath -replace "\\", "/"
if ($normalizedPath -like "*/test/*" -or $normalizedPath -like "*.md") { exit 0 }

# Secret patterns to detect
$patterns = @(
    @{ Name = "Hardcoded password";     Regex = '(?i)(password|passwd|pwd)\s*=\s*"[^$\{][^"]{3,}"' },
    @{ Name = "Hardcoded secret/token"; Regex = '(?i)(secret|token|api.?key)\s*=\s*"[^$\{][^"]{5,}"' },
    @{ Name = "Private key block";      Regex = '-----BEGIN (RSA|EC|OPENSSH) PRIVATE KEY-----' },
    @{ Name = "Hardcoded private IP";   Regex = '"(10\.|172\.(1[6-9]|2[0-9]|3[01])\.|192\.168\.)\d+\.\d+"' },
    @{ Name = "Hardcoded localhost URL";Regex = '"http://(localhost|127\.0\.0\.1):\d{4}"' }
)

$violations = @()
foreach ($pattern in $patterns) {
    if ($content -match $pattern.Regex) {
        $violations += $pattern.Name
    }
}

if ($violations.Count -gt 0) {
    Write-Host ""
    Write-Host "╔══════════════════════════════════════════════════════════════╗"
    Write-Host "║  🚫  PRE-HOOK BLOCKED: Secret / Credential Detected         ║"
    Write-Host "╠══════════════════════════════════════════════════════════════╣"
    Write-Host "║  File: $normalizedPath"
    Write-Host "║                                                              ║"
    Write-Host "║  Violations detected:                                        ║"
    foreach ($v in $violations) {
        Write-Host "║    X  $v"
    }
    Write-Host "║                                                              ║"
    Write-Host "║  WHAT TO DO INSTEAD:                                         ║"
    Write-Host "║  Use @Value(""`${property.name}"") for injected config values.  ║"
    Write-Host "║  Store secrets in application.properties or env variables.  ║"
    Write-Host "║  Never hardcode credentials or internal network addresses.  ║"
    Write-Host "╚══════════════════════════════════════════════════════════════╝"
    Write-Host ""
    exit 2
}

exit 0

