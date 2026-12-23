# Recruitment Phase 2, vòng 3: 4 dev làm các dòng ĐỔI vòng 2 trong file quyết định

Nhánh nền: `rec/p2` @ 598334e (đã tích hợp vòng 2 và có mục "Vòng 2" trong `2026-12-22-rec-phase2-decisions.md`). Mỗi dev một nhánh tách từ `rec/p2`. Báo cáo: `docs/00-project-management/status-reports/2026-12-24-rec-p2-r3-devN.md` trên nhánh của dev.

## Phân công

| Dev | Nhánh | Việc (ID trong file quyết định) | Migration |
|---|---|---|---|
| Dev1 | `dev1/rec-p2-r3-intake` | D-rec-r2-dev1-02 dò trùng hồ sơ nội bộ theo nhân viên × tin tuyển dụng; D-rec-r2-int-02 sửa i18n `plan.prefilled` và rà các khóa `{{` khác của recruitment | `V202612251000`–`V202612251059` |
| Dev2 | `dev2/rec-p2-r3-files` | D-rec-r2-dev4-06 danh sách file ứng viên hiển thị đúng file đang quét virus | `V202612251100`–`V202612251159` |
| Dev3 | `dev3/rec-p2-r3-offer-messages` | D-rec-r2-dev3-01 cột `reneged_at`, R-07 tính bội ước theo ngày đó; D-rec-r2-dev3-06 tách mã mẫu `INTERVIEW_SLOTS_PROPOSED` khỏi `INTERVIEW_SCHEDULED` | `V202612251200`–`V202612251259` |
| Dev4 | `dev4/rec-p2-r3-upload-limit` | D-rec-r2-dev4-04 giới hạn upload `spring.servlet.multipart` (10MB/file, 20MB/request) trong cấu hình chung, có test với giới hạn thật | `V202612251300`–`V202612251359` |

Chưa giao: D-rec-dev4-09 (chờ Architect), D-rec-int-04 (chờ BA/PO), D-rec-r2-dev3-05/dev4-05 (chờ PO), các dòng CHỜ module khác.

## File dùng chung: chỉ một dev sửa

| File / đối tượng | Dev được sửa |
|---|---|
| `PipelineCareerIntake`, `CareerSiteService`, `ApplicationIntake` | Dev1 |
| `CandidateFileService`, `CandidatePrivacyService` | Dev2 |
| `CandidateMessageService`, `OfferService`, `SelectionReportService`, `rec.tg_offer_guard`, `candidates/api.ts` (danh sách mã mẫu/placeholder) | Dev3 |
| `application.yml`, `application-dev.yml` | Dev4 |

Hàm/trigger PostgreSQL dùng chung chỉ dev ghi trong bảng trên được `CREATE OR REPLACE` (bài học D-rec-r2-int-01).

## Quy tắc chung

- Mỗi điểm làm xong ghi trong báo cáo: ID, đã làm gì, test nào chứng minh. Điểm mới ghi vào "Cần PM/BA chốt" với ID `D-rec-r3-devN-xx`.
- Build: `export JAVA_HOME=/u02/code/jdk25`. Không push, không merge.

## Thứ tự tích hợp dự kiến

Dev4 → Dev2 → Dev1 → Dev3 vào `rec/p2`, rồi chạy toàn bộ test.

## Theo dõi

Kiểm tra lúc 01:11 và 06:11; dev nào dừng giữa chừng thì chạy lại để làm tiếp.
