# SaaS Phase 2 — Dev2: Vòng đời dữ liệu tenant, xuất dữ liệu & báo cáo theo lịch

Nhánh: `dev2/saas-p2-data-lifecycle` (tách từ `pay/pit` d49b3b4). Không push, không merge.
Migration của nhánh chỉ dùng dải `V20261231xxxx`.

## Trạng thái theo BR

| BR | Trạng thái | Bằng chứng | Còn thiếu |
|---|---|---|---|
| BR-SAAS-018 + NFR-SAAS-019 Xuất toàn bộ dữ liệu tenant | PARTIAL | Migration `saas/V202612310100` (`tenant_export`, hàm `saas.tenant_data_tables/export_tenant_rows/tenant_export_columns`); `TenantExportService`, `TenantExportWriter` (định dạng `yhrm-tenant-export/1`: JSONL + từ điển dữ liệu + tài liệu, manifest SHA-256), `ArchiveCipher` (mã hóa OpenSSL-compatible), link ký 5 phút, hết hạn sau 30 ngày, audit (Core audit / platform audit), tự tạo khi vào TERMINATING; `OffboardingController`, `PlatformDataLifecycleController`; `TenantDataLifecycleIT` (owner nhận bản xuất mã hóa có tài liệu hóa; xuất tự động khi chấm dứt); FE: `saas/areas/lifecycle/OffboardingPage`, console tab "Vòng đời dữ liệu" | Cột P3 bị bỏ (D-dev2-02); chưa đo hiệu năng 10.000 NV ≤ 6h (NFR-019); mật khẩu lưu dạng rõ tới khi hết hạn (D-dev2-03); owner không đăng nhập được khi TERMINATING → operator bàn giao (D-dev2-05) |
| BR-SAAS-019 Xóa dữ liệu tenant + chứng nhận xóa | PARTIAL | `tenant_purge_run`, `saas.purge_tenant_rows` (chỉ trong cửa sổ `yhrm_purger`, chỉ TERMINATED quá `purge_due_at`, không có legal hold TENANT, `DELETE … WHERE tenant_id`); `TenantPurgeService` (2 operator lập/duyệt, bước identity, crypto-shred `subject_key`, object prefix, participant SPI `TenantPurgeParticipant`, chứng nhận JSON + SHA-256 vào `platform_audit_event`); `TenantDataLifecycleIT.thePurgeNeedsTwoOperatorsTheWindowAndNoHoldAndDeletesOnlyThatTenant` (chứng minh số dòng tenant khác không đổi, `audit.audit_event` giữ nguyên); FE console: footprint, lập/duyệt/hủy, xem chứng nhận | Reporting store / search / cache chưa có participant → chứng nhận ghi `notCovered` (D-dev2-10); `ObjectStorage.deletePrefix` mới có ở Dev/Test storage (adapter S3 production chưa có); sao lưu chỉ là câu khai báo (D-05) |
| BR-SAAS-082 Job lưu trữ & xóa/ẩn danh hóa | PARTIAL | `retention_run(_item)`, `legal_hold`; SPI `shared.common.privacy.RetentionHandler`; `RetentionJobService` (theo `retention_policy` + override tenant, mức sàn luật định do CHECK `retention_period ≥ legal_floor`, legal hold CATEGORY/SUBJECT, dry-run, scheduler `yhrm.saas.lifecycle.retention-cron`), handler `DsrRecordRetention` (SaaS); `RetentionJobIT` (dry-run, áp dụng chỉ quá cut-off ngoài hold, override tenant + hold category); FE: `LegalHoldsPage`, `RetentionRunsPage` | Chỉ có handler của SaaS; handler của People/T&A/Payroll/Recruitment (ứng viên không trúng tuyển, chấm công thô, ảnh check-in) chưa có → báo cáo hiện `NO_HANDLER` (D-dev2-13); chế độ áp dụng tắt mặc định (D-dev2-12) |
| BR-SAAS-053 Xuất bất đồng bộ có kiểm toán | OPEN | Bảng `saas.report_export` đã có trong migration | Service, API, FE |
| BR-SAAS-048 Báo cáo theo lịch | OPEN | Bảng `saas.report_schedule` đã có trong migration | Service, scheduler, API, FE |
| BR-SAAS-031 Tenant sandbox | OPEN | Quyền `saas.sandbox.create` | Toàn bộ |
| BR-SAAS-047 Reporting store riêng | OPEN | | Toàn bộ (R4-04 đề xuất hoãn) |

## Thay đổi ngoài module saas-platform (nhỏ, có lý do)

| File | Thay đổi | Lý do |
|---|---|---|
| `shared/common/.../storage/ObjectStorage.java` | thêm `default int deletePrefix(tenantId, prefix)` (mặc định -1) | purge object storage của tenant và xóa tệp xuất hết hạn; mặc định -1 để adapter cũ không vỡ |
| `shared/common/.../delivery/TenantNotices.java` | thêm `default notifyUsers(...)`, 2 mẫu thông báo `saas.TenantExportReady`, `saas.ReportExportReady` | báo owner / người yêu cầu khi bản xuất sẵn sàng |
| `shared/common/.../privacy/RetentionHandler.java` (mới) | SPI job lưu trữ | R2-02 §5 #27: SaaS sở hữu lịch, module sở hữu dữ liệu |
| `modules/core/.../SaasNotices.java` | cài `notifyUsers` | Core là notification centre |
| `app/.../ArchitectureTest.java` | controller map đúng `/api/v1/platform` cũng là platform controller (bắt buộc `@RequiresPlatformRole`) | trước đây chỉ nhận tiền tố `/api/v1/platform/`, controller mới bị coi là controller tenant |
| `app/.../DevObjectStorage.java`, test `TestObjectStorage`, `IntegrationTest` (`yhrm.saas.lifecycle.enabled=false`) | `deletePrefix`, tắt scheduler trong test | test tự gọi `drain()` |

## Kết quả test (2026-12-15)

- `TenantDataLifecycleIT` 4/4, `RetentionJobIT` 3/3 (sau khi sửa: hàm DEFINER nhận tên bảng dạng text vì `yhrm_platform` không có USAGE trên schema module; khoảng trắng thiếu trong SQL DSR; assert lấy root cause).
- `:modules:saas-platform:test`, `ArchitectureTest`, `ModularityTest`, `PermissionCatalogueIT`: đạt.
- FE: `npx tsc --noEmit` sạch, eslint sạch; vitest `src/modules/saas` + `src/modules/platform`: 157/158 — lỗi duy nhất `master-data.test.tsx > MasterDataDetailPage > shows validation and diff…` có sẵn từ trước (lỗi cả khi stash thay đổi của nhánh).

## Việc tiếp theo

1. BR-SAAS-053: `ReportExportService` (hàng đợi, chạy dưới danh nghĩa người yêu cầu, tệp 7 ngày, audit), API + FE "Bản xuất của tôi".
2. BR-SAAS-048: lịch báo cáo dùng lại 053.
3. BR-SAAS-031 sandbox, BR-SAAS-047 reporting store: ghi quyết định cần chốt.

## Cần PM/BA chốt

| ID | BR | Câu hỏi | Các phương án | Đề xuất + lý do | Đang tạm làm | Người chốt |
|---|---|---|---|---|---|---|
| D-dev2-01 | BR-SAAS-018 | Ai được yêu cầu bản xuất toàn bộ tenant? | (a) chỉ Chủ tài khoản (owner identity); (b) mọi người có quyền `saas.tenant_export.execute` | (a): BRD ghi "Chủ tài khoản tenant", dữ liệu toàn bộ tenant là rủi ro lộ lớn nhất | (a), đổi bằng `yhrm.saas.lifecycle.export-owner-only` | BA |
| D-dev2-02 | BR-SAAS-018 | Cột P3 mã hóa (CCCD, MST, STK) có nằm trong bản xuất không? | (a) bỏ, chỉ xuất dạng che (`*_last4`), liệt kê trong từ điển dữ liệu; (b) giải mã qua SPI của từng module (People) | (b) ở bước sau: tenant là bên kiểm soát dữ liệu, cần bản đầy đủ; cần People cung cấp exporter | (a) — cột `bytea` và cột `pii:P3` bị bỏ, ghi `omittedColumns` trong manifest | BA + pháp lý |
| D-dev2-03 | BR-SAAS-018 | Giao mật khẩu giải mã thế nào? | (a) sinh ngẫu nhiên, lưu ở `saas.tenant_export.passphrase` tới khi hết hạn link, owner xem trong app (operator xem để bàn giao, có audit); (b) owner tự đặt khi yêu cầu; (c) bọc bằng khóa KMS `EXPORT` của tenant | (a)+(c) ở production: giữ (a) nhưng mã hóa cột bằng KMS khi có KMS thật | (a) | PM (kiến trúc) |
| D-dev2-04 | BR-SAAS-018 | Link tải còn hiệu lực bao lâu? | 30 ngày (P8 bước 2) / 7 ngày (BR-SAAS-053) | 30 ngày theo P8; mỗi lần tải là URL ký 5 phút | 30 ngày, `export-link-days` | BA |
| D-dev2-05 | BR-SAAS-018 | P8 bước 3: ở trạng thái Terminated-retention owner vẫn xuất được, nhưng code P1 đóng đăng nhập toàn tenant khi TERMINATING | (a) operator cấp link + mật khẩu cho owner ngoài kênh (có audit, bắt buộc lý do); (b) mở đăng nhập riêng cho owner; (c) link công khai có token | (a) ngay, (c) sau khi có quyết định bảo mật (cần sửa security chain) | (a); bản xuất tự động tạo lúc vào TERMINATING; console có nút "Cấp liên kết tải"/"Mật khẩu" | PO |
| D-dev2-06 | BR-SAAS-019 | Nghĩa của TERMINATING/TERMINATED (xung đột DESIGN §3.7 "purge khi TERMINATING") | (a) TERMINATING = thời gian lưu giữ (purge_due_at = +90 ngày), TERMINATED = hết lưu giữ, purge chỉ khi TERMINATED và đã qua purge_due_at; (b) theo DESIGN | (a): khớp code P1 (identity purge đòi TERMINATED) và BR-SAAS-001 | (a); job chuyển TERMINATING→TERMINATED khi hết hạn | BA (+ kiến trúc) |
| D-dev2-07 | BR-SAAS-019 | Hồ sơ nhà cung cấp giữ lại sau purge | danh sách trong `saas.tenant_data_policy` (hóa đơn, usage, subscription, billing party, lịch sử trạng thái, platform audit); `operator_access_log` purge (DESIGN) hay giữ (BRD P8)? | giữ các bảng kế toán ≥ 10 năm; `operator_access_log` purge theo DESIGN | như đề xuất, sửa được bằng 1 dòng trong `saas.tenant_data_policy` | BA + pháp lý |
| D-dev2-08 | BR-SAAS-019 | `audit.audit_event` không bao giờ purge nhưng chứa giá trị cũ/mới (P1/P2) của tenant | (a) giữ nguyên; (b) ẩn danh trường `change` khi purge | (a) tới khi pháp lý xác nhận thời hạn lưu log | (a), ghi trên chứng nhận | BA + pháp lý `[verify-legal]` |
| D-dev2-09 | BR-SAAS-019 | Mức lưu trữ tối thiểu theo luật (hồ sơ lương 10 năm) khi tenant rời đi | (a) nghĩa vụ lưu thuộc tenant (bên kiểm soát), nền tảng giao bản xuất rồi purge sau thời hạn hợp đồng; (b) nền tảng giữ thay | (a) | (a) | BA + pháp lý `[verify-legal]` |
| D-dev2-10 | BR-SAAS-019 | Reporting store, search, cache | SPI `TenantPurgeParticipant`; hiện chưa có participant → chứng nhận ghi "notCovered" | làm cùng BR-SAAS-047 | như đề xuất | PM |
| D-dev2-11 | BR-SAAS-019 | Mở "cửa sổ purge" | ops `GRANT yhrm_purger TO yhrm_owner` (2 người, ngoài app) + 2 operator trong app (lập / duyệt) | đúng D9 | như đề xuất | PM |
| D-dev2-12 | BR-SAAS-082 | Job lưu trữ chạy thật (xóa/ẩn danh) từ khi nào? | (a) chỉ dry-run tới khi DPO/pháp lý xác nhận thời hạn (D-04); (b) áp dụng ngay theo `retention_policy` | (a): thời hạn lưu trữ còn `[verify-legal]`, xóa là không hoàn tác | (a), `yhrm.saas.lifecycle.retention-apply=false`; API trả 409 `retention-apply-disabled` | PO + pháp lý |
| D-dev2-13 | BR-SAAS-082 | Handler theo module (ứng viên không trúng tuyển, chấm công thô, ảnh check-in, hồ sơ lao động) | (a) mỗi module tự cài `RetentionHandler` (đúng quyền sở hữu); (b) SaaS xóa trực tiếp | (a); giao cho chủ module (People/T&A/Recruitment), SaaS đã báo `NO_HANDLER` trên báo cáo | chưa có handler ngoài SaaS | PM (phân công) |
