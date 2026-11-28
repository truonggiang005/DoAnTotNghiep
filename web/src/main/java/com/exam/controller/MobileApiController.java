package com.exam.controller;

import com.exam.config.AppProperties;
import com.exam.config.MobileTokenService;
import com.exam.model.*;
import com.exam.service.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.time.Instant;
import java.util.*;

@RestController
@RequestMapping("/api/mobile")
public class MobileApiController {

    public record LoginReq(String username, String password) {}
    public record OtpVerifyReq(String preOtpToken, String code) {}
    public record PreOtpReq(String preOtpToken) {}
    public record AgreeReq(Integer retentionDays) {}
    public record StationStatusReq(StationStatus status) {}
    public record RandomRecheckReq(Integer count) {}
    public record SuspiciousRecheckReq(Long ticketId, String reason) {}
    public record SkipRecheckReq(String reason) {}
    public record IncidentReq(Long ticketId, IncidentType incidentType, IncidentSeverity severity,
                              String description, String actionTaken) {}
    public record ConfirmReportReq(String summaryNote) {}

    private final AuthService authService;
    private final OtpService otpService;
    private final PasswordEncoder passwordEncoder;
    private final MobileTokenService mobileTokenService;
    private final AuditLogService auditLogService;
    private final NotificationService notificationService;
    private final FaceProfileService faceProfileService;
    private final TicketService ticketService;
    private final ScanStationService scanStationService;
    private final OperationsService operationsService;
    private final ExamDataService examDataService;
    private final PythonFaceClient pythonFaceClient;
    private final AppProperties appProperties;

    public MobileApiController(AuthService authService,
                               OtpService otpService,
                               PasswordEncoder passwordEncoder,
                               MobileTokenService mobileTokenService,
                               AuditLogService auditLogService,
                               NotificationService notificationService,
                               FaceProfileService faceProfileService,
                               TicketService ticketService,
                               ScanStationService scanStationService,
                               OperationsService operationsService,
                               ExamDataService examDataService,
                               PythonFaceClient pythonFaceClient,
                               AppProperties appProperties) {
        this.authService = authService;
        this.otpService = otpService;
        this.passwordEncoder = passwordEncoder;
        this.mobileTokenService = mobileTokenService;
        this.auditLogService = auditLogService;
        this.notificationService = notificationService;
        this.faceProfileService = faceProfileService;
        this.ticketService = ticketService;
        this.scanStationService = scanStationService;
        this.operationsService = operationsService;
        this.examDataService = examDataService;
        this.pythonFaceClient = pythonFaceClient;
        this.appProperties = appProperties;
    }

    @GetMapping("/auth/ping")
    public Map<String, Object> ping() {
        return Map.of("ok", true, "app", "ExamFace", "serverTime", Instant.now().toString());
    }

    @PostMapping("/auth/login")
    public ResponseEntity<?> login(@RequestBody LoginReq body, HttpServletRequest request) {
        String username = body.username() == null ? "" : body.username().trim();
        String password = body.password() == null ? "" : body.password();
        try {
            UserDetails details = authService.loadUserByUsername(username);
            if (!details.isEnabled()) {
                authService.onPasswordLoginFailure(username, new DisabledException("Tài khoản đã bị vô hiệu hóa."), request);
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(Map.of("ok", false, "message", "Tài khoản không hoạt động."));
            }
            if (!details.isAccountNonLocked()) {
                authService.onPasswordLoginFailure(username, new LockedException("Tài khoản đang tạm khóa."), request);
                return ResponseEntity.status(HttpStatus.LOCKED)
                        .body(Map.of("ok", false, "message", "Tài khoản đang tạm khóa do sai mật khẩu nhiều lần."));
            }
            if (!passwordEncoder.matches(password, details.getPassword())) {
                authService.onPasswordLoginFailure(username, new BadCredentialsException("Sai mật khẩu"), request);
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                        .body(Map.of("ok", false, "message", "Tên đăng nhập hoặc mật khẩu không đúng."));
            }
        } catch (UsernameNotFoundException ex) {
            authService.onPasswordLoginFailure(username, ex, request);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("ok", false, "message", "Tên đăng nhập hoặc mật khẩu không đúng."));
        }

        User user = authService.onPasswordLoginSuccess(username);
        String otpCode = otpService.issueOtp(user, OtpPurpose.LOGIN);
        String preOtpToken = mobileTokenService.issuePreOtpToken(user);

        auditLogService.record(user, user.getUsername(), "MOBILE_LOGIN_PASSWORD_OK_OTP_SENT", "USER",
                String.valueOf(user.getId()), "Đăng nhập mobile bước 1 thành công, đã phát OTP", request);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("ok", true);
        res.put("step", "OTP_REQUIRED");
        res.put("preOtpToken", preOtpToken);
        res.put("username", user.getUsername());
        res.put("fullName", user.getFullName());
        res.put("ttlSeconds", appProperties.getOtp().getTtlSeconds());
        if (appProperties.getOtp().isDevDisplay()) {
            res.put("devOtpPreview", otpCode);
        }
        return ResponseEntity.ok(res);
    }

    @PostMapping("/auth/otp-verify")
    public ResponseEntity<?> verifyOtp(@RequestBody OtpVerifyReq body, HttpServletRequest request) {
        var preOpt = mobileTokenService.resolve(body.preOtpToken(), MobileTokenService.TokenScope.PRE_OTP);
        if (preOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("ok", false, "message", "Phiên OTP không hợp lệ hoặc đã hết hạn. Vui lòng đăng nhập lại."));
        }
        User user = authService.findByUsernameOrThrow(preOpt.get().username());
        OtpService.VerifyResult result = otpService.verifyOtp(user, body.code(), OtpPurpose.LOGIN);
        if (result.status() == OtpService.VerifyStatus.VALID) {
            mobileTokenService.revoke(body.preOtpToken());
            String accessToken = mobileTokenService.issueAccessToken(user);
            auditLogService.record(user, user.getUsername(), "MOBILE_LOGIN_OTP_SUCCESS", "USER",
                    String.valueOf(user.getId()), "Hoàn tất đăng nhập mobile qua OTP", request);
            return ResponseEntity.ok(Map.of(
                    "ok", true,
                    "accessToken", accessToken,
                    "user", toUserMap(user)
            ));
        }

        String msg = switch (result.status()) {
            case EXPIRED -> "Mã OTP đã hết hạn. Vui lòng bấm gửi lại mã.";
            case TOO_MANY_ATTEMPTS -> "Sai OTP quá số lần cho phép. Vui lòng gửi lại mã.";
            case NOT_FOUND -> "Không tìm thấy mã OTP hiệu lực.";
            case INVALID_CODE -> "Mã OTP không đúng (còn " + result.remainingAttempts() + " lần thử).";
            case VALID -> "";
        };
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("ok", false, "message", msg));
    }

    @PostMapping("/auth/otp-resend")
    public ResponseEntity<?> resendOtp(@RequestBody PreOtpReq body, HttpServletRequest request) {
        var preOpt = mobileTokenService.resolve(body.preOtpToken(), MobileTokenService.TokenScope.PRE_OTP);
        if (preOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("ok", false, "message", "Phiên OTP đã hết hạn. Vui lòng đăng nhập lại."));
        }
        User user = authService.findByUsernameOrThrow(preOpt.get().username());
        String newCode = otpService.issueOtp(user, OtpPurpose.LOGIN);
        auditLogService.record(user, user.getUsername(), "MOBILE_OTP_RESENT", "USER",
                String.valueOf(user.getId()), "Gửi lại OTP mobile", request);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("ok", true);
        res.put("message", "Đã gửi lại mã OTP mới.");
        if (appProperties.getOtp().isDevDisplay()) {
            res.put("devOtpPreview", newCode);
        }
        return ResponseEntity.ok(res);
    }

    @PostMapping("/auth/logout")
    public ResponseEntity<?> logout(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authHeader,
                                    Authentication authentication,
                                    HttpServletRequest request) {
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            mobileTokenService.revoke(authHeader.substring(7).trim());
        }
        if (authentication != null) {
            authService.findByUsername(authentication.getName()).ifPresent(u ->
                    auditLogService.record(u, u.getUsername(), "MOBILE_LOGOUT", "USER",
                            String.valueOf(u.getId()), "Đăng xuất ứng dụng mobile", request));
        }
        return ResponseEntity.ok(Map.of("ok", true));
    }

    @GetMapping("/me")
    public ResponseEntity<?> me(Authentication authentication) {
        User user = authService.findByUsernameOrThrow(authentication.getName());
        return ResponseEntity.ok(Map.of(
                "ok", true,
                "user", toUserMap(user),
                "unreadNotifications", notificationService.countUnread(user.getId())
        ));
    }

    @GetMapping("/notifications")
    public ResponseEntity<?> listNotifications(Authentication authentication) {
        User user = authService.findByUsernameOrThrow(authentication.getName());
        List<Map<String, Object>> items = notificationService.listForUser(user.getId()).stream().map(n -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", n.getId());
            m.put("title", n.getTitle());
            m.put("content", n.getContent());
            m.put("createdAt", n.getCreatedAt() == null ? "" : n.getCreatedAt().toString());
            m.put("read", n.getReadAt() != null);
            return m;
        }).toList();
        return ResponseEntity.ok(Map.of(
                "ok", true,
                "unreadCount", notificationService.countUnread(user.getId()),
                "items", items
        ));
    }

    @PostMapping("/notifications/{id}/read")
    public ResponseEntity<?> markRead(@PathVariable Long id, Authentication authentication) {
        User user = authService.findByUsernameOrThrow(authentication.getName());
        try {
            notificationService.markRead(id, user);
            return ResponseEntity.ok(Map.of("ok", true));
        } catch (RuntimeException ex) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", ex.getMessage()));
        }
    }

    @PostMapping("/notifications/read-all")
    public ResponseEntity<?> markAllRead(Authentication authentication) {
        User user = authService.findByUsernameOrThrow(authentication.getName());
        int count = notificationService.markAllRead(user);
        return ResponseEntity.ok(Map.of("ok", true, "updated", count));
    }

    // --- STUDENT ENDPOINTS ---

    @GetMapping("/student/home")
    public ResponseEntity<?> studentHome(Authentication authentication) {
        Student student = faceProfileService.getStudentByUsernameOrThrow(authentication.getName());
        FaceConsent consent = faceProfileService.getActiveConsent(student.getId()).orElse(null);
        List<FaceProfile> profiles = faceProfileService.listStudentProfiles(student.getId());
        List<ExamTicket> tickets = ticketService.listTicketsForStudent(student.getId());

        Map<String, Object> stMap = new LinkedHashMap<>();
        stMap.put("id", student.getId());
        stMap.put("studentCode", student.getStudentCode());
        stMap.put("fullName", student.getUser().getFullName());
        stMap.put("className", student.getClassName() == null ? "" : student.getClassName());
        stMap.put("faculty", student.getFaculty() == null ? "" : student.getFaculty());

        Map<String, Object> consentMap = null;
        if (consent != null) {
            consentMap = Map.of(
                    "version", consent.getConsentVersion(),
                    "retentionExpiresAt", consent.getRetentionExpiresAt().toString()
            );
        }

        List<Map<String, Object>> profileMaps = profiles.stream().map(p -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.getId());
            m.put("status", p.getApprovalStatus().name());
            m.put("statusDisplay", p.getApprovalStatus().getDisplayName());
            m.put("active", p.isActive());
            m.put("hasPhoto", p.getPhotoEncryptedPath() != null);
            m.put("qualityScore", p.getQualityScore());
            m.put("rejectReason", p.getRejectReason());
            m.put("purgeAfter", p.getPurgeAfter() == null ? "" : p.getPurgeAfter().toString());
            return m;
        }).toList();

        List<Map<String, Object>> ticketMaps = tickets.stream().map(t -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.getId());
            m.put("examName", t.getRoomSession().getShift().getExam().getName());
            m.put("subjectCode", t.getRoomSession().getShift().getSubject().getSubjectCode());
            m.put("subjectName", t.getRoomSession().getShift().getSubject().getName());
            m.put("shiftCode", t.getRoomSession().getShift().getShiftCode());
            m.put("examDate", t.getRoomSession().getShift().getExamDate().toString());
            m.put("timeWindow", t.getRoomSession().getShift().getStartTime() + " - " + t.getRoomSession().getShift().getEndTime());
            m.put("roomCode", t.getRoomSession().getRoom().getRoomCode());
            m.put("seatNumber", t.getSeatNumber());
            m.put("status", t.getStatus().name());
            m.put("statusDisplay", t.getStatus().getDisplayName());
            m.put("terminalLocked", t.getStatus().isTerminalLocked());
            m.put("revokedReason", t.getRevokedReason());
            if (!t.getStatus().isTerminalLocked()) {
                m.put("qrPayload", ticketService.buildQrPayload(t));
                String qrB64 = Base64.getEncoder().encodeToString(ticketService.renderQrPng(t, 240));
                m.put("qrDataUrl", "data:image/png;base64," + qrB64);
            }
            return m;
        }).toList();

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("ok", true);
        res.put("student", stMap);
        res.put("activeConsent", consentMap);
        res.put("defaultRetentionDays", appProperties.getPrivacy().getDefaultRetentionDays());
        res.put("maxRetentionDays", appProperties.getPrivacy().getMaxRetentionDays());
        res.put("profiles", profileMaps);
        res.put("tickets", ticketMaps);
        res.put("unreadNotifications", notificationService.countUnread(student.getUser().getId()));
        return ResponseEntity.ok(res);
    }

    @PostMapping("/student/consent/agree")
    public ResponseEntity<?> studentAgreeConsent(@RequestBody(required = false) AgreeReq body,
                                                 Authentication authentication,
                                                 HttpServletRequest request) {
        Student student = faceProfileService.getStudentByUsernameOrThrow(authentication.getName());
        int days = (body == null || body.retentionDays() == null)
                ? appProperties.getPrivacy().getDefaultRetentionDays()
                : body.retentionDays();
        try {
            faceProfileService.grantConsent(student, days, request);
            return ResponseEntity.ok(Map.of("ok", true, "message", "Đã ghi nhận đồng ý sử dụng dữ liệu khuôn mặt."));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", ex.getMessage()));
        }
    }

    @PostMapping("/student/consent/revoke")
    public ResponseEntity<?> studentRevokeConsent(Authentication authentication, HttpServletRequest request) {
        Student student = faceProfileService.getStudentByUsernameOrThrow(authentication.getName());
        faceProfileService.revokeConsent(student, request);
        return ResponseEntity.ok(Map.of("ok", true, "message", "Đã rút lại đồng ý và xóa dữ liệu ảnh/vector."));
    }

    @PostMapping("/student/photo/upload")
    public ResponseEntity<?> studentUploadPhoto(@RequestParam("file") MultipartFile file,
                                                Authentication authentication,
                                                HttpServletRequest request) {
        Student student = faceProfileService.getStudentByUsernameOrThrow(authentication.getName());
        try {
            FaceProfile p = faceProfileService.uploadStudentPhoto(student, file, request);
            return ResponseEntity.ok(Map.of(
                    "ok", true,
                    "profileId", p.getId(),
                    "message", "Đã tải lên & mã hóa ảnh thẻ, chờ Khảo thí duyệt."
            ));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", ex.getMessage()));
        }
    }

    @GetMapping("/student/photo/{profileId}")
    public ResponseEntity<?> studentPhotoDataUrl(@PathVariable Long profileId, Authentication authentication) {
        Student student = faceProfileService.getStudentByUsernameOrThrow(authentication.getName());
        try {
            FaceProfileService.DecryptedPhoto photo = faceProfileService.readDecryptedPhotoForStudent(profileId, student);
            String b64 = Base64.getEncoder().encodeToString(photo.bytes());
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(Map.of("ok", true, "dataUrl", "data:" + photo.contentType() + ";base64," + b64));
        } catch (SecurityException ex) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("ok", false, "message", ex.getMessage()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("ok", false, "message", ex.getMessage()));
        }
    }

    // --- PROCTOR ENDPOINTS ---

    @GetMapping("/proctor/sessions")
    public ResponseEntity<?> proctorSessions(Authentication authentication) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        List<Map<String, Object>> items = scanStationService.listProctorAssignments(proctor.getId()).stream().map(a -> {
            ExamRoomSession rs = a.getRoomSession();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("roomSessionId", rs.getId());
            m.put("examCode", rs.getShift().getExam().getExamCode());
            m.put("subjectCode", rs.getShift().getSubject().getSubjectCode());
            m.put("subjectName", rs.getShift().getSubject().getName());
            m.put("shiftCode", rs.getShift().getShiftCode());
            m.put("examDate", rs.getShift().getExamDate().toString());
            m.put("timeWindow", rs.getShift().getStartTime() + "-" + rs.getShift().getEndTime());
            m.put("roomCode", rs.getRoom().getRoomCode());
            m.put("roleInRoom", a.getRoleInRoom().getDisplayName());
            m.put("checkinStatus", a.getCheckinStatus().name());
            m.put("checkinStatusDisplay", a.getCheckinStatus().getDisplayName());
            m.put("stationStatus", rs.getStationStatus().name());
            m.put("stationStatusDisplay", rs.getStationStatus().getDisplayName());
            return m;
        }).toList();
        return ResponseEntity.ok(Map.of(
                "ok", true,
                "proctorCode", proctor.getProctorCode(),
                "fullName", proctor.getUser().getFullName(),
                "assignments", items,
                "unreadNotifications", notificationService.countUnread(proctor.getUser().getId())
        ));
    }

    @PostMapping("/proctor/sessions/{roomSessionId}/checkin")
    public ResponseEntity<?> proctorCheckIn(@PathVariable Long roomSessionId,
                                            Authentication authentication,
                                            HttpServletRequest request) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            scanStationService.proctorCheckIn(roomSessionId, proctor, request);
            return ResponseEntity.ok(Map.of("ok", true, "message", "Đã check-in ca thi thành công."));
        } catch (RuntimeException ex) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", ex.getMessage()));
        }
    }

    @PostMapping("/proctor/sessions/{roomSessionId}/station-status")
    public ResponseEntity<?> proctorUpdateStationStatus(@PathVariable Long roomSessionId,
                                                        @RequestBody StationStatusReq body,
                                                        Authentication authentication,
                                                        HttpServletRequest request) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            scanStationService.updateStationStatus(roomSessionId, proctor, body.status(), request);
            return ResponseEntity.ok(Map.of("ok", true, "message", "Đã cập nhật trạng thái trạm: " + body.status().getDisplayName()));
        } catch (RuntimeException ex) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", ex.getMessage()));
        }
    }

    @GetMapping("/proctor/sessions/{roomSessionId}/overview")
    public ResponseEntity<?> proctorRoomOverview(@PathVariable Long roomSessionId, Authentication authentication) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            ExamRoomSession rs = scanStationService.getAuthorizedStationSession(roomSessionId, proctor);
            List<Map<String, Object>> tickets = scanStationService.listRoomTickets(roomSessionId).stream().map(t -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", t.getId());
                m.put("studentCode", t.getStudent().getStudentCode());
                m.put("fullName", t.getStudent().getUser().getFullName());
                m.put("seatNumber", t.getSeatNumber());
                m.put("idCardNumber", t.getStudent().getIdCardNumber());
                m.put("status", t.getStatus().name());
                m.put("statusDisplay", t.getStatus().getDisplayName());
                m.put("terminalLocked", t.getStatus().isTerminalLocked());
                m.put("noFaceBypassAllowed", t.getStudent().isNoFaceBypassAllowed());
                m.put("checkedIn", t.getStatus().isCheckedIn());
                m.put("verifiedMethod", t.getVerifiedMethod() == null ? null : t.getVerifiedMethod().name());
                return m;
            }).toList();

            List<Map<String, Object>> eligible = operationsService.listRecheckEligibleTickets(roomSessionId).stream().map(t ->
                    Map.<String, Object>of(
                            "id", t.getId(),
                            "label", t.getStudent().getStudentCode() + " - " + t.getStudent().getUser().getFullName() + " (Ghế " + t.getSeatNumber() + ")"
                    )).toList();

            List<Map<String, Object>> rechecks = operationsService.listRoomRechecks(roomSessionId).stream().map(rt -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", rt.getId());
                m.put("studentCode", rt.getTicket().getStudent().getStudentCode());
                m.put("fullName", rt.getTicket().getStudent().getUser().getFullName());
                m.put("seatNumber", rt.getTicket().getSeatNumber());
                m.put("triggerType", rt.getTriggerType().getDisplayName());
                m.put("status", rt.getStatus().name());
                m.put("statusDisplay", rt.getStatus().getDisplayName());
                m.put("note", rt.getNote() == null ? "" : rt.getNote());
                return m;
            }).toList();

            List<Map<String, Object>> incidents = scanStationService.listRoomIncidents(roomSessionId).stream().map(i -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", i.getId());
                m.put("incidentTypeDisplay", i.getIncidentType().getDisplayName());
                m.put("severity", i.getSeverity().name());
                m.put("studentCode", i.getTicket() == null ? "-" : i.getTicket().getStudent().getStudentCode());
                m.put("description", i.getDescription());
                m.put("actionTaken", i.getActionTaken() == null ? "" : i.getActionTaken());
                return m;
            }).toList();

            RoomReport rp = operationsService.previewRoomReport(roomSessionId, proctor);
            Map<String, Object> reportMap = new LinkedHashMap<>();
            reportMap.put("status", rp.getStatus().name());
            reportMap.put("statusDisplay", rp.getStatus().getDisplayName());
            reportMap.put("totalAssigned", rp.getTotalAssigned());
            reportMap.put("totalCheckedInGreen", rp.getTotalCheckedInGreen());
            reportMap.put("totalManualApproved", rp.getTotalManualApproved());
            reportMap.put("totalRejectedOrAbsent", rp.getTotalRejectedOrAbsent());
            reportMap.put("totalIncidents", rp.getTotalIncidents());
            reportMap.put("totalRechecks", rp.getTotalRechecks());
            reportMap.put("summaryNote", rp.getSummaryNote() == null ? "" : rp.getSummaryNote());

            return ResponseEntity.ok(Map.of(
                    "ok", true,
                    "roomSession", Map.of(
                            "id", rs.getId(),
                            "roomCode", rs.getRoom().getRoomCode(),
                            "shiftCode", rs.getShift().getShiftCode(),
                            "subjectName", rs.getShift().getSubject().getSubjectCode() + " - " + rs.getShift().getSubject().getName(),
                            "stationStatus", rs.getStationStatus().name(),
                            "stationStatusDisplay", rs.getStationStatus().getDisplayName()
                    ),
                    "tickets", tickets,
                    "eligibleRecheckTickets", eligible,
                    "rechecks", rechecks,
                    "incidents", incidents,
                    "report", reportMap
            ));
        } catch (SecurityException ex) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("ok", false, "message", ex.getMessage()));
        } catch (RuntimeException ex) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", ex.getMessage()));
        }
    }

    @GetMapping("/proctor/sessions/{roomSessionId}/tickets/{ticketId}/photo")
    public ResponseEntity<?> proctorTicketPhoto(@PathVariable Long roomSessionId,
                                                @PathVariable Long ticketId,
                                                Authentication authentication) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            FaceProfileService.DecryptedPhoto photo =
                    scanStationService.readStudentPhotoForProctor(roomSessionId, ticketId, proctor);
            String b64 = Base64.getEncoder().encodeToString(photo.bytes());
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(Map.of("ok", true, "dataUrl", "data:" + photo.contentType() + ";base64," + b64));
        } catch (SecurityException ex) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("ok", false, "message", ex.getMessage()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("ok", false, "message", ex.getMessage()));
        }
    }

    @PostMapping("/proctor/sessions/{roomSessionId}/recheck/random")
    public ResponseEntity<?> mobileRandomRecheck(@PathVariable Long roomSessionId,
                                                 @RequestBody(required = false) RandomRecheckReq body,
                                                 Authentication authentication,
                                                 HttpServletRequest request) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        int count = (body == null || body.count() == null) ? 2 : body.count();
        try {
            int created = operationsService.generateRandomRechecks(roomSessionId, count, proctor, request).size();
            return ResponseEntity.ok(Map.of("ok", true, "message", "Đã chọn ngẫu nhiên " + created + " thí sinh để quét lại (không QR)."));
        } catch (RuntimeException ex) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", ex.getMessage()));
        }
    }

    @PostMapping("/proctor/sessions/{roomSessionId}/recheck/suspicious")
    public ResponseEntity<?> mobileSuspiciousRecheck(@PathVariable Long roomSessionId,
                                                     @RequestBody SuspiciousRecheckReq body,
                                                     Authentication authentication,
                                                     HttpServletRequest request) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            operationsService.flagSuspiciousRecheck(roomSessionId, body.ticketId(), body.reason(), proctor, request);
            return ResponseEntity.ok(Map.of("ok", true, "message", "Đã gắn cờ quét lại (không QR)."));
        } catch (RuntimeException ex) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", ex.getMessage()));
        }
    }

    @PostMapping("/proctor/sessions/{roomSessionId}/recheck/{taskId}/skip")
    public ResponseEntity<?> mobileSkipRecheck(@PathVariable Long roomSessionId,
                                               @PathVariable Long taskId,
                                               @RequestBody(required = false) SkipRecheckReq body,
                                               Authentication authentication,
                                               HttpServletRequest request) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            operationsService.skipRecheck(roomSessionId, taskId, body == null ? null : body.reason(), proctor, request);
            return ResponseEntity.ok(Map.of("ok", true, "message", "Đã bỏ qua lượt quét lại #" + taskId + "."));
        } catch (RuntimeException ex) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", ex.getMessage()));
        }
    }

    @PostMapping("/proctor/sessions/{roomSessionId}/incidents")
    public ResponseEntity<?> mobileReportIncident(@PathVariable Long roomSessionId,
                                                  @RequestBody IncidentReq body,
                                                  Authentication authentication,
                                                  HttpServletRequest request) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            operationsService.reportManualIncident(roomSessionId, body.ticketId(), body.incidentType(),
                    body.severity(), body.description(), body.actionTaken(), proctor, request);
            return ResponseEntity.ok(Map.of("ok", true, "message", "Đã ghi nhận sự cố phòng thi."));
        } catch (RuntimeException ex) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", ex.getMessage()));
        }
    }

    @PostMapping("/proctor/sessions/{roomSessionId}/report/confirm")
    public ResponseEntity<?> mobileConfirmReport(@PathVariable Long roomSessionId,
                                                 @RequestBody(required = false) ConfirmReportReq body,
                                                 Authentication authentication,
                                                 HttpServletRequest request) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            operationsService.confirmRoomReport(roomSessionId, body == null ? null : body.summaryNote(), proctor, request);
            return ResponseEntity.ok(Map.of("ok", true, "message", "Đã xác nhận & gửi biên bản phòng thi."));
        } catch (RuntimeException ex) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", ex.getMessage()));
        }
    }

    // --- STAFF MONITOR ENDPOINT ---

    @GetMapping("/staff/monitor")
    public ResponseEntity<?> staffMonitor(Authentication authentication) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        List<Map<String, Object>> incidents = operationsService.listIncidents(null).stream().limit(20).map(i -> Map.<String, Object>of(
                "id", i.getId(),
                "roomCode", i.getRoomSession().getRoom().getRoomCode(),
                "shiftCode", i.getRoomSession().getShift().getShiftCode(),
                "incidentTypeDisplay", i.getIncidentType().getDisplayName(),
                "severity", i.getSeverity().name(),
                "studentCode", i.getTicket() == null ? "-" : i.getTicket().getStudent().getStudentCode(),
                "description", i.getDescription()
        )).toList();

        return ResponseEntity.ok(Map.of(
                "ok", true,
                "counts", examDataService.getDashboardCounts(),
                "faceHealth", pythonFaceClient.checkHealth(),
                "rows", operationsService.listMonitorRows(null),
                "incidents", incidents,
                "unreadNotifications", notificationService.countUnread(staff.getId())
        ));
    }

    private Map<String, Object> toUserMap(User user) {
        return Map.of(
                "id", user.getId(),
                "username", user.getUsername(),
                "fullName", user.getFullName(),
                "role", user.getRole().name(),
                "roleDisplay", user.getRole().getDisplayName()
        );
    }
}
