package com.example.attendance.service;

import com.example.attendance.dto.AttendanceRequest;
import com.example.attendance.dto.AttendanceResponse;
import com.example.attendance.entity.Attendance;
import com.example.attendance.entity.AttendanceStatus;
import com.example.attendance.entity.Student;
import com.example.attendance.exception.DuplicateResourceException;
import com.example.attendance.exception.ResourceNotFoundException;
import com.example.attendance.repository.AttendanceRepository;
import com.example.attendance.repository.StudentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

@Service
public class AttendanceService {

    private final AttendanceRepository attendanceRepository;
    private final StudentRepository studentRepository;

    public AttendanceService(
            AttendanceRepository attendanceRepository,
            StudentRepository studentRepository) {
        this.attendanceRepository = attendanceRepository;
        this.studentRepository = studentRepository;
    }

    @Transactional
    public AttendanceResponse markAttendance(AttendanceRequest request) {

        Student student = getStudent(request.studentId());

        if (attendanceRepository.existsByStudent_IdAndDate(
                request.studentId(), request.date())) {
            throw new DuplicateResourceException(
                    "Attendance already exists for this student on this date");
        }

        Attendance attendance = new Attendance();
        attendance.setStudent(student);
        attendance.setDate(request.date());
        attendance.setStatus(request.status());

        Attendance saved = attendanceRepository.save(attendance);

        return toResponse(saved);
    }

    @Transactional(readOnly = true)
    public List<AttendanceResponse> getAllAttendance() {
        return attendanceRepository.findAll()
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public AttendanceResponse getAttendanceById(Long id) {

        Attendance attendance = attendanceRepository.findById(id)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Attendance record not found: " + id));

        return toResponse(attendance);
    }

    @Transactional(readOnly = true)
    public List<AttendanceResponse> getAttendanceByStudent(Long studentId) {

        getStudent(studentId);

        return attendanceRepository
                .findByStudent_IdOrderByDateDesc(studentId)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<AttendanceResponse> getAttendanceByDate(LocalDate date) {

        return attendanceRepository
                .findByDateOrderByStudent_IdAsc(date)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional
    public AttendanceResponse updateAttendance(
            Long id, AttendanceRequest request) {

        Attendance existing = attendanceRepository.findById(id)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Attendance record not found: " + id));

        Student student = getStudent(request.studentId());

        boolean duplicate =
                attendanceRepository.existsByStudent_IdAndDateAndIdNot(
                        request.studentId(), request.date(), id);

        if (duplicate) {
            throw new DuplicateResourceException(
                    "Attendance already exists for this student on this date");
        }

        existing.setStudent(student);
        existing.setDate(request.date());
        existing.setStatus(request.status());

        Attendance updated = attendanceRepository.save(existing);

        return toResponse(updated);
    }

    @Transactional
    public void deleteAttendance(Long id) {

        Attendance existing = attendanceRepository.findById(id)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Attendance record not found: " + id));

        attendanceRepository.delete(existing);
    }

    private Student getStudent(Long studentId) {
        return studentRepository.findById(studentId)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Student not found: " + studentId));
    }
    @Transactional(readOnly = true)
    public long countAttendanceByDateAndStatus(
            LocalDate date,
            AttendanceStatus status) {

        return attendanceRepository.countByDateAndStatus(date, status);
    }

    private AttendanceResponse toResponse(Attendance attendance) {
        return new AttendanceResponse(
                attendance.getId(),
                attendance.getStudent().getId(),
                attendance.getStudent().getFullName(),
                attendance.getDate(),
                attendance.getStatus(),
                attendance.getMarkedAt()
        );
    }
}
