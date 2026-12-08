package com.shhmods.engine.metrics;

import com.shhmods.engine.dto.ModerationDecision;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Centrally registers and exports domain-specific Micrometer metrics for Shhmods:
 * <ul>
 *   <li><code>shhmods.decision.latency</code>: Timer measuring latency of the decision engine.</li>
 *   <li><code>shhmods.decision.count</code>: Counter measuring throughput of moderation decisions by outcome.</li>
 *   <li><code>shhmods.review.queue.size</code>: Gauge tracking pending items in the review queue.</li>
 *   <li><code>shhmods.appeals.pending.size</code>: Gauge tracking pending appeals awaiting human review.</li>
 *   <li><code>shhmods.coordination.cache.freshness.seconds</code>: Gauge tracking seconds since coordination graph analysis ran.</li>
 * </ul>
 */
@Component
public class ShhmodsMetrics {

    private static final Logger logger = LoggerFactory.getLogger(ShhmodsMetrics.class);

    private final MeterRegistry meterRegistry;
    private final JdbcTemplate jdbcTemplate;
    private final com.shhmods.engine.coordination.CoordinationEngine coordinationEngine;
    private final AtomicLong lastCoordinationAnalysisEpoch = new AtomicLong(System.currentTimeMillis());

    @Autowired
    public ShhmodsMetrics(MeterRegistry meterRegistry, JdbcTemplate jdbcTemplate,
                          com.shhmods.engine.coordination.CoordinationEngine coordinationEngine) {
        this.meterRegistry = meterRegistry;
        this.jdbcTemplate = jdbcTemplate;
        this.coordinationEngine = coordinationEngine;
        initGauges();
    }

    public ShhmodsMetrics(MeterRegistry meterRegistry, JdbcTemplate jdbcTemplate) {
        this(meterRegistry, jdbcTemplate, null);
    }

    private void initGauges() {
        // Gauge 1: Review queue pending size
        Gauge.builder("shhmods.review.queue.size", this, ShhmodsMetrics::getReviewQueueSize)
                .description("Number of items currently awaiting human moderation review")
                .register(meterRegistry);

        // Gauge 2: Appeals pending size
        Gauge.builder("shhmods.appeals.pending.size", this, ShhmodsMetrics::getPendingAppealsSize)
                .description("Number of user appeals currently awaiting moderator resolution")
                .register(meterRegistry);

        // Gauge 3: Coordination cache freshness
        Gauge.builder("shhmods.coordination.cache.freshness.seconds", this, ShhmodsMetrics::getCoordinationFreshnessSeconds)
                .description("Seconds elapsed since the last coordination graph cluster analysis")
                .register(meterRegistry);
    }

    /**
     * Records a decision outcome and latency.
     */
    public void recordDecision(ModerationDecision decision, long latencyNanos) {
        if (decision == null) return;
        try {
            Timer.builder("shhmods.decision.latency")
                    .description("Execution latency of the multi-signal moderation decision pipeline")
                    .tag("decision", decision.name())
                    .publishPercentiles(0.5, 0.9, 0.95, 0.99)
                    .register(meterRegistry)
                    .record(latencyNanos, TimeUnit.NANOSECONDS);

            Counter.builder("shhmods.decision.count")
                    .description("Total number of content moderation decisions by outcome")
                    .tag("decision", decision.name())
                    .register(meterRegistry)
                    .increment();
        } catch (Exception e) {
            logger.debug("Failed to record metric", e);
        }
    }

    /**
     * Updates timestamp when a coordination analysis run finishes.
     */
    public void markCoordinationAnalysisRun() {
        lastCoordinationAnalysisEpoch.set(System.currentTimeMillis());
    }

    public double getReviewQueueSize() {
        try {
            Long count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM content_flag WHERE status = 'PENDING'", Long.class);
            return count != null ? count.doubleValue() : 0.0;
        } catch (Exception e) {
            return 0.0;
        }
    }

    public double getPendingAppealsSize() {
        try {
            Long count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM appeal WHERE status = 'PENDING'", Long.class);
            return count != null ? count.doubleValue() : 0.0;
        } catch (Exception e) {
            return 0.0;
        }
    }

    public double getCoordinationFreshnessSeconds() {
        long epoch = coordinationEngine != null 
            ? coordinationEngine.getLastAnalysisEpoch() 
            : lastCoordinationAnalysisEpoch.get();
        long elapsedMillis = System.currentTimeMillis() - epoch;
        return Math.max(0, elapsedMillis / 1000.0);
    }
}
