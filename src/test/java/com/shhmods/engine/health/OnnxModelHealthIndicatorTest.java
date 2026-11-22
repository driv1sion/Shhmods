package com.shhmods.engine.health;

import com.shhmods.engine.ml.OnnxClassifierService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OnnxModelHealthIndicatorTest {

    @Test
    void testHealthUpWhenModelInitialized() {
        OnnxClassifierService classifierService = mock(OnnxClassifierService.class);
        when(classifierService.isInitialized()).thenReturn(true);

        OnnxModelHealthIndicator indicator = new OnnxModelHealthIndicator(classifierService);
        Health health = indicator.health();

        assertEquals(Status.UP, health.getStatus());
        assertEquals("toxic-bert-v1.0", health.getDetails().get("model_name"));
        assertEquals("READY", health.getDetails().get("status"));
        assertEquals("ONNX Runtime 1.17.1", health.getDetails().get("framework"));
    }

    @Test
    void testHealthDownWhenModelNotInitialized() {
        OnnxClassifierService classifierService = mock(OnnxClassifierService.class);
        when(classifierService.isInitialized()).thenReturn(false);

        OnnxModelHealthIndicator indicator = new OnnxModelHealthIndicator(classifierService);
        Health health = indicator.health();

        assertEquals(Status.DOWN, health.getStatus());
        assertEquals("UNINITIALIZED", health.getDetails().get("status"));
        assertNotNull(health.getDetails().get("error"));
    }

    @Test
    void testHealthDownWhenServiceNull() {
        OnnxModelHealthIndicator indicator = new OnnxModelHealthIndicator(null);
        Health health = indicator.health();

        assertEquals(Status.DOWN, health.getStatus());
    }
}
