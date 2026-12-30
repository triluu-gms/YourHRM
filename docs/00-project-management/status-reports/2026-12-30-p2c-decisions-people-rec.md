# P2C – PM/BA chốt câu hỏi mở People và Recruitment (PPL-P2C-09..22, REC-P2C-01..08)

Ngày: 2026-12-30 · Vai trò: PM/BA (người dùng ủy quyền quyết định nghiệp vụ) · Phạm vi: People, Recruitment và phần bàn giao tuyển dụng giữa hai module.

Nguồn câu hỏi:
- [2026-12-29-p2c-dev2.md](2026-12-29-p2c-dev2.md) §5 (People) và §4 (quyền LINE_MANAGER).
- [2026-12-30-p2c-dev8.md](2026-12-30-p2c-dev8.md) §4 (câu hỏi phát sinh sau PPL-P2C-05..08; bản thân 05..08 đã chốt ở [2026-12-30-ppl-p2c-gap-decisions.md](2026-12-30-ppl-p2c-gap-decisions.md)).
- [2026-12-29-p2c-dev5.md](2026-12-29-p2c-dev5.md) "Cần PM/BA chốt" (Recruitment) và Q-05 của BRD 05 (Dev5 ghi "chờ Q-05").

**Không thuộc file này** (PM/BA khác chốt): chính sách cột khi xuất dữ liệu tenant (`_bidx`, mật khẩu phiếu lương; P2C-D5-03), kênh đồng ý của registry SaaS (P2C-D5-01), phần nội bộ Payroll/T&A.

Căn cứ: BRD [02-people.md](../../01-requirements/brd/modules/02-people.md) (BR-PPL-070/080–084/121/140, NFR-PPL-005, IN-11), BRD [05-recruitment.md](../../01-requirements/brd/modules/05-recruitment.md) (P-REC-10, BR-REC-046/050/052/053/059/061, §7.2 P1–P3, §7.3, D7, NFR-REC-002/003/006/007, C-11, Q-05/Q-06), [gap-analysis](../../01-requirements/brd/gap-analysis.md) GAP-021, decision-log R2-02 và §20, ADR-0013; BLLĐ 2019, NĐ 13/2023, NĐ 145/2020 `[verify-legal]`.

Nguyên tắc: chọn phương án tối thiểu, an toàn; không tự động hóa thao tác có hậu quả pháp lý; không thêm quyền mới. Ô "Xác nhận" để trống = PM/BA chốt luôn, không cần ai ký thêm.

Số đuôi Dev2 §5 → mã: 1→09, 2→10, 3→11, 4→12, 5→13, 6→14, 7→15; câu §5.8 (lỗ hổng 1–8) đã xử lý bởi PPL-P2C-05..08 và Dev8, phần còn lại ở PPL-P2C-17/18.

## Tóm tắt

| Mã | Chủ đề | Quyết định ngắn | Dev |
|---|---|---|---|
| PPL-P2C-09 | Recruitment sửa/rút sau khi HR đã nhận | Không tự hủy; giữ `needs_review` + thông báo HR; HR hủy tuyển / áp dụng thay đổi bằng luồng sẵn có; đóng cờ phải ghi kết quả xử lý | S |
| PPL-P2C-10 | INTERNAL_TRANSFER | Không tự áp dụng; HR áp dụng qua điều chuyển + thay đổi lương điền sẵn từ hồ sơ, rồi hồ sơ thành PROCESSED và báo ACCEPTED cho Recruitment | M |
| PPL-P2C-11 | Vị trí adapter `RecruitmentHireHandoffSource` | Chuyển vào module recruitment (recruitment cài cổng của People) | S (gộp với 13) |
| PPL-P2C-12 | Mã danh mục rec↔hr (422 `unknown-code`) | Danh mục Core là nguồn duy nhất; Recruitment kiểm tra khi nhập; People cho HR sửa mã khi nhận thay vì chặn cứng | S + S |
| PPL-P2C-13 | Tài khoản ngân hàng trong bàn giao | Có: thêm nhóm Bank vào cổng People; khi nhận tạo tài khoản chính; lỗi kiểm tra thì bỏ qua kèm cảnh báo | M |
| PPL-P2C-14 | Mẫu `HR_LABOUR_BOOK` | Giữ mẫu HTML của tenant + `book.entries` tạm thời; pháp chế xác nhận danh sách trường theo NĐ 145/2020 Điều 3 | Không (chờ pháp lý) |
| PPL-P2C-15 | Che dữ liệu non-prod | Che lương **mặc định bật**; chỉ vận hành nền tảng chạy, có phiếu thay đổi; không ghi audit trong ứng dụng | S |
| PPL-P2C-16 | LINE_MANAGER có `hr.discipline.view`? | Không cấp mặc định; tenant tự thêm qua vai trò tùy chỉnh phạm vi nhóm | Không |
| PPL-P2C-17 | Danh sách toàn tenant, lý do hủy tạm đình chỉ, biên bản không ký số | Chấp nhận cách Dev8 làm; biên bản = bản scan ký tay cho đến khi có nhà cung cấp ký số | Không |
| PPL-P2C-18 | Đóng vụ kỷ luật (CLOSED) | Sa thải đóng ngay khi duyệt; "kết thúc không xử lý" khác "hủy"; cho kết thúc không xử lý cả từ OPEN; gợi ý mở hồ sơ nghỉ việc sau sa thải | S |
| PPL-P2C-19 | Tên khóa cài đặt sau thử việc | Tên chuẩn = `hr.contract.after_probation.default_type` + `…default_term_months` | Không |
| PPL-P2C-20 | Trường "hợp đồng sau thử việc" trong offer | Có, tùy chọn; truyền qua bàn giao; chưa có thì dùng mặc định tenant | M |
| PPL-P2C-21 | Chặn tự ghi kết quả thử việc dựa trên ESS | Chấp nhận rủi ro còn lại ở P2; dùng API Core khi có | Không |
| PPL-P2C-22 | Peer chấm mục tiêu + năng lực; mở lại mục tiêu không check-in | Xác nhận cách Dev8 làm | Không |
| REC-P2C-01 | Ước tính chi phí offer: override version, phụ cấp | Giữ 0 = "không rõ"; chỉ lương cơ bản, hiện rõ "chưa gồm phụ cấp" | S |
| REC-P2C-02 | Policy lưu giữ CANDIDATE / CANDIDATE_TALENT_POOL | Seed mặc định 12 tháng / 24 tháng, ẩn danh hóa; tenant chỉ được rút ngắn | S |
| REC-P2C-03 | CAPTCHA | Chưa chọn nhà cung cấp; prod không được chạy verifier stub; tạm dựa vào giới hạn tần suất | S |
| REC-P2C-04 | Trang tuyển dụng SSR hay SPA | SPA cho P2; đo NFR-REC-002 trước go-live; SSR là phương án nếu không đạt | S |
| REC-P2C-05 | Mã lý do từ chối offer | Giữ 5 mã cố định; OTHER bắt buộc ghi chú | S |
| REC-P2C-06 | Lịch thử lại job board, người nhận | Giữ lịch 5/15/45/135 phút; báo người tạo tin + recruiter phụ trách vị trí | S |
| REC-P2C-07 | Phân tích CV ra nước ngoài | Setting tenant mặc định tắt; chỉ bật khi đã có hồ sơ đánh giá chuyển dữ liệu ra nước ngoài và thông báo ứng viên | S |
| REC-P2C-08 | Talent pool dùng chung giữa các pháp nhân (Q-05) | Không ở P2 | Không |

---

## People và bàn giao tuyển dụng

### PPL-P2C-09 – Recruitment sửa/rút hồ sơ sau khi HR đã nhận

- **Câu hỏi:** Khi `rec.HireAmended` / `rec.HireWithdrawn` đến sau khi HR đã nhận (PROCESSED), có tự hủy PRE_HIRE nếu chưa đến ngày vào làm không?
- **Quyết định:** **Không tự hủy, không tự áp dụng.** Giữ cờ `needs_review` như hiện nay, bổ sung:
  1. Gửi thông báo `hr.HireHandoffNeedsReview` (in-app + e-mail) cho người có `hr.employment.create` trên pháp nhân của hồ sơ, nêu loại thay đổi (sửa / rút) và ngày vào làm.
  2. HR xử lý bằng luồng sẵn có:
     - **Rút, employment còn PRE_HIRE:** hủy tuyển (luồng hủy tuyển hiện có, phát `people.HireCancelled` cho Recruitment).
     - **Rút, employment đã ACTIVE** (đã qua ngày vào làm): không hủy; đi luồng nghỉ việc với lý do phù hợp.
     - **Sửa** (ngày vào làm, vị trí, lương): HR áp dụng qua phân công / hợp đồng / bản ghi lương với ngày hiệu lực đúng.
  3. `resolveReview` bắt buộc ghi chú kết quả xử lý (1..500 ký tự), có audit `RESOLVE_HIRE_HANDOFF_REVIEW`.
- **Lý do:** Lúc này có thể đã có hợp đồng ký, giấy phép lao động, tài khoản người dùng. Tự hủy có thể xóa sai một quan hệ lao động đã phát sinh. HR cần xem rồi chọn hủy tuyển hay chấm dứt.
- **Thực hiện:** People – thông báo, ghi chú bắt buộc và audit cho `resolveReview`, FE drawer ghi chú. Test: rút sau khi nhận → thông báo + cờ; đóng cờ không có ghi chú → 422.
- **Xác nhận:** —

### PPL-P2C-10 – INTERNAL_TRANSFER từ tuyển dụng

- **Câu hỏi:** Giữ HR điều chuyển thủ công (GAP-021) hay People tự tạo điều chuyển từ hồ sơ?
- **Quyết định:** **Không tự áp dụng** (đúng BR-REC-053 và đề xuất GAP-021: People áp dụng bằng quy trình thay đổi công việc và thay đổi lương của chính mình). Trên trang hồ sơ bàn giao, hồ sơ INTERNAL_TRANSFER có nút **"Tạo điều chuyển"**:
  - Mở form thay đổi phân công của employment hiện có. Các trường điền sẵn từ hồ sơ: đơn vị, vị trí, chức danh, ngạch/bậc, nơi làm việc, ngày hiệu lực.
  - Nếu hồ sơ có lương mới thì mở thêm thay đổi lương điền sẵn.
  - HR sửa được, rồi lưu qua luồng/phê duyệt hiện có (kể cả sinh quyết định điều chuyển, BR-PPL-130).
  - Khi phân công đã lưu: hồ sơ → PROCESSED, `employment_id` = employment hiện có, phát `people.HireHandoffProcessed` ACCEPTED (có `assignmentId`) để Recruitment đóng hồ sơ.
  - HR vẫn từ chối được như hồ sơ tuyển mới.
  - Lỗi `handoff-internal-transfer` chỉ còn áp dụng cho API "nhận" của tuyển mới.
- **Lý do:** Điều chuyển có thể phải phê duyệt, cần quyết định và có thể đổi lương. Áp dụng tự động sẽ bỏ qua các bước này. Nhưng nếu không phát ACCEPTED thì Recruitment không bao giờ đóng được hồ sơ.
- **Thực hiện:** People BE + FE (M). Test: tạo điều chuyển từ hồ sơ → phân công mới đúng ngày hiệu lực, hồ sơ PROCESSED, sự kiện ACCEPTED; employment không còn ACTIVE → 422.
- **Xác nhận:** —

### PPL-P2C-11 – Vị trí adapter `RecruitmentHireHandoffSource`

- **Câu hỏi:** Để adapter ở module app hay chuyển vào recruitment?
- **Quyết định:** Chuyển vào **module recruitment**. Recruitment cài cổng `people.api.HireHandoffSource` trên `HireHandoffs` của chính nó (gợi ý `vn.yourhrm.recruitment.internal.hire.PeopleHireHandoffSource`, giữ cách chạy dưới danh tính dịch vụ). Xóa `vn.yourhrm.integration.RecruitmentHireHandoffSource` ở app. People giữ fallback `NONE`.
- **Lý do:** Chiều phụ thuộc rec → people cho phép việc này. Bên cung cấp dữ liệu sở hữu adapter, nên khi gói pull thay đổi (ví dụ thêm Bank, PPL-P2C-13) chỉ phải sửa một module. App chỉ còn làm việc nối dây.
- **Thực hiện:** Recruitment (S), làm chung với PPL-P2C-13. Sau khi chuyển: `ModularityTest`, `ArchitectureTest`, `HireHandoffIT` xanh.
- **Xác nhận:** —

### PPL-P2C-12 – Mã danh mục giữa `rec` và `hr` (422 `unknown-code`)

- **Câu hỏi:** Hồ sơ mang mã giới tính và các mã danh mục khác của rec. Nếu mã không có trong danh mục `hr` thì HR nhận bị 422 và không có cách sửa.
- **Quyết định:**
  1. **Danh mục master data của Core là nguồn duy nhất** cho các mã đi qua bàn giao: giới tính (danh mục `GENDER`), quốc tịch (`core.country`, mã ISO 2 ký tự), loại hợp đồng (`CONTRACT_TYPE`, cùng tập giá trị People nhận: PROBATION, DEFINITE, INDEFINITE, SEASONAL, APPRENTICE, INTERNSHIP), cấp công việc (`jobLevelCode`). Recruitment không giữ danh mục riêng cho các trường này.
  2. **Recruitment kiểm tra khi nhập:** tạo/sửa ứng viên, hồ sơ trước nhận việc và offer đều kiểm tra mã theo cùng danh mục Core (cùng cách `PersonSupport.code`), trả 422 `unknown-code` ngay tại màn hình nhập.
  3. **People không chặn cứng khi nhận:** API nhận có thêm `genderCode`, `nationalityCode` tùy chọn để ghi đè mã của hồ sơ. Nếu mã trong hồ sơ không hợp lệ thì lỗi 422 `unknown-code` phải có đường dẫn trường (`person.genderCode`…). Drawer nhận hiển thị trường đó để HR chọn lại mã đúng rồi gửi lại.
- **Lý do:** Sửa từ gốc để dữ liệu mới không sai, đồng thời gỡ bế tắc cho hồ sơ cũ hoặc hồ sơ đã tạo trước khi có kiểm tra. People vẫn là bên giữ dữ liệu chuẩn.
- **Thực hiện:** Recruitment BE (S): kiểm tra mã qua `core.api` master data. People BE + FE (S): trường ghi đè, lỗi có đường dẫn trường. Test: hồ sơ có mã giới tính lạ → nhận lỗi 422 có trường; gửi lại kèm ghi đè → nhận thành công.
- **Xác nhận:** —

### PPL-P2C-13 – Tài khoản ngân hàng trong bàn giao

- **Câu hỏi:** Gói pull của People không có tài khoản ngân hàng. Có thêm vào hợp đồng IF với Recruitment không?
- **Quyết định:** **Có.** BRD 05 §7.3 nhóm Bank và IN-11 đã quy định nội dung này (People sở hữu tài khoản ngân hàng, R2-02 #5). Recruitment `HireHandoffs.Bank` đã có, chỉ cổng People còn thiếu.
  1. Thêm `Bank(bankCode, branchName, accountNumber, holderName)` vào `HireHandoffSource.Package`. Giữ quy tắc D7: không có P3 trong sự kiện; chỉ lấy qua pull; mã hóa bằng khóa PERSON.
  2. Khi HR nhận hồ sơ tuyển mới và gói có Bank: tạo tài khoản ngân hàng **chính (nhận lương)** cho person, hiệu lực từ ngày vào làm, qua đúng dịch vụ và kiểm tra hiện có của People (mã ngân hàng trong master data Core, định dạng số tài khoản…).
  3. Nếu kiểm tra lỗi hoặc thiếu dữ liệu: **không làm hỏng việc nhận hồ sơ**. Bỏ qua tài khoản, trả cảnh báo `handoff-bank-skipped` (kèm lý do, không kèm số tài khoản), HR nhập tay sau.
  4. Hồ sơ tuyển lại (đã có person) mà person đã có tài khoản chính: không thay; chỉ cảnh báo nếu khác.
  5. Audit ghi `bankCreated: true/false`, không ghi số tài khoản.
- **Lý do:** Đúng BRD, giảm nhập lại dữ liệu nhạy cảm và giảm sai số tài khoản ngay kỳ lương đầu.
- **Thực hiện:** People + Recruitment adapter (M, chung với PPL-P2C-11). Test: nhận có Bank → tài khoản chính được tạo, mã hóa; mã ngân hàng lạ → nhận thành công kèm cảnh báo; log và sự kiện không chứa số tài khoản.
- **Xác nhận:** —

### PPL-P2C-14 – Mẫu `HR_LABOUR_BOOK` (sổ quản lý lao động)

- **Câu hỏi:** Mẫu HTML của tenant, danh sách nhân viên nằm ở trường nhiều dòng `book.entries`. Bố cục có đúng mẫu luật định không?
- **Quyết định:** Giữ cách làm hiện tại làm phương án tạm, kể cả ghi chú kỹ thuật `white-space: pre-line`. Luật quy định **nội dung** của sổ (NĐ 145/2020 Điều 3), không bắt buộc một bố cục cố định cho sổ điện tử `[verify-legal]`. Điều kiện chấp nhận: sổ của từng pháp nhân phải có đủ các trường luật định cho mỗi người lao động, xuất được để thanh tra. Nếu pháp chế yêu cầu dạng bảng một dòng mỗi người, Dev làm thêm biến danh sách có cấu trúc cho mẫu (M), không làm trước.
- **Lý do:** Tránh làm lại khi chưa có ý kiến pháp lý. Dữ liệu trong `hr` đã đủ để dựng bảng sau này.
- **Thực hiện:** Không đổi code lúc này.
- **Xác nhận:** Pháp chế `[verify-legal]`: danh sách trường bắt buộc và yêu cầu về hình thức (có cần theo mẫu ban hành kèm văn bản nào không, TT 09/2020/TT-BLĐTBXH hay văn bản khác).

### PPL-P2C-15 – Che dữ liệu `hr` trên bản sao non-prod

- **Câu hỏi:** Có che (co giãn) lương mặc định không? Ai được chạy script? Có ghi audit không?
- **Quyết định:**
  1. **Che lương mặc định bật.** Script chạy với hành vi của `yhrm.mask_salary=on` khi không đặt gì. Muốn giữ lương thật thì phải đặt rõ `yhrm.mask_salary='off'`, chỉ cho môi trường kiểm thử hiệu năng hoặc đối soát nội bộ có phê duyệt của chủ sở hữu dữ liệu (tenant).
  2. **Người chạy:** chỉ đội vận hành nền tảng (DBA) trên bản sao đã tách khỏi prod, kèm phiếu thay đổi ghi tenant, môi trường đích, người yêu cầu. Script không đưa vào ứng dụng và không cấp cho người dùng tenant.
  3. **Audit:** không ghi vào chuỗi audit của tenant (đây là bản sao, không phải thay đổi nghiệp vụ). Bằng chứng là phiếu thay đổi + kết quả kiểm tra cuối của script (không còn P3), lưu ở hệ thống phiếu của vận hành.
- **Lý do:** Lương là dữ liệu cá nhân (NĐ 13/2023) và nhạy cảm về kinh doanh. Bản sao non-prod có nhiều người truy cập hơn nên mặc định phải an toàn. Ghi audit vào một bản sao sắp bị thay đổi thì không có giá trị chứng cứ.
- **Thực hiện:** People/DB (S): đổi mặc định trong `mask_nonprod_hr.sql`, cập nhật chú thích và `MaskNonProdHrIT`. Ghi quy trình vào runbook vận hành.
- **Xác nhận:** DPO `[DPO]` xác nhận quy trình bản sao non-prod.

### PPL-P2C-16 – LINE_MANAGER có `hr.discipline.view` phạm vi nhóm?

- **Câu hỏi:** Dev2 §4 đề xuất cấp nếu PO đồng ý.
- **Quyết định:** **Không cấp mặc định** cho vai trò hệ thống LINE_MANAGER. Tenant cần thì tạo vai trò tùy chỉnh có `hr.discipline.view` phạm vi cấp dưới/đơn vị. Không đổi `SystemRoleService`. Giữ nguyên các quyền khác Dev2 đề xuất ở §4 (LINE_MANAGER không có `hr.liability.*`, `hr.expense.config`).
- **Lý do:** Hồ sơ kỷ luật là dữ liệu nhạy cảm (bằng chứng, biên bản). BR-PPL-121 chỉ yêu cầu MSS **đề xuất** kỷ luật, không yêu cầu xem hồ sơ. Tối thiểu hóa dữ liệu theo NĐ 13/2023. Kỷ luật đã xóa (Điều 126) không nên hiển thị rộng.
- **Thực hiện:** Không đổi code.
- **Xác nhận:** —

### PPL-P2C-17 – Lỗ hổng 1–3 (danh sách toàn tenant, lý do hủy tạm đình chỉ, biên bản)

- **Câu hỏi:** Dev8 đã làm theo phương án tối thiểu. Biên bản là tệp riêng của vụ việc, chưa có ký điện tử.
- **Quyết định:** **Chấp nhận** cách Dev8 làm (danh sách `work-suspensions` / `liabilities` theo phạm vi quyền, lý do hủy bắt buộc, tải biên bản từ HEARING đến DECIDED). Biên bản họp kỷ luật hợp lệ ở P2 là **bản giấy ký tay của các thành phần dự họp được scan và tải lên**. Khi có nhà cung cấp ký số thì thêm luồng ký trên cùng tài liệu, không đổi mô hình dữ liệu.
- **Lý do:** BLLĐ Điều 122 yêu cầu biên bản; không bắt buộc ký điện tử.
- **Thực hiện:** Không đổi code.
- **Xác nhận:** `[vendor]` PM chọn nhà cung cấp ký số (Core Q-06), việc chung của dự án.

### PPL-P2C-18 – Đóng vụ kỷ luật (CLOSED)

- **Câu hỏi:** Sa thải đóng ngay khi duyệt hay đợi ngày nghỉ việc? "Kết thúc không xử lý" có khác "hủy" không?
- **Quyết định:**
  1. **Sa thải: CLOSED ngay khi quyết định được duyệt** (giữ cách Dev8 làm). Vụ việc kết thúc khi có quyết định; ngày chấm dứt thuộc hồ sơ nghỉ việc. Không tự mở hồ sơ nghỉ việc. Trang vụ việc sa thải đã đóng hiện nút **"Mở hồ sơ nghỉ việc"** điền sẵn lý do sa thải (BR-PPL-070) và số quyết định; nếu employment đã có hồ sơ nghỉ việc thì ẩn nút.
  2. **Phân biệt:**
     - CANCELLED = mở nhầm hoặc trùng; không có giá trị nghiệp vụ; chỉ trước khi có quyết định.
     - CLOSED không xử lý = đã xem xét và kết luận không kỷ luật, có lý do bắt buộc.
     - Cả hai đều giữ hồ sơ, không xóa.
  3. Cho **kết thúc không xử lý từ OPEN và HEARING** (hiện chỉ HEARING), để trường hợp xác minh xong thấy không vi phạm hoặc đã hết thời hiệu (Điều 123) không phải dùng "hủy". Lý do là chữ tự do như hiện nay. Không phát sự kiện, không cấp quyết định.
- **Lý do:** Hai trạng thái có ý nghĩa khác nhau khi thanh tra, nên phải tách. Chấm dứt hợp đồng phải đi qua luồng nghỉ việc để có quyết toán, BHXH và sổ lao động.
- **Thực hiện:** People (S): cho `close` từ OPEN; FE nút mở nghỉ việc điền sẵn. Test: đóng từ OPEN có lý do; hủy sau DECIDED → 409.
- **Xác nhận:** —

### PPL-P2C-19 – Tên khóa cài đặt hợp đồng sau thử việc

- **Câu hỏi:** PPL-P2C-07 viết `contract.after_probation.default_type`, nhưng Core bắt buộc tiền tố module.
- **Quyết định:** Tên chuẩn là `hr.contract.after_probation.default_type` (DEFINITE/INDEFINITE, mặc định DEFINITE) và `hr.contract.after_probation.default_term_months` (mặc định 12; chỉ dùng khi DEFINITE, phải trong 1..36). Khi gộp vào decision-log, ghi PPL-P2C-07 theo tên này.
- **Thực hiện:** Không đổi code.
- **Xác nhận:** —

### PPL-P2C-20 – Trường "hợp đồng sau thử việc" trong offer

- **Câu hỏi:** Offer loại PROBATION không mang thông tin hợp đồng sau thử việc, nên nguồn điền sẵn (a) của PPL-P2C-07 không có dữ liệu. Có thêm trường vào offer không?
- **Quyết định:** **Có, tùy chọn.**
  - Offer thêm `postProbationContractTypeCode` (DEFINITE/INDEFINITE) và `postProbationTermMonths` (bắt buộc khi DEFINITE, 1..36). Chỉ nhập được khi offer có thử việc.
  - Hai trường đi vào nhóm assignment của `rec.CandidateHired` (thêm trường tùy chọn, payload v1 tương thích ngược) và có trong biến trộn thư mời nhận việc.
  - People lưu vào `hr.hire_handoff.assignment` và dùng làm nguồn (a) của draft kết quả thử việc.
  - Không có thì dùng mặc định tenant (PPL-P2C-19).
- **Lý do:** Thư mời nhận việc thường đã cam kết loại hợp đồng chính thức. Lưu lại giúp tránh lệch với cam kết khi tuyển. Để tùy chọn thì không chặn quy trình hiện có.
- **Thực hiện:** Recruitment BE + FE (offer, payload, biến trộn), People (đọc nguồn a): M. Ưu tiên thấp hơn PPL-P2C-09..13.
- **Xác nhận:** —

### PPL-P2C-21 – Chặn tự ghi kết quả thử việc dựa trên phạm vi SELF của ESS

- **Câu hỏi:** Người dùng không có quyền ESS sẽ không bị chặn. Có cần API Core "employment của người dùng hiện tại" không?
- **Quyết định:** **Chấp nhận rủi ro còn lại ở P2.** Tài khoản không gắn employment thì không có thử việc của chính mình. Tài khoản HR gắn employment theo mặc định có vai trò ESS. Khi Core cung cấp API liên kết người dùng ↔ employment, People chuyển sang kiểm tra bằng API đó (backlog, không làm vòng này).
- **Lý do:** Chi phí thêm API Core lớn hơn rủi ro. Mọi lần ghi đã có audit người làm.
- **Thực hiện:** Không đổi code; backlog Core + People (S).
- **Xác nhận:** —

### PPL-P2C-22 – Chi tiết peer và mở lại mục tiêu (Dev8 mục 6, 8)

- **Câu hỏi:** Peer chấm cả mục tiêu lẫn năng lực, không thấy mục tiêu khi goals chưa APPROVED. Khi mở lại, mục tiêu chưa có check-in bị xóa rồi tạo lại; lý do SUPERSEDED = lý do lần mở lại gần nhất.
- **Quyết định:** **Xác nhận cả ba điểm.** Điểm peer theo mẫu chỉ để tham khảo (PPL-P2C-06). Danh sách mục tiêu trước khi mở lại đã nằm trong audit `APPRAISAL_GOALS_REOPENED`, nên xóa dòng chưa có check-in vẫn truy vết được.
- **Thực hiện:** Không đổi code.
- **Xác nhận:** —

---

## Recruitment

### REC-P2C-01 – Ước tính chi phí offer: override version và phụ cấp (P2C-D5-02)

- **Câu hỏi:** `PayCostEstimates` không trả override version; phụ cấp của offer không được tính vào ước tính.
- **Quyết định:**
  - Giữ dấu `simOverrideVersion = 0`, quy ước là "không rõ". Không dùng giá trị này để đối soát pháp lý.
  - Ước tính chỉ tính lương cơ bản (GROSS↔NET). Màn hình offer và bản ước tính hiện rõ **"Ước tính chưa gồm phụ cấp và thưởng"**. API trả cảnh báo `simulation-excludes-allowances` khi offer có phụ cấp.
  - Muốn tính cả phụ cấp thì Payroll phải mở rộng API (backlog Payroll; file này không quyết phần nội bộ Payroll).
- **Lý do:** Ước tính chỉ để tham khảo khi đàm phán. Rủi ro là người dùng tưởng đã gồm phụ cấp, và nhãn rõ ràng xử lý được rủi ro đó.
- **Thực hiện:** Recruitment BE + FE (S).
- **Xác nhận:** —

### REC-P2C-02 – Policy lưu giữ CANDIDATE / CANDIDATE_TALENT_POOL (P2C-D5-04, Q-06)

- **Câu hỏi:** Handler đã cài nhưng chưa có policy thì không xóa gì.
- **Quyết định:** SaaS seed **policy mặc định của hệ thống** theo BR-REC-061:
  - `CANDIDATE`: 12 tháng kể từ khi hồ sơ ứng tuyển đóng.
  - `CANDIDATE_TALENT_POOL`: theo thời hạn đồng ý, tối đa 24 tháng kể từ ngày đồng ý.
  - Hành động: ANONYMISE.
  - Tenant chỉ được **rút ngắn**, không được kéo dài quá các mức trên.
  - Rút đồng ý thì xử lý ngay ở lần chạy kế tiếp (đã có).
  - Ứng viên trúng tuyển không thuộc hai category này (dữ liệu đã chuyển sang People theo mục đích lao động).
- **Lý do:** Không có mặc định thì dữ liệu ứng viên bị giữ vô thời hạn, trái nguyên tắc giới hạn lưu trữ (NĐ 13/2023). Mặc định lấy theo BRD.
- **Thực hiện:** SaaS (S): seed policy (release-data) + kiểm tra giới hạn tối đa khi tenant sửa. Recruitment: không đổi.
- **Xác nhận:** Tư vấn luật `[verify-legal]` (Q-06) và DPO `[DPO]` xác nhận thời hạn 12/24 tháng.

### REC-P2C-03 – CAPTCHA (P2C-D5-05)

- **Câu hỏi:** Chọn nhà cung cấp (reCAPTCHA / hCaptcha / Turnstile) và nơi xác minh.
- **Quyết định:**
  - Chưa chọn nhà cung cấp. Xác minh luôn ở backend (`ApplyGuard.CaptchaVerifier`), không tin kết quả từ trình duyệt.
  - Hiện `StubCaptchaVerifier` là mặc định khi thiếu cấu hình (`matchIfMissing = true`), tức prod cũng chạy stub. Quy tắc mới:
    - Thêm adapter `none` (không đòi token; chỉ dựa vào giới hạn tần suất + kiểm tra tệp + quét virus).
    - Mặc định khi thiếu cấu hình là `none`; `stub` chỉ dùng cho dev/test.
    - Ứng dụng **không khởi động** ở profile prod nếu `yhrm.recruitment.captcha.adapter=stub`.
    - FE ẩn ô CAPTCHA khi `VITE_REC_CAPTCHA_PROVIDER` trống.
  - Giới hạn tần suất hiện nằm trong bộ nhớ từng node; trước go-live nhiều node cần giới hạn dùng chung (hoặc ở gateway).
- **Lý do:** Stub chấp nhận mọi token. Để nó chạy trong prod chỉ tạo cảm giác an toàn giả. Mọi nhà cung cấp CAPTCHA phổ biến đều ở nước ngoài và nhận IP của ứng viên, nên đây là chuyển dữ liệu ra nước ngoài, cần DPO xem trước khi chọn.
- **Thực hiện:** Recruitment BE + FE (S).
- **Xác nhận:** `[vendor]` PM chọn nhà cung cấp; `[DPO]` đánh giá chuyển dữ liệu ra nước ngoài (C-11).

### REC-P2C-04 – Trang tuyển dụng SSR hay SPA (P2C-D5-06)

- **Câu hỏi:** ADR-0013 mục 7 và D-rec-dev1-14 ghi SSR; hiện đang làm SPA + BFF.
- **Quyết định:**
  - **Giữ SPA cho P2.** SEO dựa vào sitemap backend + JSON-LD `JobPosting` gắn phía client.
  - Trước go-live phải đo NFR-REC-002: p95 < 2 s trên 4G giả lập, Lighthouse/axe cho WCAG 2.1 AA, kiểm tra Google Rich Results nhận JSON-LD.
  - Không đạt thì chuyển SSR (React Router 7 framework mode như ADR-0013) cho các route `/careers*`.
  - Kiến trúc sư cập nhật ADR-0013: SSR thành "hoãn, kích hoạt khi không đạt NFR-REC-002".
- **Lý do:** SPA đã chạy, đã có test. SSR thêm một runtime cần vận hành. Chỉ đáng làm khi số đo cho thấy cần.
- **Thực hiện:** Recruitment FE (S): đo và ghi kết quả. Kiến trúc sư: cập nhật ADR.
- **Xác nhận:** Kiến trúc sư (cập nhật ADR-0013).

### REC-P2C-05 – Mã lý do từ chối offer trên cổng ứng viên (P2C-D5-07)

- **Câu hỏi:** Danh sách mã lý do.
- **Quyết định:**
  - Giữ **5 mã cố định của hệ thống**: SALARY, OTHER_OFFER, LOCATION, PERSONAL, OTHER, nhãn song ngữ.
  - OTHER **bắt buộc** ghi chú 1..500 ký tự; các mã khác ghi chú tùy chọn.
  - Không cho tenant cấu hình ở P2 để báo cáo R-07 so sánh được giữa các tenant.
  - Mã PERSONAL không yêu cầu ứng viên giải thích (tối thiểu hóa dữ liệu).
- **Thực hiện:** Recruitment (S) nếu chưa bắt buộc ghi chú cho OTHER.
- **Xác nhận:** —

### REC-P2C-06 – Lịch thử lại job board và người nhận thông báo (P2C-D5-08)

- **Câu hỏi:** Lịch 5/15/45/135 phút (4 lần), người nhận khi hết lượt hiện chỉ là người tạo tin.
- **Quyết định:**
  - Giữ lịch như hiện tại, là hằng số hệ thống (không cấu hình theo tenant).
  - Thông báo `rec.PostingFailed` gửi **người tạo tin + recruiter phụ trách vị trí tuyển dụng** (bỏ trùng). Tài khoản người tạo không còn hoạt động thì chỉ gửi recruiter phụ trách.
- **Lý do:** Người tạo tin có thể đã nghỉ hoặc chuyển việc. Recruiter phụ trách là người chịu trách nhiệm kênh đăng.
- **Thực hiện:** Recruitment (S).
- **Xác nhận:** —

### REC-P2C-07 – Phân tích CV ra nước ngoài (P2C-D5-09)

- **Câu hỏi:** Chọn nhà cung cấp phân tích CV (trong/ngoài nước). Tiêu chí cho phép chuyển dữ liệu ra nước ngoài là setting tenant hay hợp đồng?
- **Quyết định:** **Cả hai, theo thứ tự.**
  - Setting tenant `rec.cv_parser_cross_border_opt_in` (mặc định tắt) là công tắc kỹ thuật.
  - Tenant chỉ được bật khi đã có cơ sở pháp lý: hợp đồng xử lý dữ liệu với nhà cung cấp, hồ sơ đánh giá tác động chuyển dữ liệu ra nước ngoài (NĐ 13/2023 Điều 25), thông báo xử lý dữ liệu của trang tuyển dụng có nêu việc chuyển ra nước ngoài.
  - Màn hình bật setting yêu cầu người quản trị tenant tích xác nhận ba điều trên. Thay đổi được audit (cơ chế settings Core).
  - Parser trong nước (hiện là stub) luôn chạy.
- **Lý do:** Setting đơn thuần không tạo ra cơ sở pháp lý. Trách nhiệm lập hồ sơ thuộc bên kiểm soát dữ liệu (tenant), nên tenant phải xác nhận.
- **Thực hiện:** Recruitment FE (S): xác nhận khi bật; kiểm tra audit setting.
- **Xác nhận:** `[vendor]` PM chọn nhà cung cấp; `[DPO]` mẫu hồ sơ chuyển dữ liệu ra nước ngoài và nội dung thông báo.

### REC-P2C-08 – Talent pool dùng chung giữa các pháp nhân của tenant (Q-05)

- **Câu hỏi:** Talent pool có dùng chung giữa các pháp nhân trong một tenant (cần đồng ý chia sẻ trong nhóm) không? GROUP_SHARING đang chờ.
- **Quyết định:** **Không ở P2.** Talent pool theo pháp nhân như hiện nay. GROUP_SHARING giữ tắt cho đến khi registry SaaS có mục đích đồng ý "chia sẻ trong nhóm công ty" (P-REC-12 mục c) và DPO duyệt nội dung thông báo.
- **Lý do:** Mỗi pháp nhân là một bên kiểm soát dữ liệu riêng. Chia sẻ cần đồng ý riêng, tùy chọn (NĐ 13/2023).
- **Thực hiện:** Không đổi code.
- **Xác nhận:** `[DPO]` khi mở tính năng ở giai đoạn sau.

---

## Việc cho DEV

| # | Module | Việc | Quyết định | Cỡ |
|---|---|---|---|---|
| 1 | People | Hồ sơ cần xem lại: thông báo `hr.HireHandoffNeedsReview`, `resolveReview` bắt buộc ghi chú + audit, FE drawer | PPL-P2C-09 | S |
| 2 | People | INTERNAL_TRANSFER: nút "Tạo điều chuyển" điền sẵn phân công + lương, hồ sơ PROCESSED + `HireHandoffProcessed` ACCEPTED | PPL-P2C-10 | M |
| 3 | Recruitment + People | Chuyển adapter vào recruitment; thêm nhóm Bank vào cổng; tạo tài khoản chính khi nhận, lỗi → cảnh báo `handoff-bank-skipped` | PPL-P2C-11, 13 | M |
| 4 | Recruitment | Kiểm tra mã giới tính / quốc tịch / loại hợp đồng / cấp công việc theo master data Core khi nhập ứng viên, hồ sơ trước nhận việc, offer | PPL-P2C-12 | S |
| 5 | People | API nhận: ghi đè `genderCode`/`nationalityCode`, lỗi `unknown-code` có đường dẫn trường, drawer cho sửa | PPL-P2C-12 | S |
| 6 | People/DB | `mask_nonprod_hr.sql`: che lương mặc định bật, cập nhật IT + runbook | PPL-P2C-15 | S |
| 7 | People | Kết thúc vụ kỷ luật không xử lý từ OPEN; nút mở hồ sơ nghỉ việc điền sẵn sau sa thải | PPL-P2C-18 | S |
| 8 | Recruitment + People | Offer: trường hợp đồng sau thử việc (tùy chọn), truyền qua `CandidateHired`, People dùng làm nguồn (a) | PPL-P2C-20 | M |
| 9 | Recruitment | Ước tính offer: cảnh báo `simulation-excludes-allowances` + nhãn "chưa gồm phụ cấp" | REC-P2C-01 | S |
| 10 | SaaS | Seed policy lưu giữ CANDIDATE 12 tháng / CANDIDATE_TALENT_POOL 24 tháng (ANONYMISE), chặn tenant kéo dài | REC-P2C-02 | S |
| 11 | Recruitment | CAPTCHA: adapter `none` là mặc định, `stub` chỉ dev/test, prod + stub → không khởi động; FE ẩn ô khi không có nhà cung cấp | REC-P2C-03 | S |
| 12 | Recruitment (FE) | Đo NFR-REC-002 (p95 4G, WCAG AA, Rich Results) cho `/careers*`, ghi kết quả | REC-P2C-04 | S |
| 13 | Recruitment | Lý do từ chối OTHER bắt buộc ghi chú (nếu chưa có) | REC-P2C-05 | S |
| 14 | Recruitment | `rec.PostingFailed` gửi thêm recruiter phụ trách vị trí, bỏ trùng | REC-P2C-06 | S |
| 15 | Recruitment (FE) | Bật phân tích CV ra nước ngoài phải tích xác nhận 3 điều kiện; kiểm tra audit setting | REC-P2C-07 | S |

Thứ tự đề xuất: 3 → 5 → 4 → 1 → 2 (bàn giao tuyển dụng trước), sau đó 11, 10, 6, 7, 9, 13, 14, 15, 12, 8.

Backlog (không làm vòng này): kiểm tra "không tự ghi" bằng API người dùng ↔ employment của Core (PPL-P2C-21); Payroll tính phụ cấp trong ước tính offer và trả override version (REC-P2C-01); giới hạn tần suất dùng chung giữa các node (REC-P2C-03).

## Còn chờ bên ngoài

| Điểm | Quyết định | Ai xác nhận | Hạn |
|---|---|---|---|
| Danh sách trường và hình thức sổ quản lý lao động (NĐ 145/2020 Điều 3) | PPL-P2C-14 | Pháp chế `[verify-legal]` | Trước go-live People P2 |
| Không báo trước / không trợ cấp khi không đạt thử việc; ĐẠT muộn, chặn KHÔNG ĐẠT muộn; không gia hạn thử việc | PPL-P2C-07 (Dev8 điểm 6, 8, 9) | Pháp chế `[verify-legal]` | Trước go-live, như TA-P2-02 |
| Quy trình bản sao non-prod | PPL-P2C-15 | DPO `[DPO]` | Trước khi cấp bản sao đầu tiên |
| Nhà cung cấp ký số (biên bản kỷ luật, hợp đồng, offer) | PPL-P2C-17 | PM `[vendor]` (Core Q-06) | — |
| Thời hạn lưu giữ dữ liệu ứng viên 12/24 tháng | REC-P2C-02 | Tư vấn luật `[verify-legal]` (Q-06), DPO `[DPO]` | Trước go-live Recruitment |
| Nhà cung cấp CAPTCHA + đánh giá chuyển IP ra nước ngoài | REC-P2C-03 | PM `[vendor]`, DPO `[DPO]` | Trước go-live trang tuyển dụng |
| Cập nhật ADR-0013 (SSR hoãn có điều kiện) | REC-P2C-04 | Kiến trúc sư | Trong vòng tới |
| Nhà cung cấp phân tích CV; mẫu hồ sơ chuyển dữ liệu ra nước ngoài + thông báo ứng viên | REC-P2C-07 | PM `[vendor]`, DPO `[DPO]` | Trước khi bật cho tenant đầu tiên |
| Mục đích đồng ý "chia sẻ trong nhóm công ty" cho talent pool | REC-P2C-08 | DPO `[DPO]` + SaaS | Giai đoạn sau |
