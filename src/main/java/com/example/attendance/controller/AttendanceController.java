
package com.example.attendance.controller;

import com.example.attendance.dto.AttendanceRequest;
import com.example.attendance.dto.AttendanceResponse;
import com.example.attendance.exception.ExternalServiceException;
import com.example.attendance.service.AttendanceService;
import com.example.attendance.service.FaceRecognitionClient;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/attendance")
public class AttendanceController {

    private final AttendanceService attendanceService;
    private final FaceRecognitionClient faceRecognitionClient;

    public AttendanceController(
            AttendanceService attendanceService,
            FaceRecognitionClient faceRecognitionClient) {
        this.attendanceService = attendanceService;
        this.faceRecognitionClient = faceRecognitionClient;
    }

    // Existing manual attendance endpoint
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AttendanceResponse markAttendance(
            @Valid @RequestBody AttendanceRequest request) {
        return attendanceService.markAttendance(request);
    }

    // New face-recognition attendance endpoint
    @PostMapping(
            value = "/face",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE
    )
    @ResponseStatus(HttpStatus.CREATED)
    public AttendanceResponse markAttendanceByFace(
            @RequestParam("file") MultipartFile file) {

        if (file.isEmpty()) {
            throw new IllegalArgumentException("Please upload a face image");
        }

        String contentType = file.getContentType();

        if (contentType == null || !contentType.startsWith("image/")) {
            throw new IllegalArgumentException(
                    "Uploaded file must be an image");
        }

        byte[] imageBytes;
        try {
            imageBytes = file.getBytes();
        } catch (IOException ex) {
            throw new IllegalArgumentException("Unable to read the uploaded image file");
        }

        Map<String, Object> result =
                faceRecognitionClient.recognizeFace(
                        imageBytes,
                        file.getOriginalFilename() == null
                                ? "face.jpg"
                                : file.getOriginalFilename(),
                        contentType
                );

        if (result == null || !Boolean.TRUE.equals(result.get("recognized"))) {
            throw new IllegalArgumentException(
                    "Student could not be recognized");
        }

        Object studentIdValue = result.get("student_id");

        if (!(studentIdValue instanceof Number)) {
            throw new ExternalServiceException(
                    HttpStatus.BAD_GATEWAY,
                    "Face recognition service returned an invalid student ID");
        }

        Long studentId = ((Number) studentIdValue).longValue();

        AttendanceRequest request = new AttendanceRequest(
                studentId,
                LocalDate.now(),
                com.example.attendance.entity.AttendanceStatus.PRESENT
        );

        return attendanceService.markAttendance(request);
    }

    @GetMapping
    public List<AttendanceResponse> getAllAttendance() {
        return attendanceService.getAllAttendance();
    }

    @GetMapping("/{id}")
    public AttendanceResponse getAttendanceById(@PathVariable Long id) {
        return attendanceService.getAttendanceById(id);
    }

    @GetMapping("/student/{studentId}")
    public List<AttendanceResponse> getAttendanceByStudent(
            @PathVariable Long studentId) {
        return attendanceService.getAttendanceByStudent(studentId);
    }

    @GetMapping("/date/{date}")
    public List<AttendanceResponse> getAttendanceByDate(
            @PathVariable
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate date) {
        return attendanceService.getAttendanceByDate(date);
    }

    @PutMapping("/{id}")
    public AttendanceResponse updateAttendance(
            @PathVariable Long id,
            @Valid @RequestBody AttendanceRequest request) {
        return attendanceService.updateAttendance(id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteAttendance(@PathVariable Long id) {
        attendanceService.deleteAttendance(id);
    }
    @GetMapping("/summary/today")
    public Map<String, Object> getTodaySummary() {
        LocalDate today = LocalDate.now();

        long present = attendanceService.countAttendanceByDateAndStatus(
                today,
                com.example.attendance.entity.AttendanceStatus.PRESENT
        );

        return Map.of(
                "date", today,
                "present", present
        );
    }
}
