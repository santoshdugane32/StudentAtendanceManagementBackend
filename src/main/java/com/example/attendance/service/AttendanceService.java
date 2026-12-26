package com.example.attendance.service;

import com.example.attendance.dto.AttendanceRequest;
import com.example.attendance.dto.AttendanceResponse;
import com.example.attendance.entity.Attendance;
import com.example.attendance.entity.AttendanceStatus;
import com.example.attendance.entity.Student;
import com.example.attendance.entity.TeacherAssignment;
import com.example.attendance.exception.DuplicateResourceException;
import com.example.attendance.exception.ResourceNotFoundException;
import com.example.attendance.repository.AttendanceRepository;
import com.example.attendance.repository.StudentRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

@Service
public class AttendanceService {

    private final AttendanceRepository attendanceRepository;
    private final StudentRepository studentRepository;
    private final TeacherScopeService teacherScopeService;

    @Autowired
    public AttendanceService(
            AttendanceRepository attendanceRepository,
            StudentRepository studentRepository,
            TeacherScopeService teacherScopeService) {
        this.attendanceRepository = attendanceRepository;
        this.studentRepository = studentRepository;
        this.teacherScopeService = teacherScopeService;
    }

    public AttendanceService(
            AttendanceRepository attendanceRepository,
            StudentRepository studentRepository) {
        this(attendanceRepository, studentRepository, null);
    }

    @Transactional
    public AttendanceResponse markAttendance(AttendanceRequest request) {

        Student student = getStudent(request.studentId());

        if (!student.isActive()) {
            throw new IllegalArgumentException(
                    "Cannot mark attendance for an inactive student.");
        }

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

    @Transactional
    public AttendanceResponse markAttendanceForPrincipal(
            AttendanceRequest request,
            Authentication authentication) {
        Student student = getStudent(request.studentId());
        if (teacherScopeService != null) {
            teacherScopeService.requireStudentInScope(student, authentication);
        }
        return markAttendance(request);
    }

    @Transactional(readOnly = true)
    public List<AttendanceResponse> getAllAttendance() {
        return attendanceRepository.findAll()
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<AttendanceResponse> getAllAttendanceForPrincipal(Authentication authentication) {
        if (teacherScopeService == null || !teacherScopeService.isTeacherOnly(authentication)) {
            return getAllAttendance();
        }
        List<TeacherAssignment> assignments =
                teacherScopeService.getAssignmentsForPrincipal(authentication);
        if (assignments.isEmpty()) {
            return List.of();
        }
        return attendanceRepository.findAll().stream()
                .filter(a -> teacherScopeService.canAccessStudent(a.getStudent(), assignments))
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
    public AttendanceResponse getAttendanceByIdForPrincipal(
            Long id,
            Authentication authentication) {
        Attendance attendance = attendanceRepository.findById(id)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Attendance record not found: " + id));
        if (teacherScopeService != null) {
            teacherScopeService.requireStudentInScope(attendance.getStudent(), authentication);
        }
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
    public List<AttendanceResponse> getAttendanceByStudentForPrincipal(
            Long studentId,
            String authenticatedEmail,
            boolean isStudentRoleOnly) {

        if (isStudentRoleOnly) {
            if (authenticatedEmail == null || authenticatedEmail.isBlank()) {
                throw new AccessDeniedException(
                        "You don't have permission to perform this action.");
            }

            Student authenticatedStudent = studentRepository
                    .findByEmailIgnoreCase(authenticatedEmail.trim())
                    .orElseThrow(() -> new AccessDeniedException(
                            "You don't have permission to perform this action."));

            // Never reveal whether another student ID exists.
            if (authenticatedStudent.getId() == null
                    || !authenticatedStudent.getId().equals(studentId)) {
                throw new AccessDeniedException(
                        "You don't have permission to perform this action.");
            }
        }

        return getAttendanceByStudent(studentId);
    }

    @Transactional(readOnly = true)
    public List<AttendanceResponse> getAttendanceByStudentForPrincipal(
            Long studentId,
            Authentication authentication) {
        boolean isPrivileged = authentication != null
                && authentication.getAuthorities() != null
                && authentication.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority())
                        || "ROLE_TEACHER".equals(a.getAuthority()));
        String email = authentication == null ? null : authentication.getName();

        if (isPrivileged && teacherScopeService != null
                && teacherScopeService.isTeacherOnly(authentication)) {
            // Return the same 403 for nonexistent and out-of-scope student IDs
            // so teachers cannot enumerate student IDs outside their assigned classes.
            Student student = studentRepository.findById(studentId)
                    .orElseThrow(() -> new AccessDeniedException(
                            "You don't have permission to access records for this class."));
            teacherScopeService.requireStudentInScope(student, authentication);
        }

        return getAttendanceByStudentForPrincipal(studentId, email, !isPrivileged);
    }

    @Transactional(readOnly = true)
    public List<AttendanceResponse> getAttendanceByDate(LocalDate date) {

        return attendanceRepository
                .findByDateOrderByStudent_IdAsc(date)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<AttendanceResponse> getAttendanceByDateForPrincipal(
            LocalDate date,
            Authentication authentication) {
        if (teacherScopeService == null || !teacherScopeService.isTeacherOnly(authentication)) {
            return getAttendanceByDate(date);
        }
        List<TeacherAssignment> assignments =
                teacherScopeService.getAssignmentsForPrincipal(authentication);
        if (assignments.isEmpty()) {
            return List.of();
        }
        return attendanceRepository.findByDateOrderByStudent_IdAsc(date).stream()
                .filter(a -> teacherScopeService.canAccessStudent(a.getStudent(), assignments))
                .map(this::toResponse)
                .toList();
    }

    @Transactional
    public AttendanceResponse updateAttendanceForPrincipal(
            Long id,
            AttendanceRequest request,
            Authentication authentication) {
        Attendance existing = attendanceRepository.findById(id)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Attendance record not found: " + id));
        if (teacherScopeService != null && teacherScopeService.isTeacherOnly(authentication)) {
            // Verify BOTH the existing record's student and the target student are in scope.
            teacherScopeService.requireStudentInScope(existing.getStudent(), authentication);
            Student target = getStudent(request.studentId());
            teacherScopeService.requireStudentInScope(target, authentication);
        }
        return updateAttendance(id, request);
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

    @Transactional(readOnly = true)
    public long countAttendanceByDateAndStatusForPrincipal(
            LocalDate date,
            AttendanceStatus status,
            Authentication authentication) {
        if (teacherScopeService == null || !teacherScopeService.isTeacherOnly(authentication)) {
            return countAttendanceByDateAndStatus(date, status);
        }
        List<TeacherAssignment> assignments =
                teacherScopeService.getAssignmentsForPrincipal(authentication);
        if (assignments.isEmpty()) {
            return 0L;
        }
        return attendanceRepository.findByDateOrderByStudent_IdAsc(date).stream()
                .filter(a -> a.getStatus() == status)
                .filter(a -> teacherScopeService.canAccessStudent(a.getStudent(), assignments))
                .count();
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
