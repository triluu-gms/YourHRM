# SaaS Phase 2 (module 06): kiểm tra tiến độ Dev1..Dev4 và tích hợp nhánh

Ngày: 2026-12-21. Nhánh tích hợp: `saas/p2-integration` (tách từ `pay/pit` 699094c). Chỉ local: không push, không merge vào `pay/pit`/`main`.

## 1. Tiến độ các dev (lần làm việc cuối: 2026-12-16)

| Dev | Nhánh | Commit cuối | Trạng thái khi kiểm tra |
|---|---|---|---|
| Dev1 thương mại & tính phí | `dev1/saas-p2-billing` | b7b66e5 (16/12) | Code đã commit; báo cáo tiến độ sửa chưa commit → đã commit (ab56c4e) |
| Dev2 vòng đời dữ liệu | `dev2/saas-p2-data-lifecycle` | efc74ae (16/12) | Sạch; các việc còn lại chờ nhánh khác |
| Dev3 định danh & operator | `dev3/saas-p2-identity` | bf6d96f (16/12) | D-dev3-15 (extension Keycloak) làm dở, chưa commit → đã hoàn tất, sửa lỗi, thêm IT, commit (25d9f74) |
| Dev4 tích hợp & phân tích | `dev4/saas-p2-integration` | 6fd6de5 (16/12) | Sạch; 11 lỗi `tsc` có sẵn ở FE → sửa trên nhánh tích hợp |

Chi tiết từng BR: báo cáo `2026-12-15-saas-phase2-dev1..dev4.md` trên nhánh của từng dev (đã có trong nhánh tích hợp).

### Bảng BR tổng hợp

| Trạng thái | BR |
|---|---|
| DONE | 004/005, 009, 011, 013, 016, 017, 020 (Dev1); 053 (Dev2); 009, 022, 028 (phần biểu mẫu), 029, 030, 035, 036, 040, 041, 044, 074 (Dev3); 049, 050, 051, 055, 056, 057, 058, 066 (mô phỏng), 068 (mô phỏng) (Dev4) |
| PARTIAL | 006, 010 (thiếu màn soạn gói/bảng giá), 014/015 (NCC HĐĐT thật chờ PO) (Dev1); 018 (People chưa cài `TenantExportContributor`), 019 (adapter S3 production), 082 (handler module, chờ PO+DPO), 048 (SFTP), 031 (chờ DPO/PO) (Dev2) |
| DEFERRED | 047 reporting store (D-dev2-17, chờ PO/R4-04) |

## 2. Việc đã làm hôm nay

### 2.1 Hoàn tất D-dev3-15 (BR-SAAS-040/041) trên nhánh Dev3

- Keycloak: `SsoOnlyPasswordGuard` (user chỉ-SSO bị từ chối bước mật khẩu), mapper `identity_provider`, luồng first-broker-login "yhrm sso link existing" chỉ gọi backend, không bao giờ tạo user; mọi broker dùng luồng này kể cả khi tắt JIT.
- Backend `POST /internal/keycloak/sso-link`: chuỗi bảo mật riêng chỉ nhận token client-credentials của `yhrm-keycloak-callback`.
- **Lỗi sửa:** tra alias broker chạy ngoài `PlatformContext` → mọi lần gọi hợp lệ trả 500 (`NoTenantContextException`). Chỉ phát hiện được nhờ IT mới `KeycloakCallbackIT` (trước đó chỉ có live test cần Keycloak thật).

### 2.2 Gộp 4 nhánh vào `saas/p2-integration`

Thứ tự Dev3 → Dev1 → Dev2 → Dev4. Xung đột chỉ ở danh sách cộng thêm (quyền, i18n, menu/route, mẫu thông báo, cấu hình test), giải quyết bằng giữ cả hai bên. Không trùng số migration giữa các dải (`V20261230/31`, `V20270101/02`).

### 2.3 Các việc "khi rebase" mà các dev ghi lại

| Việc | Kết quả |
|---|---|
| D-dev3-13: gắn `@BlockedDuringImpersonation` | 40 handler của Dev1/Dev2/Dev4 (billing, chuyển sở hữu, offboarding, legal hold, retention, sandbox, API client, webhook, connector, kênh nhắn tin, thiết kế báo cáo/dashboard); `BlockedDuringImpersonationCoverageIT` liệt kê đủ. Thêm `DELETE /billing/trial/sample-data` (không có trong danh sách Dev1, xóa dữ liệu nên chặn). Public API (client máy) không gắn |
| D-dev2-20: `SandboxBillingExclusions` | Bean thật đọc `saas.tenant.is_sandbox` qua pool platform, `@Primary`; IT: sandbox không có dòng usage, lập HĐ bị từ chối `billing-excluded` |
| D-dev2-19: owner nguồn đăng nhập sandbox | Sandbox có Organization riêng trong realm dùng chung, chỉ owner nguồn là thành viên; nguồn DEDICATED bỏ qua (audit `TENANT_SANDBOX_SIGN_IN` với `outcome`) |
| D-dev1-15: OTP điện thoại qua kênh SMS Dev4 | `ProviderSignupTextMessages` (`yhrm.saas.signup.sms=provider`): gửi qua `MessagingProvider` SMS đặt tại VN, brandname + credential của nền tảng (cấu hình). Chưa có tenant nên không dùng kênh của tenant. Mặc định vẫn là stub dev |
| BR-SAAS-013: chỉ số Dev4 cho Dev1 | Nguồn `API_CALL` (`saas.api_usage`), `SMS_SENT`, `ZNS_SENT` (`saas.message` SENT/DELIVERED); `UsageMeteringIT` kiểm |
| BR-SAAS-017: subscription `PAST_DUE` | Quá hạn → PAST_DUE (giữ quyền sử dụng), trả hết → ACTIVE ngay sau commit, job đêm đối chiếu lại. Ghi qua pool saas (row audit của pool platform chỉ nhận operator) |
| FE Dev4 | Sửa 11 lỗi `tsc` (`noUncheckedIndexedAccess`, kiểu `TFunction`) |

### 2.4 Bốn BR còn lại của Dev3 (cùng ngày, trên `saas/p2-integration`)

| Commit | BR | Tóm tắt | Giới hạn |
|---|---|---|---|
| b4b5864 | 029, 030 | Thương hiệu tenant (tên, màu, logo, tên miền gửi thư SPF/DKIM), tên miền riêng (TXT + CNAME, chứng chỉ on-demand qua `/api/v1/public/edge/domain-check`), kiểm tra lại định kỳ, FE `/saas/white-label` | Trang đăng nhập Keycloak và BFF chưa theo tenant; cấu hình edge là việc DevOps; không có mobile/đại lý |
| 7f4e054 | 028 | Bố cục biểu mẫu có phiên bản (nháp → công bố → quay lại), FE `/saas/form-layouts`, thành phần dùng chung `FormLayout`; biểu mẫu người thân của People là biểu mẫu đầu tiên | Mới 1 biểu mẫu; khôi phục mẫu văn bản là việc Core |
| 7f18ebf | 022 | Danh mục cụm và quy trình chuyển tier: diễn tập bắt buộc, ngoài kỳ lương, đóng băng chỉ đọc, đối chiếu số dòng, chuyển/quay lui, audit | Sao chép dữ liệu, chuyển realm là runbook thủ công; chưa định tuyến theo placement; chưa có FE operator |

Test: `WhiteLabelIT`, `FormLayoutIT`, `TierMoveIT`, `WhiteLabelRulesTest`; chạy lại toàn bộ IT `vn.yourhrm.saas.*` + `PermissionCatalogueIT` (145), `ArchitectureTest`, `SchemaMigrationIT`, `BlockedDuringImpersonationCoverageIT`, `IdentityAuditTrailIT`, `PlatformOperationsIT`: **0 lỗi**. Frontend: `tsc` sạch, eslint sạch trên file mới, vitest whitelabel/forms/FormLayout/people family 20/20.

## 3. Kết quả test trên `saas/p2-integration`

- Backend sau gộp: `:modules:saas-platform:test` 120 (10 bỏ qua: live test Keycloak), `:shared:auth:test` 23, `:app:test` các IT `vn.yourhrm.saas.*` + `ArchitectureTest` + `ModularityTest` + `SchemaMigrationIT` + `PermissionCatalogueIT` 164: **0 lỗi**.
- Sau phần ghép nối: `BlockedDuringImpersonationCoverageIT`, `ImpersonationIT`, `TenantSandboxIT`, `UsageMeteringIT`, `KeycloakCallbackIT`, `Billing{Trial,SignupPhone,Invoice,Dunning,Payment,PlanChange,Credit}IT`, `ArchitectureTest`, `ModularityTest`, unit `saas-platform`: đạt.
- Frontend: `tsc --noEmit` sạch; vitest `src/modules/saas`, `src/modules/platform`, `src/app`: 32 file, 244/244.
- Chưa chạy: toàn bộ `:app:test` của các module khác (Core/People/T&A/Payroll) trên nhánh tích hợp; `KeycloakLiveTest`, `KeycloakSsoFlowLiveTest` (cần Keycloak dev).

## 4. Còn lại

### Không bị chặn, có thể làm tiếp

| Việc | BR | Ghi chú |
|---|---|---|
| Theme Keycloak + BFF dùng thương hiệu/tên miền của tenant; màn hình operator tier move; nối thêm biểu mẫu tùy biến ở các module | 029, 030, 022, 028 | Backend đã có (xem §2.4) |
| Màn soạn gói/phiên bản và bảng giá (FE operator), FE HĐ thay thế + hồ sơ thanh toán tenant | 006, 010, 015 | Backend đã có (Dev1) |
| Gửi báo cáo theo lịch qua SFTP | 048 | Nay đã có `IntegrationConnector` của Dev4 (D-dev2-16) |
| Nút "Xuất nền" cho danh sách | 053 | API `/report-exports/lists/{code}` đã có |
| Giới hạn truy vấn phân tích đồng thời dùng Valkey | 049/050 | Trước khi chạy nhiều instance (Dev4) |
| Bỏ danh sách đường dẫn cũ của `ImpersonationGuard` (Core) | 035 | Chỉ khi Core/People/Payroll đã gắn annotation cho phê duyệt, mật khẩu/MFA, chi trả, file ngân hàng, ký |

### Cần module khác (PM phân công story riêng)

People: `TenantExportContributor` (cột P3 `hr`, BR-018 chỉ DONE khi manifest `complete=true`), `RetentionHandler`, `ContactPhones`, comment `pii:` cho cột tên `hr.person`, `TrialSampleData`. Core: `TenantUserDirectory.roleCatalogue`. T&A: `OnboardingSignals` (D-dev3-17 chờ PM).

### Chờ PO / pháp lý / DPO

NCC HĐĐT và cổng thanh toán thật (D-dev1-10/14), dòng ADVANCE/TRUE_UP (D-dev1-04), thời hạn sandbox (D-dev2-21), owner xuất khi TERMINATING (D-dev2-05), job lưu trữ chạy thật (D-dev2-12), che PII sandbox (D-dev2-18), audit sau purge (D-dev2-08), hạn mức API theo gói (D-dev4-04), connector thật (D-dev4-15), reporting store (D-dev2-17).

### Ops / DevOps

Chạy lại `configure-sp8.mjs` trên Keycloak dev, cấp `manage-clients` cho `service-account-yhrm-backend-admin`, rồi chạy hai live test; chặn `/internal/keycloak/**` ở ingress; review runbook purge; adapter S3 production có `deletePrefix` trước lần purge thật.

### Lưu ý repo

`infra/keycloak-extensions/.gradle/` đang bị git theo dõi (cache build). Nên xóa khỏi index và thêm vào `.gitignore` (chưa làm vì ngoài phạm vi).
