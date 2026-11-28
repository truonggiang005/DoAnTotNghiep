package com.exam.controller;

import com.exam.config.AppProperties;
import com.exam.config.SecurityConfig;
import com.exam.model.OtpPurpose;
import com.exam.model.User;
import com.exam.service.AuditLogService;
import com.exam.service.AuthService;
import com.exam.service.OtpService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

@Controller
public class AuthController {

    private final AuthService authService;
    private final OtpService otpService;
    private final AuditLogService auditLogService;
    private final AppProperties appProperties;
    private final SecurityContextRepository securityContextRepository;

    public AuthController(AuthService authService,
                          OtpService otpService,
                          AuditLogService auditLogService,
                          AppProperties appProperties,
                          SecurityContextRepository securityContextRepository) {
        this.authService = authService;
        this.otpService = otpService;
        this.auditLogService = auditLogService;
        this.appProperties = appProperties;
        this.securityContextRepository = securityContextRepository;
    }

    @GetMapping("/")
    public String index(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            return "redirect:/login";
        }
        if (hasAuthority(authentication, "ROLE_PRE_OTP")) {
            return "redirect:/otp-verify";
        }
        return "redirect:/home";
    }

    @GetMapping("/login")
    public String loginPage(Authentication authentication) {
        if (authentication != null && authentication.isAuthenticated() && !hasAuthority(authentication, "ROLE_PRE_OTP")) {
            return "redirect:/home";
        }
        return "login";
    }

    @GetMapping("/otp-verify")
    public String otpVerifyPage(Authentication authentication,
                                HttpSession session,
                                @RequestParam(value = "resent", required = false) String resent,
                                Model model) {
        User user = authService.findByUsernameOrThrow(authentication.getName());
        model.addAttribute("username", user.getUsername());
        model.addAttribute("fullName", user.getFullName());
        model.addAttribute("ttlSeconds", appProperties.getOtp().getTtlSeconds());
        model.addAttribute("remainingSeconds", computeRemainingSeconds(session));
        model.addAttribute("resent", resent != null);
        if (appProperties.getOtp().isDevDisplay()) {
            model.addAttribute("devOtpPreview", session.getAttribute(SecurityConfig.SESSION_DEV_OTP_PREVIEW));
        }
        return "otp-verify";
    }

    @PostMapping("/otp-verify")
    public String submitOtp(@RequestParam("code") String code,
                            Authentication authentication,
                            HttpServletRequest request,
                            HttpServletResponse response,
                            HttpSession session,
                            Model model) {
        User user = authService.findByUsernameOrThrow(authentication.getName());
        OtpService.VerifyResult result = otpService.verifyOtp(user, code, OtpPurpose.LOGIN);

        if (result.status() == OtpService.VerifyStatus.VALID) {
            Authentication fullAuth = new UsernamePasswordAuthenticationToken(
                    user.getUsername(),
                    null,
                    List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole().name()))
            );
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(fullAuth);
            SecurityContextHolder.setContext(context);
            securityContextRepository.saveContext(context, request, response);

            session.removeAttribute(SecurityConfig.SESSION_PENDING_OTP_USER);
            session.removeAttribute(SecurityConfig.SESSION_DEV_OTP_PREVIEW);
            session.removeAttribute(SecurityConfig.SESSION_OTP_EXPIRES_AT);

            auditLogService.record(user, user.getUsername(), "LOGIN_OTP_SUCCESS", "USER",
                    String.valueOf(user.getId()), "Hoàn tất đăng nhập 2 lớp qua OTP", request);
            return "redirect:/home";
        }

        String errorMsg = switch (result.status()) {
            case EXPIRED -> "Mã OTP đã hết hạn. Vui lòng nhấn Gửi lại mã mới.";
            case TOO_MANY_ATTEMPTS -> "Bạn đã nhập sai OTP quá số lần cho phép. Vui lòng gửi lại mã mới.";
            case NOT_FOUND -> "Không tìm thấy mã OTP hiệu lực. Vui lòng gửi lại mã mới.";
            case INVALID_CODE -> "Mã OTP không chính xác. Còn " + result.remainingAttempts() + " lần thử.";
            case VALID -> "";
        };

        auditLogService.record(user, user.getUsername(), "OTP_" + result.status().name(), "USER",
                String.valueOf(user.getId()), errorMsg, request);

        model.addAttribute("username", user.getUsername());
        model.addAttribute("fullName", user.getFullName());
        model.addAttribute("ttlSeconds", appProperties.getOtp().getTtlSeconds());
        model.addAttribute("remainingSeconds", computeRemainingSeconds(session));
        model.addAttribute("errorMsg", errorMsg);
        if (appProperties.getOtp().isDevDisplay()) {
            model.addAttribute("devOtpPreview", session.getAttribute(SecurityConfig.SESSION_DEV_OTP_PREVIEW));
        }
        return "otp-verify";
    }

    @PostMapping("/otp-resend")
    public String resendOtp(Authentication authentication,
                            HttpServletRequest request,
                            HttpSession session) {
        User user = authService.findByUsernameOrThrow(authentication.getName());
        String newCode = otpService.issueOtp(user, OtpPurpose.LOGIN);
        long expiresAtMs = System.currentTimeMillis() + (appProperties.getOtp().getTtlSeconds() * 1000L);
        session.setAttribute(SecurityConfig.SESSION_OTP_EXPIRES_AT, expiresAtMs);
        if (appProperties.getOtp().isDevDisplay()) {
            session.setAttribute(SecurityConfig.SESSION_DEV_OTP_PREVIEW, newCode);
        }
        auditLogService.record(user, user.getUsername(), "OTP_RESENT", "USER",
                String.valueOf(user.getId()), "Yêu cầu gửi lại mã OTP mới", request);
        return "redirect:/otp-verify?resent";
    }

    private long computeRemainingSeconds(HttpSession session) {
        int ttl = appProperties.getOtp().getTtlSeconds();
        Object raw = session.getAttribute(SecurityConfig.SESSION_OTP_EXPIRES_AT);
        if (raw instanceof Long expMs) {
            return Math.max(0L, (expMs - System.currentTimeMillis() + 999L) / 1000L);
        }
        return ttl;
    }

    @GetMapping("/home")
    public String roleHome(Authentication authentication) {
        if (hasAuthority(authentication, "ROLE_STAFF")) {
            return "redirect:/staff/dashboard";
        }
        if (hasAuthority(authentication, "ROLE_PROCTOR")) {
            return "redirect:/proctor/dashboard";
        }
        if (hasAuthority(authentication, "ROLE_STUDENT")) {
            return "redirect:/student/dashboard";
        }
        return "redirect:/login";
    }

    @RequestMapping("/error/403")
    public String forbiddenPage() {
        return "error/403";
    }

    @GetMapping("/cert/exam-dev.cer")
    public ResponseEntity<Resource> downloadDevCert() {
        if (!appProperties.getOtp().isDevDisplay()) {
            return ResponseEntity.notFound().build();
        }
        Resource fileRes = new FileSystemResource("src/main/resources/exam-dev.cer");
        Resource resource = fileRes.exists() ? fileRes : new ClassPathResource("exam-dev.cer");
        if (!resource.exists()) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/x-x509-ca-cert"))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename("exam-dev.cer").build().toString())
                .body(resource);
    }

    private boolean hasAuthority(Authentication auth, String authority) {
        return auth.getAuthorities().stream().anyMatch(a -> authority.equals(a.getAuthority()));
    }
}
