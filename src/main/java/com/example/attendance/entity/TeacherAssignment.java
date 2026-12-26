package com.example.attendance.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(
        name = "teacher_assignments",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_teacher_assignment",
                        columnNames = {"teacher_id", "department", "year", "section"}
                )
        }
)
@Getter
@Setter
@NoArgsConstructor
public class TeacherAssignment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "teacher_id", nullable = false)
    private User teacher;

    @Column(nullable = false, length = 100)
    private String department;

    @Column(nullable = false, length = 50)
    private String year;

    @Column(nullable = false, length = 20)
    private String section;

    public TeacherAssignment(User teacher, String department, String year, String section) {
        this.teacher = teacher;
        this.department = department;
        this.year = year;
        this.section = section;
    }
}
