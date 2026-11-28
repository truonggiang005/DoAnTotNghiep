package com.exam.service;

import com.exam.config.AppProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

import java.util.Collections;
import java.util.List;
import java.util.Map;

@Service
public class PythonFaceClient {

    public record FaceHealthStatus(
            boolean reachable,
            String status,
            String message,
            boolean antiSpoofLoaded,
            boolean imageQualityLoaded
    ) {
    }

    public record PhotoQualityResult(
            boolean serviceUsed,
            int faceCount,
            Double qualityScore,
            int width,
            int height,
            List<String> issues,
            String metricsJson
    ) {
    }

    public record ExtractResult(
            boolean serviceUsed,
            int faceCount,
            double[] embedding,
            String modelVersion,
            int latencyMs,
            String errorMessage
    ) {
    }

    public record VerifyMetricsResult(
            boolean serviceUsed,
            int faceCount,
            Double similarity,
            Double livenessScore,
            Double qualityScore,
            List<String> issues,
            String modelVersion,
            int latencyMs,
            String errorMessage
    ) {
    }

    private final RestClient restClient;
    private final AppProperties appProperties;
    private final ObjectMapper objectMapper;

    public PythonFaceClient(AppProperties appProperties, ObjectMapper objectMapper) {
        this.appProperties = appProperties;
        this.objectMapper = objectMapper;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(appProperties.getFace().getTimeoutMs());
        factory.setReadTimeout(appProperties.getFace().getTimeoutMs());
        this.restClient = RestClient.builder()
                .baseUrl(appProperties.getFace().getBaseUrl())
                .requestFactory(factory)
                .build();
    }

    @SuppressWarnings("unchecked")
    public FaceHealthStatus checkHealth() {
        try {
            Map<String, Object> body = restClient.get()
                    .uri("/health")
                    .header("X-Internal-Token", appProperties.getFace().getInternalToken())
                    .retrieve()
                    .body(Map.class);
            String status = body == null ? "UNKNOWN" : String.valueOf(body.getOrDefault("status", "UNKNOWN"));
            boolean antiSpoof = false;
            boolean imageQuality = false;
            if (body != null && body.get("models_loaded") instanceof Map<?, ?> models) {
                antiSpoof = Boolean.TRUE.equals(models.get("anti_spoof"));
                imageQuality = Boolean.TRUE.equals(models.get("image_quality"));
            }
            return new FaceHealthStatus("UP".equalsIgnoreCase(status), status,
                    "Kết nối dịch vụ Python FastAPI thành công", antiSpoof, imageQuality);
        } catch (Exception ex) {
            return new FaceHealthStatus(false, "DOWN",
                    "Chưa kết nối được tới dịch vụ Python (" + ex.getClass().getSimpleName() + ")",
                    false, false);
        }
    }

    public PhotoQualityResult checkPhotoQuality(byte[] imageBytes, String filename, int fallbackWidth, int fallbackHeight) {
        try {
            Map<String, Object> body = postMultipart("/face/quality", imageBytes, filename, null);
            if (body == null) {
                return fallbackQuality(fallbackWidth, fallbackHeight, "Phản hồi rỗng từ dịch vụ Python");
            }
            int faceCount = toInt(body.get("face_count"), 0);
            Double score = toDouble(body.get("quality_score"));
            int width = toInt(body.get("width"), fallbackWidth);
            int height = toInt(body.get("height"), fallbackHeight);
            List<String> issues = toStringList(body.get("issues"));
            String json = objectMapper.writeValueAsString(body);
            return new PhotoQualityResult(true, faceCount, score, width, height, issues, json);
        } catch (Exception ex) {
            return fallbackQuality(fallbackWidth, fallbackHeight,
                    "Dịch vụ Python AI chưa kết nối (" + ex.getClass().getSimpleName() + ")");
        }
    }

    public ExtractResult extractEmbedding(byte[] imageBytes, String filename) {
        try {
            Map<String, Object> body = postMultipart("/face/extract", imageBytes, filename, null);
            if (body == null) {
                return new ExtractResult(false, -1, null, null, 0, "Phản hồi rỗng từ dịch vụ Python");
            }
            int faceCount = toInt(body.get("face_count"), 0);
            String modelVersion = body.get("model_version") == null ? null : String.valueOf(body.get("model_version"));
            int latencyMs = toInt(body.get("latency_ms"), 0);
            double[] embedding = toDoubleArray(body.get("embedding"));
            return new ExtractResult(true, faceCount, embedding, modelVersion, latencyMs, null);
        } catch (Exception ex) {
            return new ExtractResult(false, -1, null, null, 0,
                    "Dịch vụ Python AI chưa kết nối (" + ex.getClass().getSimpleName() + ")");
        }
    }

    public VerifyMetricsResult verifyFace(byte[] liveImageBytes, String filename, double[] referenceEmbedding) {
        try {
            String refJson = objectMapper.writeValueAsString(referenceEmbedding);
            Map<String, Object> body = postMultipart(
                    "/face/verify",
                    liveImageBytes,
                    filename,
                    Map.of("reference_embedding", refJson)
            );
            if (body == null) {
                return new VerifyMetricsResult(false, -1, null, null, null,
                        Collections.emptyList(), null, 0, "Phản hồi rỗng từ dịch vụ Python");
            }
            int faceCount = toInt(body.get("face_count"), 0);
            Double similarity = toDouble(body.get("similarity"));
            Double livenessScore = toDouble(body.get("liveness_score"));
            Double qualityScore = toDouble(body.get("quality_score"));
            List<String> issues = toStringList(body.get("issues"));
            String modelVersion = body.get("model_version") == null ? null : String.valueOf(body.get("model_version"));
            int latencyMs = toInt(body.get("latency_ms"), 0);
        return new VerifyMetricsResult(true, faceCount, similarity, livenessScore, qualityScore,
                issues, modelVersion, latencyMs, null);
        } catch (Exception ex) {
            return new VerifyMetricsResult(false, -1, null, null, null,
                    Collections.emptyList(), null, 0,
                    "Dịch vụ Python AI chưa kết nối (" + ex.getClass().getSimpleName() + ")");
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> solveSchedule(Map<String, Object> payload) {
        try {
            Map<String, Object> response = restClient.post()
                    .uri("/schedule/solve")
                    .header("X-Internal-Token", appProperties.getFace().getInternalToken())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .body(Map.class);
            if (response == null) {
                throw new IllegalStateException("Dịch vụ OR-Tools trả về phản hồi rỗng.");
            }
            return response;
        } catch (Exception ex) {
            throw new IllegalStateException("Không gọi được dịch vụ tối ưu OR-Tools (" + ex.getMessage() + ")", ex);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> postMultipart(String uri, byte[] imageBytes, String filename, Map<String, String> extraFields) {
        LinkedMultiValueMap<String, Object> parts = new LinkedMultiValueMap<>();
        HttpHeaders partHeaders = new HttpHeaders();
        partHeaders.setContentType(MediaType.APPLICATION_OCTET_STREAM);
        ByteArrayResource resource = new ByteArrayResource(imageBytes) {
            @Override
            public String getFilename() {
                return filename == null ? "photo.jpg" : filename;
            }
        };
        parts.add("file", new HttpEntity<>(resource, partHeaders));
        if (extraFields != null) {
            extraFields.forEach(parts::add);
        }

        return restClient.post()
                .uri(uri)
                .header("X-Internal-Token", appProperties.getFace().getInternalToken())
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(parts)
                .retrieve()
                .body(Map.class);
    }

    private PhotoQualityResult fallbackQuality(int width, int height, String note) {
        try {
            String json = objectMapper.writeValueAsString(Map.of(
                    "source", "JAVA_BASIC_FALLBACK",
                    "width", width,
                    "height", height,
                    "note", note
            ));
            return new PhotoQualityResult(false, -1, null, width, height, List.of(note), json);
        } catch (Exception ex) {
            return new PhotoQualityResult(false, -1, null, width, height, List.of(note), "{}");
        }
    }

    private List<String> toStringList(Object val) {
        if (val instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return Collections.emptyList();
    }

    private double[] toDoubleArray(Object val) {
        if (!(val instanceof List<?> list) || list.isEmpty()) {
            return null;
        }
        double[] arr = new double[list.size()];
        for (int i = 0; i < list.size(); i++) {
            arr[i] = ((Number) list.get(i)).doubleValue();
        }
        return arr;
    }

    private int toInt(Object val, int defaultValue) {
        if (val instanceof Number num) {
            return num.intValue();
        }
        return defaultValue;
    }

    private Double toDouble(Object val) {
        if (val instanceof Number num) {
            return num.doubleValue();
        }
        return null;
    }
}
