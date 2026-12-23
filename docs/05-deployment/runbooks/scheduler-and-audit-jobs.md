# Runbook: bộ lập lịch nền tảng và các job audit

Phạm vi: `PlatformTaskScheduler` của module SaaS (mọi `ScheduledTask` của các module, kể cả job của Core) và các job
audit của Core (`AuditTasks`). Quyết định liên quan: CORE-P2-21, CORE-P2-22, CORE-P2-25, CORE-P2-28
(decision-log §17).

## 1. Kết nối lock của bộ lập lịch (CORE-P2-21)

Mỗi lần chạy, bộ lập lịch giữ **advisory lock kiểu session** (`pg_try_advisory_lock(hashtextextended('yhrm.task:<tên>', 0))`)
trên một kết nối riêng suốt thời gian chạy task. Máy nào không lấy được lock thì bỏ lượt (`SKIPPED_LOCKED`). Nhờ vậy
bật bộ lập lịch trên nhiều máy cùng lúc mà một task không chạy hai lần.

Lock kiểu session chỉ đúng khi kết nối đi **thẳng tới PostgreSQL**. Qua PgBouncer ở chế độ `transaction`, các lệnh của
một kết nối có thể đi qua các server session khác nhau, nên lock có thể mất hoặc bị máy khác dùng chung.

| Thuộc tính | Biến môi trường | Mặc định | Ý nghĩa |
|---|---|---|---|
| `yhrm.scheduler.datasource.url` | `YHRM_DB_SCHEDULER_URL` | trống = dùng pool SaaS | JDBC URL **đi thẳng** tới PostgreSQL (không qua PgBouncer transaction mode). Phải là **cùng database** với ứng dụng (advisory lock theo database). |
| `yhrm.scheduler.datasource.username` | — | user của pool SaaS (`yhrm_app_saas`) | Role đăng nhập. Advisory lock không cần quyền gì trên bảng. |
| `yhrm.scheduler.datasource.password` | — | mật khẩu pool SaaS | |
| `yhrm.scheduler.datasource.maximum-pool-size` | — | `yhrm.saas.scheduler.pool-size` + 1 | Mỗi task đang chạy giữ một kết nối. |

Môi trường dev/test không có PgBouncer nên để trống URL. Môi trường production **bắt buộc** đặt URL:

```
YHRM_DB_SCHEDULER_URL=jdbc:postgresql://<primary-host>:5432/yhrm   # cổng PostgreSQL, không phải cổng PgBouncer
```

Kiểm tra sau khi triển khai:
- Log khởi động có dòng `Scheduler locks on a dedicated direct pool ...` (không có nghĩa là đang dùng pool SaaS).
- Trên PostgreSQL, trong lúc một task chạy:
  `select pid, application_name, client_addr from pg_locks l join pg_stat_activity a using (pid) where l.locktype = 'advisory';`
  thì `client_addr` là máy ứng dụng, không phải máy PgBouncer.
- Màn vận hành `/platform/ops` (`GET /api/v1/platform/ops/scheduled-tasks`) hiện `SKIPPED_LOCKED` ở các máy không chạy.

Khi chuyển primary (failover): lock nằm trên server cũ và mất cùng server đó. Task đang chạy dở sẽ chạy lại ở lượt sau
(mọi task đều idempotent).

## 2. Kiểm tra chuỗi audit (CORE-P2-25)

Task `core.AuditChainVerify` (cron `yhrm.audit.verify-cron`, mặc định 02:30 giờ VN) chạy trên kết nối sealer cho mọi
tenant có chuỗi:
- **Hằng ngày: INCREMENTAL**, từ sau báo cáo nguyên vẹn gần nhất đến dòng đã niêm phong mới nhất. Neo ngày (anchor) và
  bản WORM của chúng luôn được kiểm toàn bộ.
- **Một ngày trong tuần: FULL**, cả chuỗi từ đầu (hoặc từ ranh giới của lần xóa theo hạn lưu trữ gần nhất).
  `yhrm.audit.verify.full-day` = tên ngày (`SUNDAY` mặc định, `MONDAY`…) hoặc `ALL` (FULL mỗi ngày). Giá trị sai
  làm ứng dụng không khởi động được.

Hệ quả: một dòng cũ bị sửa sau lần kiểm nguyên vẹn gần nhất sẽ bị phát hiện chậm nhất ở lần FULL kế tiếp (tối đa 7 ngày).
Muốn kiểm ngay: `POST /api/v1/core/audit/chain/verify` (người có `core.audit.view`) luôn kiểm FULL.

Khi báo cáo không nguyên vẹn: hệ thống ghi sự kiện bảo mật `AUDIT_CHAIN_BROKEN` và thông báo cho người có
`core.audit.view`. Xem báo cáo ở `GET /api/v1/core/audit/chain/verifications`.

## 3. Xóa partition audit theo hạn lưu trữ (CORE-P2-22)

Task `core.AuditRetentionPurge` (cron `yhrm.audit.retention-cron`, mặc định 03:30 ngày 1 hằng tháng) chạy trên kết nối
`yhrm.audit.sealer.*`, tức role `yhrm_audit_sealer`. Nó gọi `audit.purge_partition(partition, plan)`:
- Hàm là `SECURITY DEFINER`, owner `yhrm_owner` (BYPASSRLS, owner của `audit.audit_event`) để đọc mọi tenant và
  DETACH/DROP partition.
- `EXECUTE` chỉ cấp cho `yhrm_audit_sealer`; đã thu hồi khỏi `PUBLIC` và mọi role runtime của module
  (migration `V202612261100__audit_purge_partition_owner.sql`).
- Mỗi lần gọi ghi `audit.retention_purge_log` (append-only).

DBA rà định kỳ:
```sql
select pg_get_userbyid(proowner), prosecdef, proacl from pg_proc
 where oid = 'audit.purge_partition(text, jsonb)'::regprocedure;
```
Kết quả đúng: `yhrm_owner`, `true`, ACL chỉ có `yhrm_owner` và `yhrm_audit_sealer`. Không cấp thêm role nào khác.

## 4. Phân phối thông báo master data (CORE-P2-28)

Sau khi nạp một bản phát hành master data, Core chỉ ghi cho mỗi tenant đang hoạt động một sự kiện
`core.MasterDataReleaseNoticeRequested` vào `core.outbox_event` (một transaction ngắn mỗi tenant). Bus Phase 1 biến mỗi
sự kiện thành **một job** `bus.Deliver` (queue `events`, consumer `core.MasterDataReleaseNotice`) trên `saas.job`. Job
dựng thông báo của đúng tenant đó (tìm tham chiếu tới giá trị bị loại, gửi thông báo). Job lỗi được thử lại theo
back-off (`yhrm.bus.backoff`), quá `yhrm.bus.max-attempts` thì thành DEAD và hiện ở màn vận hành (`/platform/ops`,
replay được sau khi sửa nguyên nhân). Một tenant lỗi không làm chậm hay hỏng tenant khác.

Task hằng ngày `core.MasterDataReleaseNotices` (`yhrm.master-data.notice-cron`, mặc định 01:15 giờ VN) vẫn chạy làm
lưới an toàn: tạo đồng bộ thông báo còn thiếu cho mọi tenant (bản phát hành của 30 ngày gần nhất). Nếu bus tắt
(`yhrm.bus.enabled=false`), thông báo chỉ đến qua task này.
