# ExamFace Mobile (Capacitor — Android & iOS)

Thư mục `mobile/` đóng gói ứng dụng Web/PWA `ExamFace` thành dự án **Android** và **iOS** bằng Capacitor (`com.exam.examface`), hỗ trợ cấu hình động URL máy chủ HTTPS trong màn hình khởi động (`mobile/www/index.html`) và cấp quyền Camera gốc cho trạm tự quét.

## 1. Build file APK cho Android (trực tiếp trên Windows)
Cài dependencies (lần đầu):
```powershell
npm install
npx cap sync
```
Build debug APK:
```powershell
Push-Location android
.\gradlew.bat assembleDebug
Pop-Location
```
File APK xuất ra tại: `mobile/android/app/build/outputs/apk/debug/app-debug.apk`.
*(Bản debug cho phép kết nối chứng chỉ HTTPS tự ký dev trong mạng LAN để test nhanh; bản release giữ kiểm tra TLS nghiêm ngặt).*

## 2. Đóng gói file `.ipa` cho iPhone mà không cần máy Mac (GitHub Actions)
Dự án đã có sẵn workflow [.github/workflows/build-ios-ipa.yml](../.github/workflows/build-ios-ipa.yml) chạy trên máy ảo `macos-latest` của GitHub:

### Cách A — Xuất bản `.ipa` không cần tài khoản Apple Developer ($99/năm)
1. Đẩy toàn bộ code lên GitHub (`git push`).
2. Vào tab **Actions** trên GitHub → chọn **Build iOS IPA (ExamFace)** → bấm **Run workflow** → giữ `signing_mode = unsigned`.
3. Chờ ~3–5 phút chạy xong → tải artifact **`ExamFace-iOS-IPA`** về máy Windows (bên trong có file `ExamFace-unsigned.ipa`).
4. Để cài lên iPhone thật: tải phần mềm **Sideloadly** trên Windows, cắm cáp iPhone → nhập Apple ID thường → kéo `ExamFace-unsigned.ipa` vào và bấm **Start** (sau khi cài vào iPhone nhớ vào *Cài đặt → Cài đặt chung → Quản lý VPN & Thiết bị → Tin cậy* Apple ID của bạn).
5. Khi chạy trong LAN với chứng chỉ dev tự ký, nhớ tải & bật tin cậy `exam-dev.cer` trên iPhone như hướng dẫn trên trang đăng nhập để iOS WKWebView chấp nhận HTTPS nội bộ.

### Cách B — Xuất `.ipa` đã ký chính thức (nếu có tài khoản Apple Developer $99/năm)
1. Tạo 4 GitHub Secrets: `IOS_CERT_P12_BASE64`, `IOS_CERT_PASSWORD`, `IOS_PROVISION_PROFILE_BASE64`, `IOS_TEAM_ID` (tùy chọn `IOS_EXPORT_METHOD`: `ad-hoc` hoặc `app-store-connect`).
2. Chạy workflow với `signing_mode = signed` để tải `ExamFace-signed.ipa`.

### Cách C — Mở trực tiếp nếu sau này có máy Mac
1. Chạy `cd mobile && npm install && npx cap sync ios`.
2. Mở `mobile/ios/App/App.xcworkspace` bằng Xcode để ký và chạy/Archive.
