# convert-skills-to-copilot.ps1
# Phase 4 of EPMICMPAT-236.
# Converts .claude/skills/*/SKILL.md to .copilot/skills/*/SKILL.md for Copilot CLI.
# Pure format adapter - does NOT modify any source files.

$ErrorActionPreference = "Stop"
$repoRoot = "C:\Users\JagannathNayak\Desktop\EPAM-PBE\EPAM-Spring7\edgefabric"
$srcRoot  = Join-Path $repoRoot ".claude\skills"
$dstRoot  = Join-Path $repoRoot ".copilot\skills"

if (-not (Test-Path $dstRoot)) {
    New-Item -ItemType Directory -Path $dstRoot -Force | Out-Null
}

$converted = 0
$warnings  = @()

# Process every <skill>/SKILL.md under .claude/skills/
Get-ChildItem -Path $srcRoot -Directory | ForEach-Object {
    $skillName = $_.Name
    $srcPath   = Join-Path $_.FullName "SKILL.md"
    if (-not (Test-Path $srcPath)) {
        $warnings += ("[" + $skillName + "] No SKILL.md found - skipped.")
        return
    }
    $dstSkillDir = Join-Path $dstRoot $skillName
    if (-not (Test-Path $dstSkillDir)) {
        New-Item -ItemType Directory -Path $dstSkillDir -Force | Out-Null
    }
    $dstPath = Join-Path $dstSkillDir "SKILL.md"
    $raw     = Get-Content -Path $srcPath -Raw -Encoding UTF8

    if ($raw -notmatch "(?s)^---\r?\n(.*?)\r?\n---\r?\n(.*)$") {
        $warnings += ("[" + $skillName + "] No frontmatter detected - copied as-is.")
        Set-Content -Path $dstPath -Value $raw -Encoding UTF8 -NoNewline
        $converted++
        return
    }
    $fmRaw = $matches[1]
    $body  = $matches[2]

    # Parse frontmatter
    $fmLines = $fmRaw -split "\r?\n"
    $sName   = $null
    $sDesc   = $null

    foreach ($line in $fmLines) {
        if ($line -match "^name:\s*(.+)$")             { $sName = $matches[1].Trim() }
        elseif ($line -match "^description:\s*(.+)$")  { $sDesc = $matches[1].Trim() }
        # type, invoked_by, human_command -> dropped (Claude Code-specific)
    }

    if (-not $sName) { $sName = $skillName }

    $newFm = "---`nname: " + $sName + "`n"
    if ($sDesc) { $newFm += "description: " + $sDesc + "`n" }
    $newFm += "---`n"

    # Body: rewrite mcp__server__tool to server-tool (sonar -> sonarqube special case)
    $newBody = $body
    $newBody = [regex]::Replace($newBody, 'mcp__sonar(qube)?__([a-zA-Z0-9_]+)', 'sonarqube-$2')
    $newBody = [regex]::Replace($newBody, 'mcp__([a-zA-Z0-9]+)__([a-zA-Z0-9_]+)', '$1-$2')

    $footerLine1 = "`n---`n`n"
    $footerLine2 = "> **Note (EPMICMPAT-236):** This file is the GitHub Copilot CLI variant of ``.claude/skills/" + $skillName + "/SKILL.md``. "
    $footerLine3 = "The original Claude Code skill file is the source of truth - when steps change, edit ``.claude/skills/" + $skillName + "/SKILL.md`` first, then re-run ``scripts/convert-skills-to-copilot.ps1``. "
    $footerLine4 = "Frontmatter fields ``type``, ``invoked_by``, ``human_command`` are dropped (Copilot CLI ignores them); MCP tool naming is normalized.`n"
    $footer = $footerLine1 + $footerLine2 + $footerLine3 + $footerLine4

    $output = $newFm + $newBody.TrimEnd() + "`n" + $footer

    Set-Content -Path $dstPath -Value $output -Encoding UTF8 -NoNewline
    $converted++
    $newSize = (Get-Item $dstPath).Length
    $srcSize = (Get-Item $srcPath).Length
    Write-Host ("OK " + $skillName + "/SKILL.md (" + $srcSize + " -> " + $newSize + " bytes)")
}

# Also convert SKILLS_REGISTRY.md (rewrite paths .claude/skills -> .copilot/skills)
$registrySrc = Join-Path $srcRoot "SKILLS_REGISTRY.md"
$registryDst = Join-Path $dstRoot "SKILLS_REGISTRY.md"
if (Test-Path $registrySrc) {
    $r = Get-Content -Path $registrySrc -Raw -Encoding UTF8
    $r = $r -replace '\.claude/skills/', '.copilot/skills/'
    $regFooter = "`n`n---`n`n> **Note (EPMICMPAT-236):** Mirror of ``.claude/skills/SKILLS_REGISTRY.md`` for Copilot CLI. Paths point to ``.copilot/skills/``. Source of truth is the ``.claude/`` version.`n"
    Set-Content -Path $registryDst -Value ($r.TrimEnd() + $regFooter) -Encoding UTF8 -NoNewline
    Write-Host "OK SKILLS_REGISTRY.md (paths rewritten to .copilot/skills/)"
}

Write-Host ""
Write-Host "------------------------------------------"
Write-Host ("Converted: " + $converted + " skill file(s)")
if ($warnings.Count -gt 0) {
    Write-Host "Warnings:"
    $warnings | ForEach-Object { Write-Host ("  ! " + $_) }
} else {
    Write-Host "No warnings."
}
