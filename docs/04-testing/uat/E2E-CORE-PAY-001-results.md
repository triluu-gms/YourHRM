# E2E-CORE-PAY-001 – Kết quả thực thi

Kịch bản: [E2E-CORE-PAY-001-scenario.md](E2E-CORE-PAY-001-scenario.md)

## Tóm tắt

| Chỉ số | Giá trị |
|---|---|
| Tổng số bước | 60 |
| PASS | 42 |
| FAIL | 17 |
| BLOCKED | 1 (E2E-39b) |
| NOT SUPPORTED | 0 |
| Lỗi frontend ghi nhận | 30: Critical 0 · Major 10 · Minor 16 · Trivial 4 |

**Kết luận.** Chuỗi Core → People → T&A → Payroll **chạy được trọn vẹn trên giao diện với một nhân viên mới** (NV00020 – Lê Kiểm Thử 050839): tiếp nhận, duyệt, ký hợp đồng, tài khoản ngân hàng 2 bước, người phụ thuộc, lịch tự gán, điều chỉnh bảng công, nghỉ không lương, OT, chốt công, bảng lương, duyệt, phiếu lương, file ngân hàng, bút toán GL. Số liệu khớp giữa các màn hình: lương People = cơ sở Payroll, ngày công T&A = ngày công hưởng lương, thực lĩnh = file ngân hàng, bút toán cân Nợ/Có. Chỉ bước ESS cho chính nhân viên mới bị chặn (E2E-39b); bước này được thay bằng ESS của nhân viên mẫu An.

Các vấn đề lớn nhất:

1. Phê duyệt bước cuối của workflow trả **HTTP 500 "Unexpected error"** dù thao tác đã được áp dụng. Lỗi xảy ra 3 lần: tài khoản ngân hàng, đơn nghỉ, bảng lương (FE-BUG-002).
2. Ngoại lệ bảng lương **BANK_MISSING báo sai cho cả 15 nhân viên** (FE-BUG-003).
3. **Tỷ lệ BHYT hiển thị "2" thay vì 1,5** trên dòng lương và phiếu lương, kể cả phiếu ESS (FE-BUG-004).
4. Nhiều màn hình **hiển thị UUID cắt ngắn thay cho nhân viên / nhóm trả lương**. Với UUIDv7 các đoạn cắt trùng nhau, ví dụ `01a243d6`, nên không phân biệt được (FE-BUG-005/006/007).
5. Hộp việc **không cho người duyệt biết yêu cầu của ai** (FE-BUG-009).
6. Thông báo từ server hiển thị **tiếng Anh trên giao diện tiếng Việt** (FE-BUG-010).
7. **Hình thức đồng ý OT ghi sai** là "Tự xác nhận trên ESS" dù HR ghi nhận (FE-BUG-014).
8. **Ngôn ngữ EN không được giữ** sau khi tải lại trang (FE-BUG-017).

## Thông tin lần chạy

| Mục | Giá trị |
|---|---|
| Ngày chạy | 2026-12-05, khoảng 08:36–09:30 giờ địa phương (01:36–02:30 UTC theo `raw-events.jsonl`) |
| Build / commit | `a9caaeb` (nhánh `pay/pit`, working tree có thay đổi chưa commit, xem `git status`) |
| Frontend | http://localhost:8081 (Vite dev + dev BFF); backend http://localhost:8080; Keycloak http://localhost:8180 |
| Trình duyệt | Chromium headless (Playwright 1.65.2), viewport 1440×900, ngôn ngữ UI mặc định VI |
| Người thực hiện | QA (tự động hóa thao tác người dùng bằng Playwright, đi qua menu/route và form thật, không gọi API trực tiếp) |
| Mã chạy | `E2E-12050839`. NV mới: **NV00020** (employment `01a243e3-04c1-76e9-b94f-9ece703e50e5`); chức danh `E2E_12050839_QA`; quyết định tiếp nhận 009/2026/QĐ-HQ; HĐ 006/2026/HĐLĐ-HQ; bảng lương `HQ_MONTHLY-202612-REGULAR-1` (`/payroll/runs/01a243fa-83cb-7732-acbd-92e4d0db37a8`) |
| Script | `/tmp/claude-54325/s/400337405821/scratchpad/e2e/` gồm `lib.mjs` (harness: lắng nghe console error, pageerror, response ≥ 400, quét key i18n / alert lỗi), `p0.mjs`, `p1-core.mjs`, `p2-hire.mjs`, `approve.mjs`, `p4-profile.mjs`, `p5-people.mjs`, `p5b.mjs`, `p6-ta.mjs`, `p6-ot.mjs`, `p6-ot2.mjs`, `p6-verify.mjs`, `p7-period.mjs`, `p7c.mjs`, `p7d.mjs`, `p7e.mjs`, `p8-legal2.mjs`, `p9-input.mjs`, `p10-run.mjs`, `p11-calc.mjs`, `p12-line.mjs`, `p13-submit.mjs`, `p14-out.mjs`, `p14b.mjs`, `p14c.mjs`, `p15.mjs`, `p16.mjs`, `p17-en.mjs`, `p18-sim.mjs`, `p19-evidence.mjs`, `p20-gl.mjs`, `sweep.mjs`, `probe.mjs`, `rows.mjs` (thư mục scratchpad, có thể bị dọn) |
| Bằng chứng | `docs/04-testing/uat/evidence/E2E-CORE-PAY-001/`: ảnh PNG theo bước / lỗi; `raw-events.jsonl` (mọi sự kiện theo bước + vai trò); `console-errors.json`; `network-failures.json`; `ui-findings.json`; `E2E-37-bankfile.csv`; `run-data.json` |

**Thay đổi dữ liệu môi trường do lần chạy này gây ra** (cần biết khi kiểm thử tiếp):

- Kỳ công **HQ 12/2026 đã chốt sớm** (Kết quả chấm công v1) và bị bảng lương giữ khóa.
- Bảng lương **HQ_MONTHLY 12/2026 đã duyệt**, 15 NV.
- Phiếu lương 12/2026 hẹn công bố 05/01/2027.
- Đã tạo file chi lương #1 và bút toán `HQ_MONTHLY-202612-REGULAR-1-GL1`.
- Đã thêm chức danh `E2E_12050839_QA` và nhân viên NV00020 cùng hợp đồng, tài khoản, người phụ thuộc, đơn nghỉ, OT.

**Quy ước kết quả.**

- **PASS**: kết quả mong đợi của bước quan sát được trên màn hình.
- **FAIL**: bước gặp lỗi frontend làm sai một phần kết quả mong đợi, kể cả khi dữ liệu vẫn đi tiếp được bằng workaround.
- **BLOCKED**: không thực hiện được.

Lỗi hiển thị nhỏ (mã enum thô…) được ghi vào Defect log nhưng không làm FAIL bước nếu kết quả nghiệp vụ đúng.

## Kết quả theo bước

### Giai đoạn 0–1: Truy cập, Core

| Step | Vai trò | Kết quả | Thực tế quan sát | Lỗi | Bằng chứng |
|---|---|---|---|---|---|
| E2E-00 | (chưa đăng nhập) | FAIL | Mở `/` lần đầu → `/login?redirect=%2F&reason=unauthenticated` hiển thị "Phiên làm việc đã hết hạn, vui lòng đăng nhập lại." | FE-BUG-001 | E2E-00-fresh-login.png |
| E2E-01 | admin | PASS | 3 pháp nhân HQ/MFG/SGN, MST 0101234567, mã BHXH, cơ quan thuế | – | E2E-01.png |
| E2E-02 | admin | PASS | Có HN-HO, HN-BV (vùng III), DN-BR, HCM-HO, BN-FAC… | – | E2E-02.png |
| E2E-03 | admin | PASS | 15 đơn vị, có DEV-IT-QA | – | E2E-03.png |
| E2E-04 | admin | PASS | Tạo `E2E_12050839_QA` "Kỹ sư kiểm thử E2E", hiện trong danh sách | (FE-BUG-026) | E2E-04-jobtitle-form.png, E2E-04.png |
| E2E-05 | admin | PASS | Ngạch STD | – | E2E-05.png |
| E2E-06 | admin | PASS | Màn hình mở, cần chọn pháp nhân để xem danh sách | – | E2E-06.png |
| E2E-07 | admin | PASS | 6 loại, có OFFICIAL | (FE-BUG-027) | E2E-07.png |
| E2E-08a | admin | PASS | Vai trò HR_ADMIN, HR_VIEWER… | – | E2E-08a.png |
| E2E-08b | admin | PASS | User hr.admin, employee… | – | E2E-08b.png |
| E2E-09 | admin | PASS | Có BANK_2STEP, PAY_RUN_HR, ATT_* | – | E2E-09.png |
| E2E-10 | admin | PASS | 62 chưa đọc; có thông báo "Import ATT_PUNCH_EXCEL: COMMITTED" (trạng thái thô) | FE-BUG-011 | E2E-10.png |

### Giai đoạn 2: People

| Step | Vai trò | Kết quả | Thực tế quan sát | Lỗi | Bằng chứng |
|---|---|---|---|---|---|
| E2E-11 | admin | FAIL | Kiểm tra trùng: "Không tìm thấy hồ sơ". Gửi thành công: "Đã gửi tiếp nhận: NV00020 · Trạng thái PENDING_APPROVAL · Quyết định 009/2026/QĐ-HQ". Cảnh báo **tiếng Anh** "The base salary is above the pay band maximum (grade band)"; mục thiếu hiển thị mã thô "SIGNED_CONTRACT, BANK_ACCOUNT". Nhãn "(optional)", "Select date" tiếng Anh. MST `8005083917` (sai số kiểm tra) được form chấp nhận. Mã phụ cấp là ô nhập tự do. | FE-BUG-010, 011, 012, 015, 026 | E2E-11-identify.png, E2E-11-employment.png, E2E-11-contract-salary.png, E2E-11-review.png, E2E-11-result.png |
| E2E-12 | hr.admin | PASS | Việc "Tuyển dụng" của NV00020 có trong hộp; Phê duyệt → biến mất. Tóm tắt dạng key thô (`hireDate:`, `hireType: NEW`…) | (FE-BUG-009) | E2E-12-inbox.png, E2E-12-task.png |
| E2E-13 | admin | PASS | "Đang làm việc", đúng đơn vị/chức danh/G3/HN-HO/Trần Văn Hùng, nơi giảm trừ = employment này. Giá trị thô: EMPLOYEE, OFFICIAL, APPROVED, FIRST_CONTRACT, EACH_EMPLOYER | (FE-BUG-011) | E2E-13-profile.png |
| E2E-14 | admin | PASS | Thường trú "12 Tràng Tiền, 00070, Thành phố Hà Nội", từ 01/12/2026 ("Chuyển đổi: NOT_NEEDED" thô) | (FE-BUG-011) | E2E-14-form.png, E2E-14.png |
| E2E-15 | admin | PASS | "Ghi nhận đã ký" (ngày ký + PDF) → "Đang hiệu lực", "Đã ghi nhận chữ ký". Tab Hợp đồng ghi console 404 khi chưa có HĐ hiệu lực | (FE-BUG-022) | E2E-15-detail.png, E2E-15-sign-form.png, E2E-15.png |
| E2E-16 | admin | PASS | Mục đích "Kiểm thử E2E" → GROSS 30.000.000; BHXH 30.000.000; ALW_LUNCH 730.000; ALW_PHONE 500.000; Hành động "HIRE" (thô) | (FE-BUG-011) | E2E-16.png |
| E2E-17a | admin | PASS | Vietcombank ••••3999, "PENDING_VERIFICATION" (thô) | (FE-BUG-011) | E2E-17a-form.png, E2E-17a.png |
| E2E-17b | manager.it | FAIL | Việc "Thay đổi tài khoản nhận lương" chỉ có `channel: HR, bankCode: VCB, splitType: REMAINDER, validFrom: 01/12/2026`: **không biết của nhân viên nào**. Phê duyệt OK. Mỗi lần mở hộp việc: 403 `GET /api/v1/core/process-types` | FE-BUG-009, FE-BUG-021 | E2E-17b-inbox.png, E2E-17b-task.png |
| E2E-17c | hr.admin | FAIL | Phê duyệt bước 2 → alert **"Unexpected error"** (500 `POST /api/v1/core/workflow/tasks/01a243eb-…/actions`); thực tế tài khoản đã "Đang hoạt động" | FE-BUG-002 | E2E-17c-task.png, E2E-17c-after.png |
| E2E-18a | admin | PASS | Thành viên "Con – Lê Gia Bảo E2E – 10/05/2020 – ••••0839" | – | E2E-18a-form.png, E2E-18a.png |
| E2E-18b | admin | FAIL | Lần 1 (không tháng kết thúc): 422 "…A child under 18 is a dependant until 2038-05 at the latest; give that end month" (tiếng Anh). Lần 2 (có 05/2038, chưa có hồ sơ): 422 "A dependant registration needs at least one evidence document". Cả hai trường đều gắn "(optional)" trên form. Lần 3 (sau E2E-18c, chọn hồ sơ) → "Chờ phê duyệt" | FE-BUG-013, FE-BUG-010 | FE-dependant-no-endmonth-422.png, E2E-18b-form.png, E2E-18b.png |
| E2E-18c | admin | PASS | "Tải hồ sơ chứng minh" mở hộp chọn file; hồ sơ chọn được trong form người phụ thuộc | – | E2E-18c.png |
| E2E-18d | hr.admin | PASS | Phê duyệt không lỗi; người phụ thuộc "Đã duyệt" 12/2026–05/2038 | – | E2E-18d-task.png, E2E-18d-after.png |
| E2E-19 | admin | PASS | BHXH/BHYT/BHTN/TNLĐ-BNN "Tham gia" từ 01/12/2026; banner "Hồ sơ còn thiếu" đã biến mất | – | E2E-13-profile.png, E2E-19-profile-final.png |

### Giai đoạn 3: Chấm công

| Step | Vai trò | Kết quả | Thực tế quan sát | Lỗi | Bằng chứng |
|---|---|---|---|---|---|
| E2E-20 | admin | PASS | VP_T2_T6, 01/12/2026 – không thời hạn, "Theo quy tắc"; cột "Dòng phân công" = `01a243e3` (UUID cắt) | (FE-BUG-008) | E2E-20.png |
| E2E-21 | admin | PASS | 01–04/12 "Vắng / V / Vắng không ký hiệu" (NV mới chưa có mã máy chấm công), 05/12 nghỉ tuần | – | E2E-21.png |
| E2E-21b | admin | PASS | Sau điều chỉnh: 01–03/12 "Có mặt X 08:00–17:05, 8 giờ, 1 công"; tổng 3 công · 24 giờ | – | E2E-21b-form.png, E2E-21b.png |
| E2E-22a | admin | PASS | PERSONAL_UNPAID 04/12; Xem trước "1 ngày… Không theo dõi"; Gửi đơn OK | (FE-BUG-026) | E2E-22a-form.png, E2E-22a-preview.png, E2E-22a.png |
| E2E-22b | manager.it | FAIL | Phê duyệt → **"Unexpected error"** (500 `…/tasks/01a243f1-55eb-…/actions`); đơn thực tế "Đã duyệt" | FE-BUG-002 | E2E-22b-task.png, E2E-22b-after.png |
| E2E-22c | admin | FAIL | Đơn "Đã duyệt"; 04/12 = KL. Cột "Nhân viên" trong danh sách đơn nghỉ hiển thị `703e50e5` thay cho tên/mã | FE-BUG-006 | E2E-22c-leave-list.png, E2E-22c-timesheet.png, FE-leave-list-uuid.png |
| E2E-23a | admin | PASS | OT 02/12 17:30–19:30, Nháp, OT-WD 2 giờ. Form có ô "Người lao động đồng ý" + "Gửi duyệt ngay" | – | E2E-23a-form.png, E2E-23a-list.png |
| E2E-23b | admin | FAIL | "Ghi nhận đồng ý" → Xác nhận → Gửi duyệt: trạng thái Chờ duyệt, nhưng **"Hình thức đồng ý: Tự xác nhận trên ESS"** (HR ghi nhận, không phải NV qua ESS); "Quy trình duyệt" hiển thị UUID thô | FE-BUG-014, FE-BUG-008 | E2E-23b-detail.png, E2E-23b-consent.png, E2E-23b.png |
| E2E-23c | manager.it | PASS | Phê duyệt không lỗi; OT "Đã duyệt" | – | E2E-23c-task.png, E2E-23d.png |
| E2E-23e | admin | PASS | 02/12 ra 19:35; Kết quả chấm công có OT_HOURS.OT-WD = 2 | – | E2E-23e.png, E2E-25-emp-lines.png |
| E2E-24a | admin | PASS | Điểm chặn: PERIOD_NOT_ENDED 1, MISSING_PUNCH 2, PENDING_LEAVE 2, PENDING_OVERTIME 1, PENDING_CORRECTION 1, đều "Được miễn trừ" | – | E2E-24a.png |
| E2E-24b | admin | PASS | Chốt công kèm miễn trừ + lý do → "Đã chốt công · Phiên bản 1 · 05/12/2026 09:08" | – | E2E-24b-dialog.png, E2E-24b-dialog-filled.png, E2E-24b.png |
| E2E-25 | admin | FAIL | v1, 79 dòng. Lọc NV mới: WORKED_DAYS 3; UNPAID_DAYS.PERSONAL 1; OT_HOURS.OT-WD 2; SI_NONWORK_DAYS 1; MEAL_ELIGIBLE_DAYS 3; STD_DAYS 4 (cả kỳ 23); STD_HOURS 32/184. Phân đoạn 01/12–05/12 (chốt sớm cắt tại ngày chốt). **Cột Nhân viên và "Nhóm trả lương" là UUID cắt** (`01a243d6`/`01a243e3`, giống nhau cho mọi NV cùng thời điểm tạo) | FE-BUG-005 | E2E-25-result.png, E2E-25-emp-lines.png |

### Giai đoạn 4: Tính lương

| Step | Vai trò | Kết quả | Thực tế quan sát | Lỗi | Bằng chứng |
|---|---|---|---|---|---|
| E2E-26 | admin | FAIL | Mặc định chỉ hiện 3 tham số; phải tự gõ mã khóa. Giá trị hiển thị **JSON thô**, ví dụ `{"value":{"HI":"1.5","SI":"8","UI":"1"},"overridden":false}`. Giá trị đúng: SELF 15.500.000; DEPENDANT 6.200.000; EE SI 8 / HI 1,5 / UI 1; ER SI 17 / HI 3 / UI 1 / OA_OD 0,5; biểu 5 bậc 10/30/60/100 triệu; trần 20 × 2.340.000 | FE-BUG-016 | E2E-26-legal-values.png, E2E-26-legal-values-pit.png |
| E2E-27 | admin | PASS | "Mọi nhân viên đều đã có nhóm"; NV00020 có trong bảng lương HQ_MONTHLY; thành phần ALW_LUNCH/ALW_PHONE/BONUS_KPI tồn tại | – | sweep (scratchpad), E2E-30.png |
| E2E-28 | admin | PASS | NV00020 BONUS_KPI 2.000.000 "Nhập tay · Hiệu lực", "Đã nhập 1 dòng" | – | E2E-28-dialog.png, E2E-28-filled.png, E2E-28.png |
| E2E-29 | admin | FAIL | Tạo bảng lương "Nháp", ngày trả 05/01/2027, tháng thuế 01/2027. Header ghi **"Được tính trước khi chốt công… Chế độ tính: Tạm tính (chưa chốt công)"** dù kỳ công đã chốt v1 ở E2E-24b. Sau khi tính, header đổi thành "Chính thức" | FE-BUG-020 | E2E-29-form.png, E2E-29.png |
| E2E-30 | admin | PASS | "Đã tính", 15 NV; tổng thu nhập 82.104.348; BH NLĐ 39.628.500; TNCN 3.130.435; thực lĩnh 39.345.413; chi phí DN 170.261.848 | – | E2E-30.png |
| E2E-31 | admin | FAIL | NV00020: BASE_SALARY 3 × 1.304.348 = 3.913.043 (= 30.000.000/23 × 3 ✔); ALW_LUNCH 730.000 (miễn ✔); ALW_PHONE 500.000; BONUS_KPI 2.000.000; OT_PAY 2 × 244.565 = 489.130 (150 % ✔, miễn 163.043 ✔); tổng 7.632.173 ✔; chịu thuế 6.239.130 ✔; SI_EE 2.400.000 + HI_EE 450.000 + UI_EE 300.000 = 3.150.000 ✔; TNCN 0 ✔ (6.239.130 − 3.150.000 − 21.700.000 < 0); thực lĩnh 4.482.173 ✔. **Cột tỷ lệ HI_EE = "2"** (đúng 1,5), **OA_OD_ER = "1"** (đúng 0,5); khoản hệ thống không có tên ("BASE_SALARY BASE_SALARY", "SI_EE SI_EE"); UNPAID_DEDUCTION 1.304.348 hiển thị như khoản dương | FE-BUG-004, 019, 030 | E2E-31-line.png |
| E2E-31b | admin | PASS | Mô phỏng cả tháng: giảm trừ bản thân 15.500.000; người phụ thuộc 1 → 6.200.000; giảm trừ gia cảnh 21.700.000 ✔; bảng BH hiển thị đúng "1.5% / 3%". Thu nhập tính thuế 8.239.130 (không phải 5.150.000) vì cộng dồn bảng lương đã duyệt cùng tháng thuế mà không hiển thị điều đó; ghi chú thô "attendance-overridden · tax-residency-unknown: RESIDENT assumed" | (FE-BUG-024, 011) | E2E-31b-form.png, E2E-31b.png |
| E2E-32 | admin | FAIL | Ngoại lệ: BANK_MISSING 15, SI_NUMBER_MISSING 1, TAX_CODE_INVALID 2, VARIANCE_ABOVE_THRESHOLD 14. **BANK_MISSING cho mọi NV** ("No bank account is known for the employee") dù NV00020 có TK đang hoạt động và file ngân hàng (E2E-37) có 14 NV. Nội dung ngoại lệ tiếng Anh; mức độ "WARN" thô. NV00020: TAX_CODE_INVALID "Personal tax code: tax-code-invalid-check-digit". Tab Chấm công: "PERIOD REGULAR 1 NONE" thô | FE-BUG-003, 010, 011, 015 | E2E-32-Ngoại_lệ.png, E2E-32-Chấm_công.png, E2E-32-Thay_đổi.png |
| E2E-33 | admin | PASS | Xác nhận "Dữ liệu công được giữ khóa…" → "Đã gửi duyệt 05/12/2026 09:15" | – | E2E-33-confirm.png, E2E-33.png |
| E2E-34 | hr.admin | FAIL | Việc "Phê duyệt bảng lương" (period: 2026-12, totalNet 39.345.413, headcount 15). Phê duyệt → **500 "Unexpected error"** (`…/tasks/01a243fc-1ae1-…/actions`); bảng lương thực tế "Đã duyệt 09:16" | FE-BUG-002 | E2E-34-inbox.png, E2E-34-task.png, E2E-34-after.png, E2E-30.png |
| E2E-35 | admin | PASS | Phát hành → 15 phiếu "Chờ phát hành 05/01/2027 08:00"; "Công bố phiếu đến hạn ngay" → 0 phiếu (chưa đến hạn, đúng) | – | E2E-35-dialog.png, E2E-35.png |
| E2E-36 | admin | FAIL | Phiếu NV00020: ngày công hưởng lương 3 ✔, tổng thu nhập 7.632.173, BH 3.150.000, TNCN 0, thực lĩnh 4.482.173 ✔ (khớp bảng lương). **HI_EE "2"**, OA_OD "1"; "BASE_SALARY" không tên; mục **"Lũy kế năm 2027"** trên phiếu tháng 12/2026 | FE-BUG-004, 019, 023 | E2E-36.png |
| E2E-37 | admin | PASS | Lần đầu không chọn tài khoản chi: 422 "The pay group has no payer bank account; give one" (tiếng Anh). Chọn "Vietcombank ••••5667 – CONG TY YOURHRM" → file #1: 14 dòng, 37.534.109 (= 39.345.413 − 1.811.304 của An, TK chưa duyệt ✔). File CSV có dòng `14,007105083999,LE KIEM THU 050839,VCB,4482173,Luong thang 12/2026` ✔ | (FE-BUG-010) | E2E-37-dialog.png, E2E-37-payer-options.png, E2E-37.png, E2E-37-bankfile.csv |
| E2E-38 | admin | PASS | `HQ_MONTHLY-202612-REGULAR-1-GL1`, 31/12/2026, 32 dòng, Nợ = Có = 252.366.196 ✔ (TK 3341/6421/1121/3335/3382/3383/3384/3386). Hộp thoại có nút **"Cancel"** tiếng Anh; cột Trung tâm chi phí / Đơn vị trống; "Diễn giải" lặp mã | (FE-BUG-012, 029, 019) | E2E-38-dialog.png, E2E-38.png |
| E2E-39 | employee | FAIL | "Phiếu lương của tôi": dòng 11/2026 nhưng **cột "Thực lĩnh" trống** + một cột không tiêu đề. Mở phiếu 11/2026: ngày công 21, tổng 28.819.286, BH 2.310.000, TNCN 169.143, thực lĩnh 26.340.143; HI_EE cũng "2" | FE-BUG-018, FE-BUG-004 | E2E-39-list.png, E2E-39-payslip.png |
| E2E-39b | (NV mới) | BLOCKED | NV00020 không có tài khoản đăng nhập (tiếp nhận không tạo user ESS) và phiếu 12/2026 chỉ công bố ngày 05/01/2027 → dùng ESS của An (E2E-39) thay thế | – | – |

### Giai đoạn 5: Đối chiếu chéo, i18n, phân quyền

| Step | Vai trò | Kết quả | Thực tế quan sát | Lỗi | Bằng chứng |
|---|---|---|---|---|---|
| E2E-40 | admin | FAIL | Chọn "English" → giao diện đổi EN ngay. **Tải lại trang hoặc mở URL trực tiếp → quay về tiếng Việt**. Khi điều hướng trong app vẫn EN: nhãn đã dịch, nhưng ngoại lệ bảng lương luôn EN (ở VI cũng EN); tên nhóm trả lương / ngạch / địa điểm không có bản EN ("HQ_MONTHLY – Lương tháng - Trụ sở Hà Nội", "Bậc 3 - Chuyên viên chính"). Không phát hiện key i18n thô (dạng `a.b.c`) trên các màn hình đã quét | FE-BUG-017 | E2E-40-lang-menu.png, E2E-40-after-switch.png, E2E-40-after-reload.png, E2E-40-EN-*.png, FE-lang-reverted-*.png |
| E2E-41 | hr.viewer | PASS | `/payroll/runs`: không có "Tạo bảng lương"; chi tiết bảng lương chỉ có "Kiểm tra tái lập" (chỉ đọc, "15/15 nhân viên tái lập đúng"); `/payroll/inputs`: không có nút nhập; hồ sơ › Lương yêu cầu mục đích. `/payroll/bank-files` → trang 403 "Cần quyền: pay.bankfile.generate" (cả danh sách bị chặn bởi quyền tạo) | (FE-BUG-025) | E2E-41_payroll_runs.png, E2E-41_payroll_runs_01a243fa-….png, E2E-41b-replay.png, E2E-41c-inputs.png, E2E-41d-bankfiles.png |
| E2E-42 | admin | PASS | People: 30.000.000 GROSS, BHXH 30.000.000 ↔ Payroll: đơn giá 1.304.348 × STD 23 = 30.000.000; mức đóng BH 30.000.000 ✔; phụ cấp 730.000 / 500.000 khớp | – | E2E-16.png, E2E-31-line.png |
| E2E-43 | admin | PASS | T&A WORKED_DAYS 3 = BASE_SALARY 3 = "Ngày công hưởng lương 3"; OT 2 giờ = OT_PAY 2; UNPAID 1 = UNPAID_DEDUCTION 1 ✔ | – | E2E-25-emp-lines.png, E2E-31-line.png, E2E-36.png |
| E2E-44 | admin | PASS | Thực lĩnh 4.482.173 = dòng 14 của file CSV; tổng file 37.534.109 = tổng thực lĩnh trừ An ✔ | – | E2E-37-bankfile.csv |

### Quan sát nghiệp vụ (không phải lỗi FE, để BA xem xét)

- **Chốt công sớm cắt phân đoạn tại ngày chốt.** Kỳ HQ 12/2026 chốt ngày 05/12 với miễn trừ PERIOD_NOT_ENDED. Kết quả chấm công có STD_DAYS 4/23 và phân đoạn 01–05/12, nên mọi NV HQ được trả khoảng 3–4/23 lương nhưng **BH tính đủ cả tháng**. Ví dụ Ngô Thị Lan có thực lĩnh 47.500; ngoại lệ VARIANCE ~90 %. Màn hình chốt không cảnh báo hệ quả này với bảng lương.
- NV mới đi làm 3 ngày (nghỉ không lương 1 ngày) vẫn đóng BH đủ 3.150.000, lớn hơn 41 % tổng thu nhập. Kết quả này phù hợp quy tắc ≥ 14 ngày không làm việc, nhưng cần BA xác nhận cho trường hợp chốt sớm.
- Phiếu lương 12/2026 có tháng thuế 01/2027 (theo tháng chi trả), nên "Lũy kế năm 2027" hiển thị trên phiếu 12/2026 (FE-BUG-023).

## Defect log

| ID | Tiêu đề | Mức độ (đề xuất) | Step | Vai trò | Route | Các bước tái hiện | Mong đợi | Thực tế | Bằng chứng |
|---|---|---|---|---|---|---|---|---|---|
| FE-BUG-001 | Lần đầu mở app (chưa từng đăng nhập) báo "Phiên làm việc đã hết hạn" | Minor | E2E-00 | ẩn danh | `/` → `/login?reason=unauthenticated` | 1. Mở trình duyệt mới, không cookie. 2. Vào http://localhost:8081/ | Trang đăng nhập không có thông báo, hoặc thông báo trung tính | Hiển thị "Phiên làm việc đã hết hạn, vui lòng đăng nhập lại." Lý do redirect `unauthenticated` (chưa có session) bị hiển thị như hết hạn | E2E-00-fresh-login.png; network: `GET /api/v1/core/me` 401 `{"code":"unauthenticated","detail":"No browser session; sign in first"}` |
| FE-BUG-002 | Phê duyệt bước cuối workflow báo "Unexpected error" (HTTP 500) dù thao tác đã được áp dụng | Major | E2E-17c, E2E-22b, E2E-34 | hr.admin, manager.it | `/core/workflow/tasks` | 1. Tạo yêu cầu cần duyệt (đổi TK ngân hàng 2 bước / đơn nghỉ / bảng lương). 2. Người duyệt bước cuối mở "Xử lý" → Phê duyệt → Thực hiện | Thông báo thành công, đóng drawer | Alert đỏ "Unexpected error" trong drawer; response 500. Kiểm tra lại: TK "Đang hoạt động", đơn "Đã duyệt", bảng lương "Đã duyệt". Người dùng dễ bấm lại hoặc báo lỗi sai. Hire/người phụ thuộc/OT (bước cuối) không bị | E2E-17c-after.png, E2E-22b-after.png, E2E-34-after.png; network-failures.json: `POST /api/v1/core/workflow/tasks/01a243eb-1799-…/actions` 500, `…/01a243f1-55eb-…/actions` 500, `…/01a243fc-1ae1-…/actions` 500, body `{"detail":"Unexpected error","code":"internal-error"}` |
| FE-BUG-003 | Ngoại lệ bảng lương BANK_MISSING báo cho mọi nhân viên dù đã có tài khoản đã duyệt | Major | E2E-32 | admin | `/payroll/runs/{id}` tab Ngoại lệ | 1. Tính bảng lương HQ 12/2026. 2. Mở tab Ngoại lệ | Chỉ NV thiếu TK (An: TK đang chờ duyệt) bị BANK_MISSING | "BANK_MISSING: 15", mỗi NV có "No bank account is known for the employee". File chi lương tạo cùng lúc vẫn có 14 NV, gồm NV00020 | E2E-32-Ngoại_lệ.png, E2E-37.png, E2E-37-bankfile.csv |
| FE-BUG-004 | Tỷ lệ bảo hiểm hiển thị bị làm tròn: BHYT NLĐ 1,5 % → "2", TNLĐ-BNN 0,5 % → "1" trên dòng lương và phiếu lương | Major | E2E-31, E2E-36, E2E-39 | admin, employee | `/payroll/runs/{id}` (drawer NV), `/payroll/payslips`, `/payroll/me/payslips` | 1. Mở dòng lương NV00020 hoặc phiếu lương. 2. Xem cột "Đơn giá" của HI_EE, OA_OD_ER | 1.5 và 0.5 (như tham số pháp lý và màn Mô phỏng: "1.5% / 3%") | HI_EE "30.000.000 · 2 · 450.000"; OA_OD_ER "1". Số tiền đúng, tỷ lệ in sai trên phiếu gửi NV | E2E-31-line.png, E2E-36.png, E2E-39-payslip.png; đối chiếu E2E-26-legal-values-pit.png, E2E-31b.png |
| FE-BUG-005 | Kết quả chấm công: cột Nhân viên và Nhóm trả lương là UUID cắt 8 ký tự, trùng nhau giữa các NV | Major | E2E-25 | admin | `/attendance/attendance-results/{id}` | 1. Chốt kỳ. 2. Mở Kết quả chấm công v1 | Mã NV + họ tên; mã nhóm trả lương | Mọi dòng của mọi NV seed hiển thị `01a243d6`, NV mới `01a243e3` (UUIDv7 cắt → tiền tố thời gian). Không đối chiếu được nếu không lọc | E2E-25-result.png, E2E-25-emp-lines.png |
| FE-BUG-006 | Danh sách Đơn nghỉ phép: cột Nhân viên hiển thị UUID cắt thay cho tên/mã | Major | E2E-22c | admin | `/attendance/leave-requests` | Mở danh sách đơn nghỉ tháng 12/2026 | "NV00020 – Lê Kiểm Thử 050839" | `e9178d65`, `703e50e5`, `9be0e594`… | FE-leave-list-uuid.png, E2E-22c-leave-list.png |
| FE-BUG-007 | Kỳ chấm công: cột "Nhóm trả lương" là UUID cắt (giống nhau cho HQ/MFG/SGN); bộ lọc Nhóm trả lương yêu cầu nhập UUID | Minor | E2E-24a | admin | `/attendance/periods` | Mở danh sách kỳ | Mã/tên nhóm (HQ_MONTHLY…), bộ lọc dạng chọn | Mọi dòng `01a243d6`; placeholder "Mã nhóm trả lương (UUID)" | FE-periods-uuid.png |
| FE-BUG-008 | Các UUID thô khác trên màn hình chi tiết | Minor | E2E-20, E2E-23b | admin | `/attendance/schedule-assignments`, `/attendance/overtime-requests/{id}` | Mở phân lịch NV00020; mở chi tiết OT | Liên kết / tên có nghĩa | "Dòng phân công 01a243e3"; "Quy trình duyệt 01a243f1-864e-7fde-996c-c5a88c7d2f68" | E2E-20.png, E2E-23d.png |
| FE-BUG-009 | Hộp "Việc của tôi": tóm tắt là payload kỹ thuật, không cho biết yêu cầu của nhân viên nào | Major | E2E-12, E2E-17b, E2E-17c, E2E-18d, E2E-22b | hr.admin, manager.it | `/core/workflow/tasks` | 1. Tạo yêu cầu đổi TK ngân hàng cho NV00020. 2. Đăng nhập manager.it, mở Việc của tôi | Tóm tắt có mã + tên NV, nhãn tiếng Việt, giá trị được định dạng | "channel: HR · bankCode: VCB · splitType: REMAINDER · validFrom: 01/12/2026": không có NV. Người phụ thuộc: "action: REGISTER · toMonth: 2038-05 · fromMonth: 2026-12". Điều chuyển: "orgUnitId: 01a243d6-23a6-…". Drawer Xử lý cũng chỉ có "Người yêu cầu: owner@dev.yourhrm.local" | E2E-17b-inbox.png, E2E-17c-task.png, E2E-12-inbox.png, E2E-17c-after.png |
| FE-BUG-010 | Thông báo / cảnh báo từ server hiển thị tiếng Anh trên giao diện tiếng Việt | Major | E2E-11, E2E-18b, E2E-32, E2E-37 | admin | `/people/hires/new`, hồ sơ › Người phụ thuộc, `/payroll/runs/{id}`, `/payroll/bank-files` | Gửi tiếp nhận với lương > khung; đăng ký người phụ thuộc thiếu tháng kết thúc; xem ngoại lệ bảng lương; tạo file chi lương không chọn TK chi | Thông điệp tiếng Việt (map theo `code`) | "The base salary is above the pay band maximum (grade band)"; "The family member cannot be registered… give that end month"; "No bank account is known for the employee", "The net pay differs by 91.20%…"; "The pay group has no payer bank account; give one" | E2E-11-result.png, FE-dependant-no-endmonth-422.png, E2E-32-Ngoại_lệ.png; network 422 `POST /api/v1/payroll/runs/01a243fa-…/bank-files` `{"code":"payer-account-required"}` |
| FE-BUG-011 | Mã enum / trạng thái hiển thị thô, chưa dịch | Minor | E2E-10, 11, 13, 14, 16, 17a, 31b, 32 | admin | nhiều màn hình | Xem các màn hình nêu ở cột Thực tế | Nhãn tiếng Việt | Kết quả tiếp nhận "PENDING_APPROVAL", "SIGNED_CONTRACT, BANK_ACCOUNT"; hồ sơ "EMPLOYEE", "OFFICIAL", "APPROVED", "FIRST_CONTRACT", "EACH_EMPLOYER"; địa chỉ "Chuyển đổi: NOT_NEEDED"; lương "HIRE"; HĐ "Nguồn APP"; TK ngân hàng "PENDING_VERIFICATION"; ngoại lệ "WARN"; tab Chấm công "PERIOD REGULAR NONE"; BH "CONTRIBUTE"; mô phỏng "attendance-overridden · tax-residency-unknown: RESIDENT assumed"; thông báo "Import ATT_PUNCH_EXCEL: COMMITTED" | E2E-11-result.png, E2E-13-profile.png, E2E-14.png, E2E-17a.png, E2E-32-Chấm_công.png, E2E-31b.png, E2E-10.png |
| FE-BUG-012 | Locale antd không phải tiếng Việt: "(optional)", "Select date", "Select month", "Start date/End date", "100 / page", nút "Cancel" | Minor | E2E-11, 18b, 24a, 38 | admin | form toàn app; `/payroll/gl-journals` | Mở bất kỳ form; mở "Tạo bút toán" | "(không bắt buộc)", "Chọn ngày"…, "Hủy" | Nhãn trộn Anh–Việt trên mọi form; hộp "Tạo bút toán lương" có nút "Cancel" | E2E-11-employment.png, FE-dependant-no-endmonth-422.png, FE-periods-uuid.png, E2E-38-dialog.png |
| FE-BUG-013 | Form Đăng ký người phụ thuộc: "Giảm trừ đến tháng" và "Hồ sơ chứng minh" ghi "(optional)" nhưng bắt buộc; không tự gợi ý tháng kết thúc cho con < 18 tuổi | Major | E2E-18b | admin | hồ sơ › Người phụ thuộc | 1. Thêm thành viên Con (sinh 10/05/2020). 2. Đăng ký người phụ thuộc, lý do "Con dưới 18 tuổi", từ 12/2026, bỏ trống tháng kết thúc → Lưu. 3. Nhập 05/2038, không có hồ sơ → Lưu | Form báo bắt buộc trước khi gửi (hoặc tự điền 05/2038), "Kiểm tra điều kiện" chỉ ra thiếu hồ sơ | Lần 1: 422 tháng kết thúc (tiếng Anh). Lần 2: 422 "A dependant registration needs at least one evidence document". Phải sang tab Gia đình tải hồ sơ rồi quay lại | FE-dependant-no-endmonth-422.png; network 422 `POST /api/v1/people/persons/01a243e3-049f-…/dependants` (×3) |
| FE-BUG-014 | OT: HR "Ghi nhận đồng ý" nhưng chi tiết ghi "Hình thức đồng ý: Tự xác nhận trên ESS" | Major | E2E-23b | admin | `/attendance/overtime-requests/{id}` | 1. Tạo OT (không tích đồng ý). 2. Chi tiết → "Ghi nhận đồng ý" → Xác nhận | Hình thức = HR ghi nhận (giấy), người ghi nhận = admin | "Tự xác nhận trên ESS · 05/12/2026 09:03": sai bằng chứng đồng ý theo Điều 107 BLLĐ. Hộp xác nhận không hỏi hình thức / chứng từ | E2E-23b-consent.png, E2E-23d.png |
| FE-BUG-015 | Wizard tiếp nhận chấp nhận MST cá nhân sai số kiểm tra; Payroll mới phát hiện | Minor | E2E-11, E2E-32 | admin | `/people/hires/new` | Nhập MST `8005083917` → Kiểm tra → gửi | Báo lỗi MST ngay ở form (checksum MST) | Form chỉ kiểm tra 10/12 chữ số; bảng lương báo "TAX_CODE_INVALID – tax-code-invalid-check-digit" | E2E-11-identify.png, E2E-32-Ngoại_lệ.png |
| FE-BUG-016 | Giá trị pháp lý hiển thị JSON thô; mặc định chỉ 3 tham số, phải tự gõ mã khóa | Minor | E2E-26 | admin | `/payroll/legal-values` | Chọn HQ, 12/2026 → Xem | Bảng dễ đọc (BHXH 8 %, giảm trừ 15.500.000 đ…), danh mục tham số để chọn | `{"value":"730000","overridden":false}`, `{"value":[{"rate":"5","upTo":"10000000"},…]}`; chỉ PIT.EXEMPT.MEAL_MONTHLY, UNIFORM_YEARLY, HOUSING | E2E-26-legal-values.png, E2E-26-legal-values-pit.png |
| FE-BUG-017 | Lựa chọn ngôn ngữ English không được giữ khi tải lại trang / mở URL trực tiếp | Major | E2E-40 | admin | mọi trang | 1. Header › VI → English (UI đổi EN). 2. F5 hoặc dán URL khác | Vẫn EN (lưu theo người dùng / trình duyệt) | Trở về tiếng Việt sau mỗi lần tải trang | E2E-40-after-switch.png, E2E-40-after-reload.png, FE-lang-reverted-*.png |
| FE-BUG-018 | ESS "Phiếu lương của tôi": cột "Thực lĩnh" trống và có cột không tiêu đề | Minor | E2E-39 | employee | `/payroll/me/payslips` | Đăng nhập employee → Lương của tôi › Phiếu lương | Thực lĩnh 26.340.143 cho 11/2026; mọi cột có tiêu đề | Ô thực lĩnh trống; cột cuối trống không tiêu đề | E2E-39-list.png |
| FE-BUG-019 | Dòng lương / phiếu lương / GL hiển thị mã khoản hệ thống thay cho tên | Minor | E2E-31, 36, 38 | admin | `/payroll/runs/{id}`, `/payroll/payslips`, `/payroll/gl-journals` | Mở dòng lương NV00020 | "Lương cơ bản theo ngày công", "SI người lao động"… (như màn Mô phỏng) | "BASE_SALARY BASE_SALARY", "SI_EE SI_EE", "OT_PAY OT_PAY", "UNPAID_DEDUCTION…"; phiếu: "BASE_SALARY"; GL: "Diễn giải" = mã | E2E-31-line.png, E2E-36.png, E2E-38.png (so với E2E-31b.png) |
| FE-BUG-020 | Bảng lương mới tạo báo "Tạm tính (chưa chốt công)" dù kỳ công đã chốt | Minor | E2E-29 | admin | `/payroll/runs/{id}` | 1. Chốt kỳ HQ 12/2026 (v1). 2. Tạo bảng lương HQ 12/2026 | Header phản ánh kỳ công đã chốt | "Được tính trước khi chốt công: hãy tính lại sau khi chốt. … Chế độ tính Tạm tính (chưa chốt công)"; sau khi tính lại thành "Chính thức" | E2E-29.png, E2E-24b.png |
| FE-BUG-021 | Hộp việc của quản lý trực tiếp gọi `/core/process-types` bị 403 mỗi lần tải | Minor | E2E-17b, E2E-22b | manager.it | `/core/workflow/tasks` | Đăng nhập manager.it → Việc của tôi | Không lỗi; bộ lọc loại quy trình có dữ liệu hoặc ẩn | Console error 403 `GET /api/v1/core/process-types` ("You do not have the permission…") ×12 trong lần chạy (chưa kiểm tra nội dung bộ lọc loại quy trình) | E2E-17b-inbox.png; network-failures.json |
| FE-BUG-022 | Tab Hợp đồng gây lỗi console 404 khi NV chưa có HĐ hiệu lực | Trivial | E2E-15 | admin | hồ sơ › Hợp đồng | Mở tab Hợp đồng của NV mới (HĐ nháp) | Trạng thái rỗng, không lỗi console | `GET /api/v1/people/employments/{id}/contracts/current?asOf=2026-12-05` 404 "Contract in force… not found" (UI vẫn hiển thị "Không có hợp đồng hiệu lực") | E2E-15-detail.png; network-failures.json |
| FE-BUG-023 | Phiếu lương tháng 12/2026 ghi "Lũy kế năm 2027" | Minor (cần BA) | E2E-36 | admin | `/payroll/payslips` | Mở phiếu NV00020 12/2026 | Lũy kế ghi rõ năm tính thuế và lý do (tháng thuế 01/2027), hoặc theo năm của kỳ lương | "Lũy kế năm 2027" trên phiếu 12/2026, dễ gây hiểu nhầm | E2E-36.png |
| FE-BUG-024 | Mô phỏng phiếu lương cộng dồn thu nhập của bảng lương đã duyệt cùng tháng thuế mà không hiển thị | Minor (cần BA) | E2E-31b | admin | `/payroll/simulation` | Mô phỏng NV00020 12/2026, "Bỏ qua bảng công" | Hoặc mô phỏng độc lập (TN tính thuế 5.150.000, thuế 257.500), hoặc hiển thị phần lũy kế đã có | Chịu thuế 30.000.000, giảm trừ 21.700.000 nhưng "Thu nhập tính thuế 8.239.130", thuế 411.957 (= cộng bảng lương đã duyệt 6.239.130 / BH 3.150.000) mà không giải thích | E2E-31b.png |
| FE-BUG-025 | hr.viewer (có `*.view`) bị chặn cả trang File chi lương vì route yêu cầu `pay.bankfile.generate` | Minor (cần BA) | E2E-41 | hr.viewer | `/payroll/bank-files` | Đăng nhập hr.viewer → Chi trả và kế toán › File chi lương | Xem danh sách (nếu có quyền xem), ẩn nút tạo; hoặc ẩn menu | Trang 403 "Cần quyền: pay.bankfile.generate" (mở bằng URL) | E2E-41d-bankfiles.png |
| FE-BUG-026 | UX: mã phụ cấp nhập tay; đơn vị chọn xong không gợi ý địa điểm / TTCP mặc định; bước Xem lại thiếu thông tin; các ô "mã tài liệu" phải dán ID | Trivial | E2E-04, 11, 22a | admin | `/people/hires/new`, `/core/job-titles`, `/attendance/leave-requests` | Tiếp nhận nhân viên → bước 3, 4, 5; Tạo chức danh; Tạo đơn nghỉ | Chọn mã phụ cấp từ thành phần lương Payroll; điền sẵn HN-HO / CC-HQ-IT từ DEV-IT-QA; Xem lại đủ đơn vị, chức danh, phụ cấp, định danh; tải file trực tiếp | Ô text "Mã thành phần"; địa điểm/TTCP trống; Xem lại chỉ có tên, ngày, loại HĐ, lương; "Tài liệu JD (mã)", "Chứng từ đính kèm (mã tài liệu)" yêu cầu dán ID | E2E-11-contract-salary.png, E2E-11-review.png, E2E-04-jobtitle-form.png, E2E-22a-form.png |
| FE-BUG-027 | Thuật ngữ không thống nhất: "Loại nhân viên" (Core) và "Nhóm nhân viên" (People) cho cùng danh mục | Trivial | E2E-07, E2E-11 | admin | `/core/employee-categories`, `/people/hires/new` | So sánh hai màn hình | Một thuật ngữ | Core "Loại nhân viên", People "Nhóm nhân viên" (OFFICIAL…) | E2E-07.png, E2E-11-employment.png |
| FE-BUG-028 | Console có cảnh báo React/antd lặp lại | Trivial | nhiều | mọi vai trò | nhiều | Mở form tiếp nhận, Dữ liệu biến động, Phiếu lương, Hồ sơ | Không cảnh báo | "`addonAfter` is deprecated", "`destroyInactiveTabPane` is deprecated", "`index` parameter of `rowKey` … deprecated", "There may be circular references" | console-errors.json |
| FE-BUG-029 | Bút toán GL không có trung tâm chi phí / đơn vị | Minor (cần kiểm tra cấu hình) | E2E-38 | admin | `/payroll/gl-journals` | Tạo bút toán HQ 12/2026 | Dòng chi phí (642x) tách theo TTCP của NV (CC-HQ-IT…) | Cột "Trung tâm chi phí", "Đơn vị" trống trên mọi dòng | E2E-38.png |
| FE-BUG-030 | Dòng UNPAID_DEDUCTION hiển thị số dương, không dấu, không chú thích | Minor | E2E-31 | admin | `/payroll/runs/{id}` | Mở dòng NV00020 | Thể hiện là khoản giảm (−) hoặc "thông tin" | "UNPAID_DEDUCTION 1 × 1.304.348 = 1.304.348" như một khoản thu nhập; tổng không trừ (vì BASE_SALARY đã tính 3 ngày) | E2E-31-line.png |

## Các bước không thực hiện được

- **E2E-39b (BLOCKED): ESS của nhân viên mới.** Wizard tiếp nhận không tạo tài khoản đăng nhập cho NV00020. Ngoài ra phiếu 12/2026 chỉ công bố ngày 05/01/2027; "Công bố phiếu đến hạn ngay" công bố 0 phiếu. Đã kiểm tra ESS bằng tài khoản mẫu `employee` (An, phiếu 11/2026) ở E2E-39.
- Không gặp bước nào NOT SUPPORTED. Chấm công bằng máy / import không thực hiện cho NV mới (chưa có mã máy chấm công); đã thay bằng "Điều chỉnh" bảng công của HR, đúng luồng hỗ trợ trên UI.
