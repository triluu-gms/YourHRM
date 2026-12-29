# Time & Attendance Phase 2 (module 03): đề xuất quyết định PM/BA, trình PM/PO duyệt

Ngày: 2026-12-23. Người lập: Claude (thay PM/BA soạn đề xuất). Người duyệt: PM, PO. Các dòng có ghi tên cần thêm người duyệt tương ứng: Architect, Security, DPO, C&B, BA-ATT, pháp chế.

Đầu vào:
- mục "Cần PM/BA chốt" trong báo cáo `2026-12-23-ta-p2-dev1..4.md`, gồm 39 điểm D-ta-dev;
- báo cáo tích hợp `2026-12-23-ta-p2-integration.md`, gồm 6 điểm D-ta-int.

Nguồn đã đối chiếu:
- BRD [03-time-attendance.md](../../01-requirements/brd/modules/03-time-attendance.md): BR-ATT liên quan và câu hỏi mở Q4 (giới hạn OT nhiều pháp nhân), Q11 (TOIL hết hạn);
- quyết định R2-08, R2-16 (giới hạn OT kiêm nhiệm), R2-19 (Phương án B), X-05/GAP-058 (thông lượng chấm công);
- [mvp-scope.md](../../01-requirements/brd/mvp-scope.md) §9.3;
- file quyết định Recruitment P2 (cách trình bày).

## Kết quả duyệt (2026-12-23)

Người duyệt: Claude đóng vai PM/PO theo yêu cầu của người dùng ngày 2026-12-23. Kết quả từng dòng ghi ở cột **Duyệt**; tóm tắt ghi trong decision-log §18.

- **Duyệt cả 45 dòng theo đề xuất**, trừ một dòng sửa: D-ta-dev2-01. Ở P2 chỉ làm connector ZKTeco ADMS. Connector trực tuyến chỉ bật cho khách sau khi thử máy thật đạt.
- **14 dòng ĐỔI** giao cho vòng 2 (kế hoạch `2026-12-23-ta-p2-round2-plan.md`).
- **9 dòng `[verify-legal]` và 5 dòng của DPO**: PM/PO cho dev làm theo đề xuất ngay, vì đây là phương án thận trọng. Điều kiện để bật cho khách thật (go-live) là pháp chế/DPO ký các dòng này. PM/PO không ký thay pháp chế và DPO.
- **Điều kiện go-live riêng**:
  - chấm công mobile (GPS/selfie) cần DPIA và cơ sở pháp lý được duyệt;
  - connector trực tuyến cần thử máy thật đạt;
  - chế độ tự duyệt OT (AUTO) cần pháp chế xác nhận cách hiểu Điều 107.
- **9 dòng CHỜ module khác**: PM tạo story theo bảng "Việc cần module khác". Trong lúc chờ, T&A giữ phương án tạm.
- **Việc kỹ thuật bắt buộc trước khi đưa `ta/p2` về nhánh chung**: chạy lint migration (`squawk`) và chạy toàn bộ `:app:test`.

## Cách đọc

Nguyên tắc: giữ phương án dev đang tạm làm nếu hợp lý. Chỉ đề xuất đổi khi phương án đó trái BRD, trái luật, trái quyết định đã có, hoặc có rủi ro rõ ràng.

| Trạng thái | Ý nghĩa |
|---|---|
| **GIỮ** | Đề xuất giữ phương án dev đang tạm làm. Nếu duyệt, dev không phải làm gì thêm, hoặc chỉ làm việc nhỏ ghi ở cột "Việc dev". |
| **ĐỔI** | Đề xuất đổi. Nếu duyệt, dev làm theo cột "Việc dev" ở vòng sau. |
| **ĐÃ XỬ LÝ** | Đã giải quyết trong bước tích hợp ngày 2026-12-23. Chỉ cần ghi nhận. |
| **CHỜ <module>** | Phụ thuộc API, dữ liệu hoặc cấu hình của module khác. T&A giữ phương án tạm; PM tạo story cho module đó (xem mục "Việc cần module khác"). |
| `[PO-confirm]` | Quyết định thương mại hoặc phạm vi, thuộc thẩm quyền PO. Có khuyến nghị; dev làm theo phương án "trong lúc chờ", không chặn tiến độ. |
| `[verify-legal]` | Cần pháp chế hoặc chuyên gia tư vấn lao động xác nhận con số hoặc cách hiểu luật. Trong lúc chờ, hệ thống dùng phương án thận trọng. |

Cột **Duyệt** để người duyệt ghi: ✅ đồng ý / ✏️ sửa (ghi rõ) / ❌ không đồng ý.

## Tóm tắt

| Nhóm | Số điểm | GIỮ | ĐỔI | ĐÃ XỬ LÝ | CHỜ module khác |
|---|---|---|---|---|---|
| Dev1: ca, xếp ca, đổi ca | 10 | 5 | 3 | 0 | 2 |
| Dev2: thu nhận chấm công | 7 | 3 | 2 | 0 | 2 |
| Dev3: chính sách, OT, TOIL | 12 | 7 | 3 | 0 | 2 |
| Dev4: nghỉ phép, bảng công, MSS | 10 | 5 | 3 | 0 | 2 |
| Tích hợp | 6 | 1 | 3 | 1 | 1 |
| **Cộng** | **45** | **21** | **14** | **1** | **9** |

Có 9 dòng mang nhãn `[verify-legal]`. D-ta-dev1-09 có trạng thái kép (phần b ĐỔI, phần a CHỜ People) và được đếm ở cột ĐỔI. Có 2 dòng `[PO-confirm]`: D-ta-dev2-01 và D-ta-dev4-04.

Cần ưu tiên xem trước. Đây là các điểm có rủi ro pháp lý hoặc ảnh hưởng đến lương:
1. **D-ta-dev3-04**: tự duyệt OT khi người lao động chưa có hành động đồng ý (BLLĐ 2019 Điều 107 khoản 2). Pháp chế cần xem.
2. **D-ta-dev2-04**: cơ sở pháp lý để lưu GPS và selfie, cách xử lý khi chưa có đồng ý, và DPIA cho chấm công mobile (Nghị định 13/2023). DPO cần xem.
3. **D-ta-dev3-08, D-ta-dev3-11**: TOIL hết hạn hoặc khi nghỉ việc được quy đổi ra tiền như thế nào (Q11). C&B cần xem.
4. **D-ta-dev4-08, D-ta-dev4-09**: bảng công bị tính lại sau khi nhân viên đã xác nhận hoặc quản lý đã ký. Đây là rủi ro trả lương theo số liệu cũ.
5. **D-ta-dev1-02**: nghỉ hằng tuần trong xoay ca (BLLĐ 2019 Điều 111) hiện mới chỉ cảnh báo.

## Dev1: ca, xếp ca, hoán đổi ngày, đổi ca (BR-ATT-004, 011, 012, 013, 017, 018, 019)

| ID | BR | Đề xuất quyết định | Lý do | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|---|
| D-ta-dev1-01 | BR-ATT-011 | Đội xoay ca khác nhau thì dùng bản sao của mẫu xoay ca, mỗi bản có ngày neo riêng. Không thêm cột "độ lệch chu kỳ" vào phân lịch. | Đủ cho các doanh nghiệp 3 ca 4 kíp thường gặp. Bản sao giúp người lập lịch dễ nhìn hơn so với một con số lệch. Có thể thêm cột lệch sau mà không phải migration phá vỡ. | Không. | BA-ATT | GIỮ || ✅ PM/PO |
| D-ta-dev1-02 | BR-ATT-011, 018 | Đổi kiểm tra VN-05 (7 ngày liền không có ngày nghỉ, hoặc trung bình dưới 4 ngày nghỉ trong 30 ngày) từ **cảnh báo** thành **lỗi chặn công bố**. Người có quyền `att.roster.override` vẫn được công bố nếu ghi lý do. Mẫu xoay ca vi phạm thì vẫn chỉ cảnh báo khi lưu mẫu. `[verify-legal]` | Nghỉ hằng tuần là quy định bắt buộc (BLLĐ 2019 Điều 111): ít nhất 24 giờ liên tục mỗi tuần, hoặc bình quân ít nhất 4 ngày mỗi tháng. Đã có sẵn quyền override nên chặn không làm kẹt vận hành, và lý do ghi lại được dùng khi thanh tra. | Chuyển VN-05 sang nhóm lỗi chặn trong `RosterChecks`; thêm test. | Pháp chế, BA-ATT | ĐỔI || ✅ PM/PO cho làm theo đề xuất; pháp chế ký trước go-live |
| D-ta-dev1-03 | BR-ATT-012 | Ca linh hoạt: giờ làm vượt số giờ yêu cầu nhưng vẫn trong khung thì **không** là OT ứng viên. Chỉ thời gian có mặt ngoài khung mới là OT ứng viên. | Bản chất ca linh hoạt là nhân viên tự sắp giờ trong khung. Nếu tính OT tự động sẽ sinh OT không có yêu cầu từ người sử dụng lao động. OT thật vẫn đi qua yêu cầu OT như P1. | Không. | C&B | GIỮ || ✅ PM/PO |
| D-ta-dev1-04 | BR-ATT-013 | Ca gãy: thời gian có mặt trong khoảng gãy không tính công và không tính OT. Phụ cấp ca gãy, nếu có, do Payroll tính từ `SHIFT_COUNT.<group>`. | Khoảng gãy là thời gian nghỉ theo thiết kế của ca. Phụ cấp là chính sách lương nên thuộc Payroll (R2-02). | Không. | C&B | GIỮ || ✅ PM/PO |
| D-ta-dev1-05 | BR-ATT-004 | Không làm nút "tạo hoán đổi từ gói mẫu". Hoán đổi ngày do doanh nghiệp tự khai trong `att.day_swap`. Nếu ngày làm bù trùng ngày lễ thì ngày lễ được ưu tiên. | Hoán đổi ngày là quyết định riêng của từng doanh nghiệp tư nhân (mvp-scope §9.3). Nếu ngày làm bù trùng lễ mà để thắng lễ thì sẽ trái Điều 112. | Không. | BA-ATT | GIỮ || ✅ PM/PO |
| D-ta-dev1-06 | BR-ATT-017 | Phân ca chỉ có hiệu lực cho những ngày nhân viên đã có phân lịch nền. Nếu chưa có thì báo lỗi `no-schedule-assignment`. | Phân lịch nền mang nhóm lương, địa điểm và quy tắc ngày nghỉ. Nếu cho phân ca thay hoàn toàn phân lịch thì phải nhân đôi các dữ liệu đó. Import lịch hàng loạt (P1) đã giải quyết việc gán nền. | Không. | BA-ATT | GIỮ || ✅ PM/PO |
| D-ta-dev1-07 | BR-ATT-018 | Lao động được bảo vệ làm ca đêm: trong lúc chưa có nơi ghi nhận "đồng ý làm đêm" thì quy tắc CONSENT vẫn chỉ cảnh báo. Đưa 5 khóa LPS mới vào gói pháp lý: `LABOUR.REST.MIN_BETWEEN_SHIFTS_HOURS`, `LABOUR.REST.WEEKLY_MIN_HOURS`, `LABOUR.REST.MONTHLY_AVG_MIN_DAYS`, `LABOUR.NORMAL_HOURS.MAX_DAY_WEEKLY`, `LABOUR.NIGHT.PROTECTED_RULES`. `[verify-legal]` | Dữ liệu đồng ý thuộc hồ sơ nhân viên (People). Riêng lao động nữ mang thai thì có trường hợp bị cấm hẳn, không phụ thuộc đồng ý (Điều 137). Pháp chế cần xác nhận danh sách đối tượng cấm và đối tượng cần đồng ý. | Khi People có trường đồng ý: đọc trường đó, đổi CONSENT sang chặn cho các trường hợp bị cấm. | Pháp chế, PM | CHỜ People, SaaS || ✅ PM tạo story People/SaaS; pháp chế xác nhận danh sách đối tượng cấm / cần đồng ý |
| D-ta-dev1-08 | BR-ATT-018 | Thêm setting theo pháp nhân "chế độ giờ làm theo tuần", tối đa 10 giờ/ngày và 48 giờ/tuần. Khi bật: trên 10 giờ/ngày là lỗi chặn, từ trên 8 đến 10 giờ không cảnh báo. Khi tắt: giữ như hiện nay (trên 8 giờ cảnh báo, trên 10 giờ chặn). `[verify-legal]` | Điều 105 cho phép doanh nghiệp chọn quy định giờ làm theo tuần. Nếu không có setting, doanh nghiệp đã chọn chế độ này sẽ bị cảnh báo sai hằng loạt. | Thêm setting `att.weekly_hours_regime`, đọc trong kiểm tra phân ca; thêm test. | BA-ATT, pháp chế | ĐỔI || ✅ PM/PO cho làm theo đề xuất; pháp chế ký trước go-live |
| D-ta-dev1-09 | BR-ATT-019 | (a) "Cùng nhóm năng lực": tạm so chức danh cho tới khi People công bố nhóm kỹ năng. (b) Danh sách đồng nghiệp để đổi ca chỉ hiện **tên hiển thị**: bỏ mã nhân viên, không có thông tin liên hệ, và chỉ gồm người đủ điều kiện đổi. | (a) phụ thuộc dữ liệu People. (b) Nguyên tắc tối thiểu hóa dữ liệu (Nghị định 13): nhân viên chỉ cần biết tên để chọn người đổi. | (b) Bỏ mã nhân viên khỏi `/candidates` và UI. | DPO, BA-ATT | ĐỔI (b); CHỜ People (a) || ✅ PM/PO (b) làm ngay; (a) PM tạo story People; DPO ký trước go-live |
| D-ta-dev1-10 | BR-ATT-019 | Đưa `att.shift_swap.request` vào vai trò hệ thống ESS của Core. Bước duyệt mặc định là quản lý trực tiếp; doanh nghiệp đổi sang vai trò trưởng ca trong designer. | Thiếu quyền này thì nhân viên không dùng được tính năng đổi ca. Vai trò "trưởng ca" chưa phải vai trò chuẩn của Core. | Core thêm quyền vào vai trò ESS (gộp chung với D-ta-int-05). | Core | CHỜ Core || ✅ PM tạo story; T&A giữ phương án tạm |

## Dev2: thu nhận chấm công (BR-ATT-021, 023, 024, 026, 085; NFR-ATT-001, 004, 009, 011)

| ID | BR | Đề xuất quyết định | Lý do | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|---|
| D-ta-dev2-01 | BR-ATT-021 | Adapter ZKTeco ADMS hiện được viết theo tài liệu công khai, độ chắc thấp. Trước khi bán tính năng connector trực tuyến phải thử trên ít nhất 1 máy thật của khách pilot. PO chọn hãng thứ hai (Hikvision hay hãng khác) theo danh sách thiết bị của khách. `[PO-confirm]` | BR-ATT-021 yêu cầu ít nhất 1 connector. Nếu sai thứ tự cột ATTLOG thì lượt chấm sẽ bị gán sai người hoặc sai giờ. | Thử với máy thật, sửa adapter nếu cần. | PO, PM | CHỜ thử máy thật || ✏️ PO: P2 chỉ làm ZKTeco ADMS, không làm hãng thứ hai; connector trực tuyến chỉ bật cho khách sau khi thử máy thật đạt (PM xếp lịch thử với khách pilot) |
| D-ta-dev2-02 | BR-ATT-021, 085 | Agent và public API tạm xác thực bằng tài khoản kỹ thuật có quyền `att.device.ingest` theo phạm vi pháp nhân. Chuyển sang API client của SaaS (BR-SAAS-055/056) khi `saas/p2-integration` vào nhánh chung. | Tài khoản kỹ thuật đã giới hạn được theo phạm vi, đủ dùng tạm. API client mới có xoay vòng secret và có thu hồi đúng nghĩa. | Chuyển credential khi tích hợp SaaS. | Security, Architect | CHỜ SaaS || ✅ PM tạo story; T&A giữ phương án tạm |
| D-ta-dev2-03 | BR-ATT-026, NFR-ATT-004 | Giữ các mặc định: cửa sổ gộp 60 giây, ngưỡng lệch đồng hồ 5 phút, gửi bù tối đa 35 ngày (tối thiểu 7), giữ GPS/selfie/IP 90 ngày. Tất cả cấu hình được theo pháp nhân. `[verify-legal]` cho mốc 90 ngày. | 35 ngày phủ được một kỳ lương cộng thời gian xử lý. 90 ngày đủ cho khiếu nại về bảng công, và nằm trong khung tối thiểu hóa dữ liệu. | Không. | DPO, BA-ATT | GIỮ || ✅ PM/PO cho làm theo đề xuất; DPO ký trước go-live |
| D-ta-dev2-04 | BR-ATT-023, NFR-ATT-008 | Cơ sở pháp lý: giữ **đồng ý** cho cả selfie và GPS. Đổi cách xử lý khi chính sách bắt buộc selfie mà người lao động chưa đồng ý: lượt chấm chuyển sang **REVIEW** (không lưu ảnh) thay vì được chấp nhận ngay. Lập DPIA cho chấm công mobile trước khi bật cho khách. `[verify-legal]` | Ảnh khuôn mặt dùng để xác thực là dữ liệu sinh trắc, thuộc nhóm dữ liệu cá nhân nhạy cảm, nên cần đồng ý rõ ràng (Nghị định 13). Nếu chấp nhận lượt chấm mà không kiểm chứng được thì mất ý nghĩa của chính sách bắt buộc selfie. REVIEW để quản lý quyết, không từ chối cứng. | Đổi nhánh "chưa đồng ý + bắt buộc selfie" trong `CheckInRules` thành REVIEW; thêm test. DPO lập DPIA. | DPO, pháp chế | ĐỔI || ✅ PM/PO; chấm công mobile chỉ bật cho khách sau khi DPO có DPIA và pháp chế xác nhận cơ sở pháp lý |
| D-ta-dev2-05 | BR-ATT-023 | Lượt REVIEW sau khi được duyệt thành VALID không gộp lại với lượt khác trong cửa sổ gộp. Lượt bị từ chối thành IGNORED. | Lượt đã được người duyệt xem là bằng chứng có chủ đích. Gộp lại sẽ làm mất dấu vết của quyết định duyệt. Bảng công ngày đã xử lý đúng khi có nhiều lượt VALID gần nhau. | Không. | BA-ATT | GIỮ || ✅ PM/PO |
| D-ta-dev2-06 | NFR-ATT-001 | Lấy mục tiêu theo X-05/GAP-058: 500 lượt/giây toàn nền tảng và 50 lượt/giây mỗi tenant. Test tải đo được 1.458 lượt/giây (chỉ để tham khảo). | X-05 là quyết định mới hơn BRD (200 lượt/giây/vùng). | BA sửa NFR-ATT-001 trong BRD. | BA-ATT, Architect | GIỮ || ✅ PM/PO |
| D-ta-dev2-07 | NFR-ATT-001 | Áp hạn mức 50 lượt/giây/tenant cho cả đường connector `/devices/ingest`, ngay trong ứng dụng và cấu hình riêng, cho tới khi gateway có rate limit. | Nếu một tenant đẩy dồn bộ đệm 7 ngày một lúc thì có thể chiếm hết thông lượng chung. Đây là rủi ro noisy-neighbor của NFR-ATT-010. | Dùng lại limiter của public API cho connector; thêm test. | Architect | ĐỔI || ✅ PM/PO |

## Dev3: chính sách, đi muộn/về sớm, OT, TOIL (BR-ATT-034, 043, 047, 050, 051, 083)

| ID | BR | Đề xuất quyết định | Lý do | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|---|
| D-ta-dev3-01 | BR-ATT-083 | Chính sách nghỉ phép giữ cách gán của P1 (theo ngày hiệu lực, pháp nhân × nhóm nhân viên). Không mở rộng gán theo đơn vị hoặc cá nhân ở P2. | Theo Phương án B (R2-19), phần cắt khỏi P1 là chính sách chấm công. Chính sách phép theo pháp nhân × nhóm đã đủ cho nhu cầu của pilot. | Không. | BA-ATT | GIỮ || ✅ PM/PO |
| D-ta-dev3-02 | BR-ATT-083 | Gán theo đơn vị chỉ khớp đúng đơn vị đó, không kế thừa xuống đơn vị con, cho tới khi Core có API cây tổ chức. | Muốn kế thừa thì phải đọc được cây tổ chức. Recruitment cũng đang chờ API này. | Khi có API: thêm kế thừa (đơn vị gần nhất được ưu tiên). | Core | CHỜ Core || ✅ PM tạo story; T&A giữ phương án tạm |
| D-ta-dev3-03 | BR-ATT-034 | Ở chế độ HALF_DAY, ân hạn của chính sách vẫn làm giảm ngưỡng "đủ công" của ca, giống P1. | Giữ cách hiểu thống nhất với P1. Đổi lúc này sẽ làm lệch các bảng công đã tính. | Không. | C&B | GIỮ || ✅ PM/PO |
| D-ta-dev3-04 | BR-ATT-043 | Chế độ AUTO (tự duyệt OT phát hiện) chỉ được bật khi pháp nhân đã khai báo **có thỏa thuận làm thêm giờ chung**, gồm ngày hiệu lực và tài liệu đính kèm. Không có thỏa thuận thì chỉ dùng CONFIRM. Lao động được bảo vệ không bao giờ được tự duyệt (giữ như hiện nay). `[verify-legal]` | BLLĐ 2019 Điều 107 khoản 2 yêu cầu sự đồng ý của người lao động. Thỏa thuận chung được ký trước là cách hợp lệ để đáp ứng yêu cầu này, theo cách hiểu cần pháp chế xác nhận. | Thêm setting và tài liệu thỏa thuận theo pháp nhân; kiểm tra khi lưu policy set có `otDetection.mode = AUTO`; thêm test. | Pháp chế, C&B | ĐỔI || ✅ PM/PO cho làm theo đề xuất; pháp chế ký trước go-live |
| D-ta-dev3-05 | BR-ATT-043 | Hiện cảnh báo giới hạn ngày, tháng, năm ngay trên bản nháp OT phát hiện (chỉ cảnh báo, không chặn). | Người xác nhận cần biết trước rằng xác nhận sẽ bị chặn. Phần tính toán giới hạn đã có sẵn. | Gọi kiểm tra giới hạn ở chế độ chỉ đọc khi tạo hoặc hiển thị bản nháp; hiện trên UI. | BA-ATT | ĐỔI || ✅ PM/PO |
| D-ta-dev3-06 | BR-ATT-047 | Khi các pháp nhân khác chế độ giới hạn năm (200 giờ hoặc 300 giờ), giới hạn theo người dùng mức của **pháp nhân đang yêu cầu**. `[verify-legal]` (Q4, R2-08) | Mỗi pháp nhân chỉ được phép tới mức đã đăng ký với cơ quan lao động của chính nó. | Không. | Pháp chế | GIỮ || ✅ PM/PO cho làm theo đề xuất; pháp chế ký trước go-live |
| D-ta-dev3-07 | BR-ATT-047 | Phạm vi đo giới hạn (theo pháp nhân hay theo người) do LPS quy định: pháp chế đặt mặc định, tenant được ghi đè. Thêm 1 khóa vào gói tham số SaaS. | Q4 vẫn chờ chuyên gia tư vấn. Dùng LPS thì đổi được mà không phải phát hành phiên bản mới. | SaaS/Legal duyệt khóa. | SaaS, pháp chế | CHỜ SaaS || ✅ PM tạo story; T&A giữ phương án tạm |
| D-ta-dev3-08 | BR-ATT-050 (Q11) | TOIL hết hạn được trả bằng giờ OT theo **loại OT gốc**, vào kỳ có ngày hết hạn và theo mức lương của kỳ đó. Không tạo loại kết quả riêng. `[verify-legal]` | Payroll trả được ngay qua `OT_HOURS.<cat>` mà không phải ánh xạ mới. Trả theo tỷ lệ OT gốc đúng với tinh thần Q11. Trả theo lương kỳ hiện tại là cách thông dụng và có lợi hơn cho người lao động khi lương tăng. | Không. | C&B, pháp chế | GIỮ || ✅ PM/PO; C&B và pháp chế ký trước go-live |
| D-ta-dev3-09 | BR-ATT-050 | Giờ OT chọn TOIL vẫn tính vào giới hạn 40 giờ/tháng và 200 giờ/năm. | Giới hạn của luật là về giờ làm việc thực tế, không phụ thuộc hình thức bù. | Không. | Pháp chế | GIỮ || ✅ PM/PO |
| D-ta-dev3-10 | BR-ATT-050 | Hạn dùng TOIL là cuối tháng thứ N sau ngày OT. Ngày ghi sổ hết hạn là ngày chạy job. Nếu nghỉ bù vượt số dư (do số dư đổi sau khi gửi đơn) thì lô mới nhất bị âm và có cảnh báo. | Ghi sổ vào ngày chạy job để khoản trả luôn rơi vào kỳ đang mở, tránh phải mở lại kỳ. | Không. | C&B | GIỮ || ✅ PM/PO |
| D-ta-dev3-11 | BR-ATT-050 | **Tự quyết toán TOIL khi nghỉ việc**: nghe `people.EmployeeTerminated`, quyết toán vào ngày làm việc cuối cùng, trước khi chốt kỳ. Thêm mục kiểm tra "còn TOIL chưa quyết toán" vào checklist chốt kỳ. | Nếu để HR quyết toán bằng tay thì dễ bị sót, và người nghỉ việc sẽ mất quyền lợi (vi phạm nghĩa vụ thanh toán khi chấm dứt, Điều 48). | Thêm listener; thêm mục checklist ở `PeriodService`; thêm test. | C&B | ĐỔI || ✅ PM/PO |
| D-ta-dev3-12 | BR-ATT-051 | "Liên tiếp" được hiểu là các ngày lịch liên tiếp có OT; một ngày nghỉ tuần không OT làm đứt chuỗi. Chỉ ghi finding và đưa vào tóm tắt khi duyệt, chưa gửi thông báo riêng. | BR-ATT-051 là mức Could; finding hiện trên màn duyệt là đủ để cảnh báo. Thông báo và báo cáo để dành cho P3 nếu khách yêu cầu. | Không. | BA-ATT | GIỮ || ✅ PM/PO |

## Dev4: nghỉ phép, công tác/WFH, bảng công, MSS (BR-ATT-064, 066, 069, 070, 077, 078, 081, 084)

| ID | BR | Đề xuất quyết định | Lý do | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|---|
| D-ta-dev4-01 | BR-ATT-066 | Hủy hoặc rút ngắn phép không cần phê duyệt (BR chỉ yêu cầu lý do), nhưng **gửi thông báo** cho quản lý trực tiếp khi nhân viên tự hủy, và cho nhân viên khi HR hủy. | Quản lý cần biết để sắp xếp nhân lực. Thêm bước duyệt thì vượt yêu cầu của BR. | Thêm 2 mẫu thông báo; gửi trong `LeaveCancellationService`. | BA-ATT | ĐỔI || ✅ PM/PO |
| D-ta-dev4-02 | BR-ATT-066 | Nếu kỳ đang ở trạng thái CLOSED (chưa khóa) thì phải mở lại kỳ trước khi hủy hoặc rút ngắn phép. | Giữ bất biến "kỳ CLOSED là đóng băng" của giao thức close hold (X-03). | Không. | BA-ATT | GIỮ || ✅ PM/PO |
| D-ta-dev4-03 | BR-ATT-064 | Mức hưởng ốm BHXH (30/40/60 ngày; ngành nặng nhọc 40/50/70 ngày) lấy qua khóa LPS `LEAVE.SI_SICK.ENTITLEMENT_DAYS`. Ốm dài ngày (180 ngày) và nghỉ chăm con ốm (20/15 ngày) để vào backlog P3. `[verify-legal]` | Các mức này theo Luật BHXH, và Luật BHXH 2024 đã thay đổi từ ngày 01/07/2025, nên pháp chế phải xác nhận lại. BR-ATT-064 chỉ mang tính thông tin. | SaaS/Legal duyệt khóa; BA thêm story P3. | Pháp chế, SaaS | CHỜ SaaS || ✅ PM tạo story; T&A giữ phương án tạm; pháp chế xác nhận mức theo Luật BHXH 2024 |
| D-ta-dev4-04 | BR-ATT-070 | Công tác hoặc WFH rơi vào ngày nghỉ tuần hay ngày lễ không tự sinh OT hoặc TOIL. Nếu thực sự làm việc thì người lao động tạo yêu cầu OT như bình thường. `[PO-confirm]` | OT phải có yêu cầu từ người sử dụng lao động. Đơn công tác không đồng nghĩa với làm thêm giờ. | Không. | PO, C&B | GIỮ || ✅ PO: không tự sinh OT/TOIL |
| D-ta-dev4-05 | BR-ATT-070 | Mặc định chỉ một bước duyệt là quản lý trực tiếp. Công tác nước ngoài cần thêm bước BGĐ thì tenant tự thêm trong designer. | Mỗi doanh nghiệp quy định khác nhau. Designer của Core đã hỗ trợ việc này. | Không. | BA-ATT | GIỮ || ✅ PM/PO |
| D-ta-dev4-06 | BR-ATT-069 | Lịch nghỉ nhóm cho nhân viên: hiện tên đồng nghiệp đang vắng nhưng **không hiện loại nghỉ** (giữ như hiện nay). Người đi công tác tính là vắng khi so với định biên. | Loại nghỉ (ốm, thai sản) là dữ liệu nhạy cảm; tên và trạng thái "vắng" thì cần cho việc phối hợp công việc. Tính công tác là vắng là cách thận trọng cho định biên tối thiểu. | Không. | DPO | GIỮ || ✅ PM/PO cho làm theo đề xuất; DPO ký trước go-live |
| D-ta-dev4-07 | BR-ATT-081 | Trạng thái "đi muộn" trên dashboard là tức thời, tính theo lượt chấm đầu tiên. Chỉ hiển thị assignment chính. Hiển thị kiêm nhiệm sau khi People P2 Dev1 (kiêm nhiệm, biệt phái) được tích hợp. | Dashboard chỉ mang tính tham khảo trong ngày; số phút muộn chính thức theo bảng công ngày. | Khi People Dev1 vào nhánh chung: thêm assignment không phải PRIMARY. | BA-ATT | CHỜ People || ✅ PM tạo story; T&A giữ phương án tạm |
| D-ta-dev4-08 | BR-ATT-077 | Gửi thông báo cho nhân viên khi mở cửa sổ xác nhận. Nếu bảng công bị **tính lại làm thay đổi số công hoặc số giờ** sau khi nhân viên đã xác nhận, thì xác nhận chuyển sang "cần xác nhận lại". | Nếu không làm vậy, xác nhận sẽ gắn với số liệu cũ và mất giá trị làm bằng chứng khi có tranh chấp. | So tóm tắt bảng công lúc xác nhận với lúc tính lại; nếu khác thì đổi trạng thái và thông báo; thêm test. | BA-ATT, C&B | ĐỔI || ✅ PM/PO |
| D-ta-dev4-09 | BR-ATT-078 | Chặn quản lý ký khi trong đơn vị còn khiếu nại bảng công (BR-077) chưa xử lý. Nếu bảng công được tính lại làm thay đổi số liệu sau khi đã ký, thì tự thu hồi chữ ký và mục `SIGNOFF_MISSING` hiện lại trong checklist chốt kỳ. | Ký khi còn khiếu nại mở hoặc trên số liệu cũ sẽ làm mất ý nghĩa của bước ký trước khi HR chốt. | Thêm kiểm tra khiếu nại mở; thu hồi chữ ký khi có thay đổi; thêm test. | BA-ATT, C&B | ĐỔI || ✅ PM/PO |
| D-ta-dev4-10 | BR-ATT-084 | Mỗi yêu cầu chỉ được leo thang 1 lần trong một kỳ. Không tự duyệt hay tự từ chối khi quá hạn chốt kỳ. | Tự duyệt OT hoặc phép mà không có người duyệt là rủi ro pháp lý (xem D-ta-dev3-04) và rủi ro về lương. Một lần leo thang cộng với checklist chốt kỳ là đủ. | Không. | BA-ATT | GIỮ || ✅ PM/PO |

## Phát sinh khi tích hợp

| ID | Nội dung | Đề xuất quyết định | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|
| D-ta-int-01 | Hủy hoặc rút ngắn đơn nghỉ loại TOIL không trả phút về sổ TOIL. | Đã sửa ở commit `13c6c70`: phút được trả về đúng lô đã rút (dòng `ADJUST`), có test trong `ToilIT`. | Không. | BA-ATT | ĐÃ XỬ LÝ || ✅ ghi nhận |
| D-ta-int-02 | Dev4 sửa Core (`WorkflowEngine` / `WorkflowSlaService`: thêm `escalateByOwner`) và thêm adapter Payroll `AttendanceSiYears`. | Giữ. Thay đổi nhỏ, dùng lại logic leo thang SLA sẵn có. Core team cần review khi `ta/p2` vào nhánh chung. | Không. | Architect, Core | GIỮ || ✅ PM/PO; Core review khi đưa ta/p2 về nhánh chung |
| D-ta-int-03 | Dashboard MSS dùng ân hạn của ca, chưa dùng chính sách dung sai (BR-034). Cũng chưa tính ca gãy và ca qua đêm (BR-013). | Đổi sang dùng `PolicyResolver` và cách gán ngày công của Dev1, để dashboard khớp với bảng công. | Sửa `MssDashboardService`; thêm test. | BA-ATT | ĐỔI || ✅ PM/PO |
| D-ta-int-04 | Ngày công tác hoặc WFH đang tính công mà không cần lượt chấm. | Thêm tùy chọn chính sách theo pháp nhân "WFH yêu cầu check-in web/mobile", mặc định tắt. Khi bật mà thiếu lượt chấm thì ngày đó thành ngoại lệ. | Thêm setting; đọc trong `DayCalculator` (nguồn công tác/WFH); thêm test. | BA-ATT | ĐỔI || ✅ PM/PO |
| D-ta-int-05 | Các quyền mới chưa có trong vai trò hệ thống của Core: ESS (`att.shift_swap.request`, `att.trip.request`, `att.timesheet.confirm`, `att.punch.checkin`) và LINE_MANAGER (`att.mss.view`, `att.timesheet.signoff`, `att.team_calendar.view`). | Core thêm các quyền này vào vai trò hệ thống, kèm migration cập nhật vai trò cho các tenant đã có. | Story Core. | Core, Security | CHỜ Core || ✅ PM tạo story; T&A giữ phương án tạm |
| D-ta-int-06 | `CaptureDsrHandler` chỉ phủ GPS/IP/selfie. Các dữ liệu T&A khác (lượt chấm, bảng công, phép, BHXH) chưa có trong DSR. | Gộp thành một handler `att` chung: xuất đủ các nhóm dữ liệu; khi xóa thì giữ lại hồ sơ chấm công trong thời hạn luật định (`RETAINED_LEGAL`). | Viết handler chung; thêm test DSR. | DPO | ĐỔI || ✅ PM/PO cho làm theo đề xuất; DPO ký trước go-live |

## Việc cần module khác (PM tạo story)

| Module | Việc | Liên quan |
|---|---|---|
| Core | Thêm quyền T&A P2 vào vai trò ESS và LINE_MANAGER, kèm migration cho tenant đã có | D-ta-dev1-10, D-ta-int-05 |
| Core | API cây tổ chức cho module khác (Recruitment cũng đang chờ) | D-ta-dev3-02 |
| Core | Review `escalateByOwner` | D-ta-int-02 |
| People | Nhóm kỹ năng (skill group) của nhân viên | D-ta-dev1-09 (a) |
| People | Trường "đồng ý làm việc ban đêm" cho lao động được bảo vệ | D-ta-dev1-07 |
| People | API danh bạ đồng nghiệp cùng đơn vị cho ESS, thay cho việc mượn nhãn phê duyệt | D-ta-dev1-09, D-ta-dev4-06 |
| People | Tiêu thụ `att.BusinessTripApproved`; tích hợp People P2 Dev1 (kiêm nhiệm, biệt phái) | D-ta-dev4-07 |
| SaaS | API client cho connector và public API; rate limit ở gateway | D-ta-dev2-02, D-ta-dev2-07 |
| SaaS / pháp chế | Khóa LPS mới: `LABOUR.REST.*`, `LABOUR.NORMAL_HOURS.MAX_DAY_WEEKLY`, `LABOUR.NIGHT.PROTECTED_RULES`, phạm vi giới hạn OT theo người, `LEAVE.SI_SICK.ENTITLEMENT_DAYS` | D-ta-dev1-07, D-ta-dev3-07, D-ta-dev4-03 |
| DPO | DPIA cho chấm công mobile (GPS, selfie) | D-ta-dev2-04 |

## Việc dev vòng sau nếu các dòng ĐỔI được duyệt

Thứ tự đề xuất, việc có rủi ro pháp lý hoặc ảnh hưởng đến lương làm trước:

1. D-ta-dev3-04: AUTO OT chỉ bật được khi có thỏa thuận làm thêm chung.
2. D-ta-dev3-11: tự quyết toán TOIL khi nghỉ việc, thêm mục vào checklist chốt kỳ.
3. D-ta-dev4-08, D-ta-dev4-09: đặt lại xác nhận và chữ ký khi bảng công thay đổi; chặn ký khi còn khiếu nại.
4. D-ta-dev1-02, D-ta-dev1-08: VN-05 thành lỗi chặn có override; setting chế độ giờ làm theo tuần.
5. D-ta-dev2-04: chưa đồng ý mà bắt buộc selfie thì chuyển REVIEW.
6. D-ta-int-03, D-ta-int-04: dashboard MSS khớp bảng công; tùy chọn WFH yêu cầu check-in.
7. D-ta-int-06: handler DSR chung cho `att`.
8. D-ta-dev2-07, D-ta-dev3-05, D-ta-dev4-01, D-ta-dev1-09 (b): rate limit cho connector, cảnh báo giới hạn trên bản nháp OT, thông báo khi hủy phép, bỏ mã nhân viên khỏi danh sách đổi ca.

Còn treo, không phụ thuộc dòng ĐỔI: chạy `lint-new-migrations.sh` (`squawk`) và toàn bộ `:app:test` trên `ta/p2`.

## Vòng 2 (2026-12-24)

Cả 14 dòng ĐỔI đã làm xong và đã merge vào `ta/p2` theo thứ tự Dev1 → Dev3 → Dev2 → Dev4. Chi tiết và test của từng dòng nằm trong báo cáo `2026-12-23-ta-p2-r2-devN.md`.

| Dev | Nhánh | Dòng đã làm | Migration |
|---|---|---|---|
| Dev1 | `dev1/ta-p2-r2-roster-rules` | dev1-02, dev1-08, dev1-09 (b) | không |
| Dev2 | `dev2/ta-p2-r2-capture-privacy` | dev2-04, dev2-07, int-04, int-06 | `V202701051100` |
| Dev3 | `dev3/ta-p2-r2-overtime-toil` | dev3-04, dev3-05, dev3-11, cùng D-ta-r2-dev3-fix-01 | `V202701051200` |
| Dev4 | `dev4/ta-p2-r2-signoff-mss` | dev4-01, dev4-08, dev4-09, int-03 | `V202701051300`, `V202701051301` |

Sửa kèm trong vòng 2:
- **D-ta-r2-dev3-fix-01:** `ToleranceRules.shift` làm mất loại ca FLEX/SPLIT khi có chính sách dung sai. Dev4 phát hiện, Dev3 sửa ở commit `1e164ab`.
- `GET /policy-assignments` luôn trả 500 do lỗi SQL trong `PolicyStore.assignments`.
- Nhãn i18n `ot-cap-person-year-*` bị đặt sai khóa.

Lưu ý khi phát hành:
- Pháp nhân đã bật AUTO OT từ vòng 1 sẽ chạy như CONFIRM cho đến khi khai báo thỏa thuận làm thêm giờ chung. Cần báo HR.
- Phân ca có chuỗi ngày làm dài không có ngày nghỉ, kể cả dữ liệu demo, giờ phải override mới công bố được.

### Điểm mới cần PM/BA chốt

Trạng thái theo cùng quy ước ở mục "Cách đọc". PM/PO (Claude, theo yêu cầu người dùng) đã duyệt ngày 2026-12-24: đồng ý toàn bộ 24 đề xuất. Các dòng ĐỔI làm ở vòng 3 (`2026-12-24-ta-p2-round3-plan.md`).

| ID | Nội dung | Đề xuất quyết định | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|
| D-ta-r2-dev1-01 | Thiếu nghỉ hằng tuần chặn công bố kể cả khi bình quân 4 ngày/30 đạt. Doanh nghiệp xoay ca hợp pháp theo Điều 111 khoản 1 phải override mỗi lần. | Nếu pháp chế xác nhận cách hiểu: với nhân viên có mẫu `ROTATING`, bình quân đạt thì không chặn. Trong lúc chờ, giữ chặn và cho override. | Pháp chế, BA-ATT | GIỮ `[verify-legal]` | ✅ PM/PO; build theo đề xuất, pháp chế ký trước go-live |
| D-ta-r2-dev1-02 | Ngưỡng bình quân ngày nghỉ = `floor(4 × số ngày / 30)`; phân ca dưới 8 ngày không xét. | Giữ. | BA-ATT | GIỮ | ✅ PM/PO |
| D-ta-r2-dev1-03 | `att.weekly_hours_regime` đọc ở ngày đầu kỳ phân ca; chưa áp dụng cho cảnh báo mẫu lịch và OT theo ngày. | Giữ cách đọc ở ngày đầu kỳ. Mở rộng sang mẫu lịch và OT ở vòng sau. | BA-ATT | GIỮ | ✅ PM/PO |
| D-ta-r2-dev1-04 | Danh sách đổi ca ESS (`/me/shift-swaps`) cũng bỏ mã nhân viên. | Giữ, theo nguyên tắc tối thiểu hóa dữ liệu. | DPO | GIỮ | ✅ PM/PO; DPO xác nhận trước go-live |
| D-ta-r2-dev1-05 | `/candidates` chưa kiểm tra trước quy tắc phân ca sau khi đổi; vi phạm bị chặn lúc tạo yêu cầu. | Giữ cho P2. | BA-ATT | GIỮ | ✅ PM/PO |
| D-ta-r2-dev2-01 | Bắt buộc selfie mà chưa đồng ý: REVIEW cả khi app không gửi ảnh. | Giữ REVIEW. | PO, DPO | GIỮ | ✅ PM/PO; DPO xác nhận trước go-live |
| D-ta-r2-dev2-02 | Burst connector 10 giây (500 lượt); hạn mức chỉ đếm trong bộ nhớ từng instance. | Giữ cho P2. Chuyển sang limiter dùng chung, ví dụ Redis, khi chạy nhiều instance. | Architect | GIỮ | ✅ PM/PO |
| D-ta-r2-dev2-03 | WFH check-in: lượt máy văn phòng không tính; ngày nửa WFH vẫn bị đánh dấu; ngoại lệ không trừ công. | Giữ. Ngoại lệ chặn chốt kỳ, HR xử lý hoặc waive. | BA-ATT, C&B | GIỮ | ✅ PM/PO |
| D-ta-r2-dev2-04 | Chưa có job purge hồ sơ T&A sau hạn lưu; chưa cập nhật `retained_until` khi nghỉ việc. Dữ liệu ngày giảm giờ kinh nguyệt giữ như hồ sơ chấm công. | Tạo story cho job purge và cập nhật hạn lưu khi nghỉ việc. DPO xem riêng dữ liệu kinh nguyệt. | DPO, SaaS | CHỜ DPO/SaaS | ✅ PM/PO; PM tạo story, T&A giữ phương án tạm |
| D-ta-r2-dev2-05 | File JSON i18n không đánh dấu khối dev được. | Quy ước: chỉ đánh dấu khối trong file TS/Java. | PM | GIỮ | ✅ PM/PO |
| D-ta-r2-dev3-01 | Không cho gán AUTO cho đích toàn tenant hoặc không giới hạn pháp nhân. | Giữ. | BA-ATT | GIỮ | ✅ PM/PO |
| D-ta-r2-dev3-02 | Nghỉ việc đến sau khi kỳ chứa ngày làm việc cuối đã khóa: hoãn quyết toán TOIL (`TOIL_SETTLE_DEFERRED`). | Ghi PAY vào ngày đầu kỳ đang mở, chuyển Payroll như truy lĩnh. Cần Payroll xác nhận. | C&B, Payroll | CHỜ Payroll | ✅ PM/PO; PM tạo story, T&A giữ phương án tạm |
| D-ta-r2-dev3-03 | Đơn TOIL còn chờ duyệt của người nghỉ việc, nếu duyệt sau khi quyết toán thì số dư âm. | Khi nhận sự kiện nghỉ việc, tự rút các đơn TOIL PENDING có ngày sau ngày làm việc cuối. | BA-ATT | ĐỔI | ✅ PM/PO; làm ở vòng 3 |
| D-ta-r2-dev3-04 | Mục checklist `TOIL_UNSETTLED` chưa lọc theo nhóm trả lương. | Giữ cho P2 (waive được). | C&B | GIỮ | ✅ PM/PO |
| D-ta-r2-dev3-05 | Thỏa thuận làm thêm giờ dùng quyền `att.policy.*`; tài liệu mức `INTERNAL`. | Giữ. Pháp chế xác nhận mức bảo mật trước go-live. | Pháp chế | GIỮ `[verify-legal]` | ✅ PM/PO; build theo đề xuất, pháp chế ký trước go-live |
| D-ta-r2-dev3-06 | Cảnh báo giới hạn OT tính mỗi lần hiển thị, không lưu. | Giữ cho P2. | Architect | GIỮ | ✅ PM/PO |
| D-ta-r2-dev4-01 | Chưa có API "quản lý trực tiếp"; dùng tuyến báo cáo People, không có thì dùng người duyệt đơn. | Giữ. Thêm quản lý theo org unit (Core) làm phương án thứ ba khi Core có API. | Core, BA-ATT | CHỜ Core | ✅ PM/PO; PM tạo story, T&A giữ phương án tạm |
| D-ta-r2-dev4-02 | Khiếu nại chỉ có bình luận không chặn ký. | Cho HR "đóng" khiếu nại bình luận; chặn ký đến khi đóng. | BA-ATT | ĐỔI | ✅ PM/PO; làm ở vòng 3 |
| D-ta-r2-dev4-03 | Câu trả lời DISPUTED giữ nguyên khi bảng công đổi. | Sau khi yêu cầu điều chỉnh của khiếu nại được xử lý, chuyển sang "cần xác nhận lại". | BA-ATT | ĐỔI | ✅ PM/PO; làm ở vòng 3 |
| D-ta-r2-dev4-04 | Chưa có mục checklist "còn bảng công cần xác nhận lại". | Thêm mục cảnh báo, waive được. | BA-ATT | ĐỔI | ✅ PM/PO; làm ở vòng 3 |
| D-ta-r2-dev4-05 | Xác nhận và chữ ký có trước bản này không có số liệu mốc nên không bị đặt lại. | Chạy backfill khi deploy để lưu số liệu hiện tại làm mốc. | Architect | ĐỔI | ✅ PM/PO; làm ở vòng 3 |
| D-ta-r2-dev4-06 | Điều chuyển hồi tố làm ngày công sang đơn vị khác thì đơn vị cũ không được kiểm tra lại chữ ký. | Xử lý khi tích hợp People P2 (kiêm nhiệm, điều chuyển). | People, BA-ATT | CHỜ People | ✅ PM/PO; PM tạo story, T&A giữ phương án tạm |
| D-ta-r2-dev4-07 | `ToleranceRules.shift` làm mất loại ca FLEX/SPLIT. | Đã sửa (D-ta-r2-dev3-fix-01, commit `1e164ab`). | BA-ATT | ĐÃ XỬ LÝ | ✅ ghi nhận |
| D-ta-r2-dev4-08 | `ShiftKindRules.anchors` package-private; dashboard viết lại logic FLEX, chưa xét về muộn sau giờ nghỉ giữa ca của ca SPLIT. | Công khai `anchors` để dashboard dùng chung; thêm kiểm tra block sau của ca SPLIT. | Architect | ĐỔI | ✅ PM/PO; làm ở vòng 3 |

Tổng 24 dòng: GIỮ 13, ĐỔI 6, CHỜ 4, ĐÃ XỬ LÝ 1.

## Vòng 3 (2026-12-24)

Đã làm 6 dòng ĐỔI của vòng 2 và merge vào `ta/p2` theo thứ tự Dev3 → Dev4 (merge `5cb5c1ec`, `a78c64ca`). Chi tiết nằm trong báo cáo `2026-12-24-ta-p2-r3-dev3.md` và `2026-12-24-ta-p2-r3-dev4.md`.

| Dev | Nhánh | Dòng đã làm | Migration |
|---|---|---|---|
| Dev3 | `dev3/ta-p2-r3-toil-leaver` | r2-dev3-03 | không |
| Dev4 | `dev4/ta-p2-r3-confirm-signoff` | r2-dev4-02, 03, 04, 05, 08 | `V202701061300`, `V202701061301` |

Việc khi deploy: ops gọi `POST /timesheet-signoffs/baseline-backfill` ngay sau khi phát hành. Nếu không gọi, job đêm `SIGNOFF_BASELINE` sẽ chạy bù.

Kiểm tra trên `ta/p2` sau vòng 3 (2026-12-24):
- Toàn bộ `:app:test`: 277 lớp, 1018 test, 0 lỗi. Chạy với heap 3 GB qua init script tạm. Với heap mặc định 768 MB trong `backend/build.gradle.kts`, JVM chạy test hết bộ nhớ khi chạy toàn bộ `:app:test`. Đề xuất: tăng `maxHeapSize` cho `:app:test`, hoặc giới hạn `spring.test.context.cache.maxSize`, trước khi đưa vào CI.
- Test của các module (`core`, `people`, `saas-platform`, `shared`) đều xanh.
- Vitest T&A: 133/133 xanh khi chạy tuần tự. Khi máy quá tải (load ~57) có test bị timeout.
- Còn treo: chưa chạy lint migration bằng `squawk` vì máy chưa cài.

### Điểm mới, PM/PO đã duyệt ngày 2026-12-24

| ID | Nội dung | Quyết định | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|
| D-ta-r3-dev3-01 | Quyết toán TOIL giữ lại phần cho đơn còn chờ duyệt đến hết ngày làm việc cuối; chỉ chặn duyệt khi số dư không đủ. | Giữ. | BA-ATT, C&B | GIỮ | ✅ PM/PO |
| D-ta-r3-dev3-02 | Chặn duyệt sau quyết toán bằng cách đổi thành REJECTED sau khi Core đã ghi APPROVED. | Giữ tạm. Core thêm hook kiểm tra trước quyết định. | Core | CHỜ Core | ✅ PM/PO; PM tạo story |
| D-ta-r3-dev3-03 | Đơn đã rút ngắn vẫn hiện ngày kết thúc cũ trong task duyệt của Core. | Giữ tạm. Core thêm API cập nhật tóm tắt hoặc thêm bình luận vào task. | Core | CHỜ Core | ✅ PM/PO; PM tạo story |
| D-ta-r3-dev3-04 | Mục `TOIL_UNSETTLED` vẫn hiện khi còn phần giữ lại cho đơn chờ duyệt. | Giữ (cảnh báo, waive được). | C&B | GIỮ | ✅ PM/PO |
| D-ta-r3-dev3-05 | Rút tự động dùng WITHDRAWN, người thực hiện là người chạy sự kiện, chỉ báo nhân viên. | Giữ. | BA-ATT | GIỮ | ✅ PM/PO |
| D-ta-r3-dev4-01 | `RECONFIRM_PENDING` là cảnh báo, không chặn chốt kỳ. | Giữ cảnh báo, để không chặn chốt lương. | C&B | GIỮ | ✅ PM/PO |
| D-ta-r3-dev4-02 | Đóng khiếu nại có API nhưng chưa có màn hình HR. | Làm màn hình (nút "Đóng khiếu nại" có lý do trong trang xác nhận bảng công của HR). | BA-ATT | ĐỔI | ✅ PM/PO; làm ở vòng 4 |
| D-ta-r3-dev4-03 | Quyền `att.timesheet_dispute.close` chưa có trong mẫu vai trò nào. | Thêm vào mẫu vai trò HR (cùng nơi đang có `att.timesheet.*` của HR). | BA-ATT | ĐỔI | ✅ PM/PO; làm ở vòng 4 |
| D-ta-r3-dev4-04 | Khiếu nại bình luận đã đóng không mời xác nhận lại khi số liệu đổi sau đó. | Giữ. | BA-ATT | GIỮ | ✅ PM/PO |
| D-ta-r3-dev4-05 | Mốc backfill là số liệu tại thời điểm backfill. | Giữ. Ghi vào release note: chạy backfill ngay sau deploy. | Architect | GIỮ | ✅ PM/PO |
| D-ta-r3-dev4-06 | Ca SPLIT: về muộn sau giờ nghỉ giữa ca hiện LATE; về sớm trước giờ nghỉ chưa hiện trên dashboard. | Giữ cho P2. | BA-ATT | GIỮ | ✅ PM/PO |

Tổng 11 dòng: GIỮ 7, ĐỔI 2, CHỜ Core 2.

## Ký duyệt

| Vai trò | Người | Ngày | Ghi chú |
|---|---|---|---|
| PM | Claude (đóng vai PM theo yêu cầu người dùng) | 2026-12-23 | Duyệt 45 dòng; xem "Kết quả duyệt" |
| PO | Claude (đóng vai PO theo yêu cầu người dùng) | 2026-12-23 | D-ta-dev2-01 sửa (chỉ ZKTeco, gate thử máy thật); D-ta-dev4-04 giữ |
| Pháp chế | | | Các dòng `[verify-legal]`: dev1-02, dev1-07, dev1-08, dev2-03, dev2-04, dev3-04, dev3-06, dev3-08, dev4-03 |
| DPO | | | dev1-09, dev2-03, dev2-04, dev4-06, int-06 |
| C&B | | | dev1-03, dev1-04, dev3-03, dev3-08..11, dev4-04, dev4-08, dev4-09 |
| Architect | | | dev2-02, dev2-06, dev2-07, int-02 |
| Security | | | dev2-02, int-05 |
| BA-ATT | | | |
