# HƯỚNG DẪN BIÊN DỊCH TỆP .APK TỰ ĐỘNG QUA GITHUB (KHÔNG CẦN CÀI ANDROID STUDIO)

## Bước 1: Giải nén mã nguồn
- Giải nén tệp `EduShield_Mobile_Android_v1.1_GitHub.zip` ra một thư mục trên máy tính (ví dụ: `D:\EduShield_Mobile_Android_v1.1`).
- Mở thư mục `D:\EduShield_Mobile_Android_v1.1` sẽ thấy thư mục `.github`, thư mục `app`, `gradle` và các tệp `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`.

## Bước 2: Tạo kho lưu trữ (Repository) trên GitHub & Tải mã nguồn lên
1. Truy cập https://github.com và đăng nhập tài khoản GitHub (tạo tài khoản miễn phí nếu chưa có).
2. Bấm dấu **`+`** ở góc trên bên phải -> chọn **New repository**.
3. Đặt tên kho là **`EduShield-Mobile-Android`** (chọn **Private** hoặc **Public** đều được) -> bấm **Create repository**.
4. Trên trang hướng dẫn hiện ra, bấm vào dòng chữ xanh **`uploading an existing file`**.
5. Mở thư mục `D:\EduShield_Mobile_Android_v1.1`, bấm **`Ctrl + A`** để chọn toàn bộ tệp và thư mục bên trong (bao gồm cả thư mục `.github`), kéo thả vào khung tải lên của trình duyệt.
6. Đợi tải xong các tệp, kéo xuống dưới bấm nút xanh **`Commit changes`**.

## Bước 3: Tải tệp `CaiDat_EduShield_Mobile.apk` về máy
1. Ngay sau khi bấm **Commit changes**, chuyển sang thẻ **Actions** trên thanh menu của kho GitHub.
2. Thầy/cô sẽ thấy tiến trình **Bien dich CaiDat_EduShield_Mobile.apk** đang chạy (vòng xoay màu vàng), chờ khoảng 1,5 - 2 phút cho tới khi chuyển sang dấu tích xanh ✅.
3. Bấm vào tên tiến trình vừa hoàn thành -> cuộn xuống mục **Artifacts** ở cuối trang -> bấm vào **`CaiDat_EduShield_Mobile`** để tải tệp nén chứa **`CaiDat_EduShield_Mobile.apk`** về máy tính (hoặc bấm vào mục **Releases** ở cột bên phải trang chủ kho GitHub để tải trực tiếp tệp `CaiDat_EduShield_Mobile.apk`).
4. Tải tệp **`CaiDat_EduShield_Mobile.apk`** lên Google Drive, lấy link gắn vào trang Quản trị `https://edushield-home.web.app`.
