---
name: US-7.1 Cache Metrics TDD Test Plan
description: TDD test classes written for US-7.1 (Micrometer metrics in cache-node-service). Documents what was discovered during test authoring, key assumptions flagged for stakeholder clarification, and known gaps.
type: project
---

US-7.1 TDD test suite written and placed under cache-node-service/src/test. All four test classes are RED-phase (will not compile until implementation adds MeterRegistry parameters to the four target classes).

**Why:** Story requires Micrometer instrumentation in CacheServiceImpl, TTLService, LRUEvictionStrategy, and ConcurrentMapCacheStore.

**How to apply:** When /code agent implements US-7.1, the constructor signatures below are the contracts the tests expect. Do not alter test method names; the implementation must satisfy them.

## Constructor changes the tests expect

| Class | New parameter | Position |
|-------|--------------|----------|
| CacheServiceImpl | MeterRegistry meterRegistry | Last (after WalManager) |
| TTLService | MeterRegistry meterRegistry | Last (after TimeProvider) |
| LRUEvictionStrategy | MeterRegistry meterRegistry | After TimeProvider; optional String nodeId after that |
| ConcurrentMapCacheStore | MeterRegistry meterRegistry | After ConcurrentMap; optional String nodeId after that |

## Key assumptions flagged in tests (TODO: Clarify with stakeholder)

1. **SKIPPED enum value**: The prompt mentions CacheWriteResult.SKIPPED but the current enum only has CREATED, UPDATED, IDEMPOTENT, CONFLICT. Tests do not cover SKIPPED until the enum is extended.

2. **node_id tag**: Tests assume a constructor parameter String nodeId for both LRUEvictionStrategy and ConcurrentMapCacheStore. Default value assumed to be "default" when not provided.

3. **Empty-key validation**: KeyValidator rejects blank keys before any metric counter fires. Tests document this with an inline TODO.

4. **cache_ttl_expired_total**: Implemented as a Counter (not a Gauge wrapping totalExpiredCount) because the AtomicLong is already the source of truth; the counter is kept in sync inside processExpiredEntries().

## Metric name / tag map (source of truth for implementation)

| Metric | Type | Tags |
|--------|------|------|
| cache_operations_total | Counter | operation=read|write, result=hit|miss|created|updated|conflict|idempotent |
| cache_evictions_total | Counter | reason=ttl|lru |
| cache_store_size | Gauge | node_id |
| cache_store_bytes | Gauge | node_id |
| cache_ttl_expired_total | Counter | (none) |
---

> **Source of truth:** `.claude/agent-memory/tdd-test-architect/project_us71-metrics.md` - regenerate via `scripts/convert-memory-to-copilot.ps1`.
