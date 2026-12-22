
package com.example.attendance.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalTime;

@Entity
@Table(name = "attendance_settings")
@Getter
@Setter
@NoArgsConstructor
public class AttendanceSettings {

    @Id
    private Long id = 1L;

    @Column(name = "closing_time", nullable = false)
    private LocalTime closingTime = LocalTime.of(17, 15);

    @Column(name = "working_days", nullable = false, length = 100)
    private String workingDays =
            "MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY,SATURDAY";

    @Column(name = "notifications_enabled", nullable = false)
    private boolean notificationsEnabled = true;
}
