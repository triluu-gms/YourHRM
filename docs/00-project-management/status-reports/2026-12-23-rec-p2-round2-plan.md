# Recruitment Phase 2, vòng 2: 4 dev làm các dòng ĐỔI trong file quyết định

Nhánh nền: `rec/p2` (đã tích hợp vòng 1 và có file `2026-12-22-rec-phase2-decisions.md`). Mỗi dev một nhánh tách từ `rec/p2`. Báo cáo tiến độ: `docs/00-project-management/status-reports/2026-12-23-rec-p2-r2-devN.md` trên nhánh của dev.

## Phân công

| Dev | Nhánh | Việc (ID trong file quyết định) | Migration |
|---|---|---|---|
| Dev1 | `dev1/rec-p2-r2-planning` | D-rec-dev1-04 cảnh báo on-cost = 0; D-rec-dev1-16 báo quản lý khi nhân viên ứng tuyển nội bộ; D-rec-dev1-18 đăng ký các báo cáo rec vào `ReportProvider` của SaaS; D-rec-int-07 danh mục vai trò đội tuyển dụng (kiểm tra khi lưu, dropdown trên UI) | `V202612241000`–`V202612241059` |
| Dev2 | `dev2/rec-p2-r2-privacy-reports` | D-rec-int-05 mở rộng phạm vi ẩn danh hóa; D-rec-int-07 (phần báo cáo) chiều "recruiter" cho R-13 | `V202612241100`–`V202612241159` |
| Dev3 | `dev3/rec-p2-r2-selection` | D-rec-dev3-02 ứng viên tự chọn giờ phỏng vấn và trả lời offer qua cổng ứng viên; D-rec-dev3-06 setting giờ làm việc; D-rec-dev3-08 nhắc làm bài đánh giá; D-rec-dev3-17 định nghĩa mới R-07 | `V202612241200`–`V202612241259` |
| Dev4 | `dev4/rec-p2-r2-portal` | D-rec-dev4-02 khóa ký cổng từ kho bí mật/keyring, xoay khóa, audit từng lần truy cập; D-rec-dev4-03 ứng viên tải scan qua cổng (`Documents.trustedUpload`) | `V202612241300`–`V202612241359` |

Chưa giao:
- D-rec-dev4-09: chờ Architect chọn (a) hay (b).
- D-rec-int-04: chờ PO và BA (nội dung mẫu thư).
- Các dòng CHỜ module khác.

## Quy tắc để 4 nhánh merge được

- Dev3 dùng cổng ứng viên của Dev4 qua API công khai hiện có của `PortalTokens`. Dev4 không đổi chữ ký các method public của `PortalTokens`, chỉ đổi phần bên trong (nguồn khóa, audit).
- Dev2 sửa `CandidatePrivacyService` và `HiringReports`; Dev4 không sửa hai file này ở vòng này.
- Mã quyền mới: chỉ thêm vào phần của mình trong `RecruitmentPermissions.java`, `RecruitmentPermissionCatalogue.java` và `permissions.ts`.
- Mỗi điểm làm xong ghi lại trong báo cáo: ID, đã làm gì, test nào chứng minh. Điểm phát sinh mới ghi vào mục "Cần PM/BA chốt" với ID `D-rec-r2-devN-xx`.
- Build: `export JAVA_HOME=/u02/code/jdk25`.

## Thứ tự tích hợp dự kiến

Dev4 → Dev3 → Dev1 → Dev2 vào `rec/p2`. Lý do: cổng của Dev4 trước, vì Dev3 dùng nó; Dev2 sau cùng vì sửa file của Dev4. Sau đó chạy toàn bộ test.

## Theo dõi

Kiểm tra lúc 01:11 và 06:11. Dev nào dừng giữa chừng (hết limit, lỗi) thì chạy lại để làm tiếp từ mục "Việc tiếp theo" trong báo cáo.
