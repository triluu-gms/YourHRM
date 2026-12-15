# SaaS Phase 2 — Dev2: Vòng đời dữ liệu tenant, xuất dữ liệu & báo cáo theo lịch

Nhánh: `dev2/saas-p2-data-lifecycle` (tách từ `pay/pit` d49b3b4). Không push, không merge.
Migration của nhánh chỉ dùng dải `V20261231xxxx`.

## Trạng thái theo BR

| BR | Trạng thái | Bằng chứng | Còn thiếu |
|---|---|---|---|
| BR-SAAS-018 + NFR-SAAS-019 Xuất toàn bộ dữ liệu tenant | PARTIAL | Migration `saas/V202612310100`, `V202612310300` (mật khẩu chỉ lưu dạng niêm phong `passphrase_enc`); `TenantExportService`, `TenantExportWriter` (định dạng `yhrm-tenant-export/1`: JSONL, từ điển dữ liệu, tài liệu, **audit log của tenant**, manifest SHA-256, `decryptedColumns`/`omittedColumns`/`complete`); `ArchiveCipher`; `ExportSecretCipher` (envelope DEK tenant + AES-GCM, mục đích EXPORT); owner xem mật khẩu cần step-up acr ≥ 2, operator cần lý do + `operator_access_log` (`OFFBOARDING_HANDOVER`) + platform audit; link 30 ngày, URL ký 5 phút, audit mỗi lần cấp URL; SPI `saas.api.TenantExportContributor` cho cột P3; chặn `export-owner-only=false` ngoài profile dev/test; e-mail bàn giao và checklist nêu nghĩa vụ lưu trữ của tenant, hạn tải, ngày dự kiến xóa. Test: `TenantDataLifecycleIT` (mật khẩu không đọc được bằng SQL, step-up, operator log, xóa khi hết hạn/purge), `ExportContributorMergeTest`, `ExportOwnerOnlyGuardTest`; FE `OffboardingPage` (step-up, checklist), console tab "Vòng đời dữ liệu" | **Chưa module nào cài `TenantExportContributor`**: cột P3 của `hr` (People, PM phân công) còn nằm trong `omittedColumns` → BR-018 chỉ DONE khi manifest `complete=true` (D-dev2-02); chưa đo hiệu năng 10.000 NV ≤ 6h (NFR-019); D-dev2-05 chờ PO |
| BR-SAAS-019 Xóa dữ liệu tenant + chứng nhận xóa | PARTIAL | `tenant_purge_run` (+ `window_ticket`), `saas.purge_tenant_rows`, `saas.purge_role_status()` (`V202612310310`); `TenantPurgeService`: 2 operator, ticket cửa sổ bắt buộc khi duyệt, platform audit `TENANT_PURGE_STARTED/FINISHED` kèm ticket, từ chối superuser, cảnh báo nếu `yhrm_purger` còn được cấp sau purge, `purge-required-stores` (thiếu participant → 409), chặn tenant thật (`purge-block-real-tenants`, D-08); `CachePurgeParticipant` (valkey / local-cache); chứng nhận ghi ticket, store đã xóa, `notCovered` chỉ cho store chưa triển khai, ghi chú search = PostgreSQL; `operator_access_log` + `support_grant` giữ lại (D-07); job TERMINATING→TERMINATED bỏ qua tenant có legal hold; runbook `docs/05-deployment/runbooks/tenant-purge.md`. Test: `TenantDataLifecycleIT` (tenant khác không đổi từng bảng, TERMINATING bị từ chối, hold giữ tenant ở TERMINATING, tenant thật bị chặn, ticket/audit), `PurgeGateTest`; FE console nhập ticket khi duyệt | Adapter S3 production chưa có trong code (chỉ Dev/Test storage) → production phải đặt `purge-required-stores=object-storage,valkey` và có adapter `deletePrefix` trước lần purge thật; participant reporting store đi cùng BR-047; purge tenant thật chờ D-08; DevOps review runbook |
| BR-SAAS-082 Job lưu trữ & xóa/ẩn danh hóa | PARTIAL | `retention_run(_item)`, `legal_hold`, SPI `RetentionHandler`, `RetentionJobService`, handler `DsrRecordRetention`; cờ theo nhóm `retention_policy.apply_enabled` + kết quả `APPLY_DISABLED` (`V202612310320`, D-12); hướng dẫn `docs/02-architecture/retention-handler-spi.md`; hợp đồng test dùng lại `support/RetentionHandlerContract` + mẫu `DsrRecordRetentionContractIT`. Test: `RetentionJobIT`, `DsrRecordRetentionContractIT`; FE `LegalHoldsPage`, `RetentionRunsPage` | Handler của People/T&A/Payroll/Recruitment (D-13, PM phân công); áp dụng thật chờ PO + DPO (D-12); chưa có UI để DPO bật `apply_enabled` theo nhóm (đang đặt bằng SQL) |
| BR-SAAS-053 Xuất bất đồng bộ có kiểm toán | DONE | `ReportExportService` (hàng đợi SKIP LOCKED, chạy dưới TenantContext của người yêu cầu → đúng phạm vi + che dữ liệu, tệp 7 ngày, audit `mode=BACKGROUND`, thông báo `/saas/report-exports`), `ReportExportController`, migration `V202612310200`; `ReportExportIT`; FE "Bản xuất của tôi" (`/saas/report-exports`), nút "Xuất nền" trên màn hình báo cáo và khi 422 `export-too-large` có `background:true`; `background.test.tsx` | Danh sách (list export dùng `ListExportButton`) chưa có nút xuất nền trên UI (API `/report-exports/lists/{code}` đã có) |
| BR-SAAS-048 Báo cáo theo lịch | PARTIAL | `ReportScheduleService` (DAILY/WEEKLY/MONTHLY, giờ VN, kênh IN_APP/EMAIL chỉ gửi link), `ReportScheduleCalendar`, scheduler; FE "Báo cáo theo lịch" (`/saas/report-schedules`: tạm dừng/bật, chạy ngay, sửa), đặt lịch từ màn hình báo cáo; `ReportExportIT`, `background.test.tsx` | Kích hoạt "khi chốt lương" và SFTP chưa làm (D-dev2-16); không đính kèm tệp có mật khẩu (D-dev2-15); chỉ gửi cho chủ lịch (D-dev2-14) |
| BR-SAAS-031 Tenant sandbox | PARTIAL | Migration `saas/V202612310400` (`saas.tenant_sandbox`, `saas.sandbox_copy_plan()`, `saas.copy_tenant_rows()` DEFINER chỉ cho `yhrm_platform`, từ chối đích không phải sandbox của nguồn); `SandboxStore`, `SandboxService` (LifecycleTask `sandboxes`: tạo tenant `is_sandbox` ACTIVE, `activated_at` NULL, không subscription, realm dùng chung; sao chép core/hr/att/pay/rec trong 1 giao dịch, giữ id; không sao chép ciphertext, bỏ bảng có cột bytea NOT NULL và bảng tham chiếu tới chúng; che PII mặc định; báo cáo `copied`/`skipped`; hết hạn `yhrm.saas.sandbox.days`=30 → EXPIRED, tenant sandbox TERMINATING với retention 0, không tự xuất bàn giao); `SandboxController` (`/api/v1/saas/sandboxes`, `SANDBOX_CREATE`, 1 sandbox mở/tenant, lý do bắt buộc), `PlatformSandboxController` (danh sách, kết thúc sớm có lý do); platform audit `TENANT_SANDBOX_CREATED/ENDED`; thông báo `saas.TenantSandboxReady`. Test: `TenantSandboxIT` 2/2 (sao chép, che PII, bảng bị bỏ, nguồn + tenant khác không đổi, từ chối đích sai, quyền hàm, kết thúc), `SandboxSlugTest`; FE `/saas/sandbox` (`sandbox.test.tsx` 3/3), console "Vòng đời dữ liệu" thêm bảng sandbox + kết thúc (`lifecycle.test.tsx`) | Người dùng chưa đăng nhập được vào sandbox: thành viên Organization trong realm dùng chung là phạm vi Dev3 (D-dev2-19); metering/hóa đơn chưa lọc `is_sandbox` (Dev1, D-dev2-20); che PII là giả danh, không ẩn danh (D-dev2-18); thời hạn 30 ngày chờ PO (D-dev2-21) |
| BR-SAAS-047 Reporting store riêng | OPEN | | R4-04 đề xuất hoãn; xem D-dev2-17 |

## Thay đổi ngoài module saas-platform (nhỏ, có lý do)

| File | Thay đổi | Lý do |
|---|---|---|
| `shared/common/.../storage/ObjectStorage.java` | thêm `default int deletePrefix(tenantId, prefix)` (mặc định -1) | purge object storage của tenant và xóa tệp xuất hết hạn; mặc định -1 để adapter cũ không vỡ |
| `shared/common/.../delivery/TenantNotices.java` | thêm `default notifyUsers(...)`, 2 mẫu thông báo `saas.TenantExportReady`, `saas.ReportExportReady` | báo owner / người yêu cầu khi bản xuất sẵn sàng |
| `shared/common/.../privacy/RetentionHandler.java` (mới) | SPI job lưu trữ | R2-02 §5 #27: SaaS sở hữu lịch, module sở hữu dữ liệu |
| `modules/core/.../SaasNotices.java` | cài `notifyUsers` | Core là notification centre |
| `app/.../ArchitectureTest.java` | controller map đúng `/api/v1/platform` cũng là platform controller (bắt buộc `@RequiresPlatformRole`) | trước đây chỉ nhận tiền tố `/api/v1/platform/`, controller mới bị coi là controller tenant |
| `shared/common/.../delivery/TenantNotices.java` (lần 2) | mẫu `saas.TenantExportReady` thêm biến `purgeDueAt` và câu nghĩa vụ lưu trữ | D-dev2-09: câu chữ nằm trong mẫu để pháp lý sửa |
| `frontend/.../platform/areas/console/common.tsx` | `ReasonModal` thêm prop `label` (tùy chọn) | ô nhập mã ticket cửa sổ purge dùng lại modal |
| `app/.../DevObjectStorage.java`, test `TestObjectStorage`, `IntegrationTest` (`yhrm.saas.lifecycle.enabled=false`) | `deletePrefix`, tắt scheduler trong test | test tự gọi `drain()` |
| `shared/common/.../delivery/TenantNotices.java` (lần 3) | mẫu `saas.TenantSandboxReady` (vi/en) | BR-031: báo người yêu cầu khi sandbox sẵn sàng |

## Kết quả test (2026-12-16)

- Lần chạy sau BR-031 (đều đạt): `TenantSandboxIT` 2/2, `TenantDataLifecycleIT` 4/4, `RetentionJobIT` 2/2, `SchemaMigrationIT` 8/8, `ArchitectureTest` 15/15, `ModularityTest` 2/2, `PermissionCatalogueIT` 2/2, `*Notice*` (PayslipEmailIT, LegalPackNoticeConsumerTest, NoticeRulesTest) đạt, `:modules:saas-platform:test` đạt (gồm `SandboxSlugTest`). FE: tsc sạch, eslint sạch; vitest `saas/areas/lifecycle` 11/11 (gồm `sandbox.test.tsx` 3/3), `platform/areas/console` 6 file 53/53 tính cả lifecycle.
- Lỗi đã sửa trong BR-031: `validateFields()` bị reject không xử lý khi chưa nhập lý do (SandboxPage); che PII không được làm vỡ CHECK/FK → bỏ qua cột bị ràng buộc.

Lần chạy trước:

- Backend (đều đạt): `TenantDataLifecycleIT` 4/4, `RetentionJobIT` 2/2, `DsrRecordRetentionContractIT` 3/3, `ReportExportIT` 3/3, `SupportAccessIT` 3/3, `SchemaMigrationIT` 8/8, `ArchitectureTest` 15/15, `ModularityTest` 2/2, `:modules:saas-platform:test` (gồm `PurgeGateTest`, `ExportContributorMergeTest`, `ExportOwnerOnlyGuardTest`) đạt.
- FE: `npx tsc --noEmit` sạch, eslint `src/modules/saas` + `console` sạch; vitest `saas/areas/lifecycle` 8/8, `saas/areas/files` 17/17, `platform/areas/console/lifecycle.test.tsx` 5/5. Lỗi có sẵn từ trước (không thuộc nhánh): `master-data.test.tsx > MasterDataDetailPage > shows validation and diff…`.
- Lỗi đã sửa trong lúc làm: `ReasonModal` giữ giá trị cũ khi mở cho thao tác khác (cấp link rồi duyệt purge) → thêm `key` theo thao tác trong `DataLifecycleTab`.

## Việc tiếp theo

1. BR-SAAS-031: khi Dev3 có API thành viên Organization, mở đăng nhập sandbox cho owner (D-dev2-19); Dev1 lọc `is_sandbox` khỏi metering/hóa đơn (D-dev2-20).
2. BR-SAAS-047: chưa làm, theo đề xuất D-dev2-17 (a); participant reporting store khi có store.
3. People cài `TenantExportContributor` cho cột P3 `hr` và `RetentionHandler`, và gắn comment `pii:` cho cột tên `hr.person.family_name/given_name…` (PM phân công).

## Gắn @BlockedDuringImpersonation khi rebase

Theo D-dev3-13 (PM vòng 2): annotation do Dev3 tạo trong `shared.auth`; nhánh này **không** tự tạo. Khi rebase lên nhánh có annotation, gắn vào các handler phía tenant sau (endpoint `/api/v1/platform/**` là realm operator, không có phiên mạo danh):

| Handler | Endpoint | Lý do |
|---|---|---|
| `OffboardingController#request` | `POST /api/v1/saas/offboarding/exports` | yêu cầu xuất toàn tenant |
| `OffboardingController#link` | `GET /api/v1/saas/offboarding/exports/{id}/link` | cấp link tải bản xuất toàn tenant |
| `OffboardingController#passphrase` | `GET /api/v1/saas/offboarding/exports/{id}/passphrase` | xem mật khẩu bản xuất |
| `LegalHoldController` (đặt / gỡ legal hold) | `POST /api/v1/saas/privacy/legal-holds`, `POST …/{id}/release` | ảnh hưởng tới xóa dữ liệu (purge / job lưu trữ) |
| `RetentionRunController#run` (khi `dryRun=false`) | `POST /api/v1/saas/privacy/retention-runs` | xóa / ẩn danh dữ liệu |
| `SandboxController#request` | `POST /api/v1/saas/sandboxes` | sao chép toàn bộ dữ liệu tenant (đã có comment nhắc trong code) |

Purge chỉ chạy từ back-office operator (`PlatformDataLifecycleController`), không có đường tenant để chặn.

## Cần PM/BA chốt

Nguồn quyết định: `2026-12-15-saas-phase2-decisions-pm.md`, `2026-12-15-saas-phase2-decisions-ba.md`.

| ID | BR | Câu hỏi | Các phương án | Đề xuất + lý do | Đang tạm làm / đã làm | Người chốt | Trạng thái quyết định |
|---|---|---|---|---|---|---|---|
| D-dev2-01 | BR-SAAS-018 | Ai được yêu cầu bản xuất toàn bộ tenant? | (a) chỉ Chủ tài khoản; (b) mọi người có quyền | (a) | Đã làm: `export-owner-only=true`, ngoài profile dev/test đặt false thì app không khởi động (`ExportOwnerOnlyGuardTest`) | BA | **CHỐT (a)** — đã áp dụng |
| D-dev2-02 | BR-SAAS-018 | Cột P3 có nằm trong bản xuất? | (a) bỏ; (b) giải mã qua SPI module | (b) | Đã làm: SPI `TenantExportContributor`, manifest `decryptedColumns`/`omittedColumns`/`complete`; `omittedColumns` giữ làm dự phòng. Phần People chưa có (PM phân công) | BA; DPA: pháp lý | **ĐỔI → (b)** — SPI xong, chờ People; BR-018 DONE khi `complete=true` |
| D-dev2-03 | BR-SAAS-018 | Giao mật khẩu giải mã thế nào? | (a) lưu rõ; (b) owner đặt; (c) bọc KMS | (a)+mã hóa ngay | Đã làm: `passphrase_enc` (envelope keyring, mục đích EXPORT), NULL khi hết hạn/purge, owner step-up acr ≥ 2, operator lý do + operator_access_log + platform audit, test SQL không đọc được bản rõ | PM | **CHỐT, ĐÃ ĐỔI** — xong (b3f266e) |
| D-dev2-04 | BR-SAAS-018 | Link tải bao lâu? | 30 / 7 ngày | 30 ngày (P8) | 30 ngày; audit mỗi lần cấp URL (owner: Core audit `DOWNLOAD`; operator: `TENANT_EXPORT_LINK_ISSUED` + operator_access_log). URL ký S3 không báo lại lần tải thực tế → "mỗi lần tải" = mỗi lần cấp URL 5 phút | BA | **CHỐT** — đã áp dụng |
| D-dev2-05 | BR-SAAS-018 | Owner xuất khi TERMINATING (đăng nhập bị đóng) | (a) operator bàn giao; (b) owner đăng nhập có giới hạn; (c) link token | (a) ngay, (b) mục tiêu | (a), operator bàn giao có lý do + log | PO | **CHỜ PO** — giữ (a) |
| D-dev2-06 | BR-SAAS-019 | Nghĩa TERMINATING/TERMINATED | (a) / (b) | (a) | Đã làm: comment `sys.purge_bypass` sửa (V202612310310); test TERMINATING bị từ chối purge; job TERMINATING→TERMINATED bỏ qua tenant có legal hold (test) | PM (kiến trúc) + BA (tên) | **CHỐT (a)** — đã áp dụng; câu chữ DESIGN/D9 do Architect sửa |
| D-dev2-07 | BR-SAAS-019 | Hồ sơ nhà cung cấp giữ sau purge | purge / giữ `operator_access_log` | giữ | Đã làm: `operator_access_log` + `support_grant` → RETAIN trong `tenant_data_policy`; chứng nhận ghi lý do; chưa có job xóa theo `RETENTION.OPERATOR_ACCESS_LOG_YEARS` (thiếu tham số = giữ) | BA + pháp lý | **ĐỔI (giữ)** — đã áp dụng; thời hạn CHỜ PHÁP LÝ |
| D-dev2-08 | BR-SAAS-019 | `audit.audit_event` sau purge | (a) giữ; (b) ẩn danh | (a) tạm | Đã làm: giữ + ghi ngoại lệ trên chứng nhận; audit log của tenant có trong bản xuất (test); cờ `purge-block-real-tenants=true` chặn purge tenant thật (không sandbox, đã từng kích hoạt) | BA + pháp lý `[verify-legal]` | **CHỜ PHÁP LÝ** — tạm (a) + chặn |
| D-dev2-09 | BR-SAAS-019 | Lưu trữ theo luật khi tenant rời đi | (a) nghĩa vụ tenant; (b) nền tảng giữ | (a) | Đã làm: mẫu e-mail `saas.TenantExportReady` và checklist offboarding nêu nghĩa vụ lưu trữ, hạn tải 30 ngày, ngày dự kiến xóa; `purge_due_at` theo số ngày hợp đồng, mặc định 90 | BA + pháp lý | **CHỐT hướng (a)** — câu chữ/DPA CHỜ PHÁP LÝ |
| D-dev2-10 | BR-SAAS-019 | Reporting store, search, cache | participant SPI | giữ SPI + cổng an toàn | Đã làm: `purge-required-stores`, `CachePurgeParticipant`, `notCovered` chỉ cho store chưa triển khai, ghi chú search. Chưa: adapter S3 production (không có trong code), participant reporting store (BR-047) | PM | **CHỐT, ĐÃ ĐỔI** — phần trong code xong |
| D-dev2-11 | BR-SAAS-019 | Mở cửa sổ purge | D9 | D9 + kiểm soát | Đã làm: ticket bắt buộc khi duyệt, platform audit đầu/cuối, từ chối superuser, cảnh báo `yhrm_purger` còn cấp, runbook (chờ DevOps review) | PM | **CHỐT** — đã áp dụng |
| D-dev2-12 | BR-SAAS-082 | Job lưu trữ chạy thật từ khi nào? | (a) dry-run; (b) áp dụng | (a) | `retention-apply=false` + 409; cờ theo nhóm `retention_policy.apply_enabled` (mặc định false, kết quả `APPLY_DISABLED`) | PO + DPO | **CHỜ PO + DPO** — giữ (a), cờ theo nhóm đã có |
| D-dev2-13 | BR-SAAS-082 | Handler theo module | (a) module tự cài; (b) SaaS xóa | (a) | Đã làm: hướng dẫn SPI + `RetentionHandlerContract` + mẫu | PM (phân công) | **CHỐT (a)** — chờ module cài |
| D-dev2-14 | BR-SAAS-048 | Gửi báo cáo theo lịch cho ai? | (a) chỉ chủ lịch; (b) thêm người nhận trong tenant; (c) e-mail ngoài | (a): mỗi bản chạy theo phạm vi + che dữ liệu của chủ lịch, gửi người khác sẽ lộ dữ liệu ngoài phạm vi của họ | (a) | BA | MỞ |
| D-dev2-15 | BR-SAAS-048 | "Tệp đính kèm có mật khẩu" trong e-mail | (a) chỉ gửi link tới "Bản xuất của tôi" (đăng nhập + quyền); (b) đính kèm ZIP mật khẩu | (a): không để tệp dữ liệu nhân sự nằm trong hộp thư; link vẫn được audit | (a) | BA + bảo mật | MỞ |
| D-dev2-16 | BR-SAAS-048 | Kích hoạt "khi chốt lương" và SFTP | (a) hoãn; (b) làm ngay (cần sự kiện từ Payroll, kết nối SFTP — integration hub của Dev4) | (a): phụ thuộc module khác | (a): chỉ DAILY/WEEKLY/MONTHLY | PM | MỞ |
| D-dev2-17 | BR-SAAS-047 | Reporting store riêng | (a) hoãn P2 sau (R4-04), giữ báo cáo trên OLTP có giới hạn dòng + xuất nền; (b) read replica PostgreSQL (định tuyến pool chỉ-đọc, độ trễ ≤ 15 phút); (c) kho phân tích | (a) trước, (b) khi tải thật cần: hạ tầng do DevOps | (a) | PM + Architect | MỞ |
| D-dev2-18 | BR-SAAS-031 | Che PII trong sandbox đến mức nào? | (a) giả danh: thay cột `pii:P1..P3` (và cột tên/e-mail/điện thoại/địa chỉ của hr/rec) bằng `SBX-<hash>`, NULL cho cột không phải text cho phép NULL, giữ cột bị CHECK/FK ràng buộc và cột NOT NULL không phải text; (b) ẩn danh hoàn toàn (sinh dữ liệu giả, cần từng module) | (a) ngay; DPO xác nhận sandbox giả danh vẫn là dữ liệu cá nhân (cùng DPA, cùng quyền truy cập) | (a); không che chỉ khi người yêu cầu tắt, UI cảnh báo. Phát hiện: `hr.person.family_name/given_name` thiếu comment `pii:` (People cần bổ sung) | DPO + BA | MỞ |
| D-dev2-19 | BR-SAAS-031 | Ai đăng nhập vào sandbox, bằng gì? | (a) chỉ owner nguồn (`owner_identity_id` đã chép), thành viên Organization mới trong realm dùng chung; (b) chép mọi tài khoản | (a): ít tài khoản, ít rủi ro | Tenant sandbox đã tạo với owner, chưa có Organization/thành viên (phạm vi Dev3) | PM (phân công Dev3) | MỞ |
| D-dev2-20 | BR-SAAS-031 | Sandbox không tính phí | (a) không subscription (đã làm) + metering/hóa đơn bỏ qua `is_sandbox`; (b) subscription giá 0 | (a) | Sandbox không có subscription; metering (Dev1) chưa lọc `is_sandbox` | PM (phân công Dev1) | MỞ |
| D-dev2-21 | BR-SAAS-031 | Thời hạn sandbox | 30 ngày (cấu hình `yhrm.saas.sandbox.days`), gia hạn hay không | 30 ngày, không gia hạn (yêu cầu sandbox mới) | 30 ngày; operator kết thúc sớm có lý do | PO | MỞ |
