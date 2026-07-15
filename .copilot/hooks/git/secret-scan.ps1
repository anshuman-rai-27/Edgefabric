# ============================================================
# GIT PRE-COMMIT: secret-scan
# Scans staged file contents for hardcoded credentials.
# Adapted from .claude/hooks/pre-tool-use/no-secrets-in-code.ps1
# ============================================================

$ErrorActionPreference = "Stop"

$patterns = @(
    @{ Name = "Hardcoded password";      Regex = '(?i)(password|passwd|pwd)\s*=\s*"[^${][^"]{3,}"' },
    @{ Name = "Hardcoded secret/token";  Regex = '(?i)(secret|token|api.?key)\s*=\s*"[^${][^"]{5,}"' },
    @{ Name = "Private key block";       Regex = '-----BEGIN (RSA|EC|OPENSSH) PRIVATE KEY-----' },
    @{ Name = "Hardcoded private IP";    Regex = '"(10\.|172\.(1[6-9]|2[0-9]|3[01])\.|192\.168\.)\d+\.\d+"' },
    @{ Name = "Hardcoded localhost URL"; Regex = '"http://(localhost|127\.0\.0\.1):\d{4}"' }
)

$staged = git diff --cached --name-only --diff-filter=ACMR 2>$null
if (-not $staged) { exit 0 }

$violations = @()

foreach ($file in $staged) {
    if (-not $file) { continue }
    $norm = $file -replace "\\", "/"

    if ($norm -like "*/test/*" -or $norm -like "*.md" -or
        $norm -like "*/target/*" -or $norm -like "*/node_modules/*" -or
        $norm -eq ".copilot/hooks/git/secret-scan.ps1") { continue }

    $content = git show ":$file" 2>$null
    if (-not $content) { continue }

    foreach ($p in $patterns) {
        if ($content -match $p.Regex) {
            $violations += [pscustomobject]@{ File = $norm; Issue = $p.Name }
        }
    }
}

if ($violations.Count -gt 0) {
    Write-Host ""
    Write-Host "================================================================"
    Write-Host "  [PRE-COMMIT BLOCKED] Secret / Credential Detected"
    Write-Host "================================================================"
    foreach ($v in $violations) {
        Write-Host ("  X  " + $v.Issue)
        Write-Host ("       in " + $v.File)
    }
    Write-Host ""
    Write-Host "  WHAT TO DO INSTEAD:"
    Write-Host "    - Use @Value for injected config"
    Write-Host "    - Store secrets in application.properties / env vars"
    Write-Host "    - Never hardcode credentials or internal IPs"
    Write-Host ""
    Write-Host "  To bypass once (NOT recommended): git commit --no-verify"
    Write-Host "================================================================"
    Write-Host ""
    exit 1
}

exit 0
