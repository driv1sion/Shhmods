package com.shhmods.engine.appeal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shhmods.engine.trust.TrustCalculatorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

/**
 * End-to-end appeal lifecycle service.
 *
 * <p>Manages reversible enforcement and human appeals workflow:</p>
 * <ul>
 *   <li>Submits user appeals linked to content and immutable ledger records.</li>
 *   <li>Provides enriched moderator inspection queues with complete decision signals.</li>
 *   <li>Atomically executes appeal resolutions: overturning restores visibility,
 *       neutralizes trust penalties via compensating events, marks contested evidence,
 *       and updates ledger lifecycle status non-destructively.</li>
 * </ul>
 */
@Service
public class AppealService {

    private static final Logger logger = LoggerFactory.getLogger(AppealService.class);

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final TrustCalculatorService trustCalculatorService;
    private final TransactionTemplate transactionTemplate;

    public AppealService(JdbcTemplate jdbcTemplate,
                         ObjectMapper objectMapper,
                         TrustCalculatorService trustCalculatorService,
                         TransactionTemplate transactionTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.trustCalculatorService = trustCalculatorService;
        this.transactionTemplate = transactionTemplate;
    }

    // ══════════════════════════════════════════════════════════════════════════════
    // USER PATH: Submit & Inspect Appeals
    // ══════════════════════════════════════════════════════════════════════════════

    /**
     * Submits a new user appeal against an enforcement action on specific content.
     */
    public AppealResponse submitAppeal(AppealSubmissionRequest request, Long authenticatedUserId) {
        String tenantId = request.getTenantId() != null ? request.getTenantId() : "GLOBAL";
        Long contentId = request.getContentId();

        // 1. Verify content exists
        String contentSql = "SELECT content_id, tenant_id, user_id, content_hash, is_visible, appeal_status FROM content WHERE content_id = ?";
        List<Map<String, Object>> contentRows = jdbcTemplate.queryForList(contentSql, contentId);
        if (contentRows.isEmpty()) {
            throw new IllegalArgumentException("Content not found with ID: " + contentId);
        }
        Map<String, Object> contentRow = contentRows.get(0);
        Long authorUserId = ((Number) contentRow.get("user_id")).longValue();
        String contentHash = (String) contentRow.get("content_hash");

        Long effectiveUserId = authenticatedUserId != null ? authenticatedUserId : authorUserId;

        // 2. Prevent duplicate pending appeals for the same content
        String countSql = "SELECT COUNT(*) FROM appeal WHERE content_id = ? AND status = 'PENDING'";
        Integer pendingCount = jdbcTemplate.queryForObject(countSql, Integer.class, contentId);
        if (pendingCount != null && pendingCount > 0) {
            throw new IllegalStateException("An active appeal is already pending for content ID: " + contentId);
        }

        // 3. Locate the corresponding moderation_event record
        UUID moderationEventId = findAssociatedModerationEvent(authorUserId, contentHash, tenantId);

        return transactionTemplate.execute(status -> {
            UUID appealId = UUID.randomUUID();
            Instant now = Instant.now();

            String insertAppealSql = """
                INSERT INTO appeal (appeal_id, tenant_id, content_id, moderation_event_id, user_id, user_explanation, status, submitted_at, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?, ?, ?)
                """;
            jdbcTemplate.update(insertAppealSql, appealId, tenantId, contentId, moderationEventId,
                effectiveUserId, request.getUserExplanation(), Timestamp.from(now), Timestamp.from(now), Timestamp.from(now));

            // Mark content appeal status
            jdbcTemplate.update("UPDATE content SET appeal_status = 'PENDING_APPEAL' WHERE content_id = ?", contentId);

            // Record append-only appeal submission event in moderation_event ledger
            if (moderationEventId != null) {
                appendLedgerLifecycleEvent(tenantId, authorUserId, contentId, contentHash,
                    moderationEventId, appealId, "APPEAL_SUBMITTED", "APPEALED", "APPEALED");
            }

            // Append to audit log
            String auditSql = """
                INSERT INTO audit_log (action_type, action_details, reference_type, reference_id, actor_id, actor_type, action_timestamp)
                VALUES ('SUBMIT_APPEAL', ?, 'APPEAL', ?, ?, 'USER', NOW())
                """;
            jdbcTemplate.update(auditSql, "User appeal submitted: " + truncate(request.getUserExplanation(), 100),
                appealId.toString(), effectiveUserId);

            // Record outbox event for notifications
            recordOutboxEvent("APPEAL", appealId.toString(), "APPEAL_SUBMITTED", Map.of(
                "appeal_id", appealId.toString(),
                "content_id", contentId,
                "tenant_id", tenantId,
                "user_id", effectiveUserId
            ));

            logger.info("Appeal [{}] submitted for content ID {} by user {}", appealId, contentId, effectiveUserId);
            return AppealResponse.of(appealId, tenantId, contentId, moderationEventId, effectiveUserId,
                "PENDING", request.getUserExplanation(), now);
        });
    }

    /**
     * Retrieves an appeal record by ID.
     */
    public AppealResponse getAppealById(UUID appealId) {
        String sql = """
            SELECT appeal_id, tenant_id, content_id, moderation_event_id, user_id,
                   user_explanation, status, submitted_at, resolved_at, resolved_by,
                   resolution_action, resolution_notes, compensating_trust_weight
            FROM appeal
            WHERE appeal_id = ?
            """;
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, appealId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Appeal not found: " + appealId);
        }
        return mapToAppealResponse(rows.get(0));
    }

    // ══════════════════════════════════════════════════════════════════════════════
    // ADMIN PATH: Moderator Queue & Appeal Resolution
    // ══════════════════════════════════════════════════════════════════════════════

    /**
     * Lists appeals for moderator inspection with full recorded signal snapshots.
     */
    public List<AppealDetailDto> getAppeals(String tenantId, String statusFilter, int limit, int offset) {
        StringBuilder sql = new StringBuilder("""
            SELECT a.appeal_id, a.tenant_id, a.content_id, a.user_id, a.user_explanation,
                   a.status, a.submitted_at, a.resolved_at, a.resolved_by, a.resolution_action,
                   a.resolution_notes, a.compensating_trust_weight,
                   c.content_text, c.content_type, c.is_visible,
                   u.username,
                   me.id AS moderation_event_id, me.decision AS original_decision,
                   me.signals AS recorded_signals, me.policy_version, me.created_at AS decision_created_at
            FROM appeal a
            JOIN content c ON a.content_id = c.content_id
            JOIN users u   ON a.user_id = u.user_id
            LEFT JOIN moderation_event me ON a.moderation_event_id = me.id
            WHERE 1=1
            """);

        List<Object> params = new ArrayList<>();
        if (tenantId != null && !tenantId.equalsIgnoreCase("ALL")) {
            sql.append(" AND a.tenant_id = ?");
            params.add(tenantId);
        }
        if (statusFilter != null && !statusFilter.isBlank()) {
            sql.append(" AND a.status = ?");
            params.add(statusFilter.toUpperCase());
        }

        sql.append(" ORDER BY a.submitted_at ASC LIMIT ? OFFSET ?");
        params.add(Math.min(limit, 100));
        params.add(Math.max(offset, 0));

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql.toString(), params.toArray());
        List<AppealDetailDto> result = new ArrayList<>();

        for (Map<String, Object> r : rows) {
            AppealDetailDto dto = new AppealDetailDto();
            dto.setAppealId((UUID) r.get("appeal_id"));
            dto.setTenantId((String) r.get("tenant_id"));
            dto.setContentId(((Number) r.get("content_id")).longValue());
            dto.setUserId(((Number) r.get("user_id")).longValue());
            dto.setUsername((String) r.get("username"));
            dto.setContentText((String) r.get("content_text"));
            dto.setContentType((String) r.get("content_type"));
            dto.setVisible(Boolean.TRUE.equals(r.get("is_visible")));
            dto.setUserExplanation((String) r.get("user_explanation"));
            dto.setStatus((String) r.get("status"));
            dto.setSubmittedAt(toInstant(r.get("submitted_at")));

            if (r.get("moderation_event_id") != null) {
                dto.setModerationEventId((UUID) r.get("moderation_event_id"));
            }
            dto.setOriginalDecision((String) r.get("original_decision"));
            if (r.get("policy_version") != null) {
                dto.setPolicyVersion(((Number) r.get("policy_version")).intValue());
            }
            dto.setDecisionCreatedAt(toInstant(r.get("decision_created_at")));

            // Parse recorded immutable signals snapshot
            dto.setSignals(parseSignals(r.get("recorded_signals")));

            // Resolution
            dto.setResolvedAt(toInstant(r.get("resolved_at")));
            dto.setResolvedBy((String) r.get("resolved_by"));
            dto.setResolutionAction((String) r.get("resolution_action"));
            dto.setResolutionNotes((String) r.get("resolution_notes"));
            if (r.get("compensating_trust_weight") != null) {
                dto.setCompensatingTrustWeight(((Number) r.get("compensating_trust_weight")).doubleValue());
            }

            result.add(dto);
        }

        return result;
    }

    /**
     * Resolves an appeal by either OVERTURNING or UPHOLDING the moderation action.
     */
    public AppealResponse resolveAppeal(UUID appealId, AppealResolutionRequest request) {
        String action = request.getAction().toUpperCase();
        boolean isOverturn = "OVERTURN".equals(action);

        String fetchSql = """
            SELECT appeal_id, tenant_id, content_id, moderation_event_id, user_id, status, user_explanation, submitted_at
            FROM appeal WHERE appeal_id = ?
            """;
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(fetchSql, appealId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Appeal not found with ID: " + appealId);
        }
        Map<String, Object> appeal = rows.get(0);
        String currentStatus = (String) appeal.get("status");
        if (!"PENDING".equals(currentStatus)) {
            throw new IllegalStateException("Appeal " + appealId + " is already resolved with status: " + currentStatus);
        }

        Long contentId = ((Number) appeal.get("content_id")).longValue();
        Long userId = ((Number) appeal.get("user_id")).longValue();
        String tenantId = (String) appeal.get("tenant_id");
        UUID moderationEventId = (UUID) appeal.get("moderation_event_id");

        return transactionTemplate.execute(txStatus -> {
            Instant now = Instant.now();
            double compensatingWeight = 0.0;

            if (isOverturn) {
                // 1. Restore content visibility
                if (request.isRestoreVisibility()) {
                    jdbcTemplate.update("UPDATE content SET is_visible = TRUE, appeal_status = 'OVERTURNED' WHERE content_id = ?", contentId);
                }

                // 2. Resolve content flags
                jdbcTemplate.update("""
                    UPDATE content_flag
                    SET status = 'RESOLVED', reason = reason || ' [OVERTURNED_ON_APPEAL]'
                    WHERE content_id = ? AND status != 'RESOLVED'
                    """, contentId);

                // 3. Compensating trust event to neutralize wrongful penalties
                compensatingWeight = compensateAndNeutralizeTrust(userId, tenantId, appealId);

                // 4. Append compensating overturn event to immutable moderation_event ledger
                if (moderationEventId != null) {
                    appendLedgerLifecycleEvent(tenantId, userId, contentId, null,
                        moderationEventId, appealId, "APPEAL_OVERTURNED", "OVERTURNED_ON_APPEAL", "ALLOW");
                }

                // 5. Update appeal record
                jdbcTemplate.update("""
                    UPDATE appeal
                    SET status = 'APPROVED', resolution_action = 'OVERTURN',
                        resolution_notes = ?, resolved_by = ?, resolved_at = NOW(),
                        compensating_trust_weight = ?, updated_at = NOW()
                    WHERE appeal_id = ?
                    """, request.getResolutionNotes(), request.getModeratorId(), compensatingWeight, appealId);

                // 6. Audit log & outbox
                logAudit("APPEAL_OVERTURN", "Appeal overturned by " + request.getModeratorId() + ": " + request.getResolutionNotes(),
                    appealId.toString(), userId);
                recordOutboxEvent("APPEAL", appealId.toString(), "APPEAL_OVERTURNED", Map.of(
                    "appeal_id", appealId.toString(),
                    "content_id", contentId,
                    "tenant_id", tenantId,
                    "user_id", userId,
                    "compensating_weight", compensatingWeight
                ));

                logger.info("Appeal [{}] OVERTURNED for user {}. Content {} restored, compensating trust = {}",
                    appealId, userId, contentId, compensatingWeight);

            } else {
                // UPHOLD
                jdbcTemplate.update("UPDATE content SET appeal_status = 'UPHELD' WHERE content_id = ?", contentId);

                if (moderationEventId != null) {
                    appendLedgerLifecycleEvent(tenantId, userId, contentId, null,
                        moderationEventId, appealId, "APPEAL_UPHELD", "UPHELD_ON_APPEAL", "UPHELD");
                }

                jdbcTemplate.update("""
                    UPDATE appeal
                    SET status = 'REJECTED', resolution_action = 'UPHOLD',
                        resolution_notes = ?, resolved_by = ?, resolved_at = NOW(),
                        updated_at = NOW()
                    WHERE appeal_id = ?
                    """, request.getResolutionNotes(), request.getModeratorId(), appealId);

                logAudit("APPEAL_UPHELD", "Appeal upheld by " + request.getModeratorId() + ": " + request.getResolutionNotes(),
                    appealId.toString(), userId);
                recordOutboxEvent("APPEAL", appealId.toString(), "APPEAL_UPHELD", Map.of(
                    "appeal_id", appealId.toString(),
                    "content_id", contentId,
                    "tenant_id", tenantId,
                    "user_id", userId
                ));

                logger.info("Appeal [{}] UPHELD by moderator {} for content {}", appealId, request.getModeratorId(), contentId);
            }

            AppealResponse resp = new AppealResponse();
            resp.setAppealId(appealId);
            resp.setTenantId(tenantId);
            resp.setContentId(contentId);
            resp.setModerationEventId(moderationEventId);
            resp.setUserId(userId);
            resp.setStatus(isOverturn ? "APPROVED" : "REJECTED");
            resp.setUserExplanation((String) appeal.get("user_explanation"));
            resp.setSubmittedAt(toInstant(appeal.get("submitted_at")));
            resp.setResolvedAt(now);
            resp.setResolvedBy(request.getModeratorId());
            resp.setResolutionAction(action);
            resp.setResolutionNotes(request.getResolutionNotes());
            resp.setCompensatingTrustWeight(compensatingWeight);
            return resp;
        });
    }

    // ══════════════════════════════════════════════════════════════════════════════
    // PRIVATE: Helpers
    // ══════════════════════════════════════════════════════════════════════════════

    private double compensateAndNeutralizeTrust(Long userId, String tenantId, UUID appealId) {
        try {
            // Find the most recent infraction trust event for this user
            String sql = """
                SELECT event_id, compartment, penalty, evidence_weight
                FROM trust_event
                WHERE user_id = ? AND event_type = 'INFRACTION' AND is_contested = FALSE
                ORDER BY occurred_at DESC
                LIMIT 1
                """;
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, userId);

            String dimension = "HARASSMENT";
            double penaltyToReverse = 15.0;

            if (!rows.isEmpty()) {
                Map<String, Object> ev = rows.get(0);
                dimension = (String) ev.get("compartment");
                penaltyToReverse = ((Number) ev.get("penalty")).doubleValue();
                UUID eventId = (UUID) ev.get("event_id");

                // Flag the original infraction event as contested so it no longer poisons standing
                jdbcTemplate.update("UPDATE trust_event SET is_contested = TRUE WHERE event_id = ?", eventId);
            }

            // Insert compensating trust observation
            trustCalculatorService.compensateFalsePositive(
                userId, tenantId, dimension, penaltyToReverse, "Overturned on appeal: " + appealId);

            return penaltyToReverse;
        } catch (Exception e) {
            logger.warn("Could not compensate trust for user {}: {}", userId, e.getMessage());
            return 0.0;
        }
    }

    private void appendLedgerLifecycleEvent(String tenantId, Long userId, Long contentId, String contentHash,
                                            UUID parentEventId, UUID appealId, String eventType,
                                            String lifecycleStatus, String decision) {
        try {
            String effectiveHash = contentHash != null ? contentHash : ("appeal:" + appealId);
            String signalsJson = objectMapper.writeValueAsString(Map.of(
                "parent_event_id", parentEventId.toString(),
                "appeal_id", appealId.toString(),
                "event_type", eventType,
                "lifecycle_status", lifecycleStatus
            ));
            jdbcTemplate.update("""
                INSERT INTO moderation_event
                  (tenant_id, user_id, content_id, content_hash, normalized_text, signals,
                   policy_version, decision, event_type, parent_event_id, lifecycle_status, appeal_id)
                VALUES (?, ?, ?, ?, NULL, ?::jsonb, 1, ?, ?, ?, ?, ?)
                """,
                tenantId, userId, contentId, effectiveHash, signalsJson,
                decision, eventType, parentEventId, lifecycleStatus, appealId);
        } catch (Exception e) {
            logger.warn("Could not append {} event to moderation_event ledger: {}", eventType, e.getMessage());
        }
    }

    private UUID findAssociatedModerationEvent(Long userId, String contentHash, String tenantId) {
        try {
            String sql = "SELECT id FROM moderation_event WHERE user_id = ? AND content_hash = ? AND tenant_id = ? ORDER BY created_at DESC LIMIT 1";
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, userId, contentHash, tenantId);
            if (!rows.isEmpty()) {
                return (UUID) rows.get(0).get("id");
            }

            // Fallback: latest event for user
            String fallbackSql = "SELECT id FROM moderation_event WHERE user_id = ? ORDER BY created_at DESC LIMIT 1";
            List<Map<String, Object>> fallbackRows = jdbcTemplate.queryForList(fallbackSql, userId);
            return fallbackRows.isEmpty() ? null : (UUID) fallbackRows.get(0).get("id");
        } catch (DataAccessException e) {
            return null;
        }
    }

    private AppealResponse mapToAppealResponse(Map<String, Object> r) {
        AppealResponse resp = new AppealResponse();
        resp.setAppealId((UUID) r.get("appeal_id"));
        resp.setTenantId((String) r.get("tenant_id"));
        resp.setContentId(((Number) r.get("content_id")).longValue());
        if (r.get("moderation_event_id") != null) {
            resp.setModerationEventId((UUID) r.get("moderation_event_id"));
        }
        resp.setUserId(((Number) r.get("user_id")).longValue());
        resp.setUserExplanation((String) r.get("user_explanation"));
        resp.setStatus((String) r.get("status"));
        resp.setSubmittedAt(toInstant(r.get("submitted_at")));
        resp.setResolvedAt(toInstant(r.get("resolved_at")));
        resp.setResolvedBy((String) r.get("resolved_by"));
        resp.setResolutionAction((String) r.get("resolution_action"));
        resp.setResolutionNotes((String) r.get("resolution_notes"));
        if (r.get("compensating_trust_weight") != null) {
            resp.setCompensatingTrustWeight(((Number) r.get("compensating_trust_weight")).doubleValue());
        }
        return resp;
    }

    private Map<String, Object> parseSignals(Object raw) {
        if (raw == null) return Map.of();
        try {
            return objectMapper.readValue(raw.toString(), new TypeReference<>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    private void logAudit(String actionType, String details, String referenceId, Long actorId) {
        try {
            String sql = """
                INSERT INTO audit_log (action_type, action_details, reference_type, reference_id, actor_id, actor_type, action_timestamp)
                VALUES (?, ?, 'APPEAL', ?, ?, 'ADMIN', NOW())
                """;
            jdbcTemplate.update(sql, actionType, details, referenceId, actorId);
        } catch (DataAccessException ignored) {}
    }

    private void recordOutboxEvent(String aggregateType, String aggregateId, String eventType, Map<String, Object> payload) {
        try {
            String json = objectMapper.writeValueAsString(payload);
            String sql = """
                INSERT INTO outbox_event (aggregate_type, aggregate_id, event_type, payload)
                VALUES (?, ?, ?, ?::jsonb)
                """;
            jdbcTemplate.update(sql, aggregateType, aggregateId, eventType, json);
        } catch (JsonProcessingException | DataAccessException ignored) {}
    }

    private static Instant toInstant(Object sqlTimestamp) {
        if (sqlTimestamp == null) return null;
        if (sqlTimestamp instanceof Timestamp ts) return ts.toInstant();
        if (sqlTimestamp instanceof Instant inst) return inst;
        return null;
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) return null;
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "…";
    }
}
