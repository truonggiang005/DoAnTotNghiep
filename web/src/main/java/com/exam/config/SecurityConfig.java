package com.exam.config;

import com.exam.model.OtpPurpose;
import com.exam.model.User;
import com.exam.service.AuditLogService;
import com.exam.service.AuthService;
import com.exam.service.OtpService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.logout.LogoutSuccessHandler;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.header.writers.StaticHeadersWriter;

import java.util.List;

@Configuration
public class SecurityConfig {

    public static final String SESSION_PENDING_OTP_USER = "PENDING_OTP_USERNAME";
    public static final String SESSION_DEV_OTP_PREVIEW = "DEV_OTP_PREVIEW";

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   AuthService authService,
                                                   OtpService otpService,
                                                   AuditLogService auditLogService,
                                                   AppProperties appProperties,
                                                   SecurityContextRepository securityContextRepository) throws Exception {
        http
                .securityContext(sc -> sc.securityContextRepository(securityContextRepository))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/css/**", "/js/**", "/images/**", "/manifest.webmanifest", "/sw.js", "/cert/**", "/login", "/error/**").permitAll()
                        .requestMatchers("/otp-verify", "/otp-resend").hasRole("PRE_OTP")
                        .requestMatchers("/staff/**").hasRole("STAFF")
                        .requestMatchers("/proctor/**", "/api/station/**").hasRole("PROCTOR")
                        .requestMatchers("/student/**").hasRole("STUDENT")
                        .requestMatchers("/home").hasAnyRole("STAFF", "PROCTOR", "STUDENT")
                        .anyRequest().hasAnyRole("STAFF", "PROCTOR", "STUDENT")
                )
                .formLogin(form -> form
                        .loginPage("/login")
                        .loginProcessingUrl("/login")
                        .successHandler(loginSuccessHandler(authService, otpService, auditLogService, appProperties, securityContextRepository))
                        .failureHandler(loginFailureHandler(authService))
                        .permitAll()
                )
                .logout(logout -> logout
                        .logoutUrl("/logout")
                        .logoutSuccessHandler(logoutSuccessHandler(authService, auditLogService))
                        .permitAll()
                )
                .exceptionHandling(ex -> ex
                        .accessDeniedHandler(accessDeniedHandler(authService, auditLogService))
                )
                .headers(headers -> headers
                        .frameOptions(frame -> frame.deny())
                        .contentTypeOptions(ct -> {})
                        .referrerPolicy(ref -> ref.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER))
                        .contentSecurityPolicy(csp -> csp.policyDirectives(
                                "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; media-src 'self' blob: mediastream:; manifest-src 'self'; worker-src 'self'; object-src 'none'; frame-ancestors 'none'; base-uri 'self'"))
                        .addHeaderWriter(new StaticHeadersWriter("Permissions-Policy", "camera=(self), microphone=(), geolocation=()"))
                );

        return http.build();
    }

    private AuthenticationSuccessHandler loginSuccessHandler(AuthService authService,
                                                             OtpService otpService,
                                                             AuditLogService auditLogService,
                                                             AppProperties appProperties,
                                                             SecurityContextRepository securityContextRepository) {
        return (HttpServletRequest request, HttpServletResponse response, Authentication authentication) -> {
            User user = authService.onPasswordLoginSuccess(authentication.getName());
            String otpCode = otpService.issueOtp(user, OtpPurpose.LOGIN);

            Authentication preOtpAuth = new UsernamePasswordAuthenticationToken(
                    user.getUsername(),
                    null,
                    List.of(new SimpleGrantedAuthority("ROLE_PRE_OTP"))
            );
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(preOtpAuth);
            SecurityContextHolder.setContext(context);
            securityContextRepository.saveContext(context, request, response);

            request.getSession(true).setAttribute(SESSION_PENDING_OTP_USER, user.getUsername());
            if (appProperties.getOtp().isDevDisplay()) {
                request.getSession(true).setAttribute(SESSION_DEV_OTP_PREVIEW, otpCode);
            } else {
                request.getSession(true).removeAttribute(SESSION_DEV_OTP_PREVIEW);
            }

            auditLogService.record(user, user.getUsername(), "LOGIN_PASSWORD_OK_OTP_SENT", "USER",
                    String.valueOf(user.getId()), "Xác thực mật khẩu thành công, đã phát hành OTP", request);

            response.sendRedirect("/otp-verify");
        };
    }

    private AuthenticationFailureHandler loginFailureHandler(AuthService authService) {
        return (request, response, exception) -> {
            authService.onPasswordLoginFailure(request.getParameter("username"), exception, request);
            if (exception instanceof LockedException) {
                response.sendRedirect("/login?locked");
            } else {
                response.sendRedirect("/login?error");
            }
        };
    }

    private LogoutSuccessHandler logoutSuccessHandler(AuthService authService, AuditLogService auditLogService) {
        return (request, response, authentication) -> {
            if (authentication != null) {
                boolean isPreOtp = authentication.getAuthorities().stream()
                        .anyMatch(a -> "ROLE_PRE_OTP".equals(a.getAuthority()));
                User actor = authService.findByUsername(authentication.getName()).orElse(null);
                auditLogService.record(actor, authentication.getName(),
                        isPreOtp ? "OTP_CANCELLED" : "LOGOUT",
                        "USER", actor == null ? null : String.valueOf(actor.getId()),
                        isPreOtp ? "Hủy đăng nhập ở bước OTP" : "Đăng xuất hệ thống",
                        request);
            }
            response.sendRedirect("/login?logout");
        };
    }

    private AccessDeniedHandler accessDeniedHandler(AuthService authService, AuditLogService auditLogService) {
        return (request, response, accessDeniedException) -> {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && auth.getAuthorities().stream()
                    .anyMatch(a -> "ROLE_PRE_OTP".equals(a.getAuthority()))) {
                response.sendRedirect("/otp-verify");
                return;
            }
            User actor = auth == null ? null : authService.findByUsername(auth.getName()).orElse(null);
            String actorName = auth == null ? "anonymous" : auth.getName();
            auditLogService.record(actor, actorName, "ACCESS_DENIED", "ROUTE", request.getRequestURI(),
                    "Truy cập trái thẩm quyền: " + request.getMethod() + " " + request.getRequestURI(), request);
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            request.getRequestDispatcher("/error/403").forward(request, response);
        };
    }
}
