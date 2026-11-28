import io
import json
import socket
import subprocess
import sys
import tempfile
import time
import unittest
import urllib.error
import urllib.request
from pathlib import Path

from PIL import Image, ImageDraw

from face import (
    ANTI_SPOOF_PATH,
    EMBEDDING_DIM,
    QUALITY_MODEL_PATH,
    QUALITY_MODEL_VERSION,
    measure_liveness,
    measure_photo_quality,
    reload_anti_spoof_model,
    reload_quality_model,
)
from main import INTERNAL_TOKEN
from train import (
    compute_apcer_bpcer_acer,
    compute_far_frr_curve,
    compute_quality_metrics,
    select_thresholds,
    split_subject_and_device_disjoint,
    train_anti_spoof,
    train_quality,
)


def find_free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def build_multipart_body(
    field_name: str,
    filename: str,
    content: bytes,
    extra_fields: dict[str, str] | None = None,
) -> tuple[bytes, str]:
    boundary = "----ExamBoundary7MA4YWxkTrZu0gW"
    parts: list[bytes] = []
    if extra_fields:
        for k, v in extra_fields.items():
            parts.extend([
                f"--{boundary}\r\n".encode("utf-8"),
                f'Content-Disposition: form-data; name="{k}"\r\n\r\n'.encode("utf-8"),
                v.encode("utf-8"),
                b"\r\n",
            ])
    parts.extend([
        f"--{boundary}\r\n".encode("utf-8"),
        f'Content-Disposition: form-data; name="{field_name}"; filename="{filename}"\r\n'.encode("utf-8"),
        b"Content-Type: image/jpeg\r\n\r\n",
        content,
        f"\r\n--{boundary}--\r\n".encode("utf-8"),
    ])
    return b"".join(parts), f"multipart/form-data; boundary={boundary}"


def make_sample_jpeg(color=(200, 200, 200)) -> bytes:
    img = Image.new("RGB", (320, 320), color)
    draw = ImageDraw.Draw(img)
    draw.ellipse((90, 70, 230, 230), fill=(235, 195, 170), outline=(60, 60, 60))
    buf = io.BytesIO()
    img.save(buf, format="JPEG")
    return buf.getvalue()


class FaceApiAndMetricsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.port = find_free_port()
        cls.base_url = f"http://127.0.0.1:{cls.port}"
        face_dir = str(Path(__file__).resolve().parent)
        cls.proc = subprocess.Popen(
            [sys.executable, "-m", "uvicorn", "main:app", "--host", "127.0.0.1", "--port", str(cls.port)],
            cwd=face_dir,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        for _ in range(40):
            try:
                urllib.request.urlopen(f"{cls.base_url}/health", timeout=0.5)
                break
            except urllib.error.HTTPError:
                break
            except Exception:
                time.sleep(0.25)

    @classmethod
    def tearDownClass(cls) -> None:
        cls.proc.terminate()
        cls.proc.wait(timeout=5)

    def test_health_requires_valid_internal_token(self) -> None:
        with self.assertRaises(urllib.error.HTTPError) as ctx:
            urllib.request.urlopen(f"{self.base_url}/health", timeout=2)
        self.assertEqual(ctx.exception.code, 401)

    def test_health_returns_up_and_yunet_sface_loaded(self) -> None:
        req = urllib.request.Request(
            f"{self.base_url}/health",
            headers={"X-Internal-Token": INTERNAL_TOKEN},
        )
        with urllib.request.urlopen(req, timeout=5) as resp:
            self.assertEqual(resp.status, 200)
            payload = json.loads(resp.read().decode("utf-8"))
        self.assertEqual(payload["status"], "UP")
        self.assertTrue(payload["models_loaded"]["face_detector_yunet"])
        self.assertTrue(payload["models_loaded"]["face_matcher_sface"])
        self.assertIn("anti_spoof", payload["models_loaded"])

    def test_quality_liveness_extract_and_verify_endpoints(self) -> None:
        sample = make_sample_jpeg()

        for path in ["/face/quality", "/face/liveness", "/face/extract"]:
            body, ct = build_multipart_body("file", "sample.jpg", sample)
            req = urllib.request.Request(
                f"{self.base_url}{path}",
                data=body,
                headers={"X-Internal-Token": INTERNAL_TOKEN, "Content-Type": ct},
                method="POST",
            )
            with urllib.request.urlopen(req, timeout=5) as resp:
                self.assertEqual(resp.status, 200)
                data = json.loads(resp.read().decode("utf-8"))
            self.assertIn("face_count", data)

        ref_vec = [1.0 / (EMBEDDING_DIM ** 0.5)] * EMBEDDING_DIM
        v_body, v_ct = build_multipart_body(
            "file", "sample.jpg", sample,
            extra_fields={"reference_embedding": json.dumps(ref_vec)},
        )
        v_req = urllib.request.Request(
            f"{self.base_url}/face/verify",
            data=v_body,
            headers={"X-Internal-Token": INTERNAL_TOKEN, "Content-Type": v_ct},
            method="POST",
        )
        with urllib.request.urlopen(v_req, timeout=5) as resp:
            v_data = json.loads(resp.read().decode("utf-8"))
        self.assertIn("liveness_score", v_data)
        self.assertIn("latency_ms", v_data)

    def test_far_frr_and_threshold_selection_math(self) -> None:
        genuine = [0.50, 0.60, 0.70, 0.80]
        impostor = [0.10, 0.20, 0.30, 0.40]
        curve = compute_far_frr_curve(genuine, impostor, thresholds=[0.25, 0.45, 0.65])
        self.assertAlmostEqual(curve[0]["far"], 0.5)
        self.assertAlmostEqual(curve[1]["far"], 0.0)
        self.assertAlmostEqual(curve[2]["frr"], 0.5)
        summary = select_thresholds(curve, target_far=0.01)
        self.assertAlmostEqual(summary["eer"], 0.0)
        self.assertEqual(summary["recommended_threshold_green"], 0.45)

    def test_subject_and_device_disjoint_split_and_apcer_bpcer_acer(self) -> None:
        records = [
            {"image_path": "1.jpg", "label": 1, "subject_id": "S1", "device_model": "PhoneA", "attack_type": "bona_fide"},
            {"image_path": "2.jpg", "label": 0, "subject_id": "S1", "device_model": "PhoneA", "attack_type": "print"},
            {"image_path": "3.jpg", "label": 1, "subject_id": "S2", "device_model": "PhoneB", "attack_type": "bona_fide"},
            {"image_path": "4.jpg", "label": 0, "subject_id": "S2", "device_model": "PhoneB", "attack_type": "replay"},
            {"image_path": "5.jpg", "label": 1, "subject_id": "S3", "device_model": "PhoneA", "attack_type": "bona_fide"},
            {"image_path": "6.jpg", "label": 0, "subject_id": "S3", "device_model": "PhoneA", "attack_type": "print"},
            {"image_path": "7.jpg", "label": 1, "subject_id": "S4", "device_model": "HoldoutPhone", "attack_type": "bona_fide"},
            {"image_path": "8.jpg", "label": 0, "subject_id": "S4", "device_model": "HoldoutPhone", "attack_type": "replay"},
        ]
        train_r, val_r, test_r = split_subject_and_device_disjoint(records, test_devices={"HoldoutPhone"}, val_ratio=0.34)

        train_sub = {r["subject_id"] for r in train_r}
        val_sub = {r["subject_id"] for r in val_r}
        test_sub = {r["subject_id"] for r in test_r}
        self.assertTrue(train_sub.isdisjoint(val_sub))
        self.assertTrue(train_sub.isdisjoint(test_sub))
        self.assertTrue(val_sub.isdisjoint(test_sub))
        self.assertTrue(all(r["device_model"] == "HoldoutPhone" for r in test_r))
        self.assertTrue(all(r["device_model"] != "HoldoutPhone" for r in train_r + val_r))

        # Kiểm tra công thức ISO/IEC 30107-3:
        # 2 live (0.9, 0.4 -> BPCER=0.5 tại t=0.5)
        # 2 print (0.6, 0.2 -> APCER_print=0.5), 2 replay (0.1, 0.2 -> APCER_replay=0.0)
        # APCER_iso = max(0.5, 0.0) = 0.5 -> ACER = (0.5 + 0.5)/2 = 0.5
        metrics = compute_apcer_bpcer_acer(
            y_true=[1, 1, 0, 0, 0, 0],
            y_scores=[0.9, 0.4, 0.6, 0.2, 0.1, 0.2],
            attack_types=["bona_fide", "bona_fide", "print", "print", "replay", "replay"],
            threshold=0.5,
        )
        self.assertAlmostEqual(metrics["bpcer"], 0.5)
        self.assertAlmostEqual(metrics["apcer_by_attack"]["print"], 0.5)
        self.assertAlmostEqual(metrics["apcer_by_attack"]["replay"], 0.0)
        self.assertAlmostEqual(metrics["apcer"], 0.5)
        self.assertAlmostEqual(metrics["acer"], 0.5)

    def test_anti_spoof_training_pipeline_saves_and_reloads_checkpoint(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            rows = ["image_path,label,subject_id,device_model,attack_type"]
            for i, (subj, dev) in enumerate([("P1", "DevA"), ("P2", "DevA"), ("P3", "DevB"), ("P4", "HoldoutX")]):
                live_p = tmp_dir / f"{subj}_live.jpg"
                spoof_p = tmp_dir / f"{subj}_spoof.jpg"
                live_p.write_bytes(make_sample_jpeg((220, 220, 220)))
                spoof_p.write_bytes(make_sample_jpeg((80, 80, 110)))
                rows.append(f"{live_p},live,{subj},{dev},bona_fide")
                rows.append(f"{spoof_p},spoof,{subj},{dev},{'print' if i % 2 == 0 else 'replay'}")

            manifest = tmp_dir / "manifest.csv"
            manifest.write_text("\n".join(rows), encoding="utf-8")
            ckpt_path = tmp_dir / "test_anti_spoof.pt"

            report = train_anti_spoof(
                manifest_path=manifest,
                test_devices={"HoldoutX"},
                output_model=ckpt_path,
                val_ratio=0.34,
                epochs=1,
                batch_size=4,
                pretrained=False,
                crop_faces=False,
            )
            self.assertTrue(ckpt_path.exists())
            self.assertEqual(report["splits"]["holdout_test_devices"], ["HoldoutX"])
            self.assertIn("acer", report["test_metrics"])

            # Nạp tạm checkpoint để kiểm tra inference của face.py rồi khôi phục trạng thái
            self.assertTrue(reload_anti_spoof_model(ckpt_path))
            res = measure_liveness(make_sample_jpeg())
            self.assertIn("liveness_score", res)
        # Đặt lại nếu không có checkpoint thật tại ANTI_SPOOF_PATH
        reload_anti_spoof_model(ANTI_SPOOF_PATH)

    def test_quality_metrics_and_training_pipeline(self) -> None:
        qm = compute_quality_metrics(
            y_true=[1, 1, 0, 0],
            y_scores=[0.9, 0.7, 0.8, 0.2],
            issue_types=["good", "good", "blur", "dark"],
            threshold=0.5,
        )
        self.assertAlmostEqual(qm["accuracy"], 0.75)
        self.assertAlmostEqual(qm["balanced_accuracy"], 0.75)
        self.assertAlmostEqual(qm["bad_catch_by_issue"]["blur"], 0.0)
        self.assertAlmostEqual(qm["bad_catch_by_issue"]["dark"], 1.0)

        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            rows = ["image_path,label,subject_id,device_model,issue_type"]
            for i, (subj, dev) in enumerate([("Q1", "DevA"), ("Q2", "DevA"), ("Q3", "DevB"), ("Q4", "HoldoutQ")]):
                good_p = tmp_dir / f"{subj}_good.jpg"
                bad_p = tmp_dir / f"{subj}_bad.jpg"
                good_p.write_bytes(make_sample_jpeg((200, 200, 200)))
                bad_p.write_bytes(make_sample_jpeg((30, 30, 30)))
                rows.append(f"{good_p},good,{subj},{dev},good")
                rows.append(f"{bad_p},bad,{subj},{dev},{'blur' if i % 2 == 0 else 'dark'}")

            manifest = tmp_dir / "quality_manifest.csv"
            manifest.write_text("\n".join(rows), encoding="utf-8")
            ckpt_path = tmp_dir / "test_quality.pt"

            report = train_quality(
                manifest_path=manifest,
                test_devices={"HoldoutQ"},
                output_model=ckpt_path,
                val_ratio=0.34,
                epochs=1,
                batch_size=4,
                pretrained=False,
                crop_faces=False,
            )
            self.assertTrue(ckpt_path.exists())
            self.assertEqual(report["splits"]["holdout_test_devices"], ["HoldoutQ"])
            self.assertIn("balanced_accuracy", report["test_metrics"])

            self.assertTrue(reload_quality_model(ckpt_path))
            q_res = measure_photo_quality(make_sample_jpeg())
            self.assertEqual(q_res["source"], QUALITY_MODEL_VERSION)
            self.assertIsNotNone(q_res["ai_quality_score"])
        reload_quality_model(QUALITY_MODEL_PATH)

    def test_ortools_schedule_solver_avoids_student_and_proctor_conflicts(self) -> None:
        payload = {
            "registrations": [
                {"registration_id": 1, "student_id": 100, "subject_id": 10},
                {"registration_id": 2, "student_id": 100, "subject_id": 20},
                {"registration_id": 3, "student_id": 101, "subject_id": 10},
            ],
            "shifts": [
                {"shift_id": 1, "subject_id": 10, "exam_date": "2026-12-10", "start_minute": 480, "end_minute": 570},
                {"shift_id": 2, "subject_id": 20, "exam_date": "2026-12-10", "start_minute": 500, "end_minute": 590},
                {"shift_id": 3, "subject_id": 20, "exam_date": "2026-12-10", "start_minute": 810, "end_minute": 900},
            ],
            "rooms": [
                {"room_id": 1, "room_code": "A101", "capacity": 2, "required_proctors": 2},
                {"room_id": 2, "room_code": "A102", "capacity": 2, "required_proctors": 1},
            ],
            "proctors": [
                {"proctor_id": 1, "max_shifts_per_day": 2},
                {"proctor_id": 2, "max_shifts_per_day": 1},
                {"proctor_id": 3, "max_shifts_per_day": 2},
            ],
        }
        req = urllib.request.Request(
            f"{self.base_url}/schedule/solve",
            data=json.dumps(payload).encode("utf-8"),
            headers={"X-Internal-Token": INTERNAL_TOKEN, "Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=10) as resp:
            self.assertEqual(resp.status, 200)
            res = json.loads(resp.read().decode("utf-8"))

        self.assertIn(res["status"], ["OPTIMAL", "FEASIBLE"])
        self.assertEqual(res["unassigned_registration_ids"], [])
        self.assertEqual(len(res["ticket_assignments"]), 3)
        # SV 100 thi môn 20 không được trùng giờ với môn 10 (shift 1) -> bắt buộc vào shift 3
        sv100_subj20 = [a for a in res["ticket_assignments"] if a["registration_id"] == 2][0]
        self.assertEqual(sv100_subj20["shift_id"], 3)
        # Giám thị 2 tối đa 1 ca/ngày
        p2_count = sum(1 for pa in res["proctor_assignments"] if pa["proctor_id"] == 2)
        self.assertLessEqual(p2_count, 1)

    def test_protected_endpoints_reject_missing_or_wrong_internal_token(self) -> None:
        sample = make_sample_jpeg()
        body, ct = build_multipart_body("file", "sample.jpg", sample)
        for path in ["/face/quality", "/face/liveness", "/face/extract"]:
            req = urllib.request.Request(
                f"{self.base_url}{path}",
                data=body,
                headers={"X-Internal-Token": "wrong-token", "Content-Type": ct},
                method="POST",
            )
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                urllib.request.urlopen(req, timeout=5)
            self.assertEqual(ctx.exception.code, 401)

        s_req = urllib.request.Request(
            f"{self.base_url}/schedule/solve",
            data=b"{}",
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with self.assertRaises(urllib.error.HTTPError) as ctx2:
            urllib.request.urlopen(s_req, timeout=5)
        self.assertEqual(ctx2.exception.code, 401)

    def test_face_endpoints_reject_oversized_payload(self) -> None:
        oversized = b"\xff\xd8" + (b"0" * (10 * 1024 * 1024 + 64))
        body, ct = build_multipart_body("file", "huge.jpg", oversized)
        req = urllib.request.Request(
            f"{self.base_url}/face/quality",
            data=body,
            headers={"X-Internal-Token": INTERNAL_TOKEN, "Content-Type": ct},
            method="POST",
        )
        with self.assertRaises(urllib.error.HTTPError) as ctx:
            urllib.request.urlopen(req, timeout=5)
        self.assertEqual(ctx.exception.code, 413)


if __name__ == "__main__":
    unittest.main()
