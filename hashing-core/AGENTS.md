# hashing-core — Module Context

## Purpose
Foundational library providing pluggable hashing algorithms for the EdgeFabric distributed caching system. This module is the lowest-level building block — it has **zero runtime dependencies** (pure Java) and is consumed by `consistent-hashing-core`, which builds the consistent hash ring on top of it.

## Dependency Chain
```
hashing-core → consistent-hashing-core → load-balancer-service
```

## Package
`com.epam.edgefabric.hashing` — all classes live in a single flat package.

## Architecture (Strategy Pattern)

| Class / Interface | Visibility | Role |
|---|---|---|
| `Hashing` | **public interface** | Contract: `int hash(String key)` |
| `HashingAlgorithm` | **public enum** | Supported algorithms: `MD5`, `SHA1`, `SHA256`, `MURMUR3` |
| `HashingProvider` | **public class** | Singleton factory — returns `Hashing` instance by algorithm. Uses lazy init; **not thread-safe** (single static `instance` field, no synchronization). |
| `MessageDigestHashing` | package-private | `Hashing` impl using `java.security.MessageDigest`. Supports MD5/SHA-1/SHA-256. Extracts first 4 bytes of digest as little-endian int. |
| `MurmurHashing` | package-private | `Hashing` impl of MurmurHash3 (32-bit). Default seed `104729`. Processes body (4-byte blocks) → tail (remaining bytes) → finalization avalanche. |

## Key Behaviors
- **Deterministic**: Same key always produces the same hash value.
- **Null-safe**: Both impls throw `IllegalArgumentException` on null keys.
- `MessageDigestHashing` throws `IllegalArgumentException` wrapping `NoSuchAlgorithmException` for unsupported algorithm strings.
- `MurmurHashing` accepts a custom seed via constructor overload; different seeds produce different hashes.

## Known Limitation
`HashingProvider` holds a **single static instance** — once an algorithm is initialized, subsequent calls with a *different* algorithm still return the first one. This is by design (the project uses one algorithm globally) but could surprise callers if misused.

## Tests (JUnit 5)
| Test Class | Covers |
|---|---|
| `MurmurHashingTest` | Consistency, uniqueness, null rejection, variable-length keys, custom seed |
| `MessageDigestHashingTest` | Consistency (MD5), null rejection, invalid algorithm rejection |
| `HashingProviderTest` | Correct instance type for SHA-256, singleton identity check |

## Build
- Maven JAR module (spring-boot-maven-plugin skipped).
- Only test dependency: `junit-jupiter`.

