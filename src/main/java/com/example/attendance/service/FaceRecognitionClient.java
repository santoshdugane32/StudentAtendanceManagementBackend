package com.example.attendance.service;

import com.example.attendance.exception.ExternalServiceException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.Map;

@Service
public class FaceRecognitionClient {

    private final RestClient restClient;

    public FaceRecognitionClient(
            @Value("${face.recognition.url}") String baseUrl) {
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .build();
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> recognizeFace(
            byte[] imageBytes,
            String filename,
            String contentType) {

        MultipartBodyBuilder bodyBuilder = new MultipartBodyBuilder();

        bodyBuilder.part("file", new ByteArrayResource(imageBytes) {
            @Override
            public String getFilename() {
                return filename;
            }
        }).contentType(MediaType.parseMediaType(contentType));

        try {
            Map<String, Object> response = restClient.post()
                    .uri("/recognize-face")
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(bodyBuilder.build())
                    .retrieve()
                    .body(Map.class);

            if (response == null) {
                throw new ExternalServiceException(
                        HttpStatus.BAD_GATEWAY,
                        "Face recognition service returned an empty response"
                );
            }

            return response;
        } catch (ResourceAccessException ex) {
            throw new ExternalServiceException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Face recognition service is currently unavailable. Please try again later.",
                    ex
            );
        } catch (RestClientException ex) {
            throw new ExternalServiceException(
                    HttpStatus.BAD_GATEWAY,
                    "Face recognition service failed to process the image. Please try again later.",
                    ex
            );
        }
    }
}
