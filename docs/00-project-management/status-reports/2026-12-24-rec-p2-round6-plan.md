# Recruitment Phase 2, vòng 6: dòng ĐỔI vòng 5 trong file quyết định

Nhánh nền: `rec/p2` @ bd0ad2dc (đã tích hợp vòng 5 và có mục "Vòng 5" trong `2026-12-22-rec-phase2-decisions.md`). Báo cáo: `docs/00-project-management/status-reports/2026-12-24-rec-p2-r6-devN.md` trên nhánh của dev.

Vòng 5 chỉ có một dòng ĐỔI, giao cho Dev1. Theo yêu cầu bổ sung, Dev2 làm việc tạm của D-rec-r2-dev2-05 (dòng CHỜ SaaS, phần không phụ thuộc SaaS). Dev3, Dev4 không có việc. Các việc được làm trước khi ký, như các vòng trước.

## Phân công

| Dev | Nhánh | Việc (ID trong file quyết định) | Migration |
|---|---|---|---|
| Dev1 | `dev1/rec-p2-r6-candidate-reused` | D-rec-r5-dev1-03: khi HR thêm hồ sơ mà hệ thống dùng lại hồ sơ ứng viên có sẵn, phản hồi báo `candidateReused: true` và frontend hiện câu báo vi/en; không tự cập nhật hồ sơ | không dùng |
| Dev2 | `dev2/rec-p2-r6-calendar-leftovers` | D-rec-r2-dev2-05 (việc tạm): kết quả ẩn danh hóa liệt kê các sự kiện lịch Google/M365 đã tạo cho ứng viên (`calendar_event_refs`) vào danh sách "còn lại" để DPO xử lý tay, giống cách làm với file ở D-rec-dev4-13 | `V202612281100`–`V202612281159` |

## File dùng chung: chỉ một dev sửa

| File / đối tượng | Dev được sửa |
|---|---|
| `ApplicationIntake`, `ApplicationController`, frontend `areas/candidates/**` | Dev1 |
| `CandidatePrivacyService`, `CandidatePrivacyController`, frontend `areas/hiring/CandidatePrivacyPage.tsx`, `areas/hiring/i18n/*` | Dev2 |

Chưa giao: D-rec-dev4-09 (chờ Architect), D-rec-int-04 + D-rec-r3-dev3-04 (chờ BA gửi nội dung mẫu), D-rec-r2-dev3-05/dev4-05 (chờ PO), các dòng CHỜ module khác.

## Quy tắc chung

- Báo cáo ghi: ID, đã làm gì, test nào chứng minh. Điểm mới ghi vào "Cần PM/BA chốt" với ID `D-rec-r6-devN-xx`.
- Không chạy toàn bộ vitest cùng lúc với bộ test backend (gây timeout giả).
- Build: `export JAVA_HOME=/u02/code/jdk25`. Không push, không merge.

## Tích hợp

Dev1 → Dev2 vào `rec/p2`, rồi chạy toàn bộ test.
