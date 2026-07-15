# ============================================================
# install.ps1 - Atlas git hooks installer
# Configures git to use .copilot/hooks/git as the hooks path.
# Idempotent - safe to re-run.
# ============================================================

$ErrorActionPreference = "Stop"

$repoRoot = (git rev-parse --show-toplevel 2>$null)
if (-not $repoRoot) { Write-Error "Not inside a git repository."; exit 1 }

$hookDir = Join-Path $repoRoot ".copilot\hooks\git"
if (-not (Test-Path $hookDir)) { Write-Error "Hook dir not found: $hookDir"; exit 1 }

$relPath = ".copilot/hooks/git"

git config core.hooksPath $relPath
$current = git config --get core.hooksPath

$preCommit = Join-Path $hookDir "pre-commit"
if (Test-Path $preCommit) {
    try { git update-index --chmod=+x .copilot/hooks/git/pre-commit 2>$null | Out-Null } catch {}
}

Write-Host "================================================================"
Write-Host "  Atlas git hooks installed"
Write-Host "================================================================"
Write-Host ("  core.hooksPath = " + $current)
Write-Host "  Active hooks:"
Get-ChildItem $hookDir -File | ForEach-Object {
    Write-Host ("    - " + $_.Name)
}
Write-Host ""
Write-Host "  To uninstall:  git config --unset core.hooksPath"
Write-Host "  To bypass once: git commit --no-verify"
Write-Host "================================================================"
