package com.epam.edgefabric.common.event;

import lombok.Getter;
import org.springframework.context.ApplicationEvent;

@Getter
public class MqttConnectionStateEvent extends ApplicationEvent {

    private final ConnectionStatus status;
    private final String message;

    public MqttConnectionStateEvent(Object source, ConnectionStatus status, String message) {
        super(source);
        this.status = status;
        this.message = message;
    }

    public enum ConnectionStatus {
        CONNECTED,
        DISCONNECTED,
        RECONNECTING
    }

    @Override
    public String toString() {
        return "MqttConnectionStateEvent{status=" + status + ", message='" + message + "'}";
    }
}

