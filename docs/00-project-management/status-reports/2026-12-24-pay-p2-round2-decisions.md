# Payroll Phase 2 – PO/PM chốt câu hỏi vòng sửa (PAY-P2-30..41)

Ngày: 2026-12-24 · Vai trò: PO/PM · Nguồn: mục "Vòng sửa theo quyết định PAY-P2 (2026-12-24)" trong báo cáo Dev1–Dev4 (`2026-12-23-pay-p2-dev{1..4}.md`), sau khi đã merge 4 nhánh vào `pay/p2` (09fdb3fd, cae23367, 469e27c3, 9fb313bd).

Mã quyết định: PAY-P2-30..41, ghi vào decision-log §18.

Trạng thái: **Giữ** = code hiện tại đúng. **Tích hợp** = làm ngay trong bước tích hợp `pay/p2`. **Backlog** = không làm ở P2, đưa vào backlog. **Chờ ngoài** = chờ pháp lý/khách hàng.

## Tóm tắt

| Nguồn | Câu | Giữ | Tích hợp | Backlog | Chờ ngoài |
|---|---|---|---|---|---|
| Dev1 | PAY-P2-30..32 | 31, 32 | 30 | — | — |
| Dev2 | PAY-P2-33..35 | — | 33, 35 (34 theo 33) | — | — |
| Dev3 | PAY-P2-36..38 | 36, 38 | — | — | 37 `[verify-legal]` |
| Dev4 | PAY-P2-39..41 | 41 | 40 | 39 | — |

## Dev1

| Mã | Câu hỏi | Quyết định | Lý do | Việc |
|---|---|---|---|---|
| PAY-P2-30 | Backend/DB vẫn mặc định TT200 khi tạo ánh xạ GL qua API không ghi chế độ kế toán; frontend đã gửi TT99. | **Đổi mặc định backend và DB sang `TT99`** cho bản ghi mới. Bản ghi đã có giữ nguyên; TT200/TT133 vẫn chọn được. | Nhất quán với PAY-P2-05 (TT99 là chế độ hiện hành cho doanh nghiệp từ 2026); tránh API và UI cho hai kết quả khác nhau. | Tích hợp: mặc định trong service + `ALTER COLUMN … SET DEFAULT 'TT99'` (migration tích hợp). |
| PAY-P2-31 | Owner không có `pay.input.api` nhưng vẫn cấp được quyền đó cho vai trò khác. | **Giữ.** Đúng mô hình: quyền tích hợp không nằm trong vai trò mặc định của người dùng, nhưng Owner được chủ động dựng vai trò cho tài khoản dịch vụ; việc cấp quyền đã được audit ở Core. | Mục tiêu của PAY-P2-06 là không ai *tự động* có quyền đẩy dữ liệu qua API, không phải cấm Owner cấu hình tích hợp. | — |
| PAY-P2-32 | Mã dự án: chữ, số, khoảng trắng, `. _ - /`, tối đa 50 ký tự; import Excel không có cột trung tâm chi phí. | **Giữ cả hai.** Đủ cho mã ERP phổ biến (MISA, Fast, SAP B1). Trung tâm chi phí của giờ dự án lấy theo gán mặc định của nhân viên; khi Core có tra cứu trung tâm chi phí trong import engine thì bổ sung cột. | Không có yêu cầu khách hàng cụ thể cần ký tự khác; thêm cột khi chưa tra cứu được sẽ sinh dữ liệu rác. | — |

## Dev2 (đảo ngược kỳ lương)

| Mã | Câu hỏi | Quyết định | Lý do | Việc |
|---|---|---|---|---|
| PAY-P2-33 | Kỳ REGULAR chạy lại cho tháng đã đảo ngược không trình duyệt được: kỳ công T&A đã LOCKED nên T&A từ chối close hold (`period-locked`). | **Đổi: trả lại tháng đã đảo ngược bằng kỳ REGULAR mới của chính kỳ lương đó**, không cần T&A mở khóa. Khi trình duyệt, phiên bản kết quả công nào **đã được kỳ gốc (nay REVERSED) tiêu thụ** và kỳ công đã LOCKED thì Payroll **không xin hold lại** (phiên bản đã khóa là bất biến, X-03 vẫn được bảo đảm); các phiên bản khác vẫn xin hold như thường. | Đảo ngược không chạm T&A (X-03/GAP-028). Phiên bản đã LOCKED không thể đổi nên hold là thừa; mở lại kỳ công chỉ để trả lại tiền là sai nghiệp vụ và làm lệch dữ liệu T&A. | Tích hợp: bỏ qua hold cho phiên bản đã tiêu thụ bởi kỳ REVERSED cùng kỳ lương; test chạy lại – trình duyệt – duyệt kỳ REGULAR của tháng đã đảo ngược. |
| PAY-P2-34 | Truy lĩnh do chấm công bị sót nếu trả lại ở tháng sau. | **Giải quyết theo PAY-P2-33:** trả lại trong chính kỳ lương đó, dùng đúng phiên bản kết quả công đã khóa nên các dòng truy lĩnh từ chấm công vẫn có. Không trả lại tháng đã đảo ngược qua kỳ thường tháng sau. | Một cách duy nhất, không phải bù tay. | (theo 33) |
| PAY-P2-35 | Truy lĩnh đã trả ở tháng sau mà gốc là kỳ đã đảo ngược vẫn PAID; chạy lại tháng đó "theo dữ liệu hiện tại" có thể trả trùng. | **Đổi: cảnh báo trên kỳ chạy lại.** Nhân viên có khoản truy lĩnh đã trả với gốc là kỳ REVERSED của cùng kỳ lương bị ghi ngoại lệ `RETRO_PAID_ON_REVERSED_ORIGIN` (mặc định **WARN**, tenant nâng được thành BLOCK qua `pay.run_exception_levels`), nội dung ghi số tiền truy lĩnh đã trả. C&B nhập khoản khấu trừ thu hồi (dữ liệu đầu vào biến đổi) nếu kỳ chạy lại đã gồm phần chênh đó. Không tự động thu hồi ở P2. | Tự động thu hồi cần quy tắc khấu trừ và đồng ý của người lao động (BLLĐ Điều 102) – để sau. Không được im lặng (cùng nguyên tắc PAY-P2-19). | Tích hợp: kiểm tra mới trong `RunCalculator`/`RunChecks`; test. |

## Dev3 (thuế TNCN)

| Mã | Câu hỏi | Quyết định | Lý do | Việc |
|---|---|---|---|---|
| PAY-P2-36 | Đơn vị kê khai theo quý: tờ khai bổ sung làm cho cả quý chứa tháng gốc? | **Giữ – đúng như code hiện tại:** tờ khai bổ sung theo kỳ kê khai của pháp nhân (tháng, hoặc quý chứa tháng gốc), số liệu đầy đủ đã điều chỉnh, `supplement_seq` + 1. | Tờ khai bổ sung phải cùng kỳ tính thuế với tờ khai gốc. | — |
| PAY-P2-37 | Có sinh kèm bản giải trình 01/KHBS không? | **Không sinh 01/KHBS.** Tờ khai bổ sung là tờ khai đầy đủ đánh dấu "bổ sung lần thứ n" `[verify-legal]` – chờ tư vấn thuế xác nhận mẫu hiện hành. | Từ Thông tư 80/2021, hồ sơ khai bổ sung dùng tờ khai bổ sung theo mẫu, bản giải trình 01/KHBS không còn là thành phần bắt buộc (cần tư vấn xác nhận). | Chờ ngoài. |
| PAY-P2-38 | Lệnh hủy chứng từ cũ bị từ chối thì có gửi bản thay thế không? | **Giữ: không gửi**, bản thay thế chờ đến khi C&B xử lý (gửi lại lệnh hủy hoặc liên hệ cơ quan thuế); lý do ghi trong phản hồi. | Gửi bản thay thế khi bản cũ còn hiệu lực sẽ tạo hai chứng từ cho cùng khoản thu nhập. | — |

## Dev4 (chi trả, khoản vay)

| Mã | Câu hỏi | Quyết định | Lý do | Việc |
|---|---|---|---|---|
| PAY-P2-39 | Chi trả cho người nhận vãng lai qua file ngân hàng ở P2? | **Backlog (sau P2).** P2 giữ: danh sách người nhận vãng lai, khấu trừ 10%/20%, "đánh dấu đã trả" thủ công. Đưa vào file ngân hàng và danh sách chi tiền mặt làm ở vòng sau. | BR-PAY-111 là Should; việc sinh file hiện gắn với kỳ lương, tách ra là thay đổi lớn, không đáng rủi ro trước go-live. | Backlog: `PAY-BL-CASUAL-BANKFILE`. |
| PAY-P2-40 | Cấu hình `pay.advance_rules.componentCode` vẫn trỏ được sang thành phần khác không khóa cờ. | **Đổi: bỏ tùy chọn này.** Tạm ứng luôn chi qua thành phần hệ thống `ADVANCE_PAY`; giá trị `componentCode` cũ (nếu có) bị bỏ qua. | Một thành phần duy nhất có cờ bị khóa mới chặn được đánh thuế/đóng BHXH hai lần (mục tiêu PAY-P2-27). | Tích hợp: bỏ khỏi định nghĩa setting và `AdvanceService`; test. |
| PAY-P2-41 | Trả trước trong tháng đến hạn: lãi tháng đó vẫn tính trên dư nợ cũ. Có chia theo ngày không? | **Giữ: không chia theo ngày.** Lãi của kỳ trả góp đến hạn trong tháng tính trên dư nợ đầu kỳ; giảm lãi áp dụng từ kỳ sau. | Đơn giản, dễ đối chiếu với phiếu lương; khoản vay nội bộ không bắt buộc tính theo ngày. | — |

## Việc tích hợp (làm ngay trên `pay/p2`)

1. PAY-P2-10: `REVERSED` vào `PitStore.FROZEN`; kỳ đảo ngược ghi dòng `pit_withholding` âm trong tháng của kỳ đảo ngược (tháng áp dụng, không sớm hơn tháng thuế của kỳ gốc).
2. Đăng ký `FX_DEFAULT_POLICY` (WARN), `PIT_RETRO_ORIGIN_PARAMS_MISSING` (WARN), `BANK_ACCOUNTS_ABOVE_LIMIT` (BLOCK) thành quy tắc chặn đóng kỳ (BR-PAY-080), mặc định OFF như các quy tắc khác.
3. PAY-P2-30, 33, 35, 40 như trên.
4. Sửa `AccessControlIT` theo quy tắc tái cơ cấu của Core P2.
5. Chạy squawk cho migration Dev3/Dev4 và migration tích hợp; chạy lại toàn bộ test (payroll, app, frontend).

Migration tích hợp dùng dải `V202701041400..1459`.
