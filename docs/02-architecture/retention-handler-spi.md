# Hướng dẫn SPI `RetentionHandler` (BR-SAAS-082, D-dev2-13)

Quyết định PM D-dev2-13 (a): job lưu trữ chỉ có một, do SaaS sở hữu. **Mỗi module tự cài đặt `RetentionHandler` cho dữ liệu của mình.** SaaS không đọc hay xóa bảng của module khác.

## Ai làm gì

| SaaS (job lưu trữ) | Module chủ dữ liệu (handler) |
|---|---|
| Chính sách lưu trữ (`saas.retention_policy`): thời hạn, mức sàn theo luật, mốc tính, hành động | Xác định bản ghi nào của mình đã quá ngày cắt |
| Tính ngày cắt = ngày chạy − thời hạn, không bao giờ ngắn hơn mức sàn | Thực hiện hành động: PURGE / ANONYMISE / CRYPTO_SHRED / ARCHIVE |
| Legal hold: hold TENANT dừng cả lần chạy, hold CATEGORY bỏ qua nhóm dữ liệu, hold SUBJECT chuyển danh sách chủ thể cho handler | Không đụng tới bản ghi của chủ thể trong `heldSubjects` |
| Chạy thử (dry-run), cờ bật áp dụng toàn cục và cờ theo từng nhóm `apply_enabled` (D-dev2-12), lịch chạy, báo cáo | Chỉ đếm khi `dryRun = true` |

## Cài đặt

```java
@Component
class LabourRecordRetention implements RetentionHandler {
    public String module() { return "hr"; }
    public Set<String> categories() { return Set.of("HR_LABOUR_RECORD"); }
    public Result apply(Request r) {
        // trong TenantContext của tenant (không có người dùng); tự mở transaction của module
        // eligible = số bản ghi có ngày mốc (r.anchorEvent()) < r.cutoff()
        // held     = số bản ghi trong đó thuộc r.heldSubjects()
        // applied  = 0 nếu r.dryRun(), ngược lại là số bản ghi đã xử lý (không gồm bản ghi bị hold)
        return new Result(eligible, applied, held, "chỉ ghi số lượng, không ghi dữ liệu cá nhân");
    }
}
```

Quy tắc:

1. **Chỉ tenant đang gắn** (`TenantContext`). RLS đã chặn sẵn, nhưng câu lệnh vẫn phải lọc theo `tenant_id`.
2. **Idempotent.** Chạy lại không làm thêm gì: bản ghi đã ẩn danh thì không còn được tính là eligible.
3. **Không bao giờ ghi giá trị cá nhân** vào `Result.detail`, log hay sự kiện. Chỉ ghi số lượng.
4. Bản ghi mà luật mới hơn yêu cầu giữ (ví dụ hồ sơ lương ≥ 10 năm) thì không xử lý. Mức sàn do SaaS áp, nhưng nếu module biết điều kiện riêng thì module tự loại trừ.
5. Nhóm dữ liệu (category) phải có trong sổ đăng ký lưu trữ. Thêm nhóm mới thì thêm dòng chính sách toàn cục (migration của module SaaS, phối hợp với DPO).
6. Mặc định job chỉ chạy thử. Muốn áp dụng thật cần cả cờ `yhrm.saas.lifecycle.retention-apply=true` và `retention_policy.apply_enabled = true` của nhóm dữ liệu đó (PO + DPO chốt, D-dev2-12).

## Kiểm thử: dùng lại hợp đồng chung

Kế thừa `vn.yourhrm.support.RetentionHandlerContract` (thư mục test của `app`). Lớp này kiểm tra:

- handler khai báo module và nhóm dữ liệu;
- chạy thử chỉ đếm và không thay đổi gì;
- áp dụng thật chỉ đụng tới bản ghi quá hạn của chủ thể không bị hold, trong đúng tenant đang gắn; chạy lại lần hai không làm gì thêm.

Mỗi module chỉ cần cài đặt bốn hàm `handler()`, `category()`, `seed(tenant)` (ba bản ghi: quá hạn, quá hạn nhưng chủ thể bị hold, còn hạn) và `untouched(tenant, id)`. Xem ví dụ: `backend/src/app/src/test/java/vn/yourhrm/saas/DsrRecordRetentionContractIT.java`.

Hiện tại chỉ có handler `saas` / `PRIVACY_DSR_RECORD`. Các nhóm dữ liệu khác hiện trên báo cáo với trạng thái `NO_HANDLER`, chờ module chủ dữ liệu bổ sung (PM phân công).
