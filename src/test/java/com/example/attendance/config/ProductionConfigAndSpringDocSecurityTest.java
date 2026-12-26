package com.example.attendance.config;

import com.example.attendance.controller.HealthController;
import com.example.attendance.entity.Role;
import com.example.attendance.entity.User;
import com.example.attendance.repository.UserRepository;
import com.example.attendance.security.JwtAuthenticationFilter;
import com.example.attendance.security.SecurityErrorResponseWriter;
import com.example.attendance.service.JwtService;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import java.util.Optional;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ProductionConfigAndSpringDocSecurityTest {

    @Test
    void productionYamlEnforcesValidateDisabledDocsExplicitAbsenceAndNoSilentFallbacks() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application-prod.yaml"));
        Properties props = yaml.getObject();
        assertNotNull(props);

        assertEquals("validate", props.getProperty("spring.jpa.hibernate.ddl-auto"));
        assertEquals("false", props.getProperty("spring.jpa.show-sql"));
        assertEquals("false", props.getProperty("springdoc.api-docs.enabled"));
        assertEquals("false", props.getProperty("springdoc.swagger-ui.enabled"));
        assertEquals("${FRONTEND_URL}", props.getProperty("app.frontend-url"));
        assertEquals("${CORS_ALLOWED_ORIGINS}", props.getProperty("app.cors.allowed-origins"));
        assertEquals("${FACE_SERVICE_API_KEY}", props.getProperty("face.recognition.api-key"));
        assertEquals("${APP_ABSENCE_STARTUP_ENABLED:false}", props.getProperty("app.absence.startup.enabled"));
        assertEquals("${APP_ABSENCE_SCHEDULER_ENABLED:false}", props.getProperty("app.absence.scheduler.enabled"));
    }

    @Test
    void productionValidatorFailsSafelyWhenRequiredSettingsAreMissingOrBlank() {
        MockEnvironment missingEnv = new MockEnvironment();
        ProductionConfigValidator missingValidator = new ProductionConfigValidator(missingEnv);

        IllegalStateException missingEx = assertThrows(
                IllegalStateException.class,
                missingValidator::afterPropertiesSet
        );
        assertTrue(missingEx.getMessage().contains("FRONTEND_URL"));
        assertTrue(missingEx.getMessage().contains("CORS_ALLOWED_ORIGINS"));
        assertTrue(missingEx.getMessage().contains("FACE_SERVICE_API_KEY"));

        String secretSentinel = "synthetic-face-key-must-never-appear-in-errors";
        MockEnvironment partialBlankEnv = new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:postgresql://db.example.org:5432/appdb?sslmode=verify-full&sslrootcert=/etc/ssl/certs/ca.pem")
                .withProperty("app.frontend-url", "   ")
                .withProperty("app.cors.allowed-origins", " , ")
                .withProperty("face.recognition.api-key", secretSentinel);
        ProductionConfigValidator partialValidator = new ProductionConfigValidator(partialBlankEnv);

        IllegalStateException partialEx = assertThrows(
                IllegalStateException.class,
                partialValidator::afterPropertiesSet
        );
        assertTrue(partialEx.getMessage().contains("FRONTEND_URL"));
        assertTrue(partialEx.getMessage().contains("CORS_ALLOWED_ORIGINS"));
        assertFalse(partialEx.getMessage().contains("DB_URL"));
        assertFalse(partialEx.getMessage().contains("FACE_SERVICE_API_KEY"));
        assertFalse(partialEx.getMessage().contains(secretSentinel));

        String shortKeySentinel = "short-key-never-echo";
        MockEnvironment shortKeyEnv = new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:postgresql://db.example.org:5432/appdb?sslmode=verify-full")
                .withProperty("app.frontend-url", "https://app.example.org")
                .withProperty("app.cors.allowed-origins", "https://app.example.org")
                .withProperty("face.recognition.api-key", shortKeySentinel);
        IllegalStateException shortKeyEx = assertThrows(
                IllegalStateException.class,
                () -> new ProductionConfigValidator(shortKeyEnv).afterPropertiesSet()
        );
        assertTrue(shortKeyEx.getMessage().contains("FACE_SERVICE_API_KEY"));
        assertTrue(shortKeyEx.getMessage().contains("32"));
        assertFalse(shortKeyEx.getMessage().contains(shortKeySentinel));
    }

    @Test
    void productionValidatorAcceptsValidSettingsAndRejectsUnresolvedPlaceholders() {
        MockEnvironment validEnv = new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:postgresql://db.example.org:5432/appdb?sslmode=verify-full&sslrootcert=/etc/ssl/certs/rds.pem")
                .withProperty("app.frontend-url", "https://app.example.org")
                .withProperty("app.cors.allowed-origins", "https://app.example.org, https://admin.college.edu.in")
                .withProperty("face.recognition.api-key", "synthetic-valid-service-key-value");
        assertDoesNotThrow(() -> new ProductionConfigValidator(validEnv).afterPropertiesSet());

        // Simulate prod Spring context with application-prod.yaml loaded and required env vars unset.
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application-prod.yaml"));
        Properties prodProps = yaml.getObject();
        assertNotNull(prodProps);

        StandardEnvironment unresolvedEnv = new StandardEnvironment();
        unresolvedEnv.setActiveProfiles("prod");
        unresolvedEnv.getPropertySources().addFirst(
                new MapPropertySource("prodYaml", new java.util.HashMap<>(
                        prodProps.entrySet().stream().collect(
                                java.util.stream.Collectors.toMap(
                                        e -> e.getKey().toString(),
                                        e -> e.getValue()
                                )
                        )
                ))
        );

        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            ctx.setEnvironment(unresolvedEnv);
            ctx.register(ProductionConfigValidator.class);
            BeanCreationException ex = assertThrows(BeanCreationException.class, ctx::refresh);
            assertInstanceOf(IllegalStateException.class, ex.getCause());
            assertTrue(ex.getCause().getMessage().contains("DB_URL"));
            assertTrue(ex.getCause().getMessage().contains("FRONTEND_URL"));
            assertTrue(ex.getCause().getMessage().contains("CORS_ALLOWED_ORIGINS"));
            assertTrue(ex.getCause().getMessage().contains("FACE_SERVICE_API_KEY"));
        }
    }

    @Test
    void productionValidatorEnforcesHttpsNonLocalUrlsAndRejectsMalformedOrWildcardOrigins() {
        String validDb = "jdbc:postgresql://db.example.org:5432/appdb?sslmode=verify-full";
        String validKey = "synthetic-valid-service-key-value";

        // Multiple valid public HTTPS origins succeed (including unfamiliar public domains).
        assertDoesNotThrow(() -> new ProductionConfigValidator(new MockEnvironment()
                .withProperty("spring.datasource.url", validDb)
                .withProperty("app.frontend-url", "https://portal.unknown-campus.ac.in")
                .withProperty("app.cors.allowed-origins",
                        "https://portal.unknown-campus.ac.in,https://faculty.other-domain.io:8443")
                .withProperty("face.recognition.api-key", validKey))
                .afterPropertiesSet());

        // Reject invalid FRONTEND_URL values.
        for (String badFrontend : new String[]{
                "http://app.example.org",
                "https://localhost:5173",
                "https://sub.localhost",
                "https://127.0.0.1:5173",
                "https://127.0.1.1",
                "https://0.0.0.0",
                "https://[::1]:5173",
                "https://*.example.org",
                "https://user:pass@app.example.org",
                "not-a-url",
                "https:///missing-host",
                "ftp://app.example.org"
        }) {
            IllegalStateException ex = assertThrows(
                    IllegalStateException.class,
                    () -> new ProductionConfigValidator(new MockEnvironment()
                            .withProperty("spring.datasource.url", validDb)
                            .withProperty("app.frontend-url", badFrontend)
                            .withProperty("app.cors.allowed-origins", "https://app.example.org")
                            .withProperty("face.recognition.api-key", validKey))
                            .afterPropertiesSet(),
                    "Expected rejection for FRONTEND_URL=" + badFrontend
            );
            assertTrue(ex.getMessage().contains("FRONTEND_URL"));
            assertFalse(ex.getMessage().contains(badFrontend));
        }

        // Reject invalid CORS_ALLOWED_ORIGINS values (including blank entries, trailing comma, paths, wildcards).
        for (String badCors : new String[]{
                "http://app.example.org",
                "https://app.example.org,http://admin.example.org",
                "https://localhost:5173",
                "https://127.0.0.1",
                "https://[::1]",
                "*",
                "https://*.example.org",
                "https://app.example.org, ,https://admin.example.org",
                "https://app.example.org,",
                ",https://app.example.org",
                "https://app.example.org/path",
                "https://app.example.org?query=1",
                "https://user:pass@app.example.org",
                "not-a-url"
        }) {
            IllegalStateException ex = assertThrows(
                    IllegalStateException.class,
                    () -> new ProductionConfigValidator(new MockEnvironment()
                            .withProperty("spring.datasource.url", validDb)
                            .withProperty("app.frontend-url", "https://app.example.org")
                            .withProperty("app.cors.allowed-origins", badCors)
                            .withProperty("face.recognition.api-key", validKey))
                            .afterPropertiesSet(),
                    "Expected rejection for CORS_ALLOWED_ORIGINS=" + badCors
            );
            assertTrue(ex.getMessage().contains("CORS_ALLOWED_ORIGINS"));
        }
    }

    @Test
    void productionValidatorEnforcesPostgresTlsModesAndNeverLeaksDbUrlSecrets() {
        String validFrontend = "https://app.example.org";
        String validCors = "https://app.example.org";
        String validKey = "synthetic-valid-service-key-value";

        // Supported TLS modes succeed (verify-full with trusted CA cert is preferred in production).
        for (String validDbUrl : new String[]{
                "jdbc:postgresql://db.example.org:5432/appdb?sslmode=require",
                "jdbc:postgresql://db.example.org:5432/appdb?sslmode=verify-ca&sslrootcert=/etc/ssl/ca.pem",
                "jdbc:postgresql://db.example.org:5432/appdb?ApplicationName=attendease&sslmode=verify-full&sslrootcert=/etc/ssl/rds-bundle.pem&connectTimeout=10",
                "jdbc:postgresql://db.example.org/appdb?sslmode=VERIFY-FULL&prepareThreshold=5"
        }) {
            assertDoesNotThrow(() -> new ProductionConfigValidator(new MockEnvironment()
                    .withProperty("spring.datasource.url", validDbUrl)
                    .withProperty("app.frontend-url", validFrontend)
                    .withProperty("app.cors.allowed-origins", validCors)
                    .withProperty("face.recognition.api-key", validKey))
                    .afterPropertiesSet(),
                    "Expected acceptance for DB_URL=" + validDbUrl);
        }

        // Weak, missing, duplicate, malformed, or unknown TLS configurations fail without leaking values.
        String secretQuerySentinel = "super-secret-db-password-sentinel";
        for (String badDbUrl : new String[]{
                "jdbc:postgresql://db.example.org:5432/appdb",
                "jdbc:postgresql://db.example.org:5432/appdb?",
                "jdbc:postgresql://db.example.org:5432/appdb?password=" + secretQuerySentinel,
                "jdbc:postgresql://db.example.org:5432/appdb?sslmode=disable&password=" + secretQuerySentinel,
                "jdbc:postgresql://db.example.org:5432/appdb?sslmode=allow&password=" + secretQuerySentinel,
                "jdbc:postgresql://db.example.org:5432/appdb?sslmode=prefer&password=" + secretQuerySentinel,
                "jdbc:postgresql://db.example.org:5432/appdb?sslmode=unknown&password=" + secretQuerySentinel,
                "jdbc:postgresql://db.example.org:5432/appdb?sslmode=&password=" + secretQuerySentinel,
                "jdbc:postgresql://db.example.org:5432/appdb?sslmode=verify-full&sslmode=disable&password=" + secretQuerySentinel,
                "jdbc:postgresql://db.example.org:5432/appdb?sslmode=verify-full&badpair&password=" + secretQuerySentinel,
                "jdbc:postgresql://db.example.org:5432/appdb?sslmode=verify-full#frag",
                "jdbc:postgresql:///appdb?sslmode=verify-full",
                "jdbc:postgresql://db.example.org:5432/?sslmode=verify-full",
                "jdbc:h2:mem:testdb?sslmode=verify-full",
                "not-a-jdbc-url-" + secretQuerySentinel
        }) {
            IllegalStateException ex = assertThrows(
                    IllegalStateException.class,
                    () -> new ProductionConfigValidator(new MockEnvironment()
                            .withProperty("spring.datasource.url", badDbUrl)
                            .withProperty("app.frontend-url", validFrontend)
                            .withProperty("app.cors.allowed-origins", validCors)
                            .withProperty("face.recognition.api-key", validKey))
                            .afterPropertiesSet(),
                    "Expected rejection for DB_URL=" + badDbUrl
            );
            assertTrue(ex.getMessage().contains("DB_URL"));
            assertFalse(ex.getMessage().contains(badDbUrl));
            assertFalse(ex.getMessage().contains(secretQuerySentinel));
            assertFalse(ex.getMessage().contains("db.example.org"));
            assertFalse(ex.getMessage().contains("appdb"));
            assertFalse(ex.getMessage().contains("password="));
        }
    }

    @Test
    void productionValidatorDoesNotActivateOutsideProdProfile() {
        StandardEnvironment devEnv = new StandardEnvironment();
        devEnv.setActiveProfiles("dev");
        devEnv.getPropertySources().addFirst(new MapPropertySource("devProps", Map.of(
                "spring.datasource.url", "jdbc:postgresql://localhost:5432/attendance_db",
                "app.frontend-url", "http://localhost:5173",
                "app.cors.allowed-origins", "http://localhost:5173",
                "face.recognition.api-key", ""
        )));

        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            ctx.setEnvironment(devEnv);
            ctx.register(ProductionConfigValidator.class);
            assertDoesNotThrow(ctx::refresh);
            assertEquals(0, ctx.getBeanNamesForType(ProductionConfigValidator.class).length);
        }
    }

    @Test
    void docsEndpointsRequireAuthByDefaultAndWhenEitherFlagIsDisabled() throws Exception {
        assertDocsRequireAuth(Map.of());
        assertDocsRequireAuth(Map.of(
                "springdoc.swagger-ui.enabled", "false",
                "springdoc.api-docs.enabled", "false"
        ));
        assertDocsRequireAuth(Map.of(
                "springdoc.swagger-ui.enabled", "true",
                "springdoc.api-docs.enabled", "false"
        ));
        assertDocsRequireAuth(Map.of(
                "springdoc.swagger-ui.enabled", "false",
                "springdoc.api-docs.enabled", "true"
        ));
        assertDocsRequireAuth(Map.of(
                "springdoc.swagger-ui.enabled", "true"
        ));
        assertDocsRequireAuth(Map.of(
                "springdoc.api-docs.enabled", "true"
        ));
    }

    @Test
    void docsEndpointsPermittedOnlyWhenBothFlagsExplicitlyTrueAndAuthRulesIntact() throws Exception {
        try (AnnotationConfigWebApplicationContext ctx = createSecurityContext(Map.of(
                "springdoc.swagger-ui.enabled", "true",
                "springdoc.api-docs.enabled", "true"
        ))) {
            JwtService jwtService = ctx.getBean(JwtService.class);
            UserRepository userRepository = ctx.getBean(UserRepository.class);
            User teacherUser = new User();
            teacherUser.setEmail("teacher@test.local");
            teacherUser.setRole(Role.TEACHER);
            teacherUser.setEnabled(true);
            User adminUser = new User();
            adminUser.setEmail("admin@test.local");
            adminUser.setRole(Role.ADMIN);
            adminUser.setEnabled(true);
            when(userRepository.findByEmailIgnoreCase("teacher@test.local")).thenReturn(Optional.of(teacherUser));
            when(userRepository.findByEmailIgnoreCase("admin@test.local")).thenReturn(Optional.of(adminUser));
            when(jwtService.isTokenValid("teacher-jwt")).thenReturn(true);
            when(jwtService.extractEmail("teacher-jwt")).thenReturn("teacher@test.local");
            when(jwtService.extractRole("teacher-jwt")).thenReturn("TEACHER");
            when(jwtService.isTokenValid("admin-jwt")).thenReturn(true);
            when(jwtService.extractEmail("admin-jwt")).thenReturn("admin@test.local");
            when(jwtService.extractRole("admin-jwt")).thenReturn("ADMIN");

            MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(ctx)
                    .addFilters(ctx.getBean("springSecurityFilterChain", Filter.class))
                    .build();

            mockMvc.perform(get("/swagger-ui.html")).andExpect(status().isOk());
            mockMvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
            mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk());
            mockMvc.perform(post("/api/auth/login")).andExpect(status().isOk());
            mockMvc.perform(post("/api/auth/activate")).andExpect(status().isOk());

            mockMvc.perform(get("/api/students"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));

            mockMvc.perform(get("/api/teachers")
                            .header("Authorization", "Bearer teacher-jwt"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));

            mockMvc.perform(get("/api/teachers")
                            .header("Authorization", "Bearer admin-jwt"))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void securityHeadersAndCorsRestrictionsAreEnforced() throws Exception {
        try (AnnotationConfigWebApplicationContext ctx = createSecurityContext(Map.of())) {
            MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(ctx)
                    .addFilters(ctx.getBean("springSecurityFilterChain", Filter.class))
                    .build();

            // Plain HTTP API response sets hardening headers and omits HSTS.
            mockMvc.perform(post("/api/auth/login")
                            .header("Origin", "https://app.example.org"))
                    .andExpect(status().isOk())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                            .string("X-Content-Type-Options", "nosniff"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                            .string("X-Frame-Options", "DENY"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                            .string("Referrer-Policy", "strict-origin-when-cross-origin"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                            .string("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'; base-uri 'none'"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                            .doesNotExist("Strict-Transport-Security"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                            .string("Access-Control-Allow-Origin", "https://app.example.org"));

            // HTTPS request emits HSTS.
            mockMvc.perform(post("/api/auth/login").secure(true))
                    .andExpect(status().isOk())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                            .string("Strict-Transport-Security", "max-age=31536000 ; includeSubDomains"));

            // Disallowed CORS origin is rejected (403, no ACAO header).
            mockMvc.perform(post("/api/auth/login")
                            .header("Origin", "https://evil.example.net"))
                    .andExpect(status().isForbidden())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                            .doesNotExist("Access-Control-Allow-Origin"));
        }

        // Wildcard CORS origin with credentials fails fast at startup.
        assertThrows(IllegalArgumentException.class, () -> new SecurityConfig(
                mock(JwtAuthenticationFilter.class),
                new SecurityErrorResponseWriter(new ObjectMapper()),
                "*",
                false,
                false
        ));
    }

    @Test
    void healthEndpointAllowsAnonymousGetLivenessWithoutWeakeningProtectedRoutes() throws Exception {
        try (AnnotationConfigWebApplicationContext ctx = createSecurityContext(Map.of())) {
            MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(ctx)
                    .addFilters(ctx.getBean("springSecurityFilterChain", Filter.class))
                    .build();

            mockMvc.perform(get("/health"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("UP"));

            // Only GET /health is public; other methods and protected APIs still require auth.
            mockMvc.perform(post("/health"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));

            mockMvc.perform(get("/api/students"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));

            mockMvc.perform(get("/api/teachers"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));
        }
    }

    private void assertDocsRequireAuth(Map<String, Object> docProps) throws Exception {
        try (AnnotationConfigWebApplicationContext ctx = createSecurityContext(docProps)) {
            MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(ctx)
                    .addFilters(ctx.getBean("springSecurityFilterChain", Filter.class))
                    .build();

            for (String path : new String[]{
                    "/swagger-ui.html",
                    "/swagger-ui/index.html",
                    "/v3/api-docs",
                    "/v3/api-docs/swagger-config"
            }) {
                mockMvc.perform(get(path))
                        .andExpect(status().isUnauthorized())
                        .andExpect(jsonPath("$.status").value(401))
                        .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));
            }

            // Public auth endpoints and protected API behavior remain intact.
            mockMvc.perform(post("/api/auth/login")).andExpect(status().isOk());
            mockMvc.perform(post("/api/auth/activate")).andExpect(status().isOk());
            mockMvc.perform(get("/api/students"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));
        }
    }

    private AnnotationConfigWebApplicationContext createSecurityContext(Map<String, Object> properties) {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("app.cors.allowed-origins", "https://app.example.org");
        properties.forEach((k, v) -> env.setProperty(k, String.valueOf(v)));

        AnnotationConfigWebApplicationContext ctx = new AnnotationConfigWebApplicationContext();
        ctx.setServletContext(new MockServletContext());
        ctx.setEnvironment(env);
        ctx.register(TestWebSecurityConfig.class, SecurityConfig.class, HealthController.class, SyntheticEndpointsController.class);
        ctx.refresh();
        return ctx;
    }

    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    static class TestWebSecurityConfig {
        @Bean
        JwtService jwtService() {
            return mock(JwtService.class);
        }

        @Bean
        UserRepository userRepository() {
            return mock(UserRepository.class);
        }

        @Bean
        SecurityErrorResponseWriter securityErrorResponseWriter() {
            return new SecurityErrorResponseWriter(new ObjectMapper());
        }

        @Bean
        JwtAuthenticationFilter jwtAuthenticationFilter(
                JwtService jwtService,
                SecurityErrorResponseWriter errorResponseWriter,
                UserRepository userRepository) {
            return new JwtAuthenticationFilter(jwtService, errorResponseWriter, userRepository);
        }
    }

    @RestController
    static class SyntheticEndpointsController {
        @GetMapping("/swagger-ui.html")
        String swaggerHtml() {
            return "swagger-html";
        }

        @GetMapping("/swagger-ui/index.html")
        String swaggerIndex() {
            return "swagger-index";
        }

        @GetMapping("/v3/api-docs")
        String apiDocs() {
            return "{}";
        }

        @GetMapping("/v3/api-docs/swagger-config")
        String swaggerConfig() {
            return "{}";
        }

        @PostMapping("/api/auth/login")
        String login() {
            return "ok";
        }

        @PostMapping("/api/auth/activate")
        String activate() {
            return "ok";
        }

        @GetMapping("/api/students")
        @PreAuthorize("hasAnyRole('ADMIN', 'TEACHER')")
        String students() {
            return "students";
        }

        @GetMapping("/api/teachers")
        @PreAuthorize("hasRole('ADMIN')")
        String teachers() {
            return "teachers";
        }
    }
}
