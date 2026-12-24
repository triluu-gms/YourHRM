# Time & Attendance Phase 2, vòng 4: 1 dev làm 2 dòng ĐỔI của vòng 3

Ngày: 2026-12-24.

Nhánh nền là `ta/p2`, đã tích hợp vòng 3. Hai dòng D-ta-r3-dev4-02 và D-ta-r3-dev4-03 nằm ở mục "Vòng 3" của [2026-12-23-ta-phase2-decisions.md](2026-12-23-ta-phase2-decisions.md) và đã được PM/PO duyệt (decision-log TA-P2-10).

| Dev | Nhánh | Việc | Migration `att/` |
|---|---|---|---|
| Dev4 | `dev4/ta-p2-r4-dispute-close-ui` | D-ta-r3-dev4-02: màn hình HR đóng khiếu nại chỉ có bình luận. Trong trang xác nhận bảng công phía HR, mỗi câu trả lời DISPUTED có nút "Đóng khiếu nại"; bấm vào mở hộp thoại bắt buộc nhập lý do, gọi `POST /timesheet-confirmations/{id}/close-dispute`. Sau khi đóng, trang hiện người đóng, thời điểm và lý do. Nút chỉ hiện khi người dùng có quyền `att.timesheet_dispute.close`. Có nhãn VI/EN và test vitest. D-ta-r3-dev4-03: thêm `att.timesheet_dispute.close` vào mẫu vai trò HR, cùng chỗ đang cấp các quyền `att.timesheet.*` cho HR. Tenant đã provision cũng phải nhận quyền này (migration hoặc cơ chế đồng bộ role template sẵn có). Có test chứng minh vai trò HR có quyền. | `V202701071300`–`V202701071359` |

Quy tắc:
- Code mới đặt trong khối `// Dev4 ta-p2-r4`.
- Báo cáo ghi vào `2026-12-24-ta-p2-r4-dev4.md`. Điểm phát sinh đặt ID `D-ta-r4-dev4-xx`.
- Build: `export JAVA_HOME=/u02/code/jdk25`.
- Không push, không merge.
