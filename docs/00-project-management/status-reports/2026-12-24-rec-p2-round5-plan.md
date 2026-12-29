# Recruitment Phase 2, vòng 5: các dòng ĐỔI vòng 4 trong file quyết định

Nhánh nền: `rec/p2` @ a31fe67d (đã tích hợp vòng 4 và có mục "Vòng 4" trong `2026-12-22-rec-phase2-decisions.md`). Mỗi dev một nhánh tách từ `rec/p2`. Báo cáo: `docs/00-project-management/status-reports/2026-12-24-rec-p2-r5-devN.md` trên nhánh của dev.

Vòng 4 có 3 dòng ĐỔI nên vòng này giao cho 3 dev; Dev4 không có việc. Các dòng được làm trước khi ký, như các vòng trước; D-rec-r4-dev2-05 cần Architect duyệt.

## Phân công

| Dev | Nhánh | Việc (ID trong file quyết định) | Migration |
|---|---|---|---|
| Dev1 | `dev1/rec-p2-r5-hr-reuse` | D-rec-r4-dev1-01: HR thêm nhân viên vào tin khác mà không chọn `candidateId` thì dùng lại hồ sơ ứng viên mà hồ sơ nội bộ cũ của nhân viên đang dùng | `V202612271000`–`V202612271059` |
| Dev2 | `dev2/rec-p2-r5-board-filters` | D-rec-r4-dev2-01: bảng tin nội bộ có bộ lọc đơn vị, địa điểm, cấp bậc | `V202612271100`–`V202612271159` |
| Dev3 | `dev3/rec-p2-r5-test-multipart` | D-rec-r4-dev2-05: lớp bọc fetch trong `frontend/src/test/setup.ts` giữ nguyên phần multipart dạng Blob khi đi qua MSW; bỏ spy `fetch` trong test bảng tin nội bộ | không dùng |

Chưa giao: D-rec-r2-dev2-05 (việc tạm liệt kê sự kiện lịch, chờ SaaS), D-rec-dev4-09 (chờ Architect), D-rec-int-04 + D-rec-r3-dev3-04 (chờ BA gửi nội dung mẫu), D-rec-r2-dev3-05/dev4-05 (chờ PO), các dòng CHỜ module khác.

## File dùng chung: chỉ một dev sửa

| File / đối tượng | Dev được sửa |
|---|---|
| `ApplicationIntake`, `ApplicationService`, `CandidateService`, `PipelineCareerIntake` (chỉ để dùng chung hàm tìm ứng viên nội bộ) | Dev1 |
| `areas/hiring/InternalBoardPage.tsx`, `areas/hiring/internalBoardApi.ts`, `areas/hiring/i18n/*`, test mới `areas/hiring/internalBoardFilters.test.tsx`, `CareerSiteController`/`CareerSiteService` (chỉ nếu API lọc thiếu) | Dev2 |
| `frontend/src/test/**`, `areas/hiring/internalBoard.test.tsx` | Dev3 |

Dev2 không sửa `internalBoard.test.tsx`; test bộ lọc đặt trong file mới.

## Quy tắc chung

- Mỗi điểm làm xong ghi trong báo cáo: ID, đã làm gì, test nào chứng minh. Điểm mới ghi vào "Cần PM/BA chốt" với ID `D-rec-r5-devN-xx`.
- Không chạy toàn bộ vitest cùng lúc với bộ test backend (gây timeout giả).
- Build: `export JAVA_HOME=/u02/code/jdk25`. Không push, không merge.

## Thứ tự tích hợp dự kiến

Dev3 → Dev1 → Dev2 vào `rec/p2`, rồi chạy toàn bộ test.

## Theo dõi

Kiểm tra lúc 01:11 và 06:11; dev nào dừng giữa chừng thì chạy lại để làm tiếp.
