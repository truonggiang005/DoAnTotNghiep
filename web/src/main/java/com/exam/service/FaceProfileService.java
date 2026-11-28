package com.exam.service;

import com.exam.config.AppProperties;
import com.exam.model.*;
import com.exam.repository.FaceConsentRepository;
import com.exam.repository.FaceProfileRepository;
import com.exam.repository.StudentRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class FaceProfileService {

    private static final long MAX_PHOTO_BYTES = 5L * 1024 * 1024;
    private static final int MIN_IMAGE_DIM = 240;

    public record DecryptedPhoto(byte[] bytes, String contentType) {
    }

    private final FaceConsentRepository faceConsentRepository;
    private final FaceProfileRepository faceProfileRepository;
    private final StudentRepository studentRepository;
    private final FaceCryptoService faceCryptoService;
    private final PythonFaceClient pythonFaceClient;
    private final NotificationService notificationService;
    private final AuditLogService auditLogService;
    private final AppProperties appProperties;
    private final ObjectMapper objectMapper;

    public FaceProfileService(FaceConsentRepository faceConsentRepository,
                              FaceProfileRepository faceProfileRepository,
                              StudentRepository studentRepository,
                              FaceCryptoService faceCryptoService,
                              PythonFaceClient pythonFaceClient,
                              NotificationService notificationService,
                              AuditLogService auditLogService,
                              AppProperties appProperties,
                              ObjectMapper objectMapper) {
        this.faceConsentRepository = faceConsentRepository;
        this.faceProfileRepository = faceProfileRepository;
        this.studentRepository = studentRepository;
        this.faceCryptoService = faceCryptoService;
        this.pythonFaceClient = pythonFaceClient;
        this.notificationService = notificationService;
        this.auditLogService = auditLogService;
        this.appProperties = appProperties;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public Student getStudentByUsernameOrThrow(String username) {
        return studentRepository.findByUserUsernameIgnoreCase(username)
                .orElseThrow(() -> new IllegalStateException("Tài khoản chưa gắn hồ sơ sinh viên: " + username));
    }

    @Transactional(readOnly = true)
    public Student getStudentByIdOrThrow(Long studentId) {
        return studentRepository.findById(studentId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy sinh viên #" + studentId));
    }

    @Transactional(readOnly = true)
    public Optional<FaceConsent> getActiveConsent(Long studentId) {
        return faceConsentRepository.findTopByStudentIdOrderByAgreedAtDesc(studentId)
                .filter(FaceConsent::isCurrentlyActive);
    }

    @Transactional(readOnly = true)
    public Optional<FaceConsent> getLatestConsent(Long studentId) {
        return faceConsentRepository.findTopByStudentIdOrderByAgreedAtDesc(studentId);
    }

    @Transactional
    public FaceConsent grantConsent(Student student, int retentionDays, HttpServletRequest request) {
        int maxDays = appProperties.getPrivacy().getMaxRetentionDays();
        if (retentionDays <= 0 || retentionDays > maxDays) {
            throw new IllegalArgumentException("Thời hạn lưu giữ phải từ 1 đến " + maxDays + " ngày.");
        }

        Instant now = Instant.now();
        List<FaceConsent> existingActive = faceConsentRepository.findByStudentIdAndAgreedTrueAndRevokedAtIsNull(student.getId());
        for (FaceConsent c : existingActive) {
            c.setRevokedAt(now);
        }
        if (!existingActive.isEmpty()) {
            faceConsentRepository.saveAll(existingActive);
        }

        FaceConsent consent = new FaceConsent();
        consent.setStudent(student);
        consent.setConsentVersion(appProperties.getPrivacy().getConsentVersion());
        consent.setAgreed(true);
        consent.setAgreedAt(now);
        consent.setRetentionExpiresAt(now.plus(retentionDays, ChronoUnit.DAYS));
        consent.setIpAddress(extractIp(request));
        FaceConsent saved = faceConsentRepository.save(consent);

        auditLogService.record(student.getUser(), student.getUser().getUsername(),
                "FACE_CONSENT_AGREED", "STUDENT", String.valueOf(student.getId()),
                "Đồng ý dùng dữ liệu khuôn mặt (phiên bản " + saved.getConsentVersion()
                        + ", hạn lưu " + retentionDays + " ngày)", request);
        return saved;
    }

    @Transactional
    public void revokeConsent(Student student, HttpServletRequest request) {
        Instant now = Instant.now();
        List<FaceConsent> activeList = faceConsentRepository.findByStudentIdAndAgreedTrueAndRevokedAtIsNull(student.getId());
        for (FaceConsent c : activeList) {
            c.setRevokedAt(now);
        }
        if (!activeList.isEmpty()) {
            faceConsentRepository.saveAll(activeList);
        }

        List<FaceProfile> profiles = faceProfileRepository.findByStudentIdOrderByCreatedAtDesc(student.getId());
        for (FaceProfile profile : profiles) {
            purgeProfileData(profile);
        }
        if (!profiles.isEmpty()) {
            faceProfileRepository.saveAll(profiles);
        }

        auditLogService.record(student.getUser(), student.getUser().getUsername(),
                "FACE_CONSENT_REVOKED", "STUDENT", String.valueOf(student.getId()),
                "Rút lại đồng ý và xóa toàn bộ dữ liệu khuôn mặt của sinh viên " + student.getStudentCode(), request);
    }

    @Transactional
    public FaceProfile uploadStudentPhoto(Student student, MultipartFile file, HttpServletRequest request) {
        FaceConsent consent = getActiveConsent(student.getId()).orElse(null);
        if (consent == null) {
            auditLogService.record(student.getUser(), student.getUser().getUsername(),
                    "PHOTO_UPLOAD_BLOCKED_NO_CONSENT", "STUDENT", String.valueOf(student.getId()),
                    "Từ chối tải ảnh do chưa có đồng ý hợp lệ", request);
            throw new IllegalArgumentException("Bạn cần xác nhận đồng ý sử dụng dữ liệu khuôn mặt trước khi tải ảnh thẻ.");
        }

        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Vui lòng chọn file ảnh thẻ (JPG hoặc PNG).");
        }
        if (file.getSize() > MAX_PHOTO_BYTES) {
            throw new IllegalArgumentException("Dung lượng ảnh tối đa là 5MB.");
        }

        byte[] rawBytes;
        try {
            rawBytes = file.getBytes();
        } catch (IOException ex) {
            throw new IllegalArgumentException("Không đọc được dữ liệu ảnh tải lên.", ex);
        }

        BufferedImage decodedImage = decodeValidImage(rawBytes);
        int width = decodedImage.getWidth();
        int height = decodedImage.getHeight();
        if (width < MIN_IMAGE_DIM || height < MIN_IMAGE_DIM) {
            throw new IllegalArgumentException("Kích thước ảnh quá nhỏ (" + width + "x" + height
                    + "). Yêu cầu tối thiểu " + MIN_IMAGE_DIM + "x" + MIN_IMAGE_DIM + " pixel.");
        }

        String contentType = detectSafeContentType(rawBytes);
        PythonFaceClient.PhotoQualityResult quality = pythonFaceClient.checkPhotoQuality(
                rawBytes, file.getOriginalFilename(), width, height);

        if (quality.serviceUsed()) {
            if (quality.faceCount() == 0) {
                throw new IllegalArgumentException("Không phát hiện khuôn mặt rõ ràng trong ảnh thẻ. Vui lòng chọn ảnh chân dung chính diện.");
            }
            if (quality.faceCount() > 1) {
                throw new IllegalArgumentException("Phát hiện " + quality.faceCount() + " khuôn mặt. Ảnh thẻ chỉ được chứa duy nhất 1 khuôn mặt.");
            }
            double minQuality = appProperties.getFaceMatch().getMinPhotoQuality();
            boolean lowAiScore = quality.qualityScore() != null && quality.qualityScore() < minQuality;
            if (lowAiScore || quality.issues().contains("AI_LOW_QUALITY")) {
                String detail = formatQualityIssues(quality.issues());
                auditLogService.record(student.getUser(), student.getUser().getUsername(),
                        "UPLOAD_FACE_PHOTO_REJECTED_QUALITY", "STUDENT", String.valueOf(student.getId()),
                        "Ảnh thẻ không đạt chất lượng (score=" + quality.qualityScore() + ", issues=" + quality.issues() + ")",
                        request);
                throw new IllegalArgumentException("Ảnh thẻ chưa đạt chất lượng (điểm "
                        + quality.qualityScore() + " < " + minQuality + "): " + detail
                        + ". Vui lòng chụp lại ảnh rõ nét, đủ sáng, nhìn thẳng.");
            }
        }

        String filename = student.getStudentCode() + "_" + UUID.randomUUID() + ".enc";
        Path storageDir = ensureStorageDir();
        Path targetPath = storageDir.resolve(filename);
        byte[] encryptedBytes = faceCryptoService.encryptWithEmbeddedIv(rawBytes);
        try {
            Files.write(targetPath, encryptedBytes);
        } catch (IOException ex) {
            throw new IllegalStateException("Không lưu được file ảnh mã hóa trên máy chủ.", ex);
        }

        FaceProfile profile = new FaceProfile();
        profile.setStudent(student);
        profile.setPhotoEncryptedPath(targetPath.toAbsolutePath().toString());
        profile.setPhotoContentType(contentType);
        profile.setKeyVersion(faceCryptoService.getKeyVersion());
        profile.setQualityScore(quality.qualityScore());
        profile.setQualityMetricsJson(quality.metricsJson());
        profile.setApprovalStatus(FaceApprovalStatus.PENDING);
        profile.setActive(false);
        profile.setPurgeAfter(consent.getRetentionExpiresAt());
        FaceProfile saved = faceProfileRepository.save(profile);

        auditLogService.record(student.getUser(), student.getUser().getUsername(),
                "UPLOAD_FACE_PHOTO", "FACE_PROFILE", String.valueOf(saved.getId()),
                "Tải ảnh thẻ mã hóa (" + width + "x" + height + "), chờ duyệt", request);
        return saved;
    }

    @Transactional(readOnly = true)
    public List<FaceProfile> listStudentProfiles(Long studentId) {
        return faceProfileRepository.findByStudentIdOrderByCreatedAtDesc(studentId);
    }

    @Transactional(readOnly = true)
    public Optional<FaceProfile> getActiveApprovedProfile(Long studentId) {
        return faceProfileRepository.findFirstByStudentIdAndIsActiveTrueAndApprovalStatus(
                studentId, FaceApprovalStatus.APPROVED);
    }

    @Transactional(readOnly = true)
    public List<FaceProfile> listProfilesForReview(String statusFilter) {
        if (statusFilter == null || statusFilter.isBlank() || "ALL".equalsIgnoreCase(statusFilter)) {
            return faceProfileRepository.findAllByOrderByCreatedAtDesc();
        }
        try {
            FaceApprovalStatus status = FaceApprovalStatus.valueOf(statusFilter.trim().toUpperCase());
            return faceProfileRepository.findByApprovalStatusOrderByCreatedAtDesc(status);
        } catch (IllegalArgumentException ex) {
            return faceProfileRepository.findByApprovalStatusOrderByCreatedAtDesc(FaceApprovalStatus.PENDING);
        }
    }

    @Transactional(readOnly = true)
    public List<FaceProfile> listApprovedProfilesWithEmbedding() {
        return faceProfileRepository.findByApprovalStatusOrderByCreatedAtDesc(FaceApprovalStatus.APPROVED)
                .stream()
                .filter(p -> p.isActive() && p.getEmbeddingEncrypted() != null)
                .toList();
    }

    @Transactional(readOnly = true)
    public long countPendingProfiles() {
        return faceProfileRepository.countByApprovalStatus(FaceApprovalStatus.PENDING);
    }

    @Transactional
    public void approveProfile(Long profileId, User staff, HttpServletRequest request) {
        FaceProfile profile = faceProfileRepository.findById(profileId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy hồ sơ ảnh #" + profileId));
        if (profile.getApprovalStatus() == FaceApprovalStatus.EXPIRED || profile.getPhotoEncryptedPath() == null) {
            throw new IllegalArgumentException("Hồ sơ ảnh đã hết hạn hoặc bị xóa, không thể duyệt.");
        }
        if (getActiveConsent(profile.getStudent().getId()).isEmpty()) {
            throw new IllegalArgumentException("Sinh viên không còn đồng ý hiệu lực, không thể duyệt ảnh.");
        }

        // Trích xuất & mã hóa vector đặc trưng nếu dịch vụ Python AI sẵn sàng
        DecryptedPhoto photo = decryptProfileFile(profile);
        PythonFaceClient.ExtractResult extracted = pythonFaceClient.extractEmbedding(
                photo.bytes(), profile.getStudent().getStudentCode() + ".jpg");
        if (extracted.serviceUsed()) {
            if (extracted.faceCount() != 1 || extracted.embedding() == null) {
                throw new IllegalArgumentException("Không trích xuất được đúng 1 khuôn mặt từ ảnh thẻ (phát hiện: "
                        + extracted.faceCount() + "). Vui lòng từ chối để sinh viên tải ảnh rõ hơn.");
            }
            storeEncryptedEmbedding(profile, extracted.embedding(), extracted.modelVersion());
        } else if (profile.getModelVersion() == null) {
            profile.setModelVersion("PENDING_EXTRACTION");
        }

        List<FaceProfile> allStudentProfiles = faceProfileRepository.findByStudentIdOrderByCreatedAtDesc(profile.getStudent().getId());
        for (FaceProfile other : allStudentProfiles) {
            if (!other.getId().equals(profileId) && other.isActive()) {
                other.setActive(false);
                faceProfileRepository.save(other);
            }
        }

        profile.setApprovalStatus(FaceApprovalStatus.APPROVED);
        profile.setActive(true);
        profile.setReviewedBy(staff);
        profile.setReviewedAt(Instant.now());
        profile.setRejectReason(null);
        faceProfileRepository.save(profile);

        notificationService.notifyUser(
                profile.getStudent().getUser(),
                "Ảnh thẻ khuôn mặt đã được duyệt",
                "Ảnh thẻ của sinh viên " + profile.getStudent().getStudentCode()
                        + " đã được cán bộ khảo thí phê duyệt và sẵn sàng cho xác thực tại phòng thi."
        );

        auditLogService.record(staff, staff.getUsername(),
                "APPROVE_FACE_PHOTO", "FACE_PROFILE", String.valueOf(profileId),
                "Duyệt ảnh thẻ cho sinh viên " + profile.getStudent().getStudentCode()
                        + (extracted.serviceUsed() ? " (đã trích xuất & mã hóa embedding)" : " (chưa trích xuất embedding do AI offline)"),
                request);
    }

    @Transactional
    public void extractEmbeddingForApprovedProfile(Long profileId, User staff, HttpServletRequest request) {
        FaceProfile profile = faceProfileRepository.findById(profileId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy hồ sơ ảnh #" + profileId));
        if (profile.getApprovalStatus() != FaceApprovalStatus.APPROVED) {
            throw new IllegalArgumentException("Chỉ trích xuất đặc trưng cho ảnh đã duyệt.");
        }
        DecryptedPhoto photo = decryptProfileFile(profile);
        PythonFaceClient.ExtractResult extracted = pythonFaceClient.extractEmbedding(
                photo.bytes(), profile.getStudent().getStudentCode() + ".jpg");
        if (!extracted.serviceUsed()) {
            throw new IllegalArgumentException("Dịch vụ Python AI chưa kết nối, không thể trích xuất embedding.");
        }
        if (extracted.faceCount() != 1 || extracted.embedding() == null) {
            throw new IllegalArgumentException("Không phát hiện đúng 1 khuôn mặt trong ảnh (face_count=" + extracted.faceCount() + ").");
        }
        storeEncryptedEmbedding(profile, extracted.embedding(), extracted.modelVersion());
        faceProfileRepository.save(profile);

        auditLogService.record(staff, staff.getUsername(),
                "EXTRACT_FACE_EMBEDDING", "FACE_PROFILE", String.valueOf(profileId),
                "Trích xuất & mã hóa embedding (" + extracted.modelVersion() + ")", request);
    }

    @Transactional(readOnly = true)
    public double[] decryptEmbedding(FaceProfile profile) {
        if (profile.getEmbeddingEncrypted() == null || profile.getEmbeddingIv() == null) {
            throw new IllegalStateException("Hồ sơ ảnh chưa có vector đặc trưng khuôn mặt.");
        }
        try {
            byte[] plain = faceCryptoService.decryptSeparateIv(profile.getEmbeddingEncrypted(), profile.getEmbeddingIv());
            return objectMapper.readValue(plain, double[].class);
        } catch (IOException ex) {
            throw new IllegalStateException("Không giải mã được vector đặc trưng khuôn mặt.", ex);
        }
    }

    @Transactional
    public void rejectProfile(Long profileId, String reason, User staff, HttpServletRequest request) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Vui lòng nhập lý do từ chối ảnh thẻ.");
        }
        FaceProfile profile = faceProfileRepository.findById(profileId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy hồ sơ ảnh #" + profileId));
        if (profile.getApprovalStatus() == FaceApprovalStatus.EXPIRED) {
            throw new IllegalArgumentException("Hồ sơ ảnh đã bị xóa/hết hạn.");
        }

        profile.setApprovalStatus(FaceApprovalStatus.REJECTED);
        profile.setActive(false);
        profile.setReviewedBy(staff);
        profile.setReviewedAt(Instant.now());
        profile.setRejectReason(reason.trim());
        faceProfileRepository.save(profile);

        notificationService.notifyUser(
                profile.getStudent().getUser(),
                "Ảnh thẻ khuôn mặt bị từ chối",
                "Ảnh thẻ của bạn bị từ chối với lý do: " + reason.trim() + ". Vui lòng tải lại ảnh rõ nét."
        );

        auditLogService.record(staff, staff.getUsername(),
                "REJECT_FACE_PHOTO", "FACE_PROFILE", String.valueOf(profileId),
                "Từ chối ảnh thẻ SV " + profile.getStudent().getStudentCode() + ": " + reason.trim(), request);
    }

    @Transactional
    public int purgeExpiredProfiles(User actor, HttpServletRequest request) {
        List<FaceProfile> expired = faceProfileRepository.findByApprovalStatusNotAndPurgeAfterBefore(
                FaceApprovalStatus.EXPIRED, Instant.now());
        for (FaceProfile profile : expired) {
            purgeProfileData(profile);
        }
        if (!expired.isEmpty()) {
            faceProfileRepository.saveAll(expired);
            String actorName = actor == null ? "SYSTEM" : actor.getUsername();
            auditLogService.record(actor, actorName, "PURGE_EXPIRED_FACE_DATA", "FACE_PROFILE", null,
                    "Đã xóa " + expired.size() + " hồ sơ khuôn mặt quá hạn lưu trữ", request);
        }
        return expired.size();
    }

    @Transactional(readOnly = true)
    public DecryptedPhoto readDecryptedPhotoForStudent(Long profileId, Student owner) {
        FaceProfile profile = faceProfileRepository.findById(profileId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy ảnh #" + profileId));
        if (!profile.getStudent().getId().equals(owner.getId())) {
            throw new SecurityException("Bạn không có quyền xem ảnh của sinh viên khác.");
        }
        return decryptProfileFile(profile);
    }

    @Transactional(readOnly = true)
    public DecryptedPhoto readDecryptedPhotoForStaff(Long profileId) {
        FaceProfile profile = faceProfileRepository.findById(profileId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy ảnh #" + profileId));
        return decryptProfileFile(profile);
    }

    private void storeEncryptedEmbedding(FaceProfile profile, double[] embedding, String modelVersion) {
        try {
            byte[] jsonBytes = objectMapper.writeValueAsBytes(embedding);
            FaceCryptoService.EncryptedData enc = faceCryptoService.encryptSeparateIv(jsonBytes);
            profile.setEmbeddingEncrypted(enc.cipherText());
            profile.setEmbeddingIv(enc.iv());
            profile.setKeyVersion(enc.keyVersion());
            profile.setModelVersion(modelVersion);
        } catch (IOException ex) {
            throw new IllegalStateException("Không thể tuần tự hóa vector khuôn mặt.", ex);
        }
    }

    private DecryptedPhoto decryptProfileFile(FaceProfile profile) {
        if (profile.getPhotoEncryptedPath() == null || profile.getApprovalStatus() == FaceApprovalStatus.EXPIRED) {
            throw new IllegalArgumentException("Ảnh đã bị xóa hoặc hết hạn.");
        }
        try {
            byte[] encrypted = Files.readAllBytes(Paths.get(profile.getPhotoEncryptedPath()));
            byte[] plain = faceCryptoService.decryptWithEmbeddedIv(encrypted);
            String contentType = profile.getPhotoContentType() != null ? profile.getPhotoContentType() : "image/jpeg";
            return new DecryptedPhoto(plain, contentType);
        } catch (IOException ex) {
            throw new IllegalStateException("Không đọc được file ảnh mã hóa.", ex);
        }
    }

    private void purgeProfileData(FaceProfile profile) {
        if (profile.getPhotoEncryptedPath() != null) {
            try {
                Files.deleteIfExists(Paths.get(profile.getPhotoEncryptedPath()));
            } catch (IOException ignored) {
                // Tiếp tục vô hiệu hóa bản ghi DB ngay cả khi file đã mất
            }
            profile.setPhotoEncryptedPath(null);
        }
        profile.setEmbeddingEncrypted(null);
        profile.setEmbeddingIv(null);
        profile.setActive(false);
        profile.setApprovalStatus(FaceApprovalStatus.EXPIRED);
    }

    private Path ensureStorageDir() {
        Path dir = Paths.get(appProperties.getStorage().getFaceDir());
        try {
            Files.createDirectories(dir);
            return dir;
        } catch (IOException ex) {
            throw new IllegalStateException("Không thể tạo thư mục lưu trữ ảnh mã hóa: " + dir, ex);
        }
    }

    private BufferedImage decodeValidImage(byte[] rawBytes) {
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(rawBytes));
            if (image == null) {
                throw new IllegalArgumentException("File tải lên không phải ảnh JPG/PNG hợp lệ.");
            }
            return image;
        } catch (IOException ex) {
            throw new IllegalArgumentException("Không đọc được định dạng ảnh hợp lệ.", ex);
        }
    }

    private String detectSafeContentType(byte[] bytes) {
        if (bytes.length >= 4
                && (bytes[0] & 0xFF) == 0x89 && bytes[1] == 0x50
                && bytes[2] == 0x4E && bytes[3] == 0x47) {
            return "image/png";
        }
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8
                && (bytes[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        throw new IllegalArgumentException("Chỉ hỗ trợ định dạng ảnh JPEG hoặc PNG.");
    }

    private String formatQualityIssues(List<String> issues) {
        if (issues == null || issues.isEmpty()) {
            return "chất lượng tổng thể thấp";
        }
        return issues.stream()
                .map(code -> switch (code) {
                    case "BLURRY_IMAGE" -> "ảnh bị mờ";
                    case "TOO_DARK" -> "ảnh thiếu sáng";
                    case "TOO_BRIGHT" -> "ảnh bị chói sáng";
                    case "HEAD_TILTED" -> "khuôn mặt bị nghiêng";
                    case "LOW_RESOLUTION" -> "độ phân giải thấp";
                    case "AI_LOW_QUALITY" -> "mô hình AI đánh giá chưa đạt";
                    default -> code;
                })
                .collect(java.util.stream.Collectors.joining(", "));
    }

    private String extractIp(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
