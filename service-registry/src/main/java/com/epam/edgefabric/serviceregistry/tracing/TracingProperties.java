package com.epam.edgefabric.serviceregistry.tracing;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "tracing")
public class TracingProperties {
    private boolean enabled = true;
}
