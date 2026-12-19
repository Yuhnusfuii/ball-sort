# Ball Sort Bot

Ứng dụng Android 11+ nhận dạng bàn Ball Sort Classic và màn Adventure có các ống cao thấp khác nhau, rồi chạm vào các ống qua dịch vụ Trợ năng. Bot cũng nhận ra các game cùng luật có ống viền trắng trên nền tím đậm. Mỗi lần bấm **Chạy**, bot chỉ xử lý màn hiện tại. Nếu bot gặp trục trặc, mở **Báo lỗi gần nhất** trong app để xem thông tin đã lưu.

Bot tự đo sức chứa từng ống. Khi gặp bi dấu hỏi, bot thử nhiều khả năng màu cho các bi còn ẩn để chọn nước lật bi an toàn, đọc màu vừa lộ rồi tính tiếp. Nếu vẫn bị kẹt, bot nhớ màu của mọi bi đã lật, tự bấm nút chơi lại của game rồi giải tiếp bằng các màu đã biết, tối đa 8 lần cho một màn. Màn có bi dấu hỏi vì vậy có thể chạy lâu hơn. Đừng để nút **Chạy** che nút chơi lại.

## Cài đặt và cập nhật

Tải [BallSortBot.apk từ GitHub Releases](https://github.com/Yuhnusfuii/ball-sort/releases/latest/download/BallSortBot.apk), mở app rồi bật dịch vụ **Ball Sort Bot** trong Trợ năng.

Bật **Hiện nút Chạy nổi** để dùng bot. Tắt công tắc này sẽ ẩn nút và dừng lượt đang chạy. Bạn có thể bật lại ngay trong app.

App kiểm tra bản mới khi mở. Bạn cũng có thể bấm **Kiểm tra cập nhật**. Lần đầu cập nhật trong app, Android có thể yêu cầu cho phép Ball Sort Bot cài ứng dụng từ nguồn này. Sau khi xác nhận, Android sẽ cài đè và giữ dữ liệu ứng dụng.

## Build và phát hành

Cần JDK 21, Android SDK Platform 36 và Build Tools 36.0.0. Truyền `-Sdk` và `-Jdk` nếu bộ công cụ nằm ở đường dẫn khác trên Windows.

```powershell
.\build.ps1 -VersionCode 4 -VersionName 1.3 -SigningKey "C:\keys\ballsort.jks"
```

Mỗi bản phát hành cần tăng cả `VersionCode` và `VersionName`. Giữ nguyên khóa ký các bản trước để Android cho phép cài đè. Khi build riêng để thử, có thể dùng `-CreateSigningKey` với một đường dẫn khóa thử nghiệm.

Để phát hành cập nhật, đẩy mã nguồn, tạo GitHub Release công khai với tag trùng phiên bản APK (ví dụ `v1.2`), và tải lên đúng tên `BallSortBot.apk`. Đặt release làm bản mới nhất sau khi tải APK xong. App kiểm tra mã SHA-256 của asset, tên gói, phiên bản và chứng chỉ ký trước khi mở trình cài đặt.
