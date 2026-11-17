package com.shhmods.engine.worker;

import com.shhmods.engine.coordination.CoordinationEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Scheduled worker that drives the asynchronous multi-signal coordination analysis.
 *
 * <p>Runs every 2 minutes (configurable via {@code shhmods.coordination.interval-ms}).
 * Delegates all computation to {@link CoordinationEngine}, which writes
 * {@code coordination_incident} rows that the synchronous decision path can read
 * without blocking.</p>
 *
 * <p><strong>Graceful degradation:</strong> if the analysis fails, the worker logs the
 * error and returns without crashing the Spring context. The synchronous
 * {@code DecisionEngine} always falls back to a safe-default score when no fresh
 * snapshot is available.</p>
 */
@Component
public class CoordinationWorker {

    private static final Logger logger = LoggerFactory.getLogger(CoordinationWorker.class);

    private final CoordinationEngine coordinationEngine;

    public CoordinationWorker(CoordinationEngine coordinationEngine) {
        this.coordinationEngine = coordinationEngine;
    }

    /**
     * Triggers multi-signal coordination analysis every 2 minutes.
     *
     * <p>The fixed-rate scheduling ensures incidents expire (30-minute TTL) well before
     * the next analysis window, maintaining signal freshness without manual cleanup.</p>
     */
    @Scheduled(fixedRateString = "${shhmods.coordination.interval-ms:120000}")
    public void runCoordinationAnalysis() {
        logger.info("CoordinationWorker: triggering async analysis run");
        try {
            coordinationEngine.runAnalysis();
        } catch (Exception e) {
            logger.error("CoordinationWorker: analysis run failed — synchronous path will use safe defaults", e);
        }
    }
}
