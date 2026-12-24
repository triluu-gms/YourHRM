# Recruitment Phase 2, vòng 6: dòng ĐỔI vòng 5 trong file quyết định

Nhánh nền: `rec/p2` @ bd0ad2dc (đã tích hợp vòng 5 và có mục "Vòng 5" trong `2026-12-22-rec-phase2-decisions.md`). Báo cáo: `docs/00-project-management/status-reports/2026-12-24-rec-p2-r6-dev1.md` trên nhánh của dev.

Vòng 5 chỉ có một dòng ĐỔI nên vòng này chỉ giao cho Dev1; Dev2, Dev3, Dev4 không có việc. Dòng được làm trước khi ký, như các vòng trước.

## Phân công

| Dev | Nhánh | Việc (ID trong file quyết định) | Migration |
|---|---|---|---|
| Dev1 | `dev1/rec-p2-r6-candidate-reused` | D-rec-r5-dev1-03: khi HR thêm hồ sơ mà hệ thống dùng lại hồ sơ ứng viên có sẵn, phản hồi báo `candidateReused: true` và frontend hiện câu báo vi/en; không tự cập nhật hồ sơ | không dùng |

Chưa giao: D-rec-r2-dev2-05 (việc tạm liệt kê sự kiện lịch, chờ SaaS), D-rec-dev4-09 (chờ Architect), D-rec-int-04 + D-rec-r3-dev3-04 (chờ BA gửi nội dung mẫu), D-rec-r2-dev3-05/dev4-05 (chờ PO), các dòng CHỜ module khác.

## Quy tắc chung

- Báo cáo ghi: ID, đã làm gì, test nào chứng minh. Điểm mới ghi vào "Cần PM/BA chốt" với ID `D-rec-r6-dev1-xx`.
- Không chạy toàn bộ vitest cùng lúc với bộ test backend (gây timeout giả).
- Build: `export JAVA_HOME=/u02/code/jdk25`. Không push, không merge.

## Tích hợp

Merge `dev1/rec-p2-r6-candidate-reused` vào `rec/p2`, rồi chạy toàn bộ test.
