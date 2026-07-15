# convert-agents-to-copilot.ps1
# Phase 3 of EPMICMPAT-236.
# Converts .claude/agents/*.md to .copilot/agents/*.md for Copilot CLI.
# Pure format adapter - does NOT modify any source files.

$ErrorActionPreference = "Stop"
$repoRoot = "C:\Users\JagannathNayak\Desktop\EPAM-PBE\EPAM-Spring7\edgefabric"
$srcDir   = Join-Path $repoRoot ".claude\agents"
$dstDir   = Join-Path $repoRoot ".copilot\agents"

if (-not (Test-Path $dstDir)) {
    New-Item -ItemType Directory -Path $dstDir -Force | Out-Null
}

$modelMap = @{
    "sonnet" = "claude-sonnet-4.5"
    "opus"   = "claude-opus-4.6"
    "haiku"  = "claude-haiku-4.5"
}

$converted = 0
$warnings  = @()

Get-ChildItem -Path $srcDir -Filter *.md -File | ForEach-Object {
    $srcPath  = $_.FullName
    $name     = [IO.Path]::GetFileNameWithoutExtension($_.Name)
    $dstPath  = Join-Path $dstDir $_.Name
    $raw      = Get-Content -Path $srcPath -Raw -Encoding UTF8

    if ($raw -notmatch "(?s)^---\r?\n(.*?)\r?\n---\r?\n(.*)$") {
        $warnings += ("[" + $name + "] No frontmatter detected - copied as-is.")
        Set-Content -Path $dstPath -Value $raw -NoNewline
        $converted++
        return
    }
    $fmRaw = $matches[1]
    $body  = $matches[2]

    $fmLines    = $fmRaw -split "\r?\n"
    $agentName  = $null
    $agentDesc  = $null
    $agentModel = $null

    foreach ($line in $fmLines) {
        if ($line -match "^name:\s*(.+)$")             { $agentName  = $matches[1].Trim() }
        elseif ($line -match "^description:\s*(.+)$")  { $agentDesc  = $matches[1].Trim() }
        elseif ($line -match "^model:\s*(.+)$")        { $agentModel = $matches[1].Trim().ToLower() }
    }

    if (-not $agentName) { $agentName = $name }

    $copilotModel = $null
    if ($agentModel -and $modelMap.ContainsKey($agentModel)) {
        $copilotModel = $modelMap[$agentModel]
    } elseif ($agentModel) {
        $warnings += ("[" + $name + "] Unrecognized model '" + $agentModel + "' - model line omitted.")
    }

    $newFm = "---`nname: " + $agentName + "`n"
    if ($agentDesc)    { $newFm += "description: " + $agentDesc + "`n" }
    if ($copilotModel) { $newFm += "model: " + $copilotModel + "`n" }
    $newFm += "---`n"

    $newBody = $body
    $newBody = [regex]::Replace($newBody, 'mcp__sonar(qube)?__([a-zA-Z0-9_]+)', 'sonarqube-$2')
    $newBody = [regex]::Replace($newBody, 'mcp__([a-zA-Z0-9]+)__([a-zA-Z0-9_]+)', '$1-$2')

    $footerLine1 = "`n---`n`n"
    $footerLine2 = "> **Note (EPMICMPAT-236):** This file is the GitHub Copilot CLI variant of ``.claude/agents/" + $name + ".md``. "
    $footerLine3 = "The original Claude Code agent file is the source of truth - when business logic changes, edit ``.claude/agents/" + $name + ".md`` first, then re-run ``scripts/convert-agents-to-copilot.ps1``. "
    $footerLine4 = "Frontmatter and tool naming are adapted for Copilot CLI MCP conventions.`n"
    $footer = $footerLine1 + $footerLine2 + $footerLine3 + $footerLine4

    $output = $newFm + $newBody.TrimEnd() + "`n" + $footer

    Set-Content -Path $dstPath -Value $output -Encoding UTF8 -NoNewline
    $converted++
    $newSize = (Get-Item $dstPath).Length
    Write-Host ("OK " + $name + ".md (" + $_.Length + " -> " + $newSize + " bytes)")
}

Write-Host ""
Write-Host "------------------------------------------"
Write-Host ("Converted: " + $converted + " file(s)")
if ($warnings.Count -gt 0) {
    Write-Host "Warnings:"
    $warnings | ForEach-Object { Write-Host ("  ! " + $_) }
} else {
    Write-Host "No warnings."
}
