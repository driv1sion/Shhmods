package com.shhmods.engine.worker;

import com.shhmods.engine.coordination.CoordinationEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.*;

/**
 * Unit tests for CoordinationWorker covering execution and graceful error recovery.
 */
@ExtendWith(MockitoExtension.class)
public class CoordinationWorkerTest {

    @Mock
    private CoordinationEngine coordinationEngine;

    private CoordinationWorker worker;

    @BeforeEach
    void setUp() {
        worker = new CoordinationWorker(coordinationEngine);
    }

    @Test
    void testRunCoordinationAnalysis_DelegatesToEngine() {
        worker.runCoordinationAnalysis();
        verify(coordinationEngine, times(1)).runAnalysis();
    }

    @Test
    void testRunCoordinationAnalysis_HandlesExceptionGracefully() {
        doThrow(new RuntimeException("Simulated worker failure"))
            .when(coordinationEngine).runAnalysis();

        // Worker must not bubble exception out to the scheduler
        assertDoesNotThrow(() -> worker.runCoordinationAnalysis());
        verify(coordinationEngine, times(1)).runAnalysis();
    }
}
