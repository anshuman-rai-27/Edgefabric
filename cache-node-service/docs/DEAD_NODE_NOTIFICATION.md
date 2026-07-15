# Dead Node Notification to Service Registry

## Overview

This implementation adds automatic notification to the Service Registry when the SWIM gossip protocol detects dead nodes. When a node is declared DEAD (after suspicion timer expires), the detecting node immediately notifies the Service Registry to deregister the dead node.

## Architecture

### Approach: Designated Reporter Pattern

We use the **Designated Reporter** pattern where **only the detecting node** (the one that declares another node DEAD) notifies the service registry.

**Why this approach:**
- ✅ **Fast Response**: Immediate notification when failure is detected
- ✅ **Minimal Network Traffic**: Only one HTTP call per dead node detection  
- ✅ **No Coordination Overhead**: No need for leader election or consensus
- ✅ **Fault Tolerant**: If reporter fails, other nodes will eventually detect the same failure
- ✅ **Simple Implementation**: Leverages existing failure detection without complex coordination

### Flow Diagram

```
┌─────────────────┐    ┌──────────────────┐    ┌─────────────────────┐    ┌─────────────────┐
│   Node A        │    │   SWIM Protocol  │    │ ServiceRegistry     │    │ Service Registry│
│   (Detector)    │    │                  │    │ Notifier            │    │                 │
└─────────────────┘    └──────────────────┘    └─────────────────────┘    └─────────────────┘
         │                       │                        │                        │
         │ 1. PING timeout       │                        │                        │
         │ ────────────────────► │                        │                        │
         │                       │ 2. Mark SUSPECT        │                        │
         │                       │ ────────────────────► │                        │
         │                       │ 3. Start suspicion    │                        │
         │                       │    timer               │                        │
         │                       │ ────────────────────► │                        │
         │                       │ 4. Timer expires      │                        │
         │                       │ ────────────────────► │                        │
         │                       │ 5. Mark DEAD &        │                        │
         │                       │    publish event      │                        │
         │                       │ ────────────────────► │                        │
         │                       │                        │ 6. Listen for DEAD    │
         │                       │                        │    events              │
         │                       │                        │ ────────────────────► │
         │                       │                        │ 7. HTTP DELETE        │
         │                       │                        │    /deregister         │
         │                       │                        │ ────────────────────► │
         │                       │                        │ 8. Confirm removal    │
         │                       │                        │ ◄──────────────────── │
```

## Implementation Details

### Core Components

1. **ServiceRegistryNotifier** (`com.epam.edgefabric.cache_node_service.service.ServiceRegistryNotifier`)
   - Listens for `MembershipEvent.MEMBER_DEAD` events
   - Makes HTTP DELETE calls to `/registry/nodes/deregister`
   - Implements retry logic with exponential backoff
   - Processes notifications asynchronously to avoid blocking SWIM protocol

2. **Configuration Properties**
   ```properties
   # Service Registry Dead Node Notification
   registry.notification.retry.max-attempts=3
   registry.notification.retry.delay=2000
   ```

3. **Event Integration**
   - Integrates with existing SWIM `MembershipEvent` system
   - No changes required to core SWIM protocol logic
   - Maintains separation of concerns

### Retry Logic

The implementation includes robust retry logic:
- **Exponential Backoff**: Delay doubles after each failure (2s → 4s → 8s)
- **Jitter**: Random 0-1000ms added to prevent thundering herd
- **Max Attempts**: Configurable (default: 3 attempts)
- **Graceful Degradation**: Logs failure but doesn't affect SWIM protocol

### Error Handling

- **Network Failures**: Retried with exponential backoff
- **Service Registry Unavailable**: Logged as warning, node TTL will eventually expire
- **Invalid Responses**: Logged but not retried (likely permanent failure)
- **Thread Interruption**: Gracefully handled, stops retry attempts

## Configuration

### Required Properties

```properties
# Service Registry URL (existing)
registry.url=http://localhost:8090/registry/nodes

# Dead Node Notification Settings (new)
registry.notification.retry.max-attempts=3
registry.notification.retry.delay=2000
```

### Optional Logging Configuration

```properties
# Enable detailed logging for dead node notifications
logging.level.com.epam.edgefabric.cache_node_service.service.ServiceRegistryNotifier=INFO
logging.level.com.epam.edgefabric.cache_node_service.swim=DEBUG
```

## Testing

### Unit Tests
- `ServiceRegistryNotifierTest`: Tests event handling, retry logic, and error scenarios

### Integration Tests  
- `DeadNodeNotificationIntegrationTest`: End-to-end flow testing with Spring context

### Manual Testing

1. **Start multiple cache nodes**:
   ```bash
   # Terminal 1 - Node 1 (seed)
   NODE_ID=node-1 SERVER_PORT=8081 SWIM_PORT=9081 java -jar cache-node-service.jar
   
   # Terminal 2 - Node 2
   NODE_ID=node-2 SERVER_PORT=8082 SWIM_PORT=9082 java -jar cache-node-service.jar
   ```

2. **Kill a node** (simulate failure):
   ```bash
   # Kill node-2 process abruptly (Ctrl+C or kill -9)
   ```

3. **Observe logs** in node-1:
   ```
   WARN  - Node node-2 detected as DEAD. Notifying service registry for deregistration.
   INFO  - Successfully notified service registry about dead node: node-2
   ```

## Monitoring

### Key Log Messages

- `Node {} detected as DEAD. Notifying service registry for deregistration.` - Dead node detected
- `Successfully notified service registry about dead node: {}` - Successful notification
- `Failed to notify service registry about dead node {} (attempt {}/{})` - Retry attempt
- `Exhausted all retry attempts for notifying service registry about dead node: {}` - Final failure

### Metrics to Monitor

- **Dead Node Detection Rate**: How often nodes are declared dead
- **Service Registry Notification Success Rate**: Percentage of successful notifications
- **Retry Attempts**: Average number of retries needed
- **Notification Latency**: Time from dead detection to successful notification

## Failure Scenarios

### Service Registry Unavailable
- **Behavior**: Retries with exponential backoff, then gives up
- **Impact**: Dead node remains registered until TTL expires
- **Mitigation**: Service Registry should have short TTL for cache nodes

### Network Partitions
- **Behavior**: Multiple nodes may detect same failure and notify independently
- **Impact**: Duplicate deregistration calls (idempotent, no harm)
- **Mitigation**: Service Registry `/deregister` endpoint is idempotent

### False Positives
- **Behavior**: Node declared dead but actually alive (network hiccup)
- **Impact**: Node deregistered from Service Registry but still running
- **Mitigation**: Node will re-register on next heartbeat cycle

## Future Enhancements

1. **Metrics Collection**: Add Micrometer metrics for monitoring
2. **Circuit Breaker**: Add circuit breaker pattern for Service Registry calls
3. **Batch Notifications**: Group multiple dead nodes into single request
4. **Dead Node Resurrection**: Handle case where "dead" node comes back alive