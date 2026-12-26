
package com.example.attendance.controller;

import com.example.attendance.dto.StudentCreateRequest;
import com.example.attendance.dto.StudentUpdateRequest;
import com.example.attendance.entity.Student;
import com.example.attendance.entity.TeacherAssignment;
import com.example.attendance.service.EmailOtpService;
import com.example.attendance.service.FaceRecognitionClient;
import com.example.attendance.service.StudentService;
import com.example.attendance.service.TeacherScopeService;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.Authentication;

@RestController
@RequestMapping("/api/students")
public class StudentController {

    private final StudentService studentService;
    private final EmailOtpService emailOtpService;
    private final FaceRecognitionClient faceRecognitionClient;
    private final TeacherScopeService teacherScopeService;

    public StudentController(
            StudentService studentService,
            EmailOtpService emailOtpService,
            FaceRecognitionClient faceRecognitionClient,
            TeacherScopeService teacherScopeService) {
        this.studentService = studentService;
        this.emailOtpService = emailOtpService;
        this.faceRecognitionClient = faceRecognitionClient;
        this.teacherScopeService = teacherScopeService;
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
    public List<Student> getAllStudents(Authentication authentication) {
        List<Student> all = studentService.getAllStudents();
        if (!teacherScopeService.isTeacherOnly(authentication)) {
            return all;
        }
        List<TeacherAssignment> assignments =
                teacherScopeService.getAssignmentsForPrincipal(authentication);
        return all.stream()
                .filter(student -> teacherScopeService.canAccessStudent(student, assignments))
                .toList();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'TEACHER')")
    public Student getStudentById(
            @PathVariable Long id,
            Authentication authentication) {
        Student student = studentService.getStudentById(id);
        teacherScopeService.requireStudentInScope(student, authentication);
        return student;
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Student updateStudent(
            @PathVariable Long id,
            @Valid @RequestBody StudentUpdateRequest request) {
        return studentService.updateStudent(id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('ADMIN')")
    public void deleteStudent(@PathVariable Long id) {
        studentService.deleteStudent(id);
    }

    // Register a student's face via the protected FastAPI service (ADMIN only).
    @PostMapping(
            value = "/{id}/face",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE
    )
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> registerStudentFace(
            @PathVariable Long id,
            @RequestParam("file") MultipartFile file) {

        if (id == null || id <= 0) {
            throw new IllegalArgumentException("Student ID must be a positive integer");
        }

        // Verify the student exists before calling the face service.
        studentService.getStudentById(id);

        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Please upload a face image");
        }

        String contentType = file.getContentType();
        if (contentType == null || !contentType.startsWith("image/")) {
            throw new IllegalArgumentException("Uploaded file must be an image");
        }

        byte[] imageBytes;
        try {
            imageBytes = file.getBytes();
        } catch (IOException ex) {
            throw new IllegalArgumentException("Unable to read the uploaded image file");
        }

        String filename = (file.getOriginalFilename() == null || file.getOriginalFilename().isBlank())
                ? "student-face.jpg"
                : file.getOriginalFilename();

        return faceRecognitionClient.registerFace(id, imageBytes, filename, contentType);
    }
}
