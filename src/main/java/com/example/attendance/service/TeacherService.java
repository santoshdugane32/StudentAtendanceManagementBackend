
package com.example.attendance.service;

import com.example.attendance.dto.TeacherAssignmentRequest;
import com.example.attendance.dto.TeacherAssignmentResponse;
import com.example.attendance.dto.TeacherCreateRequest;
import com.example.attendance.dto.TeacherSummaryResponse;
import com.example.attendance.entity.Role;
import com.example.attendance.entity.TeacherAssignment;
import com.example.attendance.entity.User;
import com.example.attendance.exception.DuplicateResourceException;
import com.example.attendance.exception.ResourceNotFoundException;
import com.example.attendance.repository.TeacherAssignmentRepository;
import com.example.attendance.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
public class TeacherService {

    private final UserRepository userRepository;
    private final TeacherAssignmentRepository assignmentRepository;
    private final PasswordEncoder passwordEncoder;
    private final EmailOtpService emailOtpService;
    private final EmailService emailService;
    private final String frontendUrl;

    @Autowired
    public TeacherService(
            UserRepository userRepository,
            TeacherAssignmentRepository assignmentRepository,
            PasswordEncoder passwordEncoder,
            EmailOtpService emailOtpService,
            EmailService emailService,
            @Value("${app.frontend-url:http://localhost:5173}") String frontendUrl) {

        this.userRepository = userRepository;
        this.assignmentRepository = assignmentRepository;
        this.passwordEncoder = passwordEncoder;
        this.emailOtpService = emailOtpService;
        this.emailService = emailService;
        this.frontendUrl = frontendUrl;
    }

    @Transactional
    public String createTeacher(TeacherCreateRequest request) {

        String name = request.name().trim();
        String email = request.email().trim().toLowerCase(Locale.ROOT);
        List<TeacherAssignmentRequest> normalizedRequests =
                normalizeAndValidateAssignments(request.assignments());

        if (!emailOtpService.isEmailVerified(email)) {
            throw new IllegalArgumentException(
                    "Please verify the teacher's email using OTP first."
            );
        }

        if (userRepository.existsByEmail(email)
                || userRepository.findByEmailIgnoreCase(email).isPresent()) {
            throw new DuplicateResourceException(
                    "This email is already registered."
            );
        }

        String rawToken = AccountActivationService.generateRawToken();
        String tokenHash = AccountActivationService.hashToken(rawToken);
        Instant expiry = Instant.now().plusSeconds(24 * 60 * 60);

        User teacher = new User();
        teacher.setName(name);
        teacher.setEmail(email);
        teacher.setRole(Role.TEACHER);
        teacher.setEnabled(false);
        teacher.setActivationToken(tokenHash);
        teacher.setActivationTokenExpiry(expiry);

        // A random unknown password is stored until activation.
        teacher.setPassword(
                passwordEncoder.encode(UUID.randomUUID().toString())
        );

        User savedTeacher = userRepository.save(teacher);

        if (!normalizedRequests.isEmpty()) {
            saveAssignments(savedTeacher, normalizedRequests);
        }

        String activationLink =
                frontendUrl.replaceAll("/+$", "")
                        + "/activate-account?token=" + rawToken;

        String emailBody =
                "Hello " + name + ",\n\n"
                        + "An account has been created for you in AttendEase.\n\n"
                        + "Open the following link to set your password:\n"
                        + activationLink + "\n\n"
                        + "This link expires in 24 hours and can be used only once.\n"
                        + "If you were not expecting this email, please contact your administrator.";

        emailService.sendEmail(
                email,
                "AttendEase - Activate Your Teacher Account",
                emailBody
        );

        emailOtpService.consumeEmailVerification(email);

        return "Teacher account created. An activation link has been sent to the teacher's email.";
    }

    @Transactional(readOnly = true)
    public List<TeacherSummaryResponse> listTeachers() {
        return userRepository.findAll().stream()
                .filter(user -> user.getRole() == Role.TEACHER)
                .map(this::toSummary)
                .toList();
    }

    @Transactional(readOnly = true)
    public TeacherSummaryResponse getCurrentTeacherProfile(String email) {
        if (email == null || email.isBlank()) {
            throw new ResourceNotFoundException("Teacher profile not found.");
        }
        User teacher = userRepository.findByEmailIgnoreCase(email.trim())
                .filter(user -> user.getRole() == Role.TEACHER)
                .orElseThrow(() -> new ResourceNotFoundException("Teacher profile not found."));
        return toSummary(teacher);
    }

    @Transactional(readOnly = true)
    public List<TeacherAssignmentResponse> getAssignmentsForTeacher(Long teacherId) {
        User teacher = requireTeacher(teacherId);
        return assignmentRepository.findByTeacher_Id(teacher.getId()).stream()
                .map(this::toAssignmentResponse)
                .toList();
    }

    @Transactional
    public List<TeacherAssignmentResponse> replaceAssignments(
            Long teacherId,
            List<TeacherAssignmentRequest> requests) {

        User teacher = requireTeacher(teacherId);
        List<TeacherAssignmentRequest> normalized = normalizeAndValidateAssignments(requests);

        assignmentRepository.deleteByTeacher_Id(teacher.getId());
        assignmentRepository.flush();

        if (normalized.isEmpty()) {
            return List.of();
        }

        return saveAssignments(teacher, normalized).stream()
                .map(this::toAssignmentResponse)
                .toList();
    }

    private User requireTeacher(Long teacherId) {
        User user = userRepository.findById(teacherId)
                .orElseThrow(() -> new ResourceNotFoundException("Teacher not found with id: " + teacherId));
        if (user.getRole() != Role.TEACHER) {
            throw new IllegalArgumentException("User with id " + teacherId + " is not a teacher account.");
        }
        return user;
    }

    private List<TeacherAssignmentRequest> normalizeAndValidateAssignments(
            List<TeacherAssignmentRequest> rawRequests) {
        if (rawRequests == null || rawRequests.isEmpty()) {
            return List.of();
        }

        Map<String, TeacherAssignmentRequest> unique = new LinkedHashMap<>();
        for (TeacherAssignmentRequest req : rawRequests) {
            if (req == null) {
                throw new IllegalArgumentException("Teaching assignment cannot be null.");
            }
            String department = TeacherScopeService.normalizeWhitespace(req.department());
            String year = TeacherScopeService.normalizeWhitespace(req.year());
            String section = TeacherScopeService.normalizeWhitespace(req.section());

            if (department.isEmpty() || year.isEmpty() || section.isEmpty()) {
                throw new IllegalArgumentException(
                        "Department, year, and section are required for every teaching assignment."
                );
            }

            String key = TeacherScopeService.normalizeDepartment(department)
                    + "|" + TeacherScopeService.normalizeToken(year)
                    + "|" + TeacherScopeService.normalizeToken(section);

            unique.putIfAbsent(key, new TeacherAssignmentRequest(department, year, section));
        }

        return new ArrayList<>(unique.values());
    }

    private List<TeacherAssignment> saveAssignments(
            User teacher,
            List<TeacherAssignmentRequest> requests) {
        List<TeacherAssignment> entities = requests.stream()
                .map(req -> new TeacherAssignment(teacher, req.department(), req.year(), req.section()))
                .toList();
        return assignmentRepository.saveAll(entities);
    }

    private TeacherSummaryResponse toSummary(User teacher) {
        List<TeacherAssignmentResponse> assignments = assignmentRepository
                .findByTeacher_Id(teacher.getId())
                .stream()
                .map(this::toAssignmentResponse)
                .toList();
        return new TeacherSummaryResponse(
                teacher.getId(),
                teacher.getName(),
                teacher.getEmail(),
                teacher.isEnabled(),
                assignments
        );
    }

    private TeacherAssignmentResponse toAssignmentResponse(TeacherAssignment assignment) {
        return new TeacherAssignmentResponse(
                assignment.getId(),
                assignment.getDepartment(),
                assignment.getYear(),
                assignment.getSection()
        );
    }
}
