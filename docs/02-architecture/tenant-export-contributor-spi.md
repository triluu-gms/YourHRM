# Hướng dẫn SPI `TenantExportContributor` (BR-SAAS-018, NFR-SAAS-019, D-dev2-02)

Bản xuất toàn bộ dữ liệu tenant khi rời dịch vụ (P8a) do SaaS sở hữu: SaaS đọc mọi bảng có `tenant_id` của mọi schema module qua `saas.export_tenant_rows` (SECURITY DEFINER, một tenant), ghi JSON Lines, từ điển dữ liệu, tài liệu và manifest, rồi mã hóa cả gói. Nền tảng **không đọc được** hai loại cột:

- cột `bytea` (ciphertext `*_enc`, blind index `*_bidx`, tệp staging);
- cột có comment `pii:P3` (CCCD, MST, số tài khoản...).

Quyết định D-dev2-02 (b): **mỗi module tự cung cấp giá trị rõ của các cột đó** qua SPI `vn.yourhrm.saas.api.TenantExportContributor`. Cột không có contributor bị bỏ khỏi gói và ghi vào `omittedColumns`; BR-SAAS-018 chỉ xong khi bản xuất `complete = true`.

## Ai làm gì

| SaaS (lõi export) | Module chủ dữ liệu (contributor) |
|---|---|
| Danh sách bảng (`saas.tenant_data_tables()`), cột xuất được (`saas.tenant_export_columns()`) | Khai báo bảng (`schema.table`, phải có cột `id`) và các cột mình giải mã |
| Đọc theo trang 5.000 dòng (theo `id`), gọi `values(tenantId, rowIds)` một lần mỗi trang, trong `TenantContext` của tenant (không có người dùng, purpose `tenant-export`) | Tự mở transaction của module, giải mã bằng khóa của mình, trả `rowId → (cột → giá trị rõ)` |
| Ghép giá trị vào dòng JSON dưới đúng tên cột (`ExportRowMerger`), ghi `decryptedColumns` / `omittedColumns` / `complete` vào manifest **và** vào `saas.tenant_export` (`complete`, `omitted_columns`, `decrypted_columns`) | Không bao giờ trả dòng của tenant khác, dòng không được hỏi, hay cột không khai báo |
| Mã hóa gói, giao mật khẩu (step-up / operator có lý do), audit | Không ghi giá trị vào log, event, exception |
| Báo cáo độ phủ cho operator: `GET /api/v1/platform/tenant-exports/coverage` (`TenantExportCoverage`) | — |

## Cài đặt

```java
@Component
class PersonExportContributor implements TenantExportContributor {
    public String table() { return "hr.person"; }
    public Set<String> columns() { return Set.of("national_id_enc", "tax_code_enc"); }
    public Map<UUID, Map<String, Object>> values(UUID tenantId, Collection<UUID> rowIds) {
        // TenantContext đã gắn tenantId; mở transaction của People (RLS lọc theo tenant)
        // đọc ciphertext của rowIds, giải mã bằng DataKeys của People
        // trả về: id -> {"national_id_enc": "001234567890", "tax_code_enc": "8001234567"}
    }
}
```

Quy ước:

- Giá trị rõ được ghi **dưới tên cột gốc** (ví dụ `national_id_enc` chứa số CCCD rõ). Từ điển dữ liệu đánh dấu cột đó `decrypted: true`.
- Cột blind index (`*_bidx`, bytea hay text) **không xuất** (SAAS-P2C-01): nền tảng tự loại, lý do `BLIND_INDEX`; module **không** cung cấp (coverage báo `EXCLUDED_AND_SUPPLIED BLIND_INDEX`).
- Bảng không có cột `id` không nhận contributor (`TABLE_WITHOUT_ID`): nếu bảng có cột P3, cần thêm `id` hoặc chuyển cột sang bảng có `id`.
- Một cột chỉ một contributor (`COLUMN_ALSO_SUPPLIED_BY`).

## Cột "không xuất theo thiết kế" (SAAS-P2C-01/02)

Bí mật không bao giờ vào bản xuất, bất kể kiểu cột. Module khai báo cột của **schema mình** với lý do trong danh sách đóng `vn.yourhrm.saas.api.TenantExportExclusion`:

| Lý do | Dùng cho |
|---|---|
| `BLIND_INDEX` | mọi `*_bidx` – nền tảng tự nhận, không khai báo |
| `SUBJECT_SECRET` | bí mật của chủ thể mà HR không được thấy (mật khẩu phiếu lương `pay.payslip_delivery_preference.pdf_password_enc`) |
| `SECURITY_SECRET` | băm bí mật link/token (`rec.candidate_portal_token.secret_sha256`), khóa ký bọc (`rec.portal_signing_key.wrapped_key`), DEK bọc, passphrase, credential nhà cung cấp |
| `TRANSIENT_STAGING` | dữ liệu import tạm (`core.import_row.payload_enc`, CORE-P2C-15) |

Hai cách khai báo:

```java
// bảng có cột cần giải mã: trên contributor, tên cột trần của table()
@Override public Map<String, TenantExportExclusion> excludedColumns() {
    return Map.of("secret_col", TenantExportExclusion.SECURITY_SECRET);
}
// bảng không có cột cần giải mã: bean riêng, tên đầy đủ schema.table.column
@Component class MyExclusions implements TenantExportExclusions {
    public Map<String, TenantExportExclusion> excludedColumns() {
        return Map.of("core.import_row.payload_enc", TenantExportExclusion.TRANSIENT_STAGING);
    }
}
```

Nền tảng truyền danh sách cột loại trừ vào `saas.export_tenant_rows(tenant, table, after, limit, excluded text[])` nên cột text bí mật cũng không ra; manifest ghi `excludedColumns` (mỗi bảng, `{column, reason}`) và `excludedColumnsCount`; `saas.tenant_export.excluded_columns` (jsonb). `complete` chỉ tính `omittedColumns`. Coverage báo lỗi: `TABLE_OF_ANOTHER_MODULE`, `UNKNOWN_TABLE`, `TABLE_NOT_EXPORTED`, `UNKNOWN_COLUMN`, `INVALID_COLUMN_NAME`, `COLUMN_OF_ANOTHER_TABLE`, `INVALID_REASON`, `BLIND_INDEX_ONLY_FOR_BIDX`, `EXCLUDED_AND_SUPPLIED` (cột loại trừ vẫn không ghi), `EXCLUDED_TWICE`.

## Kiểm thử

1. Hợp đồng dùng chung: `backend/src/app/src/test/java/vn/yourhrm/support/TenantExportContributorContract.java`. Module kế thừa, cài `contributor()` và `seed(tenant)` (một dòng với mọi cột được cung cấp và giá trị rõ mong đợi). Hợp đồng kiểm:
   - bảng thuộc bản xuất, có `id`; mọi cột tồn tại và là cột nền tảng không đọc được;
   - gọi như worker (TenantContext, không user) trả đúng giá trị rõ của dòng được hỏi;
   - dòng của tenant khác, dòng không được hỏi: không trả; trang rỗng: rỗng.
2. `TenantExportCoverageIT` (SaaS) chạy với mọi contributor đã đăng ký: không được có `problems`.
3. `TenantDataLifecycleIT` kiểm `complete` / `omitted_columns` của dòng export khớp với manifest.

## Trạng thái (2026-12-29)

Chưa module nào cài contributor. Các cột còn thiếu xem trực tiếp ở endpoint coverage (hoặc màn console "Vòng đời dữ liệu" → "Độ phủ bản xuất"). Phân công: People (`hr.*`), Payroll (`pay.*`), T&A (`att.*`), Recruitment (`rec.*`), Core (`core.*`).
