package com.exam.service;

import com.exam.config.AppProperties;
import com.exam.model.FaceProfile;
import com.exam.model.Student;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FaceMatchingService {

    public enum MatchDecision {
        GREEN,
        YELLOW,
        RED,
        ERROR
    }

    public record MatchOutcome(
            MatchDecision decision,
            String reasonCode,
            String message,
            Double similarity,
            Double livenessScore,
            Double qualityScore,
            double thresholdGreen,
            double thresholdYellow,
            int latencyMs
    ) {
    }

    private final FaceProfileService faceProfileService;
    private final PythonFaceClient pythonFaceClient;
    private final AppProperties appProperties;

    public FaceMatchingService(FaceProfileService faceProfileService,
                               PythonFaceClient pythonFaceClient,
                               AppProperties appProperties) {
        this.faceProfileService = faceProfileService;
        this.pythonFaceClient = pythonFaceClient;
        this.appProperties = appProperties;
    }

    @Transactional(readOnly = true)
    public MatchOutcome verifyStudentFace(Student student, byte[] liveImageBytes, String filename, int currentRetryCount) {
        double tGreen = appProperties.getFaceMatch().getThresholdGreen();
        double tYellow = appProperties.getFaceMatch().getThresholdYellow();

        FaceProfile profile = faceProfileService.getActiveApprovedProfile(student.getId()).orElse(null);
        if (profile == null) {
            return new MatchOutcome(MatchDecision.ERROR, "NO_APPROVED_PROFILE",
                    "Sinh viên chưa có ảnh thẻ được duyệt.", null, null, null, tGreen, tYellow, 0);
        }
        if (profile.getEmbeddingEncrypted() == null || profile.getEmbeddingIv() == null) {
            return new MatchOutcome(MatchDecision.ERROR, "NO_EMBEDDING",
                    "Ảnh thẻ đã duyệt nhưng chưa trích xuất đặc trưng khuôn mặt.", null, null, null, tGreen, tYellow, 0);
        }
        if (liveImageBytes == null || liveImageBytes.length == 0) {
            return new MatchOutcome(MatchDecision.ERROR, "EMPTY_IMAGE",
                    "Ảnh camera rỗng.", null, null, null, tGreen, tYellow, 0);
        }

        double[] referenceEmbedding = faceProfileService.decryptEmbedding(profile);
        PythonFaceClient.VerifyMetricsResult metrics = pythonFaceClient.verifyFace(liveImageBytes, filename, referenceEmbedding);
        return decide(metrics, currentRetryCount);
    }

    public MatchOutcome decide(PythonFaceClient.VerifyMetricsResult metrics, int currentRetryCount) {
        double tGreen = appProperties.getFaceMatch().getThresholdGreen();
        double tYellow = appProperties.getFaceMatch().getThresholdYellow();
        double tLive = appProperties.getFaceMatch().getThresholdLiveness();

        if (!metrics.serviceUsed()) {
            return new MatchOutcome(MatchDecision.ERROR, "AI_SERVICE_UNAVAILABLE",
                    metrics.errorMessage(), null, null, null, tGreen, tYellow, 0);
        }
        if (metrics.faceCount() == 0) {
            return new MatchOutcome(MatchDecision.ERROR, "NO_FACE",
                    "Không thấy khuôn mặt trong ảnh chụp. Vui lòng chụp lại.",
                    null, metrics.livenessScore(), metrics.qualityScore(), tGreen, tYellow, metrics.latencyMs());
        }
        if (metrics.faceCount() > 1) {
            return new MatchOutcome(MatchDecision.ERROR, "MULTI_FACE",
                    "Phát hiện nhiều hơn 1 khuôn mặt trước camera.",
                    null, metrics.livenessScore(), metrics.qualityScore(), tGreen, tYellow, metrics.latencyMs());
        }
        if (appProperties.getFaceMatch().isRequireLiveness() && metrics.livenessScore() == null) {
            return new MatchOutcome(MatchDecision.ERROR, "LIVENESS_MODEL_NOT_READY",
                    "Chính sách đang bật bắt buộc chống giả mạo nhưng mô hình anti-spoof chưa được nạp.",
                    metrics.similarity(), null, metrics.qualityScore(), tGreen, tYellow, metrics.latencyMs());
        }
        if (metrics.livenessScore() != null && metrics.livenessScore() < tLive) {
            return new MatchOutcome(MatchDecision.RED, "SPOOF_SUSPECTED",
                    "Nghi ngờ giả mạo khuôn mặt (liveness thấp). Yêu cầu giám thị đối chiếu giấy tờ.",
                    metrics.similarity(), metrics.livenessScore(), metrics.qualityScore(), tGreen, tYellow, metrics.latencyMs());
        }
        if (metrics.similarity() == null) {
            return new MatchOutcome(MatchDecision.ERROR, "INVALID_METRICS",
                    "Không nhận được điểm tương đồng hợp lệ.",
                    null, metrics.livenessScore(), metrics.qualityScore(), tGreen, tYellow, metrics.latencyMs());
        }

        double sim = metrics.similarity();
        if (sim >= tGreen) {
            return new MatchOutcome(MatchDecision.GREEN, "MATCH_OK",
                    "Xác thực khuôn mặt đạt (Xanh).",
                    sim, metrics.livenessScore(), metrics.qualityScore(), tGreen, tYellow, metrics.latencyMs());
        }
        if (sim >= tYellow) {
            if (currentRetryCount == 0) {
                return new MatchOutcome(MatchDecision.YELLOW, "RETRY_ONCE",
                        "Độ tương đồng ở vùng nghi ngờ (Vàng). Cho phép thử lại 1 lần.",
                        sim, metrics.livenessScore(), metrics.qualityScore(), tGreen, tYellow, metrics.latencyMs());
            }
            return new MatchOutcome(MatchDecision.RED, "RETRY_FAILED",
                    "Thử lại lần 2 vẫn không đạt ngưỡng Xanh. Chuyển ca Đỏ.",
                    sim, metrics.livenessScore(), metrics.qualityScore(), tGreen, tYellow, metrics.latencyMs());
        }
        return new MatchOutcome(MatchDecision.RED, "LOW_SIMILARITY",
                "Độ tương đồng thấp (Đỏ). Yêu cầu giám thị đối chiếu giấy tờ.",
                sim, metrics.livenessScore(), metrics.qualityScore(), tGreen, tYellow, metrics.latencyMs());
    }
}
