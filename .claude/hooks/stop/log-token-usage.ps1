# ============================================================
# STOP-HOOK: log-token-usage
# Fires at the end of every Claude Code turn.
# 1. Reads the main session transcript → logs as "main"
# 2. Scans {sessionDir}/subagents/ → logs one entry per
#    agentType found there (analyst, coder, guardian, etc.)
# Each entry is cumulative for the session to date.
# ============================================================

$rawInput = [Console]::In.ReadToEnd()

try {
    $hookInput = $rawInput | ConvertFrom-Json
} catch {
    exit 0
}

$sessionId      = if ($hookInput.PSObject.Properties["session_id"])      { $hookInput.session_id }      else { "unknown" }
$transcriptPath = if ($hookInput.PSObject.Properties["transcript_path"]) { $hookInput.transcript_path } else { "" }

# ── Helpers ──────────────────────────────────────────────────────────────────

function Sum-Tokens($jsonlPath) {
    $r = @{ input=0; output=0; cacheRead=0; cacheCreate=0 }
    if (-not (Test-Path $jsonlPath)) { return $r }
    # Deduplicate streaming events: group by message id, keep highest output_tokens per id.
    # Each API call emits multiple lines (streaming chunks) with the same cumulative usage values;
    # summing all lines massively overcounts cache_creation tokens.
    $byMsgId = @{}
    Get-Content $jsonlPath | ForEach-Object {
        try {
            $ev = $_ | ConvertFrom-Json
            $u = $null; $msgId = $null
            if ($ev.PSObject.Properties["usage"]) {
                $u = $ev.usage
                if ($ev.PSObject.Properties["uuid"]) { $msgId = $ev.uuid }
            } elseif ($ev.PSObject.Properties["message"] -and
                      $ev.message.PSObject.Properties["usage"]) {
                $u = $ev.message.usage
                if ($ev.message.PSObject.Properties["id"]) { $msgId = $ev.message.id }
            }
            if ($u -and $msgId) {
                $outVal = if ($u.PSObject.Properties["output_tokens"]) { [int]$u.output_tokens } else { 0 }
                if (-not $byMsgId.ContainsKey($msgId) -or $outVal -gt $byMsgId[$msgId].output) {
                    $byMsgId[$msgId] = @{ u = $u; output = $outVal }
                }
            }
        } catch { }
    }
    foreach ($entry in $byMsgId.Values) {
        $u = $entry.u
        if ($u.PSObject.Properties["input_tokens"])                { $r.input       += [int]$u.input_tokens }
        if ($u.PSObject.Properties["output_tokens"])               { $r.output      += [int]$u.output_tokens }
        if ($u.PSObject.Properties["cache_read_input_tokens"])     { $r.cacheRead   += [int]$u.cache_read_input_tokens }
        if ($u.PSObject.Properties["cache_creation_input_tokens"]) { $r.cacheCreate += [int]$u.cache_creation_input_tokens }
    }
    return $r
}

function Count-ToolCalls($jsonlPath) {
    $count = 0
    if (-not (Test-Path $jsonlPath)) { return $count }
    Get-Content $jsonlPath | ForEach-Object {
        try {
            $ev = $_ | ConvertFrom-Json
            $content = $null
            if ($ev.PSObject.Properties["message"] -and $ev.message.PSObject.Properties["content"]) {
                $content = $ev.message.content
            } elseif ($ev.PSObject.Properties["content"]) {
                $content = $ev.content
            }
            if ($content -is [array]) {
                $count += ($content | Where-Object { $_.PSObject.Properties["type"] -and $_.type -eq "tool_use" }).Count
            }
        } catch { }
    }
    return $count
}

function First-UserMessage($jsonlPath) {
    if (-not (Test-Path $jsonlPath)) { return "" }
    $result = ""
    Get-Content $jsonlPath | ForEach-Object {
        if ($result) { return }
        try {
            $ev = $_ | ConvertFrom-Json
            $role = ""; $text = ""
            if ($ev.PSObject.Properties["message"]) {
                $msg = $ev.message
                if ($msg.PSObject.Properties["role"])    { $role = $msg.role }
                if ($msg.PSObject.Properties["content"]) {
                    $c = $msg.content
                    if ($c -is [string])  { $text = $c }
                    elseif ($c -is [array]) {
                        $text = ($c | Where-Object { $_.type -eq "text" } |
                                     Select-Object -ExpandProperty text -First 1)
                    }
                }
            } elseif ($ev.PSObject.Properties["content"] -and $ev.PSObject.Properties["role"]) {
                $role = $ev.role
                if ($ev.content -is [string]) { $text = $ev.content }
            }
            if ($role -eq "user" -and $text) {
                $clean = ($text -replace '\s+', ' ').Trim()
                $result = if ($clean.Length -gt 120) { $clean.Substring(0,120) + "..." } else { $clean }
            }
        } catch { }
    }
    return $result
}

function Write-LogEntry($logFile, $sessionId, $agentName, $task, $tok, $toolCalls) {
    $totalCtx = $tok.input + $tok.cacheCreate + $tok.cacheRead
    $record = [ordered]@{
        timestamp             = (Get-Date -Format "yyyy-MM-ddTHH:mm:ss")
        session_id            = $sessionId
        agent                 = $agentName
        task                  = $task
        input_tokens          = $tok.input
        output_tokens         = $tok.output
        cache_read_tokens     = $tok.cacheRead
        cache_creation_tokens = $tok.cacheCreate
        total_tokens          = $tok.input + $tok.output
        total_context         = $totalCtx
        tool_calls            = $toolCalls
    }
    [PSCustomObject]$record | ConvertTo-Json -Compress | Add-Content -Path $logFile -Encoding UTF8
}

# ── Resolve paths ─────────────────────────────────────────────────────────────

$repoRoot    = Split-Path -Parent (Split-Path -Parent (Split-Path -Parent $PSScriptRoot))
$logDir      = Join-Path $repoRoot ".claude\logs"
$logFile     = Join-Path $logDir "token-usage.jsonl"

if (-not (Test-Path $logDir)) {
    New-Item -ItemType Directory -Path $logDir -Force | Out-Null
}

# Session directory sits beside the transcript: strip the .jsonl extension
$sessionDir  = if ($transcriptPath -match '\.jsonl$') {
                   $transcriptPath -replace '\.jsonl$', ''
               } else { "" }

$subagentDir = if ($sessionDir) { Join-Path $sessionDir "subagents" } else { "" }

# ── 1. Log main session ───────────────────────────────────────────────────────

if ($transcriptPath -and (Test-Path $transcriptPath)) {
    $mainTok   = Sum-Tokens $transcriptPath
    $mainTask  = First-UserMessage $transcriptPath
    $mainTools = Count-ToolCalls $transcriptPath
    Write-LogEntry $logFile $sessionId "main" $mainTask $mainTok $mainTools
}

# ── 2. Log sub-agents (grouped by agentType, cumulative) ─────────────────────

if ($subagentDir -and (Test-Path $subagentDir)) {
    # collect agentType → aggregated tokens + description
    $byType = @{}

    Get-ChildItem -Path $subagentDir -Filter "*.meta.json" | ForEach-Object {
        try {
            $meta      = Get-Content $_.FullName | ConvertFrom-Json
            $agentType = if ($meta.PSObject.Properties["agentType"]) { $meta.agentType.ToLower() } else { "subagent" }
            $desc      = if ($meta.PSObject.Properties["description"]) { $meta.description } else { "" }

            # corresponding transcript
            $txPath = $_.FullName -replace '\.meta\.json$', '.jsonl'
            $tok    = Sum-Tokens $txPath

            $toolCount = Count-ToolCalls $txPath

            if (-not $byType.ContainsKey($agentType)) {
                $byType[$agentType] = @{ input=0; output=0; cacheRead=0; cacheCreate=0; toolCalls=0; tasks=@() }
            }
            $byType[$agentType].input       += $tok.input
            $byType[$agentType].output      += $tok.output
            $byType[$agentType].cacheRead   += $tok.cacheRead
            $byType[$agentType].cacheCreate += $tok.cacheCreate
            $byType[$agentType].toolCalls   += $toolCount
            if ($desc) { $byType[$agentType].tasks += $desc }
        } catch { }
    }

    foreach ($agentType in $byType.Keys) {
        $agg      = $byType[$agentType]
        $taskList = ($agg.tasks | Select-Object -Unique) -join " | "
        $clean    = if ($taskList.Length -gt 120) { $taskList.Substring(0,120) + "..." } else { $taskList }
        $tok      = @{ input=$agg.input; output=$agg.output; cacheRead=$agg.cacheRead; cacheCreate=$agg.cacheCreate }
        Write-LogEntry $logFile $sessionId $agentType $clean $tok $agg.toolCalls
    }
}

exit 0
