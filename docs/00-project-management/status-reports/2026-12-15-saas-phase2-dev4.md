# SaaS Platform Phase 2 — Dev4: API công khai, tích hợp, kênh nhắn tin & phân tích

- Nhánh: `dev4/saas-p2-integration` (tách từ `pay/pit` d49b3b4). Không push, không merge.
- Dải migration dành riêng: `V20270102xxxx` (schema `saas`, có thể kèm `core`/`hr`/`att`/`pay` khi cần grant).
- Nguồn: BRD `06-saas-platform.md` (§4, PR-09/PR-10), `mvp-scope.md` §9.6, backlog `saas-platform-backlog.md`.

## Tiến độ theo BR

| BR | Trạng thái | Bằng chứng (class, endpoint, route FE, test) | Còn thiếu |
|---|---|---|---|
| BR-SAAS-056 API key / OAuth client credentials | DONE | `saas.api_client`, `api_access_token` (migration `saas/V202701021000`, row audit `core/V202701021005`); `ApiClientService` (tạo, sửa, xoay vòng có ân hạn 24h / ngay, thu hồi có lý do, hết hạn), `/api/v1/saas/api-clients/*`; token `POST /api/public/oauth/token`; chuỗi security riêng `PublicApiSecurityConfiguration` (opaque bearer, không JWT người dùng); FE `/saas/api-clients` (`ApiClientsPage`, `apiClients.test.tsx`); `PublicApiIT` | Theo D-dev4-01 đã chuyển sang Keycloak (xem dòng quyết định); cần quyền `manage-clients` cho service account `yhrm-backend-admin` trên Keycloak đang chạy (đã thêm vào `realm-yourhrm.json`, chưa áp được lên stack dev vì không có quyền) và chạy `KeycloakLiveTest.apiClientsAreKeycloakConfidentialClients` |
| BR-SAAS-055 Public REST API `/api/public/v1` | DONE | SPI `saas.api.PublicDataProvider`; facade `CorePublicData` (org-units, positions), `PeoplePublicData` (employees, assignments, contracts), `AttendancePublicData` (daily-timesheets, leave-requests, leave-balances), `PayrollPublicData` (payroll-results của kỳ đã duyệt); `PublicApiService` (scope, entitlement, giới hạn pháp nhân, phân trang cursor, che PII/lương); OpenAPI 3 `/api/public/v1/openapi.json`; lỗi RFC 9457; `PublicApiIT` (cô lập tenant, scope, che dữ liệu, cursor) | Idempotency key áp cho endpoint ghi duy nhất (`POST /webhooks`) dùng header chuẩn `Idempotency-Key` (D-dev4-14 đã chốt); ứng viên ghi "chưa hỗ trợ" trong OpenAPI `x-not-supported` (D-dev4-13) |
| BR-SAAS-057 Giới hạn tần suất API | DONE | `ApiRateLimiter`: theo client/phút, tenant/phút (quota `quota.api_requests_per_minute`), client/ngày (`saas.api_usage`); 429 + `Retry-After`, `X-RateLimit-*`; đếm usage theo client ; cửa sổ phút dùng chung qua Valkey (`MinuteCounter` → `ValkeyMinuteCounter`, script INCR+EXPIRE nguyên tử, `ValkeyMinuteCounterIT` với Valkey thật), mất Valkey thì đếm theo instance và cảnh báo | Số theo gói chờ PO (D-dev4-04); dùng script Valkey tự viết thay vì Bucket4j (không thêm thư viện, cùng client RESP của cache bus) |
| BR-SAAS-058 Webhook | DONE | migration `saas/V202701021100` (`webhook_subscription`, `webhook_delivery`, `webhook_attempt`), row audit `core/V202701021105`; consumer bus `saas.Webhooks` (`WebhookConsumer`, ánh xạ `WebhookEvents`), `WebhookWorker` (queue `webhook`, HMAC-SHA256 `X-YourHRM-Signature`, backoff 1m→6h, 13 lần (lần đầu + 12 lần thử lại, ≥ 24h) rồi DEAD), khóa ký mã hóa phong bì qua keyring (`SecretEnvelope`/`DataKeys`), chặn SSRF `OutboundUrlPolicy`; `/api/v1/saas/webhooks/*` (đăng ký, tạm dừng, xoay khóa, gửi thử, nhật ký, dead-letter, phát lại); API công khai `GET/POST/DELETE /api/public/v1/webhooks` (scope `webhooks:*`, idempotency key); FE `/saas/webhooks` (`WebhooksPage`, `webhooks.test.tsx`); `WebhookIT`, `OutboundUrlPolicyTest`, `WebhookEventsTest` | `applicant.hired` (chưa có Recruitment) |
| BR-SAAS-068 Integration hub | DONE (connector mô phỏng) | migration `saas/V202701021200` (`integration_connection`, `integration_run`), row audit `core/V202701021205`; SPI `IntegrationConnector` (descriptor, trường cấu hình/xác thực, thao tác); connector mô phỏng `misa-amis`, `bank-h2h`, `vss-ivan`, `esign` (`StubConnectors`, không gửi dữ liệu ra ngoài); thông tin xác thực mã hóa phong bì qua keyring (`SecretEnvelope`), không bao giờ trả về, xóa khi xóa kết nối; nhật ký chạy che PII/số tiền (`PayloadMasker`); kiểm tra, chạy thủ công, chạy lại 1 lần, cảnh báo `saas.IntegrationRunFailed` (1 lần/kết nối/ngày) qua `TenantNotices`; `/api/v1/saas/integrations/*`; webhook DEAD cũng cảnh báo `saas.WebhookDeliveryDead`; FE `/saas/integrations` (`IntegrationsPage`, `integrations.test.tsx`); `IntegrationHubIT`, `PayloadMaskerTest`; D-dev4-15: chạy qua worker tích hợp (`IntegrationWorker`, queue `integration`, job `integration.Run` trỏ `run_id`; test/run/retry trả 202 kèm run RUNNING, `GET /runs/{id}`; input mã hóa phong bì trên run `input_enc`, xóa khi kết thúc), allow-list egress theo connector (`Descriptor.egressHosts` + `ConnectorEgress` = allow-list + `OutboundUrlPolicy`, kết nối đúng IP đã kiểm), `Descriptor.dataResidency` (VN/OUTSIDE_VN): connector ngoài VN tạo ở trạng thái DISABLED, bật/chạy/kiểm tra trả 409 `transfer-assessment-required` tới khi ghi nhận đánh giá (`PUT /connections/{id}/transfer-assessment`, cột `transfer_assessed_*`, migration `saas/V202701021400`); stub `intl-esign` minh họa; `ConnectorEgressTest`, `IntegrationHubIT` 3 test; FE nhãn/nút ghi nhận đánh giá, cảnh báo khi tạo, thông báo "đã vào hàng đợi", tự làm mới run RUNNING | Connector thật chờ hợp đồng/sandbox và thứ tự do PO chốt (D-dev4-15); phân hệ chưa gọi hub (trigger MODULE/SCHEDULE chưa dùng) |
| BR-SAAS-066 (P2) SMS brandname, Zalo OA/ZNS, push | OPEN | | |
| BR-SAAS-049 Công cụ thiết kế báo cáo | OPEN | | |
| BR-SAAS-050 Dashboard theo vai trò | OPEN | | |
| BR-SAAS-051 Phân tích nhân sự | OPEN | | |

## Việc tiếp theo

1. Ops: cấp `manage-clients` cho `service-account-yhrm-backend-admin` trên Keycloak dev (hoặc chạy lại `configure-sp8.mjs`), rồi chạy `KeycloakLiveTest`.
2. BR-SAAS-066 SMS/Zalo/push theo D-dev4-09/10/11 (cổng gửi SMS đơn giản cho OTP đăng ký của Dev1, D-dev1-15).
3. BR-SAAS-049/050/051 nếu còn thời gian.

## Quyết định PM/BA đã nhận (2026-12-16)

Nguồn: `2026-12-15-saas-phase2-decisions-pm.md`, `2026-12-15-saas-phase2-decisions-ba.md`.

| ID | Kết quả | Trạng thái thực hiện |
|---|---|---|
| D-dev4-01 | CHỐT, ĐỔI sang (a) Keycloak confidential client | XONG phần code: port `ApiClientIdentity` + adapter `KeycloakApiClientIdentity` (mỗi thế hệ secret = 1 confidential client có service account, `fullScopeAllowed=false`, mapper `tid`, lifespan token = `yhrm.saas.api.token-ttl`); `saas.api_client` chỉ giữ metadata (migration `saas/V202701021300`: `credential_provider`, `idp_*`, bỏ NOT NULL hash; hàm SECURITY DEFINER `api_client_idp`, `api_client_by_idp_client`); token endpoint và API key đổi lấy JWT tại Keycloak; JWT kiểm cục bộ bằng JWKS theo realm (dùng chung / riêng) + kiểm `tid` + trạng thái client (cache 30s, xóa qua cache bus `API_CLIENTS`) nên thu hồi có hiệu lực ngay; LOCAL (hash) chỉ còn cho dev/test, `ApiCredentialProviderGuard` chặn khởi động ở profile prod. Test: `ApiClientKeycloakIT` (2), `KeycloakApiClientIdentityTest` (Keycloak giả), `KeycloakLiveTest.apiClientsAreKeycloakConfidentialClients` (chưa chạy được: thiếu `manage-clients` trên Keycloak dev, 403). Giới hạn: tham số `scope` ở token endpoint không thu hẹp token Keycloak (token mang toàn bộ scope của client) |
| D-dev4-02 | CHỐT: TTL 15 phút, ân hạn 24h, thu hồi ngay | XONG: TTL = thuộc tính `access.token.lifespan` của client Keycloak; ân hạn 24h làm bằng thế hệ client mới (secret cũ thuộc client Keycloak cũ, còn hiệu lực tới `previous_valid_until`), không cần tính năng preview `client-secret-rotation` của Keycloak (đang tắt trên stack dev); xoay ngay / thu hồi xóa client Keycloak |
| D-dev4-03 | CHỐT (b); P3 không qua API; cảnh báo UI khi chọn `personal_data:read` / `pay_data:read` | XONG: cảnh báo trong form tạo/sửa client (`SENSITIVE_SCOPES`, vitest) |
| D-dev4-04 | CHỐT mặc định 120/600/50.000; Bucket4j/Valkey; số theo gói CHỜ PO | XONG: bộ đếm cửa sổ phút dùng chung qua Valkey (`yhrm.saas.api.rate-limit.valkey-uri`, mặc định = Valkey của cache bus); cửa sổ cố định 1 phút thay vì token bucket Bucket4j; số theo gói vẫn CHỜ PO |
| D-dev4-05 | CHỐT: thêm `legalEntityId`, `schemaVersion` | XONG (`WebhookService.payload`, `WebhookIT`) |
| D-dev4-06 | CHỐT: 12 lần, trần 6h, tổng ≥ 24h, jitter, báo DEAD, không tự tắt | XONG: jitter 0–10 % chỉ kéo dài (`jitteredDelayAfter`, số nguyên vì ArchUnit cấm float); test tổng ≥ 24h phát hiện 12 lần thử chỉ chờ ≈ 20,5h (1m…256m + 6h + 6h) nên mặc định đổi thành 13 = lần đầu + 12 lần thử lại (≈ 26,5h); báo DEAD gom theo ngày đã có; không tự tắt subscription |
| D-dev4-07 | ĐỔI nhỏ: lọc theo trạng thái | Đã đúng: contract.signed chỉ SIGNED/RENEWED/CONVERTED, leave.approved chỉ APPROVED, payroll.* chỉ APPROVED/PAID, khử trùng lặp theo id sự kiện nguồn (unique subscription × event) |
| D-dev4-08 | CHỐT + bổ sung (1)–(5) | XONG: `OutboundUrlPolicy.resolveChecked` (phân giải 1 lần, kiểm mọi IP, IPv6 riêng tư/NAT64/link-local, metadata, `yhrm.saas.outbound.blocked-cidrs` cho dải K8s), `HttpWebhookTransport` kết nối đúng IP đã kiểm (TLS vẫn kiểm tên qua SNI), không theo redirect, timeout 5s/10s, chỉ đọc dòng trạng thái; từ chối khởi động khi allow-insecure + profile prod; test `OutboundUrlPolicyTest` (gồm DNS rebinding), `HttpWebhookTransportTest`. Connector hiện là stub (không gọi ra ngoài); connector thật phải dùng cùng policy |
| D-dev4-09 | [verify-legal] push nội dung chung, device token vào danh mục DLCN, cờ tắt push | Làm cùng BR-066 |
| D-dev4-10 | [verify-legal] chỉ TRANSACTIONAL, khung giờ theo tenant, từ chối nhận | Làm cùng BR-066 |
| D-dev4-11 | CHỐT: SPI `ContactPhones`, People cài (PM phân công), SPI theo từng người | Làm cùng BR-066 (chỉ SPI + stub) |
| D-dev4-12 | CHỐT (b) + rào chắn tải | Làm cùng BR-049/050 |
| D-dev4-13 | CHỐT để sau | XONG: `WebhookEvents.NOT_YET_SUPPORTED`, OpenAPI `x-not-supported` |
| D-dev4-14 | CHỐT (b) header | XONG: `IdempotencyKeyResolver` + miễn trừ ArchUnit có trích nguồn; bỏ tham số query; test khóa trùng ở hai tenant |

### Vòng 2 (PM, 2026-12-16)

| ID | Kết quả | Trạng thái thực hiện |
|---|---|---|
| D-dev4-15 | CHỐT (a): chỉ connector mô phỏng tới khi có hợp đồng/sandbox; chạy trong worker tích hợp qua job; allow-list egress theo connector + kiểm SSRF D-dev4-08; trường `dataResidency`; chặn kích hoạt connector gửi ra ngoài VN tới khi có cờ "đã đánh giá chuyển dữ liệu"; thứ tự connector thật CHỜ PO | XONG: `IntegrationWorker` (queue `integration`), `ConnectorEgress`, `Descriptor.dataResidency`/`egressHosts`, cột `transfer_assessed_*` + `PUT /connections/{id}/transfer-assessment`, kết nối ngoài VN tạo DISABLED, 409 `transfer-assessment-required` khi bật/chạy/kiểm tra; run đã xếp hàng mà kết nối bị tắt thì worker đánh FAILED. Thứ tự connector thật: CHỜ PO |
| D-dev3-13 | Không tạo `@BlockedDuringImpersonation` (Dev3 sở hữu trong `shared.auth`) | Tuân thủ: chưa tạo annotation; danh sách handler cần gắn ở mục "Gắn @BlockedDuringImpersonation khi rebase" |
| D-dev1-15 | Dev1 gửi OTP đăng ký qua kênh SMS của Dev4 (mẫu TRANSACTIONAL) | Sẽ làm cùng BR-066: cổng gửi SMS đơn giản (một số điện thoại, mã mẫu TRANSACTIONAL, tham số), OTP được miễn khung giờ gửi |

## Gắn @BlockedDuringImpersonation khi rebase

Annotation do Dev3 tạo trong `shared.auth` (D-dev3-13). Khi rebase lên nhánh có annotation, gắn vào các handler ghi sau (đều đổi bí mật hoặc đường dữ liệu ra ngoài):

| Controller | Handler |
|---|---|
| `ApiClientController` | `create` (POST `/api/v1/saas/api-clients`), `update` (PUT `/{id}`), `rotate` (POST `/{id}/rotate`), `revoke` (POST `/{id}/revoke`) |
| `WebhookController` | `create`, `update`, `rotateSecret`, `delete`, `test`, `replay` (`/api/v1/saas/webhooks/*`) |
| `PublicApiController` | POST/DELETE webhook công khai (`/api/public/v1/webhooks`) — chỉ khi chuỗi public cũng áp dụng mạo danh (client máy không mạo danh được, có thể bỏ qua) |
| `IntegrationHubController` | `create`, `update`, `credentials`, `transferAssessment`, `delete`, `test`, `run`, `retry` (`/api/v1/saas/integrations/*`) |

## Cần PM/BA chốt

| ID | BR | Câu hỏi | Các phương án | Đề xuất + lý do | Đang tạm làm | Người chốt |
|---|---|---|---|---|---|---|
| D-dev4-01 | 056 | Lưu bí mật API client ở đâu? (gap-analysis §5 #10: "API client, credentials held in Keycloak") | (a) mỗi API client là một confidential client Keycloak, token JWT do Keycloak cấp; (b) YourHRM tự cấp: chỉ lưu SHA-256 của secret ngẫu nhiên 256 bit trong `saas.api_client`, token truy cập opaque ngắn hạn | (b) cho P2: secret entropy cao nên SHA-256 đủ an toàn, không phụ thuộc Keycloak admin API, xoay vòng/thu hồi tức thì; chuyển (a) sau nếu kiến trúc yêu cầu (bộ xác thực tách sau interface `ApiCredentialVerifier`) | (b) | PM (+ Architect) |
| D-dev4-02 | 056 | Thời hạn token OAuth client-credentials và thời gian ân hạn khi xoay vòng secret | TTL 5/15/60 phút; ân hạn 0/24h/7 ngày | TTL 15 phút, ân hạn secret cũ 24h (cấu hình `yhrm.saas.api.token-ttl`, `yhrm.saas.api.rotation-grace`) | như đề xuất | BA |
| D-dev4-03 | 055 | Phạm vi dữ liệu và che dữ liệu của API client | (a) luôn toàn tenant, che PII + lương; (b) toàn tenant hoặc giới hạn theo pháp nhân; PII/lương chỉ khi có scope riêng | (b): scope `<resource>:read`, thêm `personal_data:read` để thấy PII (P2), `pay_data:read` để thấy số tiền; P3 (CCCD, MST, tài khoản) không bao giờ qua API | (b) | BA |
| D-dev4-04 | 057 | Hạn mức mặc định khi gói không khai báo | 60/120/300 req/phút/client; hạn mức ngày 10k/50k | 120 req/phút/client, 600 req/phút/tenant, 50.000 req/ngày/client; gói ghi đè bằng `limits.api.requests_per_minute`, `limits.api.daily_quota` `[PO-confirm]` | như đề xuất | PM |
| D-dev4-05 | 058 | Nội dung payload webhook | (a) payload "mỏng": id sự kiện, loại, thời điểm, id tài nguyên, không PII; (b) kèm bản ghi đầy đủ | (a): tối thiểu hóa (D7, Nghị định 13), bên nhận gọi Public API để lấy chi tiết theo quyền của client | (a) | BA |
| D-dev4-06 | 058 | Lịch thử lại và dead-letter | lũy thừa 1m→6h, tổng ≥ 24h; số lần 8/12/16 | 1m, 2m, 4m … trần 6h, 12 lần (≈ 30h ≥ 24h theo BRD) rồi DEAD; phát lại thủ công | như đề xuất | BA |
| D-dev4-07 | 058 | Ánh xạ sự kiện nội bộ → sự kiện công khai | xem bảng trong `WebhookEventCatalogue` | employee.created ← people.EmployeeHired; employee.updated ← people.EmploymentChanged/AssignmentChanged; employee.terminated ← people.EmployeeTerminated; contract.signed ← people.ContractChanged; leave.approved ← att.AbsenceChanged; attendance.closed ← att.AttendancePeriodClosed; payroll.approved/paid ← pay.PayrollRunStatusChanged (status APPROVED/PAID); applicant.hired chưa có (module Recruitment chưa xây) | như đề xuất | BA |
| D-dev4-08 | 058/068 | URL đích webhook/connector | cho phép http; chỉ https; chặn IP nội bộ | Chỉ https, chặn địa chỉ loopback/nội bộ/link-local (SSRF); cấu hình `yhrm.saas.webhooks.allow-insecure` chỉ dùng cho dev/test | như đề xuất | PM (+ Security) |
| D-dev4-09 | 066 | Push notification qua FCM/APNs là dịch vụ nước ngoài | (a) push chỉ chứa câu chung + deep link, không PII; (b) không làm push | (a): tiêu đề/nội dung chung ("Bạn có thông báo mới"), nội dung thật xem trong app `[verify-legal]` (chuyển dữ liệu ra nước ngoài theo Luật BVDLCN 2025) | (a) | BA + pháp lý |
| D-dev4-10 | 066 | SMS brandname: điều kiện gửi | chỉ tin giao dịch HR, không quảng cáo; cần đăng ký brandname; có cần đồng ý? | Chỉ cho phép mẫu loại TRANSACTIONAL, cấm từ khóa quảng cáo cơ bản, brandname phải được tenant khai báo là đã đăng ký `[verify-legal]` (NĐ 91/2020) | như đề xuất | BA + pháp lý |
| D-dev4-11 | 066 | Nguồn số điện thoại người nhận SMS/ZNS | (a) People (SĐT di động của nhân viên) qua SPI; (b) Core `user_account.login` khi là SĐT | (a) qua SPI `ContactPhones` do People cài đặt; không có SĐT → SUPPRESSED | (a) | BA |
| D-dev4-12 | 049/050 | Nguồn dữ liệu của công cụ thiết kế báo cáo / dashboard | (a) reporting store (Dev2, BR-047); (b) OLTP qua `ReportProvider` (danh mục báo cáo hiện có, đã áp phạm vi + che dữ liệu) | (b) cho tới khi reporting store sẵn sàng, tổng hợp trong bộ nhớ có giới hạn dòng; đổi nguồn qua interface `DatasetSource` | (b) | PM |
| D-dev4-14 | 055 | Idempotency key gửi qua header `Idempotency-Key` (chuẩn IETF draft) hay tham số? ArchUnit `tenantIsNeverReadFromRequestHeaders` (ADR-0003) cấm code đọc header | (a) query `idempotencyKey`; (b) thêm lớp `IdempotencyKeyResolver` vào danh sách miễn trừ của rule (như `ClientInfoResolver`) và dùng header chuẩn | (b) về lâu dài (chuẩn ngành, khóa không phải định danh tenant); chưa sửa test vì quy tắc "không sửa test để cho qua" | (a) | Architect + PM |
| D-dev4-13 | 055 | Ứng viên (Recruitment) trong Public API | làm ngay; để sau | Để sau: module Recruitment chưa có code | để sau | PM |
| D-dev4-15 | 068 | Connector thật nào làm trước và chạy ở đâu? | (a) chỉ connector mô phỏng tới khi có hợp đồng/sandbox nhà cung cấp; (b) làm ngay connector MISA AMIS thật | (a): connector thật cần tài khoản sandbox, chứng thư và đánh giá chuyển dữ liệu; khung SPI đã sẵn, thêm connector = một bean `IntegrationConnector` | ĐÃ CHỐT (a) vòng 2, xem trên; còn chờ PO thứ tự connector thật | PM |

## Lỗi phát hiện thêm

- i18n slice `saas-integration` dùng `{{x}}` nhưng app dùng ICU (`{x}`): tiêu đề "Change {{name}}", "Usage of {{name}}", "Revoke {{name}}" (từ đợt trước) và các chuỗi hub hiển thị nguyên dấu ngoặc. Đã sửa toàn bộ sang `{x}`; vitest cảnh báo scope phát hiện lỗi này.
- Commit c079bc8 dùng `nextDouble()` cho jitter, vi phạm ArchUnit `legalParametersUseNoFloatingPoint`; sửa sang số nguyên trong commit sau.
