
package com.example.attendance.service;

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

        if (userRepository.existsByEmail(email)) {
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

        // Generate a one-time activation token.
        String token = UUID.randomUUID().toString();

        Instant expiry = Instant.now()
                .plusSeconds(24 * 60 * 60);

        // Create the student's login account.
        User studentUser = new User();
        studentUser.setName(name);
        studentUser.setEmail(email);
        studentUser.setRole(Role.STUDENT);
        studentUser.setEnabled(false);
        studentUser.setActivationToken(token);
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
                        + "/activate-account?token=" + token;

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

    public Student updateStudent(Long id, Student updatedStudent) {
        Student existing = getStudentById(id);

        if (updatedStudent.getEmail() != null && !updatedStudent.getEmail().isBlank()) {
            String newEmail = updatedStudent.getEmail().trim().toLowerCase(Locale.ROOT);
            boolean emailChanged = existing.getEmail() == null
                    || !existing.getEmail().equalsIgnoreCase(newEmail);

            if (emailChanged && studentRepository.findByEmailIgnoreCase(newEmail).isPresent()) {
                throw new DuplicateResourceException(
                        "A student profile already exists for this email."
                );
            }

            existing.setEmail(newEmail);
        } else {
            existing.setEmail(updatedStudent.getEmail());
        }

        existing.setFullName(updatedStudent.getFullName());
        existing.setDepartment(updatedStudent.getDepartment());
        existing.setYear(updatedStudent.getYear());
        existing.setSection(updatedStudent.getSection());
        existing.setActive(updatedStudent.isActive());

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
