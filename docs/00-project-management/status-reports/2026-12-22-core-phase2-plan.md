# Core Phase 2 (module 01) + phần audit Phase 1 còn thiếu: phân công 4 dev

Ngày: 2026-12-22. Nhánh nền: `core/p2` (tách từ `rec/p2`, commit `7e712d5`).
Nguồn: BRD [01-core.md](../../01-requirements/brd/modules/01-core.md), phase theo [mvp-scope.md](../../01-requirements/brd/mvp-scope.md) §9.1, backlog [core-backlog.md](../../01-requirements/user-stories/core-backlog.md), DDL `database/postgresql/ddl/002_core.sql` (baseline đã đóng băng, thay đổi = migration `migrations/core/`). Phần audit Phase 1 còn mở lấy từ [2026-12-13-core-saas-verification.md](2026-12-13-core-saas-verification.md) §6 mục 2, 3.

Ngoài phạm vi: BR-CORE-008, 017, 040 (P3); BR-CORE-038, 039, 042, 113 (Removed, thuộc SaaS).

## Phân công

| Dev | Nhánh | Phạm vi | Báo cáo tiến độ | Dải migration `core/` |
|---|---|---|---|---|
| Dev1 | `dev1/core-p2-org-position` | Tổ chức và vị trí: BR-CORE-013, 014, 015 (gói tái cơ cấu, ánh xạ gộp/tách, hồi tố), 016 (sơ đồ tổ chức tương tác), 022, 023, 024 (vị trí là suất định biên có ngân sách, chế độ kiểm soát vị trí, tình trạng chiếm giữ gồm tuyển dụng qua sự kiện `rec.*`) | `2026-12-22-core-p2-dev1.md` | `V202612241000`–`V202612241059` |
| Dev2 | `dev2/core-p2-workflow` | Workflow: BR-CORE-051 (định nghĩa workflow không cần code), 053 (nhánh song song, các loại bước), 055 (tự ủy quyền phê duyệt), 057 (nhắc nhở, leo thang SLA trên scheduler SaaS), 058 (snapshot, xác định lại người duyệt khi tái cơ cấu; dùng sự kiện tổ chức của Dev1 qua interface), 059 (phê duyệt qua link e-mail ký số; Zalo/mobile chỉ làm adapter + cổng), NFR-CORE-012 | `2026-12-22-core-p2-dev2.md` | `V202612241100`–`V202612241159` |
| Dev3 | `dev3/core-p2-access-config` | Quyền, thông báo, cấu hình: BR-CORE-036 (cấp vai trò có thời hạn kèm phê duyệt), 037 (quy tắc SoD), 071 (tenant ghi đè template VI/EN), 072 (tùy chọn kênh), 073 (lập lịch, digest, fallback, theo dõi), 083 (danh mục mã của tenant), 086 (trường tùy chỉnh), NFR-CORE-013 (xuất/nhập cấu hình giữa môi trường) | `2026-12-22-core-p2-dev3.md` | `V202612241200`–`V202612241259` |
| Dev4 | `dev4/core-p2-audit-retention` | **Audit Phase 1 còn thiếu:** xuất anchor chuỗi audit sang lưu trữ WORM (BR-CORE-092; qua interface `ObjectStorage` có chế độ object-lock, adapter giả cho test), chuyển `AuditSealerScheduling` sang job scheduler SaaS, job/báo cáo kiểm tra chuỗi định kỳ (US-CORE-092), handler DSR của Core (user account, audit không xóa), kiểm chứng NFR-CORE-008 (lịch sử 1 năm của một bản ghi ≤3 s). **P2:** BR-CORE-094 (thời hạn lưu audit theo nhóm, sàn pháp lý), 103 (adapter ký điện tử), 104 (lưu trữ/xóa theo loại), 087 (phân phối master data kèm thông báo thay đổi), 088 (bảng tỷ giá) | `2026-12-22-core-p2-dev4.md` | `V202612241300`–`V202612241359` |

Báo cáo tiến độ nằm trong `docs/00-project-management/status-reports/` trên nhánh của từng dev, viết tiếng Việt, gồm: đã làm (BR, file, test), test đã chạy và kết quả, "Cần PM/BA chốt", "Việc tiếp theo".

## Quy tắc chung để 4 nhánh merge được

- Mỗi dev chỉ ghi vào bảng/gói của mình. Dev1: `core.position*`, `core.reorg_*`, org chart. Dev2: `core.workflow_*`, `core.approval_delegation` (nếu có). Dev3: `core.role_assignment` (phần thời hạn), `core.sod_rule`, `core.notification_template`/preference, `core.code_list`/`code_value` (phần tenant), `core.custom_field_*`. Dev4: `audit.*`, `core.exchange_rate`, master data release, retention, e-sign.
- Chỗ cần phần của dev khác: định nghĩa interface nhỏ trong gói của mình, đánh dấu `// CORE-INTEGRATE: <dev, việc>`. Ví dụ Dev2 cần sự kiện tái cơ cấu của Dev1; Dev1 phê duyệt gói tái cơ cấu qua workflow (dùng API workflow P1 hiện có); Dev3 phê duyệt cấp vai trò qua workflow P1.
- Mã quyền: chỉ thêm phần của mình trong `core/api/CorePermissions.java`, `CorePermissionCatalogue.java` và `frontend/src/modules/core/permissions.ts`, đặt trong một khối có chú thích `// Dev<N> core-p2`.
- Gói Java: `vn.yourhrm.core.internal.{application,domain,infra,web}` như hiện tại; lớp mới đặt tiền tố theo vùng (Position*, Reorg*, OrgChart*, Workflow*, Delegation*, Sod*, CustomField*, Retention*, ESign*, ExchangeRate*...). Sự kiện và API công khai trong `vn.yourhrm.core.api`, mỗi file một lớp.
- Frontend: `frontend/src/modules/core/areas/<area>` (Dev1 `employer` + `positions`, Dev2 `workflow`, Dev3 `access` + `notifications` + `configuration`, Dev4 `audit` + `masterData` + `documents`), i18n VI/EN, vitest.
- Test tích hợp: `backend/src/app/src/test/java/vn/yourhrm/` (theo mẫu `WorkflowApiIT`, `AuditIT`); unit test trong `backend/src/modules/core/src/test`.
- Migration: tên `V<yyyyMMddHHmm>__<mô_tả>.sql` trong dải của mình, có `SET statement_timeout`, chạy `scripts/ci/lint-new-migrations.sh` nếu có squawk.
- Build: `export JAVA_HOME=/u02/code/jdk25`.

## Thứ tự tích hợp dự kiến

Dev4 → Dev3 → Dev1 → Dev2 vào `core/p2` (Dev2 cuối vì phụ thuộc sự kiện tái cơ cấu của Dev1), sau đó gom các điểm `CORE-INTEGRATE` và chạy toàn bộ test.

## Theo dõi

Lịch kiểm tra trong phiên Claude Code: 11:41 và 16:41 hằng ngày. Mỗi lần: đọc báo cáo và `git log` của 4 nhánh. Dev nào dừng giữa chừng (hết limit, lỗi) thì chạy lại để làm tiếp từ mục "Việc tiếp theo" trong báo cáo của dev đó.
