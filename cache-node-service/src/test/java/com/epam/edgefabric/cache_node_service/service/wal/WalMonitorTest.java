package com.epam.edgefabric.cache_node_service.service.wal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WalMonitorTest {

    @Mock
    private WalManager walManager;

    @InjectMocks
    private WalMonitor walMonitor;

    // checkAndCompactWal — happy path: reads stats, logs them, triggers compaction
    @Test
    void checkAndCompactWal_shouldReadStatsAndTriggerCompaction() {
        Map<String, Object> stats = Map.of(
                "walFilePath", "/tmp/wal.log",
                "walFileSize", 1024L,
                "cacheEntries", 5
        );
        when(walManager.getWalStats()).thenReturn(stats);

        walMonitor.checkAndCompactWal();

        verify(walManager).getWalStats();
        verify(walManager).compactIfNeeded();
    }

    // checkAndCompactWal — exception thrown by walManager is swallowed
    @Test
    void checkAndCompactWal_shouldSwallowExceptionFromWalManager() {
        when(walManager.getWalStats()).thenThrow(new RuntimeException("io error"));

        assertThatCode(() -> walMonitor.checkAndCompactWal()).doesNotThrowAnyException();
        verify(walManager, never()).compactIfNeeded();
    }

    // checkAndCompactWal — compactIfNeeded exception is also swallowed
    @Test
    void checkAndCompactWal_shouldSwallowExceptionFromCompaction() {
        Map<String, Object> stats = Map.of(
                "walFilePath", "/tmp/wal.log",
                "walFileSize", 2048L,
                "cacheEntries", 10
        );
        when(walManager.getWalStats()).thenReturn(stats);
        doThrow(new RuntimeException("compaction failed")).when(walManager).compactIfNeeded();

        assertThatCode(() -> walMonitor.checkAndCompactWal()).doesNotThrowAnyException();
    }

    // logWalStats — delegates to walManager.getWalStats()
    @Test
    void logWalStats_shouldReadStats() {
        Map<String, Object> stats = Map.of(
                "walFilePath", "/tmp/wal.log",
                "walFileSize", 512L,
                "cacheEntries", 3
        );
        when(walManager.getWalStats()).thenReturn(stats);

        walMonitor.logWalStats();

        verify(walManager).getWalStats();
    }

    // logWalStats — exception from getWalStats is swallowed
    @Test
    void logWalStats_shouldSwallowException() {
        when(walManager.getWalStats()).thenThrow(new RuntimeException("stats unavailable"));

        assertThatCode(() -> walMonitor.logWalStats()).doesNotThrowAnyException();
    }
}
