package com.example.attendance.service;

import com.example.attendance.exception.DuplicateResourceException;
import com.example.attendance.exception.ExternalServiceException;
import com.example.attendance.exception.ResourceNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;

@Slf4j
@Service
public class FaceRecognitionClient {

    public static final String SERVICE_KEY_HEADER = "X-Service-Key";
    public static final int MIN_SERVICE_KEY_LENGTH = 32;

    public static boolean isStrongServiceKey(String key) {
        return key != null && key.trim().length() >= MIN_SERVICE_KEY_LENGTH;
    }

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String apiKey;

    public FaceRecognitionClient(
            @Value("${face.recognition.url}") String baseUrl,
            @Value("${face.recognition.api-key:}") String apiKey,
            @Value("${face.recognition.connect-timeout-ms:5000}") long connectTimeoutMs,
            @Value("${face.recognition.read-timeout-ms:30000}") long readTimeoutMs,
            ObjectMapper objectMapper) {

        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
        requestFactory.setReadTimeout(Duration.ofMillis(readTimeoutMs));

        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
        this.objectMapper = objectMapper;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
    }

    public Map<String, Object> recognizeFace(
            byte[] imageBytes,
            String filename,
            String contentType) {

        ensureServiceKeyConfigured();

        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        addImagePart(body, imageBytes, filename, contentType);

        return executePost("/recognize-face", body, "recognize face");
    }

    public Map<String, Object> registerFace(
            Long studentId,
            byte[] imageBytes,
            String filename,
            String contentType) {

        ensureServiceKeyConfigured();

        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("student_id", String.valueOf(studentId));
        addImagePart(body, imageBytes, filename, contentType);

        return executePost("/register-face", body, "register face");
    }

    private void addImagePart(
            MultiValueMap<String, Object> body,
            byte[] imageBytes,
            String filename,
            String contentType) {

        String safeFilename = (filename == null || filename.isBlank()) ? "face.jpg" : filename;
        HttpHeaders partHeaders = new HttpHeaders();
        partHeaders.setContentType(MediaType.parseMediaType(contentType));

        ByteArrayResource resource = new ByteArrayResource(imageBytes) {
            @Override
            public String getFilename() {
                return safeFilename;
            }
        };

        body.add("file", new HttpEntity<>(resource, partHeaders));
    }

    private void ensureServiceKeyConfigured() {
        if (apiKey.isEmpty()) {
            log.error("Face recognition service API key is not configured");
            throw new ExternalServiceException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Face recognition service authentication is not configured."
            );
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> executePost(
            String uri,
            MultiValueMap<String, Object> body,
            String operation) {

        try {
            Map<String, Object> response = restClient.post()
                    .uri(uri)
                    .header(SERVICE_KEY_HEADER, apiKey)
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(body)
                    .retrieve()
                    .body(Map.class);

            if (response == null) {
                throw new ExternalServiceException(
                        HttpStatus.BAD_GATEWAY,
                        "Face recognition service returned an empty response"
                );
            }

            return response;
        } catch (RestClientResponseException ex) {
            throw translateUpstreamError(ex, operation);
        } catch (ResourceAccessException ex) {
            if (isTimeoutCause(ex)) {
                log.error("Face recognition service timed out during {}", operation);
                throw new ExternalServiceException(
                        HttpStatus.GATEWAY_TIMEOUT,
                        "FACE_SERVICE_TIMEOUT",
                        "The face recognition service timed out. Please try again.",
                        ex
                );
            }
            log.error("Face recognition service unreachable during {}", operation);
            throw new ExternalServiceException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "FACE_SERVICE_UNAVAILABLE",
                    "The face recognition service is temporarily unavailable. Please try again later.",
                    ex
            );
        } catch (RestClientException ex) {
            log.error("Face recognition client error during {}", operation);
            throw new ExternalServiceException(
                    HttpStatus.BAD_GATEWAY,
                    "FACE_SERVICE_ERROR",
                    "Face recognition service failed to process the image. Please try again later.",
                    ex
            );
        }
    }

    private boolean isTimeoutCause(Throwable ex) {
        Throwable current = ex;
        while (current != null) {
            if (current instanceof SocketTimeoutException
                    || current instanceof HttpTimeoutException) {
                return true;
            }
            String msg = current.getMessage();
            if (msg != null && msg.toLowerCase(Locale.ROOT).contains("timed out")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private RuntimeException translateUpstreamError(
            RestClientResponseException ex,
            String operation) {

        int statusCode = ex.getStatusCode().value();
        String detail = extractSafeDetail(ex.getResponseBodyAsString());

        if (statusCode == HttpStatus.BAD_REQUEST.value()) {
            String normalized = normalizeFaceBadRequestMessage(detail);
            return new IllegalArgumentException(normalized);
        }

        if (statusCode == HttpStatus.NOT_FOUND.value()) {
            return new ResourceNotFoundException(
                    detail != null ? detail : "Student ID does not exist."
            );
        }

        if (statusCode == HttpStatus.CONFLICT.value()) {
            return new DuplicateResourceException(
                    detail != null ? detail : "A face is already registered for this student."
            );
        }

        if (statusCode == HttpStatus.CONTENT_TOO_LARGE.value()) {
            return new IllegalArgumentException(
                    detail != null ? detail : "Uploaded image exceeds the maximum allowed size."
            );
        }

        if (statusCode == HttpStatus.SERVICE_UNAVAILABLE.value()) {
            log.error("Face recognition service unavailable (503) during {}", operation);
            return new ExternalServiceException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "FACE_SERVICE_UNAVAILABLE",
                    "The face recognition service is temporarily unavailable. Please try again later.",
                    ex
            );
        }

        log.error("Face recognition service returned HTTP {} during {}", statusCode, operation);
        return new ExternalServiceException(
                HttpStatus.BAD_GATEWAY,
                "FACE_SERVICE_ERROR",
                "Face recognition service failed to process the request. Please try again later.",
                ex
        );
    }

    private String normalizeFaceBadRequestMessage(String detail) {
        if (detail == null || detail.isBlank()) {
            return "Invalid face image request.";
        }
        String lower = detail.toLowerCase(Locale.ROOT);
        if (lower.contains("no face detected")) {
            return "No face detected. Please position your face clearly in front of the camera.";
        }
        if (lower.contains("multiple faces detected")) {
            return "Multiple faces detected. Please ensure only one person is visible.";
        }
        return detail;
    }

    private String extractSafeDetail(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            JsonNode detailNode = root.get("detail");
            if (detailNode != null && detailNode.isString()) {
                String text = detailNode.asString().trim();
                if (!text.isEmpty() && text.length() <= 300) {
                    return text;
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }
}
