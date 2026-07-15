###############################################################
#  EdgeFabric — Rebalancing Smoke Test
#  Run from project root:  .\test-rebalancing.ps1
###############################################################

$LB  = "http://localhost:8080"
$RS  = "http://localhost:8085"
$N1  = "http://localhost:8081"
$N2  = "http://localhost:8082"
$N3  = "http://localhost:8083"

function Header($msg) {
    Write-Host "`n══════════════════════════════════════════" -ForegroundColor Cyan
    Write-Host "  $msg" -ForegroundColor Cyan
    Write-Host "══════════════════════════════════════════" -ForegroundColor Cyan
}

function KeysOn($label, $url) {
    try {
        $r = Invoke-RestMethod "$url/internal/rebalance/keys?rangeStart=0&rangeEnd=4294967295&limit=9999" -ErrorAction Stop
        Write-Host "  $label : $($r.keys.Count) keys" -ForegroundColor Yellow
        return $r.keys.Count
    } catch {
        Write-Host "  $label : unreachable" -ForegroundColor Red
        return 0
    }
}

# ── STEP 1: Write 30 keys via the Load Balancer ─────────────────
Header "STEP 1 — Writing 30 test keys through Load Balancer"
$written = 0
1..30 | ForEach-Object {
    $key = "rebalance-test-$_"
    try {
        Invoke-RestMethod -Method PUT "$LB/cache/smoketest/space/$key" `
            -ContentType "text/plain" -Body "value-$_" -ErrorAction Stop | Out-Null
        $written++
    } catch {
        Write-Host "  PUT $key FAILED: $_" -ForegroundColor Red
    }
}
Write-Host "  Wrote $written / 30 keys" -ForegroundColor Green

# ── STEP 2: Show key distribution BEFORE rebalance ──────────────
Header "STEP 2 — Key distribution BEFORE adding new node"
Write-Host "  (With RF=3, each key is on 3 nodes, so totals overlap)" -ForegroundColor DarkGray
$b1 = KeysOn "node-1 (:8081)" $N1
$b2 = KeysOn "node-2 (:8082)" $N2
$b3 = KeysOn "node-3 (:8083)" $N3

# ── STEP 3: Remove old node-4 and add a fresh one ───────────────
Header "STEP 3 — Adding a new 4th cache node"
docker stop cache-node-4 2>&1 | Out-Null
docker rm   cache-node-4 2>&1 | Out-Null

# Get the image name built by docker compose
$img = docker images --format "{{.Repository}}" | Select-String "cache-node-service" | Select-Object -First 1
if (-not $img) {
    $img = docker images --format "{{.Repository}}:{{.Tag}}" | Select-String "edgefabric" | Select-Object -First 1
}
Write-Host "  Using image: $img"

docker run -d --name cache-node-4 `
  --network edgefabric_edgefabric-network `
  -e SERVER_PORT=8084 `
  -e SWIM_NODE_ID=node-4 `
  -e SWIM_SWIM_PORT=9084 `
  -e SWIM_HTTP_PORT=8084 `
  -e SWIM_BIND_ADDRESS=0.0.0.0 `
  -e SWIM_ADVERTISE_ADDRESS=cache-node-4 `
  -e NODE_HOST=cache-node-4 `
  -e "REGISTRY_URL=http://service-registry:8090/registry/nodes" `
  -e "SWIM_SEED_NODES_0=http://cache-node-1:8081" `
  -e "SWIM_SEED_NODES_1=http://cache-node-2:8082" `
  -e "SWIM_SEED_NODES_2=http://cache-node-3:8083" `
  -e WAL_FILE_PATH=./data/cache.wal `
  "$img" 2>&1 | Out-Null

Write-Host "  cache-node-4 started. Waiting 5s for it to register..." -ForegroundColor Green
Start-Sleep 5

# ── STEP 4: Watch rebalance happen ──────────────────────────────
Header "STEP 4 — Watching rebalance (polls every 2s, max 60s)"
$deadline = (Get-Date).AddSeconds(60)
$done = $false
while ((Get-Date) -lt $deadline) {
    try {
        $s = Invoke-RestMethod "$RS/internal/rebalance/status" -ErrorAction Stop
        $pct = [math]::Round($s.progress * 100)
        $state = $s.clusterState
        Write-Host "  $(Get-Date -Format 'HH:mm:ss')  State=$state  Tasks=$($s.completedTasks)/$($s.totalTasks)  Keys=$($s.keysTransferred)  $pct%" -ForegroundColor $(if ($state -eq "NORMAL" -and $s.totalTasks -gt 0) {"Green"} else {"Yellow"})
        if ($state -eq "NORMAL" -and $s.totalTasks -gt 0 -and $s.completedTasks -eq $s.totalTasks) {
            $done = $true; break
        }
    } catch {
        Write-Host "  rebalance-service not ready yet..." -ForegroundColor DarkGray
    }
    Start-Sleep 2
}
if (-not $done) { Write-Host "  (still running — continuing to verify keys)" -ForegroundColor DarkYellow }

# ── STEP 5: Show key distribution AFTER rebalance ───────────────
Header "STEP 5 — Key distribution AFTER rebalance"
$a1 = KeysOn "node-1 (:8081)" $N1
$a2 = KeysOn "node-2 (:8082)" $N2
$a3 = KeysOn "node-3 (:8083)" $N3
# node-4 has no host port — check via docker exec
$raw4 = docker exec cache-node-4 sh -c "curl -s 'http://localhost:8084/internal/rebalance/keys?rangeStart=0&rangeEnd=4294967295&limit=9999'" 2>&1
try { $a4 = ($raw4 | ConvertFrom-Json).keys.Count } catch { $a4 = 0 }
Write-Host "  node-4 (internal) : $a4 keys" -ForegroundColor Yellow

# ── STEP 6: Read all 30 keys back ───────────────────────────────
Header "STEP 6 — Reading all 30 keys back through Load Balancer"
$hits = 0; $misses = 0
1..30 | ForEach-Object {
    $key = "rebalance-test-$_"
    try {
        Invoke-RestMethod "$LB/cache/smoketest/space/$key" -ErrorAction Stop | Out-Null
        $hits++
    } catch {
        Write-Host "  MISS: $key" -ForegroundColor Red
        $misses++
    }
}
Write-Host "  Hits: $hits / 30   Misses: $misses / 30" -ForegroundColor $(if ($misses -eq 0) {"Green"} else {"Red"})

# ── SUMMARY ─────────────────────────────────────────────────────
Header "SUMMARY"
$status = Invoke-RestMethod "$RS/internal/rebalance/status"
Write-Host "  Rebalance state    : $($status.clusterState)" -ForegroundColor $(if ($status.clusterState -eq "NORMAL") {"Green"} else {"Yellow"})
Write-Host "  Tasks completed    : $($status.completedTasks) / $($status.totalTasks)"
Write-Host "  Failed tasks       : $($status.failedTasks)" -ForegroundColor $(if ($status.failedTasks -eq 0) {"Green"} else {"Red"})
Write-Host "  Keys transferred   : $($status.keysTransferred)"
Write-Host "  Bytes via RS       : $($status.bytesTransferred)  ← should be 0 (coordinator-only)" -ForegroundColor $(if ($status.bytesTransferred -eq 0) {"Green"} else {"Red"})
Write-Host "  Read test          : $hits hits, $misses misses" -ForegroundColor $(if ($misses -eq 0) {"Green"} else {"Red"})

if ($status.clusterState -eq "NORMAL" -and $status.failedTasks -eq 0 -and $misses -eq 0) {
    Write-Host "`n  ✅ REBALANCING IS WORKING CORRECTLY" -ForegroundColor Green
} else {
    Write-Host "`n  ⚠️  Something needs attention — check details above" -ForegroundColor Yellow
}

