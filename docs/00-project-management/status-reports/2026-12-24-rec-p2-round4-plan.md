# Recruitment Phase 2, vòng 4: 4 dev làm các dòng ĐỔI vòng 3 trong file quyết định

Nhánh nền: `rec/p2` @ c80f19d4 (đã tích hợp vòng 3 và có mục "Vòng 3" trong `2026-12-22-rec-phase2-decisions.md`). Mỗi dev một nhánh tách từ `rec/p2`. Báo cáo: `docs/00-project-management/status-reports/2026-12-24-rec-p2-r4-devN.md` trên nhánh của dev.

Các dòng ĐỔI vòng 3 được làm trước khi ký, như vòng 3. D-rec-r3-dev4-01 cần Architect duyệt; nếu Architect chọn con số khác thì chỉ phải sửa cấu hình và hằng số frontend.

## Phân công

| Dev | Nhánh | Việc (ID trong file quyết định) | Migration |
|---|---|---|---|
| Dev1 | `dev1/rec-p2-r4-hr-intake` | D-rec-r3-dev1-02: HR thêm hồ sơ có `internalEmploymentId` trùng nhân viên × tin thì kiểm tra trước và trả 409 `already-applied` kèm mã hồ sơ cũ | `V202612261000`–`V202612261059` |
| Dev2 | `dev2/rec-p2-r4-ess-board` | D-rec-r3-dev1-03: câu riêng cho `already-applied` trên bảng tin nội bộ (ESS), vi/en. Frontend hiện chưa có trang bảng tin nội bộ (chỉ có API `/recruitment/internal-board/*`): nếu đúng vậy thì làm trang tối giản (danh sách, chi tiết, nộp hồ sơ) và ghi điểm mở | `V202612261100`–`V202612261159` |
| Dev3 | `dev3/rec-p2-r4-upload-limit` | D-rec-r3-dev4-01: giới hạn upload chung 20 MB/file, 40 MB/request, `max-swallow-size` 50 MB; cập nhật `UploadLimitIT` | `V202612261200`–`V202612261259` |
| Dev4 | `dev4/rec-p2-r4-upload-check` | D-rec-r3-dev4-03: câu vi/en cho `upload-too-large`; hàm kiểm tra dung lượng dùng chung (20 MB, khớp Dev3) áp vào các ô upload của recruitment | `V202612261300`–`V202612261359` |

Chưa giao: D-rec-r2-dev2-05 (việc tạm liệt kê sự kiện lịch, chờ SaaS), D-rec-dev4-09 (chờ Architect), D-rec-int-04 + D-rec-r3-dev3-04 (chờ BA gửi nội dung mẫu), D-rec-r2-dev3-05/dev4-05 (chờ PO), các dòng CHỜ module khác.

## File dùng chung: chỉ một dev sửa

| File / đối tượng | Dev được sửa |
|---|---|
| `ApplicationIntake`, `ApplicationService`, `ApplicationController`, `CandidateService` (đường HR thêm hồ sơ) | Dev1 |
| `CareerSiteService`, `CareerSiteController` (chỉ nếu trang ESS cần thêm dữ liệu), file mới của trang bảng tin nội bộ, `areas/hiring/routes.tsx`, `areas/hiring/menu.ts`, `areas/hiring/i18n/*` | Dev2 |
| `application.yml`, `application-dev.yml`, `UploadLimitIT`, `shared/common/.../ProblemDetailsExceptionHandler` | Dev3 |
| `frontend/src/shared/**` (hàm kiểm tra upload, `shared/i18n/*/common.json`, xử lý lỗi http), các ô upload trong `areas/candidates`, `areas/selection`, `areas/planning` | Dev4 |

Dev2 chưa dùng được hàm kiểm tra của Dev4 (hai nhánh song song): ô upload CV của trang ESS dùng `Upload` của antd như các ô khác; khi tích hợp sẽ nối sang hàm dùng chung. Các ô upload của module khác (Core, People, Payroll, T&A) không sửa vòng này: ghi điểm mở.

## Quy tắc chung

- Mỗi điểm làm xong ghi trong báo cáo: ID, đã làm gì, test nào chứng minh. Điểm mới ghi vào "Cần PM/BA chốt" với ID `D-rec-r4-devN-xx`.
- Test cần server thật dùng tag JUnit `real-server` (chạy bằng `:app:realServerTest`, D-rec-r3-int-01).
- Không chạy toàn bộ vitest cùng lúc với bộ test backend (gây timeout giả).
- Build: `export JAVA_HOME=/u02/code/jdk25`. Không push, không merge.

## Thứ tự tích hợp dự kiến

Dev3 → Dev4 → Dev1 → Dev2 vào `rec/p2`, nối ô upload ESS của Dev2 sang hàm kiểm tra của Dev4, rồi chạy toàn bộ test.

## Theo dõi

Kiểm tra lúc 01:11 và 06:11; dev nào dừng giữa chừng thì chạy lại để làm tiếp.
