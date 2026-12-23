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
| Q24 / CORE-P2-26 | Lưu trữ tài liệu: ghi đè của tenant từ `saas.retention_policy`, ngưỡng ARCHIVED thành setting tenant. | — | Đang làm |
| Q10 / CORE-P2-12 | Custom field P3: khóa chủ thể cho target gắn với một người. | — | Chưa làm |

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

## Cần PM/BA chốt

1. **Q12:** cờ `mandatory` của mẫu thông báo trong nhóm WORKFLOW **không** được tính cho giờ yên lặng, vì Core đặt cờ này
   cho mọi mẫu workflow của mình (để không tắt được). Nếu một module muốn một thông báo workflow luôn đi ngay mà không có
   SLA, cần quy ước khác (ví dụ chuyển sang nhóm SECURITY). Đề xuất: giữ như hiện tại.
2. **Q19:** endpoint kết nối thẳng PostgreSQL (không qua PgBouncer transaction mode) do hạ tầng cung cấp; dùng chung
   database với ứng dụng. Chưa có trong cấu hình triển khai.
3. **Q20:** DBA rà migration `V202612261100` khi review.

## Việc tiếp theo

1. Q24: port `shared.common.privacy.RetentionPolicies` (SaaS cài trên `saas.retention_policy`), Core dùng trong
   `DocumentRetentionService`; setting `core.document.archive_after_months`; IT trong `DocumentRetentionIT`.
2. Q10: cờ `subject_bound` trên target custom field, chọn subject key / tenant key, test crypto-shred với target giả lập.
3. Chạy bộ test cuối: AuditIT, AuditChainJobsIT, DocumentRetentionIT, MasterDataReleaseNoticeIT, NotificationPreferencesIT,
   CodeListAndCustomFieldIT, CoreJobTasksTest, ArchitectureTest, ModularityTest, frontend tsc + vitest.
