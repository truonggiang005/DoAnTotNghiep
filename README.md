# Hệ thống quản lý kỳ thi tích hợp xác thực khuôn mặt, hỗ trợ phòng chống thi hộ

## 1. Kiến trúc hệ thống
- **`web/` (Java 17 + Spring Boot 3.5.14 + Thymeleaf + PostgreSQL):** Xác thực 2 bước (BCrypt + OTP), phân quyền (`STAFF`, `PROCTOR`, `STUDENT`), mã hóa ảnh/vector AES-256-GCM, vé QR ký HMAC-SHA256, trạm tự quét không lưu ảnh vào máy, quét lại không cần QR, biên bản, theo dõi phòng và thông báo tự động.
- **`face/` (Python 3.10 + FastAPI + OpenCV YuNet/SFace + PyTorch MobileNetV3 + Google OR-Tools CP-SAT):** API nội bộ kiểm tra chất lượng ảnh, chống giả mạo anti-spoofing, trích xuất & so khớp 1:1 128-D và tối ưu xếp lịch thi/giám thị.

---

## 2. Chạy nhanh trên máy phát triển (1 lệnh duy nhất)

Chạy tại thư mục gốc (`DoAnTotNghiep`):
```powershell
.\start-dev.ps1
```
Script tự động bật Docker Desktop + PostgreSQL, tạo `keystore.p12` (nếu thiếu), khởi chạy dịch vụ AI Python (`127.0.0.1:8000`), in sẵn URL LAN cho điện thoại (`https://<IP-LAN>:8443`) và khởi động Spring Boot HTTPS (`8443`).
Dừng các dịch vụ nền bằng `.\stop-dev.ps1`.

- **Mở dạng App trên điện thoại (PWA):** truy cập `https://<IP-LAN>:8443`, chấp nhận chứng chỉ dev lần đầu rồi bấm nút **Cài App** trên thanh trên cùng (hoặc chọn *Thêm vào Màn hình chính* / *Cài đặt ứng dụng* trong trình duyệt) để chạy toàn màn hình không thanh URL.
- **Dữ liệu Demo có sẵn:** ở chế độ dev, hệ thống tự tạo sẵn kỳ thi `DEMO-2026` (Ca `CA-DEMO`, Phòng `P101`) cho `sv001` và `proctor01` để thử ngay không cần nhập tay từ đầu.

### Tài khoản mẫu (khi `APP_SEED_ENABLED=true`)
- **Khảo thí (`STAFF`):** `staff01` / `Staff@123`
- **Giám thị (`PROCTOR`):** `proctor01` / `Proctor@123`
- **Sinh viên (`STUDENT`):** `sv001` / `Student@123`
*(Ở chế độ dev `OTP_DEV_DISPLAY=true`, mã OTP 6 số hiển thị trực tiếp trên màn hình `/otp-verify` để thử nghiệm).*

---

## 3. Triển khai toàn bộ bằng Docker
1. Sao chép `.env.example` thành `.env` và đổi toàn bộ mật khẩu/khóa bí mật.
2. Đặt profile `SPRING_PROFILES_ACTIVE=prod,https` khi chạy thật để tắt dữ liệu mẫu, tắt hiển thị OTP và bật bắt buộc anti-spoof.
3. Khởi chạy:
```powershell
docker compose up --build -d
```

---

## 4. Kịch bản Demo bảo vệ đồ án (7 bước)
1. **Đăng nhập 2 bước & OTP:** Đăng nhập `sv001`, xác thực OTP, xem nhật ký kiểm toán.
2. **Đồng ý dữ liệu & Ảnh thẻ mã hóa:** Sinh viên đồng ý chia sẻ sinh trắc học → tải ảnh thẻ (kiểm tra chất lượng `/face/quality`) → Khảo thí duyệt ảnh (trích xuất vector 128-D và mã hóa AES-256-GCM).
3. **Xếp lịch & Phân công OR-Tools:** Khảo thí vào `/staff/schedule` bấm xếp lịch tự động (không trùng giờ SV, đủ định mức GT, phát hành vé QR HMAC + gửi thông báo).
4. **Trạm tự quét QR + Khuôn mặt trên điện thoại HTTPS:** Giám thị check-in & mở trạm → SV tự đưa QR (`jsQR`) + mặt (`getUserMedia`, không lưu ảnh về thư viện máy) → Xanh cho qua / Vàng thử lại 1 lần / Đỏ chuyển giám thị đối chiếu CCCD.
5. **Thử giả lập thi hộ & giả mạo ảnh/video:** Người khác quét hộ hoặc giơ ảnh chụp/màn hình → bị chặn `Đỏ`, ghi sự cố (`IMPERSONATION_SUSPECTED` / `SPOOF_ATTEMPT`) và cảnh báo Khảo thí.
6. **Quét lại giữa/cuối ca (không dùng QR):** Giám thị chọn ngẫu nhiên hoặc đánh dấu thí sinh nghi ngờ → xác thực lại trực tiếp khuôn mặt từ danh sách phòng.
7. **Theo dõi trực tiếp & Biên bản cuối ca:** Khảo thí theo dõi realtime tại `/staff/monitor`, giám thị xác nhận biên bản, khảo thí chốt biên bản (`LOCKED`) và xuất CSV.

---

## 5. Kiểm thử & Huấn luyện AI
- Kiểm thử tích hợp Java (bao gồm mô phỏng thi hộ & bảo mật, H2 chế độ PostgreSQL):
```powershell
Push-Location web
.\mvnw.cmd test
```
- Kiểm thử Python API, metric FAR/FRR/ISO 30107-3 & OR-Tools:
```powershell
Push-Location face
python -m unittest test_main.py -v
```
- Đánh giá ngưỡng FAR/FRR & huấn luyện lại MobileNetV3: xem tham số tại `python face/train.py --help`.
