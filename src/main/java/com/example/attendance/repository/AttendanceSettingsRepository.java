
package com.example.attendance.repository;

import com.example.attendance.entity.AttendanceSettings;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AttendanceSettingsRepository
        extends JpaRepository<AttendanceSettings, Long> {
}
