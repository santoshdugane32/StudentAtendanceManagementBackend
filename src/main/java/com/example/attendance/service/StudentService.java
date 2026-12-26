
package com.example.attendance.service;

import com.example.attendance.dto.StudentUpdateRequest;
import com.example.attendance.entity.Role;
import com.example.attendance.entity.Student;
import com.example.attendance.entity.User;
import com.example.attendance.exception.DuplicateResourceException;
import com.example.attendance.exception.ResourceNotFoundException;
import com.example.attendance.repository.StudentRepository;
import com.example.attendance.repository.UserRepository;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class StudentService {

    private final StudentRepository studentRepository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final EmailService emailService;
    private final String frontendUrl;

    public StudentService(
            StudentRepository studentRepository,
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            EmailService emailService,
            @Value("${app.frontend-url:http://localhost:5173}")
            String frontendUrl) {

        this.studentRepository = studentRepository;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.emailService = emailService;
        this.frontendUrl = frontendUrl;
    }

    @Transactional
    public Student addStudent(Student student) {

        String rollNumber = student.getRollNumber().trim();
        String name = student.getFullName().trim();

        if (student.getEmail() == null
                || student.getEmail().isBlank()) {
            throw new IllegalArgumentException(
                    "Student email is required."
            );
        }

        String email = student.getEmail()
                .trim()
                .toLowerCase(Locale.ROOT);

        if (studentRepository.existsByRollNumber(rollNumber)) {
            throw new DuplicateResourceException(
                    "Roll number already exists."
            );
        }

        if (userRepository.existsByEmail(email)
                || userRepository.findByEmailIgnoreCase(email).isPresent()) {
            throw new DuplicateResourceException(
                    "This email already has a user account."
            );
        }

        if (studentRepository.findByEmailIgnoreCase(email).isPresent()) {
            throw new DuplicateResourceException(
                    "A student profile already exists for this email."
            );
        }

        student.setRollNumber(rollNumber);
        student.setFullName(name);
        student.setEmail(email);
        student.setEmailVerified(true);

        // Save the student profile.
        Student savedStudent = studentRepository.save(student);

        // Generate a cryptographically secure one-time activation token;
        // persist only its SHA-256 digest and email the raw token in the link.
        String rawToken = AccountActivationService.generateRawToken();
        String tokenHash = AccountActivationService.hashToken(rawToken);

        Instant expiry = Instant.now()
                .plusSeconds(24 * 60 * 60);

        // Create the student's login account.
        User studentUser = new User();
        studentUser.setName(name);
        studentUser.setEmail(email);
        studentUser.setRole(Role.STUDENT);
        studentUser.setEnabled(false);
        studentUser.setActivationToken(tokenHash);
        studentUser.setActivationTokenExpiry(expiry);

        // A random password is replaced when the student activates.
        studentUser.setPassword(
                passwordEncoder.encode(
                        UUID.randomUUID().toString()
                )
        );

        userRepository.save(studentUser);

        // Use the same activation page as teachers.
        String activationLink =
                frontendUrl.replaceAll("/+$", "")
                        + "/activate-account?token=" + rawToken;

        String emailBody =
                "Hello " + name + ",\n\n"
                        + "Your AttendEase student account has been created.\n\n"
                        + "Open the following link to set your password "
                        + "and activate your account:\n"
                        + activationLink + "\n\n"
                        + "This link expires in 24 hours and can be used only once.\n\n"
                        + "If you were not expecting this email, please contact "
                        + "your administrator.";

        emailService.sendEmail(
                email,
                "AttendEase - Activate Your Student Account",
                emailBody
        );

        return savedStudent;
    }

    public List<Student> getAllStudents() {
        return studentRepository.findAll();
    }

    public Student getStudentById(Long id) {
        return studentRepository.findById(id)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Student not found with id: " + id
                        ));
    }

    public Student getStudentByEmail(String email) {
        return studentRepository.findByEmailIgnoreCase(email.trim())
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "No student profile found for your login email"
                        ));
    }

    @Transactional
    public Student updateStudent(Long id, StudentUpdateRequest request) {
        Student existing = getStudentById(id);

        if (request.email() == null || request.email().isBlank()) {
            throw new IllegalArgumentException("Student email is required.");
        }

        String oldEmail = existing.getEmail() == null
                ? null
                : existing.getEmail().trim().toLowerCase(Locale.ROOT);
        String newEmail = request.email().trim().toLowerCase(Locale.ROOT);
        boolean emailChanged = oldEmail == null || !oldEmail.equals(newEmail);

        if (emailChanged) {
            if (studentRepository.findByEmailIgnoreCase(newEmail).isPresent()
                    || userRepository.existsByEmail(newEmail)
                    || userRepository.findByEmailIgnoreCase(newEmail).isPresent()) {
                throw new DuplicateResourceException(
                        "A student profile or account already exists for this email."
                );
            }

            if (oldEmail != null && !oldEmail.isBlank()) {
                userRepository.findByEmailIgnoreCase(oldEmail).ifPresent(linkedUser -> {
                    if (linkedUser.getRole() != Role.STUDENT) {
                        throw new IllegalStateException(
                                "Cannot update email because the linked account is not a student account."
                        );
                    }
                    linkedUser.setEmail(newEmail);
                    userRepository.save(linkedUser);
                });
            }
        }

        existing.setFullName(request.fullName().trim());
        existing.setEmail(newEmail);
        existing.setDepartment(request.department());
        existing.setYear(request.year());
        existing.setSection(request.section());
        if (request.active() != null) {
            existing.setActive(request.active());
        }

        return studentRepository.save(existing);
    }

    public void deleteStudent(Long id) {
        Student existing = getStudentById(id);
        studentRepository.delete(existing);
    }

    public long getTotalStudentCount() {
        return studentRepository.count();
    }
}
