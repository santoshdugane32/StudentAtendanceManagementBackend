
package com.example.attendance.scheduler;

import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicReference;

@Component
public class AbsenceProcessingGuard {

    private final AtomicReference<LocalDate> lastProcessedDate =
            new AtomicReference<>();

    public boolean hasProcessed(LocalDate date) {
        return date.equals(lastProcessedDate.get());
    }

    public void markProcessed(LocalDate date) {
        lastProcessedDate.set(date);
    }
}
