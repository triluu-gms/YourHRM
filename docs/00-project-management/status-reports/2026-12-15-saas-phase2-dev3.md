# SaaS Platform Phase 2 – Dev3: Định danh, truy cập operator & tùy biến tenant

- Nhánh: `dev3/saas-p2-identity` (tách từ `pay/pit` d49b3b4). Không push, không merge.
- Dải migration: `V20270101xxxx` (saas). Mỗi file có `SET lock_timeout` + `SET statement_timeout`.
- Frontend: operator console `frontend/src/modules/platform/areas/governance/` (namespace `platform-governance`);
  tenant admin/ESS `frontend/src/modules/saas/areas/access/` (namespace `saas-access`).
- Chạy test: `export JAVA_HOME=/u02/code/jdk25` rồi `cd backend && ./gradlew :modules:saas-platform:test :app:test --tests '<IT>'`;
  frontend: `npx tsc --noEmit -p tsconfig.app.json`, `npx vitest run src/modules/platform/areas/governance src/modules/saas`.
  (Worktree không có `node_modules`: tạo symlink tới `/u02/code/YourHRM/frontend/node_modules`, KHÔNG commit symlink.)

## Trạng thái theo BR

| BR | Trạng thái | Bằng chứng | Còn thiếu |
|---|---|---|---|
| BR-SAAS-009 Feature flag & kill-switch | DONE | Migration `saas/V202701010900__feature_flags.sql` (`saas.feature_flag` [G], `saas.feature_flag_target` [T]); `domain/flag/FlagRules` (thứ tự: kill-switch → quy tắc tenant/nhóm người dùng → toàn cục → ring → gói → ngày công bố → opt-in → % rollout); `FeatureToggleService` (giữ nguyên API US-SAAS-072, config toggle = mặc định của flag); `FlagStore`; `PlatformFeatureFlagsController` `GET/PUT /api/v1/platform/ops/flags`, `POST /{key}/kill-switch`, `PUT/DELETE /{key}/tenants/{tenantId}` (PLATFORM_OPS, bắt buộc lý do, audit `flag.*` trong platform audit chain); cache 30 s + `CacheInvalidation.Kind.FLAGS` ⇒ hiệu lực ≤ 60 s. FE: `/platform/ops/flags` (`FeatureFlagsPage`), lý do mới trên `/saas/feature-toggles`. Test: `FlagRulesTest` (4), `FeatureFlagIT` (2), `PlatformOperationsIT` (7, hồi quy), vitest `governance.test.tsx` | Chưa có module nghiệp vụ nào gọi `FeatureToggles.isOn` (như P1) |
| BR-SAAS-036 Break-glass hai người | DONE | Migration `saas/V202701011000__break_glass.sql` (`break_glass_request` [P]: CHECK người duyệt ≠ người yêu cầu, ≤ 4 h; `break_glass_access` [T] RLS, `notify_due_at ≤ valid_from + 24 h`); `BreakGlassService` (yêu cầu PLATFORM_OPS → duyệt/từ chối bởi PLATFORM_OPS/SECURITY_OFFICER khác người yêu cầu → cửa sổ mở từ lúc duyệt; hủy bởi người yêu cầu; kết thúc bởi một trong hai người; hết hạn bằng job `SupportGrantScheduling`); `SaasSupportGrants.find` nhận token có `support_grant_id` = id yêu cầu chỉ trong tenant được nêu (đọc qua RLS) và trong cửa sổ; mỗi request vào `operator_access_log` (BREAK_GLASS, `operator_session_id` = id yêu cầu) + `audit.audit_event`; SESSION_START/END có tổng hợp; platform audit `support.BreakGlass*`; sự kiện `saas.BreakGlassAccessOpened` → Core `BreakGlassNotifier` (`core.BreakGlassOpened`, vi/en) cho người có `saas.operator_access_log.view`. API `/api/v1/platform/support/break-glass/requests[/{id}/approve|reject|cancel|end]`. FE `/platform/support/break-glass/requests` (`BreakGlassRequestsPage`, vi/en). Test: `BreakGlassIT` (2: hai người, không vượt tenant, READ chặn ghi, approver không dùng được token, thông báo, kết thúc, hết hạn, CHECK DB), `SupportAccessIT` (3, hồi quy), vitest `support.test.tsx` (8) | Ghi lại thủ công kiểu P1 (`POST /break-glass`) vẫn giữ song song; chưa có step-up MFA cho operator realm (chưa có trong P1) |
| BR-SAAS-035 Impersonation | DONE | Migration `saas/V202701011100__impersonation.sql` (`support_grant.allows_impersonation`; `impersonation_session` [T], RLS, ≤ 1 phiên mở/grant). Đồng ý của tenant = duyệt grant có cờ "xem dưới vai trò người dùng" (hiện trong tóm tắt workflow `saas.SUPPORT_GRANT`). `ImpersonationService` (operator của grant, grant đang hiệu lực, user ACTIVE qua `TenantUserDirectory`, chỉ đọc mặc định, ghi chỉ khi grant READ_WRITE; phiên mới thay phiên cũ; kết thúc khi operator dừng hoặc grant đóng). SPI `SupportGrants.impersonation` + `SupportSession.impersonatedUserId`; Core `CoreUserAccountResolver` + `ImpersonationGuard` (chặn ghi khi chỉ đọc; luôn chặn phê duyệt workflow, mật khẩu/MFA/phiên, phát hành/chi trả lương, file ngân hàng, ký); `CoreAuthorizationService` = quyền riêng của user ∩ module của grant, bỏ APPROVE/ADMIN, che theo grant, cache theo (grant, user, mode); `TenantContextFilter` chạy request dưới cả hai danh tính (`app.user_id` = user, `app.operator_id`/`support_grant_id` = operator), header banner `impersonating=`. Audit `IMPERSONATION_ACCESS/_DENIED` (actor = user, operator_id = operator), `operator_access_log` IMPERSONATION + `impersonated_user_id`. API `/api/v1/platform/support/grants/{t}/{g}/impersonation[/end]`. FE: operator `ImpersonationPanel` + cờ trong yêu cầu grant; tenant thấy cờ trong danh sách grant; banner chung `SupportSessionBanner` (AdminLayout) từ header `X-Support-Session`. Test: `ImpersonationIT` (1 kịch bản đầy đủ), `ImpersonationGuardTest` (2), `SupportAccessIT` (hồi quy), vitest `support.test.tsx` (10), `SupportSessionBanner.test.tsx` (2) | Operator nhập mã user (chưa có danh bạ user cho operator); token phiên hỗ trợ thật từ Keycloak (SP-8) vẫn chưa có như P1; banner chưa gắn vào layout ESS |
| BR-SAAS-040 SSO Google/Entra | OPEN | | |
| BR-SAAS-041 SSO SAML/OIDC theo tenant | OPEN | | |
| BR-SAAS-044 Tài khoản đa tenant | OPEN | | |
| BR-SAAS-074 Wizard onboarding | OPEN | | |
| BR-SAAS-029 White-label | OPEN | | |
| BR-SAAS-030 Tên miền riêng | OPEN | | |
| BR-SAAS-028 Tùy biến biểu mẫu/template | OPEN | | |
| BR-SAAS-022 Tier Dedicated (metadata/quy trình) | OPEN | | |

## Cần PM/BA chốt

| ID | BR | Câu hỏi | Các phương án | Đề xuất + lý do | Đang tạm làm | Người chốt |
|---|---|---|---|---|---|---|
| D-dev3-01 | BR-SAAS-009 | "Nhóm người dùng" của feature flag là gì? | (a) mã vai trò Core; (b) danh sách user cụ thể; (c) nhóm riêng của SaaS | (a): đã có SPI `TenantUserDirectory.roleCodes`, không tạo thêm khái niệm nhóm | (a) `feature_flag_target.user_groups` = mã vai trò | BA |
| D-dev3-02 | BR-SAAS-009 | Flag do operator tạo trùng key với toggle cấu hình (US-SAAS-072) thì cái nào thắng? | (a) bản ghi DB thay hẳn cấu hình; (b) gộp từng trường | (a): một nguồn sự thật, dễ giải thích; cấu hình chỉ là mặc định khi chưa có bản ghi | (a) | PM |
| D-dev3-04 | BR-SAAS-036 | Ai được là "người duyệt thứ hai"? | (a) PLATFORM_OPS hoặc SECURITY_OFFICER khác người yêu cầu; (b) chỉ SECURITY_OFFICER | (a): ca trực sự cố thường chỉ có ops; DB vẫn chặn tự duyệt | (a) | PM |
| D-dev3-05 | BR-SAAS-036 | Thông báo tenant "trong 24h": gửi ngay khi duyệt hay gom sau sự cố? | (a) ngay khi duyệt; (b) sau khi kết thúc, ≤ 24 h | (a): minh bạch, đơn giản; vẫn lưu `notify_due_at` để đổi sang (b) | (a) | BA |
| D-dev3-06 | BR-SAAS-035 | "Đồng ý của tenant" cho mạo danh lấy ở đâu? | (a) cờ trong yêu cầu grant, tenant duyệt cùng grant; (b) duyệt riêng từng lần mạo danh từng user; (c) cài đặt tenant bật/tắt chung | (a): một bước duyệt, có trong workflow sẵn có; (b) chậm khi hỗ trợ khẩn | (a) | BA |
| D-dev3-07 | BR-SAAS-035 | Danh sách thao tác bị chặn khi mạo danh có đủ chưa (phê duyệt, mật khẩu/MFA, phát hành/chi trả lương, ký)? Có chặn cả xuất dữ liệu? | (a) như BR + file ngân hàng; (b) thêm xuất dữ liệu | (a) theo BR; xuất vẫn ghi log EXPORT | (a) | BA |
| D-dev3-08 | BR-SAAS-035 | Operator có được mạo danh người giữ vai trò Owner/Admin? | (a) có (vẫn bị chặn thao tác nhạy cảm); (b) không | (a): sự cố thường gặp ở admin; quyền đã bị cắt theo grant | (a) | BA |
| D-dev3-03 | BR-SAAS-009 | Tenant Admin có được tự bật/tắt flag không (ngoài opt-in sớm)? | (a) chỉ opt-in như P1; (b) tự bật/tắt mọi flag | (a): flag là công cụ phát hành của nhà cung cấp | (a) | PM |

## Việc tiếp theo

1. BR-SAAS-040/041 SSO OIDC/SAML theo tenant (Keycloak brokering, ánh xạ claim, JIT link, "chỉ SSO" theo nhóm).
2. BR-SAAS-044; 074; 029/030; 028; 022.
