package com.shhmods.engine.metrics;

import com.shhmods.engine.coordination.CoordinationEngine;
import com.shhmods.engine.dto.ModerationDecision;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ShhmodsMetricsTest {

    private MeterRegistry meterRegistry;
    private JdbcTemplate jdbcTemplate;
    private CoordinationEngine coordinationEngine;
    private ShhmodsMetrics metrics;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        jdbcTemplate = mock(JdbcTemplate.class);
        coordinationEngine = mock(CoordinationEngine.class);
        when(coordinationEngine.getLastAnalysisEpoch()).thenReturn(System.currentTimeMillis() - 5000);
        metrics = new ShhmodsMetrics(meterRegistry, jdbcTemplate, coordinationEngine);
    }

    @Test
    void testRecordDecisionUpdatesTimerAndCounter() {
        metrics.recordDecision(ModerationDecision.ALLOW, 15_000_000L); // 15ms
        metrics.recordDecision(ModerationDecision.BLOCK, 12_000_000L); // 12ms

        assertNotNull(meterRegistry.find("shhmods.decision.latency").tag("decision", "ALLOW").timer());
        assertNotNull(meterRegistry.find("shhmods.decision.latency").tag("decision", "BLOCK").timer());
        assertEquals(1.0, meterRegistry.find("shhmods.decision.count").tag("decision", "ALLOW").counter().count());
        assertEquals(1.0, meterRegistry.find("shhmods.decision.count").tag("decision", "BLOCK").counter().count());
    }

    @Test
    void testGaugesQueryDatabase() {
        when(jdbcTemplate.queryForObject(contains("content_flag"), eq(Long.class))).thenReturn(7L);
        when(jdbcTemplate.queryForObject(contains("appeal"), eq(Long.class))).thenReturn(3L);

        assertEquals(7.0, metrics.getReviewQueueSize());
        assertEquals(3.0, metrics.getPendingAppealsSize());
        assertTrue(metrics.getCoordinationFreshnessSeconds() >= 4.0);
    }

    @Test
    void testGaugesHandleDatabaseExceptionsGracefully() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class)))
                .thenThrow(new RuntimeException("DB unavailable"));

        assertEquals(0.0, metrics.getReviewQueueSize());
        assertEquals(0.0, metrics.getPendingAppealsSize());
    }
}
