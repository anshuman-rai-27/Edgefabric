# convert-workflows-to-playbooks.ps1
# Phase 5 of EPMICMPAT-236.
# Converts .claude/agents/workflows/*.yaml to .copilot/playbooks/*.md for Copilot CLI.
# The orchestrator agent reads these playbooks to drive multi-stage workflows.
# Pure format adapter - does NOT modify any source files.

$ErrorActionPreference = "Stop"
$repoRoot = "C:\Users\JagannathNayak\Desktop\EPAM-PBE\EPAM-Spring7\edgefabric"
$srcDir   = Join-Path $repoRoot ".claude\agents\workflows"
$dstDir   = Join-Path $repoRoot ".copilot\playbooks"

if (-not (Test-Path $dstDir)) {
    New-Item -ItemType Directory -Path $dstDir -Force | Out-Null
}

$converted = 0

Get-ChildItem -Path $srcDir -Filter *.yaml -File | ForEach-Object {
    $srcPath = $_.FullName
    $name    = [IO.Path]::GetFileNameWithoutExtension($_.Name)
    $dstPath = Join-Path $dstDir ($name + ".md")
    $yaml    = Get-Content -Path $srcPath -Raw -Encoding UTF8

    # Extract top-level metadata via regex
    $wfName = if ($yaml -match "(?m)^name:\s*(.+)$")        { $matches[1].Trim() } else { $name }
    $wfDesc = if ($yaml -match "(?m)^description:\s*(.+)$") { $matches[1].Trim() } else { "" }
    $wfCmpx = if ($yaml -match "(?m)^complexity:\s*(.+)$")  { $matches[1].Trim() } else { "n/a" }

    # Count stages
    $stageMatches = [regex]::Matches($yaml, "(?m)^\s{2}-\s+id:\s*(\S+)")
    $stageCount = $stageMatches.Count
    $stageList  = ($stageMatches | ForEach-Object { "  " + ($_.Groups[1].Value) }) -join "`n"

    # Extract stage agents
    $agentMatches = [regex]::Matches($yaml, "(?m)^\s{4}agent:\s*(\S+)")
    $agentList = ($agentMatches | ForEach-Object { $_.Groups[1].Value } | Sort-Object -Unique) -join ", "

    # Build playbook
    $sb = New-Object System.Text.StringBuilder
    [void]$sb.AppendLine("# Playbook: $wfName")
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("> $wfDesc")
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("**Complexity:** ``$wfCmpx``")
    [void]$sb.AppendLine("**Stages:** $stageCount")
    [void]$sb.AppendLine("**Agents involved:** $agentList")
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("## Stage IDs (execution order)")
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine('```')
    [void]$sb.AppendLine($stageList)
    [void]$sb.AppendLine('```')
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("## How the Orchestrator Uses This Playbook")
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("The orchestrator agent in Copilot CLI reads the embedded YAML below and executes it stage by stage:")
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("1. Resolve runtime placeholders (``{state_dir}``, ``{issue_id}``, etc.) from the user request and session context.")
    [void]$sb.AppendLine("2. For each stage, dispatch to the named ``agent`` with the resolved ``prompt``.")
    [void]$sb.AppendLine("3. Honor ``inputs``/``outputs`` contracts - downstream stages consume artifacts from ``state_dir``.")
    [void]$sb.AppendLine("4. Apply ``sprint_update`` to transition the Jira ticket between stages.")
    [void]$sb.AppendLine("5. Stop on first failure unless the stage declares ``continue_on_failure: true``.")
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("## Workflow Definition (source of truth)")
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine('```yaml')
    [void]$sb.Append($yaml.TrimEnd())
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine('```')
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("---")
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("> **Note (EPMICMPAT-236):** This playbook is the GitHub Copilot CLI variant of ``.claude/agents/workflows/$name.yaml``. The original YAML is the source of truth - when stages or prompts change, edit ``.claude/agents/workflows/$name.yaml`` first, then re-run ``scripts/convert-workflows-to-playbooks.ps1``. The orchestrator agent (``.copilot/agents/`` once Phase 6 lands) parses the embedded YAML block at runtime.")

    Set-Content -Path $dstPath -Value $sb.ToString() -Encoding UTF8 -NoNewline
    $converted++
    $newSize = (Get-Item $dstPath).Length
    Write-Host ("OK " + $name + ".md (" + $_.Length + " yaml -> " + $newSize + " md bytes, " + $stageCount + " stages, agents: " + $agentList + ")")
}

Write-Host ""
Write-Host "------------------------------------------"
Write-Host ("Converted: " + $converted + " workflow(s)")
