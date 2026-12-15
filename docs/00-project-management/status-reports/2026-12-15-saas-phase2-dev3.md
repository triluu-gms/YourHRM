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
| BR-SAAS-035 Impersonation | OPEN | | |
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
| D-dev3-03 | BR-SAAS-009 | Tenant Admin có được tự bật/tắt flag không (ngoài opt-in sớm)? | (a) chỉ opt-in như P1; (b) tự bật/tắt mọi flag | (a): flag là công cụ phát hành của nhà cung cấp | (a) | PM |

## Việc tiếp theo

1. BR-SAAS-036 break-glass tự động (yêu cầu + người duyệt thứ hai, ≤ 4 h, log + audit + thông báo tenant ≤ 24 h).
2. BR-SAAS-035 impersonation trong support grant (đồng ý của tenant, chỉ đọc mặc định, chặn phê duyệt/mật khẩu/MFA/phát lương/ký).
3. BR-SAAS-040/041 SSO; 044; 074; 029/030; 028; 022.
