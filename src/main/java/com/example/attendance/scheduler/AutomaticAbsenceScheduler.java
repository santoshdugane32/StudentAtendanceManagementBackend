
package com.example.attendance.scheduler;

import com.example.attendance.entity.AttendanceSettings;
import com.example.attendance.service.AttendanceSettingsService;
import com.example.attendance.service.AutomaticAbsenceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

@Component
@RequiredArgsConstructor
@Slf4j
public class AutomaticAbsenceScheduler {

    private static final ZoneId TIME_ZONE =
            ZoneId.of("Asia/Kolkata");

    private final AutomaticAbsenceService automaticAbsenceService;
    private final AttendanceSettingsService settingsService;
    private final AbsenceProcessingGuard processingGuard;

    @Scheduled(cron = "0 * * * * MON-SAT", zone = "Asia/Kolkata")
    public void markAbsentStudents() {

        LocalDate today = LocalDate.now(TIME_ZONE);
        LocalTime currentTime = LocalTime.now(TIME_ZONE);

        AttendanceSettings settings = settingsService.getSettings();

        if (!settingsService.isWorkingDay(today.getDayOfWeek())) {
            return;
        }

        if (currentTime.isBefore(settings.getClosingTime())) {
            return;
        }

        if (processingGuard.hasProcessed(today)) {
            return;
        }

        log.info("Starting scheduled absence marking for {}", today);

        try {
            int absentCount =
                    automaticAbsenceService.markAbsentStudentsForDate(today);

            processingGuard.markProcessed(today);

            log.info(
                    "Scheduled absence marking completed for {}. New absences: {}",
                    today,
                    absentCount
            );
        } catch (Exception exception) {
            log.error(
                    "Automatic absence marking failed for {}. It can retry on the next scheduled check.",
                    today,
                    exception
            );
        }
    }
}
