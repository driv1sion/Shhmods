package com.shhmods.engine.health;

import com.shhmods.engine.ml.OnnxClassifierService;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Spring Boot Actuator HealthIndicator that monitors the status and readiness
 * of the Zero-Shot ONNX Runtime text classification model.
 */
@Component("onnxModel")
public class OnnxModelHealthIndicator implements HealthIndicator {

    private final OnnxClassifierService onnxClassifierService;

    public OnnxModelHealthIndicator(OnnxClassifierService onnxClassifierService) {
        this.onnxClassifierService = onnxClassifierService;
    }

    @Override
    public Health health() {
        if (onnxClassifierService != null && onnxClassifierService.isInitialized()) {
            return Health.up()
                    .withDetail("model_name", "toxic-bert-v1.0")
                    .withDetail("framework", "ONNX Runtime 1.17.1")
                    .withDetail("execution_provider", "CPUExecutionProvider")
                    .withDetail("max_sequence_length", 128)
                    .withDetail("status", "READY")
                    .build();
        } else {
            return Health.down()
                    .withDetail("model_name", "toxic-bert-v1.0")
                    .withDetail("status", "UNINITIALIZED")
                    .withDetail("error", "ONNX model session or tokenizer could not be initialized")
                    .build();
        }
    }
}
