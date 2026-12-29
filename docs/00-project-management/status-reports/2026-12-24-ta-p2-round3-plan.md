# Time & Attendance Phase 2, vòng 3: 2 dev làm 6 dòng ĐỔI của vòng 2

Ngày: 2026-12-24.

Nhánh nền là `ta/p2` (đã tích hợp vòng 2). Các dòng D-ta-r2-* trong [2026-12-23-ta-phase2-decisions.md](2026-12-23-ta-phase2-decisions.md), mục "Vòng 2", đã được PM/PO duyệt (decision-log §18, TA-P2-07..09).

Vòng này chỉ có 2 dev vì 6 dòng tập trung ở hai vùng (TOIL và xác nhận/ký bảng công). Dev1 và Dev2 nghỉ.

## Phân công

| Dev | Nhánh | Việc | Migration `att/` |
|---|---|---|---|
| Dev3 | `dev3/ta-p2-r3-toil-leaver` | D-ta-r2-dev3-03: khi nhận `people.EmployeeTerminated`, trước khi quyết toán TOIL, tự rút các đơn nghỉ loại TOIL còn PENDING có ngày sau ngày làm việc cuối (hủy workflow, ghi audit, thông báo nhân viên); đơn PENDING phủ cả trước và sau ngày làm việc cuối thì rút phần sau (hoặc rút cả đơn nếu không rút ngắn được, ghi rõ trong báo cáo). Chặn duyệt đơn TOIL sau khi đã quyết toán. | `V202701061200`–`V202701061259` |
| Dev4 | `dev4/ta-p2-r3-confirm-signoff` | D-ta-r2-dev4-02: HR "đóng" khiếu nại chỉ có bình luận (có lý do, audit); ký bị chặn đến khi đóng. D-ta-r2-dev4-03: khi yêu cầu điều chỉnh của khiếu nại được xử lý (duyệt/từ chối) và bảng công đổi, câu trả lời DISPUTED chuyển "cần xác nhận lại" và báo nhân viên. D-ta-r2-dev4-04: mục checklist chốt kỳ "còn bảng công cần xác nhận lại" (cảnh báo, waive được). D-ta-r2-dev4-05: backfill số liệu mốc cho xác nhận và chữ ký đã có (migration hoặc job một lần, chạy lại an toàn). D-ta-r2-dev4-08: công khai `ShiftKindRules.anchors` (chỉ đổi phạm vi truy cập, không đổi logic), dashboard dùng lại; thêm kiểm tra về muộn sau giờ nghỉ giữa ca của ca SPLIT. | `V202701061300`–`V202701061359` |

## Quy tắc

- Dev3 và Dev4 đều có thể thêm mục vào `PeriodService.checklist` và `periods/api.ts`: chỉ thêm trong khối `// DevN ta-p2-r3`.
- Mỗi điểm làm xong ghi vào báo cáo `2026-12-24-ta-p2-r3-devN.md`: ID, đã làm gì, test nào chứng minh. Điểm phát sinh mới: ID `D-ta-r3-devN-xx`.
- Migration: đúng dải của mình, có `SET statement_timeout`, RLS theo tenant.
- Build: `export JAVA_HOME=/u02/code/jdk25`. Không push, không merge nhánh khác.

## Thứ tự tích hợp

Dev3 → Dev4 vào `ta/p2`. Sau đó chạy toàn bộ `:app:test`, cập nhật file quyết định (mục "Vòng 3").
