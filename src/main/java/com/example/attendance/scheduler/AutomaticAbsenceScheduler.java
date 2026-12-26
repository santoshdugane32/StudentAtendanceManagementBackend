
package com.example.attendance.scheduler;

import com.example.attendance.entity.AttendanceSettings;
import com.example.attendance.service.AttendanceSettingsService;
import com.example.attendance.service.AutomaticAbsenceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

@Component
@ConditionalOnProperty(
        name = "app.absence.scheduler.enabled",
        havingValue = "true",
        matchIfMissing = true
)
@RequiredArgsConstructor
@Slf4j
public class AutomaticAbsenceScheduler {

    private static final ZoneId TIME_ZONE =
            ZoneId.of("Asia/Kolkata");

    private final AutomaticAbsenceService automaticAbsenceService;
    private final AttendanceSettingsService settingsService;
    private final AbsenceProcessingGuard processingGuard;

    @Scheduled(cron = "0 * * * * *", zone = "Asia/Kolkata")
    public void markAbsentStudents() {
        markAbsentStudents(
                LocalDate.now(TIME_ZONE),
                LocalTime.now(TIME_ZONE)
        );
    }

    public void markAbsentStudents(LocalDate today, LocalTime currentTime) {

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
