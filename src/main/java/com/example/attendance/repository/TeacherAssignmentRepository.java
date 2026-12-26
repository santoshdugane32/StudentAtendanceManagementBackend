package com.example.attendance.repository;

import com.example.attendance.entity.TeacherAssignment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TeacherAssignmentRepository extends JpaRepository<TeacherAssignment, Long> {

    List<TeacherAssignment> findByTeacher_Id(Long teacherId);

    List<TeacherAssignment> findByTeacher_EmailIgnoreCase(String email);

    void deleteByTeacher_Id(Long teacherId);
}
