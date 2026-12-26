package com.example.attendance.service;

import com.example.attendance.entity.Student;
import com.example.attendance.entity.TeacherAssignment;
import com.example.attendance.repository.TeacherAssignmentRepository;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Centralized, fail-closed teacher class-scoping service.
 *
 * Unassigned teachers receive zero class records and HTTP 403 on all
 * class-specific reads and writes. Never falls back to global teacher access.
 */
@Service
public class TeacherScopeService {

    private static final Map<String, String> DEPARTMENT_ALIASES = Map.ofEntries(
            Map.entry("cse", "cse"),
            Map.entry("computer science", "cse"),
            Map.entry("ece", "ece"),
            Map.entry("civil", "civil"),
            Map.entry("civil engineering", "civil"),
            Map.entry("mech", "mech"),
            Map.entry("mechanical", "mech"),
            Map.entry("mechanical engineering", "mech"),
            Map.entry("electrical", "electrical"),
            Map.entry("electrical engineering", "electrical"),
            Map.entry("ise", "ise"),
            Map.entry("information science", "ise"),
            Map.entry("aiml", "aiml")
    );

    private final TeacherAssignmentRepository assignmentRepository;

    public TeacherScopeService(TeacherAssignmentRepository assignmentRepository) {
        this.assignmentRepository = assignmentRepository;
    }

    public static String normalizeWhitespace(String value) {
        if (value == null) {
            return "";
        }
        return value.trim().replaceAll("\\s+", " ");
    }

    public static String normalizeToken(String value) {
        return normalizeWhitespace(value).toLowerCase(Locale.ROOT);
    }

    public static String normalizeDepartment(String value) {
        String token = normalizeToken(value);
        if (token.isEmpty()) {
            return "";
        }
        return DEPARTMENT_ALIASES.getOrDefault(token, token);
    }

    public boolean isTeacherOnly(Authentication authentication) {
        if (authentication == null || authentication.getAuthorities() == null) {
            return false;
        }
        boolean hasAdmin = authentication.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
        boolean hasTeacher = authentication.getAuthorities().stream()
                .anyMatch(a -> "ROLE_TEACHER".equals(a.getAuthority()));
        return hasTeacher && !hasAdmin;
    }

    public List<TeacherAssignment> getAssignmentsForEmail(String email) {
        if (email == null || email.isBlank()) {
            return List.of();
        }
        return assignmentRepository.findByTeacher_EmailIgnoreCase(email.trim());
    }

    public List<TeacherAssignment> getAssignmentsForPrincipal(Authentication authentication) {
        if (authentication == null || authentication.getName() == null) {
            return List.of();
        }
        return getAssignmentsForEmail(authentication.getName());
    }

    public boolean matches(TeacherAssignment assignment, Student student) {
        if (assignment == null || student == null) {
            return false;
        }
        String aDept = normalizeDepartment(assignment.getDepartment());
        String sDept = normalizeDepartment(student.getDepartment());
        String aYear = normalizeToken(assignment.getYear());
        String sYear = normalizeToken(student.getYear());
        String aSection = normalizeToken(assignment.getSection());
        String sSection = normalizeToken(student.getSection());

        if (aDept.isEmpty() || sDept.isEmpty()
                || aYear.isEmpty() || sYear.isEmpty()
                || aSection.isEmpty() || sSection.isEmpty()) {
            return false;
        }

        return aDept.equals(sDept) && aYear.equals(sYear) && aSection.equals(sSection);
    }

    public boolean canAccessStudent(Student student, List<TeacherAssignment> assignments) {
        if (student == null || assignments == null || assignments.isEmpty()) {
            return false;
        }
        return assignments.stream().anyMatch(assignment -> matches(assignment, student));
    }

    public void requireStudentInScope(Student student, Authentication authentication) {
        if (!isTeacherOnly(authentication)) {
            return;
        }
        List<TeacherAssignment> assignments = getAssignmentsForPrincipal(authentication);
        if (!canAccessStudent(student, assignments)) {
            throw new AccessDeniedException(
                    "You don't have permission to access records for this class."
            );
        }
    }
}
