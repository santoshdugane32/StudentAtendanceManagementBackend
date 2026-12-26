
package com.example.attendance.scheduler;

import com.example.attendance.entity.AttendanceSettings;
import com.example.attendance.service.AttendanceSettingsService;
import com.example.attendance.service.AutomaticAbsenceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

@Component
@ConditionalOnProperty(
        name = "app.absence.startup.enabled",
        havingValue = "true",
        matchIfMissing = true
)
@RequiredArgsConstructor
@Slf4j
public class AutomaticAbsenceStartup {

    private static final ZoneId TIME_ZONE =
            ZoneId.of("Asia/Kolkata");

    private final AutomaticAbsenceService automaticAbsenceService;
    private final AttendanceSettingsService settingsService;
    private final AbsenceProcessingGuard processingGuard;

    @EventListener(ApplicationReadyEvent.class)
    public void handleApplicationStartup() {

        LocalDate today = LocalDate.now(TIME_ZONE);
        LocalTime currentTime = LocalTime.now(TIME_ZONE);

        AttendanceSettings settings = settingsService.getSettings();

        if (!settingsService.isWorkingDay(today.getDayOfWeek())) {
            log.info("Startup catch-up skipped: {} is not a working day.", today);
            return;
        }

        if (currentTime.isBefore(settings.getClosingTime())) {
            log.info("Startup catch-up skipped: closing time has not passed.");
            return;
        }

        if (processingGuard.hasProcessed(today)) {
            log.info("Startup catch-up skipped: {} was already processed.", today);
            return;
        }

        log.info("Running startup attendance catch-up for {}", today);

        try {
            int absentCount =
                    automaticAbsenceService.markAbsentStudentsForDate(today);

            processingGuard.markProcessed(today);

            log.info(
                    "Startup catch-up completed for {}. New absences: {}",
                    today,
                    absentCount
            );
        } catch (Exception exception) {
            log.error(
                    "Startup attendance catch-up failed for {}.",
                    today,
                    exception
            );
        }
    }
}
