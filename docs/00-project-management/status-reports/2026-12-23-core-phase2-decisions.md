# Core Phase 2 (module 01): đề xuất quyết định cho các điểm dev nêu ra

Ngày: 2026-12-23. Nhánh: `core/p2`.
Đầu vào: 26 câu hỏi ở mục 6 của [báo cáo tích hợp](2026-12-22-core-p2-integration.md), gom từ mục "Cần PM/BA chốt" trong báo cáo của Dev1..Dev4 (`2026-12-22-core-p2-dev{1..4}.md`).
Nguồn đối chiếu: BRD [01-core.md](../../01-requirements/brd/modules/01-core.md) (BR-CORE-013/015/016/024/057/073/074/086/087/104; C-14, C-16, C-17, C-25), [decision-log.md](../decision-log.md) (§17 CORE-P2-01/02, OD-10, R2-02, R2-17), [mvp-scope.md](../../01-requirements/brd/mvp-scope.md) §9.1.

Đã chốt trước đó, không lặp lại ở đây: **CORE-P2-01/02**, Tenant Owner tự duyệt `core.REORG` và `core.ROLE_GRANT`, hiện ở cả lịch sử phê duyệt và audit log (decision-log §17). Đã làm xong khi tích hợp.

**Đã chốt 2026-12-23** bởi PO/PM (Claude, theo ủy quyền của người dùng): kết quả ở cột "Kết quả", ghi vào decision-log §17 là CORE-P2-03..28. Vòng sửa: câu 1, 2, 6, 8, 10, 12, 14, 19, 20, 23, 24, 26.

**Cách dùng file này.** Mỗi dòng có một đề xuất. Người chốt ghi kết quả vào cột "Kết quả": **Đồng ý**, **Đổi** (kèm phương án), hoặc **Hoãn**. Đề xuất giữ phương án dev đang làm khi phương án đó hợp với BRD và các quyết định đã có. Đề xuất chỉ đổi khi có lý do rõ.

Trạng thái:
- **Giữ:** code hiện tại đúng với đề xuất, không phải sửa gì nếu được đồng ý.
- **Cần code:** đồng ý thì dev phải sửa hoặc làm thêm.
- **Chờ ngoài:** phụ thuộc pháp lý, hạ tầng, nhà cung cấp hoặc module khác.

## Tóm tắt

| Nhóm | Câu | Giữ | Cần code | Chờ ngoài |
|---|---|---|---|---|
| Dev1: tổ chức, vị trí | 1–6 | 3, 5 | 1, 2, 6 | 4 |
| Dev2: workflow | 7–9 | 7, 8, 9 | — | 7 (lịch T&A) |
| Dev3: quyền, thông báo, cấu hình | 10–14 | 11, 13 | 10, 12, 14 | — |
| Dev4: audit, lưu trữ, ký số, tỷ giá | 15–26 | 16, 17, 21 | 23, 24, 26 | 15, 18, 19, 20, 22, 25 |

Câu cần chốt sớm nhất, vì chặn việc khác:
- **14**, SoD trong engine workflow: chặn một phần của BR-CORE-037.
- **15 và 20**: thiếu thì audit và tài liệu không bao giờ được xóa theo hạn.
- **19**: nếu sai thì các job của Core có thể chạy song song trên nhiều máy.

## Dev1: tổ chức, vị trí (BR-CORE-013..016, 022..024)

| # | ID | BR | Câu hỏi | Đề xuất | Lý do | Việc dev nếu đồng ý | Người chốt | Trạng thái | Kết quả |
|---|---|---|---|---|---|---|---|---|---|
| 1 | D-core-01 | 013 | `core.org_change_mode` mặc định là DIRECT (sửa trực tiếp như P1). Tenant mới có nên mặc định PACKAGE_EXCEPT_RENAME? | **Tenant mới: PACKAGE_EXCEPT_RENAME. Tenant đang chạy: giữ DIRECT**, admin tự chuyển khi sẵn sàng. | BR-CORE-013 yêu cầu mọi thay đổi tổ chức qua gói, chỉ cho phép đổi tên đơn giản không cần gói. Tenant đang chạy P1 quen sửa trực tiếp, đổi ngay sẽ làm gián đoạn. Tenant Owner tự duyệt (CORE-P2-01) nên gói không làm chậm tenant nhỏ. | Đổi giá trị mặc định khi khởi tạo tenant mới. Không ghi đè setting của tenant hiện có. Thêm test. | PM + BA | Cần code | **Đồng ý** (PO/PM). Tenant mới PACKAGE_EXCEPT_RENAME, tenant hiện có giữ DIRECT. |
| 2 | D-core-02 | 015 | Hồi tố: mọi gói có ngày hiệu lực trước ngày trình đều cần quyền `core.reorg.backdate`, hay chỉ khi vượt qua kỳ lương đã khóa? BR-CORE-015 và bước P-02 7b nói khác nhau. | **Hai tầng.** (a) Mọi gói hồi tố cần `core.reorg.backdate` kèm lý do, như hiện tại. (b) Gói vượt qua kỳ đã khóa của pháp nhân (C-16 / IF-PAY-P-20) **bị chặn**, phải mở lại kỳ trước. Khi gói được kích hoạt, gửi thông báo kỳ bị ảnh hưởng cho Payroll và T&A. | BR-CORE-015 có cả hai ý: quyền riêng cho hồi tố, và kiểm tra theo trạng thái khóa. Chặn khi vượt kỳ khóa nhất quán với cách T&A xử lý hủy lô chấm công (Q13: 409 `period-closed`). | Thêm bước kiểm tra C-16 qua interface của Payroll. Trong lúc Payroll chưa cung cấp, giữ hành vi hiện tại và đánh dấu `CORE-INTEGRATE`. Thêm sự kiện hoặc thông báo kỳ bị ảnh hưởng. | BA | Cần code | **Đồng ý** (PO/PM). Làm phần (a) giữ nguyên, phần (b) gọi C-16 qua interface Payroll; Payroll chưa có thì giữ `CORE-INTEGRATE`. Thông báo kỳ ảnh hưởng làm ngay. |
| 3 | D-core-03 | 014 | Khi tách (SPLIT), đơn vị nguồn mặc định bị đóng; muốn giữ thì đặt `closeSource=false`. | **Giữ.** | Tách thường thay thế đơn vị cũ. Người lập gói vẫn chọn giữ lại được, và phân tích tác động cho thấy kết quả trước khi duyệt. | — | BA | Giữ | **Đồng ý**, giữ. |
| 4 | D-core-04 | 016 | Ảnh người giữ vị trí trên sơ đồ cần endpoint ảnh của People. Xuất PNG chưa làm, hiện chỉ in PDF qua trình duyệt. | **Ảnh:** People cung cấp endpoint ảnh có kiểm tra quyền; Core chỉ hiện ảnh khi người xem có quyền xem hồ sơ. **PNG:** hoãn, PDF qua trình duyệt đủ cho P2. | BR-CORE-016 mức S. Ảnh là dữ liệu cá nhân nên phải đi qua kiểm tra quyền của People. | People: endpoint ảnh. Core: hiện ảnh khi endpoint có. | PM | Chờ ngoài | **Đồng ý.** Ảnh: chờ People. PNG: hoãn sang sau P2. |
| 5 | D-core-05 | 016 | Người có `core.org_chart.view` có được thấy tên người giữ vị trí không? Hiện là thấy. | **Giữ: thấy tên và chức danh.** Ảnh và các thông tin khác theo câu 4. | Sơ đồ tổ chức dùng để tra cứu ai giữ vị trí nào. Tên và chức danh là thông tin nội bộ thông thường. Quyền xem sơ đồ đã là một quyền riêng. | — | PM + DPO | Giữ | **Đồng ý**, giữ (tên + chức danh). |
| 6 | D-core-06 | 022, 024 | C-25: có tự cập nhật ngân sách FTE, hoặc tạo vị trí PROPOSED, khi nhận `rec.StaffingPlanApproved` không? Nếu có thì ghi đè hay cộng dồn, ngày hiệu lực là ngày nào? | **Không tự ghi.** Khi nhận sự kiện, tạo **đề xuất thay đổi định biên** (ngân sách FTE mới, ngày hiệu lực = ngày bắt đầu kỳ kế hoạch) để admin xem rồi áp dụng. Mỗi dòng kế hoạch có giá trị định biên **tuyệt đối**, nên áp dụng là **ghi đè**, không cộng dồn. | Tự ghi vào định biên làm mất kiểm soát của HR và khó đảo ngược. Dùng giá trị tuyệt đối thì nhận lại cùng sự kiện không làm lệch số (idempotent). | Consumer `rec.StaffingPlanApproved` tạo đề xuất; màn xem và áp dụng; test chạy lại cùng sự kiện. | PM + BA | Cần code | **Đồng ý** (PO/PM). Tạo đề xuất thay đổi định biên, ghi đè giá trị tuyệt đối, không tự áp dụng. |

## Dev2: workflow (BR-CORE-051/053/055/057/058/059)

| # | ID | BR | Câu hỏi | Đề xuất | Lý do | Việc dev nếu đồng ý | Người chốt | Trạng thái | Kết quả |
|---|---|---|---|---|---|---|---|---|---|
| 7 | D-core-07 | 057 | Lịch làm việc mặc định khi chưa có lịch của T&A: T2–T6, 08:00–12:00 và 13:00–17:00. Có cần sáng thứ Bảy, hoặc giờ làm riêng theo tenant? | **Giữ mặc định.** Khi T&A cung cấp lịch (C-14), lịch của T&A thay thế mặc định, nên không làm cấu hình riêng theo tenant ở Core. | BR-CORE-057 tính SLA theo lịch của người yêu cầu từ T&A. Làm thêm cấu hình ở Core sẽ trùng với T&A. | — | BA | Giữ; chờ T&A (C-14) | **Đồng ý**, giữ mặc định đến khi có C-14. |
| 8 | D-core-08 | 055 | Khi thu hồi hoặc hết hạn ủy quyền, task đang chờ người được ủy quyền trả về người ủy quyền. | **Giữ.** Người ủy quyền nhận thông báo về các task được trả lại. | Hết ủy quyền nghĩa là người ủy quyền đã quay lại. Để task ở người được ủy quyền sẽ thành người duyệt không có thẩm quyền. | Kiểm tra đã có thông báo; nếu chưa thì thêm. | BA | Giữ | **Đồng ý**, giữ; bổ sung thông báo trả task nếu chưa có. |
| 9 | D-core-09 | 059, 074 | Trang duyệt qua link e-mail chỉ hiện tên quy trình, bước và người gửi. Có cần hiện tóm tắt nội dung yêu cầu không? | **Giữ: không hiện tóm tắt.** Muốn xem chi tiết thì đăng nhập. | BR-CORE-074: nội dung nhạy cảm mặc định chỉ đi qua deep link bảo mật. Link một lần không cần đăng nhập, nên ai có e-mail sẽ thấy được tóm tắt. | — | PM + DPO | Giữ | **Đồng ý**, giữ (không hiện tóm tắt). |

## Dev3: quyền, thông báo, cấu hình (BR-CORE-036/037/071..073/083/086, NFR-CORE-013)

| # | ID | BR | Câu hỏi | Đề xuất | Lý do | Việc dev nếu đồng ý | Người chốt | Trạng thái | Kết quả |
|---|---|---|---|---|---|---|---|---|---|
| 10 | D-core-10 | 086 | Giá trị trường tùy chỉnh P3 đang mã hóa bằng khóa riêng cho từng giá trị, nằm dưới khóa của tenant, không theo khóa của từng người. Vì vậy chưa xóa được dữ liệu của riêng một người bằng cách hủy khóa (crypto-shred). | **Đổi: dùng khóa theo chủ thể dữ liệu (subject key)** khi bản ghi gắn với một người (nhân viên, ứng viên). Bản ghi tổ chức (đơn vị, địa điểm, pháp nhân) giữ khóa tenant. | Chú thích trong DDL và mô hình khóa chủ thể đều để xóa được dữ liệu P3 của từng người khi có yêu cầu DSR. Hiện các trường P3 mới gắn vào bản ghi tổ chức, nên đổi bây giờ còn rẻ. | Chọn khóa theo loại đối tượng. Áp dụng khi People đăng ký trường tùy chỉnh cho hồ sơ nhân sự. Thêm test crypto-shred. | PM + DPO | Cần code (khi People đăng ký trường) | **Đồng ý** (PO/PM), làm ngay trong vòng sửa: chọn khóa theo loại đối tượng (subject key cho bản ghi gắn với một người), có test crypto-shred với target giả lập. |
| 11 | D-core-11 | 073 | Bản tin tổng hợp chỉ có tiêu đề và link. Trạng thái gửi theo dõi trên một lượt gửi đại diện (delivery "carrier"). | **Giữ.** | Đúng với BR-CORE-074: không đưa nội dung vào kênh văn bản thường. Một lượt gửi đại diện là đủ để biết bản tin đã đi chưa. | — | BA | Giữ | **Đồng ý**, giữ. |
| 12 | D-core-12 | 073 | Giờ yên lặng chỉ áp dụng cho e-mail không bắt buộc. "Bắt buộc" được xác định theo nhóm (SECURITY, WORKFLOW, PAYSLIP) hoặc theo sự kiện có cờ `mandatory`. | **Giữ**, nhưng nhóm WORKFLOW chỉ tính là bắt buộc với task có SLA hoặc đã quá hạn. Thông báo workflow thông thường vẫn tuân theo giờ yên lặng. | Nếu cả nhóm WORKFLOW là bắt buộc, giờ yên lặng gần như vô tác dụng với người duyệt. Thông báo bảo mật và phiếu lương thì cần đến ngay. | Tinh chỉnh quy tắc xác định "bắt buộc" cho WORKFLOW; thêm test. | BA | Cần code (nhỏ) | **Đồng ý**, tinh chỉnh WORKFLOW chỉ bắt buộc khi có SLA hoặc quá hạn. |
| 13 | D-core-13 | 072 | Người dùng tắt hẳn một nhóm thông báo thì không tạo thông báo nào cho họ. | **Giữ.** Sự kiện bắt buộc không tắt được và vẫn đến ít nhất qua kênh trong ứng dụng. | Đúng ý BR-CORE-072: người dùng chọn kênh và nhóm. Phần bắt buộc đã được bảo vệ. | — | BA | Giữ | **Đồng ý**, giữ. |
| 14 | D-core-14 | 037 | SoD SAME_ACTOR trong engine workflow: quy tắc SoD so mã quyền, còn bước workflow không gắn mã quyền nào. | **Gắn quyền cho bước:** mỗi loại quy trình khai báo mã quyền mà bước duyệt sử dụng (mặc định một quyền cho cả quy trình, ghi đè được theo bước). Engine loại khỏi bước sau những người duyệt đã dùng quyền xung đột với SAME_ACTOR ở bước trước. Không còn ai thì áp dụng fallback của bước. | Không có ánh xạ bước → quyền thì engine không biết người duyệt trước đã dùng quyền gì. Khai báo theo loại quy trình là ít việc nhất cho các module. | Mở rộng `ProcessTypeDefinition` và SPI workflow; engine kiểm tra khi giao task; IT. Gỡ đánh dấu ở `SodService:198`. | PM + BA | Cần code | **Đồng ý** (PO/PM). Gắn mã quyền theo loại quy trình, ghi đè theo bước; làm trong vòng sửa. |

## Dev4: audit, lưu trữ, ký điện tử, tỷ giá (BR-CORE-087/088/092/094/103/104)

| # | ID | BR | Câu hỏi | Đề xuất | Lý do | Việc dev nếu đồng ý | Người chốt | Trạng thái | Kết quả |
|---|---|---|---|---|---|---|---|---|---|
| 15 | D-core-15 | 094, 104 | Các mức sàn `RETENTION.AUDIT_SECURITY_YEARS`, `RETENTION.AUDIT_GENERAL_YEARS`, `RETENTION.ACCOUNTING_DOCUMENT_YEARS`, `RETENTION.<CLASS>_YEARS` phải có trong gói tham số pháp lý; chưa có thì hệ thống không xóa gì. | **Giữ cơ chế "chưa có tham số thì không xóa".** Pháp lý cung cấp giá trị: theo BR-CORE-094, sự kiện bảo mật ≥ 2 năm; sự kiện lương và kế toán ≥ 10 năm `[verify-legal]`. | Thiếu tham số mà vẫn xóa thì có thể mất bằng chứng bắt buộc. Không xóa là phương án an toàn. | Khi có giá trị: thêm vào gói tham số pháp lý. Không phải sửa code. | BA + pháp lý | Chờ ngoài | **Đồng ý giữ cơ chế** "chưa có tham số thì không xóa". Giá trị sàn: BA + pháp lý cung cấp `[verify-legal]`; không đưa giá trị tạm vào gói pháp lý. |
| 16 | D-core-16 | 094 | Phân nhóm sự kiện audit (SECURITY / PAYROLL_ACCOUNTING / GENERAL). | **Giữ cách phân hiện tại.** BA rà danh sách trong báo cáo Dev4. Mọi sự kiện thuộc schema `pay` và sự kiện kế toán của SaaS phải vào PAYROLL_ACCOUNTING. Sự kiện chưa phân loại mặc định vào nhóm có hạn dài nhất. | Phân nhầm vào nhóm có hạn ngắn hơn sẽ xóa sớm hơn luật cho phép. Mặc định vào nhóm hạn dài là an toàn. | Kiểm tra quy tắc mặc định; nếu chưa có thì thêm. | BA | Giữ | **Đồng ý**, giữ; mặc định nhóm hạn dài nhất cho sự kiện chưa phân loại. |
| 17 | D-core-17 | 092 | Thời hạn giữ bản WORM của anchor (mặc định 11 năm). | **Giữ 11 năm** (= sàn 10 năm của nhóm lương và kế toán + 1 năm dự phòng). | Anchor phải sống lâu hơn mọi bản ghi audit mà nó bảo vệ. Nếu sàn pháp lý đổi (câu 15), tính lại theo sàn lớn nhất + 1. | — | PM | Giữ | **Đồng ý**, giữ 11 năm. |
| 18 | D-core-18 | 092 | Cần adapter object storage có object lock thật (S3 Object Lock / MinIO). | **Đưa vào hạng mục hạ tầng chung** với mục 1 của báo cáo kiểm chứng 2026-12-13 (adapter `ObjectStorage` production, bộ quét virus, KMS). Dùng chế độ COMPLIANCE, nhà cung cấp cloud trong nước theo OD-1. | Cùng quyết định hạ tầng đang mở. Làm riêng sẽ trùng việc. | Hạ tầng SaaS: adapter thật. Core không phải sửa. | Architect + hạ tầng | Chờ ngoài (chặn go-live) | **Đồng ý.** Gộp vào hạng mục hạ tầng chung (OD-1), ghi là điều kiện chặn go-live. |
| 19 | D-core-19 | — | Advisory lock kiểu session của scheduler cần kết nối thẳng tới DB SaaS, không qua PgBouncer ở chế độ transaction. Nay áp dụng cho cả 5 job Core đã chuyển sang scheduler. | **Đồng ý: scheduler dùng một pool kết nối riêng, đi thẳng tới DB.** Hoặc đổi sang lock theo transaction (`pg_try_advisory_xact_lock`) nếu job chạy gọn trong một transaction. Architect chọn. | Qua PgBouncer ở chế độ transaction, lock kiểu session không giữ được, nên nhiều máy có thể chạy cùng một job. | Cấu hình pool riêng trong hạ tầng, hoặc đổi kiểu lock; test chạy hai máy. | Architect + DBA | Chờ ngoài | **Đổi** (PO/PM chốt): làm ngay, không chờ. Scheduler dùng datasource riêng kết nối thẳng DB (`yhrm.scheduler.datasource.*`, mặc định trỏ datasource chính ở dev/test); hạ tầng cấu hình endpoint không qua PgBouncer transaction mode. |
| 20 | D-core-20 | 094 | Hàm `audit.purge_partition` cần owner là `yhrm_owner` (có BYPASSRLS). | **Đồng ý**, với hai điều kiện: hàm chỉ được gọi bởi role của job lưu trữ, và mỗi lần gọi ghi log append-only (đã có). DBA rà quyền. | Xóa nguyên partition phải vượt RLS. Giới hạn người được gọi thì quyền mạnh này không bị lạm dụng. | Migration cấp và thu hồi quyền EXECUTE; test quyền DB. | DBA | Chờ ngoài | **Đổi** (PO/PM chốt): làm ngay migration owner `yhrm_owner` + chỉ role job lưu trữ được EXECUTE, có test quyền; DBA rà lại khi review. |
| 21 | D-core-21 | 090, DSR | Audit cũ có thể chứa dữ liệu P1 (tên, e-mail). Khi có yêu cầu DSR, các bản ghi này vẫn giữ vì audit không bao giờ xóa. | **Giữ.** Ghi rõ trong phản hồi DSR (RETAINED_LEGAL) và trong danh mục dữ liệu cá nhân là dữ liệu được giữ vì nghĩa vụ pháp lý, và chỉ người có `AUDIT_VIEW` xem được. | BR-CORE-092 cấm sửa hoặc xóa audit. Luật BVDLCN cho phép giữ dữ liệu khi có nghĩa vụ pháp lý. Cần DPO xác nhận. | — | DPO | Giữ | **Đồng ý**, giữ; DPO ghi nhận trong danh mục DLCN. |
| 22 | D-core-22 | 088 | Chưa có nguồn tỷ giá tham chiếu (SBV / ngân hàng), và chưa có quy tắc xử lý dòng giá trị giữ chỗ (sentinel). | **Hoãn nguồn tự động.** Trong lúc chờ, tenant tự nhập hoặc import tỷ giá. API trả 422 khi tỷ giá quá cũ, đúng như hiện tại. Nguồn tự động đi qua integration hub của SaaS khi có nhu cầu trả lương bằng ngoại tệ. | Tính lương đa tiền tệ là P2 (R2-09). Chưa có tenant nào cần, nên không đáng làm tích hợp ngay. | — | PM | Chờ ngoài | **Đồng ý**, hoãn nguồn tự động. |
| 23 | D-core-23 | 092 | Kiểm tra toàn bộ chuỗi mỗi ngày có thể tốn khi chuỗi dài. | **Hằng ngày kiểm tra phần mới kể từ lần trước, kiểm tra toàn bộ mỗi Chủ nhật** (`yhrm.audit.verify.full-day=SUNDAY`). | Phần mới vẫn được kiểm hằng ngày. Kiểm toàn bộ hằng tuần vẫn phát hiện được sửa đổi lùi về trước. | Đặt cấu hình mặc định; ghi vào runbook. | PM | Cần code (cấu hình) | **Đồng ý**, làm ngay (cấu hình + runbook). |
| 24 | D-core-24 | 104 | Tenant muốn giữ tài liệu lâu hơn mức sàn (ghi đè `saas.retention_policy`) chưa được nối. Ngưỡng ARCHIVED đang là property hệ thống, chưa phải setting của tenant. | **Làm cả hai trong P2:** đọc phần ghi đè của tenant từ chính sách lưu trữ SaaS (chỉ cho phép dài hơn sàn), và chuyển ngưỡng ARCHIVED thành setting của tenant. | BR-CORE-104 nói lớp lưu trữ trỏ vào chính sách lưu trữ của SaaS. Nếu chưa nối thì tenant đặt giữ lâu hơn sẽ bị bỏ qua. | Đọc phần ghi đè qua C-26; thêm setting; IT. | BA | Cần code | **Đồng ý**, làm trong vòng sửa. |
| 25 | D-core-25 | 103 | Chưa chọn nhà cung cấp ký điện tử (Q-06) và chưa có webhook. Hiện chỉ ký được PDF. | **Đưa lên PO chọn nhà cung cấp.** Giữ interface và provider giả. Webhook đi qua integration hub của SaaS. Chỉ ký PDF là đủ, vì hợp đồng và phụ lục đều sinh ra PDF. | Chọn nhà cung cấp là quyết định thương mại. BR-CORE-103 mức S. | — | PO | Chờ ngoài | **Hoãn** (PO): chưa chọn nhà cung cấp cho đến khi hợp đồng điện tử thành bắt buộc hoặc có khách hàng yêu cầu; giữ interface + provider giả. |
| 26 | D-core-26 | 087 | Gửi thông báo master data đang chạy đồng bộ cho mọi tenant ngay sau khi nạp bản phát hành. Nhiều tenant thì nên chuyển sang hàng đợi job. | **Đồng ý chuyển sang hàng đợi job:** mỗi tenant một job, có retry. Job bù hằng ngày đã có nên giữ làm lưới an toàn. | Gửi đồng bộ làm việc nạp bản phát hành chậm theo số tenant, và một tenant lỗi có thể làm hỏng cả lượt. | Tách phân phối ra job theo tenant; test với nhiều tenant. | Architect | Cần code | **Đồng ý**, làm trong vòng sửa. |

## Việc tiếp theo sau khi chốt

1. Ghi các dòng đã chốt vào [decision-log.md](../decision-log.md) §17 (CORE-P2-03 trở đi).
2. Gom các dòng "Cần code" thành một vòng sửa trên `core/p2`: 1, 2, 6, 10, 12, 14, 23, 24, 26.
3. Chuyển các dòng "Chờ ngoài" cho người phụ trách: pháp lý (15), hạ tầng và DBA (18, 19, 20), PO (25), People (4, và 10 khi People đăng ký trường), T&A (7).

## Phụ lục: câu hỏi mới từ vòng sửa theo quyết định (PO/PM chốt 2026-12-23)

Nguồn: mục "Cần PM/BA chốt" trong `2026-12-23-core-p2-decisions-devA.md` và `2026-12-23-core-p2-decisions-devB.md`. Chi tiết quyết định: decision-log §17, CORE-P2-29..37.

| ID | Câu hỏi | Quyết định | Việc tiếp |
|---|---|---|---|
| CORE-P2-29 | WARN có loại người duyệt không | Không; chỉ BLOCK loại | — |
| CORE-P2-30 | Quy tắc có hướng | Giữ; hai chiều = hai quy tắc | Ghi chú trên màn SoD |
| CORE-P2-31 | Khai báo quyền của bước duyệt | Ô chọn quyền theo bước trong designer; module khai báo khi cần | **Core làm ngay** |
| CORE-P2-32 | Dòng kế hoạch chưa có vị trí | Không tự tạo; nút "Tạo vị trí" điền sẵn | **Core làm ngay** |
| CORE-P2-33 | Phản hồi cho Recruitment | Sự kiện `core.HeadcountProposalResolved` | **Core làm ngay**; Recruitment consume ở vòng sau |
| CORE-P2-34 | Khoảng kỳ hồi tố | Giữ theo ngày | — |
| CORE-P2-35 | `mandatory` trong WORKFLOW | Giữ | — |
| CORE-P2-36 | Việc vận hành | Điều kiện go-live, không chặn merge | Hạ tầng, DBA, release job |
| CORE-P2-37 | `SubjectKeys` production, target của People | Fail closed là đúng; SaaS và People làm | SaaS, People |
