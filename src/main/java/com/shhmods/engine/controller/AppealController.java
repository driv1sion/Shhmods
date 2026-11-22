package com.shhmods.engine.controller;

import com.shhmods.engine.appeal.AppealResponse;
import com.shhmods.engine.appeal.AppealService;
import com.shhmods.engine.appeal.AppealSubmissionRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/**
 * User-facing API for submitting and tracking moderation appeals.
 */
@RestController
@RequestMapping("/api/v1/appeals")
public class AppealController {

    private final AppealService appealService;

    public AppealController(AppealService appealService) {
        this.appealService = appealService;
    }

    /**
     * Submits an appeal against an automated moderation decision.
     */
    @PostMapping
    public ResponseEntity<?> submitAppeal(
            @RequestHeader(value = "X-User-Id", required = false) Long userId,
            @Valid @RequestBody AppealSubmissionRequest request) {
        try {
            AppealResponse response = appealService.submitAppeal(request, userId);
            return ResponseEntity.status(HttpStatus.CREATED).body(response);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("status", "ERROR", "message", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("status", "ERROR", "message", e.getMessage()));
        }
    }

    /**
     * Checks the current status of a submitted appeal.
     */
    @GetMapping("/{id}")
    public ResponseEntity<?> getAppealStatus(@PathVariable("id") UUID appealId) {
        try {
            AppealResponse response = appealService.getAppealById(appealId);
            return ResponseEntity.ok(response);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("status", "ERROR", "message", e.getMessage()));
        }
    }
}
