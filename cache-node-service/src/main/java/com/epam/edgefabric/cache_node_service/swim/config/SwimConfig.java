package com.epam.edgefabric.cache_node_service.swim.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import lombok.Getter;
import lombok.Setter;


import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
@ConfigurationProperties(prefix = "swim")
public class SwimConfig {

    private String nodeId;
    // Socket bind address — what interface the UDP socket listens on.
    // Use 0.0.0.0 to listen on all interfaces.
    private String bindAddress = "127.0.0.1";
    // Advertise address — the IP shared with peers in JoinRequest and gossip.
    // If null/blank, UdpTransport resolves it from bindAddress at startup.
    private String advertiseAddress;
    private int swimPort;
    private int httpPort;
    private List<String> seedNodes = new ArrayList<>();
    private int probeInterval = 1000;
    private int probeTimeout = 500;
    private int indirectProbeTimeout = 1000;
    private int indirectProbes = 3;
    private int suspicionMultiplier = 4;
    private long deadNodeReclaimTime = 30000;
    // Grace period before the first probe fires — gives all containers
    // time to have their SWIM UDP servers ready before being probed.
    private int initialProbeDelayMs = 5000;
    // Host used only for outbound-route detection (no traffic is sent to it).
    // Default is configured in application.properties via swim.route-detection-host.
    // Override if the default host is unreachable in your environment.
    private String routeDetectionHost;
    // When node is isolated (self-only), periodically retry joining seed nodes.
    private boolean singletonRejoinEnabled = true;
    private int singletonRejoinTriggerCycles = 3;
    private long singletonRejoinCooldownMs = 10000;

    public long calculateSuspicionTimeout(int clusterSize) {
        if (clusterSize <= 1) {
            return (long)suspicionMultiplier * probeInterval;
        }
        double logN = Math.log(clusterSize) / Math.log(2); // log base 2
        return (long) (suspicionMultiplier * logN * probeInterval);
    }
    @Override
    public String toString() {
        return "SwimConfig{" +
                "nodeId='" + nodeId + '\'' +
                ", bindAddress='" + bindAddress + '\'' +
                ", advertiseAddress='" + advertiseAddress + '\'' +
                ", swimPort=" + swimPort +
                ", httpPort=" + httpPort +
                ", seedNodes=" + seedNodes +
                ", probeInterval=" + probeInterval +
                ", probeTimeout=" + probeTimeout +
                '}';
    }

}
