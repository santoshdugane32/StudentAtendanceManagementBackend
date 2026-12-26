package com.example.attendance;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.scheduling.annotation.EnableScheduling;

// AttendEase uses stateless JWT authentication via JwtAuthenticationFilter and AuthService;
// exclude the unused default in-memory UserDetailsService auto-configuration.
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@EnableScheduling
public class StudentAttendanceManageSystemApplication {

	public static void main(String[] args) {
		SpringApplication.run(
				StudentAttendanceManageSystemApplication.class, args);
	}
}
