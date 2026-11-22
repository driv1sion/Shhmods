package com.shhmods.engine.controller;

import com.shhmods.engine.appeal.AppealResponse;
import com.shhmods.engine.appeal.AppealService;
import com.shhmods.engine.appeal.AppealSubmissionRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for AppealController covering submission status codes and appeal retrieval.
 */
@ExtendWith(MockitoExtension.class)
public class AppealControllerTest {

    @Mock
    private AppealService appealService;

    private AppealController appealController;

    @BeforeEach
    void setUp() {
        appealController = new AppealController(appealService);
    }

    @Test
    void testSubmitAppeal_Success_Returns201Created() {
        AppealSubmissionRequest request = new AppealSubmissionRequest(101L, "tenant_a", "Fair comment context");
        UUID appealId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        AppealResponse mockResponse = AppealResponse.of(appealId, "tenant_a", 101L, eventId, 42L, "PENDING", "Fair comment context", Instant.now());

        when(appealService.submitAppeal(request, 42L)).thenReturn(mockResponse);

        ResponseEntity<?> response = appealController.submitAppeal(42L, request);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertSame(mockResponse, response.getBody());
        verify(appealService).submitAppeal(request, 42L);
    }

    @Test
    void testSubmitAppeal_ContentNotFound_Returns404NotFound() {
        AppealSubmissionRequest request = new AppealSubmissionRequest(999L, "tenant_a", "Fair comment context");
        when(appealService.submitAppeal(request, 42L))
            .thenThrow(new IllegalArgumentException("Content not found with ID: 999"));

        ResponseEntity<?> response = appealController.submitAppeal(42L, request);

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertTrue(response.getBody() instanceof Map);
        Map<?, ?> body = (Map<?, ?>) response.getBody();
        assertEquals("ERROR", body.get("status"));
        assertEquals("Content not found with ID: 999", body.get("message"));
    }

    @Test
    void testSubmitAppeal_DuplicatePendingAppeal_Returns409Conflict() {
        AppealSubmissionRequest request = new AppealSubmissionRequest(101L, "tenant_a", "Duplicate submission");
        when(appealService.submitAppeal(request, 42L))
            .thenThrow(new IllegalStateException("An active appeal is already pending for content ID: 101"));

        ResponseEntity<?> response = appealController.submitAppeal(42L, request);

        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        assertTrue(response.getBody() instanceof Map);
        Map<?, ?> body = (Map<?, ?>) response.getBody();
        assertEquals("ERROR", body.get("status"));
        assertTrue(((String) body.get("message")).contains("already pending"));
    }

    @Test
    void testGetAppealStatus_Found_Returns200Ok() {
        UUID appealId = UUID.randomUUID();
        AppealResponse mockResponse = AppealResponse.of(appealId, "tenant_a", 101L, UUID.randomUUID(), 42L, "APPROVED", "Overturned", Instant.now());

        when(appealService.getAppealById(appealId)).thenReturn(mockResponse);

        ResponseEntity<?> response = appealController.getAppealStatus(appealId);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertSame(mockResponse, response.getBody());
        verify(appealService).getAppealById(appealId);
    }

    @Test
    void testGetAppealStatus_NotFound_Returns404NotFound() {
        UUID appealId = UUID.randomUUID();
        when(appealService.getAppealById(appealId))
            .thenThrow(new IllegalArgumentException("Appeal not found: " + appealId));

        ResponseEntity<?> response = appealController.getAppealStatus(appealId);

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertTrue(response.getBody() instanceof Map);
        Map<?, ?> body = (Map<?, ?>) response.getBody();
        assertEquals("ERROR", body.get("status"));
        assertEquals("Appeal not found: " + appealId, body.get("message"));
    }
}
