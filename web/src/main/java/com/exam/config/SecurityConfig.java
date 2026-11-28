package com.exam.config;

import com.exam.model.OtpPurpose;
import com.exam.model.User;
import com.exam.model.UserStatus;
import com.exam.service.AuditLogService;
import com.exam.service.AuthService;
import com.exam.service.OtpService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.Customizer;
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
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.logout.LogoutSuccessHandler;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

@Configuration
public class SecurityConfig {

    public static final String SESSION_PENDING_OTP_USER = "PENDING_OTP_USERNAME";
    public static final String SESSION_DEV_OTP_PREVIEW = "DEV_OTP_PREVIEW";
    public static final String SESSION_OTP_EXPIRES_AT = "OTP_EXPIRES_AT_MS";

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration cfg = new CorsConfiguration();
        cfg.setAllowedOriginPatterns(List.of(
                "https://localhost",
                "https://localhost:*",
                "capacitor://localhost",
                "http://localhost",
                "http://localhost:*"
            ));
        cfg.setAllowedMethods(List.of("GET", "POST", "OPTIONS"));
        cfg.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        cfg.setAllowCredentials(false);
        cfg.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/mobile/**", cfg);
        source.registerCorsConfiguration("/api/station/**", cfg);
        return source;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   AuthService authService,
                                                   OtpService otpService,
                                                   AuditLogService auditLogService,
                                                   MobileTokenService mobileTokenService,
                                                   AppProperties appProperties,
                                                   SecurityContextRepository securityContextRepository) throws Exception {
        http
                .cors(Customizer.withDefaults())
                .csrf(csrf -> csrf.ignoringRequestMatchers(request -> {
                    String uri = request.getRequestURI();
                    if (uri.startsWith("/api/mobile/")) {
                        return true;
                    }
                    String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
                    return uri.startsWith("/api/station/")
                            && authHeader != null
                            && authHeader.startsWith("Bearer ");
                }))
                .securityContext(sc -> sc.securityContextRepository(securityContextRepository))
                .addFilterBefore(mobileBearerFilter(mobileTokenService, authService), UsernamePasswordAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/css/**", "/js/**", "/images/**", "/manifest.webmanifest", "/sw.js", "/cert/**", "/login", "/error/**").permitAll()
                        .requestMatchers("/api/mobile/auth/**").permitAll()
                        .requestMatchers("/api/mobile/student/**").hasRole("STUDENT")
                        .requestMatchers("/api/mobile/proctor/**").hasRole("PROCTOR")
                        .requestMatchers("/api/mobile/staff/**").hasRole("STAFF")
                        .requestMatchers("/api/mobile/**").hasAnyRole("STAFF", "PROCTOR", "STUDENT")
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
                .exceptionHandling(ex -> {
                    var webLoginEntryPoint = new org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint("/login");
                    ex.authenticationEntryPoint((request, response, authException) -> {
                        String uri = request.getRequestURI();
                        if (uri.startsWith("/api/mobile/") || uri.startsWith("/api/station/")) {
                            writeJsonError(
                                    response,
                                    HttpServletResponse.SC_UNAUTHORIZED,
                                    "Phiên đăng nhập chưa xác thực hoặc đã hết hạn."
                            );
                            return;
                        }
                        webLoginEntryPoint.commence(request, response, authException);
                    });
                    ex.accessDeniedHandler(accessDeniedHandler(authService, auditLogService));
                })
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
            request.getSession(true).setAttribute(SESSION_OTP_EXPIRES_AT,
                    System.currentTimeMillis() + (appProperties.getOtp().getTtlSeconds() * 1000L));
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
            String uri = request.getRequestURI();
            User actor = auth == null ? null : authService.findByUsername(auth.getName()).orElse(null);
            String actorName = auth == null ? "anonymous" : auth.getName();
            auditLogService.record(actor, actorName, "ACCESS_DENIED", "ROUTE", uri,
                    "Truy cập trái thẩm quyền: " + request.getMethod() + " " + uri, request);
            if (uri.startsWith("/api/mobile/") || uri.startsWith("/api/station/")) {
                writeJsonError(response, HttpServletResponse.SC_FORBIDDEN, "Không có quyền truy cập chức năng này.");
                return;
            }
            if (auth != null && auth.getAuthorities().stream()
                    .anyMatch(a -> "ROLE_PRE_OTP".equals(a.getAuthority()))) {
                response.sendRedirect("/otp-verify");
                return;
            }
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            request.getRequestDispatcher("/error/403").forward(request, response);
        };
    }

    private static void writeJsonError(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json;charset=UTF-8");
        String escaped = message.replace("\\", "\\\\").replace("\"", "\\\"");
        response.getWriter().write("{\"ok\":false,\"message\":\"" + escaped + "\"}");
    }

    private OncePerRequestFilter mobileBearerFilter(MobileTokenService mobileTokenService, AuthService authService) {
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request,
                                            HttpServletResponse response,
                                            FilterChain filterChain) throws ServletException, IOException {
                String uri = request.getRequestURI();
                if ((uri.startsWith("/api/mobile/") || uri.startsWith("/api/station/"))
                        && SecurityContextHolder.getContext().getAuthentication() == null) {
                    String header = request.getHeader(HttpHeaders.AUTHORIZATION);
                    if (header != null && header.startsWith("Bearer ")) {
                        String rawToken = header.substring(7).trim();
                        mobileTokenService.resolve(rawToken, MobileTokenService.TokenScope.FULL).ifPresent(session ->
                                authService.findByUsername(session.username())
                                        .filter(u -> u.getStatus() == UserStatus.ACTIVE)
                                        .ifPresent(u -> {
                                            Authentication auth = new UsernamePasswordAuthenticationToken(
                                                    u.getUsername(),
                                                    null,
                                                    List.of(new SimpleGrantedAuthority("ROLE_" + u.getRole().name()))
                                            );
                                            SecurityContextHolder.getContext().setAuthentication(auth);
                                        }));
                    }
                }
                filterChain.doFilter(request, response);
            }
        };
    }
}
