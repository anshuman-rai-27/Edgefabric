package com.epam.edgefabric.cache_node_service.service.wal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WalLifecycleManagerTest {

    @Mock
    private WalManager walManager;

    @InjectMocks
    private WalLifecycleManager walLifecycleManager;

    // shutdown — delegates to WalManager.shutdown() on normal path
    @Test
    void shutdown_shouldDelegateToWalManager() {
        walLifecycleManager.shutdown();
        verify(walManager).shutdown();
    }

    // shutdown — swallows exceptions thrown by WalManager so the JVM shuts down cleanly
    @Test
    void shutdown_shouldSwallowExceptionFromWalManager() {
        doThrow(new RuntimeException("disk full")).when(walManager).shutdown();

        assertThatCode(() -> walLifecycleManager.shutdown()).doesNotThrowAnyException();
        verify(walManager).shutdown();
    }
}
