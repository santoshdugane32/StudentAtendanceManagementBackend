
package com.example.attendance.service;

import com.example.attendance.entity.AttendanceSettings;
import com.example.attendance.repository.AttendanceSettingsRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AttendanceSettingsService {

    private static final Long SETTINGS_ID = 1L;

    private final AttendanceSettingsRepository settingsRepository;

    // Cached settings are shared across scheduler calls.
    private volatile AttendanceSettings cachedSettings;

    @Transactional
    public AttendanceSettings getSettings() {
        AttendanceSettings settings = cachedSettings;

        if (settings != null) {
            return settings;
        }

        synchronized (this) {
            settings = cachedSettings;

            if (settings == null) {
                settings = settingsRepository.findById(SETTINGS_ID)
                        .orElseGet(() -> {
                            AttendanceSettings defaults =
                                    new AttendanceSettings();

                            defaults.setId(SETTINGS_ID);

                            return settingsRepository.save(defaults);
                        });

                cachedSettings = settings;
            }
        }

        return settings;
    }

    @Transactional
    public AttendanceSettings updateSettings(
            LocalTime closingTime,
            String workingDays,
            boolean notificationsEnabled) {

        if (closingTime == null) {
            throw new IllegalArgumentException(
                    "Closing time is required");
        }

        Set<DayOfWeek> days = Arrays.stream(
                        workingDays == null
                                ? new String[0]
                                : workingDays.split(","))
                .map(String::trim)
                .filter(day -> !day.isEmpty())
                .map(day -> {
                    try {
                        return DayOfWeek.valueOf(
                                day.toUpperCase());
                    } catch (IllegalArgumentException exception) {
                        throw new IllegalArgumentException(
                                "Invalid working day: " + day);
                    }
                })
                .collect(Collectors.toSet());

        if (days.isEmpty()) {
            throw new IllegalArgumentException(
                    "Select at least one working day");
        }

        AttendanceSettings settings = getSettings();

        settings.setClosingTime(closingTime);
        settings.setWorkingDays(
                days.stream()
                        .sorted()
                        .map(Enum::name)
                        .collect(Collectors.joining(","))
        );
        settings.setNotificationsEnabled(notificationsEnabled);

        AttendanceSettings saved =
                settingsRepository.save(settings);

        // Immediately refresh the cache after saving.
        cachedSettings = saved;

        return saved;
    }

    public boolean isWorkingDay(DayOfWeek day) {
        return Arrays.stream(
                        getSettings().getWorkingDays().split(","))
                .map(String::trim)
                .anyMatch(value ->
                        value.equalsIgnoreCase(day.name()));
    }
}
