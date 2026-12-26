package com.example.attendance.service;

import com.example.attendance.dto.StudentUpdateRequest;
import com.example.attendance.entity.Role;
import com.example.attendance.entity.Student;
import com.example.attendance.entity.User;
import com.example.attendance.exception.DuplicateResourceException;
import com.example.attendance.repository.StudentRepository;
import com.example.attendance.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class StudentEmailSyncTest {

    @Test
    void updateStudentEmailSyncsLinkedStudentUserAccount() {
        StudentRepository studentRepo = mock(StudentRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        StudentService service = new StudentService(
                studentRepo, userRepo, mock(PasswordEncoder.class), mock(EmailService.class), "http://localhost:5173"
        );

        Student existing = new Student(10L, "CS-010", "Alice", "old@example.com", "CS", "3", "A", true, true);
        User linkedUser = new User();
        linkedUser.setId(20L);
        linkedUser.setEmail("old@example.com");
        linkedUser.setRole(Role.STUDENT);

        when(studentRepo.findById(10L)).thenReturn(Optional.of(existing));
        when(studentRepo.findByEmailIgnoreCase("new@example.com")).thenReturn(Optional.empty());
        when(userRepo.existsByEmail("new@example.com")).thenReturn(false);
        when(userRepo.findByEmailIgnoreCase("new@example.com")).thenReturn(Optional.empty());
        when(userRepo.findByEmailIgnoreCase("old@example.com")).thenReturn(Optional.of(linkedUser));
        when(userRepo.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(studentRepo.save(any(Student.class))).thenAnswer(inv -> inv.getArgument(0));

        Student updated = service.updateStudent(
                10L, new StudentUpdateRequest("Alice Updated", "  NEW@example.com  ", "CS", "3", "B", true)
        );

        assertEquals("new@example.com", updated.getEmail());
        assertEquals("new@example.com", linkedUser.getEmail());
        verify(userRepo).save(linkedUser);
        verify(studentRepo).save(existing);
    }

    @Test
    void updateStudentEmailRejectsDuplicateWithoutMutatingStudentOrUser() {
        StudentRepository studentRepo = mock(StudentRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        StudentService service = new StudentService(
                studentRepo, userRepo, mock(PasswordEncoder.class), mock(EmailService.class), "http://localhost:5173"
        );

        Student existing = new Student(10L, "CS-010", "Alice", "old@example.com", "CS", "3", "A", true, true);
        Student other = new Student(11L, "CS-011", "Bob", "taken@example.com", "CS", "3", "A", true, true);

        when(studentRepo.findById(10L)).thenReturn(Optional.of(existing));
        when(studentRepo.findByEmailIgnoreCase("taken@example.com")).thenReturn(Optional.of(other));

        assertThrows(
                DuplicateResourceException.class,
                () -> service.updateStudent(
                        10L, new StudentUpdateRequest("Alice", "taken@example.com", "CS", "3", "A", true)
                )
        );
        assertEquals("old@example.com", existing.getEmail());
        verify(userRepo, never()).save(any());
        verify(studentRepo, never()).save(any());
    }

    @Test
    void updateStudentEmailRejectsMixedCaseUserEmailConflict() {
        StudentRepository studentRepo = mock(StudentRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        StudentService service = new StudentService(
                studentRepo, userRepo, mock(PasswordEncoder.class), mock(EmailService.class), "http://localhost:5173"
        );

        Student existing = new Student(10L, "CS-010", "Alice", "old@example.com", "CS", "3", "A", true, true);
        User conflicting = new User();
        conflicting.setEmail("Taken@Example.com");
        conflicting.setRole(Role.TEACHER);

        when(studentRepo.findById(10L)).thenReturn(Optional.of(existing));
        when(studentRepo.findByEmailIgnoreCase("taken@example.com")).thenReturn(Optional.empty());
        when(userRepo.existsByEmail("taken@example.com")).thenReturn(false);
        when(userRepo.findByEmailIgnoreCase("taken@example.com")).thenReturn(Optional.of(conflicting));

        assertThrows(
                DuplicateResourceException.class,
                () -> service.updateStudent(
                        10L, new StudentUpdateRequest("Alice", "taken@example.com", "CS", "3", "A", true)
                )
        );
        verify(userRepo, never()).save(any());
        verify(studentRepo, never()).save(any());
    }

    @Test
    void updateStudentEmailRefusesToMutateNonStudentLinkedUser() {
        StudentRepository studentRepo = mock(StudentRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        StudentService service = new StudentService(
                studentRepo, userRepo, mock(PasswordEncoder.class), mock(EmailService.class), "http://localhost:5173"
        );

        Student existing = new Student(10L, "CS-010", "Alice", "shared@example.com", "CS", "3", "A", true, true);
        User adminUser = new User();
        adminUser.setEmail("shared@example.com");
        adminUser.setRole(Role.ADMIN);

        when(studentRepo.findById(10L)).thenReturn(Optional.of(existing));
        when(studentRepo.findByEmailIgnoreCase("new@example.com")).thenReturn(Optional.empty());
        when(userRepo.existsByEmail("new@example.com")).thenReturn(false);
        when(userRepo.findByEmailIgnoreCase("new@example.com")).thenReturn(Optional.empty());
        when(userRepo.findByEmailIgnoreCase("shared@example.com")).thenReturn(Optional.of(adminUser));

        assertThrows(
                IllegalStateException.class,
                () -> service.updateStudent(
                        10L, new StudentUpdateRequest("Alice", "new@example.com", "CS", "3", "A", true)
                )
        );
        assertEquals("shared@example.com", adminUser.getEmail());
        assertEquals("shared@example.com", existing.getEmail());
        verify(userRepo, never()).save(any());
        verify(studentRepo, never()).save(any());
    }

    @Test
    void updateStudentEmailPropagatesUserSaveFailureSoTransactionRollsBack() {
        StudentRepository studentRepo = mock(StudentRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        StudentService service = new StudentService(
                studentRepo, userRepo, mock(PasswordEncoder.class), mock(EmailService.class), "http://localhost:5173"
        );

        Student existing = new Student(10L, "CS-010", "Alice", "old@example.com", "CS", "3", "A", true, true);
        User linkedUser = new User();
        linkedUser.setEmail("old@example.com");
        linkedUser.setRole(Role.STUDENT);

        when(studentRepo.findById(10L)).thenReturn(Optional.of(existing));
        when(studentRepo.findByEmailIgnoreCase("new@example.com")).thenReturn(Optional.empty());
        when(userRepo.existsByEmail("new@example.com")).thenReturn(false);
        when(userRepo.findByEmailIgnoreCase("new@example.com")).thenReturn(Optional.empty());
        when(userRepo.findByEmailIgnoreCase("old@example.com")).thenReturn(Optional.of(linkedUser));
        when(userRepo.save(any(User.class))).thenThrow(new RuntimeException("db failure"));

        assertThrows(
                RuntimeException.class,
                () -> service.updateStudent(
                        10L, new StudentUpdateRequest("Alice", "new@example.com", "CS", "3", "A", true)
                )
        );
        verify(studentRepo, never()).save(any());
    }
}
