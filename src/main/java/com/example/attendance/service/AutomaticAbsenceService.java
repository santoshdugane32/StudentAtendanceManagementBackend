
package com.example.attendance.service;

import com.example.attendance.entity.Attendance;
import com.example.attendance.entity.AttendanceSettings;
import com.example.attendance.entity.AttendanceStatus;
import com.example.attendance.entity.Student;
import com.example.attendance.repository.AttendanceRepository;
import com.example.attendance.repository.StudentRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.mail.MailException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

@Service
@RequiredArgsConstructor
@Slf4j
public class AutomaticAbsenceService {

    private static final ZoneId TIME_ZONE =
            ZoneId.of("Asia/Kolkata");

    private final StudentRepository studentRepository;
    private final AttendanceRepository attendanceRepository;
    private final AttendanceSettingsService settingsService;
    private final EmailService emailService;

    @Transactional
    public int markAbsentStudentsForDate(LocalDate date) {
        return markAbsentStudentsForDate(
                date,
                LocalDate.now(TIME_ZONE),
                LocalTime.now(TIME_ZONE)
        );
    }

    @Transactional
    public int markAbsentStudentsForDate(
            LocalDate date,
            LocalDate today,
            LocalTime currentTime) {

        if (date == null) {
            throw new IllegalArgumentException(
                    "Attendance date cannot be null"
            );
        }

        // Do not mark future dates.
        if (date.isAfter(today)) {
            throw new IllegalArgumentException(
                    "Cannot mark future attendance as absent"
            );
        }

        AttendanceSettings settings = settingsService.getSettings();

        // Skip non-working days.
        DayOfWeek requestedDay = date.getDayOfWeek();

        if (!settingsService.isWorkingDay(requestedDay)) {
            log.info(
                    "Skipping automatic absence marking on non-working day: {}",
                    date
            );
            return 0;
        }

        // Do not mark today's attendance before closing time.
        LocalTime closingTime = settings.getClosingTime();

        if (date.equals(today)
                && currentTime.isBefore(closingTime)) {

            log.info(
                    "Skipping absence marking before closing time. " +
                            "Date: {}, Current time: {}, Closing time: {}",
                    today,
                    currentTime,
                    closingTime
            );

            return 0;
        }

        log.info(
                "Starting automatic absence marking for date: {}",
                date
        );

        List<Student> students = studentRepository.findAll();

        int absentCount = 0;
        int skippedCount = 0;
        int emailsSent = 0;
        int emailFailures = 0;

        for (Student student : students) {

            // Skip inactive students.
            if (!student.isActive()) {
                skippedCount++;
                continue;
            }

            // Preserve any existing attendance record.
            boolean attendanceExists =
                    attendanceRepository.existsByStudent_IdAndDate(
                            student.getId(),
                            date
                    );

            if (attendanceExists) {
                skippedCount++;
                continue;
            }

            // Create the ABSENT attendance record.
            Attendance attendance = new Attendance();

            attendance.setStudent(student);
            attendance.setDate(date);
            attendance.setStatus(AttendanceStatus.ABSENT);

            attendanceRepository.save(attendance);

            absentCount++;

            // Respect the global notifications toggle while still recording absences.
            if (!settings.isNotificationsEnabled()) {
                log.debug(
                        "Absence notifications disabled; skipping email for student ID: {}",
                        student.getId()
                );
                continue;
            }

            // Send an email to this newly marked absent student.
            String email = student.getEmail();

            if (email == null || email.isBlank()) {
                log.warn(
                        "No email address for student ID: {}. " +
                                "Absence was recorded, but email was skipped.",
                        student.getId()
                );
                continue;
            }

            try {
                String subject =
                        "Attendance Notification - Absent";

                String body =
                        "Hello " + student.getFullName() + ",\n\n"
                                + "Our Student Attendance Management System "
                                + "has recorded your attendance as ABSENT "
                                + "for " + date + ".\n\n"
                                + "If you believe this is incorrect, "
                                + "please contact your teacher or college "
                                + "administration.\n\n"
                                + "Regards,\n"
                                + "Student Attendance Management System";

                emailService.sendEmail(email, subject, body);

                emailsSent++;

                log.info(
                        "Absence notification email sent to student ID: {}",
                        student.getId()
                );

            } catch (MailException e) {
                emailFailures++;

                log.error(
                        "Failed to send absence email to student ID: {} (error={}). " +
                                "Attendance remains marked ABSENT.",
                        student.getId(),
                        e.getClass().getSimpleName()
                );
            }
        }

        log.info(
                "Automatic absence marking completed. Date: {}, " +
                        "Marked absent: {}, Skipped: {}, " +
                        "Emails sent: {}, Email failures: {}",
                date,
                absentCount,
                skippedCount,
                emailsSent,
                emailFailures
        );

        return absentCount;
    }
}
