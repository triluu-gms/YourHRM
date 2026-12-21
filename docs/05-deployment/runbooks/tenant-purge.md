# Runbook: xóa dữ liệu tenant (purge, BR-SAAS-019, D9)

> Trạng thái: bản nháp của Dev2 (2026-12-16), **DevOps review trước khi dùng thật**. Theo quyết định PM D-dev2-11.

## Điều kiện trước khi mở cửa sổ purge

1. Tenant ở trạng thái **TERMINATED**: đã hết thời gian lưu giữ, `purge_due_at` đã qua. TERMINATING là thời gian lưu giữ, chưa được purge (D-dev2-06).
2. Không có legal hold phạm vi TENANT đang hiệu lực (tab "Vòng đời dữ liệu" của tenant trong back-office).
3. Tenant thật (đã từng ACTIVE, không phải sandbox) **đang bị chặn purge**: chờ pháp lý và Architect chốt cách xử lý audit log (D-dev2-08, cờ `yhrm.saas.lifecycle.purge-block-real-tenants=true`). Chỉ trial chưa từng kích hoạt và sandbox được purge.
4. Mọi kho dữ liệu đã triển khai ở môi trường này đều có participant (D-dev2-10). Production đặt `yhrm.saas.lifecycle.purge-required-stores=object-storage,valkey` và thêm `reporting-store` khi kho báo cáo (BR-047) được triển khai. Thiếu participant thì nút phê duyệt trả 409 `purge-store-uncovered`. Adapter object storage production phải hỗ trợ `deletePrefix`, nếu không job sẽ dừng và chuyển sang FAILED.
5. Operator A đã lập kế hoạch (plan) với lý do và mã ticket hợp đồng.

## Các bước

| # | Ai | Việc |
|---|----|------|
| 1 | Ops (2 người) | Tạo change ticket (ví dụ `CHG-2026-118`) để mở cửa sổ purge. Hai người phê duyệt. |
| 2 | DBA | Kiểm tra role: `SELECT rolname, rolsuper FROM pg_roles WHERE rolname IN ('yhrm_owner', 'yhrm_platform');`. Cả hai phải là `rolsuper = false`. Job từ chối chạy nếu một trong hai là superuser (409 `purge-superuser`). |
| 3 | DBA | Mở cửa sổ: `GRANT yhrm_purger TO yhrm_owner;`. pgaudit ghi lại lệnh này. |
| 4 | Operator B (khác A) | Trong back-office: tenant → "Vòng đời dữ liệu" → "Phê duyệt và chạy", nhập mã change ticket. Hệ thống ghi `TENANT_PURGE_APPROVED`, rồi `TENANT_PURGE_STARTED` vào platform audit, cả hai kèm ticket. |
| 5 | Worker | Chạy theo thứ tự: danh tính → các dòng dữ liệu theo từng lô → object storage → participant (cache, kho báo cáo) → kiểm tra không còn dòng nào → tenant chuyển sang PURGED → chứng nhận xóa (`TENANT_PURGE_CERTIFICATE`) → `TENANT_PURGE_FINISHED` kèm ticket. |
| 6 | DBA | **Đóng cửa sổ ngay**: `REVOKE yhrm_purger FROM yhrm_owner;`. Nếu `TENANT_PURGE_FINISHED` có `purgeWindowStillOpen=true`, hoặc log có cảnh báo "yhrm_purger is still granted", nghĩa là chưa revoke. |
| 7 | Operator | Tải chứng nhận xóa và gửi cho liên hệ của chủ tài khoản. Đóng ticket và đính kèm `certificateSha256`. |

## Khi lỗi

- Lần chạy chuyển sang **FAILED** và ghi lỗi. Mọi bước đều idempotent: sửa nguyên nhân, mở lại cửa sổ (bước 3), rồi operator B bấm "Phê duyệt và chạy" lần nữa với ticket. Hệ thống ghi `TENANT_PURGE_RESUMED`.
- `purge window closed`: chưa GRANT, hoặc đã revoke giữa chừng.
- `Rows left after the purge`: một bảng mới có `tenant_id` nhưng không xóa được. Kiểm tra `saas.tenant_data_policy` và FK.

## Những gì được giữ lại sau purge (ghi trên chứng nhận)

- Hồ sơ của nhà cung cấp: hóa đơn, số liệu sử dụng, thuê bao, bên nhận hóa đơn, lịch sử trạng thái, platform audit.
- Log truy cập của nhà vận hành và quyền cấp hỗ trợ (D-dev2-07). Giữ theo tham số `RETENTION.OPERATOR_ACCESS_LOG_YEARS` `[verify-legal]`; chưa có tham số thì giữ.
- `audit.audit_event` của tenant: tạm giữ, chờ D-dev2-08 `[verify-legal]`. Tenant đã có bản sao trong bản xuất offboarding.
- Bản sao lưu mã hóa hết hạn trong `backup-retention-days` (mặc định 35) ngày.
