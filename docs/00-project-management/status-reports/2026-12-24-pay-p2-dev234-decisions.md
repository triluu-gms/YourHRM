# Payroll Phase 2 – Dev2, Dev3, Dev4: quyết định PO/PM cho các điểm "Cần PM/BA chốt"

Ngày: 2026-12-24. Nhánh nền: `pay/p2`. Người chốt: PO/PM (Claude, theo ủy quyền của người dùng).
Đầu vào: mục "Cần PM/BA chốt" trong báo cáo [Dev2](2026-12-23-pay-p2-dev2.md) (`8b418916`, 7 câu), [Dev3](2026-12-23-pay-p2-dev3.md) (`d4374cb6`, 7 câu), [Dev4](2026-12-23-pay-p2-dev4.md) (`e66bbd9d`, 6 câu), trên nhánh của từng dev.
Nguồn đối chiếu: BRD [04-payroll.md](../../01-requirements/brd/modules/04-payroll.md) (BR-PAY-048/059/063/064/070/077/079/090/091/111/112, NFR-PAY-012/013), [mvp-scope.md](../../01-requirements/brd/mvp-scope.md) §9.4/§11 (R2-14, R3-02), [decision-log.md](../decision-log.md) §15 (TNCN), §17 (CORE-P2 SoD), quyết định Dev1 [PAY-P2-01..09](2026-12-24-pay-p2-dev1-decisions.md).
Mã quyết định: PAY-P2-10..29, ghi vào decision-log §18.

Trạng thái: **Giữ** = code đúng, không sửa. **Cần code** = dev sửa/làm thêm (ghi rõ dev). **Lúc tích hợp** = làm khi merge vào `pay/p2` vì chạm phần của dev khác. **Chờ ngoài** = chờ pháp lý, hạ tầng, nhà cung cấp hoặc module khác.

## Tóm tắt

| Dev | Câu | Giữ | Cần code | Lúc tích hợp | Chờ ngoài |
|---|---|---|---|---|---|
| Dev2 | PAY-P2-10..16 | 13, 14, 15 | 11, 12 | 10 | 16 |
| Dev3 | PAY-P2-17..23 | 17 | 18, 19, 20, 22, 23 | — | 21 |
| Dev4 | PAY-P2-24..29 | 26 | 25, 27, 28 | — | 24, 29 |

Quy tắc chung cho vòng sửa: không đổi kết quả golden; tính năng mới vẫn mặc định tắt hoặc chỉ có hiệu lực khi được cấu hình; mỗi dev làm trên nhánh của mình, migration trong dải của mình.

## Dev2: kỳ lương & kiểm soát

| # | Mã | Câu hỏi | Quyết định | Lý do | Việc dev |
|---|---|---|---|---|---|
| D2-1 | PAY-P2-10 | Đảo ngược – TNCN: kỳ gốc REVERSED rơi khỏi lũy kế/tờ khai (không có dòng âm). Chấp nhận, hay dòng âm riêng? | **Đổi: ghi dòng `pit_withholding` âm trong tháng của kỳ đảo ngược.** Kỳ gốc giữ nguyên trong lũy kế và tờ khai đã nộp; tờ khai của tháng có kỳ đảo ngược phản ánh số âm (và kỳ chạy lại, nếu có, phản ánh số dương). Không sinh tờ khai bổ sung cho tháng gốc chỉ vì đảo ngược. | BR-PAY-079 yêu cầu "không xóa", audit đầy đủ. Cho kỳ gốc rơi khỏi lũy kế là sửa ngầm số đã kê khai. Cách dòng âm theo đúng nguyên tắc P1 "tính thuế vào tháng chi trả" và không cần tờ khai bổ sung. | Lúc tích hợp (Dev2 + Dev3): thêm REVERSED vào `PitStore.FROZEN` (hoặc tương đương) để kỳ gốc vẫn được tính, kỳ đảo ngược ghi dòng âm; test lũy kế và 05/KK. |
| D2-2 | PAY-P2-11 | Truy lĩnh đã trả bởi kỳ gốc giữ PAID. Có mở lại không? | **Đổi: mở lại** các mục truy lĩnh mà kỳ gốc đã trả về trạng thái chờ trả (có audit, liên kết tới kỳ đảo ngược), để kỳ chạy lại hoặc kỳ thường kế tiếp trả tiếp. | Đảo ngược nghĩa là khoản chi không còn hiệu lực (ví dụ chi sai ngân hàng). Giữ PAID thì người lao động mất tiền truy lĩnh. | Dev2: mở lại mục truy lĩnh khi kỳ đảo ngược được duyệt; test kỳ chạy lại nhận lại khoản truy lĩnh đúng một lần. |
| D2-3 | PAY-P2-12 | Kỳ đảo ngược ở APPROVED, phiếu lương âm tự phát hành. Tự chuyển PAID hay chặn phiếu lương? | **Đổi: kỳ đảo ngược tự chuyển APPROVED → PAID khi duyệt** (không tạo file ngân hàng) **và không phát hành phiếu lương lên ESS.** Phiếu lương của kỳ gốc được đánh dấu "đã đảo ngược" trên ESS; HR vẫn xem được kết quả kỳ đảo ngược. | Kỳ đảo ngược không có dòng tiền chi ra, để ở APPROVED sẽ chặn đóng kỳ. Phiếu lương âm làm người lao động hiểu nhầm; nhãn trên phiếu gốc đủ minh bạch. | Dev2: chuyển trạng thái, chặn phát hành phiếu lương cho loại kỳ đảo ngược, nhãn trên phiếu gốc (VI/EN); test. |
| D2-4 | PAY-P2-13 | Không cho đảo FINAL_SETTLEMENT – xác nhận. | **Đồng ý, giữ.** Sai trong quyết toán sửa bằng kỳ điều chỉnh (CORRECTION/OFFCYCLE) của luồng quyết toán. | Quyết toán gắn với chấm dứt HĐ, trợ cấp và chốt sổ BHXH; đảo cả kỳ dễ làm sai các nghĩa vụ đó. | — |
| D2-5 | PAY-P2-14 | Thưởng: danh sách nhập thành đầu vào kỳ BONUS, không tự tạo kỳ BONUS; thâm niên theo employment hiện tại. | **Đồng ý, giữ cả hai.** Cộng dồn thâm niên qua lần tái tuyển dụng để sau P2 (khi có yêu cầu thật). | C&B cần xem lại danh sách trước khi chạy kỳ; tự tạo kỳ dễ chạy nhầm. Thâm niên theo employment hiện tại là cách hiểu phổ biến của quy chế thưởng. | — |
| D2-6 | PAY-P2-15 | Tháng 13 trong quyết toán tính theo tỷ lệ; người đã nhận tháng 13 trả trước không bị thu hồi – xác nhận. | **Đồng ý, giữ: không thu hồi.** | Bộ luật Lao động chỉ cho khấu trừ lương trong các trường hợp luật định (bồi thường thiệt hại, tạm ứng…); thưởng đã chi theo quy chế không thuộc diện đó. Muốn thu hồi thì phải có thỏa thuận riêng và nhập thành khấu trừ thủ công. | — |
| D2-7 | PAY-P2-16 | NFR-PAY-013 cần môi trường perf cho 10.000 NV/pháp nhân; chỉ mục tạo không CONCURRENTLY. | **Chấp nhận cả hai cho bây giờ, không chặn merge.** Đưa vào danh sách điều kiện go-live: (a) chạy test tải 10.000 NV/pháp nhân trên môi trường perf; (b) DBA review migration chỉ mục trước khi chạy trên production có dữ liệu thật, đổi sang `CONCURRENTLY` nếu bảng đã lớn. | Bảng payroll P2 còn nhỏ trước go-live; 500 NV chạy 137,8 s so với ngân sách 300 s cho thấy hướng đúng. | — (chờ hạ tầng/DBA) |

## Dev3: luật định BHXH & thuế TNCN

| # | Mã | Câu hỏi | Quyết định | Lý do | Việc dev |
|---|---|---|---|---|---|
| D3-1 | PAY-P2-17 | BR-PAY-064: BHXH truy đóng của NLĐ vẫn giảm trừ ở tháng chi trả. | **Giữ** `[verify-legal]`. | Khoản BHXH bắt buộc được giảm trừ khi thực đóng/khấu trừ, tức ở tháng chi trả. Chờ tư vấn thuế xác nhận. | — |
| D3-2 | PAY-P2-18 | BR-PAY-064: có tự sinh tờ khai 05/KK bổ sung cho tháng gốc không? | **Đổi: có.** Khi pháp nhân chọn `ORIGIN_MONTH` và tháng gốc đã có tờ khai đã nộp, hệ thống sinh **dữ liệu tờ khai bổ sung** (XML + bảng kê, như tờ khai P1) cho tháng gốc từ `pit_retro_recalc`, trạng thái DRAFT để C&B xem và nộp. Chưa nộp thì cộng vào tờ khai thường của tháng đó. | BRD BR-PAY-064 ghi rõ "tính lại các tháng gốc **kèm tờ khai điều chỉnh**". Thiếu tờ khai thì tùy chọn này không dùng được thật. | Dev3: sinh tờ khai bổ sung (được sửa `pit_declaration` của P1 bằng migration trong dải Dev3, tối thiểu); FE; test. |
| D3-3 | PAY-P2-19 | Thiếu tham số pháp lý của tháng gốc thì lặng lẽ tính theo tháng chi trả. | **Đổi: vẫn tính theo tháng chi trả nhưng ghi ngoại lệ kỳ lương mức WARN** ("thiếu tham số tháng gốc, đã tính theo tháng chi trả"). | Không chặn kỳ lương vì một tham số cũ, nhưng không được im lặng: C&B phải biết số thuế không theo tùy chọn đã cấu hình. | Dev3: ngoại lệ WARN (đăng ký vào close rule của Dev2 nếu đã có, nếu chưa thì `PAY-INTEGRATE`); test. |
| D3-4 | PAY-P2-20 | Quyết toán nhiều employment: bản tính lại của employment cũ (chuyển trong tập đoàn) chưa được cộng. Mở rộng theo person? | **Đổi: cộng theo person** cho các employment trong cùng tenant khi employment được ủy quyền quyết toán thực hiện quyết toán. | Đồng bộ với BR-PAY-063 (thu nhập từ đơn vị cũ cùng tập đoàn); nếu không, người chuyển trong tập đoàn bị quyết toán thiếu. | Dev3: gom `pit_retro_recalc` theo person trong quyết toán; test chuyển pháp nhân giữa năm. |
| D3-5 | PAY-P2-21 | BR-PAY-059: ký bằng chứng thư số tổ chức cần API public của Core/SaaS; chốt nhà cung cấp, định dạng XMLDSig, kênh GDT. | **Giữ hai port + adapter giả; chờ ngoài.** Gửi yêu cầu liên module: Core/SaaS cung cấp API public ký bằng chứng thư số tổ chức (thuộc BR-CORE-103 / BR-SAAS-063), hỗ trợ ký từ xa (remote signing/HSM) trước, USB token sau. Nhà cung cấp, định dạng chữ ký và kênh truyền (trực tiếp hay qua T-VAN) chốt cùng tư vấn pháp lý theo NĐ 70/2025, TT 32/2025 `[verify-legal]`. Trên production, tính năng ký số **tắt** cho tới khi có adapter thật; P1 (dữ liệu + PDF chưa ký, R3-02) vẫn là đường chính. Đưa vào danh sách go-live. | Không thể chọn nhà cung cấp ở tầng dev; port đã tách đúng chỗ. | — (chờ Core/SaaS và pháp lý) |
| D3-6 | PAY-P2-22 | Chứng từ REPLACED không gửi thông báo hủy riêng. | **Đổi (thận trọng): gửi thông báo hủy cho chứng từ bị thay trước, rồi gửi chứng từ thay thế**, khi cổng hỗ trợ CANCEL (đã có trong port). `[verify-legal]`; nếu tư vấn xác nhận cơ quan thuế không cần thì tắt bằng cấu hình. | Gửi thừa một thông báo không gây sai lệch; thiếu thì có thể bị coi là hai chứng từ cùng hiệu lực. | Dev3: thêm bước CANCEL cho bản bị thay, cờ cấu hình; test. |
| D3-7 | PAY-P2-23 | Ký và gửi cần đồng thời `pay.pit_sign.execute` và `pay.pit.declaration`. Có tách vai trò (SoD)? | **Đổi: tách.** Phát hành chứng từ cần `pay.pit.declaration`; ký và gửi chỉ cần `pay.pit_sign.execute` (+ quyền xem chứng từ). Thêm quy tắc SoD mặc định mức **cảnh báo** khi cùng một người phát hành và ký (dùng SoD của Core P2); tenant có thể nâng thành chặn. | Phân tách người lập và người ký là kiểm soát nội bộ thông thường; mức cảnh báo không làm khó tenant nhỏ (giống CORE-P2-01/02 cho tự phê duyệt). | Dev3: sửa kiểm tra quyền, đăng ký SoD rule, FE; test. |

## Dev4: chi trả, khoản vay, sự kiện People

| # | Mã | Câu hỏi | Quyết định | Lý do | Việc dev |
|---|---|---|---|---|---|
| D4-1 | PAY-P2-24 | Thuế TNCN với lãi vay ưu đãi; lãi tham chiếu lấy từ đâu? | **Giữ chỉ tính để tham khảo, không đưa vào thu nhập chịu thuế** cho tới khi tư vấn thuế xác nhận `[verify-legal]`. Lãi tham chiếu, khi cần, lấy từ **tham số LPS** (theo năm), không nhập theo từng khoản vay. | Chưa có căn cứ rõ để đánh thuế; nhập theo khoản vay dễ sai và không nhất quán. | — (chờ tư vấn; khi có kết luận thì thêm tham số LPS và cờ chịu thuế) |
| D4-2 | PAY-P2-25 | BRD ghi "tối đa 2 tài khoản"; People không giới hạn. Giới hạn ở đâu? | **Giới hạn ở People** (hệ thống ghi nhận tài khoản): tối đa 2 tài khoản nhận lương + tiền mặt. **Payroll kiểm tra lại**: nếu People trả về hơn 2 tài khoản thì ghi ngoại lệ kỳ lương mức BLOCK cho nhân viên đó (không tự chọn tài khoản). | Theo BR-PAY-111; dữ liệu tài khoản thuộc People nên chặn ngay lúc nhập. Payroll không đoán tài khoản nào đúng. | Dev4: ngoại lệ BLOCK khi > 2 tài khoản; test. Kiểm tra phần "chi trả cho người nhận vãng lai" của BR-PAY-111 đã có chưa, nếu chưa thì làm hoặc ghi rõ trong báo cáo. People: yêu cầu giới hạn ghi thành `PAY-INTEGRATE`/yêu cầu cho People. |
| D4-3 | PAY-P2-26 | Hạn mức tạm ứng: `EARNED_TO_DATE` chia theo ngày lịch, chưa theo công T&A. | **Giữ cho P2** (mặc định 50 % lương thỏa thuận, `EARNED_TO_DATE` theo ngày lịch). Theo công thực tế của T&A để sau, đánh dấu `PAY-INTEGRATE`. | Hạn mức là mức trần an toàn, không phải số chi trả; ngày lịch đủ cho mục đích này. Công T&A chỉ chốt cuối kỳ. | — |
| D4-4 | PAY-P2-27 | Thành phần `ADVANCE_PAY` cần cờ không chịu TNCN/BHXH; có tự tạo không? | **Có: hệ thống tự tạo thành phần hệ thống `ADVANCE_PAY`** với cờ TNCN/BHXH tắt và **không cho sửa các cờ này**, giống các thành phần hệ thống khác. | Cấu hình sai cờ sẽ đánh thuế/BHXH hai lần (kỳ chính vẫn tính đủ lương). Không nên để người dùng tự cấu hình. | Dev4: seed thành phần hệ thống (idempotent, có trong template VN của Dev1 nếu cần — `PAY-INTEGRATE`), khóa cờ; test. |
| D4-5 | PAY-P2-28 | Trả trước hạn khoản vay có lãi: có tính lại lịch lãi không? | **Đổi: có, với lãi REDUCING** — trả trước một phần thì tính lại lãi các kỳ còn lại trên dư nợ mới (giữ số kỳ, giảm số tiền mỗi kỳ). Lãi FLAT giữ như hiện tại. | Lãi dư nợ giảm dần mà không tính lại sau khi trả trước là thu lãi trên khoản gốc đã trả – không công bằng với người lao động. | Dev4: tính lại lịch khi trả trước một phần, audit lịch cũ/mới; test. |
| D4-6 | PAY-P2-29 | File kết quả ngân hàng: CSV chung; cần mẫu theo từng ngân hàng? | **Giữ CSV chung cho P2.** Mẫu theo từng ngân hàng làm cho các ngân hàng của pilot (Q9) khi có file mẫu thật, cùng cơ chế mẫu với file chi. | Chưa có file mẫu; làm trước dễ sai. | — (chờ file mẫu ngân hàng) |

## Việc vận hành (không chặn merge, đưa vào danh sách go-live)

- Cài `squawk` trong CI để `scripts/ci/lint-new-migrations.sh` chạy đủ cho mọi migration P2 (Dev3, Dev4 chưa chạy được squawk trên máy dev).
- Test tải 10.000 NV/pháp nhân và DBA review chỉ mục (PAY-P2-16).
- Adapter ký số và cổng cơ quan thuế thật (PAY-P2-21).

## Việc tiếp theo

- Vòng sửa: Dev2 (PAY-P2-11, 12), Dev3 (18, 19, 20, 22, 23), Dev4 (25, 27, 28), Dev1 (PAY-P2-02, 04, 05, 07, 09) trên nhánh của từng dev.
- Lúc tích hợp `pay/p2` (Dev2 → Dev1 → Dev3 → Dev4): PAY-P2-10 (dòng âm TNCN cho kỳ đảo ngược), các ngoại lệ WARN đăng ký vào close rule của Dev2 (PAY-P2-02, 19), các điểm `PAY-INTEGRATE` khác.
- Chờ ngoài: tư vấn thuế/pháp lý (17, 21, 22, 24), Core/SaaS API ký số (21), People giới hạn tài khoản (25), file mẫu ngân hàng (29), hạ tầng perf/CI (16).
