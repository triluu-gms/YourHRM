# Runbook: che dữ liệu `hr` trên bản sao non-prod (NFR-PPL-005, PPL-P2C-15)

> Trạng thái: bản nháp của R2-Dev5 (2026-12-30) theo quyết định PPL-P2C-15 (decision-log §21). **DPO `[DPO]` xác nhận quy trình trước khi cấp bản sao đầu tiên.** DevOps review trước khi dùng thật.

Script: `database/postgresql/scripts/mask_nonprod_hr.sql`. Script chỉ che schema `hr`. Hủy khóa của chủ thể dữ liệu (`saas.subject_key`) trên bản sao là việc của script SaaS; làm xong bước đó thì mọi ciphertext còn lại không giải mã được.

## Ai được chạy

- **Chỉ đội vận hành nền tảng (DBA).** Script không nằm trong ứng dụng, không cấp cho người dùng tenant, không có màn hình.
- Mỗi lần chạy phải có **phiếu thay đổi**, ghi: tenant (hoặc "mọi tenant"), môi trường đích (staging / UAT / dev / perf), người yêu cầu, người duyệt.
- Không ghi vào chuỗi audit của tenant: bản sao không phải thay đổi nghiệp vụ, và audit ghi vào một bản sao sắp bị sửa thì không có giá trị chứng cứ. **Bằng chứng** là phiếu thay đổi cùng kết quả kiểm tra cuối của script (dòng `NOTICE: hr masked for ...` và không có lỗi `Masking incomplete`). Cả hai lưu ở hệ thống phiếu của vận hành.

## Lương

- **Mặc định che lương.** Script nhân lương thỏa thuận (`base_salary_amount`, `agreed_net_amount`) với hệ số 0,8–1,2 theo từng employment, rồi làm tròn đến triệu.
- Giữ lương thật chỉ khi đặt rõ `yhrm.mask_salary = 'off'`. Chỉ dùng cho bản sao kiểm thử hiệu năng hoặc đối soát nội bộ, và phiếu thay đổi phải có **phê duyệt của chủ sở hữu dữ liệu** (tenant). Mọi giá trị khác, kể cả không đặt, đều che lương.
- Có `off` thì script vẫn che P3, tên, ngày sinh, liên hệ và địa chỉ như bình thường.

## Các bước

| # | Ai | Việc |
|---|---|---|
| 1 | Người yêu cầu | Mở phiếu thay đổi: tenant, môi trường đích, lý do. Cần giữ lương thật thì đính kèm phê duyệt của tenant. |
| 2 | DBA | Khôi phục bản sao lưu production vào môi trường đích, **đã tách khỏi prod** (không replication, không dùng chung bucket hay khóa KMS với prod). Chưa mở kết nối cho ứng dụng hoặc người dùng. |
| 3 | DBA | Chạy script bằng owner của schema (hoặc superuser):<br>`psql "$NONPROD_URL" -v ON_ERROR_STOP=1 -c "set yhrm.mask_confirm = 'NON-PROD-COPY'" [-c "set yhrm.mask_tenant_id = '<uuid>'"] -f database/postgresql/scripts/mask_nonprod_hr.sql`<br>Chỉ thêm `-c "set yhrm.mask_salary = 'off'"` khi phiếu có phê duyệt ở bước 1. |
| 4 | DBA | Chạy script che dữ liệu của SaaS (hủy khóa chủ thể của bản sao). |
| 5 | DBA | Chép output của psql (NOTICE cuối, không có lỗi) vào phiếu, rồi đóng phiếu. |
| 6 | DBA | Mở kết nối cho môi trường đích. |

## An toàn

- Script từ chối chạy khi thiếu `yhrm.mask_confirm = 'NON-PROD-COPY'`, hoặc khi tên database giống production (`prod`, `production`).
- Script chạy trong một giao dịch. Lỗi ở bất kỳ bước nào thì rollback toàn bộ. Chạy lại nhiều lần vẫn cho cùng kết quả.
- Trigger audit / touch / bi-temporal bị bỏ qua (`session_replication_role = replica`), nên cần quyền owner hoặc superuser.
- Test: `MaskNonProdHrIT` (che một tenant, từ chối khi thiếu xác nhận, che lương mặc định, chỉ giữ lương khi `off`).
