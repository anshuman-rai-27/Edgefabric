package com.epam.edgefabric.cache_node_service.util;

public class TestTimeProvider implements TimeProvider {
    private long currentTime;

    public void setCurrentTime(long time) {
        this.currentTime = time;
    }

    @Override
    public long now() {
        return currentTime;
    }
}

