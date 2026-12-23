# Core Phase 2 — vòng sửa theo quyết định, Dev B

Ngày: 2026-12-23. Nhánh: `dev2/core-p2-decisions` (tách từ `core/p2` tại `bb2a813`). Không push, không merge.
Đầu vào: [quyết định](2026-12-23-core-phase2-decisions.md) cột "Kết quả", decision-log §17 (CORE-P2-12, 14, 21, 22, 25,
26, 28), [báo cáo tích hợp](2026-12-22-core-p2-integration.md).

## Đã làm

| Câu / ID | Việc | Commit | Trạng thái |
|---|---|---|---|
| Q12 / CORE-P2-14 | Giờ yên lặng: e-mail WORKFLOW chỉ đi ngay khi task có SLA (`due_at`) hoặc là thông báo quá hạn (`core.WorkflowTaskOverdue`); SECURITY, PAYSLIP và sự kiện `mandatory` ở nhóm khác vẫn đi ngay. Nhóm WORKFLOW vẫn không tắt được (BR-CORE-072). `NotificationService.bypassesQuietHours`. | `af132f4` | Xong |
| Q23 / CORE-P2-25 | Kiểm tra chuỗi audit: INCREMENTAL hằng ngày, FULL vào `yhrm.audit.verify.full-day` (mặc định `SUNDAY`, `ALL` = mỗi ngày; giá trị sai → lỗi khởi động). Runbook mục 2. | `a629f88` | Xong |
| Q19 / CORE-P2-21 | `PlatformTaskScheduler` lấy advisory lock trên `SchedulerLockDb` (`yhrm.scheduler.datasource.url/username/password/maximum-pool-size`, env `YHRM_DB_SCHEDULER_URL`); trống = dùng pool SaaS (dev/test). Runbook mục 1. | `a629f88` | Xong |
| Q20 / CORE-P2-22 | Migration `core/V202612261100__audit_purge_partition_owner.sql`: owner `yhrm_owner`, thu hồi khỏi PUBLIC và mọi role runtime, EXECUTE chỉ cho `yhrm_audit_sealer` (role của `core.AuditRetentionPurge`, kết nối `yhrm.audit.sealer.*`). Runbook mục 3. | `a629f88` | Xong |
| Q26 / CORE-P2-28 | Thông báo master data: listener chỉ ghi `core.MasterDataReleaseNoticeRequested` vào `core.outbox_event` cho từng tenant; bus tạo một job `bus.Deliver` mỗi tenant cho consumer `core.MasterDataReleaseNotice` (retry, DEAD, replay). Giữ task bù hằng ngày `core.MasterDataReleaseNotices`. Runbook mục 4. | `846871c` | Xong |
| Q24 / CORE-P2-26 | Lưu trữ tài liệu: port mới `shared.common.privacy.RetentionPolicies.tenantOverride(category)` (SaaS cài `SaasRetentionPolicies` trên `saas.retention_policy`, chỉ dòng của tenant). `DocumentRetentionService`: thời hạn = sàn pháp lý (LPS); ghi đè của tenant chỉ dùng khi **dài hơn** sàn (`source = TENANT_OVERRIDE`), ngắn hơn/bằng thì bỏ qua + log WARN + `overrideIgnored`; không có sàn = giữ. Ngưỡng ARCHIVED thành setting tenant `core.document.archive_after_months` (INT, mặc định 0 = tắt; seed dev), bỏ property `yhrm.documents.archive-after-months`. Màn hình lưu trữ hiện tag "Tenant" / cảnh báo "bị bỏ qua"; ngưỡng sửa ở màn hình Settings chung. | `4b9544a` | Xong |
| Q10 / CORE-P2-12 | Custom field P3: `CustomFieldTarget.subjectType` (+ `CustomFieldTargetCatalogue.subjectId(table, recordId)`, mặc định = recordId). Target gắn với một người → `EnvelopeCipher.sealForSubject` (định dạng 2, khóa chủ thể từ `SubjectKeys`); bản ghi tổ chức giữ khóa tenant (định dạng 1). Đọc theo byte định dạng nên dữ liệu cũ (định dạng 1) vẫn đọc được. Khóa chủ thể đã hủy → giá trị trả về `masked`, null. API targets trả `subjectType`. Target giả lập `hr.test_subject` (chỉ test). | `22aecb3` | Xong |

Runbook mới: [docs/05-deployment/runbooks/scheduler-and-audit-jobs.md](../../05-deployment/runbooks/scheduler-and-audit-jobs.md).

## Test đã chạy và kết quả

Docker/Testcontainers thật, `JAVA_HOME=/u02/code/jdk25`.

| Bộ | Kết quả |
|---|---|
| `WorkflowP2IT` (thêm `quietHoursHoldWorkflowMailOnlyWhenTheTaskHasNoSla`) + `NotificationPreferencesIT` | 7/7 + 7/7 pass |
| `AuditChainJobsIT` (thêm `onlyTheRetentionJobRoleMayCallPurgePartition`, scheduler hai node với pool lock riêng, chạy thứ Năm = INCREMENTAL / Chủ nhật = FULL) | 6/6 pass |
| `AuditIT` | 6/6 pass |
| `AuditChainVerifierModeTest` (unit, mới) | 2/2 pass |
| `MasterDataReleaseNoticeIT` (thêm `eachTenantGetsItsOwnRetriedNoticeJob`: 4 tenant, 1 lỗi một lần → thành công lần 2, 1 lỗi mãi → DEAD, task bù tạo sau khi sửa) | 2/2 pass |
| `DocumentRetentionIT` (thêm `tenantOverridesOnlyLengthenRetentionAndArchivingIsATenantSetting`: ghi đè dài hơn áp dụng, ngắn hơn bị bỏ qua, ghi đè tenant khác không rò, setting archive) | 2/2 pass |
| `CodeListAndCustomFieldIT` (thêm `personValuesUseTheSubjectKeyAndAreCryptoShreddedPerSubject`: định dạng 2 cho người / 1 cho đơn vị, giá trị cũ định dạng 1 vẫn đọc, hủy khóa Alice chỉ che giá trị của Alice) | 3/3 pass |
| `ConfigTransferIT` | 2/2 pass |
| `CoreJobTasksTest` | 2/2 pass |
| `ArchitectureTest` + `ModularityTest` | 15/15 + 2/2 pass |
| Frontend `tsc -b --noEmit` | 0 lỗi |
| Frontend vitest `core/areas/documents` + `core/areas/configuration` (thêm test ghi đè tenant trong `esignRetention.test.tsx`) | 5 file, 45/45 pass |

Lần chạy cuối (tất cả bộ trên cùng lúc, sau commit `22aecb3`): 62 test backend, 0 lỗi.

## Cần PM/BA chốt

1. **Q12:** cờ `mandatory` của mẫu thông báo trong nhóm WORKFLOW **không** được tính cho giờ yên lặng, vì Core đặt cờ này
   cho mọi mẫu workflow của mình (để không tắt được). Nếu một module muốn một thông báo workflow luôn đi ngay mà không có
   SLA, cần quy ước khác (ví dụ chuyển sang nhóm SECURITY). Đề xuất: giữ như hiện tại.
2. **Q19:** endpoint kết nối thẳng PostgreSQL (không qua PgBouncer transaction mode) do hạ tầng cung cấp; dùng chung
   database với ứng dụng. Chưa có trong cấu hình triển khai.
3. **Q20:** DBA rà migration `V202612261100` khi review.
4. **Q24:** bỏ property `yhrm.documents.archive-after-months` (thay bằng setting tenant). Dòng `setting_definition` mới
   cần release job ở production (dev đã có trong seed). Ghi đè của tenant tính theo tháng (làm tròn lên); thời hạn bằng
   đúng sàn coi là "không dài hơn" → bỏ qua.
5. **Q10:** production chưa có cài đặt `SubjectKeys` (chỉ dev/test) → lưu giá trị P3 cho target gắn người trả 409
   `key-service-unavailable` cho đến khi SaaS cung cấp keyring. People phải khai target thật (`hr.person`, …) với
   `subjectBound(PERSON)` và `subjectId` ánh xạ bản ghi → person; hiện chỉ có target giả lập trong test.

## Việc tiếp theo

Vòng này đã xong cả 7 quyết định. Còn lại (ngoài phạm vi Dev B):
1. People khai target custom field thật gắn với người (Q10).
2. SaaS cài `SubjectKeys` thật trên `saas.subject_key` (Q10).
3. Hạ tầng cấp endpoint lock scheduler (Q19), DBA review migration (Q20), release job seed setting mới (Q24).
