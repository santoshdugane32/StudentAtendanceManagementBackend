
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
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/attendance")
public class AttendanceController {

    public static final ZoneId ATTENDANCE_ZONE = ZoneId.of("Asia/Kolkata");

    private final AttendanceService attendanceService;
    private final FaceRecognitionClient faceRecognitionClient;

    public AttendanceController(
            AttendanceService attendanceService,
            FaceRecognitionClient faceRecognitionClient) {
        this.attendanceService = attendanceService;
        this.faceRecognitionClient = faceRecognitionClient;
    }

    // Existing manual attendance endpoint (ADMIN and TEACHER only)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('ADMIN', 'TEACHER')")
    public AttendanceResponse markAttendance(
            @Valid @RequestBody AttendanceRequest request,
            Authentication authentication) {
        return attendanceService.markAttendanceForPrincipal(request, authentication);
    }

    // Face-recognition attendance endpoint (ADMIN and TEACHER only)
    @PostMapping(
            value = "/face",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE
    )
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('ADMIN', 'TEACHER')")
    public AttendanceResponse markAttendanceByFace(
            @RequestParam("file") MultipartFile file,
            Authentication authentication) {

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
                    "Face not recognized. Please try again or contact your administrator.");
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
                LocalDate.now(ATTENDANCE_ZONE),
                com.example.attendance.entity.AttendanceStatus.PRESENT
        );

        return attendanceService.markAttendanceForPrincipal(request, authentication);
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'TEACHER')")
    public List<AttendanceResponse> getAllAttendance(Authentication authentication) {
        return attendanceService.getAllAttendanceForPrincipal(authentication);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'TEACHER')")
    public AttendanceResponse getAttendanceById(
            @PathVariable Long id,
            Authentication authentication) {
        return attendanceService.getAttendanceByIdForPrincipal(id, authentication);
    }

    @GetMapping("/student/{studentId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'TEACHER', 'STUDENT')")
    public List<AttendanceResponse> getAttendanceByStudent(
            @PathVariable Long studentId,
            Authentication authentication) {
        return attendanceService.getAttendanceByStudentForPrincipal(studentId, authentication);
    }

    @GetMapping("/date/{date}")
    @PreAuthorize("hasAnyRole('ADMIN', 'TEACHER')")
    public List<AttendanceResponse> getAttendanceByDate(
            @PathVariable
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate date,
            Authentication authentication) {
        return attendanceService.getAttendanceByDateForPrincipal(date, authentication);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'TEACHER')")
    public AttendanceResponse updateAttendance(
            @PathVariable Long id,
            @Valid @RequestBody AttendanceRequest request,
            Authentication authentication) {
        return attendanceService.updateAttendanceForPrincipal(id, request, authentication);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('ADMIN')")
    public void deleteAttendance(@PathVariable Long id) {
        attendanceService.deleteAttendance(id);
    }

    @GetMapping("/summary/today")
    @PreAuthorize("hasAnyRole('ADMIN', 'TEACHER')")
    public Map<String, Object> getTodaySummary(Authentication authentication) {
        LocalDate today = LocalDate.now(ATTENDANCE_ZONE);

        long present = attendanceService.countAttendanceByDateAndStatusForPrincipal(
                today,
                com.example.attendance.entity.AttendanceStatus.PRESENT,
                authentication
        );

        return Map.of(
                "date", today,
                "present", present
        );
    }
}
