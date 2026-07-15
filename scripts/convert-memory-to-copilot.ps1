# scripts/convert-memory-to-copilot.ps1
# Mirrors .claude/agent-memory/<old-name>/ to .copilot/memory/<new-name>/
# Renames legacy agent folders to current Copilot agent names.
# Idempotent - safe to re-run.

$ErrorActionPreference = "Stop"

$repoRoot = Split-Path -Parent $PSScriptRoot
$srcRoot  = Join-Path $repoRoot ".claude\agent-memory"
$destRoot = Join-Path $repoRoot ".copilot\memory"

if (-not (Test-Path $srcRoot)) { throw "Source not found: $srcRoot" }
if (-not (Test-Path $destRoot)) { New-Item -ItemType Directory -Force -Path $destRoot | Out-Null }

# Map .claude/ legacy agent folder names to current .copilot/ agent names
$nameMap = @{
    "devops-specialist"   = "pipeline-ops"
    "tdd-test-architect"  = "tester"
    "guardian"            = "guardian"
    "code-specialist"     = "coder"
    "story-manager"       = "analyst"
    "quality-specialist"  = "guardian"
    "atlas-orchestrator"  = "_skip_"
}

# Header titles inside MEMORY.md to rewrite (old -> new)
$titleMap = @{
    "DevOps Specialist Memory"     = "Pipeline Ops (DevOps) Memory"
    "TDD Test Architect Memory"    = "Tester Memory"
    "Code Specialist Memory"       = "Coder Memory"
    "Story Manager Memory"         = "Analyst (Story Manager) Memory"
    "Quality Specialist Memory"    = "Guardian (Quality) Memory"
}

$copied = @()
$warnings = @()

Get-ChildItem -Path $srcRoot -Directory | ForEach-Object {
    $oldName = $_.Name

    if (-not $nameMap.ContainsKey($oldName)) {
        $warnings += ("No name mapping for '" + $oldName + "' - copying as-is.")
        $newName = $oldName
    } else {
        $newName = $nameMap[$oldName]
    }

    if ($newName -eq "_skip_") { return }

    # Skip if source folder is empty (no files to mirror)
    if (-not (Get-ChildItem -Path $_.FullName -File)) { return }

    $destDir = Join-Path $destRoot $newName
    if (-not (Test-Path $destDir)) { New-Item -ItemType Directory -Force -Path $destDir | Out-Null }

    Get-ChildItem -Path $_.FullName -File | ForEach-Object {
        $srcFile = $_.FullName
        $rawBody = Get-Content -Raw -Encoding UTF8 $srcFile

        # Rewrite the H1 title if it's MEMORY.md
        $body = $rawBody
        if ($_.Name -eq "MEMORY.md") {
            foreach ($k in $titleMap.Keys) {
                $body = $body -replace ("# " + [regex]::Escape($k)), ("# " + $titleMap[$k])
            }
        }

        # Append source-of-truth footer (only if not already present)
        $footer = "`r`n---`r`n`r`n> **Source of truth:** ``.claude/agent-memory/" + $oldName + "/" + $_.Name + "`` - regenerate via ``scripts/convert-memory-to-copilot.ps1``."
        if ($body -notlike "*Source of truth:*agent-memory*") {
            $body = $body.TrimEnd() + $footer + "`r`n"
        }

        $outPath = Join-Path $destDir $_.Name
        $existed = Test-Path $outPath
        $oldSize = if ($existed) { (Get-Item $outPath).Length } else { 0 }
        [System.IO.File]::WriteAllText($outPath, $body, (New-Object System.Text.UTF8Encoding $false))
        $newSize = (Get-Item $outPath).Length
        $tag = if ($existed) { ($oldSize.ToString() + " -> " + $newSize.ToString() + " bytes") } else { ("new, " + $newSize.ToString() + " bytes") }
        $copied += ("OK " + $newName + "/" + $_.Name + " (" + $tag + ")  [from " + $oldName + "/]")
    }
}

# Write a registry file
$reg = New-Object System.Text.StringBuilder
[void]$reg.AppendLine("# Atlas Agent Memory Registry (Copilot CLI variant)")
[void]$reg.AppendLine("")
[void]$reg.AppendLine("Persistent project knowledge for agents - facts, gotchas, recurring fixes, deployment quirks. Each agent reads its own ``MEMORY.md`` at the start of a task and may reference linked project notes.")
[void]$reg.AppendLine("")
[void]$reg.AppendLine("## Layout")
[void]$reg.AppendLine("")
[void]$reg.AppendLine("``````")
[void]$reg.AppendLine(".copilot/memory/")
foreach ($d in (Get-ChildItem $destRoot -Directory | Sort-Object Name)) {
    [void]$reg.AppendLine("  " + $d.Name + "/")
    foreach ($f in (Get-ChildItem $d.FullName -File | Sort-Object Name)) {
        [void]$reg.AppendLine("    " + $f.Name)
    }
}
[void]$reg.AppendLine("``````")
[void]$reg.AppendLine("")
[void]$reg.AppendLine("## Folder name mapping (legacy -> current)")
[void]$reg.AppendLine("")
[void]$reg.AppendLine("| .claude legacy | .copilot current |")
[void]$reg.AppendLine("|---|---|")
foreach ($k in ($nameMap.Keys | Sort-Object)) {
    [void]$reg.AppendLine("| " + $k + " | " + $nameMap[$k] + " |")
}
[void]$reg.AppendLine("")
[void]$reg.AppendLine("> **Source of truth:** ``.claude/agent-memory/`` - regenerate this whole tree via ``scripts/convert-memory-to-copilot.ps1`` (do not hand-edit ``.copilot/memory/``).")

[System.IO.File]::WriteAllText((Join-Path $destRoot "README.md"), $reg.ToString(), (New-Object System.Text.UTF8Encoding $false))

$copied | ForEach-Object { Write-Host $_ }
Write-Host ""
Write-Host "------------------------------------------"
Write-Host ("Mirrored: " + $copied.Count + " file(s)")
if ($warnings.Count -gt 0) {
    Write-Host "Warnings:"
    $warnings | ForEach-Object { Write-Host ("  - " + $_) }
} else {
    Write-Host "No warnings."
}
