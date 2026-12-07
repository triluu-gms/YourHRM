# E2E-CORE-PAY-001 – Đánh giá của BA (góc nhìn nghiệp vụ / yêu cầu)

| Mục | Nội dung |
|---|---|
| Tài liệu được đánh giá | [Kịch bản](E2E-CORE-PAY-001-scenario.md), [Kết quả + defect log FE-BUG-001..030](E2E-CORE-PAY-001-results.md), bằng chứng `evidence/E2E-CORE-PAY-001/` |
| Người đánh giá | BA (song song với đánh giá kỹ thuật của Dev; tài liệu này không phân tích nguyên nhân code) |
| Ngày | 05/12/2026 |
| Căn cứ | BRD `docs/01-requirements/brd/modules/01..04-*.md`, backlog `docs/01-requirements/user-stories/*-backlog.md`, `docs/00-project-management/frontend-module-04-payroll-requirements.html` (gọi tắt **FE-REQ-04**), decision-log, `PayrollPermissions.java` (định nghĩa quyền). `docs/03-ux-design` và `docs/01-requirements/srs` hiện **trống**, nên không có wireframe để đối chiếu. |
| Quy ước | Mức độ nghiệp vụ: Critical / Major / Minor / Trivial. Ưu tiên: **P1** phải sửa trước khi ký nghiệm thu UAT luồng này, **P2** sửa trong đợt kế tiếp, **P3** backlog. Giá trị pháp lý gắn `[verify-legal]` cần tư vấn lương xác nhận (NFR-PAY-008). |

## 1. Kết luận nhanh

| Hạng mục | Kết luận |
|---|---|
| Tính hợp lệ của kịch bản | **Hợp lệ** như một luồng đầu-cuối "happy path" cho **một** nhân viên GROSS, cư trú, vào làm ngày 01, không chạm mức trần/sàn. **Yếu** ở phần tính toán: không có ca nào kiểm tra biểu thuế lũy tiến (TNCN = 0), trần BH, lương tối thiểu vùng, người không cư trú, NET, hồi tố, nghỉ việc hay các nhánh từ chối của close hold. |
| Kết quả mong đợi của kịch bản | Tham số 2026 đúng (15,5 tr / 6,2 tr; BH NLĐ 8/1,5/1; NSDLĐ 17/3/1/0,5 + KPCĐ 2; biểu 5 bậc; ăn ca 730.000) `[verify-legal]`. **Sai ở một điểm quan trọng:** E2E-24b coi việc chốt kỳ HQ 12/2026 ngày 05/12 (miễn trừ PERIOD_NOT_ENDED) là PASS, và E2E-31 kỳ vọng lương = 30 tr × 3/23. Đây là kết quả **không hợp lệ về nghiệp vụ**: cả 15 NV HQ bị trả ~3–4/23 tháng lương (xem §4). Ngoài ra E2E-38 ghi "TT200" trong khi từ 01/01/2026 chế độ kế toán DN theo **TT 99/2025/TT-BTC** `[verify-legal]`. |
| Đối chiếu số của tester | **Đúng** về nghiệp vụ (net, BH, TNCN = 0, ngày công, OT 150 %, GL cân). Xem §3. |
| Phân loại 30 lỗi | **Hợp lệ 27** · **Không phải lỗi 2** (FE-BUG-023, 025) · **Cần làm rõ 1** (FE-BUG-029) |
| Mức độ (BA) | Major 10 · Minor 14 · Trivial 5 · không áp dụng 1 (FE-BUG-025) |
| P1 | FE-BUG-002, 003, 004, 005, 006, 009, 010, 014, 018, 019 (phần phiếu lương) **+ phát hiện mới BA-01** (cho phép chốt kỳ trước khi kỳ kết thúc mà không cảnh báo hệ quả) |
| Go / No-go | **No-go cho ký nghiệm thu UAT** luồng này ở build `a9caaeb`. **Go có điều kiện cho UAT vòng 2** sau khi xong P1, PO quyết định BA-01, và chạy lại trên một kỳ chốt đúng hạn kèm các ca bổ sung ở §2.3. |

## 2. Rà soát độ phủ của kịch bản

### 2.1 Chuỗi nghiệp vụ được phủ

| Chặng | Đã phủ | Đánh giá |
|---|---|---|
| Core | Pháp nhân, địa điểm, cây tổ chức, chức danh mới, ngạch bậc, TTCP, loại NV, vai trò/người dùng, workflow, thông báo | Đủ cho dữ liệu nền. Chưa kiểm SoD (BR-CORE-037: người lập ≠ người duyệt bảng lương). Lần này đúng ngẫu nhiên: admin lập, hr.admin duyệt. |
| People | Tiếp nhận 5 bước, duyệt, ký HĐ, địa chỉ, xem lương có mục đích, TK ngân hàng 2 bước, người phụ thuộc + hồ sơ, tham gia BH | Tốt. Thiếu: **tình trạng cư trú thuế** (mô phỏng báo "tax-residency-unknown: RESIDENT assumed", xem BA-05); tạo tài khoản ESS khi tiếp nhận (`auto_create_user`, US-CORE-031). |
| T&A | Phân lịch tự động, điều chỉnh công, nghỉ không lương, OT có đồng ý, danh mục kiểm tra, chốt, Attendance Result | Tốt về thao tác. Việc chốt **trước khi kỳ kết thúc** làm sai dữ liệu cho Payroll (BA-01). |
| Payroll | Giá trị pháp lý, gán nhóm, dữ liệu biến động, tạo/tính/gửi/duyệt bảng lương, phiếu lương, file ngân hàng, GL, ESS, mô phỏng | Tốt về vòng đời. Thiếu: khai báo BHXH tăng mới D02-LT cho NV mới (BR-PAY-047, **bắt buộc** với mọi NV mới), 05/KK, gửi phiếu PDF có mật khẩu (BR-PAY-102), trạng thái kỳ công **LOCKED** sau khi duyệt (BR-ATT-088) chưa được kiểm. |
| Đối chiếu chéo | People ↔ Payroll, T&A ↔ Payroll, Payroll ↔ ngân hàng, GL | Tốt. Nên thêm: tổng chi phí DN = gross + BH NSDLĐ + KPCĐ, và D02-LT ↔ dòng BH. |

### 2.2 Quy tắc / user story chính bị thiếu hoặc kiểm yếu

| # | Quy tắc / story | Tình trạng trong lần chạy | Vì sao quan trọng | Ca đề xuất |
|---|---|---|---|---|
| G1 | BR-PAY-050/051, US-PAY-068/069: **biểu thuế lũy tiến** | Không kiểm: TNCN NV mới = 0 | Biểu 5 bậc và giảm trừ 2026 là thay đổi pháp lý lớn nhất năm | NV lương 60–80 tr, thu nhập tính thuế vượt ≥ 2 bậc; so với bảng tay |
| G2 | BR-PAY-052: nhiều lần chi trả trong tháng thuế | Gián tiếp (mô phỏng cộng dồn, FE-BUG-024) | Giảm trừ chỉ 1 lần, trừ thuế đã khấu trừ | Bảng lương thưởng ngoài kỳ cùng tháng thuế |
| G3 | BR-PAY-053: **người không cư trú 20 %** | Không | Có NV nước ngoài mẫu (Smith John) | NV không cư trú, không giảm trừ |
| G4 | BR-PAY-040/042, `[verify-legal]`: **trần BHXH/BHYT 20 × mức tham chiếu** (46.800.000), **trần BHTN 20 × lương tối thiểu vùng** | Không (30 tr < trần) | Sai trần là sai tiền nộp VSS | NV lương BHXH 60 tr; NV vùng III |
| G5 | BR-PAY-027: **lương tối thiểu vùng** theo nơi làm việc | Không | Có địa điểm vùng III (HN-BV) | NV lương thấp hơn mức vùng → ngoại lệ, không tự sửa |
| G6 | BR-PAY-043: **≥ 14 ngày không làm việc và không hưởng lương → không đóng BHXH/BHYT/BHTN**; thai sản | Chỉ ca 1 ngày KL (SI_NONWORK_DAYS = 1 → vẫn đóng, đúng) | Quy tắc hay sai nhất | NV nghỉ không lương 14 ngày làm việc; NV thai sản |
| G7 | BR-PAY-022/US-PAY-044: **tính theo tỷ lệ người vào giữa tháng**; BR-PAY-024 đổi lương giữa kỳ | Không (vào làm ngày 01) | Người vào/nghỉ là ca thường gặp nhất | NV vào 15/12; tăng lương từ 16/12 → 2 phân đoạn |
| G8 | BR-PAY-020/021: **NV lương NET** (gross-up) | Không | Rủi ro R8 | NV NET 25 tr |
| G9 | BR-PAY-025/026: OT ngày nghỉ/lễ/đêm; BR-ATT giới hạn 40h/tháng | Chỉ OT ngày thường 2h | Hệ số và phần miễn thuế khác nhau | OT chủ nhật, OT đêm, vượt 40h |
| G10 | BR-PAY-030: nghỉ ốm/BHXH chi trả, nghỉ phép năm có lương | Chỉ nghỉ không lương | Ảnh hưởng ngày công hưởng lương và BH | 1 ngày P, 2 ngày ốm |
| G11 | BR-PAY-062..064, BR-ATT-071: **hồi tố** | Không | R4 | Sửa lương/công sau khi duyệt → dòng truy lĩnh kỳ sau |
| G12 | BR-PAY-082/083/084, BR-ATT-079/087/088: **close hold – nhánh từ chối** | Chỉ happy path | Bảo vệ tính toàn vẹn công–lương | Gửi duyệt khi kỳ chưa CLOSED → bị từ chối; từ chối bảng lương → hold được giải phóng; T&A xin mở lại kỳ đang giữ; duyệt → kỳ LOCKED; mở khóa cần người duyệt thứ hai |
| G13 | BR-PAY-077/078, BR-ATT-075, GAP-070: **nghỉ việc** | Không | Thời hạn trả 14 ngày làm việc `[verify-legal]` | Chốt sớm cá nhân, quyết toán, phép tồn, trợ cấp thôi việc, D02-LT giảm |
| G14 | BR-PAY-047: **D02-LT tăng mới** | Không | Bắt buộc cho NV mới | Sinh D02-LT 12/2026 có NV00020 |
| G15 | BR-PAY-120/US-PAY-109: nhóm trả lương mật | Không | Bảo mật lương lãnh đạo | User không được chỉ định không thấy |
| G16 | BR-PAY-102: PDF phiếu lương có mật khẩu | Không | Quyết định R2-17 | NV đặt mật khẩu trên ESS → nhận e-mail |

### 2.3 Kiểm tra kết quả mong đợi của kịch bản theo quy định 2026

| Bước | Kỳ vọng của kịch bản | Đánh giá BA |
|---|---|---|
| Tham số pháp lý (E2E-26) | 15,5 tr; 6,2 tr; 8/1,5/1; 5 bậc 5/10/20/30/35 (10/30/60/100 tr); ăn ca 730.000 | **Đúng** (NQ 110/2025, Luật Thuế TNCN sửa đổi; Q1 về ngày chuyển tiếp vẫn mở) `[verify-legal]`. Màn hình còn có NSDLĐ 17/3/1/0,5 và trần 20 × 2.340.000. Phù hợp (Q2 mức tham chiếu 2026 vẫn mở). |
| E2E-11 dữ liệu MST | MST `80…17` (10 số) | Dữ liệu thử nên dùng **CCCD 12 số làm MST** (TT 86/2024, BR-PPL-013, BR-PAY-061). MST tự sinh sai số kiểm tra, nên ngoại lệ TAX_CODE_INVALID là **đúng** (hệ thống bắt được lỗi dữ liệu). |
| E2E-24b | Chốt kỳ sớm, miễn trừ PERIOD_NOT_ENDED → PASS | **Không nên là kết quả mong đợi.** Chốt cấp kỳ (pháp nhân × nhóm lương) trước ngày kết thúc kỳ không có trong yêu cầu. BR-ATT-075 chỉ cho chốt sớm **từng nhân viên** (nghỉ việc). Xem BA-01. |
| E2E-31 | BASE_SALARY = 30 tr × 3/23 | Đúng **theo dữ liệu đã chốt sớm**, nhưng sai bản chất: kết quả đúng của tháng 12 là (23 − 1 KL)/23 nếu NV đi làm đủ các ngày còn lại. Phép chia 23 = số ngày làm việc T2–T6 của 12/2026 (31 ngày − 8 ngày cuối tuần, không có lễ) là **đúng**. |
| E2E-31 phụ cấp | "phụ cấp" (không nói cách tính) | Kịch bản cần ghi rõ: ALW_LUNCH trả **đủ 730.000** dù chỉ 3 ngày ăn ca (MEAL_ELIGIBLE_DAYS = 3)? Đây là chính sách tenant (`non_prorated_rule`), xem BA-04. ALW_PHONE được cấu hình **miễn thuế** ("khoán theo quy chế") nên chịu thuế 6.239.130 là đúng với cấu hình. Kịch bản nên nêu kỳ vọng này. |
| E2E-38 | "cân Nợ/Có theo TT200" | Từ 2026 là TT 99/2025/TT-BTC `[verify-legal]`. Các TK 334/338x/3335/642x/112 không đổi bản chất. |
| E2E-39b | ESS của NV mới | BLOCKED là **hợp lý**: việc tạo user phụ thuộc cấu hình `auto_create_user` (BR-CORE-084, US-CORE-031). Phiếu chỉ công bố vào ngày trả 05/01/2027 (BR-PAY-101), và việc này **đúng**. |

## 3. Kiểm tra lại các đối chiếu tính toán của tester (NV00020, 12/2026)

| Hạng mục | Tính lại của BA | Kết quả |
|---|---|---|
| Ngày công | T&A: 01–03/12 làm việc (3), 04/12 KL (1). STD cả kỳ 23 | ✔ WORKED_DAYS 3 = "Ngày công hưởng lương 3" |
| Đơn giá ngày | 30.000.000 / 23 = 1.304.347,8 → 1.304.348 | ✔ |
| BASE_SALARY | 3 × 1.304.348 = 3.913.043 (làm tròn từ 3.913.043,5 chưa làm tròn) | ✔ |
| OT 150 % | Đơn giá giờ = 30.000.000 / 23 / 8 = 163.043,5; × 150 % = 244.565; × 2h = 489.130. Phần miễn thuế = phần vượt giờ thường = 2 × 81.522 ≈ 163.043 (BR-PAY-026) | ✔ (cơ sở OT chỉ lương cơ bản, cấu hình được) |
| Tổng thu nhập | 3.913.043 + 730.000 + 500.000 + 2.000.000 + 489.130 = 7.632.173 | ✔ |
| Thu nhập chịu thuế | 7.632.173 − 730.000 (ăn ca) − 500.000 (ĐT khoán, cấu hình miễn) − 163.043 (OT) = 6.239.130 | ✔ với cấu hình hiện tại |
| BH NLĐ | 30.000.000 × (8 % + 1,5 % + 1 %) = 2.400.000 + 450.000 + 300.000 = 3.150.000. Mức đóng là mức khai báo, không theo tỷ lệ ngày công (BR-PAY-042). Chỉ 1 ngày không làm việc < 14 ngày nên vẫn đóng (BR-PAY-043) | ✔ |
| BH + KPCĐ NSDLĐ | 30.000.000 × (17 + 3 + 1 + 0,5 + 2) % = 7.050.000 | ✔ |
| TNCN | 6.239.130 − 3.150.000 − 15.500.000 − 6.200.000 < 0 → 0. Giảm trừ đủ tháng dù trả 3 ngày là đúng: giảm trừ gia cảnh tính theo tháng | ✔ (nhưng không kiểm được biểu lũy tiến, G1) |
| Thực lĩnh | 7.632.173 − 3.150.000 − 0 = 4.482.173 = phiếu lương = dòng 14 file VCB | ✔ |
| Tổng bảng lương | Thực lĩnh 39.345.413 + BH NLĐ 39.628.500 + TNCN 3.130.435 = 82.104.348 = tổng thu nhập | ✔ |
| File ngân hàng | 39.345.413 − 1.811.304 (An, TK chưa duyệt) = 37.534.109 | ✔ (US-PAY-100) |
| GL | Nợ 6421 = chi phí DN 170.261.848; Nợ 3341 = 82.104.348 (BH NLĐ + TNCN + thực lĩnh); tổng Nợ = Có = 252.366.196 | ✔ cân. Lưu ý BA-06: thực lĩnh của An (không có trong file chi) vẫn ghi Có 1121. |
| Mô phỏng | Xem FE-BUG-024: 30.000.000 + 6.239.130 − 2 × 3.150.000 − 21.700.000 = 8.239.130; × 5 % = 411.957 | Tester **tính đúng**: mô phỏng đã cộng thu nhập **và cả BH** của bảng lương đã duyệt |

## 4. Trả lời các điểm tester đánh dấu "cần BA"

### 4.1 Chốt kỳ công sớm (HQ 12/2026 chốt ngày 05/12) → BA-01

| Câu hỏi | Trả lời của BA |
|---|---|
| Trả 3–4/23 ngày công nhưng đóng BH đủ tháng có đúng quy tắc không? | **Đúng theo quy tắc với dữ liệu đã nhận, nhưng dữ liệu đó sai.** BR-PAY-042: mức đóng là mức khai báo, không theo lương thực trả. BR-PAY-043: chỉ không đóng khi NV **không làm việc và không hưởng lương từ 14 ngày làm việc trở lên** trong tháng. Các ngày 05–31/12 **chưa xảy ra**: đó không phải ngày nghỉ không lương, nên T&A đúng khi không tính vào SI_NONWORK_DAYS. Với NV00020 (1 ngày KL), đóng đủ 3.150.000 là đúng luật, kể cả khi BH chiếm 41 % thu nhập. Cái sai là **lương** bị cắt còn 3/23 trong khi NV vẫn làm việc cả tháng. Hệ quả ngược cũng nguy hiểm: nếu một NV nghỉ không lương 10–31/12 (≥ 14 ngày), kết quả chốt sớm không thấy, BH bị thu sai và chỉ sửa được bằng hồi tố. |
| Giao diện có nên ngăn hoặc cảnh báo việc chốt sớm không? | **Có.** Yêu cầu chỉ cho phép chốt sớm **cho từng nhân viên** (BR-ATT-075, ATT-P-01 "chốt sớm cho từng người nghỉ việc", GAP-070). Chốt cấp kỳ được thiết kế sau khi kỳ kết thúc (BR-ATT-072/073, hạn chốt D+2 trong `pay.PayCalendarPublished`). BR-ATT-074 cho miễn trừ "điểm chặn", nhưng PERIOD_NOT_ENDED khác bản chất các điểm chặn dữ liệu (thiếu chấm, đơn chờ duyệt): miễn trừ nó làm Attendance Result chỉ phủ một phần kỳ cho **mọi** NV. Hộp thoại (E2E-24b-dialog-filled.png) chỉ có một ô tích như các điểm khác, không nói hệ quả với lương. |
| Đề xuất (PO quyết) | (1) **PERIOD_NOT_ENDED không được miễn trừ** khi chốt cấp kỳ REGULAR. Nếu cần trả lương trước cuối kỳ thì dùng (a) ngày chốt công tùy chỉnh của nhóm lương (BR-ATT-072, ví dụ 26→25), hoặc (b) bảng lương **tạm tính** (US-PAY-031, không gửi duyệt được). (2) Nếu PO vẫn muốn giữ khả năng miễn trừ, tối thiểu phải: chỉ vai trò T&A admin cấp cao, hiện cảnh báo rõ "Kết quả chấm công chỉ tính đến dd/mm; các ngày còn lại sẽ không được trả lương ở bảng lương kỳ này", và gõ xác nhận. (3) Payroll nên có ngoại lệ **chặn** khi phiên bản công dùng cho REGULAR run không phủ hết kỳ đối với NV đang làm việc (tinh thần BR-PAY-074 "kỳ chấm công chưa CLOSED hoặc stale"). Ngoại lệ "thực lĩnh dưới % cấu hình" (BR-PAY-074) cũng phải bắt ca Ngô Thị Lan (thực lĩnh 47.500). Lần chạy chỉ thấy VARIANCE_ABOVE_THRESHOLD ở mức cảnh báo. |
| Mức độ / ưu tiên | **Major (nguy cơ Critical nếu xảy ra ở production: trả thiếu lương toàn pháp nhân), P1** – cần quyết định của PO trước UAT vòng 2. |

### 4.2 FE-BUG-023 – Phiếu lương 12/2026 ghi "Lũy kế năm 2027"

**Không phải lỗi về số liệu.** Bảng lương ghi rõ "Tháng thuế 01/2027 · Tháng tính thuế: Theo tháng chi trả" (E2E-31-line.png), và ngày trả là 05/01/2027. BR-PAY-052 cho tenant chọn "theo tháng chi trả" hoặc "theo tháng phát sinh". Theo quy định TNCN, thời điểm xác định thu nhập từ tiền lương là **thời điểm trả thu nhập** (TT 111/2013 Điều 8) `[verify-legal]`, nên lương tháng 12/2026 trả tháng 01/2027 thuộc năm tính thuế 2027 và lũy kế 2027 là đúng. **Cải tiến (Trivial, P3):** ghi nhãn "Lũy kế năm tính thuế 2027 (tháng thuế 01/2027)" để NV không hiểu nhầm. Nếu tenant chọn "theo tháng phát sinh" thì phải hiển thị 2026. Đề nghị đưa ca này vào golden pack.

### 4.3 FE-BUG-024 – Mô phỏng cộng dồn thu nhập của bảng lương đã duyệt

**Lỗi hợp lệ (Minor, P2).** BR-PAY-052 (lũy kế tháng thuế) áp dụng cho các **lần chi trả khác nhau** trong cùng tháng thuế. Mô phỏng "cả tháng, bỏ qua bảng công" của **cùng nhóm lương, cùng kỳ, loại Định kỳ** là phương án **thay thế** cho bảng lương REGULAR đã có, không phải khoản chi thêm. Cộng dồn ở đây đếm hai lần cả thu nhập lẫn BH (30 tr + 6,24 tr; BH 2 × 3,15 tr) và cho thuế 411.957 thay vì 257.500. Màn hình còn mâu thuẫn ("Chịu thuế 30.000.000" nhưng "Thu nhập tính thuế 8.239.130").
**Hành vi mong đợi:** (1) Mặc định mô phỏng **độc lập**, loại trừ bảng lương REGULAR cùng nhóm/kỳ mà nó thay thế. (2) Tùy chọn "Tính như khoản chi thêm trong tháng thuế" thì mới cộng dồn các lần chi đã duyệt khác (thưởng, ngoài kỳ). (3) Khi cộng dồn phải hiển thị tách dòng: thu nhập/BH/thuế đã có của tháng thuế, phần mô phỏng, thuế phải khấu trừ thêm. Ghi chú thô "attendance-overridden…" xử lý theo FE-BUG-011.

### 4.4 FE-BUG-025 – hr.viewer bị chặn trang File chi lương

**Không phải lỗi (đúng thiết kế).** Định nghĩa quyền: `pay.bankfile.view` = xem **mẫu** file ngân hàng; `pay.bankfile.generate` = "Generate, **see and download** the bank payment files of an approved run" (PayrollPermissions, US-PAY-100: chức năng của **bộ phận tài chính**). File chi chứa số tài khoản và số tiền từng người (BR-PAY-120, PII). Vai trò HR_VIEWER chỉ có quyền `*.view`, nên bị chặn là đúng. FE-REQ-04 yêu cầu "người thiếu quyền không thấy menu và bị chặn khi vào thẳng URL": tester mở bằng URL và bị chặn, đúng tiêu chí.
**Câu hỏi mở cho PO (P3):** có cần quyền riêng "xem danh sách file chi (không tải, số TK che)" cho kiểm toán nội bộ / kế toán viên không? Nếu có thì đó là story mới, không phải lỗi.

### 4.5 Các quan sát nghiệp vụ khác của tester

| Quan sát | Trả lời |
|---|---|
| NV mới đóng BH 3.150.000 > 41 % thu nhập | Đúng luật (xem §4.1). Thực lĩnh vẫn dương. Nếu thực lĩnh âm, BR-PAY-074 phải báo ngoại lệ. |
| Tháng thuế 01/2027 cho kỳ 12/2026 | Đúng với chế độ "theo tháng chi trả" (§4.2). Khai 05/KK kỳ 01/2027. |

## 5. Phân loại 30 lỗi

| ID | Tóm tắt | Kết luận BA | Mức độ BA (tester) | Ưu tiên | Căn cứ yêu cầu | Ghi chú / hành vi mong đợi |
|---|---|---|---|---|---|---|
| FE-BUG-001 | Lần đầu mở app báo "phiên hết hạn" | Hợp lệ | Minor (Minor) | P3 | NFR UX chung | Lý do `unauthenticated` → không hiện thông báo hoặc thông báo trung tính |
| FE-BUG-002 | Duyệt bước cuối workflow trả 500 dù đã áp dụng | Hợp lệ | **Major** (Major) | **P1** | US-CORE-050/059, US-PAY-034, US-PPL-032 | Người duyệt không biết thao tác thành công hay chưa, dễ bấm lại hoặc báo sai. Với bảng lương, phải xác nhận các hệ quả sau duyệt đã chạy đủ: kỳ công → LOCKED (BR-ATT-088), `pay.PayrollRunStatusChanged`, TK ngân hàng → Payroll, trừ số dư phép. Dev xác định nguyên nhân. |
| FE-BUG-003 | BANK_MISSING báo cho cả 15 NV | Hợp lệ | **Major** (Major) | **P1** | BR-PAY-074, US-PAY-033 | Báo cáo ngoại lệ là kiểm soát trước duyệt. Báo sai hàng loạt làm người dùng bỏ qua cảnh báo thật (An). Nếu tenant cấu hình mức **chặn** thì không gửi duyệt được. Chỉ NV không có TK ACTIVE tại ngày trả mới bị báo. |
| FE-BUG-004 | Tỷ lệ BHYT 1,5 → "2", TNLĐ 0,5 → "1" trên dòng lương/phiếu | Hợp lệ | **Major** (Major) | **P1** | BR-PAY-100, US-PAY-093, BLLĐ Đ95(3) | Phiếu lương là bảng kê pháp định gửi NV. In sai tỷ lệ gây khiếu nại dù số tiền đúng. Hiển thị tỷ lệ đến 2 chữ số thập phân như tham số (1,5 %; 0,5 %). |
| FE-BUG-005 | Kết quả chấm công: NV / nhóm lương là UUID cắt | Hợp lệ | **Major** (Major) | **P1** | BR-ATT-076, US-ATT-012, US-PAY-023 | Rà soát Attendance Result trước khi tính lương là bước kiểm soát. Không nhận diện được NV thì không rà soát được. Hiển thị mã NV + họ tên, mã nhóm lương. |
| FE-BUG-006 | Danh sách đơn nghỉ: cột NV là UUID | Hợp lệ | **Major** (Major) | **P1** | BR-ATT (đơn nghỉ), US-ATT-032 | Cùng với FE-BUG-009, không màn nào cho HR/QL biết đơn của ai. |
| FE-BUG-007 | Kỳ chấm công: nhóm lương là UUID, lọc bằng UUID | Hợp lệ | Minor (Minor) | P2 | BR-ATT-072/075 | Hiện mã + tên nhóm; bộ lọc dạng chọn |
| FE-BUG-008 | UUID thô khác (dòng phân công, quy trình duyệt) | Hợp lệ | Minor (Minor) | P3 | – | Liên kết có tên |
| FE-BUG-009 | Hộp việc không cho biết yêu cầu của NV nào | Hợp lệ | **Major** (Major) | **P1** | US-CORE-059, US-PPL-031/032 (BANK_2STEP), US-PPL-019 | **Rủi ro kiểm soát**: duyệt đổi TK nhận lương mà không biết của ai làm mất ý nghĩa duyệt 2 bước chống gian lận. Tóm tắt phải có mã + tên NV, nhãn tiếng Việt, giá trị định dạng; "Người yêu cầu" là tên, không phải e-mail kỹ thuật. |
| FE-BUG-010 | Thông điệp server tiếng Anh trên UI tiếng Việt | Hợp lệ | **Major** (Major) | **P1** | FE-REQ-04 "Lỗi và xác nhận: hiển thị mã lỗi … bằng thông điệp i18n"; BR-ATT-080 song ngữ | P1 cho các thông điệp trong luồng này (tiếp nhận, người phụ thuộc, ngoại lệ bảng lương, file chi). Các màn khác P2. |
| FE-BUG-011 | Mã enum thô | Hợp lệ | Minor (Minor) | P2 | FE-REQ-04 i18n | |
| FE-BUG-012 | Locale antd tiếng Anh ("optional", "Cancel"…) | Hợp lệ | Minor (Minor) | P2 | FE-REQ-04 i18n | |
| FE-BUG-013 | Form người phụ thuộc: trường bắt buộc ghi "(optional)"; không gợi ý tháng kết thúc | Hợp lệ | Minor (Major) | P2 | BR-PPL-016, US-PPL-028/029, BR-PAY-060 | Có cách đi tiếp. Hạ xuống Minor vì dữ liệu cuối cùng đúng. Đánh dấu bắt buộc; con < 18 tuổi tự điền tháng tròn 18 tuổi (05/2038); báo thiếu hồ sơ trước khi gửi. |
| FE-BUG-014 | OT: HR ghi nhận đồng ý nhưng hiển thị "Tự xác nhận trên ESS" | Hợp lệ | **Major** (Major) | **P1** | BR-ATT-040, VN-07, BLLĐ Đ107(2) | Bằng chứng đồng ý làm thêm giờ sai nguồn là rủi ro khi thanh tra lao động. Ghi đúng hình thức (HR ghi nhận/giấy), người ghi nhận và chứng từ. |
| FE-BUG-015 | Wizard chấp nhận MST sai số kiểm tra | Hợp lệ | Minor (Minor) | P2 | BR-PPL-013, BR-PAY-061, US-PAY-074 | Kiểm tra số kiểm tra MST 10 số ngay ở People. Với NV mới, khuyến nghị MST = CCCD (TT 86/2024). Ngoại lệ TAX_CODE_INVALID ở Payroll là đúng. |
| FE-BUG-016 | Giá trị pháp lý hiển thị JSON thô; phải gõ mã khóa | Hợp lệ | Minor (Minor) | P2 | US-PAY-024/069, NFR-PAY-008 | Tư vấn lương cần đọc được để xác nhận tham số. Hiển thị dạng bảng (%/VND/bậc) và danh mục khóa. |
| FE-BUG-017 | Ngôn ngữ EN không được giữ sau khi tải lại | Hợp lệ | Minor (Major) | P2 | BR-ATT-080, BR-PAY-100 (song ngữ) | Hạ xuống Minor: VI mặc định vẫn đúng, EN vẫn dùng được trong phiên. Lưu lựa chọn theo người dùng (locale của user Core, BR-CORE-030). |
| FE-BUG-018 | ESS: cột "Thực lĩnh" trống + cột không tiêu đề | Hợp lệ | **Major** (Minor) | **P1** | BR-PAY-101/104, US-PAY-094 | Nâng lên Major: hiển thị cho **mọi NV** và "thực lĩnh" là thông tin chính của danh sách. |
| FE-BUG-019 | Mã khoản hệ thống thay cho tên (dòng lương, phiếu, GL) | Hợp lệ | Minor (Minor) | **P1** (phiếu lương) / P2 (dòng lương, GL) | BR-PAY-100, US-PAY-093; FE-REQ-04 "Nhãn thành phần lương động lấy từ /labels" | Phiếu gửi NV phải có tên khoản song ngữ ("Lương cơ bản theo ngày công") như màn Mô phỏng. |
| FE-BUG-020 | Bảng lương mới tạo báo "Tạm tính" dù kỳ công đã chốt | Hợp lệ | Minor (Minor) | P2 | US-PAY-031 | Trước khi tính thì nên ghi "Chưa tính", không phải "Tạm tính". Sau khi tính thì đúng. |
| FE-BUG-021 | Hộp việc của QLTT gọi process-types bị 403 | Hợp lệ | Trivial (Minor) | P3 | BR-CORE (RBAC) | Không ảnh hưởng nghiệp vụ thấy được. Ẩn bộ lọc hoặc cấp quyền đọc danh mục cho người duyệt. |
| FE-BUG-022 | Tab Hợp đồng gây 404 console | Hợp lệ (kỹ thuật) | Trivial (Trivial) | P3 | – | UI đã hiển thị đúng "Không có hợp đồng hiệu lực" |
| FE-BUG-023 | Phiếu 12/2026 ghi "Lũy kế năm 2027" | **Không phải lỗi** | Trivial (Minor – cần BA) | P3 (cải tiến nhãn) | BR-PAY-052; TT 111/2013 Đ8 `[verify-legal]` | Xem §4.2 |
| FE-BUG-024 | Mô phỏng cộng dồn bảng lương đã duyệt, không hiển thị | Hợp lệ | Minor (Minor – cần BA) | P2 | BR-PAY-052, WP6 FE-REQ-04 | Xem §4.3 |
| FE-BUG-025 | hr.viewer bị chặn trang File chi lương | **Không phải lỗi** | – (Minor – cần BA) | – (câu hỏi P3) | PayrollPermissions `BANKFILE_GENERATE`, US-PAY-100, BR-PAY-120, FE-REQ-04 | Xem §4.4 |
| FE-BUG-026 | UX tiếp nhận: mã phụ cấp nhập tay, không gợi ý địa điểm/TTCP, Xem lại thiếu, ô "mã tài liệu" | Hợp lệ (cải tiến) | Minor (Trivial) | P2 (chọn mã phụ cấp) / P3 (phần còn lại) | US-PPL-018, BR-PAY-002 | Nâng phần mã phụ cấp lên Minor: gõ sai mã thì lương thỏa thuận không khớp thành phần Payroll và có thể trả thiếu. Phải chọn từ danh mục thành phần. |
| FE-BUG-027 | "Loại nhân viên" (Core) vs "Nhóm nhân viên" (People) | Hợp lệ | Trivial (Trivial) | P3 | BR-PAY-085 dùng "loại nhân viên" | Đề xuất thống nhất "Loại nhân viên" theo danh mục Core. PO xác nhận thuật ngữ. |
| FE-BUG-028 | Cảnh báo React/antd trên console | Hợp lệ (kỹ thuật) | Trivial (Trivial) | P3 | – | Không ảnh hưởng nghiệp vụ |
| FE-BUG-029 | Bút toán GL không có TTCP / đơn vị | **Cần làm rõ** | Major (Minor) | P2 | BR-PAY-113 (phân đoạn TTCP, phòng ban); BR-PAY-114 (P1 xuất **TTCP mặc định** trong GL) | Câu hỏi cho PO/Dev: ánh xạ GL mẫu có bật phân đoạn TTCP không? Theo yêu cầu, dòng chi phí 642x phải mang TTCP mặc định của NV (CC-HQ-IT). Nếu do cấu hình mẫu thì sửa dữ liệu mẫu, nếu không thì là lỗi. |
| FE-BUG-030 | UNPAID_DEDUCTION hiển thị như khoản dương | Hợp lệ | Minor (Minor) | P2 | BR-PAY-100, US-PAY-044 | Đây là dòng thông tin (BASE_SALARY đã tính theo ngày có lương). Hiển thị "Nghỉ không lương: 1 ngày (thông tin, không cộng)" hoặc số âm có chú thích; không đưa vào tổng thu nhập. |

**Tổng hợp:** Hợp lệ 27 · Không phải lỗi 2 · Cần làm rõ 1. Mức độ BA: Major 10 (002, 003, 004, 005, 006, 009, 010, 014, 018, 029) · Minor 14 · Trivial 5 · không áp dụng 1 (025).

## 6. Phát hiện nghiệp vụ bổ sung của BA (ngoài defect log)

| ID | Phát hiện | Kết luận | Mức độ / ưu tiên | Căn cứ / câu hỏi cho PO |
|---|---|---|---|---|
| BA-01 | Chốt kỳ công cấp pháp nhân × nhóm lương trước ngày kết thúc kỳ (miễn trừ PERIOD_NOT_ENDED) không bị chặn, không cảnh báo, và dẫn tới bảng lương được duyệt với ~3–4/23 ngày công cho mọi NV | Khoảng trống yêu cầu / lỗi nghiệp vụ | Major (rủi ro Critical), **P1** | BR-ATT-072/073/074/075, BR-PAY-074. Đề xuất ở §4.1. **PO quyết:** PERIOD_NOT_ENDED có được miễn trừ khi chốt cấp kỳ không? |
| BA-02 | Ngoại lệ "thực lĩnh dưới % cấu hình" không xuất hiện dù có NV thực lĩnh 47.500 | Cần làm rõ | Minor, P2 | BR-PAY-074, US-PAY-033: ngưỡng đã cấu hình chưa? Nếu đã cấu hình thì là lỗi. |
| BA-03 | NV mới không có tài khoản ESS sau tiếp nhận | Cần làm rõ | Minor, P2 | BR-CORE-084, US-CORE-031: tenant dev có `auto_create_user = true` không? Nếu có thì là lỗi. |
| BA-04 | ALW_LUNCH 730.000 trả đủ khi chỉ có 3 ngày ăn ca (T&A có MEAL_ELIGIBLE_DAYS = 3) | Cần làm rõ (chính sách tenant) | Minor, P2 | `non_prorated_rule` / proration của thành phần. Mức miễn thuế 730.000/tháng không đổi. Kịch bản cần ghi kỳ vọng. |
| BA-05 | Mô phỏng báo "tax-residency-unknown: RESIDENT assumed": wizard tiếp nhận không ghi tình trạng cư trú thuế | Cần làm rõ | Minor, P2 | BR-PPL-023, IF-PAY-C-13, BR-PAY-053. Có nên mặc định "cư trú" cho NV quốc tịch VN khi tiếp nhận không? Bảng lương chính thức có ngoại lệ khi thiếu cư trú không? |
| BA-06 | GL ghi Có 1121 toàn bộ thực lĩnh, kể cả 1.811.304 của An không có trong file chi; kịch bản còn tham chiếu TT200 | Cần làm rõ | Minor, P2 | BR-PAY-113, TT 99/2025 `[verify-legal]`. Bút toán trả lương (Nợ 334/Có 112) có nên tách khỏi bút toán trích lương và chỉ cho các dòng đã chi không? |
| BA-07 | Chưa kiểm trạng thái kỳ công sau khi duyệt bảng lương (phải LOCKED) trong bối cảnh FE-BUG-002 | Bổ sung kiểm thử | –, P1 (kiểm tra lại) | BR-ATT-088, BR-PAY-084 |

## 7. Tác động nghiệp vụ và khuyến nghị

### 7.1 Tác động

| Nhóm | Tác động |
|---|---|
| Tính đúng tiền | **Tốt** cho ca đã kiểm: tổng thu nhập, BH, TNCN, thực lĩnh, file ngân hàng, GL đều khớp và đúng quy định. Rủi ro còn lại: (a) BA-01 cho phép trả thiếu lương hàng loạt; (b) nhiều quy tắc tính toán quan trọng chưa được kiểm (G1–G13). |
| Kiểm soát / tuân thủ | Hộp việc không nhận diện NV (009), bằng chứng đồng ý OT sai (014), ngoại lệ ngân hàng báo sai (003), phiếu lương in sai tỷ lệ BHYT (004) là các điểm khách hàng hoặc thanh tra sẽ thấy ngay. |
| Trải nghiệm người dùng VN | Thông điệp tiếng Anh (010), UUID thay tên (005/006/007/008), mã thô (011/019) làm HR không tự vận hành được nếu không có người hỗ trợ. |
| Nhân viên (ESS) | Phiếu lương in sai tỷ lệ, tên khoản là mã, danh sách thiếu thực lĩnh (004/018/019): NV sẽ khiếu nại ngay kỳ đầu. |

### 7.2 Go / No-go

**No-go cho ký nghiệm thu UAT luồng Core → People → T&A → Payroll ở build hiện tại.**

Điều kiện để chuyển sang **UAT vòng 2 (Go có điều kiện):**

1. Sửa toàn bộ P1: FE-BUG-002, 003, 004, 005, 006, 009, 010 (các thông điệp trong luồng), 014, 018, 019 (phiếu lương).
2. PO quyết định BA-01 và triển khai chặn hoặc cảnh báo tương ứng. Dọn dữ liệu môi trường: mở khóa bảng lương HQ 12/2026 (cần người duyệt thứ hai), mở lại kỳ công, chạy lại sau khi kỳ kết thúc, hoặc dùng một kỳ thử đã kết thúc.
3. Kiểm lại BA-07 (kỳ công LOCKED sau duyệt) và các hệ quả sau duyệt của FE-BUG-002.
4. Bổ sung vào kịch bản ít nhất G1 (biểu lũy tiến), G3 (không cư trú), G4 (trần BH), G5 (lương tối thiểu vùng), G6 (≥ 14 ngày KL), G7 (vào giữa tháng / đổi lương giữa kỳ), G12 (nhánh từ chối close hold), G14 (D02-LT). Có thể chạy G8, G11, G13 ở vòng riêng theo release train (R2: hồi tố, ngoài kỳ, nghỉ việc).
5. Tư vấn lương xác nhận các giá trị `[verify-legal]` dùng trong kỳ vọng (biểu 5 bậc và ngày chuyển tiếp Q1, mức tham chiếu Q2, lương tối thiểu vùng 2026, TT 99/2025).

Các lỗi P2/P3 không chặn UAT vòng 2 nhưng cần có kế hoạch sửa trước go-live (đặc biệt 011/012/017 i18n, 016 giá trị pháp lý, 029 GL TTCP).

---

## 8. Đánh giá vòng 2 (sau bản sửa P1)

| Mục | Nội dung |
|---|---|
| Tài liệu được đánh giá | [Kết quả vòng 2](E2E-CORE-PAY-001-results-r2.md) (57 bước, FE-BUG-031..037, BA-08..10), bằng chứng `evidence/E2E-CORE-PAY-001/r2/` |
| Ngày | 06/12/2026 |
| Căn cứ | Như đầu tài liệu; thêm BR-PAY-009/022/043/047/074/100/113/114, BR-ATT-087, BR-CORE-002, US-CORE-005, US-PAY-100 |

### 8.1 Kết luận nhanh

| Hạng mục | Kết luận |
|---|---|
| Tính hợp lệ của lần chạy | **Hợp lệ.** Đường dữ liệu (a) là đúng: kỳ công 11/2026 đã kết thúc, nên không còn vấn đề BA-01. Vòng 2 đã phủ G1, G3, G4, G5, G7, G12, G14 như §7.2 yêu cầu. |
| Số liệu | **Đúng.** BA tính lại độc lập (§8.2), khớp đến từng đồng với tester và hệ thống. |
| Hồi quy P1 | Đồng ý với kết luận tester: 8 đã sửa, 4 sửa một phần (007, 009, 011, 019), 1 không kiểm được (030). Phần còn lại của 009/011/019 chuyển P2. |
| Phân loại 7 lỗi mới | **Hợp lệ 7.** Mức độ BA: Major 2 (031, 037) · Minor 3 (032, 033, 035) · Trivial 2 (034, 036) |
| Quan sát BA-08..10 | BA-08 **không phải lỗi** (đặc tính của phương pháp ngày công cố định, cần sửa cấu hình mẫu). BA-09 **đúng yêu cầu** (cải tiến P3). BA-10 **lỗi hợp lệ** Major P2 `[verify-legal]`. |
| Go / No-go | **No-go cho ký nghiệm thu** ở build vòng 2, vì FE-BUG-031 buộc phải gọi API để tạo file chi lương. **Go cho vòng 3** sau khi xong P1 vòng 2 (031, 037) và chạy lại các bước FAIL (§8.6). |

### 8.2 Kiểm tra lại số liệu (SGN 11/2026)

| Hạng mục | NV00020 (A, vào 01/11) | NV00021 (B, vào 16/11) |
|---|---|---|
| Lương cơ bản | 60.000.000 / 24 × 23 = 57.500.000 | 12.000.000 / 24 × 12 = 6.000.000 |
| Phụ cấp | Ăn ca 730.000 + điện thoại khoán 500.000 | Ăn ca 730.000 (BA-04) |
| Tổng thu nhập | 58.730.000 | 6.730.000 |
| Mức đóng BH | BHXH/BHYT: min(60.000.000; 20 × 2.340.000 = 46.800.000) = 46.800.000; BHTN: min(60.000.000; 20 × 4.960.000 = 99.200.000) = 60.000.000 | 12.000.000 |
| BH NLĐ | 3.744.000 + 702.000 + 600.000 = 5.046.000 | 10,5 % × 12.000.000 = 1.260.000 |
| Thu nhập tính thuế | 58.730.000 − 730.000 − 500.000 − 5.046.000 − 15.500.000 − 6.200.000 = 30.754.000 | âm → 0 |
| TNCN (5 bậc) | 10.000.000 × 5 % + 20.000.000 × 10 % + 754.000 × 20 % = 2.650.800 | 0 |
| Thực lĩnh | 58.730.000 − 5.046.000 − 2.650.800 = **51.033.200** ✔ | 6.730.000 − 1.260.000 = **5.470.000** ✔ |
| BH + KPCĐ NSDLĐ | 46.800.000 × 22,5 % + 60.000.000 × 1 % = 11.130.000 ✔ | 12.000.000 × 23,5 % = 2.820.000 ✔ |
| File chi / GL | 74.975.200 − 5.470.000 = 69.505.200 ✔; GL cân 190.060.000 ✔; Có 3335 = 2.768.800 ✔ | |

B đóng BH đủ tháng: số ngày làm việc trước ngày vào làm (02–14/11) là 12 < 14, nên **phù hợp BR-PAY-043**. Riêng quy tắc VSS cho người tham gia mới vào giữa tháng cần tư vấn xác nhận `[verify-legal]`.

### 8.3 Phân loại lỗi mới FE-BUG-031..037

| ID | Tóm tắt | Kết luận BA | Mức độ BA (tester) | Ưu tiên | Căn cứ | Hành vi mong đợi |
|---|---|---|---|---|---|---|
| FE-BUG-031 | Không có màn hình tài khoản chi trả của pháp nhân; không tạo được file chi lương bằng UI | Hợp lệ | **Major** (Major) | **P1** | **BR-CORE-002, US-CORE-005** (tester ghi BR-CORE-110 là import engine, không đúng), US-PAY-100 | Trang pháp nhân có khu vực "Tài khoản ngân hàng chi trả": thêm / sửa / ngừng dùng; ngân hàng chọn từ danh mục; số TK chỉ ghi, hiển thị 4 số cuối; một TK mặc định cho mỗi mục đích (lương, BHXH, thuế, công đoàn). Hộp thoại file chi khi chưa có TK phải chỉ đường tới trang pháp nhân. Dữ liệu mẫu SGN/MFG nên có TK chi lương (P2). |
| FE-BUG-032 | Cột "Số lượng" của dòng BH/TNCN không định dạng | Hợp lệ | Minor (Minor) | P2 | BR-PAY-100, FE-REQ-04 | Số lượng là tiền (mức đóng, thu nhập tính thuế) thì định dạng tiền như phiếu lương. |
| FE-BUG-033 | Phép năm còn lại trên phiếu lương (2) khác số dư T&A (0) | Hợp lệ | Minor (Minor) | P2 | BR-PAY-100 (phiếu có "số dư phép"), BLLĐ Đ113 | Một con số duy nhất do T&A sở hữu. Phiếu ghi rõ thời điểm: "Phép năm 2026 còn lại đến 30/11/2026: x ngày", và dùng tên loại phép thay cho mã. NV vào làm chưa đủ 12 tháng được phép theo tỷ lệ số tháng làm việc (Đ113.2). Nếu chính sách tenant chỉ cấp phép sau thử việc thì phiếu cũng phải ra 0. Dev xác định bên nào sai. |
| FE-BUG-034 | D02-LT: loại BH dính liền; "INCREASE" chưa dịch | Hợp lệ | Trivial (Trivial) | P3 | BR-PAY-047 | "BHXH, BHYT, BHTN, TNLĐ-BNN"; "Tăng". |
| FE-BUG-035 | Mô phỏng dùng tên khoản / định dạng tỷ lệ khác bảng lương | Hợp lệ | Minor (Minor) | P2 | BR-PAY-100, FE-REQ-04 | Mô phỏng phải cho cùng tên khoản và định dạng như dòng lương, để C&B so sánh trực tiếp. |
| FE-BUG-036 | Bảng công: ngày trước khi vào làm ghi "Ngày nghỉ hằng tuần" cho ngày thường | Hợp lệ | Trivial (Trivial) | P3 | BR-ATT (bảng công) | Loại ngày theo lịch; tình trạng "Chưa / không còn làm việc". |
| FE-BUG-037 | Hộp việc: phê duyệt bảng lương không cho biết nhóm trả lương / pháp nhân | Hợp lệ | **Major** (Minor) | **P1** | US-CORE-059, US-PAY-034, BR-CORE-037 | **Nâng lên Major, cùng lý do với 009:** người duyệt phải biết mình duyệt bảng lương nào. Hai việc giống hệt nhau chỉ khác tổng tiền thì dễ duyệt nhầm. Tóm tắt phải có "Mã – tên nhóm trả lương · pháp nhân · kỳ MM/YYYY · loại bảng lương (Định kỳ…) · số NV · tổng thực lĩnh". |

### 8.4 Trạng thái các lỗi cũ còn mở (ưu tiên lại)

| Lỗi | Ưu tiên vòng 3 | Ghi chú BA |
|---|---|---|
| 001 | P3 | Không đổi. |
| 008, 021, 022, 028 | P3 | Không ảnh hưởng nghiệp vụ. |
| 009 (phần còn lại), 011 (phần còn lại) | P2 | Mã thô ("REMAINDER", "PERSONAL_UNPAID", "PENDING_VERIFICATION", "PROGRESSIVE"…) và tháng dạng ISO. Người duyệt đã nhận diện được NV, nên không còn là rủi ro kiểm soát. |
| 012 | P2 | Nay lộ ở hộp thoại bút toán (nút "Cancel"). Sửa 1 dòng, nên làm cùng vòng 3. |
| 013, 016, 017, 024, 026 | P2 | Giữ nguyên kết luận §5. |
| 019 (GL) + 029 | **P2, nâng mức Major cho 029** | BR-PAY-114 yêu cầu chi phí lương phân bổ theo TTCP mặc định của NV. Mapping mẫu đã yêu cầu phân đoạn TTCP ở vế Nợ (dev-review §4), nên đây là **lỗi**, không phải cấu hình. "Diễn giải" là mã khoản thì kế toán không đọc được. |
| 015, 020, 025, 027 | Không đổi | |

### 8.5 Trả lời các quan sát BA-04, 06, 08, 09, 10

| ID | Kết luận BA | Mức độ / ưu tiên | Hành vi mong đợi / quyết định cần PO |
|---|---|---|---|
| BA-08 – FIXED_DAYS 24 > 23 công theo lịch | **Không phải lỗi.** BR-PAY-009(a) "số cố định" nghĩa là lương ngày = lương tháng / 24 bất kể lịch. Tháng có 23 công thì NV đi đủ nhận 23/24; tháng 26 công thì nhận > 100 %. Đây là đặc tính đã biết của phương pháp. | P3 (dữ liệu mẫu) | Với lịch T2–T7 (thứ Bảy nửa ngày) nên dùng phương pháp (b) "ngày công thực tế theo lịch". Đề nghị sửa cấu hình mẫu của SGN_MONTHLY. **PO xác nhận:** với phương pháp số cố định, có giới hạn ngày công hưởng lương tối đa bằng số cố định không (tháng có 25–26 công)? Nếu có thì cần thêm vào golden pack. |
| BA-04 (lặp) – Ăn ca trả đủ khi chỉ có 12 công; A không có MEAL_ELIGIBLE_DAYS | (1) Trả đủ hay theo tỷ lệ là **chính sách tenant** (BR-PAY-022: "đủ / không / theo ngưỡng, ví dụ hưởng đủ nếu ≥ 15 ngày"). Cấu hình mẫu nên đặt ngưỡng 15 ngày, khi đó B (12 công) không được trả đủ. (2) Ngày được điều chỉnh sang "X – Đi làm" mà giờ làm = 0 và không sinh ngày ăn ca là **lỗi hợp lệ** của T&A: ký hiệu "đi làm" phải được coi như ngày làm việc đủ giờ chuẩn của ca. | (1) P3 cấu hình; (2) Minor P2 | (2) chuyển Dev T&A. |
| BA-06 (lặp) – Có 1121 gồm cả thực lĩnh chưa chi của B | **Lỗi hợp lệ.** Bút toán trích lương (Nợ 642 / Có 334, 338x, 3335) ghi đủ là đúng. Bút toán thanh toán (Nợ 334 / Có 1121) chỉ được ghi số **thực chi** theo file ngân hàng. Phần của B phải nằm lại dư Có 334 cho tới khi chi. | Minor, P2 `[verify-legal]` TT 99/2025 | Tách bút toán thanh toán theo file chi, hoặc chỉ sinh khi file chi được xác nhận. |
| BA-09 – Yêu cầu giải phóng kỳ không hiện ở Payroll | **Đúng yêu cầu.** BR-ATT-087 cho phép "workflow / thông báo". | Cải tiến P3 | Trang bảng lương nên hiện "T&A yêu cầu giải phóng kỳ … lúc … lý do …". Hộp thoại từ chối nên báo trước "kỳ công sẽ tự mở lại". |
| BA-10 – D02-LT ghi mức đóng đã áp trần (46.800.000) | **Lỗi hợp lệ.** Trần BHXH/BHYT (20 × mức tham chiếu) và trần BHTN (20 × lương tối thiểu vùng) **khác nhau**, nên một con số đã áp trần BHXH không dùng chung cho BHTN được: VSS sẽ tính BHTN của A trên 46,8 tr trong khi DN đóng trên 60 tr, và đối chiếu C12-TS sẽ lệch. Theo mẫu D02-LT (QĐ 595 và sửa đổi), cột tiền lương khai **mức lương, phụ cấp theo HĐLĐ**; trần áp ở khâu tính số phải đóng. | **Major, P2** `[verify-legal]` | Tư vấn lương xác nhận trước khi sửa. Dev: D02-LT lấy lương đóng BHXH đã khai (chưa áp trần), sổ BH của Payroll lưu cả lương khai lẫn mức đã áp trần. |

### 8.6 Phạm vi vòng 3 đề xuất

1. **Sửa P1 vòng 2:** FE-BUG-031, 037. Làm luôn các P2/P3 rẻ, có sẵn hướng sửa: 012, 016, 017, 032, 033, 034, 035, 036, 019 (GL), 029, 024, 013, 021, 001.
2. **Chạy lại các bước FAIL:** E2E-00, E2E-10a (tạo TK chi bằng UI, bỏ workaround API), E2E-27a, E2E-29, E2E-37 (không dùng API), E2E-38, E2E-40, E2E-46; hộp việc ở E2E-33R/34.
3. **Môi trường mới** để chạy các ca chưa thực hiện: G2 (chi ngoài kỳ cùng tháng thuế), G6 (≥ 14 ngày KL), G8 (NET), G9/G10 (OT ngày nghỉ/đêm, ốm, phép có lương), G11 (hồi tố), G12 mở khóa có người duyệt thứ hai, G13 (nghỉ việc). Các ca này cần được phép tạo bảng lương 12/2026.
4. **Dữ liệu mẫu:** TK chi lương cho mọi pháp nhân có nhóm trả lương; SGN_MONTHLY dùng phương pháp ngày công theo lịch (BA-08); ALW_LUNCH ngưỡng 15 ngày (BA-04); tạo tài khoản ESS và e-mail cho NV mới để kiểm G16 (BA-03).
5. **Chờ tư vấn pháp lý:** BA-10 (lương trên D02-LT), BA-06 (TT 99/2025), quy tắc VSS cho người vào giữa tháng.
