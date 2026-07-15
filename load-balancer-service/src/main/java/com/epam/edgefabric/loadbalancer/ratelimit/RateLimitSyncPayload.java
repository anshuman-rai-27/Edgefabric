package com.epam.edgefabric.loadbalancer.ratelimit;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * Payload published via MQTT for rate-limit count synchronization between LB instances.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RateLimitSyncPayload {

    private String instanceId;
    private long timestamp;
    private long perClientWindowStart;
    private long globalWindowStart;
    private Map<String, ClientCounters> perClient;
    private long globalPrevCount;
    private long globalCurrCount;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ClientCounters {
        private long readPrevCount;
        private long readCurrCount;
        private long writePrevCount;
        private long writeCurrCount;
    }
}

