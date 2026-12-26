package com.example.attendance;

import com.example.attendance.security.JwtAuthenticationFilter;
import com.example.attendance.service.FaceRecognitionClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest
@ActiveProfiles("test")
class StudentAttendenceManageSystemApplicationTests {

    @Autowired
    private ApplicationContext applicationContext;

    @MockitoBean
    private JavaMailSender javaMailSender;

    @MockitoBean
    private FaceRecognitionClient faceRecognitionClient;

    @Test
    void contextLoadsWithoutDefaultInMemoryUserAndKeepsJwtSecurity() {
        assertEquals(0, applicationContext.getBeansOfType(UserDetailsService.class).size());
        assertEquals(1, applicationContext.getBeansOfType(SecurityFilterChain.class).size());
        assertEquals(1, applicationContext.getBeansOfType(JwtAuthenticationFilter.class).size());
    }
}
