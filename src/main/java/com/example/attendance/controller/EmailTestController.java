
package com.example.attendance.controller;

import com.example.attendance.service.EmailService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/email")
@RequiredArgsConstructor
public class EmailTestController {

    private final EmailService emailService;

    @PostMapping("/test")
    public ResponseEntity<String> sendTestEmail(
            @RequestParam String to) {

        emailService.sendEmail(
                to,
                "Student Attendance System - Test Email",
                "Hello! Your Gmail email notification "
                        + "configuration is working correctly."
        );

        return ResponseEntity.ok(
                "Test email sent successfully to " + to
        );
    }

    @GetMapping("/test-absence-notification")
    public ResponseEntity<String> testAbsenceNotification(
            @RequestParam String to) {

        emailService.sendEmail(
                to,
                "Attendance Notification - Absent",
                "Hello,\n\n"
                        + "This is a TEST of the automatic absence "
                        + "notification email.\n"
                        + "No attendance record was changed.\n\n"
                        + "Regards,\n"
                        + "Student Attendance Management System"
        );

        return ResponseEntity.ok(
                "Test absence notification sent to " + to
        );
    }

}
