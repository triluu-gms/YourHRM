# Time & Attendance Phase 2, vòng 2: 4 dev làm các dòng ĐỔI đã duyệt

Ngày: 2026-12-23.

Nhánh nền là `ta/p2`. Nhánh này đã tích hợp vòng 1 và có file [2026-12-23-ta-phase2-decisions.md](2026-12-23-ta-phase2-decisions.md), đã được PM/PO duyệt (decision-log §18).

Mỗi dev làm trên một nhánh riêng tách từ `ta/p2`. Báo cáo tiến độ đặt tại `docs/00-project-management/status-reports/2026-12-23-ta-p2-r2-devN.md` trên nhánh của từng dev.

## Phân công

| Dev | Nhánh | Việc (ID trong file quyết định) | Migration `att/` |
|---|---|---|---|
| Dev1 | `dev1/ta-p2-r2-roster-rules` | D-ta-dev1-02: VN-05 (nghỉ hằng tuần) thành lỗi chặn công bố phân ca; được override bằng `att.roster.override` nếu có lý do; khi lưu mẫu xoay ca thì vẫn chỉ cảnh báo. D-ta-dev1-08: setting theo pháp nhân `att.weekly_hours_regime` (giờ làm theo tuần, tối đa 10h/ngày, 48h/tuần) dùng trong kiểm tra phân ca. D-ta-dev1-09 (b): bỏ mã nhân viên khỏi danh sách đồng nghiệp đổi ca (`/candidates` và UI). | `V202701051000`–`V202701051059` |
| Dev2 | `dev2/ta-p2-r2-capture-privacy` | D-ta-dev2-04: chính sách bắt buộc selfie mà người lao động chưa đồng ý thì lượt chấm thành REVIEW, không lưu ảnh. D-ta-dev2-07: hạn mức 50 lượt/s/tenant cho đường connector, dùng chung limiter với public API, cấu hình riêng. D-ta-int-04: tùy chọn theo pháp nhân "WFH yêu cầu check-in web/mobile" (mặc định tắt); bật mà thiếu lượt chấm thì ngày đó là ngoại lệ. D-ta-int-06: một handler DSR `att` chung cho lượt chấm, bảng công, phép, BHXH, GPS/selfie; khi xóa thì hồ sơ chấm công ở trạng thái `RETAINED_LEGAL`. | `V202701051100`–`V202701051159` |
| Dev3 | `dev3/ta-p2-r2-overtime-toil` | D-ta-dev3-04: chế độ AUTO của phát hiện OT chỉ lưu được khi pháp nhân đã khai báo thỏa thuận làm thêm giờ chung (ngày hiệu lực + tài liệu). D-ta-dev3-05: cảnh báo giới hạn ngày/tháng/năm ngay trên bản nháp OT phát hiện (chỉ đọc, không chặn), hiện trên UI. D-ta-dev3-11: tự quyết toán TOIL khi nhận `people.EmployeeTerminated`, vào ngày làm việc cuối cùng; thêm mục "còn TOIL chưa quyết toán" vào checklist chốt kỳ. | `V202701051200`–`V202701051259` |
| Dev4 | `dev4/ta-p2-r2-signoff-mss` | D-ta-dev4-01: thông báo cho quản lý khi nhân viên tự hủy/rút ngắn phép, và cho nhân viên khi HR hủy. D-ta-dev4-08: thông báo khi mở cửa sổ xác nhận bảng công; bảng công tính lại làm đổi số công/giờ thì xác nhận chuyển "cần xác nhận lại". D-ta-dev4-09: chặn ký khi đơn vị còn khiếu nại mở; bảng công tính lại làm đổi số liệu thì thu hồi chữ ký và `SIGNOFF_MISSING` hiện lại. D-ta-int-03: dashboard MSS dùng `PolicyResolver` (dung sai BR-034) và cách gán ngày công của ca gãy/qua đêm (BR-013). | `V202701051300`–`V202701051359` |

Chưa giao ở vòng này:
- Các dòng CHỜ module khác: PM tạo story.
- D-ta-dev2-01: chờ lịch thử máy thật.

## Quy tắc để 4 nhánh merge được

- Dev3 sửa `PeriodService.checklist` (mục TOIL). Dev4 sửa phần ký duyệt trong cùng checklist. Cả hai chỉ thêm mục mới trong khối `// DevN ta-p2-r2` của mình, không sửa mục của nhau.
- Dev2 (int-04) đọc nguồn công tác/WFH trong `DayCalculator` qua hook mới. Dev4 không sửa `TripService` ở vòng này.
- Dev4 (int-03) chỉ sửa `MssDashboardService`. Chỉ đọc `PolicyResolver` (Dev3) và `ShiftKindRules` (Dev1), không đổi chữ ký các lớp đó.
- Mã quyền, setting, mẫu thông báo và i18n mới: mỗi dev chỉ thêm vào khối `// DevN ta-p2-r2` của mình.
- Mỗi điểm làm xong ghi vào báo cáo: ID, đã làm gì, test nào chứng minh. Điểm phát sinh mới ghi vào mục "Cần PM/BA chốt" với ID `D-ta-r2-devN-xx`.
- Migration: dùng đúng dải của mình, có `SET statement_timeout`, RLS theo tenant.
- Build: `export JAVA_HOME=/u02/code/jdk25`.
- Không push, không merge nhánh khác.

## Thứ tự tích hợp dự kiến

Dev1 → Dev3 → Dev2 → Dev4 vào `ta/p2`. Dev4 làm sau cùng vì dashboard dùng cả quy tắc ca (Dev1) và chính sách (Dev3), và checklist dùng chung với Dev3.

Sau khi tích hợp: chạy toàn bộ `:app:test`, chạy `lint-new-migrations.sh` nếu máy có `squawk`, rồi cập nhật file quyết định (mục "Vòng 2").
