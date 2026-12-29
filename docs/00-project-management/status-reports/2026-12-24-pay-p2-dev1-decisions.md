# Payroll Phase 2 – Dev1: quyết định PO/PM cho các điểm "Cần PM/BA chốt"

Ngày: 2026-12-24. Nhánh nền: `pay/p2`. Người chốt: PO/PM (Claude, theo ủy quyền của người dùng).
Đầu vào: mục "Cần PM/BA chốt" (9 câu) trong [2026-12-23-pay-p2-dev1.md](2026-12-23-pay-p2-dev1.md) trên nhánh `dev1/pay-p2-config-costing` (`5217284f`).
Nguồn đối chiếu: BRD [04-payroll.md](../../01-requirements/brd/modules/04-payroll.md) (BR-PAY-006/011/013/021/029/114/124, IF-PAY-C-26, IF-PAY-P-15, Q10), [mvp-scope.md](../../01-requirements/brd/mvp-scope.md) §9.4 và §11 (R2-09, R2-19, R2-C9), [decision-log.md](../decision-log.md) §14 (YFL), cách làm Public API của T&A (BR-ATT-085, `PublicApiController`).
Mã quyết định: PAY-P2-01..09, ghi vào decision-log §18.

Trạng thái:
- **Giữ:** code hiện tại đúng, không phải sửa.
- **Cần code:** Dev1 sửa/làm thêm trong vòng tiếp theo trên nhánh `dev1/pay-p2-config-costing` (hoặc lúc tích hợp).
- **Chờ ngoài:** chờ tư vấn pháp lý/kế toán hoặc module khác; code giữ như hiện tại.

## Tóm tắt

| # | Mã | BR | Kết quả | Trạng thái |
|---|---|---|---|---|
| 1 | PAY-P2-01 | 021 | Giữ: không thêm cờ; BHXH tính trên lương đóng BHXH khai trong People, không khai thì trên lương gross đã quy đổi | Giữ, `[verify-legal]` |
| 2 | PAY-P2-02 | 013 | Đồng ý mặc định BANK_BUY tại ngày trả lương, không chặn; kỳ lương ghi cảnh báo khi dùng mặc định | Cần code |
| 3 | PAY-P2-03 | 013 | Đồng ý làm tròn VND nguyên HALF_UP từng khoản (tạm) | Chờ ngoài |
| 4 | PAY-P2-04 | 124 | Đổi: khóa baseline riêng `baseline.pay.cost_estimate` | Cần code |
| 5 | PAY-P2-05 | 011 | Đổi: thêm `TT99`, template mặc định TT99, giữ TT200/TT133 | Cần code + chờ kế toán |
| 6 | PAY-P2-06 | 029 | Giữ: cùng mô hình Public API của T&A; `pay.input.api` không nằm trong vai trò mặc định nào | Giữ |
| 7 | PAY-P2-07 | 114 | Đổi: lưu mã dự án dạng text thay UUID tự do; giờ dự án nhập tay + import Excel chờ T&A | Cần code + chờ T&A/Core |
| 8 | PAY-P2-08 | 114 | Giữ: cột dự án chỉ xuất khi có dòng có dự án | Giữ |
| 9 | PAY-P2-09 | 006 | Giữ một đoạn; drawer chạy thử ghi rõ khi kỳ có nhiều đoạn | Cần code (nhỏ) |

Việc Dev1 phải làm: câu 2, 4, 5, 7, 9. Không câu nào được làm thay đổi kết quả golden.

## Chi tiết

| # | Mã | Câu hỏi | Quyết định | Lý do | Việc dev |
|---|---|---|---|---|---|
| 1 | PAY-P2-01 | BR-PAY-021: NSDLĐ có chịu BHXH trên phần gross-up không? Kernel hiện tính BHXH trên lương cơ bản đã gross-up khi nhân viên không khai lương đóng BHXH. | **Giữ, không thêm cờ.** Lương đóng BHXH = mức khai trong People (bản ghi lương). Không khai thì dùng lương gross đã quy đổi như hiện tại. Kỳ lương đã có cờ ngoại lệ cho nhân viên NET thiếu lương đóng BHXH thì giữ; nếu chưa có thì không thêm trong vòng này. `[verify-legal]` | Luật BHXH lấy tiền lương ghi trong HĐLĐ (lương + phụ cấp lương) làm căn cứ. Với hợp đồng NET, mức gross tương đương là căn cứ hợp lý nhất. Doanh nghiệp muốn đóng mức khác thì khai lương đóng BHXH trong People, và đường đó đã có. Thêm cờ thì phải tạo thêm một nhánh tính BHXH và có nguy cơ đổi golden, mà không có nhu cầu pilot. | — |
| 2 | PAY-P2-02 | BR-PAY-013: khi chưa cấu hình chính sách tỷ giá, mặc định BANK_BUY tại ngày trả lương, hay bắt buộc cấu hình (chặn tính lương)? | **Đồng ý mặc định BANK_BUY tại ngày trả lương, không chặn.** Kỳ lương ghi một cảnh báo (mức WARN, không chặn khóa kỳ) "đang dùng chính sách tỷ giá mặc định" cho pháp nhân có lương ngoại tệ mà chưa có `pay.fx_policy`. Thiếu tỷ giá vẫn là lỗi 422 `fx-rate-missing` như hiện tại. | Đây là ví dụ trong BRD và là thông lệ phổ biến. Chặn tính lương chỉ vì thiếu một dòng cấu hình là quá nặng, nhất là khi pilot không có hợp đồng USD (R2-09). Cảnh báo giúp tenant biết mình đang chạy theo mặc định. | Thêm cảnh báo vào ngoại lệ kỳ lương; tạo khi có quy đổi ngoại tệ không có policy. Nếu Dev2 đã có cơ chế close blocker (BR-PAY-080) thì đăng ký thành rule WARN, đánh dấu `PAY-INTEGRATE` nếu chưa merge. Thêm test. |
| 3 | PAY-P2-03 | BR-PAY-013: làm tròn quy đổi VND nguyên HALF_UP trên từng khoản của phiên bản lương. | **Đồng ý dùng tạm**, chờ tư vấn thuế/kế toán xác nhận. Ghi `[verify-legal]` trong code và tài liệu. | Làm tròn từng khoản rồi mới tính BHXH/TNCN giúp mỗi dòng phiếu lương khớp đúng số VND hiển thị. Chênh lệch tối đa 0,5 đ mỗi khoản là chấp nhận được. | — (chờ ngoài) |
| 4 | PAY-P2-04 | BR-PAY-124: API ước tính đang dùng baseline `baseline.pay.scales_bands`. Có cần khóa baseline riêng không? | **Đổi: thêm khóa baseline riêng `baseline.pay.cost_estimate`**, luôn bật như các baseline khác. | IF-PAY-P-15 là một dịch vụ luôn bật riêng (R2-C9, §3.4 mvp-scope), không phải phần của thang bảng lương. Khóa riêng giúp báo cáo quyền sử dụng và tắt/bật độc lập về sau. Chi phí thấp. | Đổi `@Baseline` trên `CostEstimateController`; seed khóa mới ở nơi đang seed `baseline.pay.scales_bands` (`DevReleaseJob`, mô tả trong `001_saas.sql`/seed SaaS — nếu phải sửa file SaaS thì sửa tối thiểu và ghi trong báo cáo); cập nhật test. |
| 5 | PAY-P2-05 | BR-PAY-011: số tài khoản TT200/TT133 cần kế toán xác nhận; TT99/2025 thay TT200 từ 2026 nhưng `gl_mapping.chart_of_accounts` chỉ có TT200/TT133/OTHER. | **Đổi: thêm giá trị `TT99`.** Template `VN_STANDARD` hỗ trợ TT99, TT200 và TT133; khi áp dụng mà không chọn thì mặc định **TT99** cho doanh nghiệp thường và TT133 cho doanh nghiệp nhỏ và vừa (người dùng chọn). Mapping tenant đang có giữ nguyên. Số tài khoản của cả ba bộ vẫn chờ kế toán xác nhận. | Từ năm tài chính 2026, doanh nghiệp áp dụng TT99/2025 thay TT200. Phần lớn tài khoản lương (334, 338x, 3335, 622, 627, 641, 642, 141) giữ số hiệu, nên chi phí thêm thấp. Nếu không có TT99, tenant mới phải chọn một chế độ đã hết hiệu lực. | Migration trong dải Dev1: sửa CHECK của `pay.gl_mapping.chart_of_accounts` và `starter_template_application` để thêm `TT99`; template có bộ TT99; FE thêm lựa chọn; test. Đánh dấu `[verify-legal]` cho số hiệu tài khoản. |
| 6 | PAY-P2-06 | BR-PAY-029: client SaaS xác thực thế nào, vai trò nào được cấp `pay.input.api`? Hiện endpoint dùng JWT thường + quyền. | **Giữ, cùng mô hình Public API của T&A (BR-ATT-085):** hệ thống tích hợp dùng tài khoản dịch vụ do SaaS cấp (client credentials qua Keycloak), nhận JWT như người dùng thường và đi qua kiểm tra quyền. `pay.input.api` **không** nằm trong vai trò mặc định nào; Tenant Admin gán cho tài khoản/vai trò tích hợp. | Một mô hình cho mọi Public API, không có cơ chế xác thực riêng cho Payroll. Quyền đẩy dữ liệu lương vào kỳ là quyền nhạy cảm nên chỉ gán có chủ đích. | — (kiểm tra lại seed vai trò mặc định không chứa `pay.input.api`; nếu có thì gỡ) |
| 7 | PAY-P2-07 | BR-PAY-114: Core chưa có danh mục dự án nên `project_id` nhập UUID tự do; giờ dự án nhập tay chờ T&A (IF-PAY-C-26). | **Đổi: lưu mã dự án dạng text** (`project_code`, ≤ 50 ký tự, theo mã dự án trong ERP của khách) thay cho UUID tự do, cả trong quy tắc, giờ dự án và bút toán GL. Giờ dự án: giữ nhập tay, **thêm import Excel qua import engine của Core** nếu làm được trong vòng này, nếu không thì để "Việc tiếp theo". Nguồn `ATT` chờ T&A (`PAY-INTEGRATE`). Khi Core có danh mục dự án sẽ ánh xạ mã → danh mục. | UUID tự do không ai nhập đúng và ERP của khách không hiểu UUID; ERP cần mã dự án. Mã text vừa dùng được ngay, vừa map được sang danh mục sau này. Phân bổ theo giờ dự án mức `S`, không có trong pilot (Q10), nên chưa cần chờ Core. | Migration trong dải Dev1 (đổi/thêm cột `project_code`; chưa có dữ liệu production nên đổi thẳng được); sửa `CostAllocator`, GL builder/store/file (cột `project_code`), FE; test. |
| 8 | PAY-P2-08 | BR-PAY-114: cột dự án trong file GL chỉ xuất khi có dòng có dự án. ERP khách có cần cột cố định không? | **Giữ.** Tenant không dùng phân bổ theo dự án nhận đúng định dạng P1. Nếu một khách cần cột cố định sẽ làm tùy chọn cấu hình theo pháp nhân sau, khi có yêu cầu thật. | Không phá file import ERP đang chạy của tenant P1. | — |
| 9 | PAY-P2-09 | BR-PAY-006: kỳ có nhiều đoạn (đổi lương giữa kỳ) được chạy thử như một đoạn trong phần giá trị trung gian. Có cần hiện từng đoạn không? | **Giữ một đoạn trong P2.** Drawer "Chạy thử" hiện một dòng ghi chú khi kỳ của nhân viên có nhiều đoạn: "Giá trị trung gian lấy theo một đoạn; tổng gross/net là kết quả đầy đủ của kỳ". Hiện từng đoạn để sau P2. | Chế độ thử dùng để kiểm tra công thức, không phải để đối soát kỳ lương; tổng vẫn đúng kernel. Ghi chú tránh người dùng hiểu nhầm. | Backend trả thêm cờ `multiSegment` (hoặc số đoạn) trong kết quả chạy thử; FE hiện ghi chú VI/EN; test. |

## Việc tiếp theo

- Dev1 làm câu 2, 4, 5, 7, 9 trên nhánh `dev1/pay-p2-config-costing`, cập nhật báo cáo dev1, giữ golden không đổi.
- Chờ ngoài: tư vấn thuế/kế toán cho câu 1, 3, 5 (`[verify-legal]`); T&A nguồn giờ dự án (IF-PAY-C-26) và Core danh mục dự án cho câu 7.
- Lúc tích hợp: Recruitment thay `StubOfferSimulator` bằng adapter gọi `PayCostEstimates` (không đổi theo các quyết định trên).
