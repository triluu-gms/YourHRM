# P2C – PM/BA chốt câu hỏi còn mở của T&A và Payroll (ATT-P2C-01..09, PAY-P2C-01..13)

Ngày: 2026-12-30 · Vai trò: PM/BA (người dùng ủy quyền quyết định nghiệp vụ) · Nhánh tham chiếu: `p2/complete`.

Nguồn câu hỏi:
- T&A: [2026-12-29-p2c-dev3.md](2026-12-29-p2c-dev3.md) mục "Cần PM/BA chốt" (1–6) và "Còn dở".
- Payroll: [2026-12-29-p2c-dev4.md](2026-12-29-p2c-dev4.md) §4 (2–4) và §2 (marker `PAY-INTEGRATE` còn lại).
- Liên module: Core [2026-12-29-p2c-dev1.md](2026-12-29-p2c-dev1.md) câu 8 (`core.ReorgRetroActivated`); People [2026-12-29-p2c-dev2.md](2026-12-29-p2c-dev2.md) §2 "Còn dở" (các điểm Payroll / T&A).

**Không quyết trong file này:** chính sách cột khi xuất dữ liệu tenant (mật khẩu phiếu lương – Dev4 §4.1, cột `_bidx`) do PM/BA khác phụ trách; quyền ESS / LINE_MANAGER của T&A (Dev3 câu 7) thuộc CORE-P2C-01 của PM/BA Core/SaaS.

Căn cứ: BRD [03-time-attendance.md](../../01-requirements/brd/modules/03-time-attendance.md), [04-payroll.md](../../01-requirements/brd/modules/04-payroll.md), [02-people.md](../../01-requirements/brd/modules/02-people.md) (IN-16/17/20, OUT-26/31, BR-PPL-083/113); decision-log ATT-002, §18 (TA-P2-*), §19 (PAY-P2-*); BLLĐ 2019 Điều 102, 105, 109–112, 129, 137; Luật BHXH 2024; Luật Kế toán 2015 Điều 41; NĐ 13/2023.

Nguyên tắc chung:
- Chọn phương án tối thiểu, an toàn, theo BRD và quyết định đã có.
- Dòng `[verify-legal]` chạy theo phương án tạm; pháp chế ký trước khi bật cho khách thật (như TA-P2-02). PM/BA không ký thay.
- `[vendor]` / `[infra]`: chờ bên ngoài, không tự dựng.
- **File golden payroll không được đổi.** Nếu một việc dưới đây làm đổi kết quả golden thì cách làm sai, phải dừng lại.

## Tóm tắt

| Mã | Chủ đề | Quyết định ngắn | Việc DEV |
|---|---|---|---|
| ATT-P2C-01 | Ngày lễ 2027–2030 | Giữ ATT-002: không phát hành template nền tảng từ bản tính toán. Pack năm N chỉ phát hành sau thông báo chính thức. Trong lúc chờ, tenant dùng bản nháp `VN_PACK`. | Không |
| ATT-P2C-02 | Giá trị 6 khóa pháp lý mới | Giữ giá trị Dev3 đã đặt, `[verify-legal]`. | Không |
| ATT-P2C-03 | Seed legal pack SaaS bị sửa | Chấp nhận vì chỉ thêm khóa; đặt luật cho các lần sửa sau. | Không |
| ATT-P2C-04 | Thiết bị thật Hikvision / ZKTeco | Connector chỉ bật cho khách sau khi thử máy thật đạt `[vendor]`. | Không |
| ATT-P2C-05 | Xác thực agent, thời hạn khóa | Giữ khóa riêng từng máy. Mặc định 12 tháng, tối đa 24 tháng, không có khóa vĩnh viễn. Chuyển sang API client SaaS khi có. | T&A S |
| ATT-P2C-06 | NFR-ATT-002 ở 10k NV | Là điều kiện go-live, cần môi trường perf `[infra]`. | Không |
| ATT-P2C-07 | T&A nhận `core.ReorgRetroActivated` ở mức đơn vị? | Có, nhưng chỉ kiểm tra cấu hình và cảnh báo. Không tự tính lại, không tự sao chép cấu hình. | T&A S |
| ATT-P2C-08 | `BusinessTripFeed` (IN-16) | Nối ngay: adapter trong `vn.yourhrm.integration` nhận `att.BusinessTripApproved` và gọi `BusinessTripFeed`. | App/People S |
| ATT-P2C-09 | `TrainingAttendanceRecorded` (OUT-31) và các mục "còn dở" của Dev3 | Không làm trong P2C (OUT-31 là P3, không bắt buộc). Hàng đợi tính lại in-memory và việc đẩy file sang Core import để backlog. | Không |
| PAY-P2C-01 | Truy thu BHXH qua lương (BR-PAY-049) | Tự thu hồi ở các kỳ sau, loại STATUTORY, sau BHXH và TNCN, không làm âm lương thực lĩnh `[verify-legal]`. | Payroll M |
| PAY-P2C-02 | Hạn lưu trữ khi xóa DSR | Giữ `RETENTION.*` (tối thiểu 10 năm); thiếu tham số thì giữ vô thời hạn `[verify-legal]`. | Không |
| PAY-P2C-03 | Mẫu file ngân hàng | Giữ CSV chung; chờ file mẫu ngân hàng pilot `[vendor]`. | Không |
| PAY-P2C-04 | NFR-PAY-001 ở 10k NV, song song | Là điều kiện go-live `[infra]`; mặc định code giữ 1; production bật 4 sau khi đo đạt. | Không |
| PAY-P2C-05 | Payroll nhận `core.ReorgRetroActivated` ở mức đơn vị? | Không cần consumer; tính lại theo từng người qua `people.AssignmentChanged`. | Không |
| PAY-P2C-06 | Xác nhận thu nhập (IN-20) | Làm: Payroll cấp số liệu thu nhập đã trả qua SPI trong `people.api`. | People S + Payroll S |
| PAY-P2C-07 | Kiểm tra mã thành phần trong cấu hình chi phí (IN-17) | Làm: thêm `isReimbursementComponent` vào `CompensationCatalogue`, Payroll cài đặt. | People S + Payroll S |
| PAY-P2C-08 | Hoàn trả cam kết đào tạo vào quyết toán | Đã có ở Payroll; chỉ xóa marker cũ ở People. | People XS |
| PAY-P2C-09 | Khấu trừ trách nhiệm vật chất (BR-PPL-083) | Làm: Payroll nhận `people.MaterialLiabilityDecided` và mở lệnh DAMAGE_COMPENSATION có trần. | Payroll S |
| PAY-P2C-10 | Giới hạn 2 tài khoản lương ở People | Làm: People chặn khi nhập/duyệt; Payroll giữ BLOCK làm lưới an toàn. | People S |
| PAY-P2C-11 | Giờ dự án nguồn T&A (IF-PAY-C-26) | Không làm trong P2 (T&A BRD: theo dõi giờ dự án là P3). Giữ nhập tay/Excel (PAY-P2-07). | Payroll XS (đổi marker) |
| PAY-P2C-12 | Core seed SoD `PAY_PIT_ISSUE_SIGN` | Làm: Core seed quy tắc hệ thống mức WARN; tenant nâng lên BLOCK được. | Core S |
| PAY-P2C-13 | Cổng GDT/T-VAN, ký số tổ chức | Giữ PAY-P2-21: adapter giả, production tắt `[vendor]`. | Không |

---

## A. Time & Attendance

### ATT-P2C-01 – Ngày lễ 2027–2030, có phát hành template nền tảng tạm thời không?

**Câu hỏi.** Bộ ngày lễ đầy đủ 2027–2030 (`VN_PACK`) chỉ là bản tính toán. Có cho phát hành template nền tảng tạm thời không, khi quyết định ATT-002 đang cấm?

**Quyết định.**
1. **Giữ ATT-002.** Không ghi bản tính toán vào template nền tảng.
2. Pack ngày lễ của năm N do nhà vận hành phát hành (BR-ATT-002) chỉ khi đã có **thông báo chính thức** của cơ quan nhà nước về lịch nghỉ năm N. Thông báo này quy định số ngày nghỉ Tết trước/sau mùng 1, ngày nghỉ bù và hoán đổi ngày làm việc. Khi phát hành, ghi số và ngày của văn bản vào ghi chú phiên bản pack.
3. Trong lúc chờ, tenant tạo bản nháp `VN_PACK` (đã có, `[verify-legal]`), xem lại rồi áp dụng. Ngày lễ dương lịch theo Điều 112 BLLĐ (1/1, 30/4, 1/5, 2/9 + 1 ngày liền kề) và ngày âm lịch (Tết, Giỗ Tổ 10/3) là phần chắc chắn. Số ngày Tết trước/sau mùng 1 và ngày nghỉ bù thì người duyệt quyết.
4. Ngày lễ mới theo văn bản 2025–2026 (BRD T&A Q8): chưa đưa vào `VN_PACK` cho tới khi tư vấn pháp lý xác nhận danh sách. Khi đã xác nhận, nhà vận hành thêm vào pack của năm có hiệu lực.

**Lý do.** Ngày lễ sai làm sai ngày công chuẩn, tiền làm thêm 300 % và lương của mọi tenant cùng lúc. Bản nháp theo từng tenant giới hạn rủi ro trong một tenant và có người duyệt.

**Việc DEV.** Không.

**Người xác nhận.** Tư vấn pháp lý: Q8 và thông báo hằng năm `[verify-legal]`. Nhà vận hành phát hành pack.

### ATT-P2C-02 – Giá trị pháp lý của 6 khóa mới

**Câu hỏi.** Có giữ các giá trị Dev3 đã đặt không? Các khóa: `LABOUR.REST.MIN_BETWEEN_SHIFTS_HOURS` = 12, `LABOUR.REST.WEEKLY_MIN_HOURS` = 24, `LABOUR.REST.MONTHLY_AVG_MIN_DAYS` = 4, `LABOUR.NORMAL_HOURS.MAX_DAY_WEEKLY` = 10, `LABOUR.NIGHT.PROTECTED_RULES`, `LEAVE.SI_SICK.ENTITLEMENT_DAYS` = 30/40/60 (nặng nhọc, độc hại 40/50/70).

**Quyết định.** Giữ nguyên các giá trị trên làm giá trị tạm `[verify-legal]`. Đối chiếu tạm:
- Điều 110 BLLĐ: nghỉ ít nhất 12 giờ trước khi chuyển ca.
- Điều 111: nghỉ hằng tuần ít nhất 24 giờ liên tục; nếu không bố trí được thì bình quân ít nhất 4 ngày/tháng.
- Điều 105: tối đa 10 giờ/ngày khi tính giờ làm theo tuần.
- Điều 137, 146, 160: không làm đêm với lao động được bảo vệ.
- Luật BHXH 2024: số ngày ốm 30/40/60 và 40/50/70.

Vi phạm các khóa về nghỉ ngơi và giờ làm chỉ là **cảnh báo** khi xếp lịch và xử lý bảng công, như cách hiện tại. Không chặn chấm công thực tế.

**Lý do.** Các giá trị khớp cách đọc phổ biến của luật. Để ở mức cảnh báo thì không chặn nghiệp vụ nếu luật được hiểu khác.

**Việc DEV.** Không.

**Người xác nhận.** Tư vấn pháp lý, trước go-live (TA-P2-02).

### ATT-P2C-03 – Seed legal pack SaaS (`vn-initial-2026.json`) bị sửa thêm khóa

**Câu hỏi.** Dev3 thêm khóa vào seed của SaaS (P2C-INTEGRATE). Có chấp nhận không?

**Quyết định.**
1. **Chấp nhận** thay đổi của Dev3 vì chỉ thêm khóa mới, không đổi giá trị nào đã có, và có `LegalPackKeysTest`.
2. Luật từ nay: module được **thêm** khóa vào seed legal pack nếu khóa có ghi chú căn cứ, gắn `[verify-legal]` và có test khóa. **Đổi hoặc xóa** khóa đã có thì cần PM/BA SaaS đồng ý và phát hành phiên bản pack mới. Không sửa phiên bản đã phát hành.

**Lý do.** Thêm khóa không ảnh hưởng tenant đang chạy. Đổi giá trị thì phải theo vòng đời phiên bản pack của LPS.

**Việc DEV.** Không. Session chính kiểm tra khi merge.

### ATT-P2C-04 – Kiểm thử với thiết bị thật (Hikvision ISAPI, ZKTeco ADMS)

**Quyết định.**
1. Giữ TA-P2-03, áp dụng cho cả Hikvision: connector trực tuyến của từng hãng **chỉ bật cho khách** sau khi thử với máy thật của khách pilot đạt. "Đạt" nghĩa là nhận đủ punch, không trùng, đúng giờ VN, và đúng ánh xạ mã chấm công.
2. Cho tới lúc đó, khách dùng import file và mẫu cột (US-ATT-017).
3. Tên trường hiện lấy theo tài liệu công khai, vẫn gắn `[high-uncertainty]`.

**Việc DEV.** Không trong P2C. Khi có máy, QA và Dev T&A sửa adapter theo kết quả thử.

**Người xác nhận.** `[vendor]`: khách pilot và nhà cung cấp thiết bị (máy hoặc tài liệu SDK). QA ký biên bản thử.

### ATT-P2C-05 – Xác thực agent tại chỗ và thời hạn khóa

**Câu hỏi.** Giữ khóa riêng từng thiết bị hay chuyển sang API client SaaS? Khóa mặc định hết hạn sau bao lâu?

**Quyết định.**
1. **Giữ khóa riêng từng thiết bị** cho P2: token chỉ hiện một lần, lưu dạng hash, tối đa 5 khóa/máy, thu hồi phải có lý do, có audit.
2. Khi SaaS có API client (OAuth client credentials), làm một story riêng để chuyển sang. Lúc chuyển, khóa thiết bị cũ vẫn chạy song song tới khi hết hạn. Không làm trong P2C.
3. **Thời hạn khóa:**
   - Khi cấp không truyền `expiresAt`: hết hạn sau **12 tháng**.
   - `expiresAt` tối đa 24 tháng từ lúc cấp, và phải ở tương lai.
   - **Không cho khóa vĩnh viễn** (`expiresAt` null).
4. Danh sách khóa hiển thị trạng thái "sắp hết hạn" khi còn ≤ 30 ngày. Muốn xoay khóa thì cấp khóa mới trước, rồi thu hồi khóa cũ (giới hạn 5 khóa cho phép làm vậy).

**Lý do.** NFR-ATT-010 cần xác thực thiết bị thu hồi được. Khóa không hết hạn là rủi ro khi bị lộ ở máy tại chỗ của khách.

**Việc DEV (T&A, S).**
- `AgentCredentialService.issue`: mặc định +365 ngày; trả 422 `invalid-expiry` khi quá 730 ngày hoặc ở quá khứ.
- Khóa cũ có `expires_at` null: **không** migrate tự động. Hiện cảnh báo "không có hạn" trên FE để quản trị viên xoay khóa.
- FE: giá trị mặc định ở form và nhãn "sắp hết hạn" / "không có hạn".
- Test: mặc định 365 ngày; 731 ngày → 422.

### ATT-P2C-06 – NFR-ATT-002 (xử lý đêm ≤ 30 phút) ở 10k nhân viên

**Quyết định.**
1. Đo ở 10k NV là **điều kiện go-live**, nằm cùng danh sách với PAY-P2-16 và PAY-P2C-04. Ngoại suy từ máy dev không được tính là nghiệm thu.
2. Test perf hiện có (`NightlyReprocessingPerfIT`, `PeriodClosePerfIT`) là kịch bản để chạy trên môi trường perf.

**Việc DEV.** Không trong P2C.

**Người xác nhận.** `[infra]`: DevOps cung cấp môi trường perf (Postgres riêng, pool theo cấu hình production). Dev T&A chạy và báo cáo kết quả.

### ATT-P2C-07 – T&A phản ứng `core.ReorgRetroActivated` ở mức đơn vị (Core câu 8)

**Câu hỏi.** Việc tính lại theo từng nhân viên đã chạy qua `people.AssignmentChanged` (retro) và `TimesheetTriggers`. T&A có cần thêm consumer ở mức đơn vị không?

**Quyết định.**
1. **Không** tính lại từ sự kiện này. Tính lại theo người vẫn chỉ qua `people.AssignmentChanged`, để không tính hai lần.
2. **Có** một consumer nhẹ để kiểm tra cấu hình:
   - Với mỗi đơn vị trong `affectedOrgUnitIds` còn hiệu lực trong khoảng `affectedFrom..affectedThrough`, kiểm tra đơn vị có phân công **chính sách chấm công** và **lịch làm việc** hiệu lực, trực tiếp hoặc theo cách giải quyết hiện có (kế thừa đơn vị cha / mặc định pháp nhân).
   - Đơn vị nào bị rơi về mặc định trong khi đơn vị cũ có phân công riêng thì gửi **thông báo** (notification centre) cho người có `att.period.close` của pháp nhân. Nội dung: mã gói tái cơ cấu, đơn vị, khoảng ngày.
3. **Không** tự sao chép cấu hình từ đơn vị cũ sang đơn vị mới. Idempotent theo `packageId`.

**Lý do.** Nhân viên chuyển sang đơn vị mới hồi tố có thể bị tính theo chính sách mặc định (OT, nghỉ phép) mà không ai biết. Cảnh báo đủ an toàn. Tự sao chép cấu hình là quyết định nghiệp vụ của khách.

**Việc DEV (T&A, S).** Listener `core.ReorgRetroActivated` trong T&A (T&A đã phụ thuộc `core.api`), kiểm tra như trên, gửi thông báo, inbox idempotent. Test: gói tái cơ cấu chuyển nhân viên sang đơn vị không có chính sách → có thông báo; gửi lại sự kiện → không thông báo lần hai.

### ATT-P2C-08 – `BusinessTripFeed` (IN-16, `att.BusinessTripApproved`)

**Hiện trạng.**
- T&A đã phát `att.BusinessTripApproved` (APPROVED / CANCELLED, có `retro`, `projectCode`) trong `TripService`.
- People đã có cổng `BusinessTripFeed` và projection `hr.expense_business_trip`, nhưng chưa có gì nối hai đầu.
- People không được phụ thuộc T&A (T&A ở phía sau People).

**Quyết định.**
1. **Làm ngay.** Adapter đặt trong `app` ở gói `vn.yourhrm.integration`, như `RecruitmentHireHandoffSource`. Adapter nhận `att.BusinessTripApproved` và gọi `BusinessTripFeed.businessTripChanged`.
2. Ánh xạ: trường cùng tên; `status` giữ nguyên (APPROVED / CANCELLED). Bỏ `durationDays`, `projectCode`, `retro`, vì People tự tính công tác phí theo ngày và nửa ngày.
3. Idempotent theo id sự kiện outbox của T&A (`hr.inbox_message`).
4. Chuyến công tác bị sửa: T&A phát CANCELLED cho bản cũ rồi APPROVED cho bản mới, hoặc APPROVED lại cùng `tripId`; projection ghi đè theo `tripId`.

**Lý do.** Cả hai phía đã sẵn sàng; chỉ thiếu phần nối. BR-PPL-113 cần dữ liệu này để điền sẵn và kiểm tra đề nghị thanh toán công tác.

**Việc DEV (App + People, S).**
- Adapter và listener.
- Xóa marker `PPL-INTEGRATE` trong `BusinessTripFeed`.
- Test tích hợp: duyệt chuyến công tác ở T&A → có dòng `hr.expense_business_trip`; hủy → trạng thái CANCELLED; gửi trùng → không ghi lần hai.
- `ModularityTest` phải xanh.

### ATT-P2C-09 – `TrainingAttendanceRecorded` (OUT-31) và các mục "còn dở" của Dev3

**Quyết định.**
1. **OUT-31 `TrainingAttendanceRecorded`:**
   - Không làm trong P2C. BRD People ghi là "không bắt buộc", BR-PPL-103 là P3.
   - Trong P2, giờ đào tạo trong giờ làm việc được ghi ở T&A bằng yêu cầu công tác (BR-ATT-070, mục đích "đào tạo") hoặc yêu cầu điều chỉnh bảng công.
   - Đổi marker ở `TrainingService` thành ghi chú dẫn quyết định này (backlog P3 `ATT-BL-TRAINING-ATTENDANCE`).
2. **`CaptureRecomputeQueue` in-memory:** chấp nhận cho P2 vì job đêm vẫn tính lại các ngày bị mất khi restart. Backlog `ATT-BL-DURABLE-RECOMPUTE` (bảng hàng đợi bền) trước khi bật connector trực tuyến cho khách lớn.
3. **Đẩy file đã chuyển đổi sang Core import tự động:** backlog, chờ Core có API tạo job import từ module khác. P2 giữ thao tác tải về rồi import.

**Việc DEV.** Không. Việc đổi marker gộp vào việc dọn marker của People (xem bảng Việc cho DEV).

---

## B. Payroll

### PAY-P2C-01 – Truy thu BHXH phần người lao động qua lương (BR-PAY-049)

**Câu hỏi.** Có tự khấu trừ khoản truy thu ở kỳ lương sau không, hay giữ ghi tay?

**Quyết định.**
1. **Tự thu hồi.** BRD viết "thu hồi trong các run tiếp theo". Mỗi khoản `pay.employee_debt` OPEN của employment là một khoản khấu trừ loại **STATUTORY** trong `DeductionStep`.
2. **Thứ tự:**
   - Sau BHXH bắt buộc và TNCN của kỳ.
   - Trước các lệnh khấu trừ khác theo thứ tự mặc định (statutory → court → damage → advance → loan → other).
   - Các khoản truy thu cũ thu trước.
3. Không làm âm lương thực lĩnh; phần chưa thu hết để sang kỳ sau. Không có trần % riêng.
4. **Thành phần hệ thống mới** `SI_ARREARS_RECOVERY`, tự tạo như `ADVANCE_PAY` (PAY-P2-27). Đây là khoản khấu trừ sau thuế, cờ TNCN/BHXH **tắt và khóa**. Phần BHXH của người lao động đã được trừ khi tính TNCN ở tháng phát sinh, nên không trừ lần hai.
5. **Ghi nhận thu hồi:**
   - Theo cùng cơ chế recovery của lệnh khấu trừ hiện có. Khi kỳ được ghi nhận như các recovery khác, gọi `SiDebtService.recover(debtId, amount, runId)`.
   - Kỳ bị đảo ngược thì mở lại số đã thu, theo cách làm với khoản vay và khấu trừ (PAY-P2-11).
6. **Tắt được theo pháp nhân:** cài đặt Payroll `si_arrears.auto_recover`, mặc định `true`. Khi tắt thì vẫn thu tay hoặc miễn như hiện nay.
7. Kỳ quyết toán nghỉ việc thu phần còn lại trong giới hạn lương thực lĩnh. Phần còn thiếu giữ OPEN để thu tay.

**Lý do.**
- BRD yêu cầu thu hồi qua lương.
- Khấu trừ phần BHXH của người lao động từ tiền lương là nghĩa vụ của người sử dụng lao động theo Luật BHXH.
- Xếp STATUTORY đứng đầu đúng thứ tự ưu tiên đã chốt.

`[verify-legal]`: căn cứ khấu trừ truy thu nhiều tháng trong một kỳ, và việc không cần người lao động đồng ý.

**Việc DEV (Payroll, M).**
- `CalcInputAssembler` đưa khoản truy thu OPEN vào `deductions()`.
- Thành phần hệ thống và seed.
- Cài đặt pháp nhân.
- Ghi recovery khi kỳ được ghi nhận; hoàn lại khi đảo ngược.
- Xóa marker `PAY-INTEGRATE` trong `SiDebtService`.
- Test IT: một khoản truy thu được thu đủ hoặc một phần qua hai kỳ; đảo ngược kỳ; tắt cài đặt.
- **Golden không đổi**, vì kịch bản golden không có khoản truy thu.

**Người xác nhận.** Tư vấn pháp lý `[verify-legal]`.

### PAY-P2C-02 – Hạn lưu trữ khi xóa theo DSR

**Quyết định.**
1. Giữ cách làm của Dev4:
   - Hồ sơ lương, thuế, BHXH và kế toán → `RETAINED_LEGAL` đến hạn muộn nhất theo tham số `RETENTION.*`.
   - Giá trị tạm: tối thiểu **10 năm** cho chứng từ kế toán dùng để ghi sổ (Luật Kế toán 2015 Điều 41). Hồ sơ BHXH tính từ ngày nghỉ việc theo tham số.
2. Hợp đồng còn hiệu lực hoặc thiếu tham số → hạn = null, nghĩa là **giữ**, không xóa, kèm lý do. Không có mặc định nào dẫn đến xóa sớm.
3. Mật khẩu phiếu lương xóa ngay (đã làm).

**Lý do.** Xóa nhầm hồ sơ phải lưu là vi phạm không sửa được. Giữ lâu hơn khi thiếu tham số là lựa chọn an toàn theo NĐ 13/2023 (có căn cứ lưu theo luật khác).

**Việc DEV.** Không.

**Người xác nhận.** Pháp chế / DPO xác nhận số năm từng nhóm `[verify-legal]`. Nhà vận hành cập nhật legal pack.

### PAY-P2C-03 – Mẫu file ngân hàng (BR-PAY-110, Q15)

**Quyết định.**
1. Giữ PAY-P2-29: CSV chung và engine mẫu cấu hình được. **Không tự dựng** định dạng của ngân hàng.
2. Khi có file mẫu ngân hàng đã chấp nhận, seed mẫu bằng migration.
3. API cho nhà vận hành phát hành mẫu dùng chung: backlog `PAY-BL-GLOBAL-BANK-TEMPLATE`, chỉ làm khi có từ hai ngân hàng trở lên.

**Việc DEV.** Không trong P2C.

**Người xác nhận.** `[vendor]`: khách pilot chọn ngân hàng và cung cấp file mẫu cùng xác nhận của ngân hàng.

### PAY-P2C-04 – NFR-PAY-001 (10k NV ≤ 15 phút) và mức song song

**Quyết định.**
1. Đo 10k NV trên môi trường perf là **điều kiện go-live**, cùng danh sách với PAY-P2-16.
2. Lệnh chạy theo Dev4 §2: `-Dperf.payParallelism=4`, pool Payroll ≥ 10.
3. Mặc định trong code giữ `yhrm.payroll.calc.parallelism = 1`. Cấu hình production đặt 4 **chỉ sau** khi lần đo đạt và hash kết quả trùng với chạy tuần tự (`ParallelCalculationIT`).
4. Chấp nhận khóa cấu hình mới trong `application.yml`.

**Việc DEV.** Không trong P2C.

**Người xác nhận.** `[infra]`: DevOps cung cấp môi trường perf. Dev Payroll chạy đo.

### PAY-P2C-05 – Payroll phản ứng `core.ReorgRetroActivated` ở mức đơn vị (Core câu 8)

**Quyết định.** **Không thêm consumer.**
- Nhóm trả lương, trung tâm chi phí và phân bổ GL đều theo từng employment. Các giá trị này đã được tính lại qua `people.AssignmentChanged` (retro) → `PayGroupAssignmentListener`, và chỉ cập nhật khi kỳ chưa khóa.
- Gói tái cơ cấu vượt kỳ lương đã khóa đã bị Core từ chối (`reorg-period-locked`).
- Core đã thông báo người có `pay.run.update`; C&B tự chạy lại kỳ đang mở nếu cần.
- Không có cấu hình Payroll nào gắn theo đơn vị cần kiểm tra như T&A.

**Việc DEV.** Không.

### PAY-P2C-06 – Xác nhận thu nhập (IN-20, `IncomeConfirmationSource`)

**Quyết định.** **Làm.**
1. **Vị trí SPI:** chuyển `IncomeConfirmationSource` từ `people.internal.application.documents` sang **`vn.yourhrm.people.api`**, giữ nguyên chữ ký. Payroll cài đặt SPI này, giống cách đang cài đặt `CompensationCatalogue`.
2. **Quy tắc số liệu:**
   - Chỉ tính kỳ lương của **employment đó** ở trạng thái PAID hoặc CLOSED. Mọi loại kỳ đều tính: REGULAR, BONUS, truy lĩnh, quyết toán. Kỳ đảo ngược cũng tính, với số âm, nên kỳ gốc và kỳ đảo ngược tự triệt tiêu.
   - Gộp theo **tháng của ngày chi trả**.
   - `gross` = tổng các dòng thu nhập (EARNING) trước BHXH và TNCN. `net` = lương thực lĩnh. `currency` = VND.
   - Không có kỳ nào trong tháng → không trả dòng cho tháng đó.
3. Không tính người nhận vãng lai. Không trả dữ liệu chi tiết theo thành phần, chỉ hai tổng (tối thiểu hóa dữ liệu).
4. Đọc trong giao dịch chỉ đọc của Payroll. Quyền và phạm vi do People kiểm tra trước khi gọi, như hiện nay.

**Lý do.** BR-PPL-132 cần số đã trả. Chỉ Payroll có số này. Theo ngày chi trả thì khớp với chứng từ TNCN.

**Việc DEV (People S + Payroll S).**
- People: chuyển interface vào `api`, cập nhật `LetterService`, xóa marker.
- Payroll: bean cài đặt, có cờ `yhrm.payroll.people-income.enabled`, mặc định bật.
- Test IT: hai kỳ đã trả và một kỳ đảo ngược → số đúng; kỳ chưa PAID không tính.
- Golden không đổi.

### PAY-P2C-07 – Kiểm tra mã thành phần lương trong cấu hình chi phí (IN-17)

**Quyết định.** **Làm.**
1. Thêm vào `people.api.CompensationCatalogue` phương thức `default boolean isReimbursementComponent(String componentCode, LocalDate asOf)`. Mặc định trả `true` (bản `NONE` vẫn chấp nhận mọi mã).
2. Payroll cài đặt: `true` khi mã là thành phần **đang hoạt động** tại `asOf`, loại **thu nhập (EARNING)**, không phải thành phần hệ thống khóa (ví dụ `ADVANCE_PAY`, `SI_ARREARS_RECOVERY`).
3. `ExpenseConfigService`: loại chi phí có `reimbursementRoute = PAYROLL` mà mã không hợp lệ → 422 `unknown-pay-component`. Kiểm tra với `asOf` = hôm nay.
4. **Không** đối chiếu cờ "chịu thuế" của loại chi phí với cờ TNCN của thành phần. Khi tính lương, cờ của thành phần Payroll là nguồn đúng.

**Lý do.** Mã sai chỉ bị phát hiện khi chạy lương. Kiểm tra lúc cấu hình rẻ và an toàn.

**Việc DEV (People S + Payroll S).** Method trong SPI, cài đặt ở Payroll, kiểm tra ở People, xóa marker. Test: mã DEDUCTION hoặc không tồn tại → 422; mã EARNING đang hoạt động → được.

### PAY-P2C-08 – Hoàn trả cam kết đào tạo vào quyết toán

**Hiện trạng.**
- Payroll đã nhận `people.TrainingRefundRequested` / `TrainingRefundCancelled` (`PeopleEventListener`, `PeopleEventIntakeService`).
- Nhận yêu cầu → mở lệnh khấu trừ OTHER từ tháng nghỉ việc; kỳ quyết toán thu hồi.
- Nhận hủy → hủy lệnh nếu chưa thu được gì.
- Marker ở People `TrainingBondService` đã cũ.

**Quyết định.**
- Không thay đổi hành vi.
- Xóa marker `PPL-INTEGRATE` ở `TrainingBondService`, thay bằng ghi chú dẫn IF-PAY-C-08.
- Việc thu hồi chi phí đào tạo từ tiền lương quyết toán (Điều 62 BLLĐ) gắn `[verify-legal]`. Không áp trần 30 %. Không thu được hết thì phần còn lại để C&B xử lý tay.

**Việc DEV (People, XS).** Chỉ sửa ghi chú.

**Người xác nhận.** Tư vấn pháp lý: việc khấu trừ chi phí đào tạo vào tiền lương quyết toán `[verify-legal]`.

### PAY-P2C-09 – Khấu trừ trách nhiệm vật chất (`people.MaterialLiabilityDecided`, BR-PPL-083)

**Quyết định.** **Làm.**
1. **Nhận APPROVED:** Payroll nhận sự kiện qua `PeopleEventListener` / `PeopleEventIntakeService`. Mở **lệnh khấu trừ `DAMAGE_COMPENSATION`**:
   - nguồn `people.MaterialLiabilityDecided` (thêm vào `DeductionOrderService.SOURCES`), tham chiếu `liabilityId` + `decisionNo`;
   - mỗi kỳ `monthlyAmount`;
   - tổng `compensationAmount`;
   - từ `firstPayMonth`;
   - thành phần khấu trừ mặc định của loại DAMAGE.
2. **Trần:** dùng trần chung của `DeductionStep`, `DEDUCTION.DAMAGE_COMPENSATION.CAP_PCT`. Giá trị tạm là 30 % lương thực trả sau BHXH và TNCN (Điều 102 khoản 3, Điều 129 BLLĐ) `[verify-legal]`. Phần vượt trần để sang kỳ sau.
3. **Nhận CANCELLED:**
   - chưa thu được gì → hủy lệnh;
   - đã thu một phần → kết thúc lệnh (không thu tiếp) và ghi intake NEEDS_REVIEW để C&B quyết định hoàn trả.
4. **Tiền tệ:** `currencyCode` khác VND → ghi intake NEEDS_REVIEW, không tự mở lệnh (như khoản People ngoại tệ đã chốt).
5. **Nghỉ việc:** kỳ quyết toán thu theo cùng trần. Còn dư thì lệnh giữ số dư; kỳ ghi ngoại lệ WARN (thêm mã nếu chưa có) để C&B xử lý tay.
6. Idempotent theo id sự kiện, giống các intake khác.

**Lý do.**
- BR-PAY-077 và OUT-26 yêu cầu đưa khoản bồi thường vào lương.
- `DeductionStep` đã có loại DAMAGE và trần; chỉ thiếu phần nhận sự kiện.
- Chọn mở lệnh thay vì ghi tay để không sót.

**Việc DEV (Payroll, S).**
- Listener + intake.
- Thêm nguồn vào `SOURCES`.
- Sửa ghi chú trong `MaterialLiabilityDecided` (People) để bỏ chữ `PPL-INTEGRATE`.
- Test IT: duyệt → lệnh đúng số tiền và tháng; trần 30 % được áp; hủy trước khi thu → hủy lệnh; hủy sau khi thu → NEEDS_REVIEW.
- Golden không đổi.

**Người xác nhận.** Tư vấn pháp lý: mức trần `[verify-legal]`.

### PAY-P2C-10 – Giới hạn 2 tài khoản lương phải chặn ở People (PAY-P2-25)

**Quyết định.** **Làm ở People.**
1. Khi tạo tài khoản, duyệt yêu cầu đổi tài khoản từ ESS, hoặc sửa ngày hiệu lực: nếu tại **bất kỳ ngày nào** trong khoảng hiệu lực người đó có hơn **2** tài khoản ACTIVE → 422 `too-many-salary-accounts`.
2. Tiền mặt không tính là tài khoản. Khi duyệt yêu cầu ESS, kiểm tra lại lúc duyệt chứ không chỉ lúc gửi.
3. Payroll **giữ** kiểm tra BLOCK `BANK_ACCOUNTS_ABOVE_LIMIT` làm lưới an toàn cho dữ liệu cũ hoặc dữ liệu import. Đổi marker `PAY-INTEGRATE` trong `RunChecks` thành ghi chú dẫn quyết định này.
4. Không migrate dữ liệu cũ. Người đang có > 2 tài khoản sẽ bị Payroll chặn và HR sửa tay.

**Lý do.** Chặn lúc nhập rẻ hơn chặn lúc chạy lương. Giữ lưới an toàn cho dữ liệu không đi qua API.

**Việc DEV (People S, Payroll XS).** Kiểm tra trong `BankAccountService` (gồm luồng duyệt). Test: tài khoản thứ 3 chồng ngày → 422; tài khoản thứ 3 bắt đầu sau khi một tài khoản kết thúc → được.

### PAY-P2C-11 – Giờ dự án nguồn T&A (IF-PAY-C-26)

**Quyết định.**
- **Không làm trong P2.**
  - BRD T&A ghi theo dõi thời gian theo dự án là ngoài phạm vi, có thể P3.
  - BRD Payroll Q10 và BR-PAY-114 là mức S.
- Giữ PAY-P2-07 / PAY-P2-32: giờ dự án nhập tay hoặc import Excel.
- `projectCode` trên chuyến công tác của T&A **không** được dùng làm giờ dự án.
- Đổi marker `PAY-INTEGRATE` ở `ProjectHoursImport` và `CostAllocationService` thành ghi chú dẫn quyết định này. Backlog P3: `ATT-BL-PROJECT-TIME` (T&A) và nguồn ATT ở Payroll.

**Việc DEV (Payroll, XS).** Chỉ sửa ghi chú.

### PAY-P2C-12 – Core seed quy tắc SoD `PAY_PIT_ISSUE_SIGN` (PAY-P2-23)

**Quyết định.** **Làm ở Core.**
1. Seed **quy tắc SoD hệ thống** (`is_system = true`) cho mọi tenant, gồm tenant mới khi provisioning và tenant hiện có qua migration hoặc job idempotent:
   - code `PAY_PIT_ISSUE_SIGN`
   - loại SAME_ACTOR
   - A = `pay.pit.declaration`, B = `pay.pit_sign.execute`
   - process `pay.PIT_CERTIFICATE`
   - mức **WARN**, trạng thái ACTIVE
2. Tenant được nâng lên BLOCK hoặc đặt INACTIVE. Không được xóa (Core đã chặn xóa quy tắc hệ thống).
3. Payroll giữ hành vi hiện tại: không có quy tắc thì WARN. Xóa marker ở `PitSignService` sau khi Core seed xong.
4. Tenant đã tự tạo quy tắc cùng cặp quyền thì không seed trùng.

**Lý do.** PAY-P2-23 đã chốt WARN mặc định, tenant nâng lên chặn được. Seed giúp tenant thấy và chỉnh quy tắc ở màn SoD của Core.

**Việc DEV (Core S, Payroll XS).** Seed và test: tenant mới có quy tắc WARN; nâng lên BLOCK thì `PitSignIT` bị chặn ký khi người phát hành tự ký.

### PAY-P2C-13 – Cổng GDT/T-VAN và ký số chứng từ TNCN

**Quyết định.**
- Giữ PAY-P2-21: port + adapter giả; production **tắt** ký và gửi thật cho tới khi có adapter thật.
- Ký và gửi hàng loạt (Dev4) chỉ chạy trên adapter giả ở môi trường test.

**Việc DEV.** Không.

**Người xác nhận.** `[vendor]`: PM/sponsor chọn nhà cung cấp T-VAN và chữ ký số tổ chức cùng pháp chế. SaaS dựng connector hub.

---

## Việc cho DEV

| # | Module | Việc | Quyết định | Cỡ |
|---|---|---|---|---|
| 1 | Payroll | Tự thu hồi truy thu BHXH: khoản khấu trừ STATUTORY từ `openArrears`, thành phần `SI_ARREARS_RECOVERY`, cài đặt `si_arrears.auto_recover`, ghi và hoàn recovery, test | PAY-P2C-01 | M |
| 2 | Payroll | Nhận `people.MaterialLiabilityDecided` → lệnh `DAMAGE_COMPENSATION` (nguồn mới, trần, hủy, ngoại tệ NEEDS_REVIEW, WARN khi quyết toán còn dư), test | PAY-P2C-09 | S |
| 3 | People + Payroll | Chuyển `IncomeConfirmationSource` vào `people.api`; Payroll cài đặt theo kỳ PAID/CLOSED, tháng chi trả, gross/net | PAY-P2C-06 | S + S |
| 4 | People + Payroll | `CompensationCatalogue.isReimbursementComponent`; Payroll cài đặt; `ExpenseConfigService` trả 422 `unknown-pay-component` | PAY-P2C-07 | S + S |
| 5 | People | Chặn > 2 tài khoản lương ACTIVE chồng ngày (tạo, duyệt ESS, sửa ngày) → 422 `too-many-salary-accounts` | PAY-P2C-10 | S |
| 6 | Core | Seed quy tắc SoD hệ thống `PAY_PIT_ISSUE_SIGN` (WARN) cho tenant mới và tenant hiện có | PAY-P2C-12 | S |
| 7 | App (integration) + People | Adapter `att.BusinessTripApproved` → `BusinessTripFeed`, test tích hợp, `ModularityTest` | ATT-P2C-08 | S |
| 8 | T&A | Thời hạn khóa agent: mặc định 12 tháng, tối đa 24, không vĩnh viễn; FE nhãn sắp hết hạn / không có hạn | ATT-P2C-05 | S |
| 9 | T&A | Listener `core.ReorgRetroActivated`: kiểm tra chính sách/lịch của đơn vị bị ảnh hưởng, thông báo, idempotent | ATT-P2C-07 | S |
| 10 | People + Payroll | Dọn marker thành ghi chú dẫn quyết định: `TrainingBondService` (PAY-P2C-08), `TrainingService` (ATT-P2C-09), `MaterialLiabilityDecided`; Payroll `RunChecks` (PAY-P2C-10), `ProjectHoursImport` / `CostAllocationService` (PAY-P2C-11), `PitSignService` (sau việc 6) | nhiều | XS |

Thứ tự đề xuất: 6 trước 10 (phần `PitSignService`). 3 và 4 cùng đụng `people.api`, nên một dev làm hoặc merge People trước Payroll. Mọi việc Payroll phải chạy `:modules:payroll:test` (Golden*) với file golden không đổi.

## Còn chờ bên ngoài

| Mục | Chờ gì | Ai xác nhận | Quyết định |
|---|---|---|---|
| Ngày lễ 2027–2030, ngày lễ mới (Q8) | Thông báo chính thức hằng năm, danh sách ngày lễ mới | Tư vấn pháp lý; nhà vận hành phát hành pack `[verify-legal]` | ATT-P2C-01 |
| 6 khóa pháp lý T&A | Xác nhận giá trị | Tư vấn pháp lý `[verify-legal]` | ATT-P2C-02 |
| Connector Hikvision / ZKTeco | Thử máy thật / tài liệu SDK | Khách pilot, nhà cung cấp thiết bị, QA `[vendor]` | ATT-P2C-04 |
| API client SaaS cho agent | SaaS cung cấp OAuth client credentials | PM/BA SaaS | ATT-P2C-05 |
| NFR-ATT-002, NFR-PAY-001 ở 10k NV | Môi trường perf | DevOps `[infra]` | ATT-P2C-06, PAY-P2C-04 |
| Căn cứ khấu trừ truy thu BHXH | Xác nhận pháp lý | Tư vấn pháp lý `[verify-legal]` | PAY-P2C-01 |
| Số năm lưu trữ `RETENTION.*` | Xác nhận theo nhóm hồ sơ | Pháp chế / DPO `[verify-legal]` | PAY-P2C-02 |
| Mẫu file ngân hàng | File mẫu ngân hàng pilot | Khách pilot / ngân hàng `[vendor]` | PAY-P2C-03 |
| Khấu trừ chi phí đào tạo, trần bồi thường vật chất 30 % | Xác nhận pháp lý | Tư vấn pháp lý `[verify-legal]` | PAY-P2C-08, PAY-P2C-09 |
| T-VAN / GDT, chữ ký số tổ chức | Chọn nhà cung cấp | PM/sponsor + pháp chế `[vendor]` | PAY-P2C-13 |
