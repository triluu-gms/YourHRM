# SP-8: Keycloak đa tenant (kết quả spike)

| | |
|---|---|
| Ngày | 2026-12-09 |
| Phạm vi (architecture-overview §SP-8) | Organizations, step-up theo ACR, MFA bằng TOTP và OTP qua e-mail, OTP cho người đã nghỉ việc, 500 organization, tự động hóa bằng admin API |
| Môi trường | Keycloak 26.3.5 (`quay.io/keycloak/keycloak:26.3`, `start-dev`, H2), Mailpit, realm `yourhrm` |
| Kết luận | **Đạt.** Các flow hoạt động end-to-end và admin API tự động hóa được. Mỗi tenant được chính sách mật khẩu, khóa tài khoản và phiên riêng là phần **không** đạt nếu chỉ dùng tính năng có sẵn của Keycloak (xem §4). |

## 1. Đã làm

| Hạng mục | Nơi lưu |
|---|---|
| Extension `yhrm-email-otp`: authenticator gửi mã một lần qua e-mail. Mã lưu dạng băm SHA-256 có salt trong auth session; hiệu lực 300 giây; tối đa 5 lần nhập sai; gửi lại sau 60 giây; e-mail hiển thị đã che bớt. Kèm theme `yourhrm` (form nhập mã và e-mail vi/en) | `infra/keycloak-extensions/` (build: `backend/gradlew -p infra/keycloak-extensions jar`); jar được mount vào `/opt/keycloak/providers` |
| Cấu hình realm qua admin API (idempotent) | `infra/docker/keycloak/configure-sp8.mjs`, gọi từ `scripts/dev-reset.{sh,ps1}`. Gồm: bật Organizations; SMTP tới Mailpit; theme; locale vi/en; `acr.loa.map`; `unmanagedAttributePolicy=ADMIN_EDIT`; client `yhrm-backend-admin`; browser flow `yhrm browser` |
| Kiểm tra end-to-end trên trang đăng nhập thật (authorization code + PKCE, đọc mã từ Mailpit) | `infra/docker/keycloak/verify-sp8.py`: **4 kịch bản PASSED** (§2) |
| Đo tải Organizations | `infra/docker/keycloak/sp8-org-scale.py` (§3) |
| Hai adapter Keycloak của SaaS chạy với Keycloak thật | `KeycloakLiveTest` (bật bằng `-Dyhrm.keycloak.live=http://localhost:8180`): **PASSED** |

Cấu trúc browser flow `yhrm browser`:

```
Cookie                                                    ALTERNATIVE
yhrm forms                                                ALTERNATIVE
  Username form (login_hint điền sẵn)                     REQUIRED
  yhrm former employee        [yhrm_login_mode = EMAIL_OTP]
    YourHRM e-mail one-time code                          REQUIRED   ← yếu tố duy nhất (US-SAAS-027)
  yhrm employee               [yhrm_login_mode ≠ EMAIL_OTP]
    yhrm level 1              [LoA 1]
      Password form                                       REQUIRED
      yhrm MFA by role        [yhrm_mfa_required = true]  → TOTP | OTP e-mail
    yhrm level 2              [LoA 2, max-age 300 s]      → TOTP | OTP e-mail   ← step-up
```

## 2. Kết quả kiểm tra (verify-sp8.py)

| Kịch bản | Kết quả |
|---|---|
| Nhân viên đăng nhập thường | Không bị hỏi mã; `acr = basic` |
| Step-up (`acr_values=step-up`, `max_age=0`, do BFF gửi) | Password, rồi mã e-mail (mã sai bị từ chối, mã đúng được chấp nhận); `acr = step-up`; `auth_time` mới. People, Payroll, reporting và SaaS đều chấp nhận `step-up` |
| MFA theo vai trò (`yhrm_mfa_required=true` do SaaS đặt) | Password, rồi mã |
| Người đã nghỉ việc (`yhrm_login_mode=EMAIL_OTP`, không có password) | `login_hint` điền sẵn e-mail cá nhân; không có form password; chỉ cần mã |

## 3. Organizations: đo tải (500 organization, Keycloak dev H2, mem limit 768 MB)

| Thao tác | Kết quả |
|---|---|
| Tạo 500 organization (alias, domain, thuộc tính `yhrm_tenant_id`) | 6,8 s; p50 12 ms, p95 17 ms |
| Tra cứu theo thuộc tính (`q=yhrm_tenant_id:<id>&exact=true`, adapter gọi ở mỗi lần thao tác) | p50 12 ms, p95 19 ms |
| Duyệt toàn bộ danh mục (trang 100) | 0,8 s |
| Thêm thành viên | 18 ms |

Bộ nhớ Keycloak sau khi đo: khoảng 540 MB trên giới hạn 768 MB. Các con số này đo trên H2; cần đo lại trên PostgreSQL ở môi trường staging.

## 4. Phát hiện

**Lỗi tìm ra và đã sửa** (test dùng mock server không phát hiện được các lỗi này):
1. Realm hiện có tắt *unmanaged attributes*, nên Keycloak âm thầm bỏ `yhrm_login_mode` và `yhrm_mfa_required`. Hậu quả: MFA theo vai trò và đăng nhập cho người nghỉ việc không có tác dụng. Đã đặt `ADMIN_EDIT`.
2. Keycloak 26 bắt buộc mỗi Organization phải có ít nhất một domain. `KeycloakIdentityProvisioning.createOrganization` không gửi domain nên bị trả 400. Đã sửa bằng domain giả `<slug>.tenants.yourhrm.invalid`, chưa xác minh (cấu hình `yhrm.saas.identity.keycloak.org-domain-suffix`).
3. Phần khởi tạo tenant ghi thuộc tính `tenant_id`, trong khi adapter identity tìm theo `yhrm_tenant_id`. Hậu quả: mọi thao tác identity trên tenant mới khởi tạo đều trả 404. Đã thống nhất dùng `yhrm_tenant_id`.
4. `KeycloakIdentityProvider` tạo user mà không gửi bearer token, nên bị trả 401. Đã sửa.
5. Realm dev `yourhrm-ops` có mô tả client dài hơn 255 ký tự, khiến Keycloak không khởi động được. Đã rút gọn.
6. Volume `keycloak-data` có sẵn không nhận các thay đổi mới trong `realm-*.json`, vì `--import-realm` bỏ qua realm đã tồn tại. `configure-sp8.mjs` giải quyết việc này cho realm tenant.

**Giới hạn của Keycloak, cần quyết định:**
- **Chính sách mật khẩu, khóa tài khoản và phiên chỉ đặt được cho cả realm**, không theo Organization. Hiện SaaS ghi chính sách của tenant vào thuộc tính Organization, nhưng Keycloak không thực thi các thuộc tính đó. Các phương án:
  - (a) Đặt một mức sàn chung cho cả realm, là chính sách chặt nhất mà sản phẩm cam kết. Tenant chỉ được chọn trong giới hạn sàn này. Rẻ nhất và đề xuất cho P1.
  - (b) Viết extension `PasswordPolicyProvider` hoặc validator đọc thuộc tính Organization. Khoảng 3–5 ngày công.
  - (c) Mỗi tenant dedicated dùng một realm riêng. **Đã làm (2026-12-09), xem §5.** Tenant SHARED vẫn ở realm chung; chính sách của chúng vẫn chỉ là thuộc tính Organization, và cấu hình của realm `yourhrm` là mức sàn (a).
- **MFA theo vai trò** hiện vẫn ra `acr = basic`, vì yếu tố thứ hai nằm trong nhánh LoA 1. Thao tác step-up vẫn hỏi lại mã. Điều này chấp nhận được, nhưng nếu muốn người dùng đã MFA được tính là LoA 2 thì phải tách flow.
- **ACR:** ADR-0005 dùng các mức `1/2/3`, còn spike dùng tên `basic`/`step-up` qua `acr.loa.map`, vì các setting có sẵn của People và Payroll đang chấp nhận `step-up` và `mfa`. Mức 3 ("MFA trong 5 phút") được thực hiện bằng `max_age=0` cộng với kiểm tra `auth_time` ở backend. **Cần cập nhật ADR-0005 cho khớp.**
- **Direct grant** (form đăng nhập của BFF dev) bỏ qua browser flow: không có MFA và không có OTP. Chỉ chấp nhận ở môi trường dev. Hrm-bff thật phải dùng redirect, và client `yourhrm-web` phải tắt *direct access grants* ngoài dev.
- **OTP qua e-mail là extension tự viết.** Keycloak 26.3 chưa có sẵn authenticator này. Khi nâng cấp Keycloak cần kiểm tra lại: nếu bản mới có sẵn thì thay thế. Cần đưa vào danh sách thư viện phụ thuộc phải rà soát bảo mật.
- **Mã khôi phục** (`auth-recovery-authn-code-form`) và WebAuthn chưa được bật. Có thể thêm làm lựa chọn thứ ba trong nhóm yếu tố thứ hai.
- **Realm operator (`yourhrm-ops`)** chưa có MFA và allow-list IP (US-SAAS-013). Có thể dùng lại cách làm của flow này, và làm trước khi đưa lên môi trường chung.
- **Brokering IdP theo Organization** (P2, R2-04) chưa được thử.

## 5. Phương án (c): realm riêng cho tenant DEDICATED

| Hạng mục | Cách làm |
|---|---|
| Lưu realm | `saas.tenant.identity_realm` (migration `saas/V202612180900`): `yhrm-t-<slug>`, chỉ khi `tier = DEDICATED`, duy nhất; NULL = realm chung. Đọc qua SPI `shared.common.tenancy.TenantRealms` (`SaasTenantStates`, cache 15 s) |
| Khởi tạo | Wizard nhận `"tier":"DEDICATED"` (và `clusterId` tùy chọn). Bước IDENTITY của saga tạo realm rồi mới tạo Organization và mời owner **trong realm đó**. Rollback xóa realm và trả lại tên realm (`identity_realm = NULL`) |
| Realm được tạo thế nào | Partial export của `yourhrm` (flow `yhrm browser`, OTP e-mail, theme, locale, `acr.loa.map`, user profile `ADMIN_EDIT`, event, client, role, client scope), bỏ: user, Organization, IdP, khóa ký (Keycloak sinh khóa mới), mọi `id`, client service account (`yhrm-backend-admin`), secret bị che (Keycloak sinh lại), mật khẩu SMTP bị che (lấy từ `yhrm.saas.identity.keycloak.realm-admin.smtp-password` nếu có). Claim `tenant_id` của client đăng nhập được cố định bằng tenant id (mapper hardcoded): realm chỉ có một tenant |
| Ai quản trị | Client `yhrm-realm-admin` của realm `master` (client credentials, role `create-realm`). Keycloak cấp cho người tạo realm các role quản trị của realm đó, nên client này **không** cần role `admin` của master. `yhrm-backend-admin` cần thêm `view-clients` để partial export |
| Chính sách | `IdentityProvider.applyPolicy` ghi thẳng vào realm của tenant (`passwordPolicy`, brute force, SSO idle/max): Keycloak thực thi. Mọi thao tác identity khác đi vào realm của tenant đang gắn trong `TenantContext` |
| Resource server | `yhrm.auth.jwt.dedicated-issuer-prefix` (vd `https://id.yourhrm.vn/realms/yhrm-t-`): nhận thêm token của mọi realm khớp tiền tố (`JwtIssuerAuthenticationManagerResolver`, JWKS mỗi issuer được cache). `TenantContextFilter` từ chối (403 `wrong-realm`) token mà issuer không phải realm của tenant mà token nêu: tenant dedicated chỉ nhận realm của mình; tenant shared không bao giờ nhận realm `yhrm-t-*` |
| BFF dev | `POST /bff/login {realm}` / `GET /bff/login?realm=…` / `/login?realm=yhrm-t-<slug>`; refresh và step-up đi về realm của phiên |
| Kiểm tra | `KeycloakIdentityProvisioningTest` (biến đổi realm mẫu), `KeycloakIdentityProviderTest` (định tuyến realm, policy), `TenantRealmCheckTest` (issuer ↔ tenant), `TenantLifecycleIT` (saga DEDICATED, rollback, token sai realm), `KeycloakLiveTest.aDedicatedTenantGetsItsOwnRealmWithItsOwnPolicy` trên Keycloak thật: **PASSED** |

**Đồng bộ cấu hình realm dedicated** (job `DedicatedRealmSyncService`, port `RealmTemplateSync`, adapter `KeycloakRealmTemplateSync`): sửa realm `yourhrm` (chạy `configure-sp8.mjs`, đổi theme, flow…) giờ lan sang mọi realm `yhrm-t-*`.

| | |
|---|---|
| Đồng bộ | User profile; required actions (đăng ký nếu thiếu); mọi login flow tùy biến; client đăng nhập (URL, công tắc flow, attribute, protocol mapper); theme, locale, `acr.loa.map`, SMTP (giữ mật khẩu của realm), event, OTP policy, binding của flow |
| Không bao giờ đồng bộ | Chính sách mật khẩu, brute force, phiên SSO (của tenant); display name; mapper `tenant_id`; user, khóa, Organization, IdP |
| Phát hiện lệch | Dấu vân tay SHA-256 của phần cấu hình trên (JSON chuẩn hóa, khóa sắp xếp; có số phiên bản định dạng `realm-sync/1`). Mỗi realm dedicated lưu dấu vân tay đã áp dụng trong attribute `yhrm_template_fingerprint`; realm mới tạo được ghi luôn, nên không bị đồng bộ thừa |
| Flow không bị gián đoạn | Flow được dựng lại **bên cạnh** bản đang dùng với tên `<alias> ~<hash 8 ký tự của nội dung flow>` (Keycloak không cho `@`, `#`, `(` trong alias), rồi một lần cập nhật realm duy nhất đổi binding và ghi dấu vân tay; sau đó mới xóa bản cũ. Flow cùng nội dung đang được dùng thì giữ nguyên; bản dở dang chưa được gắn của lần chạy lỗi trước thì bị xóa và dựng lại |
| Khi nào chạy | Hằng đêm `yhrm.saas.identity.realm-sync.cron` (mặc định 02:45 giờ VN, `…realm-sync.enabled`); operator PLATFORM_OPS: `GET /api/v1/platform/ops/identity-realms` (trạng thái), `POST …/identity-realms/sync` `{tenantId?, force?}`; console: trang Bảo trì, thẻ "Realm định danh của tenant dedicated" |
| An toàn | Từng realm một, dưới advisory lock theo realm (nhiều instance không chạy chồng); realm lỗi không dừng các realm khác; mỗi lần đồng bộ / lỗi ghi `IDENTITY_REALM_SYNCED` / `IDENTITY_REALM_SYNC_FAILED` vào `saas.platform_audit_event` |
| Kiểm tra | `KeycloakRealmTemplateSyncTest` (dấu vân tay bỏ qua policy, mật khẩu SMTP, thứ tự khóa), `TenantLifecycleIT.theDedicatedRealmsAreSyncedWithTheSharedRealm` (API, audit, lỗi, MISSING, quyền), `KeycloakLiveTest.theRealmSyncBringsADriftedDedicatedRealmBackToTheTemplate` trên Keycloak thật: **PASSED** |

Phát hiện khi chạy trên Keycloak thật:
- Keycloak đánh giá quyền admin theo **role nằm trong token**. Token của `yhrm-realm-admin` lấy trước khi tạo realm không có quyền trên realm mới (403). Adapter bỏ token cache ngay sau khi tạo realm và thử lại một lần với token mới khi gặp 403 ở realm dedicated.
- Mỗi realm dedicated thêm khoảng 18 role của client `<realm>-realm` vào token của `yhrm-realm-admin`; với vài chục realm vẫn ổn, nhưng hàng trăm realm sẽ làm token rất lớn. Đây là giới hạn chấp nhận được cho tier dedicated (ít khách lớn); nếu cần nhiều hơn thì đổi sang fine-grained admin permissions v2.

Purge (P8), bước định danh: `TenantIdentityPurgeService`, gọi qua `POST /api/v1/platform/tenants/{id}/purge/identity` với body `{"reason"}` và vai trò PLATFORM_OPS; console có nút ở trang tenant.
- Chỉ chạy khi tenant đã TERMINATED. Tenant TERMINATING còn có thể quay lại ACTIVE nên không mất đăng nhập.
- DEDICATED: xóa realm `yhrm-t-<slug>` cùng mọi user, credential, phiên và Organization trong realm đó. Bước này giữ advisory lock của job sync, nên job sync không ghi vào realm đang bị xóa.
- SHARED: tìm Organization của tenant trong realm chung theo thuộc tính `yhrm_tenant_id`.
  - Đọc hết danh sách thành viên trước khi xóa.
  - User chỉ thuộc Organization này bị xóa, kèm credential và phiên.
  - User còn thuộc Organization khác (`/organizations/members/{id}/organizations`) được giữ lại và chỉ mất tư cách thành viên khi Organization bị xóa.
  - Cuối cùng xóa Organization.
  - Kết quả trả về `organizationId`, `usersDeleted`, `usersKept`. Nếu không còn Organization thì trả `NO_ORGANIZATION` và vẫn đánh dấu là đã xong.
- `identity_realm` giữ nguyên tên realm để đưa vào chứng nhận purge; `identity_purged_at` ghi thời điểm xóa (migration `saas/V202612181000`; `V202612181100` bỏ điều kiện "phải có realm riêng").
- Ghi platform audit kèm lý do: `IDENTITY_REALM_DELETED`, `IDENTITY_ORGANIZATION_DELETED` (chỉ ghi số lượng, không ghi user) hoặc `IDENTITY_PURGE_FAILED`.
- Idempotent: realm hoặc Organization đã mất (404) được tính là đã xóa; chạy lại thì trả `ALREADY_DELETED`. Khi lỗi, trả `FAILED` và giữ nguyên trạng thái; lần chạy sau làm nốt phần còn dở.

Đóng đăng nhập (P8 "login blocked"): realm của tenant đi theo trạng thái tenant, do `TenantLifecycleService.transition` xử lý.
- Khi tenant vào TERMINATING (hoặc TERMINATED), `logout-all` kết thúc mọi phiên và đẩy not-before, rồi realm được đặt `enabled=false`. Keycloak khi đó trả `403 Realm not enabled` ở token endpoint (đã kiểm trên Keycloak 26).
- Khi tenant quay lại ACTIVE, realm được bật lại.
- SUSPENDED (kể cả LOCKED) vẫn để realm mở, vì chủ tenant còn phải đăng nhập được.
- Keycloak được gọi trong transaction của lần chuyển trạng thái. Nếu Keycloak lỗi thì lần chuyển bị từ chối (502 `identity-provider-unavailable`) và không có gì thay đổi.
- Nếu commit lỗi sau khi đã gọi Keycloak, job sync realm đưa realm về đúng trạng thái và ghi audit với `reconciled=true`. Báo cáo sync có thêm cột `enabled`.
- Platform audit ghi `IDENTITY_REALM_DISABLED` / `IDENTITY_REALM_ENABLED`.
- Lần chuyển trạng thái dùng chung advisory lock với job sync và bước purge.
- Không áp dụng khi rollback provisioning (realm bị xóa) hoặc khi realm đã bị purge.
- Tenant SHARED không tắt được realm dùng chung (`IdentityProvisioning.setOrganizationSignIn`).
  - Khi đóng, mỗi thành viên của Organization chỉ thuộc tenant này bị đặt `enabled=false`, gắn thuộc tính `yhrm_closed_by_tenant=<tenantId>`, rồi bị kết thúc phiên (`/users/{id}/logout`).
  - Thành viên còn thuộc Organization khác vẫn mở và được đếm vào `accountsLeftOpen`.
  - Tài khoản đã bị khóa từ trước vì lý do khác (người nghỉ việc) được giữ nguyên và không bị mở lại.
  - Khi mở, chỉ bật lại những tài khoản mang dấu của chính tenant này.
  - Phải PUT lại toàn bộ representation của user, vì Keycloak thay toàn bộ attributes bằng phần được gửi lên.
  - Nếu đóng lỗi giữa chừng, các tài khoản đã đóng được mở lại (best effort) và lần chuyển trạng thái bị từ chối (502).
  - Audit `IDENTITY_SIGN_IN_CLOSED` / `IDENTITY_SIGN_IN_OPENED` ghi số tài khoản đã đổi và số còn mở.
  - Số lời gọi Keycloak tăng theo số thành viên (khoảng 4 lời gọi mỗi user), chạy đồng bộ trong transaction chuyển trạng thái.

Còn mở:
- Job purge dữ liệu (P8, P2) chưa có. Job này phải chạy bước định danh trước khi chuyển tenant sang PURGED.
- Hrm-bff thật phải chọn realm theo tenant (vd theo subdomain `<slug>.yourhrm.vn` tra `saas.tenant.identity_realm`); BFF dev chỉ nhận tham số `realm`.
- Token hỗ trợ của operator (support session) chưa được kiểm tra realm.
- Placement dữ liệu riêng (cluster dedicated, ADR-0036, BR-SAAS-022 P2) vẫn chưa có: `clusterId` chỉ được ghi vào `saas.tenant_placement`.

## 6. Cách tái hiện

```bash
backend/gradlew -p infra/keycloak-extensions jar                    # jar → infra/keycloak-extensions/build/libs
docker compose -f infra/docker/docker-compose.yml up -d keycloak mailpit
node infra/docker/keycloak/configure-sp8.mjs                        # idempotent
python3 infra/docker/keycloak/verify-sp8.py                         # 4 kịch bản, tự dọn user
# realm dedicated (phương án c): KeycloakLiveTest tạo realm yhrm-t-sp8c-*, kiểm tra rồi xóa
python3 infra/docker/keycloak/sp8-org-scale.py --count 500          # realm tạm sp8-scale, tự xóa
cd backend && ./gradlew :modules:saas-platform:test --tests '*KeycloakLiveTest' -Dyhrm.keycloak.live=http://localhost:8180
```

`scripts/dev-reset.{sh,ps1}` đã tự build jar và chạy `configure-sp8.mjs`.
