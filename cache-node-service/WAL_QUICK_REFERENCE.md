# WAL Implementation Quick Reference

## What's New?

A Write-Ahead Logging (WAL) system has been implemented for durability without snapshots. Every cache operation (PUT/DELETE) is now logged before being applied to memory.

## Key Points for Developers

### 1. **No Changes Required**
The WAL is transparent - existing code continues to work unchanged. Just use `CacheService` normally:

```java
// Existing code works as-is
cacheService.write("key", request);
Optional<CacheEntry> entry = cacheService.read("key");
```

### 2. **Automatic Recovery**
On application startup, the cache is automatically recovered from the WAL:
- All PUT operations are replayed
- All DELETE operations are replayed
- Cache is restored to its previous state

### 3. **Configuration**

**For Production** (in `application.properties`):
```properties
wal.file.path=./data/cache.wal
wal.sync.on.every.write=true              # Maximum durability
wal.compaction.threshold.mb=100
```

**For Testing** (in `application-test.properties`):
```properties
wal.file.path=./data/test-cache.wal
wal.sync.on.every.write=false             # Better performance
wal.compaction.threshold.mb=10
```

### 4. **Monitoring WAL Health**

```java
@Autowired
private WalManager walManager;

// Get WAL statistics
Map<String, Object> stats = walManager.getWalStats();
long fileSize = (Long) stats.get("walFileSize");
int cacheEntries = (Integer) stats.get("cacheEntries");
String walPath = stats.get("walFilePath").toString();

// Log examples
logger.info("WAL file size: {} bytes", fileSize);
logger.info("Cache entries: {}", cacheEntries);
```

### 5. **Performance Tuning**

#### If you need maximum durability:
```properties
wal.sync.on.every.write=true
# Throughput: ~100-1000 ops/sec
# Latency: Higher (disk sync on every write)
```

#### If you need better performance:
```properties
wal.sync.on.every.write=false
# Throughput: ~10000+ ops/sec
# Latency: Lower (buffered writes)
# Risk: Potential data loss on unclean shutdown
```

### 6. **Automatic Compaction**

The WAL automatically compacts when it exceeds the threshold:
- Trigger: File size > `wal.compaction.threshold.mb`
- When: Every 5 minutes (WalMonitor check)
- What: Removes duplicate entries, keeps only latest version
- Logs: Statistics logged every 10 minutes

### 7. **Testing**

Run WAL-specific tests:
```bash
# All WAL tests
mvn -pl cache-node-service test -Dtest="*Wal*"

# Manager tests
mvn -pl cache-node-service test -Dtest="WalManagerTest"

# Integration tests
mvn -pl cache-node-service test -Dtest="CacheServiceImplWalIntegrationTest"
```

### 8. **Components**

**Core Components (don't need to modify):**
- `WalEntry` - Individual log entry (existing)
- `WalWriter` - Writes entries (existing)
- `WalReader` - Reads entries (existing)
- `WalCompactor` - Compacts log (existing)

**New Components:**
- `WalManager` - Orchestrates WAL operations
- `WalConfig` - Spring configuration
- `WalLifecycleManager` - Graceful shutdown
- `WalMonitor` - Periodic maintenance

### 9. **Error Handling**

If WAL write fails during a `write()` operation:
```java
try {
    cacheService.write("key", request);
} catch (RuntimeException e) {
    // WAL write failed - cache was NOT modified
    logger.error("Failed to write to cache - WAL error", e);
}
```

The write is atomic: if WAL fails, cache is NOT modified.

### 10. **Durability Guarantees**

✅ **What's Guaranteed:**
- All logged operations survive crashes
- Cache is restored on restart
- No silent data loss
- No snapshot inconsistency windows

❌ **What's Not Guaranteed:**
- If `sync-on-write=false`, recent writes might be lost on unclean shutdown
- Compaction failures are logged but don't block operations

## Architecture Overview

```
┌─────────────────┐
│  CacheService   │
│    (write)      │
└────────┬────────┘
         │
         ▼
┌─────────────────┐
│  WalManager     │ ──┐ Orchestrates
│  (logPut)       │   │
└────────┬────────┘   │
         │            │
         ├────────────┤
         │            │
         ▼            ▼
    ┌─────────┐  ┌──────────┐
    │WalWriter│  │WalReader │
    │(append) │  │(recovery)│
    └────┬────┘  └──────────┘
         │
         ▼
    ┌──────────────┐
    │WAL File      │
    │(cache.wal)   │
    └──────────────┘
         ▲
         │
    ┌─────────────┐
    │Compactor    │
    │(cleanup)    │
    └─────────────┘
```

## File Locations

**Implementation Files:**
- `WalManager.java` - Main orchestrator
- `WalConfig.java` - Spring configuration
- `WalLifecycleManager.java` - Graceful shutdown
- `WalMonitor.java` - Monitoring

**Test Files:**
- `WalManagerTest.java` - Unit tests
- `CacheServiceImplWalIntegrationTest.java` - Integration tests

**Configuration:**
- `application.properties` - Production config
- `application-test.properties` - Test config

**Documentation:**
- `WAL_IMPLEMENTATION.md` - Detailed documentation
- `WAL_IMPLEMENTATION_SUMMARY.md` - Implementation summary

## Common Questions

**Q: Does the WAL slow down my cache?**
A: Yes, slightly when `sync-on-write=true`. Set to `false` for production if data loss is acceptable.

**Q: What if the WAL file gets corrupted?**
A: Corrupted entries are skipped during recovery (logged as warnings). Cache recovers partially.

**Q: Can I delete the WAL file?**
A: Yes, but cache will be empty on restart. Use only for testing.

**Q: How big will the WAL file get?**
A: Depends on write rate and compaction threshold. Compaction triggers at 100MB by default.

**Q: Is the WAL thread-safe?**
A: Yes, WalWriter uses synchronized methods and FileChannel for thread safety.

**Q: What's the difference from snapshots?**
A: WAL logs every operation (simpler), snapshots periodically save state (more complex).

## Troubleshooting

**Problem:** WAL not writing
```
Solution: Check wal.file.path permissions and disk space
```

**Problem:** Slow write performance
```
Solution: Set wal.sync.on.every.write=false (note: risk of data loss)
```

**Problem:** Large WAL file size
```
Solution: Increase write rate or decrease compaction threshold
```

**Problem:** Recovery is slow
```
Solution: Consider enabling parallel recovery (future enhancement)
```

## Next Steps

1. Test the WAL with your workload
2. Monitor using WalManager.getWalStats()
3. Adjust `wal.compaction.threshold.mb` based on your needs
4. Set `wal.sync.on.every.write` based on durability vs. performance needs

