"""
face.py: Chỉ tính toán và trả về các số đo hình ảnh / khuôn mặt.
Không chứa luật quyết định Xanh/Vàng/Đỏ và không kết nối trực tiếp cơ sở dữ liệu.

Mô hình sử dụng:
- Phát hiện mặt: OpenCV Zoo YuNet (face_detection_yunet_2023mar.onnx, MIT)
- So khớp 1:1: OpenCV Zoo SFace (face_recognition_sface_2021dec.onnx, Apache-2.0)
- Chống giả mạo (B8): MobileNetV3-Small fine-tune -> face/models/anti_spoof_mobilenetv3.pt
- Chất lượng ảnh (B9): MobileNetV3-Small fine-tune -> face/models/quality_mobilenetv3.pt
"""

import math
import platform
import threading
import time
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

import cv2
import numpy as np
import torch
import torch.nn as nn
from torchvision.models import MobileNet_V3_Small_Weights, mobilenet_v3_small

MODELS_DIR = Path(__file__).resolve().parent / "models"
YUNET_PATH = MODELS_DIR / "face_detection_yunet_2023mar.onnx"
SFACE_PATH = MODELS_DIR / "face_recognition_sface_2021dec.onnx"
ANTI_SPOOF_PATH = MODELS_DIR / "anti_spoof_mobilenetv3.pt"
QUALITY_MODEL_PATH = MODELS_DIR / "quality_mobilenetv3.pt"

YUNET_URL = "https://github.com/opencv/opencv_zoo/raw/main/models/face_detection_yunet/face_detection_yunet_2023mar.onnx"
SFACE_URL = "https://github.com/opencv/opencv_zoo/raw/main/models/face_recognition_sface/face_recognition_sface_2021dec.onnx"

MATCHER_MODEL_VERSION = "opencv-zoo-sface-2021dec-apache2"
ANTI_SPOOF_MODEL_VERSION = "mobilenetv3-small-antispoof-b8"
QUALITY_MODEL_VERSION = "mobilenetv3-small-quality-b9"
EMBEDDING_DIM = 128
MOBILENET_INPUT_SIZE = 224
ANTI_SPOOF_CROP_MARGIN = 1.4
QUALITY_CROP_MARGIN = 1.3

_IMAGENET_MEAN = np.array([0.485, 0.456, 0.406], dtype=np.float32)
_IMAGENET_STD = np.array([0.229, 0.224, 0.225], dtype=np.float32)

_LOCK = threading.Lock()
_YUNET_DETECTOR = None
_SFACE_RECOGNIZER = None
_ANTI_SPOOF_MODEL = None
_ANTI_SPOOF_META: dict | None = None
_QUALITY_MODEL = None
_QUALITY_META: dict | None = None


def build_binary_mobilenet_v3(pretrained: bool = False) -> nn.Module:
    """Khởi tạo mạng nhỏ MobileNetV3-Small phân loại nhị phân (1 logit)."""
    weights = MobileNet_V3_Small_Weights.DEFAULT if pretrained else None
    model = mobilenet_v3_small(weights=weights)
    in_features = model.classifier[-1].in_features
    model.classifier[-1] = nn.Linear(in_features, 1)
    return model


def crop_face_with_margin(image_bgr: np.ndarray, face_box: np.ndarray | None, margin: float = ANTI_SPOOF_CROP_MARGIN) -> np.ndarray:
    """Cắt vùng mặt mở rộng theo hệ số margin để giữ ngữ cảnh xung quanh khuôn mặt."""
    h, w = image_bgr.shape[:2]
    if face_box is None:
        return image_bgr
    x, y, bw, bh = float(face_box[0]), float(face_box[1]), float(face_box[2]), float(face_box[3])
    cx = x + bw / 2.0
    cy = y + bh / 2.0
    side = max(bw, bh) * margin
    x1 = max(0, int(round(cx - side / 2.0)))
    y1 = max(0, int(round(cy - side / 2.0)))
    x2 = min(w, int(round(cx + side / 2.0)))
    y2 = min(h, int(round(cy + side / 2.0)))
    if x2 <= x1 + 10 or y2 <= y1 + 10:
        return image_bgr
    return image_bgr[y1:y2, x1:x2]


def preprocess_bgr_for_mobilenet(crop_bgr: np.ndarray, size: int = MOBILENET_INPUT_SIZE) -> torch.Tensor:
    rgb = cv2.cvtColor(crop_bgr, cv2.COLOR_BGR2RGB)
    resized = cv2.resize(rgb, (size, size), interpolation=cv2.INTER_AREA)
    arr = resized.astype(np.float32) / 255.0
    arr = (arr - _IMAGENET_MEAN) / _IMAGENET_STD
    chw = np.transpose(arr, (2, 0, 1))
    return torch.from_numpy(chw).unsqueeze(0)


def _ensure_model(path: Path, url: str) -> Path:
    if path.exists() and path.stat().st_size > 10_000:
        return path
    path.parent.mkdir(parents=True, exist_ok=True)
    urllib.request.urlretrieve(url, str(path))
    return path


def _get_models():
    global _YUNET_DETECTOR, _SFACE_RECOGNIZER
    if _YUNET_DETECTOR is None or _SFACE_RECOGNIZER is None:
        _ensure_model(YUNET_PATH, YUNET_URL)
        _ensure_model(SFACE_PATH, SFACE_URL)
        _YUNET_DETECTOR = cv2.FaceDetectorYN.create(
            str(YUNET_PATH),
            "",
            (320, 320),
            score_threshold=0.75,
            nms_threshold=0.3,
            top_k=10,
        )
        _SFACE_RECOGNIZER = cv2.FaceRecognizerSF.create(str(SFACE_PATH), "")
    return _YUNET_DETECTOR, _SFACE_RECOGNIZER


def _load_binary_checkpoint(path: Path, default_version: str):
    if not path.exists() or path.stat().st_size <= 1_000:
        return None, None
    checkpoint = torch.load(str(path), map_location="cpu", weights_only=True)
    model = build_binary_mobilenet_v3(pretrained=False)
    model.load_state_dict(checkpoint["state_dict"])
    model.eval()
    meta = {
        "model_version": checkpoint.get("model_version", default_version),
        "recommended_threshold": checkpoint.get("recommended_threshold", 0.5),
    }
    return model, meta


def _get_anti_spoof_model(path: Path = ANTI_SPOOF_PATH):
    global _ANTI_SPOOF_MODEL, _ANTI_SPOOF_META
    if _ANTI_SPOOF_MODEL is None:
        _ANTI_SPOOF_MODEL, _ANTI_SPOOF_META = _load_binary_checkpoint(path, ANTI_SPOOF_MODEL_VERSION)
    return _ANTI_SPOOF_MODEL, _ANTI_SPOOF_META


def _get_quality_model(path: Path = QUALITY_MODEL_PATH):
    global _QUALITY_MODEL, _QUALITY_META
    if _QUALITY_MODEL is None:
        _QUALITY_MODEL, _QUALITY_META = _load_binary_checkpoint(path, QUALITY_MODEL_VERSION)
    return _QUALITY_MODEL, _QUALITY_META


def reload_anti_spoof_model(path: Path = ANTI_SPOOF_PATH) -> bool:
    """Nạp lại mô hình chống giả mạo sau khi huấn luyện mới."""
    global _ANTI_SPOOF_MODEL, _ANTI_SPOOF_META
    with _LOCK:
        _ANTI_SPOOF_MODEL = None
        _ANTI_SPOOF_META = None
        model, _ = _get_anti_spoof_model(path)
        return model is not None


def reload_quality_model(path: Path = QUALITY_MODEL_PATH) -> bool:
    """Nạp lại mô hình đánh giá chất lượng ảnh sau khi huấn luyện mới."""
    global _QUALITY_MODEL, _QUALITY_META
    with _LOCK:
        _QUALITY_MODEL = None
        _QUALITY_META = None
        model, _ = _get_quality_model(path)
        return model is not None


def _decode_and_resize(image_bytes: bytes, max_side: int = 1024) -> np.ndarray:
    arr = np.frombuffer(image_bytes, dtype=np.uint8)
    image_bgr = cv2.imdecode(arr, cv2.IMREAD_COLOR)
    if image_bgr is None:
        raise ValueError("Không giải mã được dữ liệu ảnh hợp lệ.")
    h, w = image_bgr.shape[:2]
    longest = max(h, w)
    if longest > max_side:
        scale = max_side / float(longest)
        image_bgr = cv2.resize(
            image_bgr,
            (max(1, int(round(w * scale))), max(1, int(round(h * scale)))),
            interpolation=cv2.INTER_AREA,
        )
    return image_bgr


def _detect_faces_locked(image_bgr: np.ndarray):
    detector, recognizer = _get_models()
    h, w = image_bgr.shape[:2]
    detector.setInputSize((w, h))
    _, raw_faces = detector.detect(image_bgr)
    if raw_faces is None or len(raw_faces) == 0:
        return np.empty((0, 15), dtype=np.float32), recognizer
    areas = raw_faces[:, 2] * raw_faces[:, 3]
    order = np.argsort(-areas)
    return raw_faces[order], recognizer


def _predict_binary_prob(model: nn.Module | None, image_bgr: np.ndarray, face_box: np.ndarray | None, margin: float) -> float | None:
    if model is None:
        return None
    crop = crop_face_with_margin(image_bgr, face_box, margin=margin)
    tensor = preprocess_bgr_for_mobilenet(crop)
    with torch.no_grad():
        logit = model(tensor).squeeze()
        prob = float(torch.sigmoid(logit).item())
    return round(prob, 6)


def _l2_normalize(vec: np.ndarray) -> np.ndarray:
    flat = vec.astype(np.float32).reshape(-1)
    norm = float(np.linalg.norm(flat))
    if norm <= 1e-12:
        raise ValueError("Vector đặc trưng có chuẩn bằng 0.")
    return flat / norm


def _compute_quality_metrics_locked(image_bgr: np.ndarray, faces: np.ndarray) -> dict:
    height, width = image_bgr.shape[:2]
    gray = cv2.cvtColor(image_bgr, cv2.COLOR_BGR2GRAY)
    brightness = float(np.mean(gray))
    blur_score = float(cv2.Laplacian(gray, cv2.CV_64F).var())

    face_count = int(len(faces))
    face_area_ratio = 0.0
    eye_tilt_deg = 0.0
    primary_face = faces[0] if face_count > 0 else None

    if primary_face is not None:
        face_area_ratio = float((primary_face[2] * primary_face[3]) / max(1.0, float(width * height)))
        dx = float(primary_face[6] - primary_face[4])
        dy = float(primary_face[7] - primary_face[5])
        if abs(dx) > 1e-3:
            eye_tilt_deg = abs(math.degrees(math.atan2(dy, dx)))

    issues: list[str] = []
    if min(width, height) < 240:
        issues.append("LOW_RESOLUTION")
    if face_count == 0:
        issues.append("NO_FACE_DETECTED")
    elif face_count > 1:
        issues.append("MULTIPLE_FACES")
    if blur_score < 50.0:
        issues.append("BLURRY_IMAGE")
    if brightness < 55.0:
        issues.append("TOO_DARK")
    elif brightness > 215.0:
        issues.append("TOO_BRIGHT")
    if eye_tilt_deg > 15.0:
        issues.append("HEAD_TILTED")

    sharpness_norm = min(1.0, blur_score / 150.0)
    brightness_norm = max(0.0, 1.0 - abs(brightness - 130.0) / 130.0)
    face_bonus = 1.0 if face_count == 1 else 0.0
    heuristic_score = round(0.4 * face_bonus + 0.35 * sharpness_norm + 0.25 * brightness_norm, 4)

    quality_model, quality_meta = _get_quality_model()
    ai_quality_score = _predict_binary_prob(quality_model, image_bgr, primary_face, margin=QUALITY_CROP_MARGIN)

    source = "OPENCV_YUNET_B5"
    final_score = heuristic_score
    if ai_quality_score is not None:
        source = QUALITY_MODEL_VERSION
        final_score = ai_quality_score
        threshold = float(quality_meta.get("recommended_threshold", 0.5)) if quality_meta else 0.5
        if ai_quality_score < threshold:
            issues.append("AI_LOW_QUALITY")

    return {
        "source": source,
        "width": int(width),
        "height": int(height),
        "face_count": face_count,
        "face_area_ratio": round(face_area_ratio, 4),
        "eye_tilt_deg": round(eye_tilt_deg, 2),
        "brightness": round(brightness, 2),
        "blur_score": round(blur_score, 2),
        "heuristic_quality_score": heuristic_score,
        "ai_quality_score": ai_quality_score,
        "quality_score": final_score,
        "issues": issues,
    }


def get_runtime_status() -> dict:
    """Trả về thông tin trạng thái sẵn sàng của dịch vụ đo lường khuôn mặt."""
    yunet_ok = False
    sface_ok = False
    anti_spoof_meta = None
    quality_meta = None
    try:
        with _LOCK:
            d, r = _get_models()
            yunet_ok = d is not None
            sface_ok = r is not None
            anti_model, anti_spoof_meta = _get_anti_spoof_model()
            quality_model, quality_meta = _get_quality_model()
    except Exception:
        anti_model = None
        quality_model = None

    return {
        "status": "UP",
        "service": "exam-face-metrics",
        "python_version": platform.python_version(),
        "matcher_model": MATCHER_MODEL_VERSION,
        "anti_spoof_model": anti_spoof_meta["model_version"] if anti_spoof_meta else None,
        "quality_model": quality_meta["model_version"] if quality_meta else None,
        "models_loaded": {
            "face_detector_yunet": yunet_ok,
            "face_matcher_sface": sface_ok,
            "anti_spoof": anti_model is not None,
            "image_quality": quality_model is not None,
        },
        "timestamp": datetime.now(timezone.utc).isoformat(),
    }


def measure_photo_quality(image_bytes: bytes) -> dict:
    """Đo chất lượng ảnh đầu vào bằng OpenCV/YuNet kết hợp mô hình chất lượng B9 (nếu đã nạp)."""
    image_bgr = _decode_and_resize(image_bytes)
    with _LOCK:
        faces, _ = _detect_faces_locked(image_bgr)
        return _compute_quality_metrics_locked(image_bgr, faces)


def measure_liveness(image_bytes: bytes) -> dict:
    """Đo xác suất ảnh thật (liveness_score) từ mô hình chống giả mạo đã fine-tune."""
    t0 = time.perf_counter()
    image_bgr = _decode_and_resize(image_bytes)
    with _LOCK:
        faces, _ = _detect_faces_locked(image_bgr)
        face_count = int(len(faces))
        anti_model, anti_meta = _get_anti_spoof_model()
        liveness_score = (
            _predict_binary_prob(anti_model, image_bgr, faces[0], margin=ANTI_SPOOF_CROP_MARGIN)
            if face_count == 1 else None
        )

    return {
        "face_count": face_count,
        "liveness_score": liveness_score,
        "model_loaded": anti_model is not None,
        "model_version": anti_meta["model_version"] if anti_meta else None,
        "latency_ms": int((time.perf_counter() - t0) * 1000),
    }


def extract_embedding(image_bytes: bytes) -> dict:
    """Trích xuất vector đặc trưng 128 chiều L2-normalized từ ảnh chứa đúng 1 khuôn mặt."""
    t0 = time.perf_counter()
    image_bgr = _decode_and_resize(image_bytes)
    with _LOCK:
        faces, recognizer = _detect_faces_locked(image_bgr)
        face_count = int(len(faces))
        if face_count != 1:
            return {
                "face_count": face_count,
                "embedding": None,
                "dim": EMBEDDING_DIM,
                "model_version": MATCHER_MODEL_VERSION,
                "latency_ms": int((time.perf_counter() - t0) * 1000),
            }
        aligned = recognizer.alignCrop(image_bgr, faces[0])
        raw_feat = recognizer.feature(aligned)

    norm_vec = _l2_normalize(raw_feat)
    return {
        "face_count": 1,
        "embedding": [round(float(x), 7) for x in norm_vec.tolist()],
        "dim": int(norm_vec.shape[0]),
        "model_version": MATCHER_MODEL_VERSION,
        "latency_ms": int((time.perf_counter() - t0) * 1000),
    }


def verify_face_1_to_1(image_bytes: bytes, reference_embedding: list[float]) -> dict:
    """So khớp 1:1 kèm đo liveness_score & quality; chỉ trả số đo, không quyết định."""
    t0 = time.perf_counter()
    ref_vec = _l2_normalize(np.asarray(reference_embedding, dtype=np.float32))
    if ref_vec.shape[0] != EMBEDDING_DIM:
        raise ValueError(f"Vector tham chiếu phải có {EMBEDDING_DIM} chiều (nhận được {ref_vec.shape[0]}).")

    image_bgr = _decode_and_resize(image_bytes)
    with _LOCK:
        faces, recognizer = _detect_faces_locked(image_bgr)
        quality = _compute_quality_metrics_locked(image_bgr, faces)
        face_count = int(len(faces))
        if face_count != 1:
            return {
                "face_count": face_count,
                "similarity": None,
                "liveness_score": None,
                "quality_score": quality["quality_score"],
                "blur_score": quality["blur_score"],
                "brightness": quality["brightness"],
                "issues": quality["issues"],
                "model_version": MATCHER_MODEL_VERSION,
                "latency_ms": int((time.perf_counter() - t0) * 1000),
            }
        anti_model, _ = _get_anti_spoof_model()
        liveness_score = _predict_binary_prob(anti_model, image_bgr, faces[0], margin=ANTI_SPOOF_CROP_MARGIN)
        aligned = recognizer.alignCrop(image_bgr, faces[0])
        raw_feat = recognizer.feature(aligned)

    live_vec = _l2_normalize(raw_feat)
    similarity = float(np.dot(live_vec, ref_vec))
    return {
        "face_count": 1,
        "similarity": round(similarity, 6),
        "liveness_score": liveness_score,
        "quality_score": quality["quality_score"],
        "blur_score": quality["blur_score"],
        "brightness": quality["brightness"],
        "issues": quality["issues"],
        "model_version": MATCHER_MODEL_VERSION,
        "latency_ms": int((time.perf_counter() - t0) * 1000),
    }
