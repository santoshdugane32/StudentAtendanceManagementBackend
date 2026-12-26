package com.example.attendance;

import com.example.attendance.entity.Attendance;
import com.example.attendance.entity.AttendanceStatus;
import com.example.attendance.entity.Role;
import com.example.attendance.entity.Student;
import com.example.attendance.entity.TeacherAssignment;
import com.example.attendance.entity.User;
import com.example.attendance.repository.AttendanceRepository;
import com.example.attendance.repository.StudentRepository;
import com.example.attendance.repository.TeacherAssignmentRepository;
import com.example.attendance.repository.UserRepository;
import com.example.attendance.service.FaceRecognitionClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class TeacherScopingIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private StudentRepository studentRepository;

    @Autowired
    private AttendanceRepository attendanceRepository;

    @Autowired
    private TeacherAssignmentRepository assignmentRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @MockitoBean
    private JavaMailSender javaMailSender;

    @MockitoBean
    private FaceRecognitionClient faceRecognitionClient;

    private String adminToken;
    private String assignedTeacherToken;
    private String unassignedTeacherToken;
    private String studentToken;
    private User assignedTeacher;
    private Student civilStudent;
    private Student mechStudent;
    private Student cseStudent;
    private Student civilYear2Student;
    private Attendance civilAttendance;
    private Attendance cseAttendance;
    private String today;

    @BeforeEach
    void setUp() throws Exception {
        today = LocalDate.now(ZoneId.of("Asia/Kolkata")).toString();

        createUser("Admin", "admin.scope@test.local", "AdminPass123!", Role.ADMIN);
        assignedTeacher = createUser("Assigned Teacher", "t.assigned@test.local", "TeacherPass123!", Role.TEACHER);
        createUser("Unassigned Teacher", "t.unassigned@test.local", "TeacherPass123!", Role.TEACHER);
        createUser("Civil Student", "civil.s1@test.local", "StudentPass123!", Role.STUDENT);

        // Assign "Civil" and "Mechanical" to test alias matching against live-style "CIVIL" / "MECH".
        assignmentRepository.save(new TeacherAssignment(assignedTeacher, "Civil", "1st Year", "A"));
        assignmentRepository.save(new TeacherAssignment(assignedTeacher, "Mechanical", "2nd Year", "A"));

        civilStudent = createStudent("CIV-01", "Civil One", "civil.s1@test.local", "CIVIL", "1st Year", "A");
        mechStudent = createStudent("MEC-01", "Mech One", "mech.s1@test.local", "MECH", "2nd Year", "A");
        cseStudent = createStudent("CSE-01", "Cse One", "cse.s1@test.local", "CSE", "3rd Year", "A");
        civilYear2Student = createStudent("CIV-02", "Civil Y2", "civil.y2@test.local", "CIVIL", "2nd Year", "A");

        civilAttendance = createAttendance(civilStudent, AttendanceStatus.PRESENT);
        cseAttendance = createAttendance(cseStudent, AttendanceStatus.PRESENT);

        adminToken = login("admin.scope@test.local", "AdminPass123!");
        assignedTeacherToken = login("t.assigned@test.local", "TeacherPass123!");
        unassignedTeacherToken = login("t.unassigned@test.local", "TeacherPass123!");
        studentToken = login("civil.s1@test.local", "StudentPass123!");
    }

    @Test
    void unassignedTeacherSeesNoDataAndIsDeniedAllClassReadsAndWrites() throws Exception {
        mockMvc.perform(get("/api/teachers/me").header("Authorization", "Bearer " + unassignedTeacherToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assignments", hasSize(0)));

        mockMvc.perform(get("/api/students").header("Authorization", "Bearer " + unassignedTeacherToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));

        mockMvc.perform(get("/api/attendance").header("Authorization", "Bearer " + unassignedTeacherToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));

        mockMvc.perform(get("/api/attendance/date/" + today).header("Authorization", "Bearer " + unassignedTeacherToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));

        mockMvc.perform(get("/api/attendance/summary/today").header("Authorization", "Bearer " + unassignedTeacherToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.present").value(0));

        mockMvc.perform(get("/api/students/" + civilStudent.getId()).header("Authorization", "Bearer " + unassignedTeacherToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/attendance/" + civilAttendance.getId()).header("Authorization", "Bearer " + unassignedTeacherToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/attendance/student/" + civilStudent.getId()).header("Authorization", "Bearer " + unassignedTeacherToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/attendance")
                        .header("Authorization", "Bearer " + unassignedTeacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"studentId\":" + mechStudent.getId() + ",\"date\":\"" + today + "\",\"status\":\"PRESENT\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/attendance/" + civilAttendance.getId())
                        .header("Authorization", "Bearer " + unassignedTeacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"studentId\":" + civilStudent.getId() + ",\"date\":\"" + today + "\",\"status\":\"ABSENT\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void assignedTeacherMatchesAliasesBlocksCrossClassAndProtectsManipulatedIdsAndFaceAttendance() throws Exception {
        // Teacher sees CIVIL 1st Year A and MECH 2nd Year A (via Civil/Mechanical aliases), NOT CSE or CIVIL 2nd Year A.
        mockMvc.perform(get("/api/students").header("Authorization", "Bearer " + assignedTeacherToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)));

        mockMvc.perform(get("/api/students/" + civilStudent.getId()).header("Authorization", "Bearer " + assignedTeacherToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/students/" + mechStudent.getId()).header("Authorization", "Bearer " + assignedTeacherToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/students/" + cseStudent.getId()).header("Authorization", "Bearer " + assignedTeacherToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/students/" + civilYear2Student.getId()).header("Authorization", "Bearer " + assignedTeacherToken))
                .andExpect(status().isForbidden());

        // Attendance lists & summaries are scoped strictly to assigned classes.
        mockMvc.perform(get("/api/attendance").header("Authorization", "Bearer " + assignedTeacherToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].studentId").value(civilStudent.getId()));

        mockMvc.perform(get("/api/attendance/summary/today").header("Authorization", "Bearer " + assignedTeacherToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.present").value(1));

        // Cross-class URL and body ID manipulation return 403 and make zero mutations.
        mockMvc.perform(get("/api/attendance/" + cseAttendance.getId()).header("Authorization", "Bearer " + assignedTeacherToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/attendance/student/" + cseStudent.getId()).header("Authorization", "Bearer " + assignedTeacherToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/attendance")
                        .header("Authorization", "Bearer " + assignedTeacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"studentId\":" + cseStudent.getId() + ",\"date\":\"" + today + "\",\"status\":\"PRESENT\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/attendance/" + civilAttendance.getId())
                        .header("Authorization", "Bearer " + assignedTeacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"studentId\":" + cseStudent.getId() + ",\"date\":\"" + today + "\",\"status\":\"ABSENT\"}"))
                .andExpect(status().isForbidden());

        // Face attendance for out-of-scope recognized face returns 403; in-scope returns 201.
        MockMultipartFile img = new MockMultipartFile("file", "scan.jpg", "image/jpeg", new byte[]{1, 2, 3});
        when(faceRecognitionClient.recognizeFace(any(), anyString(), anyString()))
                .thenReturn(Map.of("recognized", true, "student_id", cseStudent.getId(), "similarity", 0.91));
        mockMvc.perform(multipart("/api/attendance/face").file(img).header("Authorization", "Bearer " + assignedTeacherToken))
                .andExpect(status().isForbidden());
        assertEquals(2, attendanceRepository.count());

        when(faceRecognitionClient.recognizeFace(any(), anyString(), anyString()))
                .thenReturn(Map.of("recognized", true, "student_id", mechStudent.getId(), "similarity", 0.91));
        mockMvc.perform(multipart("/api/attendance/face").file(img).header("Authorization", "Bearer " + assignedTeacherToken))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.studentId").value(mechStudent.getId()));
        assertEquals(3, attendanceRepository.count());
    }

    @Test
    void adminRetainsFullAccessAndAssignmentApiAndStudentRemainsIsolated() throws Exception {
        mockMvc.perform(get("/api/students").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(4)));
        mockMvc.perform(get("/api/attendance/summary/today").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.present").value(2));

        // Teacher/student cannot call admin teacher-management APIs.
        mockMvc.perform(get("/api/teachers").header("Authorization", "Bearer " + assignedTeacherToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/teachers/" + assignedTeacher.getId() + "/assignments")
                        .header("Authorization", "Bearer " + assignedTeacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[{\"department\":\"CSE\",\"year\":\"3rd Year\",\"section\":\"A\"}]"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/teachers/me").header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isForbidden());

        // Admin replaces assignments and teacher scope updates immediately on next request.
        mockMvc.perform(put("/api/teachers/" + assignedTeacher.getId() + "/assignments")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[{\"department\":\"CSE\",\"year\":\"3rd Year\",\"section\":\"A\"}]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)));

        mockMvc.perform(get("/api/students").header("Authorization", "Bearer " + assignedTeacherToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(cseStudent.getId()));
        mockMvc.perform(get("/api/students/" + civilStudent.getId()).header("Authorization", "Bearer " + assignedTeacherToken))
                .andExpect(status().isForbidden());

        // Student own-data isolation stays intact.
        mockMvc.perform(get("/api/attendance/student/" + civilStudent.getId()).header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/attendance/student/" + cseStudent.getId()).header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isForbidden());
    }

    private User createUser(String name, String email, String pw, Role role) {
        User u = new User();
        u.setName(name);
        u.setEmail(email);
        u.setPassword(passwordEncoder.encode(pw));
        u.setRole(role);
        u.setEnabled(true);
        return userRepository.saveAndFlush(u);
    }

    private Student createStudent(String roll, String name, String email, String dept, String year, String section) {
        Student s = new Student();
        s.setRollNumber(roll);
        s.setFullName(name);
        s.setEmail(email);
        s.setDepartment(dept);
        s.setYear(year);
        s.setSection(section);
        s.setActive(true);
        s.setEmailVerified(true);
        return studentRepository.saveAndFlush(s);
    }

    private Attendance createAttendance(Student student, AttendanceStatus status) {
        Attendance a = new Attendance();
        a.setStudent(student);
        a.setDate(LocalDate.now(ZoneId.of("Asia/Kolkata")));
        a.setStatus(status);
        return attendanceRepository.saveAndFlush(a);
    }

    private String login(String email, String pw) throws Exception {
        return mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + pw + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString().trim();
    }
}
