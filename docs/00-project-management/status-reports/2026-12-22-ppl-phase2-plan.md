# People Phase 2 (module 02): phân công 4 dev

Ngày: 2026-12-22. Nhánh nền: `ppl/p2` (tách từ `core/p2`, commit `5e918d4`).
Nguồn: BRD [02-people.md](../../01-requirements/brd/modules/02-people.md), phase theo [mvp-scope.md](../../01-requirements/brd/mvp-scope.md) §9.2, backlog [people-backlog.md](../../01-requirements/user-stories/people-backlog.md), DDL `database/postgresql/ddl/` phần `hr` (baseline đã đóng băng, thay đổi = migration `database/postgresql/migrations/hr/`).

Ngoài phạm vi: BR-PPL-043, 059, 077, 103, 144 (P3/Could). Phần Core P2 (vị trí, gói tái cơ cấu, ủy quyền, ký điện tử) đang nằm trên 4 nhánh `dev*/core-p2-*` chưa tích hợp vào `core/p2`: dev People chỉ đọc các nhánh đó để biết API, không merge; chỗ cần Core P2 thì định nghĩa interface nhỏ phía People và đánh dấu `// PPL-INTEGRATE: <việc>`.

## Phân công

| Dev | Nhánh | Phạm vi | Báo cáo tiến độ | Dải migration `hr/` |
|---|---|---|---|---|
| Dev1 | `dev1/ppl-p2-assignment-org` | Phân công & tổ chức: BR-PPL-005 (lịch sử tái tuyển dụng, lựa chọn thâm niên), 006 (dòng thời gian nhân viên), 033 (kiêm nhiệm vị trí), 034 (biệt phái), 036 + NFR-PPL-004 (thay đổi hàng loạt, 5.000 bản ghi ≤10 phút), 038 (người đương nhiệm vị trí, theo BR-CORE-022/024 của Dev1 Core), 039 (thực thi ánh xạ tái cơ cấu khi có `core.ReorgActivated`), 042 (lộ trình nâng bậc), 121 (màn hình nhóm MSS & khởi tạo thay đổi), 122 (quản lý ủy quyền phê duyệt, theo BR-CORE-055) | `2026-12-22-ppl-p2-dev1.md` | `V202612261000`–`V202612261059` |
| Dev2 | `dev2/ppl-p2-profile-docs` | Hồ sơ, hợp đồng điện tử, tài liệu: BR-PPL-012 (xác thực VNeID: interface + adapter giả), 018 (người liên hệ khẩn cấp), 019 bản đầy đủ (học vấn & chứng chỉ), 022 (yêu cầu thay đổi dữ liệu cá nhân qua ESS, phê duyệt), 058 (hợp đồng lao động điện tử), 131 (UI quản lý phiên bản template People), 132 (thư xác nhận HR theo yêu cầu), 133 + NFR-PPL-012 (kho tài liệu nhân viên, lưu trữ & tạm giữ pháp lý), 134 (ký số quyết định), 143 (báo cáo người lao động nước ngoài), 154 (xóa dữ liệu theo thời hạn lưu trữ sau nghỉ việc) | `2026-12-22-ppl-p2-dev2.md` | `V202612261100`–`V202612261159` |
| Dev3 | `dev3/ppl-p2-lifecycle-discipline` | Tiếp nhận/nghỉ việc, kỷ luật & khen thưởng: BR-PPL-060 (template checklist), 061 (cổng thông tin trước khi nhận việc), 062 (bàn giao/thanh lý khi nghỉ việc), 063 (dashboard & nhắc nhở checklist), 076 (theo dõi nghĩa vụ sau nghỉ việc), 080 (quy trình xử lý kỷ luật), 081 (thời hiệu, cấm phạt tiền), 082 (tạm đình chỉ công việc), 083 (bồi thường trách nhiệm vật chất trả góp), 084 (xóa kỷ luật), 085 (khen thưởng → lương) | `2026-12-22-ppl-p2-dev3.md` | `V202612261200`–`V202612261259` |
| Dev4 | `dev4/ppl-p2-performance-training-expense` | Đánh giá, đào tạo, chi phí: BR-PPL-090 (chu kỳ đánh giá), 091 (thư viện KPI/OKR), 092 (đánh giá & hiệu chỉnh), 093 (`AppraisalFinalised` sang tính lương), 094 (mẫu đánh giá thử việc), 100 (danh mục & lớp đào tạo), 101 (cam kết đào tạo), 102 (đào tạo bắt buộc), 110 (loại chi phí & hạn mức), 111 (tạm ứng & quyết toán), 112 (luồng hoàn ứng), 113 (đề nghị công tác gắn chi phí) | `2026-12-22-ppl-p2-dev4.md` | `V202612261300`–`V202612261359` |

Báo cáo tiến độ nằm trong `docs/00-project-management/status-reports/` trên nhánh của từng dev, viết tiếng Việt, gồm: đã làm (BR, file, test), test đã chạy và kết quả, "Cần PM/BA chốt", "Việc tiếp theo".

## Quy tắc chung để 4 nhánh merge được

- Mỗi dev chỉ ghi vào bảng/gói của mình. Dev1: `hr.assignment*` (phần kiêm nhiệm/biệt phái), `hr.mass_change*`, `hr.position_incumbency*`, `hr.reorg_*`, `hr.grade_progression*`, timeline read model. Dev2: `hr.emergency_contact`, `hr.education*`/`hr.certificate*`, `hr.personal_change_request*`, `hr.econtract*`, `hr.employee_document*`, `hr.letter_request*`, retention/purge. Dev3: `hr.checklist*`, `hr.preboarding*`, `hr.offboarding*`, `hr.post_separation*`, `hr.disciplin*`, `hr.reward*`, `hr.liability*`. Dev4: `hr.appraisal*`, `hr.kpi*`, `hr.training*`, `hr.expense*`, `hr.cash_advance*`.
- Chỗ cần phần của dev khác hoặc của Core P2: định nghĩa interface nhỏ trong gói của mình, đánh dấu `// PPL-INTEGRATE: <dev, việc>`. Phê duyệt dùng API workflow Core P1 hiện có.
- Sự kiện: mỗi file một lớp trong `vn.yourhrm.people.api`, tên `people.<Event>`; payload không chứa PII nhóm cao (yhrm-conventions).
- Mã quyền: chỉ thêm phần của mình trong `PeoplePermissions.java`, `PeoplePermissionCatalogue.java` và `frontend/src/modules/people/permissions.ts`, đặt trong một khối có chú thích `// Dev<N> ppl-p2`. Menu/i18n tương tự.
- Gói Java: `vn.yourhrm.people.internal.{application,domain,infra,web}/<vùng>` như hiện tại; vùng mới đặt tên riêng (`masschange`, `timeline`, `profile`, `documents`, `checklist`, `discipline`, `appraisal`, `training`, `expense`...).
- Frontend: `frontend/src/modules/people/areas/<area>`, i18n VI/EN, vitest.
- Test tích hợp: `backend/src/app/src/test/java/vn/yourhrm/`; unit test trong `backend/src/modules/people/src/test`.
- Migration: tên `V<yyyyMMddHHmm>__<mô_tả>.sql` trong dải của mình, có `SET statement_timeout`, RLS theo tenant, chạy `scripts/ci/lint-new-migrations.sh` nếu có squawk.
- Build: `export JAVA_HOME=/u02/code/jdk25`.

## Thứ tự tích hợp dự kiến

Dev2 → Dev3 → Dev4 → Dev1 vào `ppl/p2` (Dev1 cuối vì phụ thuộc Core P2 vị trí/tái cơ cấu/ủy quyền, cần `core/p2` tích hợp xong trước), sau đó gom các điểm `PPL-INTEGRATE` và chạy toàn bộ test.

## Theo dõi

Lịch kiểm tra trong phiên Claude Code: 10:11 và 15:11 hằng ngày. Mỗi lần: đọc báo cáo và `git log` của 4 nhánh. Dev nào dừng giữa chừng (hết limit, lỗi) thì chạy lại để làm tiếp từ mục "Việc tiếp theo" trong báo cáo của dev đó.
