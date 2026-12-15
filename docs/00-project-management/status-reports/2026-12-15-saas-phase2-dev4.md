# SaaS Platform Phase 2 — Dev4: API công khai, tích hợp, kênh nhắn tin & phân tích

- Nhánh: `dev4/saas-p2-integration` (tách từ `pay/pit` d49b3b4). Không push, không merge.
- Dải migration dành riêng: `V20270102xxxx` (schema `saas`, có thể kèm `core`/`hr`/`att`/`pay` khi cần grant).
- Nguồn: BRD `06-saas-platform.md` (§4, PR-09/PR-10), `mvp-scope.md` §9.6, backlog `saas-platform-backlog.md`.

## Tiến độ theo BR

| BR | Trạng thái | Bằng chứng (class, endpoint, route FE, test) | Còn thiếu |
|---|---|---|---|
| BR-SAAS-056 API key / OAuth client credentials | DONE | `saas.api_client`, `api_access_token` (migration `saas/V202701021000`, row audit `core/V202701021005`); `ApiClientService` (tạo, sửa, xoay vòng có ân hạn 24h / ngay, thu hồi có lý do, hết hạn), `/api/v1/saas/api-clients/*`; token `POST /api/public/oauth/token`; chuỗi security riêng `PublicApiSecurityConfiguration` (opaque bearer, không JWT người dùng); FE `/saas/api-clients` (`ApiClientsPage`, `apiClients.test.tsx`); `PublicApiIT` | Bí mật lưu SHA-256 tại YourHRM thay vì Keycloak (D-dev4-01) |
| BR-SAAS-055 Public REST API `/api/public/v1` | DONE | SPI `saas.api.PublicDataProvider`; facade `CorePublicData` (org-units, positions), `PeoplePublicData` (employees, assignments, contracts), `AttendancePublicData` (daily-timesheets, leave-requests, leave-balances), `PayrollPublicData` (payroll-results của kỳ đã duyệt); `PublicApiService` (scope, entitlement, giới hạn pháp nhân, phân trang cursor, che PII/lương); OpenAPI 3 `/api/public/v1/openapi.json`; lỗi RFC 9457; `PublicApiIT` (cô lập tenant, scope, che dữ liệu, cursor) | Idempotency key áp cho endpoint ghi duy nhất (`POST /webhooks`) qua query `idempotencyKey` thay vì header (D-dev4-14); chưa có ứng viên (D-dev4-13) |
| BR-SAAS-057 Giới hạn tần suất API | PARTIAL | `ApiRateLimiter`: theo client/phút, tenant/phút (quota `quota.api_requests_per_minute`), client/ngày (`saas.api_usage`); 429 + `Retry-After`, `X-RateLimit-*`; đếm usage theo client | Cửa sổ phút đếm trong bộ nhớ mỗi instance (cần Valkey khi chạy nhiều instance) |
| BR-SAAS-058 Webhook | DONE | migration `saas/V202701021100` (`webhook_subscription`, `webhook_delivery`, `webhook_attempt`), row audit `core/V202701021105`; consumer bus `saas.Webhooks` (`WebhookConsumer`, ánh xạ `WebhookEvents`), `WebhookWorker` (queue `webhook`, HMAC-SHA256 `X-YourHRM-Signature`, backoff 1m→6h, 12 lần rồi DEAD), khóa ký mã hóa phong bì qua keyring (`SecretEnvelope`/`DataKeys`), chặn SSRF `OutboundUrlPolicy`; `/api/v1/saas/webhooks/*` (đăng ký, tạm dừng, xoay khóa, gửi thử, nhật ký, dead-letter, phát lại); API công khai `GET/POST/DELETE /api/public/v1/webhooks` (scope `webhooks:*`, idempotency key); FE `/saas/webhooks` (`WebhooksPage`, `webhooks.test.tsx`); `WebhookIT`, `OutboundUrlPolicyTest`, `WebhookEventsTest` | `applicant.hired` (chưa có Recruitment) |
| BR-SAAS-068 Integration hub | OPEN | | |
| BR-SAAS-066 (P2) SMS brandname, Zalo OA/ZNS, push | OPEN | | |
| BR-SAAS-049 Công cụ thiết kế báo cáo | OPEN | | |
| BR-SAAS-050 Dashboard theo vai trò | OPEN | | |
| BR-SAAS-051 Phân tích nhân sự | OPEN | | |

## Việc tiếp theo

1. BR-SAAS-068 integration hub; BR-SAAS-066 SMS/Zalo/push.
3. BR-SAAS-057: chuyển cửa sổ đếm phút sang Valkey.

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
