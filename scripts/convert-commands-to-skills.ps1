# scripts/convert-commands-to-skills.ps1
# Converts .claude/commands/*.md (slash commands) to .copilot/skills/<name>/SKILL.md
# Idempotent - safe to re-run anytime .claude/commands/ changes.
# Pure ASCII output - no Unicode literals to avoid PS 5.1 parser issues.

$ErrorActionPreference = "Stop"

$repoRoot = Split-Path -Parent $PSScriptRoot
$srcDir   = Join-Path $repoRoot ".claude\commands"
$destRoot = Join-Path $repoRoot ".copilot\skills"

if (-not (Test-Path $srcDir)) { throw "Source not found: $srcDir" }
if (-not (Test-Path $destRoot)) { New-Item -ItemType Directory -Force -Path $destRoot | Out-Null }

# Skill descriptions (one-liners shown in skill picker / NL-trigger hints)
$descriptions = @{
    "bugfix"      = "Run the orchestrator for a bug fix - forces SIMPLE-BUGFIX or FEATURE workflow (no complex escalation)."
    "code"        = "Delegate to the coder agent for any source-code implementation request."
    "devops"      = "Delegate to the pipeline-ops agent for CI/CD, branches, MRs, Jenkins, or Azure infra tasks."
    "hotfix"      = "Run the orchestrator on the speed-optimized hotfix path - minimal scope, lint-only QA, fast pipeline."
    "orchestrate" = "Full multi-stage orchestrator: classifies complexity and runs the right workflow end-to-end."
    "quality"     = "Delegate to the guardian agent for tests, SonarQube gate, security checks, and MR verdicts."
    "release"     = "Run the orchestrator on a release branch - VM checks, load tests, E2E, release report."
    "spike"       = "Run the orchestrator in research-only mode - scout/architect/reviewer, no code changes."
    "story"       = "Delegate to the analyst agent for Jira story fetch, gap interviews, and sprint visibility."
    "token-usage" = "Show recent Copilot session token usage with optional session-count and agent-name filters."
}

$results = @()
$warnings = @()

Get-ChildItem -Path $srcDir -Filter "*.md" -File | ForEach-Object {
    $name = $_.BaseName
    $rawBody = Get-Content -Raw -Encoding UTF8 $_.FullName

    if (-not $descriptions.ContainsKey($name)) {
        $warnings += ("No description registered for '" + $name + "' - using fallback.")
        $desc = "Atlas slash-command skill mirrored from .claude/commands/" + $name + ".md"
    } else {
        $desc = $descriptions[$name]
    }

    # Replace $ARGUMENTS placeholder note with Copilot CLI equivalent
    $body = $rawBody -replace '\$ARGUMENTS', '{user_request}'

    # Build SKILL.md
    $sb = New-Object System.Text.StringBuilder
    [void]$sb.AppendLine("---")
    [void]$sb.AppendLine("name: " + $name)
    [void]$sb.AppendLine("description: " + $desc)
    [void]$sb.AppendLine("---")
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("# " + $name)
    [void]$sb.AppendLine("")
    $bt = [char]96
    [void]$sb.AppendLine("**Skill body** (mirrored from " + $bt + ".claude/commands/" + $name + ".md" + $bt + "):")
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine($body.TrimEnd())
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("---")
    [void]$sb.AppendLine("")
    $bt2 = [string]([char]96) + [string]([char]96)
    [void]$sb.AppendLine("> **Source of truth:** " + $bt2 + ".claude/commands/" + $name + ".md" + $bt2 + " - regenerate via " + $bt2 + "scripts/convert-commands-to-skills.ps1" + $bt2 + " (do not hand-edit this file).")

    $skillDir = Join-Path $destRoot $name
    if (-not (Test-Path $skillDir)) { New-Item -ItemType Directory -Force -Path $skillDir | Out-Null }
    $outPath = Join-Path $skillDir "SKILL.md"

    $existed = Test-Path $outPath
    $oldSize = if ($existed) { (Get-Item $outPath).Length } else { 0 }

    [System.IO.File]::WriteAllText($outPath, $sb.ToString(), (New-Object System.Text.UTF8Encoding $false))

    $newSize = (Get-Item $outPath).Length
    $tag = if ($existed) { ($oldSize.ToString() + " -> " + $newSize.ToString() + " bytes") } else { ("new, " + $newSize.ToString() + " bytes") }
    $results += ("OK " + $name + ".md (" + $tag + ")")
}

$results | ForEach-Object { Write-Host $_ }
Write-Host ""
Write-Host "------------------------------------------"
Write-Host ("Converted: " + $results.Count + " file(s)")
if ($warnings.Count -gt 0) {
    Write-Host ""
    Write-Host "Warnings:"
    $warnings | ForEach-Object { Write-Host ("  - " + $_) }
} else {
    Write-Host "No warnings."
}
