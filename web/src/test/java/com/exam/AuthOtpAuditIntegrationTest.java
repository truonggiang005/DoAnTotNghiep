package com.exam;

import com.exam.model.AuditLog;
import com.exam.model.OtpPurpose;
import com.exam.model.OtpToken;
import com.exam.model.Role;
import com.exam.model.User;
import com.exam.model.UserStatus;
import com.exam.repository.AuditLogRepository;
import com.exam.repository.OtpTokenRepository;
import com.exam.repository.UserRepository;
import com.exam.service.OtpService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthOtpAuditIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private OtpTokenRepository otpTokenRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private OtpService otpService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @BeforeEach
    void resetLockState() {
        auditLogRepository.deleteAll();
        otpTokenRepository.deleteAll();
        for (User u : userRepository.findAll()) {
            u.setFailedLoginAttempts(0);
            u.setStatus(UserStatus.ACTIVE);
            u.setLockedUntil(null);
            userRepository.save(u);
        }
    }

    @Test
    void unauthenticatedUserIsRedirectedToLogin() throws Exception {
        mockMvc.perform(get("/staff/dashboard"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("**/login"));
    }

    @Test
    void twoStepLoginWithOtpAndRbacAndAuditLogs() throws Exception {
        // 1. Bước 1: đăng nhập mật khẩu đúng -> chỉ được cấp ROLE_PRE_OTP, chuyển tới /otp-verify
        MvcResult loginResult = mockMvc.perform(post("/login")
                        .with(csrf())
                        .param("username", "staff01")
                        .param("password", "Staff@123"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/otp-verify"))
                .andReturn();

        MockHttpSession session = (MockHttpSession) loginResult.getRequest().getSession(false);
        assertThat(session).isNotNull();

        // Không được phép bỏ qua OTP để vào thẳng /staff/dashboard
        mockMvc.perform(get("/staff/dashboard").session(session))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/otp-verify"));

        // Kiểm tra OTP trong DB đã được băm, không lưu plain text
        User staff = userRepository.findByUsernameIgnoreCase("staff01").orElseThrow();
        OtpToken savedToken = otpTokenRepository
                .findTopByUserIdAndPurposeAndUsedAtIsNullOrderByCreatedAtDesc(staff.getId(), OtpPurpose.LOGIN)
                .orElseThrow();
        String devPreviewCode = (String) session.getAttribute("DEV_OTP_PREVIEW");
        assertThat(devPreviewCode).matches("\\d{6}");
        assertThat(savedToken.getCodeHash()).isNotEqualTo(devPreviewCode);
        assertThat(passwordEncoder.matches(devPreviewCode, savedToken.getCodeHash())).isTrue();

        // 2. Bước 2: nhập sai OTP -> ở lại trang OTP, ghi audit log
        mockMvc.perform(post("/otp-verify")
                        .session(session)
                        .with(csrf())
                        .param("code", "000000"))
                .andExpect(status().isOk())
                .andExpect(view().name("otp-verify"))
                .andExpect(model().attributeExists("errorMsg"));

        // 3. Nhập đúng OTP -> nâng quyền lên ROLE_STAFF, vào được /staff/dashboard
        mockMvc.perform(post("/otp-verify")
                        .session(session)
                        .with(csrf())
                        .param("code", devPreviewCode))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/home"));

        mockMvc.perform(get("/staff/dashboard").session(session))
                .andExpect(status().isOk())
                .andExpect(view().name("staff/dashboard"));

        // Không cho phép STAFF truy cập trang STUDENT -> 403 + ghi log ACCESS_DENIED
        mockMvc.perform(get("/student/dashboard").session(session))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/error/403"));

        mockMvc.perform(get("/staff/audit-logs").session(session).param("action", "ACCESS_DENIED"))
                .andExpect(status().isOk())
                .andExpect(view().name("staff/audit-logs"));

        List<String> actions = auditLogRepository.findAll().stream().map(AuditLog::getAction).toList();
        assertThat(actions).contains("LOGIN_PASSWORD_OK_OTP_SENT", "OTP_INVALID_CODE", "LOGIN_OTP_SUCCESS", "ACCESS_DENIED");
    }

    @Test
    void otpExpirationAndMaxAttemptsAreEnforced() {
        User student = userRepository.findByUsernameIgnoreCase("sv001").orElseThrow();
        String code = otpService.issueOtp(student, OtpPurpose.LOGIN);

        // Thử sai tới ngưỡng tối đa (3 lần theo application-test.properties)
        assertThat(otpService.verifyOtp(student, "999999", OtpPurpose.LOGIN).status())
                .isEqualTo(OtpService.VerifyStatus.INVALID_CODE);
        assertThat(otpService.verifyOtp(student, "999999", OtpPurpose.LOGIN).status())
                .isEqualTo(OtpService.VerifyStatus.INVALID_CODE);
        assertThat(otpService.verifyOtp(student, "999999", OtpPurpose.LOGIN).status())
                .isEqualTo(OtpService.VerifyStatus.TOO_MANY_ATTEMPTS);

        // Mã cũ dù đúng cũng không còn hiệu lực
        assertThat(otpService.verifyOtp(student, code, OtpPurpose.LOGIN).status())
                .isEqualTo(OtpService.VerifyStatus.NOT_FOUND);

        // Kiểm tra OTP hết hạn
        String freshCode = otpService.issueOtp(student, OtpPurpose.LOGIN);
        OtpToken token = otpTokenRepository
                .findTopByUserIdAndPurposeAndUsedAtIsNullOrderByCreatedAtDesc(student.getId(), OtpPurpose.LOGIN)
                .orElseThrow();
        token.setExpiresAt(Instant.now().minusSeconds(5));
        otpTokenRepository.save(token);

        assertThat(otpService.verifyOtp(student, freshCode, OtpPurpose.LOGIN).status())
                .isEqualTo(OtpService.VerifyStatus.EXPIRED);
    }

    @Test
    void accountLocksAfterRepeatedPasswordFailures() throws Exception {
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(post("/login")
                            .with(csrf())
                            .param("username", "proctor01")
                            .param("password", "WrongPass"))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrl("/login?error"));
        }

        User proctor = userRepository.findByUsernameIgnoreCase("proctor01").orElseThrow();
        assertThat(proctor.getStatus()).isEqualTo(UserStatus.LOCKED);
        assertThat(proctor.getLockedUntil()).isAfter(Instant.now());

        // Dù nhập đúng mật khẩu sau khi khóa vẫn bị từ chối với ?locked
        mockMvc.perform(post("/login")
                        .with(csrf())
                        .param("username", "proctor01")
                        .param("password", "Proctor@123"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login?locked"));

        List<String> actions = auditLogRepository.findAll().stream().map(AuditLog::getAction).toList();
        assertThat(actions).contains("LOGIN_FAILED", "ACCOUNT_LOCKED");
    }

    @Test
    void roleAccessIsolationForStudent() throws Exception {
        MvcResult loginResult = mockMvc.perform(post("/login")
                        .with(csrf())
                        .param("username", "sv001")
                        .param("password", "Student@123"))
                .andExpect(status().is3xxRedirection())
                .andReturn();

        MockHttpSession session = (MockHttpSession) loginResult.getRequest().getSession(false);
        String otp = (String) session.getAttribute("DEV_OTP_PREVIEW");

        mockMvc.perform(post("/otp-verify").session(session).with(csrf()).param("code", otp))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/home"));

        mockMvc.perform(get("/student/dashboard").session(session))
                .andExpect(status().isOk())
                .andExpect(view().name("student/dashboard"));

        mockMvc.perform(get("/staff/audit-logs").session(session))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/error/403"));

        mockMvc.perform(get("/error/403").session(session))
                .andExpect(status().isOk())
                .andExpect(view().name("error/403"));
    }
}
