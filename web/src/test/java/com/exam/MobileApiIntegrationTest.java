package com.exam;

import com.exam.model.User;
import com.exam.model.UserStatus;
import com.exam.repository.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MobileApiIntegrationTest {

    @TempDir
    static Path tempFaceDir;

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) {
        registry.add("app.storage.face-dir", () -> tempFaceDir.toAbsolutePath().toString());
        registry.add("app.face.base-url", () -> "http://127.0.0.1:1");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @BeforeEach
    void resetUsers() {
        for (User u : userRepository.findAll()) {
            u.setFailedLoginAttempts(0);
            u.setStatus(UserStatus.ACTIVE);
            u.setLockedUntil(null);
            userRepository.save(u);
        }
    }

    private String loginAndGetBearerToken(String username, String password) throws Exception {
        MvcResult loginRes = mockMvc.perform(post("/api/mobile/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username,
                                "password", password
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.step").value("OTP_REQUIRED"))
                .andReturn();

        JsonNode loginJson = objectMapper.readTree(loginRes.getResponse().getContentAsString());
        String preOtpToken = loginJson.get("preOtpToken").asText();
        String otp = loginJson.get("devOtpPreview").asText();
        assertThat(preOtpToken).isNotBlank();
        assertThat(otp).hasSize(6);

        mockMvc.perform(get("/api/mobile/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + preOtpToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.ok").value(false));

        MvcResult verifyRes = mockMvc.perform(post("/api/mobile/auth/otp-verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "preOtpToken", preOtpToken,
                                "code", otp
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andReturn();

        return objectMapper.readTree(verifyRes.getResponse().getContentAsString())
                .get("accessToken").asText();
    }

    @Test
    void pingCorsAndUnauthenticatedJsonError() throws Exception {
        mockMvc.perform(get("/api/mobile/auth/ping")
                        .header(HttpHeaders.ORIGIN, "capacitor://localhost"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "capacitor://localhost"))
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.app").value("ExamFace"));

        mockMvc.perform(options("/api/mobile/me")
                        .header(HttpHeaders.ORIGIN, "https://localhost")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Authorization"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "https://localhost"));

        mockMvc.perform(get("/api/mobile/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.ok").value(false));
    }

    @Test
    void studentMobileLoginConsentHomeAndRoleIsolation() throws Exception {
        String svToken = loginAndGetBearerToken("sv001", "Student@123");

        mockMvc.perform(get("/api/mobile/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + svToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.username").value("sv001"))
                .andExpect(jsonPath("$.user.role").value("STUDENT"));

        mockMvc.perform(post("/api/mobile/student/consent/agree")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + svToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"retentionDays\":90}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));

        mockMvc.perform(get("/api/mobile/student/home")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + svToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.student.studentCode").value("SV001"))
                .andExpect(jsonPath("$.activeConsent.version").isNotEmpty());

        mockMvc.perform(get("/api/mobile/proctor/sessions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + svToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.ok").value(false));

        mockMvc.perform(get("/api/mobile/staff/monitor")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + svToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.ok").value(false));

        mockMvc.perform(post("/api/mobile/student/consent/revoke")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + svToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));

        mockMvc.perform(post("/api/mobile/auth/logout")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + svToken))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/mobile/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + svToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.ok").value(false));
    }

    @Test
    void proctorAndStaffMobileApisAndStationBearerWithoutCsrfRegression() throws Exception {
        String proctorToken = loginAndGetBearerToken("proctor01", "Proctor@123");

        mockMvc.perform(get("/api/mobile/proctor/sessions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + proctorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proctorCode").value("GV001"));

        mockMvc.perform(get("/api/mobile/staff/monitor")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + proctorToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.ok").value(false));

        // Bearer token on /api/station/** bypasses CSRF and reaches ScanStationService (controller-level SecurityException message)
        mockMvc.perform(post("/api/station/red-resolve")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + proctorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roomSessionId\":999999,\"ticketId\":999999,\"action\":\"APPROVE\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.message").value("Bạn không có quyền thao tác ở phòng thi này."));

        // Web session call to /api/station/** WITHOUT CSRF still fails at Spring Security CsrfFilter
        mockMvc.perform(post("/api/station/red-resolve")
                        .with(user("proctor01").roles("PROCTOR"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roomSessionId\":999999,\"ticketId\":999999,\"action\":\"APPROVE\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Không có quyền truy cập chức năng này."));

        String staffToken = loginAndGetBearerToken("staff01", "Staff@123");
        mockMvc.perform(get("/api/mobile/staff/monitor")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.counts").exists())
                .andExpect(jsonPath("$.rows").isArray());
    }
}
