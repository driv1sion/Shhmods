package com.shhmods.engine.appeal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shhmods.engine.trust.TrustCalculatorService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for AppealService covering submission, duplicate guards,
 * moderator queue querying with immutable evidence snapshots, and non-destructive resolution.
 */
@ExtendWith(MockitoExtension.class)
public class AppealServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private TrustCalculatorService trustCalculatorService;

    @Mock
    private TransactionTemplate transactionTemplate;

    private ObjectMapper objectMapper;
    private AppealService appealService;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        // Configure transactionTemplate mock to execute callback immediately
        lenient().when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(new SimpleTransactionStatus());
        });

        appealService = new AppealService(jdbcTemplate, objectMapper, trustCalculatorService, transactionTemplate);
    }

    // ── Submission Tests ─────────────────────────────────────────────────────────

    @Test
    void testSubmitAppeal_Success() {
        AppealSubmissionRequest req = new AppealSubmissionRequest(101L, "tenant1", "I was quoting an article contextually.");

        // 1. Content exists
        Map<String, Object> contentRow = Map.of(
            "content_id", 101L,
            "tenant_id", "tenant1",
            "user_id", 42L,
            "content_hash", "hash_abc",
            "is_visible", false,
            "appeal_status", "NONE"
        );
        when(jdbcTemplate.queryForList(contains("FROM content WHERE content_id = ?"), eq(101L)))
            .thenReturn(List.of(contentRow));

        // 2. No pending appeal exists
        when(jdbcTemplate.queryForObject(contains("COUNT(*) FROM appeal WHERE content_id = ? AND status = 'PENDING'"), eq(Integer.class), eq(101L)))
            .thenReturn(0);

        // 3. Moderation event lookup returns event ID
        UUID eventId = UUID.randomUUID();
        when(jdbcTemplate.queryForList(contains("FROM moderation_event"), eq(42L), eq("hash_abc"), eq("tenant1")))
            .thenReturn(List.of(Map.of("id", eventId)));

        AppealResponse response = appealService.submitAppeal(req, 42L);

        assertNotNull(response);
        assertNotNull(response.getAppealId());
        assertEquals(101L, response.getContentId());
        assertEquals("PENDING", response.getStatus());
        assertEquals("I was quoting an article contextually.", response.getUserExplanation());
        assertEquals(eventId, response.getModerationEventId());

        // Verify DB updates
        verify(jdbcTemplate).update(contains("INSERT INTO appeal"), eq(response.getAppealId()), eq("tenant1"),
            eq(101L), eq(eventId), eq(42L), eq("I was quoting an article contextually."), any(), any(), any());
        verify(jdbcTemplate).update(contains("UPDATE content SET appeal_status = 'PENDING_APPEAL' WHERE content_id = ?"), eq(101L));
        verify(jdbcTemplate).update(contains("INSERT INTO moderation_event"), eq("tenant1"), eq(42L), eq(101L), eq("hash_abc"), anyString(), eq("APPEALED"), eq("APPEAL_SUBMITTED"), eq(eventId), eq("APPEALED"), eq(response.getAppealId()));
    }

    @Test
    void testSubmitAppeal_ContentNotFound_ThrowsException() {
        AppealSubmissionRequest req = new AppealSubmissionRequest(999L, "tenant1", "Explanation");

        when(jdbcTemplate.queryForList(contains("FROM content WHERE content_id = ?"), eq(999L)))
            .thenReturn(List.of());

        assertThrows(IllegalArgumentException.class, () -> appealService.submitAppeal(req, 42L));
    }

    @Test
    void testSubmitAppeal_DuplicatePendingAppeal_ThrowsConflict() {
        AppealSubmissionRequest req = new AppealSubmissionRequest(101L, "tenant1", "Duplicate appeal");

        Map<String, Object> contentRow = Map.of(
            "content_id", 101L,
            "tenant_id", "tenant1",
            "user_id", 42L,
            "content_hash", "hash_abc",
            "is_visible", false,
            "appeal_status", "PENDING_APPEAL"
        );
        when(jdbcTemplate.queryForList(contains("FROM content WHERE content_id = ?"), eq(101L)))
            .thenReturn(List.of(contentRow));

        // Active appeal already exists
        when(jdbcTemplate.queryForObject(contains("COUNT(*) FROM appeal WHERE content_id = ? AND status = 'PENDING'"), eq(Integer.class), eq(101L)))
            .thenReturn(1);

        assertThrows(IllegalStateException.class, () -> appealService.submitAppeal(req, 42L));
    }

    // ── Inspection Queue Tests ───────────────────────────────────────────────────

    @Test
    void testGetAppeals_ReturnsEnrichedQueueWithSignalsSnapshot() throws Exception {
        UUID appealId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());

        Map<String, Object> signals = Map.of(
            "onnx_toxic", true,
            "onnx_toxicity_score", 0.82,
            "spam_trust", 75.0,
            "model_abstained", true
        );
        String signalsJson = objectMapper.writeValueAsString(signals);

        Map<String, Object> row = Map.ofEntries(
            Map.entry("appeal_id", appealId),
            Map.entry("tenant_id", "tenant1"),
            Map.entry("content_id", 101L),
            Map.entry("user_id", 42L),
            Map.entry("username", "alice"),
            Map.entry("content_text", "Borderline remark"),
            Map.entry("content_type", "POST"),
            Map.entry("is_visible", false),
            Map.entry("user_explanation", "Misunderstood idiom"),
            Map.entry("status", "PENDING"),
            Map.entry("submitted_at", now),
            Map.entry("moderation_event_id", eventId),
            Map.entry("original_decision", "REVIEW"),
            Map.entry("recorded_signals", signalsJson),
            Map.entry("policy_version", 1),
            Map.entry("decision_created_at", now)
        );

        when(jdbcTemplate.queryForList(contains("FROM appeal a"), eq("tenant1"), eq("PENDING"), eq(50), eq(0)))
            .thenReturn(List.of(row));

        List<AppealDetailDto> appeals = appealService.getAppeals("tenant1", "PENDING", 50, 0);

        assertNotNull(appeals);
        assertEquals(1, appeals.size());
        AppealDetailDto dto = appeals.get(0);
        assertEquals(appealId, dto.getAppealId());
        assertEquals("alice", dto.getUsername());
        assertEquals("Borderline remark", dto.getContentText());
        assertEquals("Misunderstood idiom", dto.getUserExplanation());
        assertEquals("REVIEW", dto.getOriginalDecision());

        // Verify signals snapshot deserialized
        assertNotNull(dto.getSignals());
        assertEquals(0.82, (Double) dto.getSignals().get("onnx_toxicity_score"), 0.001);
        assertEquals(true, dto.getSignals().get("model_abstained"));
    }

    // ── Resolution Tests ─────────────────────────────────────────────────────────

    @Test
    void testResolveAppeal_Overturn_RestoresVisibilityAndCompensatesTrust() {
        UUID appealId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        UUID trustEventId = UUID.randomUUID();

        Map<String, Object> appealRow = Map.of(
            "appeal_id", appealId,
            "tenant_id", "tenant1",
            "content_id", 101L,
            "moderation_event_id", eventId,
            "user_id", 42L,
            "status", "PENDING",
            "user_explanation", "Context was benign",
            "submitted_at", Timestamp.from(Instant.now())
        );

        when(jdbcTemplate.queryForList(contains("SELECT appeal_id, tenant_id, content_id"), eq(appealId)))
            .thenReturn(List.of(appealRow));

        // Mock recent infraction trust event
        Map<String, Object> trustEventRow = Map.of(
            "event_id", trustEventId,
            "compartment", "HARASSMENT",
            "penalty", 20.0,
            "evidence_weight", 20.0
        );
        when(jdbcTemplate.queryForList(contains("FROM trust_event"), eq(42L)))
            .thenReturn(List.of(trustEventRow));

        AppealResolutionRequest resolution = new AppealResolutionRequest("OVERTURN", "Approved on context review", "moderator_dan");
        AppealResponse response = appealService.resolveAppeal(appealId, resolution);

        assertNotNull(response);
        assertEquals("APPROVED", response.getStatus());
        assertEquals("OVERTURN", response.getResolutionAction());
        assertEquals("Approved on context review", response.getResolutionNotes());
        assertEquals("moderator_dan", response.getResolvedBy());
        assertEquals(20.0, response.getCompensatingTrustWeight());

        // 1. Verify content restored to visible
        verify(jdbcTemplate).update(contains("UPDATE content SET is_visible = TRUE, appeal_status = 'OVERTURNED' WHERE content_id = ?"), eq(101L));

        // 2. Verify content flag resolved
        verify(jdbcTemplate).update(contains("UPDATE content_flag"), eq(101L));

        // 3. Verify original infraction trust event marked as contested
        verify(jdbcTemplate).update(contains("UPDATE trust_event SET is_contested = TRUE WHERE event_id = ?"), eq(trustEventId));

        // 4. Verify compensating trust observation applied
        verify(trustCalculatorService).compensateFalsePositive(eq(42L), eq("tenant1"), eq("HARASSMENT"), eq(20.0), contains("Overturned on appeal"));

        // 5. Verify append-only compensating event inserted into moderation_event
        verify(jdbcTemplate).update(contains("INSERT INTO moderation_event"), eq("tenant1"), eq(42L), eq(101L), anyString(), anyString(), eq("ALLOW"), eq("APPEAL_OVERTURNED"), eq(eventId), eq("OVERTURNED_ON_APPEAL"), eq(appealId));

        // 6. Verify appeal table updated
        verify(jdbcTemplate).update(contains("SET status = 'APPROVED'"), eq("Approved on context review"), eq("moderator_dan"), eq(20.0), eq(appealId));
    }

    @Test
    void testResolveAppeal_Uphold_KeepsContentHidden() {
        UUID appealId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();

        Map<String, Object> appealRow = Map.of(
            "appeal_id", appealId,
            "tenant_id", "tenant1",
            "content_id", 101L,
            "moderation_event_id", eventId,
            "user_id", 42L,
            "status", "PENDING",
            "user_explanation", "I did not mean it",
            "submitted_at", Timestamp.from(Instant.now())
        );

        when(jdbcTemplate.queryForList(contains("SELECT appeal_id, tenant_id, content_id"), eq(appealId)))
            .thenReturn(List.of(appealRow));

        AppealResolutionRequest resolution = new AppealResolutionRequest("UPHOLD", "Content clearly violates policy", "moderator_dan");
        AppealResponse response = appealService.resolveAppeal(appealId, resolution);

        assertNotNull(response);
        assertEquals("REJECTED", response.getStatus());
        assertEquals("UPHOLD", response.getResolutionAction());

        // 1. Verify content NOT restored to visible; appeal_status set to UPHELD
        verify(jdbcTemplate).update(contains("UPDATE content SET appeal_status = 'UPHELD' WHERE content_id = ?"), eq(101L));
        verify(jdbcTemplate, never()).update(contains("UPDATE content SET is_visible = TRUE"), any(Object.class));

        // 2. Verify trust NOT compensated
        verify(trustCalculatorService, never()).compensateFalsePositive(anyLong(), anyString(), anyString(), anyDouble(), anyString());

        // 3. Verify append-only uphold event inserted into moderation_event
        verify(jdbcTemplate).update(contains("INSERT INTO moderation_event"), eq("tenant1"), eq(42L), eq(101L), anyString(), anyString(), eq("UPHELD"), eq("APPEAL_UPHELD"), eq(eventId), eq("UPHELD_ON_APPEAL"), eq(appealId));
    }

    @Test
    void testResolveAppeal_NotFound_ThrowsException() {
        UUID randomId = UUID.randomUUID();
        when(jdbcTemplate.queryForList(contains("SELECT appeal_id, tenant_id, content_id"), eq(randomId)))
            .thenReturn(List.of());

        AppealResolutionRequest resolution = new AppealResolutionRequest("OVERTURN", "notes", "mod");
        assertThrows(IllegalArgumentException.class, () -> appealService.resolveAppeal(randomId, resolution));
    }

    @Test
    void testResolveAppeal_AlreadyResolved_ThrowsConflict() {
        UUID appealId = UUID.randomUUID();
        Map<String, Object> appealRow = Map.of(
            "appeal_id", appealId,
            "tenant_id", "tenant1",
            "content_id", 101L,
            "status", "APPROVED" // Already resolved
        );

        when(jdbcTemplate.queryForList(contains("SELECT appeal_id, tenant_id, content_id"), eq(appealId)))
            .thenReturn(List.of(appealRow));

        AppealResolutionRequest resolution = new AppealResolutionRequest("OVERTURN", "notes", "mod");
        assertThrows(IllegalStateException.class, () -> appealService.resolveAppeal(appealId, resolution));
    }
}
