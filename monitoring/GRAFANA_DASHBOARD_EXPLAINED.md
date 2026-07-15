# Grafana Dashboard — How It Works

This document explains the full data flow behind the **EdgeFabric Atlas Observability** dashboard: how metrics originate in the Java services, how Prometheus collects them, and how Grafana turns them into the panels you see.

---

## The Data Pipeline (End to End)

```
Java Service                Prometheus              Grafana
(Spring Boot)               (time-series DB)        (visualization)

  Micrometer SDK
  registers metrics
  (counters, timers,    ──► /actuator/prometheus ──► scrape every 5s ──► stores as
   gauges, histograms)       (text format)             pull model         time-series
                                                                               │
                                                                               │ PromQL query
                                                                               │ every 5s (auto-refresh)
                                                                               ▼
                                                                         Dashboard panels
```

There are **no logs** displayed in the dashboard — every number you see is a **metric** (a numeric measurement scraped from the services). Logs exist in Docker/Spring logback but are separate from this dashboard.

---

## Step 1 — Metrics Are Born in the Java Services

Every Atlas service uses **Micrometer** (the Spring Boot metrics facade) to register measurements as the code runs. Micrometer is wired in through the `io.micrometer:micrometer-registry-prometheus` dependency.

### What each service registers

**`cache-node-service`** (ports 8081, 8082, 8083):

| Metric name | Type | Where it is registered | What it counts |
|---|---|---|---|
| `cache_operations_total` | Counter | `CacheServiceImpl` | Every read (hit/miss) and write (created/updated/conflict/idempotent) |
| `cache_read_duration_seconds` | Timer/Histogram | `CacheServiceImpl` | Time spent per read operation |
| `cache_write_duration_seconds` | Timer/Histogram | `CacheServiceImpl` | Time spent per write operation |
| `cache_evictions_total` | Counter | `LRUEvictionStrategy` | LRU evictions; `TTLService` adds reason=ttl |
| `cache_ttl_expired_total` | Counter | `TTLService` | Keys removed by TTL expiry |
| `cache_store_size` | Gauge | `ConcurrentMapCacheStore` | Live count of keys in the map |
| `cache_store_bytes` | Gauge | `LRUEvictionStrategy` | Estimated heap bytes used by entries |
| `rebalance_progress` | Gauge | `CacheServiceImpl` | Fill ratio 0–1 (used / max capacity) |
| `swim_probe_duration_seconds` | Timer/Histogram | `FailureDetector` | Time per SWIM UDP health probe |

**`load-balancer-service`** (port 8080):

| Metric name | Type | Where it is registered | What it counts |
|---|---|---|---|
| `lb_operation_duration_seconds` | Timer/Histogram | `ConsistentHashLoadBalancer` | End-to-end read and write time at the LB layer |
| `lb_node_call_duration_seconds` | Timer/Histogram | `RestCacheNodeClient` | Time for each individual HTTP call to a cache node |
| `keys_migrated_total` | Counter | `ConsistentHashLoadBalancer` | Successful quorum-write completions |
| `batch_failures_total` | Counter | `ConsistentHashLoadBalancer` | Individual node write failures within a quorum |
| `http_server_requests_seconds` | Timer/Histogram | Spring Boot auto (Actuator) | All inbound HTTP requests (used for SLO error ratio) |

**`service-registry`** (port 8090): Only Spring Boot auto-instrumentation (JVM, HTTP, health). No custom business metrics.

### Histogram percentiles configuration

For latency panels (p50, p95) to work, each histogram must be configured to publish pre-computed percentile buckets. This is done in each service's `application.properties`:

```properties
# cache-node-service — example
management.metrics.distribution.percentiles[cache_read_duration_seconds]=0.50,0.95
management.metrics.distribution.percentiles-histogram[cache_read_duration_seconds]=true

management.metrics.distribution.percentiles[cache_write_duration_seconds]=0.50,0.95
management.metrics.distribution.percentiles-histogram[cache_write_duration_seconds]=true

management.metrics.distribution.percentiles[swim_probe_duration_seconds]=0.50,0.95
management.metrics.distribution.percentiles-histogram[swim_probe_duration_seconds]=true

# load-balancer-service — example
management.metrics.distribution.percentiles[lb_operation_duration_seconds]=0.50,0.95,0.99
management.metrics.distribution.percentiles-histogram[lb_operation_duration_seconds]=true

management.metrics.distribution.percentiles[lb_node_call_duration_seconds]=0.50,0.95,0.99
management.metrics.distribution.percentiles-histogram[lb_node_call_duration_seconds]=true
```

Setting `percentiles-histogram=true` causes Micrometer to emit the full `_bucket` series (one time-series per `le` label value). Grafana's `histogram_quantile()` function uses these buckets to compute p50/p95 at query time.

---

## Step 2 — Prometheus Scrapes the Services

Prometheus uses a **pull model**: it visits each service's `/actuator/prometheus` endpoint on a schedule and stores the values.

### Scrape configuration (`monitoring/prometheus.yml`)

```yaml
global:
  scrape_interval: 5s       # fetch every 5 seconds
  evaluation_interval: 5s   # re-evaluate alert/recording rules every 5 seconds

scrape_configs:
  - job_name: cache-nodes
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ['cache-node-1:8081']
        labels: { instance: cache-node-1 }
      - targets: ['cache-node-2:8082']
        labels: { instance: cache-node-2 }
      - targets: ['cache-node-3:8083']
        labels: { instance: cache-node-3 }

  - job_name: load-balancer
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ['load-balancer:8080']
        labels: { instance: load-balancer }

  - job_name: service-registry
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ['service-registry:8090']
        labels: { instance: service-registry }
```

Every 5 seconds Prometheus makes an HTTP GET to `/actuator/prometheus` on each target. The response is a Prometheus text-format payload — a flat list of `metric_name{label=value,...} numeric_value timestamp` lines. Prometheus parses this and appends each value to its internal time-series store (TSDB), keyed by metric name + label set. Data is retained for 7 days (`--storage.tsdb.retention.time=7d`).

### What the scraped text looks like

```
# HELP cache_operations_total Total cache operations
# TYPE cache_operations_total counter
cache_operations_total{operation="read",result="hit",instance="cache-node-1"} 12483.0
cache_operations_total{operation="read",result="miss",instance="cache-node-1"} 2104.0
cache_operations_total{operation="write",result="created",instance="cache-node-1"} 4091.0

# HELP cache_read_duration_seconds Cache read latency
# TYPE cache_read_duration_seconds histogram
cache_read_duration_seconds_bucket{le="0.005",instance="cache-node-1"} 11200.0
cache_read_duration_seconds_bucket{le="0.01",instance="cache-node-1"} 12100.0
cache_read_duration_seconds_bucket{le="0.025",instance="cache-node-1"} 12400.0
cache_read_duration_seconds_bucket{le="+Inf",instance="cache-node-1"} 12483.0
cache_read_duration_seconds_count{instance="cache-node-1"} 12483.0
cache_read_duration_seconds_sum{instance="cache-node-1"} 64.2
```

---

## Step 3 — Recording Rules Pre-Compute SLO Ratios

Before alert rules are evaluated, Prometheus runs **recording rules** every 30 seconds. These pre-compute expensive multi-window aggregations into new synthetic metrics, so alerts evaluate instantly without re-computing from raw counters each time.

File: `monitoring/prometheus-alerts.yml` — group `edgefabric_slo_recording_rules`

| Recorded metric | What it computes |
|---|---|
| `slo:lb_error_ratio:rate5m` | HTTP 5xx count / total HTTP count over 5 minutes (load balancer) |
| `slo:lb_error_ratio:rate30m` | Same over 30 minutes |
| `slo:lb_error_ratio:rate1h` | Same over 1 hour |
| `slo:lb_error_ratio:rate6h` | Same over 6 hours |
| `slo:lb_read_slow_ratio:rate5m` | Fraction of reads that exceeded 200ms over 5m |
| `slo:lb_read_slow_ratio:rate30m` | Same over 30 minutes |
| `slo:lb_read_slow_ratio:rate1h` | Same over 1 hour |
| `slo:lb_write_slow_ratio:rate5m` | Fraction of writes that exceeded 500ms over 5m |
| `slo:lb_write_slow_ratio:rate30m` | Same over 30 minutes |
| `slo:lb_write_slow_ratio:rate1h` | Same over 1 hour |
| `cache:hit_ratio:rate5m` | Cache hit count / total read count over 5 minutes |

Example — how `slo:lb_read_slow_ratio:rate5m` is computed:
```promql
1 - (
  sum(rate(lb_operation_duration_seconds_bucket{operation="read",le="0.2"}[5m]))
  /
  sum(rate(lb_operation_duration_seconds_count{operation="read"}[5m]))
)
```
`le="0.2"` is the histogram bucket that counts reads finishing in ≤ 200ms. Dividing by total count gives the fraction that met the SLO. Subtracting from 1 gives the fraction that **violated** it (the burn rate input).

---

## Step 4 — Grafana Connects to Prometheus

### Datasource provisioning (`monitoring/grafana/provisioning/datasources/prometheus.yml`)

```yaml
datasources:
  - name: Prometheus
    type: prometheus
    uid: prometheus          # this UID is referenced in every panel
    access: proxy            # Grafana backend proxies queries to Prometheus
    url: http://prometheus:9090
    isDefault: true
    jsonData:
      timeInterval: "5s"    # matches the Prometheus scrape interval
      httpMethod: POST
```

This file is mounted into the Grafana container at startup. Grafana reads it and automatically registers the Prometheus datasource — no manual UI setup needed.

### Dashboard provisioning (`monitoring/grafana/provisioning/dashboards/dashboard.yml`)

```yaml
providers:
  - name: Atlas Dashboards
    folder: EdgeFabric Atlas
    type: file
    updateIntervalSeconds: 10         # Grafana re-reads the JSON file every 10s
    allowUiUpdates: true
    options:
      path: /etc/grafana/dashboards   # mounted from monitoring/grafana/dashboards/
```

The JSON file `atlas-observability.json` is mounted into that path. Grafana auto-loads it on startup and re-checks every 10 seconds. No import step needed.

---

## Step 5 — The Dashboard Queries Prometheus at Runtime

**Auto-refresh:** The dashboard is configured with `"refresh": "5s"` — Grafana re-executes every panel's PromQL query every 5 seconds. **Time window:** `"time": {"from": "now-15m", "to": "now"}` — you always see the last 15 minutes.

When you open the dashboard, Grafana sends HTTP POST requests to `http://prometheus:9090/api/v1/query_range` for each panel, passing the PromQL expression, start/end timestamps, and step interval.

---

## The 14 Panels — What Each One Shows and Where the Data Comes From

The dashboard is organized into 4 rows.

---

### Row 1 — Latency Percentiles (p50 & p95)

All 6 panels in this row use the same pattern: `histogram_quantile(quantile, sum by (le) (rate(metric_bucket[1m])))`. The `rate()` converts the cumulative histogram bucket counters to a per-second rate over the last 1 minute. `sum by (le)` aggregates across all instances for that bucket boundary. `histogram_quantile(0.95, ...)` returns the value below which 95% of observations fall.

**Panel 16 — LB Operation Latency p50 & p95**
- Source metric: `lb_operation_duration_seconds_bucket` (registered in `ConsistentHashLoadBalancer`)
- Measures: end-to-end time from when the LB receives a read/write request to when it returns the quorum result
- Includes: parallel fan-out to replica nodes + quorum wait time

```promql
-- p50
histogram_quantile(0.50, sum by (le) (rate(lb_operation_duration_seconds_bucket[1m])))
-- p95
histogram_quantile(0.95, sum by (le) (rate(lb_operation_duration_seconds_bucket[1m])))
```

**Panel 17 — LB → Node Call Latency p50 & p95**
- Source metric: `lb_node_call_duration_seconds_bucket` (registered in `RestCacheNodeClient`)
- Measures: time for a single HTTP call from the load balancer to one cache node
- Useful for isolating whether latency is in the network/node, not the LB's quorum logic

**Panel 18 — Cache Read Latency p50 & p95**
- Source metric: `cache_read_duration_seconds_bucket` (registered in `CacheServiceImpl`)
- Filtered by: `instance=~"$cache_node"` — the template variable lets you filter to specific nodes
- Measures: time spent inside the cache node processing a GET request (policy check + store lookup)

**Panel 19 — Cache Write Latency p50 & p95**
- Source metric: `cache_write_duration_seconds_bucket` (registered in `CacheServiceImpl`)
- Filtered by: `instance=~"$cache_node"`
- Measures: time to process a PUT (policy check + WAL write + store put + eviction check + TTL register)

**Panel 20 — SWIM Probe Latency p50 & p95**
- Source metric: `swim_probe_duration_seconds_bucket` (registered in `FailureDetector`)
- Filtered by: `instance=~"$cache_node"`
- Measures: round-trip time of SWIM UDP PING/ACK health probes between nodes
- A rising p95 here signals network degradation between cache nodes before SWIM declares a node suspect

**Panel 21 — HTTP Request Latency p50 & p95**
- Source metric: `http_server_requests_seconds_bucket` (Spring Boot Actuator auto-instrumentation)
- Measures: raw inbound HTTP latency across all services (not filtered to specific service)
- Covers all endpoints: `/cache/{key}`, `/registry/nodes`, `/swim/*`, etc.

---

### Row 2 — Counters: Cache Operations

**Panel 7 — Cache Read Hit vs Miss Rate (req/s)**
- Source metric: `cache_operations_total{operation="read", result="hit|miss"}`
- PromQL: `sum by (instance) (rate(cache_operations_total{operation="read",result="hit",instance=~"$cache_node"}[1m]))`
- Shows: per-node hit and miss rates as separate lines
- Each point = average requests per second over the trailing 1 minute window
- A widening gap between hit and miss lines means the cache is warming up; a narrowing gap signals eviction pressure or a cold start

**Panel 8 — Cache Write Results Rate (req/s)**
- Source metric: `cache_operations_total{operation="write"}`
- PromQL: `sum by (result) (rate(cache_operations_total{operation="write",instance=~"$cache_node"}[1m]))`
- Shows: four write outcomes as separate lines — `created`, `updated`, `conflict`, `idempotent`
- `conflict` spikes indicate concurrent writes arriving with the same version but different values (last-writer-wins applied)
- `idempotent` spikes indicate retry storms (same key+version+body written repeatedly)

**Panel 9 — Eviction Rate — LRU + TTL (evictions/s)**
- Source metrics:
  - `cache_evictions_total{reason="lru"}` — registered in `LRUEvictionStrategy`
  - `cache_evictions_total{reason="ttl"}` — registered in `TTLService`
  - `cache_ttl_expired_total` — also from `TTLService`
- Shows: per-node, per-reason eviction rate
- LRU evictions rise when heap usage crosses the 75% eviction threshold
- TTL evictions are expected background noise; a sudden spike means many keys set with the same TTL expiring simultaneously

**Panel 10 — Cache Store Size — Entries & Bytes per Node**
- Source metrics:
  - `cache_store_size{node_id}` — registered in `ConcurrentMapCacheStore`, updated on every put/remove
  - `cache_store_bytes{node_id}` — registered in `LRUEvictionStrategy`, estimated from Caffeine's `estimatedSize()`
- Shows: absolute current values (not rates) — these are gauges, not counters
- Two y-axes: entry count (left, unit: `short`) and bytes (right, unit: `bytes`)
- A node with `cache_store_bytes` near the 75% heap threshold is about to start LRU evictions

---

### Row 3 — Counters: Load Balancer

**Panel 11 — Cache Keys Written Rate (req/s)**
- Source metric: `keys_migrated_total` (registered in `ConsistentHashLoadBalancer` on each successful quorum write)
- PromQL: `rate(keys_migrated_total[1m])`
- Shows: successful end-to-end write throughput through the LB
- This counter increments once per PUT that achieves quorum — regardless of how many replica nodes were written

**Panel 12 — Node Write Failures Rate (req/s)**
- Source metric: `batch_failures_total` (registered in `ConsistentHashLoadBalancer` when an individual replica node fails during a write)
- PromQL: `rate(batch_failures_total[1m])` — displayed in red
- Shows: per-second rate of individual node-level write failures
- This being non-zero is normal if one node is temporarily slow; it becomes a concern if it persists or if `keys_migrated_total` drops simultaneously (quorum lost)

---

### Row 4 — Aggregated Stats (Gauge + Stat panels)

**Panel 13 — Cache Hit Rate (gauge, 5-min avg)**
- Source metric: `cache_operations_total`
- PromQL:
  ```promql
  sum(rate(cache_operations_total{operation="read",result="hit"}[5m]))
  /
  clamp_min(sum(rate(cache_operations_total{operation="read"}[5m])), 0.001)
  ```
- `clamp_min(..., 0.001)` prevents division by zero when there is no read traffic
- Threshold colors: red < 50%, orange 50–80%, green ≥ 80%
- This is the same formula as the `cache:hit_ratio:rate5m` recording rule used by the `SLO_CacheHitRateLow` alert

**Panel 14 — Cache Fill Ratio (gauge)**
- Source metric: `rebalance_progress` (a gauge in `CacheServiceImpl` = `currentSize / maxCapacity`, range 0–1)
- PromQL: `avg(rebalance_progress{instance=~"$cache_node"})` — averages across selected nodes
- Threshold colors: green < 70%, orange 70–90%, red ≥ 90%
- A fill ratio above 0.75 means LRU evictions are actively running

**Panel 15 — Total Evictions — last 5 min (stat)**
- Source metric: `cache_evictions_total`
- PromQL: `sum(increase(cache_evictions_total{instance=~"$cache_node"}[5m]))`
- `increase()` is the total increment of the counter over 5 minutes (not a per-second rate)
- Threshold colors: green < 10, orange 10–50, red ≥ 50
- Background color changes with the threshold (colorMode: background in the panel config)

---

## The Template Variable — Cache Node Filter

At the top of the dashboard is a dropdown called **Cache Node Filter**.

```json
{
  "name": "cache_node",
  "type": "query",
  "query": "label_values(cache_operations_total, instance)",
  "multi": true,
  "includeAll": true,
  "allValue": ".*"
}
```

- Grafana runs `label_values(cache_operations_total, instance)` against Prometheus to discover which `instance` label values exist. This auto-populates as `cache-node-1`, `cache-node-2`, `cache-node-3`.
- `multi: true` lets you select multiple nodes at once.
- `includeAll: true` adds an "All" option that matches every node (`allValue: ".*"` is used as a regex).
- All cache-node panels use `{instance=~"$cache_node"}` which injects the selected value as a regex filter. Selecting "cache-node-2" only shows data from that node. Selecting "All" shows data from all three.
- LB panels (panels 16, 17, 21) do not use `$cache_node` because they scrape the load balancer, not the cache nodes.

---

## How the SLO Alerts Relate to the Dashboard

The SLO recording rules and alert rules in `monitoring/prometheus-alerts.yml` use the same underlying metrics as the dashboard panels, but they evaluate in Prometheus — not in Grafana.

| Alert | Related panel | Threshold |
|---|---|---|
| `SLO_AvailabilityFastBurn` | Panel 21 (HTTP latency) | 5xx rate > 1.44% sustained 2 min |
| `SLO_AvailabilitySlowBurn` | Panel 21 | 5xx rate > 0.6% sustained 5 min |
| `SLO_ReadLatencyFastBurn` | Panel 16 / Panel 18 | >72% of reads exceed 200ms |
| `SLO_ReadLatencySlowBurn` | Panel 16 / Panel 18 | >30% of reads exceed 200ms |
| `SLO_WriteLatencyFastBurn` | Panel 16 / Panel 19 | >72% of writes exceed 500ms |
| `SLO_WriteLatencySlowBurn` | Panel 16 / Panel 19 | >30% of writes exceed 500ms |
| `SLO_CacheHitRateLow` | Panel 13 | Hit rate < 80% for 5 min |

Currently `alertmanagers: []` in `prometheus.yml` — alerts fire in Prometheus but are not routed anywhere. They appear in the Prometheus UI at `http://localhost:9090/alerts` but do not produce notifications or trigger automated responses. (This is the gap that the planned Agentic Ops service will close.)

---

## Docker-Compose Wiring

```yaml
# prometheus scrapes the 5 services in the edgefabric-network
prometheus:
  image: prom/prometheus:v2.51.2
  volumes:
    - ./monitoring/prometheus.yml:/etc/prometheus/prometheus.yml:ro
    - ./monitoring/prometheus-alerts.yml:/etc/prometheus/alerts.yml:ro
  command:
    - --config.file=/etc/prometheus/prometheus.yml
    - --storage.tsdb.retention.time=7d

# grafana reads its provisioning config at startup
grafana:
  image: grafana/grafana:10.4.2
  volumes:
    - ./monitoring/grafana/provisioning:/etc/grafana/provisioning:ro
    - ./monitoring/grafana/dashboards:/etc/grafana/dashboards:ro
  environment:
    - GF_DASHBOARDS_DEFAULT_HOME_DASHBOARD_PATH=/etc/grafana/dashboards/atlas-observability.json
```

All containers share the `edgefabric-network` Docker bridge network, which is why `prometheus.yml` can refer to targets by container name (`cache-node-1:8081`) and `datasources/prometheus.yml` can point to `http://prometheus:9090`.

---

## Quick Reference — URLs When Running

| Service | URL |
|---|---|
| Grafana dashboard | http://localhost:3000 |
| Prometheus UI | http://localhost:9090 |
| Prometheus alerts | http://localhost:9090/alerts |
| Prometheus targets (scrape status) | http://localhost:9090/targets |
| Raw metrics — cache-node-1 | http://localhost:8081/actuator/prometheus |
| Raw metrics — load-balancer | http://localhost:8080/actuator/prometheus |
| Raw metrics — service-registry | http://localhost:8090/actuator/prometheus |
