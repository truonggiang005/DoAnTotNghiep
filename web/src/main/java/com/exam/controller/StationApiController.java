package com.exam.controller;

import com.exam.model.ExamTicket;
import com.exam.model.Proctor;
import com.exam.model.VerifiedMethod;
import com.exam.service.OperationsService;
import com.exam.service.ScanStationService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/station")
public class StationApiController {

    public record QrScanRequest(Long roomSessionId, String qrPayload, String deviceFingerprint) {
    }

    public record RedResolveRequest(Long roomSessionId, Long ticketId, String action, VerifiedMethod method, String reason) {
    }

    public record TicketSummaryItem(
            Long id,
            String studentCode,
            String fullName,
            String seatNumber,
            String status,
            String statusDisplay,
            boolean terminalLocked,
            boolean noFaceBypassAllowed,
            String idCardNumber
    ) {
    }

    private final ScanStationService scanStationService;
    private final OperationsService operationsService;

    public StationApiController(ScanStationService scanStationService,
                                OperationsService operationsService) {
        this.scanStationService = scanStationService;
        this.operationsService = operationsService;
    }

    @PostMapping("/qr-scan")
    public ResponseEntity<?> scanQr(@RequestBody QrScanRequest body,
                                    Authentication authentication,
                                    HttpServletRequest request) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            ScanStationService.QrScanResponse res = scanStationService.openScanSessionFromQr(
                    body.roomSessionId(), proctor, body.qrPayload(), body.deviceFingerprint(), request);
            if (!res.ok()) {
                return ResponseEntity.status(HttpStatus.CONFLICT).body(res);
            }
            return ResponseEntity.ok(res);
        } catch (SecurityException ex) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("ok", false, "message", ex.getMessage()));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("ok", false, "message", ex.getMessage()));
        }
    }

    @PostMapping("/face-verify")
    public ResponseEntity<?> verifyFace(@RequestParam Long roomSessionId,
                                        @RequestParam(required = false) String sessionToken,
                                        @RequestParam(required = false) String deviceFingerprint,
                                        @RequestParam("file") MultipartFile file,
                                        Authentication authentication,
                                        HttpServletRequest request) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            ScanStationService.FaceVerifyResponse res = scanStationService.verifyFaceInSession(
                    roomSessionId, proctor, sessionToken, deviceFingerprint,
                    file.getBytes(), file.getOriginalFilename(), request);
            if (res.rejectedNoSession()) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).body(res);
            }
            return ResponseEntity.ok(res);
        } catch (SecurityException ex) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("ok", false, "message", ex.getMessage()));
        } catch (Exception ex) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("ok", false, "message", ex.getMessage()));
        }
    }

    @PostMapping("/red-resolve")
    public ResponseEntity<?> resolveRed(@RequestBody RedResolveRequest body,
                                        Authentication authentication,
                                        HttpServletRequest request) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            scanStationService.resolveRedOrBypassCase(
                    body.roomSessionId(), proctor, body.ticketId(),
                    body.action(), body.method(), body.reason(), request);
            return ResponseEntity.ok(Map.of("ok", true, "message", "Đã xử lý xác nhận ngoại lệ và cập nhật trạng thái vé."));
        } catch (SecurityException ex) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("ok", false, "message", ex.getMessage()));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("ok", false, "message", ex.getMessage()));
        }
    }

    @GetMapping("/summary/{roomSessionId}")
    public ResponseEntity<List<TicketSummaryItem>> summary(@PathVariable Long roomSessionId,
                                                           Authentication authentication) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        scanStationService.getAuthorizedStationSession(roomSessionId, proctor);
        List<TicketSummaryItem> list = scanStationService.listRoomTickets(roomSessionId).stream()
                .map(this::toSummaryItem)
                .toList();
        return ResponseEntity.ok(list);
    }

    @PostMapping("/recheck-verify")
    public ResponseEntity<?> verifyRecheckWithoutQr(@RequestParam Long roomSessionId,
                                                    @RequestParam Long taskId,
                                                    @RequestParam("file") MultipartFile file,
                                                    Authentication authentication,
                                                    HttpServletRequest request) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            OperationsService.RecheckVerifyResponse res = operationsService.verifyRecheckWithoutQr(
                    roomSessionId, taskId, proctor, file.getBytes(), file.getOriginalFilename(), request);
            return ResponseEntity.ok(res);
        } catch (SecurityException ex) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("ok", false, "message", ex.getMessage()));
        } catch (Exception ex) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("ok", false, "message", ex.getMessage()));
        }
    }

    private TicketSummaryItem toSummaryItem(ExamTicket t) {
        return new TicketSummaryItem(
                t.getId(),
                t.getStudent().getStudentCode(),
                t.getStudent().getUser().getFullName(),
                t.getSeatNumber(),
                t.getStatus().name(),
                t.getStatus().getDisplayName(),
                t.getStatus().isTerminalLocked(),
                t.getStudent().isNoFaceBypassAllowed(),
                t.getStudent().getIdCardNumber()
        );
    }
}
