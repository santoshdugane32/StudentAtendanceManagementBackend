package com.example.attendance.config;

import com.example.attendance.service.FaceRecognitionClient;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Fails fast during startup when required production settings are missing,
 * blank, or unexpanded. Never includes configuration values or secrets in
 * error messages.
 */
@Component
@Profile("prod")
public class ProductionConfigValidator implements InitializingBean {

    private final Environment environment;

    public ProductionConfigValidator(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void afterPropertiesSet() {
        List<String> invalidSettings = new ArrayList<>();

        String frontendUrl = readPropertySafely("app.frontend-url");
        if (isMissingOrUnresolved(frontendUrl)) {
            invalidSettings.add("FRONTEND_URL (app.frontend-url)");
        }

        String corsOrigins = readPropertySafely("app.cors.allowed-origins");
        if (isMissingOrUnresolved(corsOrigins) || parseOrigins(corsOrigins).isEmpty()) {
            invalidSettings.add("CORS_ALLOWED_ORIGINS (app.cors.allowed-origins)");
        }

        String faceApiKey = readPropertySafely("face.recognition.api-key");
        if (isMissingOrUnresolved(faceApiKey)) {
            invalidSettings.add("FACE_SERVICE_API_KEY (face.recognition.api-key)");
        } else if (!FaceRecognitionClient.isStrongServiceKey(faceApiKey)) {
            invalidSettings.add(
                    "FACE_SERVICE_API_KEY (must be at least "
                            + FaceRecognitionClient.MIN_SERVICE_KEY_LENGTH
                            + " characters)"
            );
        }

        if (!invalidSettings.isEmpty()) {
            throw new IllegalStateException(
                    "Missing required production configuration: " + String.join(", ", invalidSettings)
            );
        }
    }

    private String readPropertySafely(String key) {
        try {
            return environment.getProperty(key);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private boolean isMissingOrUnresolved(String value) {
        if (value == null) {
            return true;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() || (trimmed.startsWith("${") && trimmed.endsWith("}"));
    }

    private List<String> parseOrigins(String rawOrigins) {
        return Arrays.stream(rawOrigins.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isEmpty())
                .toList();
    }
}
