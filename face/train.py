"""
train.py:
- B5: Đánh giá so khớp 1:1 (FAR, FRR, EER và gợi ý ngưỡng Xanh/Vàng/Đỏ trên tập chia theo người).
- B8: Fine-tune mạng nhỏ MobileNetV3-Small chống giả mạo (ảnh in, video phát lại), đo APCER/BPCER/ACER.
- B9: Fine-tune mạng nhỏ MobileNetV3-Small đánh giá chất lượng ảnh thẻ, đo Accuracy/BalancedAcc/F1.
Cả B8 và B9 đều chia dữ liệu theo người (subject-disjoint) và giữ riêng điện thoại kiểm thử (device-holdout).
"""

import argparse
import csv
import itertools
import json
import random
from pathlib import Path

import cv2
import numpy as np
import torch
import torch.nn as nn
from torch.utils.data import DataLoader, Dataset
from torchvision import transforms

from face import (
    ANTI_SPOOF_CROP_MARGIN,
    ANTI_SPOOF_MODEL_VERSION,
    ANTI_SPOOF_PATH,
    MOBILENET_INPUT_SIZE,
    QUALITY_CROP_MARGIN,
    QUALITY_MODEL_PATH,
    QUALITY_MODEL_VERSION,
    _LOCK,
    _detect_faces_locked,
    build_binary_mobilenet_v3,
    crop_face_with_margin,
    extract_embedding,
)

IMAGE_EXTENSIONS = {".jpg", ".jpeg", ".png", ".bmp", ".webp"}


# ========================= B5: ĐO FAR / FRR =========================

def compute_far_frr_curve(
    genuine_scores: list[float],
    impostor_scores: list[float],
    thresholds: list[float] | None = None,
) -> list[dict]:
    """Tính FAR và FRR theo danh sách ngưỡng cosine similarity."""
    if not genuine_scores or not impostor_scores:
        raise ValueError("Cần ít nhất 1 cặp cùng người (genuine) và 1 cặp khác người (impostor).")

    if thresholds is None:
        thresholds = [round(0.10 + 0.01 * i, 2) for i in range(76)]

    gen = np.asarray(genuine_scores, dtype=np.float64)
    imp = np.asarray(impostor_scores, dtype=np.float64)

    curve: list[dict] = []
    for t in thresholds:
        far = float(np.mean(imp >= t))
        frr = float(np.mean(gen < t))
        curve.append({
            "threshold": float(t),
            "far": round(far, 6),
            "frr": round(frr, 6),
            "abs_diff": round(abs(far - frr), 6),
        })
    return curve


def select_thresholds(curve: list[dict], target_far: float = 0.01) -> dict:
    """Tìm điểm EER và gợi ý ngưỡng 3 vùng (Đỏ < T_yellow <= Vàng < T_green <= Xanh)."""
    eer_point = min(curve, key=lambda p: p["abs_diff"])
    eer_value = round((eer_point["far"] + eer_point["frr"]) / 2.0, 6)

    safe_points = [p for p in curve if p["far"] <= target_far]
    if safe_points:
        green_point = min(safe_points, key=lambda p: p["threshold"])
    else:
        green_point = max(curve, key=lambda p: p["threshold"])

    low_frr_points = [p for p in curve if p["frr"] <= 0.02 and p["threshold"] <= green_point["threshold"]]
    if low_frr_points:
        yellow_point = max(low_frr_points, key=lambda p: p["threshold"])
    else:
        yellow_point = min([eer_point, green_point], key=lambda p: p["threshold"])

    return {
        "eer": eer_value,
        "eer_threshold": eer_point["threshold"],
        "target_far": target_far,
        "recommended_threshold_green": green_point["threshold"],
        "green_far": green_point["far"],
        "green_frr": green_point["frr"],
        "recommended_threshold_yellow": yellow_point["threshold"],
        "yellow_far": yellow_point["far"],
        "yellow_frr": yellow_point["frr"],
    }


def evaluate_directory_far_frr(data_dir: Path, target_far: float = 0.01) -> dict:
    """Đọc thư mục <data_dir>/<person_id>/*.jpg và tính FAR/FRR theo cặp cùng/khác người."""
    if not data_dir.exists() or not data_dir.is_dir():
        raise FileNotFoundError(f"Không tìm thấy thư mục dữ liệu: {data_dir}")

    person_embeddings: dict[str, list[np.ndarray]] = {}
    skipped_images: list[str] = []

    for person_dir in sorted(p for p in data_dir.iterdir() if p.is_dir()):
        embs: list[np.ndarray] = []
        for img_path in sorted(person_dir.iterdir()):
            if img_path.suffix.lower() not in IMAGE_EXTENSIONS:
                continue
            res = extract_embedding(img_path.read_bytes())
            if res["face_count"] == 1 and res["embedding"] is not None:
                embs.append(np.asarray(res["embedding"], dtype=np.float32))
            else:
                skipped_images.append(f"{img_path} (face_count={res['face_count']})")
        if embs:
            person_embeddings[person_dir.name] = embs

    if len(person_embeddings) < 2:
        raise ValueError("Cần ít nhất 2 người (thư mục con) có ảnh hợp lệ để đo FAR/FRR.")

    genuine_scores: list[float] = []
    impostor_scores: list[float] = []
    people = list(person_embeddings.keys())

    for person in people:
        for v1, v2 in itertools.combinations(person_embeddings[person], 2):
            genuine_scores.append(float(np.dot(v1, v2)))

    for i in range(len(people)):
        for j in range(i + 1, len(people)):
            for v1 in person_embeddings[people[i]]:
                for v2 in person_embeddings[people[j]]:
                    impostor_scores.append(float(np.dot(v1, v2)))

    curve = compute_far_frr_curve(genuine_scores, impostor_scores)
    summary = select_thresholds(curve, target_far=target_far)

    return {
        "people_count": len(people),
        "genuine_pairs": len(genuine_scores),
        "impostor_pairs": len(impostor_scores),
        "skipped_images": skipped_images,
        "summary": summary,
        "curve": curve,
    }


# ============== CHIA DỮ LIỆU CHUNG (SUBJECT-DISJOINT & DEVICE-HOLDOUT) ==============

def load_manifest(
    manifest_path: Path,
    positive_labels: set[str],
    negative_labels: set[str],
    subtype_col: str = "attack_type",
) -> list[dict]:
    """Đọc CSV gồm: image_path,label,subject_id,device_model[,attack_type|issue_type]."""
    if not manifest_path.exists():
        raise FileNotFoundError(f"Không tìm thấy file manifest: {manifest_path}")
    base_dir = manifest_path.parent
    records: list[dict] = []
    with manifest_path.open("r", encoding="utf-8-sig", newline="") as f:
        reader = csv.DictReader(f)
        required = {"image_path", "label", "subject_id", "device_model"}
        if reader.fieldnames is None or not required.issubset(set(reader.fieldnames)):
            raise ValueError(f"Manifest cần đủ các cột: {sorted(required)}")
        for row in reader:
            raw_path = Path(row["image_path"].strip())
            resolved = raw_path if raw_path.is_absolute() else (base_dir / raw_path)
            label_str = row["label"].strip().lower()
            if label_str in positive_labels:
                is_positive = 1
            elif label_str in negative_labels:
                is_positive = 0
            else:
                raise ValueError(f"Nhãn không hợp lệ '{label_str}' tại {raw_path}")
            subtype = (
                row.get(subtype_col)
                or row.get("attack_type")
                or row.get("issue_type")
                or ("positive" if is_positive else "negative")
            ).strip().lower()
            records.append({
                "image_path": str(resolved),
                "label": is_positive,
                "subject_id": row["subject_id"].strip(),
                "device_model": row["device_model"].strip(),
                "subtype": subtype,
            })
    return records


def create_manifest_from_dir(data_dir: Path, output_csv: Path, mode: str = "anti-spoof") -> int:
    """
    Quét thư mục có cấu trúc:
    <data_dir>/<nhãn_hoặc_loại>/<subject_id>/<device_model>/*.jpg
    và sinh CSV manifest cho anti-spoof hoặc quality.
    """
    if not data_dir.exists():
        raise FileNotFoundError(f"Không tìm thấy thư mục: {data_dir}")

    positive_dirs = {"live", "bona_fide", "real"} if mode == "anti-spoof" else {"good", "ok", "pass", "clean"}
    positive_name = "live" if mode == "anti-spoof" else "good"
    negative_name = "spoof" if mode == "anti-spoof" else "bad"
    subtype_col = "attack_type" if mode == "anti-spoof" else "issue_type"

    rows: list[list[str]] = []
    for class_dir in sorted(p for p in data_dir.iterdir() if p.is_dir()):
        sub_name = class_dir.name.lower()
        is_pos = sub_name in positive_dirs
        label = positive_name if is_pos else negative_name
        for subject_dir in sorted(p for p in class_dir.iterdir() if p.is_dir()):
            for device_dir in sorted(p for p in subject_dir.iterdir() if p.is_dir()):
                for img_path in sorted(device_dir.iterdir()):
                    if img_path.suffix.lower() in IMAGE_EXTENSIONS:
                        rows.append([
                            str(img_path.resolve()),
                            label,
                            subject_dir.name,
                            device_dir.name,
                            sub_name,
                        ])

    output_csv.parent.mkdir(parents=True, exist_ok=True)
    with output_csv.open("w", encoding="utf-8", newline="") as f:
        writer = csv.writer(f)
        writer.writerow(["image_path", "label", "subject_id", "device_model", subtype_col])
        writer.writerows(rows)
    return len(rows)


def split_subject_and_device_disjoint(
    records: list[dict],
    test_devices: set[str],
    val_ratio: float = 0.2,
    seed: int = 42,
) -> tuple[list[dict], list[dict], list[dict]]:
    """
    Chia dữ liệu thành train / val / test bảo đảm:
    1) Mọi ảnh từ thiết bị trong `test_devices` chỉ nằm ở tập test (device-holdout).
    2) Người xuất hiện ở `test_devices` không xuất hiện trong train/val;
       tập train/val tách hoàn toàn theo `subject_id` (subject-disjoint).
    """
    test_records = [r for r in records if r["device_model"] in test_devices]
    test_subjects = {r["subject_id"] for r in test_records}

    pool = [r for r in records if r["device_model"] not in test_devices and r["subject_id"] not in test_subjects]
    subjects = sorted({r["subject_id"] for r in pool})

    if not test_records:
        rng = random.Random(seed)
        all_subjects = sorted({r["subject_id"] for r in records})
        if len(all_subjects) < 3:
            raise ValueError("Cần ít nhất 3 subject_id khác nhau để chia train/val/test không trùng người.")
        rng.shuffle(all_subjects)
        n_test = max(1, int(round(len(all_subjects) * val_ratio)))
        n_val = max(1, int(round(len(all_subjects) * val_ratio)))
        test_sub = set(all_subjects[:n_test])
        val_sub = set(all_subjects[n_test:n_test + n_val])
        train_sub = set(all_subjects[n_test + n_val:])
        return (
            [r for r in records if r["subject_id"] in train_sub],
            [r for r in records if r["subject_id"] in val_sub],
            [r for r in records if r["subject_id"] in test_sub],
        )

    if len(subjects) < 2:
        raise ValueError("Sau khi tách thiết bị kiểm thử, cần ít nhất 2 subject_id còn lại để chia train/val.")

    rng = random.Random(seed)
    rng.shuffle(subjects)
    n_val = max(1, min(len(subjects) - 1, int(round(len(subjects) * val_ratio))))
    val_subjects = set(subjects[:n_val])
    train_subjects = set(subjects[n_val:])

    return (
        [r for r in pool if r["subject_id"] in train_subjects],
        [r for r in pool if r["subject_id"] in val_subjects],
        test_records,
    )


# ==================== CHỈ SỐ ĐÁNH GIÁ B8 & B9 ====================

def compute_apcer_bpcer_acer(
    y_true: list[int],
    y_scores: list[float],
    attack_types: list[str],
    threshold: float,
) -> dict:
    """Tính chỉ số chuẩn ISO/IEC 30107-3: APCER, BPCER, ACER."""
    y_arr = np.asarray(y_true, dtype=np.int32)
    s_arr = np.asarray(y_scores, dtype=np.float64)

    live_mask = y_arr == 1
    spoof_mask = y_arr == 0
    if not np.any(live_mask) or not np.any(spoof_mask):
        raise ValueError("Tập đánh giá cần có cả mẫu live (1) và mẫu spoof (0).")

    bpcer = float(np.mean(s_arr[live_mask] < threshold))
    overall_apcer = float(np.mean(s_arr[spoof_mask] >= threshold))

    by_attack: dict[str, float] = {}
    unique_attacks = sorted({a for a, is_live in zip(attack_types, y_true) if is_live == 0})
    for atk in unique_attacks:
        mask = np.array([(is_live == 0 and a == atk) for is_live, a in zip(y_true, attack_types)], dtype=bool)
        if np.any(mask):
            by_attack[atk] = round(float(np.mean(s_arr[mask] >= threshold)), 6)

    apcer_iso = max(by_attack.values()) if by_attack else overall_apcer
    acer = (apcer_iso + bpcer) / 2.0

    return {
        "threshold": round(float(threshold), 4),
        "apcer": round(apcer_iso, 6),
        "apcer_overall": round(overall_apcer, 6),
        "apcer_by_attack": by_attack,
        "bpcer": round(bpcer, 6),
        "acer": round(acer, 6),
        "live_count": int(np.sum(live_mask)),
        "spoof_count": int(np.sum(spoof_mask)),
    }


def compute_quality_metrics(
    y_true: list[int],
    y_scores: list[float],
    issue_types: list[str],
    threshold: float,
) -> dict:
    """Tính các chỉ số chất lượng ảnh (1=đạt, 0=kém): Accuracy, BalancedAcc, Precision, Recall, F1, bắt lỗi từng dạng."""
    y_arr = np.asarray(y_true, dtype=np.int32)
    s_arr = np.asarray(y_scores, dtype=np.float64)
    preds = (s_arr >= threshold).astype(np.int32)

    good_mask = y_arr == 1
    bad_mask = y_arr == 0
    if not np.any(good_mask) or not np.any(bad_mask):
        raise ValueError("Tập đánh giá cần có cả ảnh đạt (1) và ảnh kém (0).")

    tp = int(np.sum((preds == 1) & good_mask))
    tn = int(np.sum((preds == 0) & bad_mask))
    fp = int(np.sum((preds == 1) & bad_mask))
    fn = int(np.sum((preds == 0) & good_mask))

    acc = (tp + tn) / len(y_arr)
    tpr = tp / max(1, tp + fn)
    tnr = tn / max(1, tn + fp)
    balanced_acc = (tpr + tnr) / 2.0
    precision = tp / max(1, tp + fp)
    recall = tpr
    f1 = (2 * precision * recall) / max(1e-12, precision + recall)

    bad_catch_by_issue: dict[str, float] = {}
    for issue in sorted({iss for iss, yv in zip(issue_types, y_true) if yv == 0}):
        mask = np.array([(yv == 0 and iss == issue) for yv, iss in zip(y_true, issue_types)], dtype=bool)
        if np.any(mask):
            bad_catch_by_issue[issue] = round(float(np.mean(preds[mask] == 0)), 6)

    return {
        "threshold": round(float(threshold), 4),
        "accuracy": round(float(acc), 6),
        "balanced_accuracy": round(float(balanced_acc), 6),
        "precision": round(float(precision), 6),
        "recall": round(float(recall), 6),
        "f1": round(float(f1), 6),
        "bad_accepted_rate": round(float(fp / max(1, tn + fp)), 6),
        "good_rejected_rate": round(float(fn / max(1, tp + fn)), 6),
        "bad_catch_by_issue": bad_catch_by_issue,
        "good_count": int(np.sum(good_mask)),
        "bad_count": int(np.sum(bad_mask)),
    }


# ==================== PIPELINE HUẤN LUYỆN DÙNG CHUNG ====================

class _BinaryFaceDataset(Dataset):
    def __init__(self, records: list[dict], augment: bool, crop_faces: bool, crop_margin: float):
        self.records = records
        self.augment = augment
        self.crop_faces = crop_faces
        self.crop_margin = crop_margin
        self.color_jitter = transforms.ColorJitter(brightness=0.25, contrast=0.25, saturation=0.15)

    def __len__(self) -> int:
        return len(self.records)

    def __getitem__(self, idx: int):
        rec = self.records[idx]
        img = cv2.imread(rec["image_path"], cv2.IMREAD_COLOR)
        if img is None:
            raise ValueError(f"Không đọc được ảnh: {rec['image_path']}")

        if self.crop_faces:
            with _LOCK:
                faces, _ = _detect_faces_locked(img)
            if len(faces) > 0:
                img = crop_face_with_margin(img, faces[0], margin=self.crop_margin)

        rgb = cv2.cvtColor(img, cv2.COLOR_BGR2RGB)
        rgb = cv2.resize(rgb, (MOBILENET_INPUT_SIZE, MOBILENET_INPUT_SIZE), interpolation=cv2.INTER_AREA)

        pil_img = transforms.functional.to_pil_image(rgb)
        if self.augment:
            if random.random() < 0.5:
                pil_img = transforms.functional.hflip(pil_img)
            pil_img = self.color_jitter(pil_img)

        tensor = transforms.functional.to_tensor(pil_img)
        tensor = transforms.functional.normalize(tensor, mean=[0.485, 0.456, 0.406], std=[0.229, 0.224, 0.225])
        return tensor, torch.tensor(float(rec["label"]), dtype=torch.float32), rec["subtype"]


@torch.no_grad()
def _evaluate_loader(model: nn.Module, loader: DataLoader) -> tuple[list[int], list[float], list[str]]:
    model.eval()
    y_true: list[int] = []
    y_scores: list[float] = []
    subtypes: list[str] = []
    for x, y, sub in loader:
        logits = model(x).squeeze(1)
        probs = torch.sigmoid(logits).cpu().numpy().tolist()
        y_true.extend([int(v) for v in y.numpy().tolist()])
        y_scores.extend([float(p) for p in probs])
        subtypes.extend(list(sub))
    return y_true, y_scores, subtypes


def _run_binary_mobilenet_training(
    task_name: str,
    records: list[dict],
    test_devices: set[str],
    output_model: Path,
    model_version: str,
    crop_margin: float,
    metric_fn,
    score_key: str,
    maximize_score: bool,
    val_ratio: float,
    epochs: int,
    batch_size: int,
    lr: float,
    seed: int,
    pretrained: bool,
    crop_faces: bool,
    allow_color_augment: bool,
) -> dict:
    torch.manual_seed(seed)
    np.random.seed(seed)
    random.seed(seed)

    train_recs, val_recs, test_recs = split_subject_and_device_disjoint(
        records, test_devices=test_devices, val_ratio=val_ratio, seed=seed
    )

    train_loader = DataLoader(
        _BinaryFaceDataset(train_recs, augment=allow_color_augment, crop_faces=crop_faces, crop_margin=crop_margin),
        batch_size=min(batch_size, len(train_recs)),
        shuffle=True,
    )
    val_loader = DataLoader(
        _BinaryFaceDataset(val_recs, augment=False, crop_faces=crop_faces, crop_margin=crop_margin),
        batch_size=min(batch_size, len(val_recs)),
        shuffle=False,
    )
    test_loader = DataLoader(
        _BinaryFaceDataset(test_recs, augment=False, crop_faces=crop_faces, crop_margin=crop_margin),
        batch_size=min(batch_size, len(test_recs)),
        shuffle=False,
    )

    n_pos = sum(1 for r in train_recs if r["label"] == 1)
    n_neg = sum(1 for r in train_recs if r["label"] == 0)
    pos_weight = torch.tensor([max(0.2, min(5.0, n_neg / max(1, n_pos)))], dtype=torch.float32)

    model = build_binary_mobilenet_v3(pretrained=pretrained)
    criterion = nn.BCEWithLogitsLoss(pos_weight=pos_weight)
    optimizer = torch.optim.AdamW(model.parameters(), lr=lr, weight_decay=1e-4)

    best_state = None
    best_val_metrics = None

    for epoch in range(1, epochs + 1):
        model.train()
        total_loss = 0.0
        for x, y, _ in train_loader:
            optimizer.zero_grad()
            logits = model(x).squeeze(1)
            loss = criterion(logits, y)
            loss.backward()
            optimizer.step()
            total_loss += float(loss.item()) * x.size(0)

        val_y, val_s, val_sub = _evaluate_loader(model, val_loader)
        epoch_best = None
        for step in range(5, 96):
            cand = metric_fn(val_y, val_s, val_sub, step / 100.0)
            if epoch_best is None:
                epoch_best = cand
            elif maximize_score and cand[score_key] > epoch_best[score_key]:
                epoch_best = cand
            elif not maximize_score and cand[score_key] < epoch_best[score_key]:
                epoch_best = cand

        assert epoch_best is not None
        avg_loss = total_loss / max(1, len(train_recs))
        print(f"[{task_name}] Epoch {epoch}/{epochs} | loss={avg_loss:.4f} | val_{score_key}={epoch_best[score_key]:.4f} (t={epoch_best['threshold']})")

        is_better = (
            best_val_metrics is None
            or (maximize_score and epoch_best[score_key] >= best_val_metrics[score_key])
            or (not maximize_score and epoch_best[score_key] <= best_val_metrics[score_key])
        )
        if is_better:
            best_val_metrics = epoch_best
            best_state = {k: v.cpu().clone() for k, v in model.state_dict().items()}

    assert best_state is not None and best_val_metrics is not None
    model.load_state_dict(best_state)
    chosen_threshold = best_val_metrics["threshold"]

    test_y, test_s, test_sub = _evaluate_loader(model, test_loader)
    test_metrics = metric_fn(test_y, test_s, test_sub, chosen_threshold)

    output_model.parent.mkdir(parents=True, exist_ok=True)
    torch.save({
        "state_dict": best_state,
        "model_version": model_version,
        "recommended_threshold": chosen_threshold,
        "test_devices": sorted(test_devices),
        "val_metrics": best_val_metrics,
        "test_metrics": test_metrics,
    }, str(output_model))

    return {
        "model_path": str(output_model),
        "model_version": model_version,
        "splits": {
            "train_count": len(train_recs),
            "val_count": len(val_recs),
            "test_count": len(test_recs),
            "train_subjects": len({r["subject_id"] for r in train_recs}),
            "val_subjects": len({r["subject_id"] for r in val_recs}),
            "test_subjects": len({r["subject_id"] for r in test_recs}),
            "holdout_test_devices": sorted(test_devices),
        },
        "selected_threshold": chosen_threshold,
        "val_metrics": best_val_metrics,
        "test_metrics": test_metrics,
    }


def train_anti_spoof(
    manifest_path: Path,
    test_devices: set[str],
    output_model: Path = ANTI_SPOOF_PATH,
    val_ratio: float = 0.2,
    epochs: int = 8,
    batch_size: int = 16,
    lr: float = 3e-4,
    seed: int = 42,
    pretrained: bool = True,
    crop_faces: bool = True,
) -> dict:
    """Fine-tune MobileNetV3-Small chống giả mạo và trả về báo cáo APCER/BPCER/ACER."""
    records = load_manifest(
        manifest_path,
        positive_labels={"live", "1", "bona_fide"},
        negative_labels={"spoof", "0", "attack"},
        subtype_col="attack_type",
    )
    return _run_binary_mobilenet_training(
        task_name="anti-spoof",
        records=records,
        test_devices=test_devices,
        output_model=output_model,
        model_version=ANTI_SPOOF_MODEL_VERSION,
        crop_margin=ANTI_SPOOF_CROP_MARGIN,
        metric_fn=compute_apcer_bpcer_acer,
        score_key="acer",
        maximize_score=False,
        val_ratio=val_ratio,
        epochs=epochs,
        batch_size=batch_size,
        lr=lr,
        seed=seed,
        pretrained=pretrained,
        crop_faces=crop_faces,
        allow_color_augment=True,
    )


def train_quality(
    manifest_path: Path,
    test_devices: set[str],
    output_model: Path = QUALITY_MODEL_PATH,
    val_ratio: float = 0.2,
    epochs: int = 8,
    batch_size: int = 16,
    lr: float = 3e-4,
    seed: int = 42,
    pretrained: bool = True,
    crop_faces: bool = True,
) -> dict:
    """Fine-tune MobileNetV3-Small đánh giá chất lượng ảnh (tách người, giữ riêng điện thoại test)."""
    records = load_manifest(
        manifest_path,
        positive_labels={"good", "1", "ok", "pass", "clean"},
        negative_labels={"bad", "0", "fail", "blur", "dark", "occluded"},
        subtype_col="issue_type",
    )
    # Không augment đổi độ sáng/màu khi huấn luyện mô hình chất lượng ảnh để không làm sai nhãn độ sáng/mờ
    return _run_binary_mobilenet_training(
        task_name="quality",
        records=records,
        test_devices=test_devices,
        output_model=output_model,
        model_version=QUALITY_MODEL_VERSION,
        crop_margin=QUALITY_CROP_MARGIN,
        metric_fn=compute_quality_metrics,
        score_key="balanced_accuracy",
        maximize_score=True,
        val_ratio=val_ratio,
        epochs=epochs,
        batch_size=batch_size,
        lr=lr,
        seed=seed,
        pretrained=pretrained,
        crop_faces=crop_faces,
        allow_color_augment=False,
    )


def main() -> None:
    parser = argparse.ArgumentParser(description="Đánh giá FAR/FRR (B5) & Huấn luyện chống giả mạo (B8) / chất lượng ảnh (B9)")
    parser.add_argument("--task", choices=["eval-far-frr", "make-manifest", "anti-spoof", "quality"], required=True)
    parser.add_argument("--manifest-mode", choices=["anti-spoof", "quality"], default="anti-spoof")
    parser.add_argument("--data-dir", type=Path, help="Thư mục ảnh nguồn")
    parser.add_argument("--manifest", type=Path, help="File CSV manifest")
    parser.add_argument("--test-devices", type=str, default="", help="Các mẫu điện thoại giữ riêng để test, ngăn cách dấu phẩy")
    parser.add_argument("--target-far", type=float, default=0.01, help="Ngưỡng FAR mục tiêu (B5)")
    parser.add_argument("--val-ratio", type=float, default=0.2)
    parser.add_argument("--epochs", type=int, default=8)
    parser.add_argument("--batch-size", type=int, default=16)
    parser.add_argument("--lr", type=float, default=3e-4)
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--no-pretrained", action="store_true")
    parser.add_argument("--no-face-crop", action="store_true")
    parser.add_argument("--output-model", type=Path, default=None)
    parser.add_argument("--output", type=Path, help="Đường dẫn lưu báo cáo JSON hoặc CSV")
    args = parser.parse_args()

    if args.task == "eval-far-frr":
        if args.data_dir is None:
            raise SystemExit("Vui lòng truyền --data-dir cho --task eval-far-frr")
        report = evaluate_directory_far_frr(args.data_dir, target_far=args.target_far)
        print(json.dumps(report["summary"], indent=2, ensure_ascii=False))
        if args.output:
            args.output.write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")
        return

    if args.task == "make-manifest":
        if args.data_dir is None or args.output is None:
            raise SystemExit("Vui lòng truyền --data-dir và --output (.csv) cho --task make-manifest")
        count = create_manifest_from_dir(args.data_dir, args.output, mode=args.manifest_mode)
        print(f"Da ghi {count} dong vao {args.output}")
        return

    if args.manifest is None:
        raise SystemExit(f"Vui lòng truyền --manifest cho --task {args.task}")
    devices = {d.strip() for d in args.test_devices.split(",") if d.strip()}

    if args.task == "anti-spoof":
        report = train_anti_spoof(
            manifest_path=args.manifest,
            test_devices=devices,
            output_model=args.output_model or ANTI_SPOOF_PATH,
            val_ratio=args.val_ratio,
            epochs=args.epochs,
            batch_size=args.batch_size,
            lr=args.lr,
            seed=args.seed,
            pretrained=not args.no_pretrained,
            crop_faces=not args.no_face_crop,
        )
    else:
        report = train_quality(
            manifest_path=args.manifest,
            test_devices=devices,
            output_model=args.output_model or QUALITY_MODEL_PATH,
            val_ratio=args.val_ratio,
            epochs=args.epochs,
            batch_size=args.batch_size,
            lr=args.lr,
            seed=args.seed,
            pretrained=not args.no_pretrained,
            crop_faces=not args.no_face_crop,
        )

    print(json.dumps(report, indent=2, ensure_ascii=False))
    if args.output:
        args.output.write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")


if __name__ == "__main__":
    main()
