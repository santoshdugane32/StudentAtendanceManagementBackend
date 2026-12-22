
package com.example.attendance.controller;

import com.example.attendance.dto.StudentCreateRequest;
import com.example.attendance.entity.Student;
import com.example.attendance.service.EmailOtpService;
import com.example.attendance.service.StudentService;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import org.springframework.security.core.Authentication;

@RestController
@RequestMapping("/api/students")
public class StudentController {

    private final StudentService studentService;
    private final EmailOtpService emailOtpService;

    public StudentController(
            StudentService studentService,
            EmailOtpService emailOtpService) {
        this.studentService = studentService;
        this.emailOtpService = emailOtpService;
    }

    @GetMapping("/me")
    @PreAuthorize("hasRole('STUDENT')")
    public Student getCurrentStudent(Authentication authentication) {
        String email = authentication.getName();
        return studentService.getStudentByEmail(email);
    }


    // Register a student after email OTP verification
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public Student addStudent(
            @Valid @RequestBody StudentCreateRequest request) {

        String email = request.getEmail().trim();

        if (!emailOtpService.isEmailVerified(email)) {
            throw new IllegalArgumentException(
                    "Please verify the student email using OTP before registration");
        }

        Student student = new Student();

        student.setRollNumber(request.getRollNumber().trim());
        student.setFullName(request.getFullName().trim());
        student.setEmail(email);
        student.setDepartment(request.getDepartment());
        student.setYear(request.getYear());
        student.setSection(request.getSection());

        student.setActive(
                request.getActive() == null || request.getActive()
        );

        // Email verification is controlled by the backend.
        student.setEmailVerified(true);

        // Save the student.
        Student savedStudent = studentService.addStudent(student);

        // Consume OTP verification only after successful registration.
        emailOtpService.consumeEmailVerification(email);

        return savedStudent;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'TEACHER')")
    public List<Student> getAllStudents() {
        return studentService.getAllStudents();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'TEACHER')")
    public Student getStudentById(@PathVariable Long id) {
        return studentService.getStudentById(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Student updateStudent(
            @PathVariable Long id,
            @Valid @RequestBody Student student) {
        return studentService.updateStudent(id, student);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('ADMIN')")
    public void deleteStudent(@PathVariable Long id) {
        studentService.deleteStudent(id);
    }
}
