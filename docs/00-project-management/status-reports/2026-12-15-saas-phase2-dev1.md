# SaaS Platform Phase 2 – Dev1: Thương mại & tính phí

Nhánh: `dev1/saas-p2-billing` (tách từ `pay/pit` d49b3b4). Không push, không merge.
Migration dùng dải `V20261230xxxx`. Code backend: gói mới `vn.yourhrm.saas.internal.{domain,application,infra,web}.billing`
(không đụng gói của dev khác). Frontend: khu vực mới `frontend/src/modules/platform/areas/billing` (back-office) và
`frontend/src/modules/saas/areas/billing` (Chủ tài khoản tenant), trang công khai `/signup`.

Chạy test: `JAVA_HOME=/u02/code/jdk25 ./gradlew :app:test --tests 'vn.yourhrm.saas.Billing*' ...` (JAVA_HOME mặc định
của máy trỏ sai).

## Trạng thái theo BR

| BR | Trạng thái | Bằng chứng | Còn thiếu |
|---|---|---|---|
| BR-SAAS-006 Gói/phiên bản có version | PARTIAL (BE xong) | Migration `saas/V202612300900__billing_catalogue.sql` (vòng đời DRAFT→PUBLISHED→RETIRED, trigger bất biến, `support_level`); `CatalogueService` (tạo gói, nháp version sao chép version trước, publish → version cũ ngừng bán, retire, `migrate` tenant giữ item/giá hợp đồng/bảng giá); `PlatformCatalogueController` `/api/v1/platform/billing/catalogue/plans…`; `CommercialStore.planVersions` chỉ trả version PUBLISHED; IT `BillingCatalogueIT.aPlanVersionIs…` | Màn hình back-office |
| BR-SAAS-010 Bảng giá, bậc giá, mã giảm giá | PARTIAL (BE xong) | `saas.price_book/price_book_entry/price_tier/promo_code/promo_redemption`; `Pricing` (PEPM, PEPM_VOLUME, PEPM_GRADUATED, FLAT, phí tối thiểu, giá hợp đồng); chiết khấu trả trước theo chu kỳ trên bảng giá; mã KM (%/số tiền, thời hạn tháng, giới hạn lượt, 1 lần/tenant); `/catalogue/price-books…`, `/promo-codes…`, `/tenants/{id}/promotions`; test `PricingTest`, IT `BillingCatalogueIT.priceBooks…` | Màn hình back-office; Tenant Owner nhập mã KM (cùng màn đổi gói) |
| BR-SAAS-013 Đo lường sử dụng tự động | PARTIAL (BE xong) | SPI `saas.api.UsageMetricSource`; nguồn: Core `CoreUsageMetrics` (ACTIVE_USER, STORAGE_GB), SaaS `EmailSentMetric` (EMAIL_SENT); `UsageMeteringService.meterDay` (mỗi tenant sống, đo lại thay thế, tháng đã khóa giữ nguyên); `GET /api/v1/saas/billing/usage?month=` (quyền mới `saas.billing.view`), `GET /api/v1/platform/billing/usage/tenants/{id}?month=`, `POST …/usage/metering-runs`; IT `UsageMeteringIT` | Lịch chạy hằng đêm (`BillingScheduling`, cùng commit hóa đơn); API_CALL/SMS_SENT/ZNS_SENT do Dev4 cài `UsageMetricSource`; ESIGN_TXN chưa có connector; màn hình |
| BR-SAAS-011 Đổi gói theo tỷ lệ thời gian | PARTIAL (BE xong) | `PlanChangeService` (xem trước: kỳ hiện tại trước/sau + 1 tháng đầy đủ trước/sau; nâng cấp hiệu lực hôm nay, tính theo ngày qua `InvoiceCalculator`; hạ cấp/đổi chu kỳ hiệu lực đầu kỳ sau; module giữ giá hợp đồng, module bị bỏ kết thúc – dữ liệu chỉ đọc; trial → trả phí chuyển tenant TRIAL→ACTIVE); Tenant Owner `GET /api/v1/saas/billing/subscription`, `POST /plan-change[/preview]`, `POST /promotions` (BR-010); operator `/api/v1/platform/billing/tenants/{id}/subscription`, `/plan-change[/preview]`; `SelfService` (actor cố định cho ghi bảng có row audit); IT `BillingPlanChangeIT` | Màn hình |
| BR-SAAS-014/015 Hóa đơn + HĐĐT (gốc/điều chỉnh/thay thế) | PARTIAL (BE xong) | Migration `V202612301000__billing_invoices.sql` (loại ORIGINAL/ADJUSTMENT/REPLACEMENT, trigger bất biến sau phát hành, `tenant_billing_profile`, `billing_notice`); `InvoiceCalculator` + `InvoiceService` (nháp theo kỳ, phát hành qua port `EInvoiceProvider` – stub `DevEInvoiceProvider`, lỗi NCC giữ nháp FAILED, khóa usage tháng đã lập HĐ, điều chỉnh ±, thay thế tính lại/nhập dòng, chuyển số đã trả); `BillingJobs`/`BillingScheduling` (đêm: metering hôm qua, ngày 1: nháp HĐ); `PlatformInvoiceController` `/api/v1/platform/billing/invoices…`, `/tenants/{id}/profile`; Tenant Owner `GET /api/v1/saas/billing/invoices[/{id}]`; sự kiện `saas.InvoiceStatusChanged`; test `InvoiceCalculatorTest`, IT `BillingInvoiceIT` (2) | Adapter NCC thật (VNPT/Viettel/MISA…); PDF hóa đơn; màn hình |
| BR-SAAS-017 Nhắc nợ & tạm ngưng tự động | PARTIAL (BE xong) | Migration `V202612301100__billing_dunning.sql` (`saas.dunning_event`); `DunningPolicy` (mặc định D+1/D+15 nhắc, D+30 chỉ đọc, D+60 khóa; bước theo hợp đồng qua `tenant_billing_profile`); `DunningService` (bước đêm của `BillingJobs`, mỗi bước 1 lần, bước bỏ lỡ ghi SKIPPED, chỉ e-mail bước cuối, tạm ngưng qua máy trạng thái tenant, `reactivate` khi hết nợ quá hạn); `POST /api/v1/platform/billing/dunning-runs`, `GET …/tenants/{id}/dunning`; IT `BillingDunningIT` (2) | Màn hình; trạng thái subscription PAST_DUE chưa cập nhật (bảng có row audit, job không có operator) |
| BR-SAAS-016 Cổng thanh toán & đối soát | PARTIAL (BE xong) | Migration `V202612301200__billing_payments.sql` (`saas.payment` [T], `saas.bank_statement_line` [P]); port `PaymentGateway` + stub `DevPaymentGateway` (HMAC-SHA256); `PaymentService` (thanh toán online số dư HĐ, callback ký số ẩn danh `POST /api/v1/public/payments/{provider}/callback` idempotent, kiểm số tiền; nhập sao kê, tự khớp theo mã `YH…` trong nội dung, khớp tay/bỏ qua có ghi chú, chống nhập trùng; ghi nhận tay; PAID + mở lại tenant bị tạm ngưng do nợ); Tenant Owner `POST /api/v1/saas/billing/invoices/{id}/payments`, `GET /payments` (được phép khi tạm ngưng); operator `/api/v1/platform/billing/payments`, `/reconciliation/*`; `SecurityConfiguration`: `permitAll` cho `/api/v1/public/**` (sửa nhỏ file dùng chung); IT `BillingPaymentIT` (2) | Adapter cổng thật (VNPay/MoMo…); màn hình; trang checkout dev |
| BR-SAAS-004/005 Tự đăng ký dùng thử, hết hạn trial | OPEN | | |
| BR-SAAS-020 Chuyển quyền sở hữu tenant | OPEN | | |

## Cần PM/BA chốt

| ID | BR | Câu hỏi | Các phương án | Đề xuất + lý do | Đang tạm làm | Người chốt |
|---|---|---|---|---|---|---|
| D-dev1-01 | 006 | Khi publish version mới của một gói, version cũ có còn bán cho khách mới không? | (a) ngừng bán từ ngày hiệu lực version mới; (b) bán song song đến khi retire | (a): mỗi gói chỉ một version đang bán, đơn giản cho sales; tenant hiện hữu vẫn giữ version cũ (BR-006) | (a) `endSaleOfOthers` | PM |
| D-dev1-02 | 010 | Thuế GTGT trên hóa đơn thuê bao phần mềm: chịu thuế suất nào hay "không chịu thuế"? | (a) không chịu thuế (dịch vụ phần mềm); (b) 10%; (c) 8% giảm theo NQ | Cấu hình trên bảng giá (`vat_category` RATE/EXEMPT/NOT_DECLARED + `vat_rate`), không hard-code; mặc định RATE 0 cho đến khi pháp lý chốt | Bảng giá do COMMERCIAL_ADMIN nhập; IT dùng EXEMPT | BA+pháp lý [verify-legal] |
| D-dev1-03 | 010 | Làm tròn tiền | (a) mỗi dòng hóa đơn tròn đồng, half-up; (b) tròn trên tổng | (a): khớp yêu cầu dòng HĐĐT có thành tiền nguyên đồng | (a) `Pricing.vnd` | BA |
| D-dev1-04 | 011/014 | Kỳ tính phí: theo lịch (tháng/quý/năm dương lịch) hay theo ngày kỷ niệm hợp đồng? Thu trước hay thu sau? | (a) dương lịch, thu sau theo tháng (BR-012: quý/năm = tổng các tháng); (b) theo ngày bắt đầu, thu trước | (a): khớp BR-012 và P4 (đếm cuối tháng); kỳ đầu/cuối lẻ tính theo ngày | (a) `BillingPeriods`, `InvoiceCalculator` | PM |
| D-dev1-05 | 010 | Thứ tự áp chiết khấu: KM và chiết khấu trả trước cộng dồn hay loại trừ? | (a) cả hai, chiết khấu trả trước tính trên tổng trước KM; (b) chỉ cái lợi hơn | (a) đơn giản, minh bạch trên hóa đơn (2 dòng âm) | (a) | PM |
| D-dev1-06 | 013 | Đơn giá add-on tính theo lượng (SMS, Zalo, ký điện tử) ánh xạ chỉ số nào? | (a) quy ước mã `addon.<metric>` (vd `addon.sms_sent` → SMS_SENT); (b) bảng ánh xạ riêng | (a) không cần bảng mới | (a) | BA |
| D-dev1-08 | 014 | Hóa đơn nháp cuối kỳ phát hành tự động hay COMMERCIAL_ADMIN duyệt? | (a) tự động; (b) duyệt tay | (b) giai đoạn đầu: tránh phát hành sai HĐĐT (phải điều chỉnh/thay thế); bật (a) bằng `yhrm.saas.billing.auto-issue=true` khi ổn định | (b) | PM |
| D-dev1-09 | 015 | Hóa đơn thay thế: số tiền khách đã trả cho HĐ gốc xử lý thế nào? | (a) chuyển sang HĐ thay thế; (b) hoàn tiền rồi thu lại | (a) đơn giản, đúng thực tế đối soát | (a) `InvoiceService.replace` | BA |
| D-dev1-10 | 014/015 | Nhà cung cấp HĐĐT, ký hiệu mẫu số/ký hiệu HĐ (1C26TYH…), HĐ có mã CQT hay không mã | Chọn NCC (VNPT, Viettel, MISA, BKAV…) | Chỉ có interface + stub dev; ký hiệu do NCC trả về, không hard-code | Stub `DevEInvoiceProvider` | PM + BA+pháp lý [verify-legal] |
| D-dev1-11 | 010/011/016/004/020 | Thao tác tự phục vụ của Tenant Owner/khách vãng lai ghi vào bảng nền tảng có row audit chỉ nhận ghi nhân danh operator | (a) actor giả cố định `SelfService.ACTOR` + ghi user tenant vào platform audit; (b) mở rộng row audit nhận actor USER trên pool platform | (a) không đổi chính sách audit dùng chung; (b) sạch hơn nhưng đụng migration core | (a) | PM (kiến trúc) |
| D-dev1-12 | 011 | Phân biệt nâng/hạ cấp | (a) theo phí tháng đầy đủ với số ghế hiện tại (≥ = nâng cấp); (b) theo thứ hạng gói | (a) không cần thêm dữ liệu thứ hạng | (a) | BA |
| D-dev1-13 | 017 | Mốc tính quá hạn: hóa đơn chưa trả cũ nhất hay từng hóa đơn? Nhắc nợ gửi ai? | (a) HĐ cũ nhất, gửi e-mail nhận HĐĐT của bên mua; (b) từng HĐ, gửi cả Tenant Owner | (a) một luồng nhắc nợ/tenant, tránh spam | (a) | BA |
| D-dev1-14 | 016 | Chọn cổng thanh toán và xử lý tiền thừa (trả dư) | (a) giữ số dư âm (credit) trừ vào HĐ sau; (b) hoàn tiền | Port + stub, chọn NCC sau; tạm (a) – số dư âm hiển thị trên HĐ, chưa tự trừ HĐ sau | (a) một phần | PM + BA |
| D-dev1-07 | 013 | "Người dùng hoạt động" là tài khoản ACTIVE hay người có đăng nhập trong ngày? | (a) tài khoản ACTIVE; (b) đăng nhập trong ngày (cần dữ liệu Keycloak) | (a) có sẵn dữ liệu Core; (b) làm sau khi có sự kiện đăng nhập | (a) `CoreUsageMetrics` | BA |

## Việc tiếp theo

1. BR-014/015: `InvoiceService` (tính nháp từ `InvoiceCalculator`, phát hành qua `EInvoiceProvider` stub, điều chỉnh,
   thay thế, khóa usage), job hằng đêm `BillingScheduling`, IT.
2. BR-011 đổi gói (xem trước + nâng cấp ngay/hạ cấp cuối kỳ) cho Tenant Owner.
3. BR-016 thanh toán, BR-017 nhắc nợ, BR-004/005 trial, BR-020 chuyển quyền sở hữu.
4. Frontend back-office + tenant cho tất cả.
