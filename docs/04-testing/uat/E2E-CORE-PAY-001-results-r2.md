# E2E-CORE-PAY-001 – Kết quả thực thi vòng 2 (sau bản sửa P1)

- Kịch bản: [E2E-CORE-PAY-001-scenario.md](E2E-CORE-PAY-001-scenario.md) (phiên bản 2)
- Vòng 1: [E2E-CORE-PAY-001-results.md](E2E-CORE-PAY-001-results.md)
- Bản sửa: [E2E-CORE-PAY-001-dev-review.md §6](E2E-CORE-PAY-001-dev-review.md)

## Tóm tắt

| Chỉ số | Giá trị |
|---|---|
| Tổng số bước thực hiện | 57 |
| PASS | 50 (trong đó E2E-37 chỉ PASS sau khi dùng workaround API, xem FE-BUG-031) |
| FAIL | 7: E2E-00, E2E-10a, E2E-27a, E2E-29, E2E-38, E2E-40, E2E-46 |
| BLOCKED | 0 |
| Hồi quy (13 lỗi đã sửa) | Đã sửa 8 · Sửa một phần 4 · Không kiểm được 1 |
| Lỗi mới | 7 (FE-BUG-031…037): Critical 0 · Major 1 · Minor 4 · Trivial 2 |
| HTTP 5xx trong cả lần chạy | **0** (vòng 1 có 3 lần 500) |

**Kết luận.** Hai nhân viên mới đi trọn chu kỳ **11/2026** của nhóm `SGN_MONTHLY` trên giao diện:

- tiếp nhận và duyệt;
- hợp đồng, tài khoản ngân hàng 2 bước, người phụ thuộc;
- mở lại kỳ công, tính lại bảng công, điều chỉnh hàng loạt có lý do, chốt lại, Kết quả chấm công v2;
- tính lại, gửi duyệt, giữ kỳ, từ chối, chốt lại v3, duyệt, khóa kỳ;
- phiếu lương, file ngân hàng, bút toán, D02-LT.

Mọi số tiền của A và B **khớp đúng đến từng đồng** với bảng tính tay ở kịch bản v2: lương cơ bản theo ngày công, trần BH, giảm trừ gia cảnh có 1 người phụ thuộc, thuế lũy tiến vượt 2 bậc, thực lĩnh, BH doanh nghiệp, vào giữa tháng.

Các lỗi P1 chặn nghiệp vụ ở vòng 1 đã hết:

- không còn 500 khi duyệt bước cuối (002);
- BANK_MISSING đúng người (003);
- tỷ lệ BH đúng (004);
- nhãn nhân viên ở T&A (005/006);
- hình thức đồng ý OT đúng (014);
- ESS có thực lĩnh (018).

Close hold chạy đúng ở cả nhánh từ chối (G12). Kỳ công **khóa sau khi duyệt** (BA-07).

Vấn đề mới đáng chú ý nhất là **FE-BUG-031** (Major): không có màn hình quản lý tài khoản chi lương của pháp nhân. Pháp nhân SGN không có tài khoản nên **không tạo được file chi lương bằng giao diện**. QA phải tạo tài khoản qua API để đi tiếp.

## Thông tin lần chạy

| Mục | Giá trị |
|---|---|
| Ngày chạy | 2026-12-05, khoảng 19:18–20:10 giờ địa phương (+07) |
| Build / commit | `a9caaeb` (nhánh `pay/pit`) **+ các bản sửa P1 chưa commit** trong working tree (danh sách file ở dev-review §6). Backend đã được khởi động lại sau bản sửa: summary workflow có NV, tên khoản hệ thống đã đổi |
| Frontend / backend | http://localhost:8081 (Vite dev + dev BFF); backend http://localhost:8080 (health 200); Keycloak http://localhost:8180 |
| Trình duyệt | Chromium headless (Playwright 1.65.2), viewport 1440×900, UI mặc định VI |
| Người thực hiện | QA. Tự động hóa thao tác người dùng bằng Playwright: đi qua menu/route và form thật. **Ngoại lệ duy nhất:** gọi một lần `POST /api/v1/core/legal-entities/{SGN}/bank-accounts` trong phiên đăng nhập của admin, vì không có UI (FE-BUG-031) |
| Đường dữ liệu đã chọn | **(a)**. NV mới vào nhóm có bảng lương 11/2026 chưa duyệt (SGN "Đã tính"). Công tháng 11 vào qua đường được hỗ trợ (mở lại kỳ → tính lại → điều chỉnh hàng loạt → chốt lại → AR v2). Lý do: chỉ đường này kiểm được trọn chuỗi People → T&A → Payroll cho chính NV mới, gồm cả close hold. Không phải dùng phương án (b) |
| Mã chạy | `E2E-R2-12051921` |
| Nhân viên A | **NV00020** Phạm Kiểm Thử A051921, employment `01a2462d-6f6f-7b82-98c4-9122fc6f440a`. QĐ 003/2026/QĐ-SGN; HĐ 002/2026/HĐLĐ-SGN |
| Nhân viên B | **NV00021** Võ Kiểm Thử B051921, employment `01a2462e-1514-7929-8043-659b845566b5`. QĐ 004/2026/QĐ-SGN; HĐ 003/2026/HĐLĐ-SGN |
| Kỳ công | SGN 11/2026 `/attendance/periods/01a24621-4b68-793f-86e3-733daf09bc81`. v1 (seed) → v2 (19:42) → v3 (19:49), Đã khóa kỳ |
| Kết quả chấm công v2 | `/attendance/attendance-results/01a24639-dc10-749d-8aea-1cc1a120d8ce` |
| Bảng lương | `SGN_MONTHLY-202611-REGULAR-1` `/payroll/runs/01a24623-9be7-726a-a8c6-6657f0fdb9ed`. Lần tính #2, #3; Đã duyệt 19:50 |
| Script | Bản cuối chép tại `docs/04-testing/uat/evidence/E2E-CORE-PAY-001/scripts/` (không kèm file phiên đăng nhập). Script vòng 2 có tiền tố `r2-*.mjs`; dùng lại `lib.mjs` và `approve.mjs` (có thêm chế độ `reject`) |
| Bằng chứng | `docs/04-testing/uat/evidence/E2E-CORE-PAY-001/r2/`: ảnh PNG theo bước (`R2-<bước>…png`), `raw-events.jsonl` (mọi sự kiện theo bước + vai trò), `R2-54-bankfile.csv` |

**Ánh xạ tên bằng chứng.** Ảnh có tiền tố `R2-` và số bước nội bộ:

| Bước kịch bản | Tiền tố ảnh |
|---|---|
| E2E-11A…19 | R2-11A…R2-19 |
| E2E-20…26 | R2-20…R2-26 |
| E2E-22G | R2-22-G12 |
| E2E-30 | R2-27-calc |
| E2E-31/32 | R2-28 |
| E2E-33 | R2-29/30 |
| E2E-33G | R2-31/32 |
| E2E-33R | R2-33/34 |
| E2E-33C | R2-35-reclose, R2-36-recalc, R2-37-submit |
| E2E-34 | R2-38-approve |
| E2E-34L | R2-39 |
| E2E-27 | R2-40 |
| E2E-28 | R2-41/42 |
| E2E-G5 | R2-43 |
| E2E-G3 | R2-44 |
| E2E-35 | R2-52 |
| E2E-36 | R2-53 |
| E2E-37 | R2-54 |
| E2E-38 | R2-55 |
| E2E-38b | R2-51 |

Trong `raw-events.jsonl`, các bước 35–38 phần đầu ra mang tên cũ `R2-35…R2-38`.

## Kết quả theo bước

### Giai đoạn 0–1: Truy cập, Core

| Step | Vai trò | Kết quả | Thực tế | Lỗi | Bằng chứng |
|---|---|---|---|---|---|
| E2E-00 | ẩn danh | FAIL | `/login?redirect=%2F&reason=unauthenticated` vẫn hiện "Phiên làm việc đã hết hạn, vui lòng đăng nhập lại." | FE-BUG-001 | R2-45-001-fresh.png |
| E2E-00b | admin | PASS | 8081 → 200, health 200. SGN 11/2026 "Đã tính" (1 NV Yến); MFG "Đã gửi duyệt"; HQ "Đã duyệt". Kỳ công SGN "Đã chốt công" v1 | – | R2-PRE-sgn-run.png, R2-PRE-sgn-line.png |
| E2E-10a | admin | FAIL | Trang chi tiết pháp nhân SGN không có khu vực tài khoản ngân hàng; không có route nào trong frontend gọi `POST /core/legal-entities/{id}/bank-accounts`. `GET` trả `[]` cho SGN | **FE-BUG-031** | R2-54a-le-no-bank-ui.png |

### Giai đoạn 2: People

| Step | Vai trò | Kết quả | Thực tế | Lỗi | Bằng chứng |
|---|---|---|---|---|---|
| E2E-11A | admin | PASS | Cấp NV00020, QĐ 003/2026/QĐ-SGN. Kết quả: "Trạng thái chờ phê duyệt", "Dữ liệu còn thiếu: hợp đồng đã ký, tài khoản ngân hàng", cảnh báo "Lương cơ bản nằm ngoài khung lương của ngạch/bậc." đều tiếng Việt. Còn tồn: chọn đơn vị không gợi ý địa điểm / TTCP; "(optional)", "Select date" | (FE-BUG-026, 012) | R2-11A-identify.png, R2-11A-employment.png, R2-11A-contract-salary.png, R2-11A-review.png, R2-11A-result.png |
| E2E-11B | admin | PASS | NV00021, QĐ 004/2026/QĐ-SGN, vào làm 16/11/2026 | – | R2-11B-*.png |
| E2E-12 | hr.admin | PASS | Hàng việc: "Tuyển dụng · Bước 1 – Nhân sự phê duyệt · **NV00020 – Phạm Kiểm Thử A051921** · Ngày vào làm: 01/11/2026 · Hình thức tiếp nhận: NEW · Loại hợp đồng: DEFINITE · Loại lao động: EMPLOYEE". Duyệt không lỗi, việc biến mất | (FE-BUG-009 phần giá trị) | R2-12A-inbox.png, R2-12A-after.png, R2-12B-inbox.png |
| E2E-13 | admin | PASS | Đang làm việc; SGN-SALES, SALES_EXEC, G5, HCM-HO, QLTT Lê Thị Mai, vào làm 01/11/2026; nơi giảm trừ gia cảnh "Có". Còn "EMPLOYEE", "OFFICIAL", "APPROVED" | (FE-BUG-011) | R2-13A.png |
| E2E-14 | admin | PASS | "45 Lê Lợi, 26743, Thành phố Hồ Chí Minh", 01/11/2026 – không thời hạn. Còn "Chuyển đổi: NOT_NEEDED" | (FE-BUG-011) | R2-14A.png |
| E2E-15A | admin | PASS | 002/2026/HĐLĐ-SGN "Đang hiệu lực", ngày ký 01/11/2026. Tab Hợp đồng vẫn gọi `contracts/current` → 404 trên console | (FE-BUG-022) | R2-15A-form.png, R2-15A.png |
| E2E-15B | admin | PASS | 003/2026/HĐLĐ-SGN, 16/11/2026 – 15/11/2027 "Đang hiệu lực" | (FE-BUG-022) | R2-15B.png |
| E2E-16 | admin | PASS | GROSS 60.000.000, BHXH 60.000.000, ALW_LUNCH 730.000, ALW_PHONE 500.000, từ 01/11/2026, căn cứ QĐ 003/2026/QĐ-SGN | – | R2-16A.png |
| E2E-17a | admin | PASS | Vietcombank ••••2111, hiệu lực 01/11/2026, trạng thái "PENDING_VERIFICATION" (chưa dịch) | (FE-BUG-011) | R2-17aA-form.png, R2-17aA.png |
| E2E-17b | manager.sales | PASS | "Thay đổi tài khoản nhận lương · Bước 1 · **NV00020 – Phạm Kiểm Thử A051921** · Channel: HR · Ngân hàng: VCB · Cách chia lương: REMAINDER · Hiệu lực từ: 01/11/2026". Duyệt **không lỗi**. Console: 403 `/core/process-types` | (FE-BUG-009 phần giá trị, 021) | R2-17b-inbox-mgr.png, R2-17bA-task.png, R2-17bA-after.png |
| E2E-17c | hr.admin | PASS | Bước 2 duyệt không lỗi; tài khoản "Đang hoạt động" | – | R2-17cA-after.png, R2-19A-bankAccounts.png |
| E2E-18a | admin | PASS | Con "Phạm Gia Hân E2E", số định danh ••••1921; tải hồ sơ chứng minh OK | – | R2-18aA.png, R2-18aA-evidence.png |
| E2E-18b | admin | PASS | "Kiểm tra điều kiện" → "Đủ điều kiện giảm trừ gia cảnh." Hồ sơ chứng minh chọn được; lưu "Chờ phê duyệt" 11/2026 – 05/2038. Nhãn "Giảm trừ đến tháng (optional)", "Hồ sơ chứng minh (optional)" chưa đổi | (FE-BUG-013, 012) | R2-18bA-form.png, R2-18bA.png |
| E2E-18d | hr.admin | PASS | Tóm tắt "NV00020 – … · Người phụ thuộc: Phạm Gia Hân E2E · Từ tháng: 2026-11 · Đến tháng: 2038-05". Duyệt không lỗi → "Đã duyệt" | (FE-BUG-009 phần giá trị) | R2-18cA-inbox.png, R2-19A-dependants.png |
| E2E-19 | admin | PASS | A: không còn banner thiếu hồ sơ. B: "Hồ sơ còn thiếu: tài khoản ngân hàng". BHXH/BHYT/BHTN/TNLĐ-BNN tham gia từ 16/11/2026 (B) | – | R2-19A-*.png, R2-19B2-employment.png |

### Giai đoạn 3: Chấm công tháng 11/2026

| Step | Vai trò | Kết quả | Thực tế | Lỗi | Bằng chứng |
|---|---|---|---|---|---|
| E2E-20 | admin | PASS | Kỳ 01–30/11, FIXED_DAYS 24, "Đã chốt công", v1. Danh mục: "Ngày công chưa được xử lý · NOT_PROCESSED · 2 · Được miễn trừ" (mã thô cạnh nhãn) | (FE-BUG-011) | R2-20.png, R2-20-review.png |
| E2E-21 | admin | PASS | "Đã mở lại kỳ công"; "Đang mở", thời điểm mở lại 19:37 và lý do được ghi | – | R2-21-dialog-filled.png, R2-21.png |
| E2E-22G (G12a) | admin | PASS | Gửi duyệt → 409 `run-stale`, UI: "Dữ liệu công đã thay đổi sau lần tính: hãy tính lại trước khi gửi duyệt." Bảng lương giữ "Đã tính". Có in thêm mã "ATTENDANCE_REOPENED" | (FE-BUG-011) | R2-22-G12-submit-open-confirm.png, R2-22-G12-submit-open.png |
| E2E-23 | admin | PASS | "Đã tính lại: 60 ngày cập nhật, 30 không đổi, 0 đã khóa, 0 bỏ qua." A: ngày làm việc = Vắng V. B 01–15/11 = "Chưa / không còn làm việc NE", nhưng "Loại ngày" ghi "Ngày nghỉ hằng tuần" cả cho ngày thường | **FE-BUG-036** | R2-23-recompute-recompute.png, R2-23-recompute.png |
| E2E-24 | admin | PASS | Chọn 38 ngày Vắng của A và B, ký hiệu "X – Đi làm" + lý do → "Đã áp dụng 38 điều chỉnh." Ngày thường 1 công, sáng thứ Bảy 0,5 công, cờ "Đã điều chỉnh". Giờ làm = 0 khi chỉ điều chỉnh ký hiệu | (BA-04) | R2-24-bulk-form.png, R2-24-bulk.png |
| E2E-25 | admin | PASS | "Có thể chốt công · Không có tồn đọng." Chốt lại → "Đã chốt công", phiên bản 2, không cần miễn trừ (kỳ đã kết thúc) | – | R2-25-checklist.png, R2-25-dialog.png, R2-25.png |
| E2E-26 | admin | PASS | v2 "Đã phát hành", v1 "Đã thu hồi". Dòng: "NV00020 – Phạm Kiểm Thử A051921 · WORKED_DAYS 23 · STD_DAYS 24/24"; "NV00021 – … · NOT_EMPLOYED_DAYS 15 (01–15/11) · STD_DAYS 12/24 · WORKED_DAYS 12" | – | R2-26-tab.png, R2-26.png |
| E2E-27a | admin | FAIL | Phép năm 08/12: Xem trước "Còn lại sau khi nghỉ −1 · Năm phép 2026: không đủ số dư phép"; Gửi → 409 `insufficient-balance` (thông báo tiếng Việt). Phiếu lương A (E2E-36) lại ghi "Số ngày phép còn lại ANNUAL (2026): 2" | **FE-BUG-033** | R2-40a-preview.png, R2-53-payslip-A.png |
| E2E-27b | admin | PASS | PERSONAL_UNPAID 08/12, "1 ngày · Không theo dõi"; gửi đơn OK | – | R2-40a-preview.png (lần 2), R2-40a.png |
| E2E-27c | admin | PASS | Cột Nhân viên: "NV00010 – Hoàng Thị Bình", "NV00001 – Trần Văn Hùng"… (hết UUID) | – | R2-40c-leave-list.png |
| E2E-27d | manager.sales | PASS | "Nghỉ phép · NV00020 – … · Loại nghỉ: PERSONAL_UNPAID · Buổi kết thúc: FULL"; duyệt không lỗi | (FE-BUG-009 phần giá trị) | R2-42a-inbox.png, R2-42a-after.png |
| E2E-28a | admin | PASS | "Đã tạo 1 yêu cầu làm thêm giờ"; Nháp, OT-WD 2 giờ | – | R2-41a-form.png, R2-41a.png |
| E2E-28b | admin | PASS | Hộp thoại "Ghi nhận đồng ý": chỉ có "Văn bản có chữ ký" / "Quản lý ghi nhận", bắt buộc chọn. Sau lưu: "Người lao động đồng ý: Có · Hình thức đồng ý: Văn bản có chữ ký · 05/12/2026 20:01", "Chờ duyệt". Còn "Quy trình duyệt 01a2464b-95d9-…" | (FE-BUG-008) | R2-41b-consent.png, R2-41b-consent-filled.png, R2-41b.png |
| E2E-28c | manager.sales | PASS | Duyệt OT không lỗi | – | R2-42b-inbox.png, R2-42b-after.png |

### Giai đoạn 4: Tính lương 11/2026

| Step | Vai trò | Kết quả | Thực tế | Lỗi | Bằng chứng |
|---|---|---|---|---|---|
| E2E-29 | admin | FAIL | `salary.min_wage.monthly_by_region {"value":{"I":"4960000",…},"overridden":false}`: vẫn JSON thô | FE-BUG-016 | R2-48-016-legal-values.png |
| E2E-30 | admin | PASS | "Tính lại" → "Đã bắt đầu tính" → lần tính #2, 3 NV. Tổng thực lĩnh 74.975.200 | – | R2-27-calc.png |
| E2E-31A | admin | PASS | Đúng bảng kỳ vọng A:<br>- BASE_SALARY "Lương cơ bản theo ngày công" 23 × 2.500.000 = 57.500.000.<br>- ALW_LUNCH 730.000 và "Phụ cấp điện thoại (khoán theo quy chế)" 500.000 miễn thuế.<br>- BHXH 8 % / BHYT 1,5 % trên 46.800.000 = 3.744.000 / 702.000; BHTN 1 % trên 60.000.000 = 600.000.<br>- PIT PROGRESSIVE trên 30.754.000 = 2.650.800.<br>- Thực lĩnh 51.033.200.<br>- DN 17 % / 3 % / 1 % / 0,5 % / 2 % = 11.130.000.<br>Cột "Số lượng" hiển thị "46800000", "30754000" không định dạng | (FE-BUG-032) | R2-28-NV00020.png |
| E2E-31B | admin | PASS | Phân đoạn 16/11–30/11: BASE 12 × 500.000 = 6.000.000; ALW_LUNCH 730.000; BH NLĐ 1.260.000 trên 12.000.000; PIT 0; thực lĩnh 5.470.000; DN 2.820.000 | – | R2-28-NV00021.png |
| E2E-32 | admin | PASS | "Không có gì chặn việc gửi duyệt. BANK_MISSING: 1 · Cảnh báo · NV00021 · Nhân viên chưa có tài khoản ngân hàng nhận lương còn hiệu lực." A không bị báo. Tab Chấm công: "PERIOD REGULAR 2 NONE" (chưa dịch) | (FE-BUG-011) | R2-28-exceptions.png, R2-28-attendance.png |
| E2E-33 | admin | PASS | "Gửi bảng lương đi duyệt? Dữ liệu công được giữ khóa…" → "Đã gửi duyệt". Danh sách kỳ: SGN "Đã chốt công · Đang giữ" | – | R2-29-submit-confirm.png, R2-29-submit.png, R2-30-held-review.png, R2-32-unlock-periods.png |
| E2E-33G (G12b) | admin | PASS | Tab Rà soát: "Kỳ đang được giữ bởi lượt tính lương (phiên bản 2): không thể mở lại hay thu hồi, chỉ có thể yêu cầu giải phóng." Bấm "Mở lại kỳ" → "Kỳ đang được giữ: đã gửi yêu cầu giải phóng tới bộ phận tính lương"; kỳ vẫn "Đang giữ". Màn hình bảng lương không hiển thị yêu cầu này (tab "Yêu cầu mở khóa" trống) | (BA-09) | R2-31-G12-reopen-held.png, R2-32-unlock.png |
| E2E-33R (G12c) | hr.admin | PASS | Từ chối → bảng lương "Bị từ chối" ("Người duyệt đã từ chối bảng lương: hãy sửa và tính lại."). Hold được nhả. Vì còn yêu cầu giải phóng từ E2E-33G nên kỳ **tự mở lại** ("Đang mở") và bảng lương báo dữ liệu công đã đổi | (BA-09) | R2-33-reject-task.png, R2-34-after-reject-periods.png, R2-34-run-after-reject.png |
| E2E-33C | admin | PASS | Chốt lại → v3 (19:49); tính lại #3 → số liệu A/B giống #2; gửi duyệt lại "Đã gửi duyệt" | – | R2-35-reclose.png, R2-36-recalc.png, R2-37-submit.png |
| E2E-34 | hr.admin | PASS | Duyệt **không lỗi**; "Đã duyệt 19:50". Tóm tắt việc chỉ có "Kỳ: 2026-11 · Loại bảng lương: REGULAR · Tổng thực lĩnh: 74.975.200 · Số nhân viên: 3", cột Nhân viên "—": không biết bảng lương của nhóm nào | **FE-BUG-037** | R2-38-approve-inbox.png, R2-38-approve-after.png, R2-39-run-approved.png |
| E2E-34L | admin | PASS | Danh sách kỳ: SGN 11/2026 **"Đã khóa kỳ"**, phiên bản 3 (BA-07 đạt) | – | R2-39-locked-periods.png |
| E2E-35 | admin | PASS | Phát hành → "Đã công bố 3 phiếu (3 phiếu cần in, 0 lỗi)". Thực lĩnh A 51.033.200, B 5.470.000, Yến 18.472.000 | – | R2-52-payslips-dialog.png, R2-52-payslips.png |
| E2E-36 | admin | PASS | Ngày công hưởng lương 23; tổng 58.730.000; BH 5.046.000; TNCN 2.650.800; thực lĩnh 51.033.200; tỷ lệ 8 % / 1,5 % / 1 %, DN 0,5 % / 2 %; "Lũy kế năm 2026". Còn "Thuế TNCN · PROGRESSIVE", "ANNUAL (2026)" | (FE-BUG-011, 033) | R2-53-payslip-A.png |
| E2E-37 | admin | PASS (workaround) | Lần 1: ô "Tài khoản chi" không có lựa chọn → 422 `payer-account-required`, UI tiếng Việt "Chọn tài khoản chi (nhóm trả lương chưa có)". Không có UI để thêm tài khoản (FE-BUG-031). **Workaround:** `POST /api/v1/core/legal-entities/01a24620-…/bank-accounts` (VCB, SALARY, mặc định, ACTIVE) → 201. Lần 2: file #1 VCB_SALARY_CSV v1, TK chi ****1921, 2 dòng, 69.505.200 | FE-BUG-031 | R2-54-bankfile-dialog.png, R2-54-bankfile.png, R2-54-bankfile.csv |
| E2E-38 | admin | FAIL | Bút toán GL1 ngày 30/11/2026, **cân 190.060.000 / 190.060.000**. Tài khoản 6421 / 3341 / 3335 / 3382 / 3383 / 3384 / 3386 / 1121 đúng cấu trúc TT 99/2025 `[verify-legal]`. Còn lỗi: cột "Trung tâm chi phí" và "Đơn vị" trống; "Khoản lương" và "Diễn giải" là mã (HI_EE, NET_PAY…); nút "Cancel" | FE-BUG-029, 019 (GL), 012 | R2-55-gl-dialog.png, R2-55-gl.png |
| E2E-38b (G14) | admin | PASS | D02-LT 11/2026 #1, TC7901C, mẫu QD-595-2017-sua-doi-2023, 2 dòng: NV00020 TM 11/2026 mức đóng mới 46.800.000; NV00021 TM 11/2026 12.000.000. Cột Biến động "INCREASE" chưa dịch; Loại BH dính liền "BHYTTNLĐ-BNNBHXHBHTN" | **FE-BUG-034** (BA-10) | R2-51-G14-form.png, R2-51-G14.png, R2-51-G14-detail.png |
| E2E-39 | employee | PASS | `/payroll/me/payslips`: cột "Thực lĩnh" có 26.340.143 (11/2026); cột cuối có tiêu đề "Ghi chú" | – | R2-46-018.png |

### Giai đoạn 5: Ca BA bổ sung, đối chiếu chéo, i18n

| Step | Vai trò | Kết quả | Thực tế | Lỗi | Bằng chứng |
|---|---|---|---|---|---|
| G1 | admin | PASS | A: thu nhập tính thuế 30.754.000 qua 3 bậc → 2.650.800, khớp tính tay (E2E-31A) | – | R2-28-NV00020.png |
| E2E-G3 | admin | PASS | HQ 11/2026, NV00008 Smith John: chịu thuế 96.000.000; PIT FLAT_20 = 19.200.000; không giảm trừ; BHTN trên 90.000.000 (dưới trần 99.200.000) | – | R2-44-G3-line.png |
| G4 | admin | PASS | A: BHXH/BHYT/TNLĐ/KPCĐ trên 46.800.000 (trần); BHTN trên 60.000.000 (trần vùng I 99.200.000 không chạm) | – | R2-28-NV00020.png |
| E2E-G5 | admin | PASS | Mô phỏng A, lương 4.500.000:<br>- "Lỗi below-minimum-wage · Lương thấp hơn lương tối thiểu vùng."<br>- "Cảnh báo si-basis-raised-to-minimum · … đã nâng lên mức tối thiểu."<br>- Mức đóng 4.960.000 (vùng I).<br>Còn tồn: tên khoản khác bảng lương ("SI người lao động"); tỷ lệ "1.5% / 3%" | (FE-BUG-035, 011) | R2-43-G5-form.png, R2-43-G5.png |
| G7 | admin | PASS | B vào 16/11: phân đoạn 16–30/11, 12/24 công → 6.000.000 (E2E-31B) | – | R2-28-NV00021.png |
| G12 | admin, hr.admin | PASS | E2E-22G, E2E-33G, E2E-33R, E2E-34L đều đạt | (BA-09) | xem các bước |
| E2E-40 | admin | FAIL | Chuyển EN → UI EN; F5 → trở về VI ("TIỀN LƯƠNG"); điều hướng tiếp vẫn VI | FE-BUG-017 | R2-47-017-after-reload.png |
| E2E-42 | admin | PASS | People 60.000.000 GROSS = đơn giá 2.500.000 × 24 (ngày công chuẩn); mức đóng BH = min(60.000.000; 46.800.000) | – | R2-16A.png, R2-28-NV00020.png |
| E2E-43 | admin | PASS | WORKED_DAYS A 23 = BASE_SALARY 23 = "Ngày công hưởng lương 23"; B 12 = 12 | – | R2-26.png, R2-28-*.png, R2-53-payslip-A.png |
| E2E-44 | admin | PASS | CSV dòng 2: `007205192111, PHAM KIEM THU A051921, VCB, 51033200` = thực lĩnh A. Tổng file 69.505.200 = 74.975.200 − 5.470.000 (B không có TK) | – | R2-54-bankfile.csv |
| E2E-45 | admin | PASS | Nợ = Có = 190.060.000; Có 3335 = 2.768.800 = tổng TNCN; Có 1121 = 74.975.200 = tổng thực lĩnh, **lớn hơn** tổng file chi 69.505.200 | (BA-06) | R2-55-gl.png |
| E2E-46 | admin | FAIL | Giảm trừ gia cảnh 21.700.000 đúng (1 người phụ thuộc). Nhưng thu nhập tính thuế 34.733.200 = (57.500.000 + 4.500.000) − (5.046.000 + 520.800) − 21.700.000: mô phỏng **cộng dồn bảng lương đã duyệt** cùng tháng thuế 12/2026 mà không nói ra; "Chịu thuế" hiển thị 4.500.000 | FE-BUG-024 | R2-43-G5.png |

### Quan sát nghiệp vụ (để BA xem xét)

- **BA-08 (mới) – FIXED_DAYS 24 lớn hơn số công theo lịch tháng 11.**
  - Lịch `SGN_T2_T7` tháng 11/2026 chỉ có 23 công: 21 ngày thường + 4 sáng thứ Bảy × 0,5.
  - Vì vậy NV đi làm đủ lịch chỉ nhận 23/24 lương: A nhận 57.500.000 thay vì 60.000.000; Yến cũng 20 + 3 = 23/24.
  - Cần BA chốt: chấp nhận theo phương pháp, hay trả đủ lương khi đi làm đủ lịch (BR-PAY-022)?
- **BA-04 (lặp lại) – ALW_LUNCH không chia theo công.**
  - ALW_LUNCH 730.000 trả đủ cho B, dù B chỉ có 12/23 công.
  - A không có dòng MEAL_ELIGIBLE_DAYS, vì điều chỉnh bằng ký hiệu cho giờ làm = 0.
- **BA-06 (lặp lại) – Có 1121 lớn hơn tổng file chi.** GL ghi Có 1121 toàn bộ thực lĩnh 74.975.200, gồm 5.470.000 của B, người không có trong file chi lương.
- **BA-09 (mới) – Yêu cầu giải phóng kỳ của T&A không hiện ở Payroll.**
  - Khi kỳ đang giữ, yêu cầu giải phóng chỉ đi dưới dạng thông báo. Bảng lương không hiện yêu cầu này: tab "Yêu cầu mở khóa" chỉ dành cho bảng lương đã duyệt.
  - Khi bảng lương bị từ chối, kỳ công tự mở lại do yêu cầu còn treo. Người tính lương không thấy lý do trên màn hình bảng lương.
  - Hành vi đúng theo BR-ATT-087. Cần BA xem có cần hiển thị không.
- **BA-10 (mới) – Mức đóng trên D02-LT.** D02-LT ghi "Mức đóng mới" của A là 46.800.000 (đã áp trần), không phải lương BHXH 60.000.000. Cần đối chiếu mẫu VSS: cột tiền lương khai là lương thực hay mức đã áp trần `[verify-legal]`.
- B vào làm 16/11 vẫn đóng BH đủ tháng trên 12.000.000. Số ngày không làm việc trước khi vào làm là 12 công < 14, nên phù hợp BR-PAY-043.

## Bảng hồi quy (lỗi đã sửa ở P1)

| Lỗi | Kết luận | Bằng chứng / ghi chú |
|---|---|---|
| FE-BUG-002 (500 khi duyệt bước cuối) | **Đã sửa** | 8 lần duyệt bước cuối không lỗi: hire ×2, TK ngân hàng 2 bước, người phụ thuộc, bảng lương (từ chối + duyệt), đơn nghỉ, OT. Cả lần chạy **0 phản hồi 5xx** (`raw-events.jsonl`). R2-12A-after.png, R2-17bA-after.png, R2-17cA-after.png, R2-38-approve-after.png, R2-42a-after.png, R2-42b-after.png |
| FE-BUG-003 (BANK_MISSING sai) | **Đã sửa** | Chỉ NV00021 (không có TK) bị báo; A (TK duyệt, hiệu lực 01/11) và Yến không. R2-28-exceptions.png |
| FE-BUG-004 (tỷ lệ BH làm tròn) | **Đã sửa** | Dòng lương và phiếu: 8 %, 1,5 %, 1 %, 17 %, 3 %, 0,5 %, 2 %. R2-28-NV00020.png, R2-53-payslip-A.png. Bảng "Các khoản bảo hiểm" của mô phỏng có định dạng khác, ghi thành lỗi mới FE-BUG-035 |
| FE-BUG-005 (UUID ở Kết quả chấm công) | **Đã sửa** | "NV00020 – Phạm Kiểm Thử A051921"… R2-26.png |
| FE-BUG-006 (UUID ở danh sách đơn nghỉ) | **Đã sửa** | R2-40c-leave-list.png |
| FE-BUG-007 (một phần: nhóm trả lương ở danh sách kỳ) | **Sửa một phần** | Cột hiển thị "SGN_MONTHLY – Lương tháng - Văn phòng Sài Gòn". Bộ lọc vẫn là ô nhập "Mã nhóm trả lương (UUID)" (đúng như dev ghi "còn mở"). R2-49-007.png, R2-32-unlock-periods.png |
| FE-BUG-009 (hộp việc không biết của ai) | **Sửa một phần** | Đã có cột / tóm tắt "NV – Họ tên" cho hire, TK ngân hàng, người phụ thuộc, nghỉ, OT. Còn tồn:<br>- Giá trị thô: "Channel: HR", "Cách chia lương: REMAINDER", "Ngân hàng: VCB", "Loại nghỉ: PERSONAL_UNPAID", "Buổi kết thúc: FULL", "Thao tác: REGISTER", "Hình thức tiếp nhận: NEW", "Loại hợp đồng: DEFINITE".<br>- Tháng dạng ISO "2038-05".<br>- Nhãn tiếng Anh "Legal ground code", "Action code".<br>- Drawer "Xử lý việc" vẫn chỉ có "Người yêu cầu: owner@…".<br>R2-17b-inbox-mgr.png, R2-17b-inbox-hr.png, R2-42-inbox.png. Phê duyệt bảng lương tách thành FE-BUG-037 |
| FE-BUG-010 (thông điệp server tiếng Anh) | **Đã sửa** | Mọi thông điệp gặp đều tiếng Việt: cảnh báo khung lương, điều kiện người phụ thuộc, BANK_MISSING, `run-stale`, `payer-account-required`, `insufficient-balance`, `below-minimum-wage`, `si-basis-raised-to-minimum`. R2-11A-result.png, R2-18bA-form.png, R2-28-exceptions.png, R2-22-G12-submit-open.png, R2-40a-preview.png, R2-43-G5.png |
| FE-BUG-011 (một phần: mức BLOCK/WARN, trạng thái tiếp nhận) | **Sửa một phần** | Đã dịch: trạng thái / dữ liệu thiếu của tiếp nhận; mức "Cảnh báo" / "Lỗi" / "Chặn". Còn thô:<br>- Hồ sơ: EMPLOYEE, OFFICIAL, APPROVED, FIRST_CONTRACT / EACH_EMPLOYER, NOT_NEEDED, HIRE, Nguồn APP.<br>- TK ngân hàng: PENDING_VERIFICATION.<br>- Bảng lương: tab Chấm công "PERIOD REGULAR NONE", BH "CONTRIBUTE", "PROGRESSIVE" / "FLAT_20", mã "ATTENDANCE_REOPENED" dưới thông điệp.<br>- Kỳ công: checklist "NOT_PROCESSED".<br>- Mô phỏng: "salary-overridden · attendance-overridden · tax-residency-unknown: RESIDENT assumed · no-salary-structure".<br>- Phiếu: "ANNUAL (2026)" |
| FE-BUG-014 (hình thức đồng ý OT) | **Đã sửa** | Hộp thoại bắt chọn "Văn bản có chữ ký" / "Quản lý ghi nhận"; chi tiết ghi "Văn bản có chữ ký". R2-41b-consent.png, R2-41b.png |
| FE-BUG-018 (ESS thiếu thực lĩnh) | **Đã sửa** | 26.340.143; cột "Ghi chú" có tiêu đề. R2-46-018.png |
| FE-BUG-019 (một phần: tên khoản hệ thống) | **Sửa một phần** | Dòng lương và phiếu có tên tiếng Việt: "Lương cơ bản theo ngày công", "BHXH người lao động", "BH tai nạn lao động, bệnh nghề nghiệp", "Kinh phí công đoàn". Còn tồn:<br>- Bút toán GL: cột "Khoản lương" / "Diễn giải" vẫn là mã (R2-55-gl.png).<br>- Mô phỏng dùng tên khác: "SI người lao động", "OA_OD người sử dụng lao động" (R2-43-G5.png, ghi ở FE-BUG-035) |
| FE-BUG-030 (một phần: dòng thông tin) | **Không kiểm được** | Không có bảng lương nào của lần chạy (SGN 11/2026, HQ 11/2026) có dòng `kind = INFORMATION` / UNPAID_DEDUCTION. Muốn có dòng này cần nghỉ không lương trong kỳ, mà kỳ 12/2026 không được chốt |

## Trạng thái các lỗi còn mở

| Lỗi | Trạng thái vòng 2 | Ghi chú / bằng chứng |
|---|---|---|
| FE-BUG-001 | Chưa sửa | R2-45-001-fresh.png |
| FE-BUG-008 | Chưa sửa | Chi tiết OT "Quy trình duyệt 01a2464b-95d9-74ee-b824-37de6cd267a3". R2-41b.png |
| FE-BUG-012 | Chưa sửa | "(optional)", "Select date", "Select month", "Start date / End date", nút "Cancel" (hộp thoại tạo bút toán). R2-55-gl-dialog.png, R2-49-007.png |
| FE-BUG-013 | Chưa sửa (nhãn) | "Giảm trừ đến tháng (optional)", "Hồ sơ chứng minh (optional)". Không kiểm lại nhánh để trống |
| FE-BUG-015 | Không kiểm lại | Theo BA, vòng 2 dùng CCCD làm MST cá nhân |
| FE-BUG-016 | Chưa sửa | R2-48-016-legal-values.png |
| FE-BUG-017 | Chưa sửa | R2-47-017-after-reload.png |
| FE-BUG-020 | Không kiểm lại | Cần tạo bảng lương mới. Bảng lương 11/2026 đều đã có; không được tạo bảng lương 12/2026 |
| FE-BUG-021 | Chưa sửa | 14 lần 403 `GET /core/process-types` khi manager.sales mở hộp việc |
| FE-BUG-022 | Chưa sửa | 2 lần 404 `contracts/current` (A, B) |
| FE-BUG-023 | Không áp dụng | Phiếu 11/2026 (chi 05/12, tháng thuế 12/2026) ghi "Lũy kế năm 2026", nhất quán. Không có phiếu 12/2026 để kiểm |
| FE-BUG-024 | Chưa sửa | E2E-46. R2-43-G5.png |
| FE-BUG-025, 027 | Không kiểm lại | Ngoài phạm vi vòng 2 |
| FE-BUG-026 | Chưa sửa | Chọn đơn vị SGN-SALES không gợi ý địa điểm / TTCP |
| FE-BUG-028 | Chưa sửa | Console: `addonAfter` deprecated, `destroyInactiveTabPane` deprecated, `rowKey` index, "There may be circular references" |
| FE-BUG-029 | Chưa sửa | R2-55-gl.png |

## Defect log (lỗi mới)

| ID | Tiêu đề | Mức độ (đề xuất) | Step | Vai trò | Route | Các bước tái hiện | Mong đợi | Thực tế | Bằng chứng |
|---|---|---|---|---|---|---|---|---|---|
| FE-BUG-031 | Không có màn hình quản lý tài khoản ngân hàng chi lương của pháp nhân; nhóm trả lương không có TK chi thì không tạo được file chi lương bằng UI | Major | E2E-10a, E2E-37 | admin | `/core/legal-entities/{id}`, `/payroll/bank-files`, form nhóm trả lương | 1. Mở pháp nhân SGN: không có khu vực tài khoản ngân hàng. 2. File chi lương › Tạo file cho SGN 11/2026: ô "Tài khoản chi" trống. 3. Bấm Tạo | Thêm / sửa TK chi (mục đích SALARY / SI / TAX…) ngay ở pháp nhân (BR-CORE-110); chọn được TK ở nhóm trả lương và file chi | Frontend chỉ có `GET /core/legal-entities/{id}/bank-accounts` (`payroll/common/outputs.tsx`, `pay-groups/api.ts`). Backend có `POST`/`PUT` (`LegalEntityBankAccountController`) nhưng không màn hình nào gọi. 422 `payer-account-required`. Chỉ đi tiếp được bằng gọi API trực tiếp | R2-54a-le-no-bank-ui.png, R2-54-bankfile-dialog.png, `raw-events.jsonl` (step R2-37, R2-37a-api) |
| FE-BUG-032 | Dòng lương (drawer bảng lương) và mô phỏng: cột "Số lượng" của các dòng BH và TNCN hiển thị số không định dạng | Minor | E2E-31A, E2E-G5 | admin | `/payroll/runs/{id}` (drawer NV), `/payroll/simulation` | Mở dòng NV00020 của SGN 11/2026 | "46.800.000", "30.754.000" (hoặc ghi rõ "Mức đóng" / "Thu nhập tính thuế") như phiếu lương | "46800000", "60000000", "30754000"; ở mô phỏng "4960000", "34733200". Phiếu lương lại định dạng đúng | R2-28-NV00020.png, R2-43-G5.png, R2-53-payslip-A.png |
| FE-BUG-033 | Số ngày phép năm còn lại trên phiếu lương (2) mâu thuẫn số dư T&A (0); đơn phép năm bị từ chối | Minor (cần BA) | E2E-27a, E2E-36 | admin | `/payroll/payslips`, `/attendance/leave-requests` | 1. Mở phiếu 11/2026 của NV00020: "Số ngày phép còn lại ANNUAL (2026): 2". 2. Tạo đơn phép năm 1 ngày 08/12/2026 → Xem trước → Gửi | Hai nơi cùng một số dư (hoặc phiếu ghi rõ là số dự kiến / tích lũy đến cuối năm) | Xem trước "Còn lại sau khi nghỉ −1 · không đủ số dư phép"; 409 `insufficient-balance` "Leave year 2026: 0 days available" | R2-53-payslip-A.png, R2-40a-preview.png |
| FE-BUG-034 | Tờ khai D02-LT: cột "Loại bảo hiểm" dính liền không phân cách; "Biến động" hiển thị mã thô | Trivial | E2E-38b | admin | `/payroll/si-declarations` › Xem | Sinh D02-LT SGN 11/2026 → Xem | "BHXH, BHYT, BHTN, TNLĐ-BNN"; "Tăng mới" (i18n có sẵn `change.HIRE`) | "BHYTTNLĐ-BNNBHXHBHTN"; "INCREASE" | R2-51-G14-detail.png |
| FE-BUG-035 | Mô phỏng phiếu lương: tên khoản BH và định dạng tỷ lệ khác bảng lương / phiếu lương | Minor | E2E-G5 | admin | `/payroll/simulation` | Mô phỏng NV00020 SGN 11/2026 | Cùng tên và định dạng với bảng lương: "BHXH người lao động", "BH tai nạn lao động, bệnh nghề nghiệp", "1,5 %" | Dòng lương: "SI người lao động", "HI người lao động", "OA_OD người sử dụng lao động". Bảng "Các khoản bảo hiểm": "1.5% / 3%", "0% / 0.5%" (dấu chấm, không khoảng trắng) | R2-43-G5.png, R2-28-NV00020.png |
| FE-BUG-036 | Bảng công: ngày trước ngày vào làm hiển thị "Loại ngày: Ngày nghỉ hằng tuần" cho cả ngày thường | Trivial | E2E-23 | admin | `/attendance/timesheets` | SGN, 01–30/11, tính lại; xem NV00021 (vào 16/11) | Loại ngày theo lịch (Ngày làm việc), tình trạng "Chưa / không còn làm việc"; hoặc để trống | 02–13/11 (thứ Hai–thứ Sáu) "Ngày nghỉ hằng tuần · Chưa / không còn làm việc · NE" | R2-23-recompute.png |
| FE-BUG-037 | Hộp việc: tóm tắt phê duyệt bảng lương không cho biết nhóm trả lương / pháp nhân | Minor | E2E-33R, E2E-34 | hr.admin | `/core/workflow/tasks` | Gửi duyệt SGN 11/2026 khi MFG 11/2026 cũng đang chờ duyệt; mở hộp việc hr.admin | Tóm tắt có "SGN_MONTHLY – … · 11/2026 · Định kỳ" | Hai việc "Phê duyệt bảng lương" giống nhau ("Kỳ: 2026-11 · Loại bảng lương: REGULAR · Số nhân viên: 3"), cột Nhân viên "—". Chỉ phân biệt được qua tổng thực lĩnh (21.749.185 và 74.975.200) | R2-33-inbox.png, R2-38-approve-inbox.png |

## Các bước / ca không thực hiện

| Bước / ca | Trạng thái | Lý do |
|---|---|---|
| E2E-01…E2E-10 (Core) | Không chạy lại | Không có thay đổi P1 ở Core; vòng 1 đã PASS. Chỉ bổ sung E2E-10a |
| E2E-39b (ESS của NV mới) | Không thực hiện | Tiếp nhận không tạo tài khoản đăng nhập (BA-03). ESS kiểm bằng `employee` (E2E-39) |
| E2E-41 (hr.viewer) | Không chạy lại | Ngoài phạm vi hồi quy P1 |
| G2 – nhiều lần chi trả trong tháng thuế | Không thực hiện | Cần thêm một bảng lương ngoài kỳ trong tháng thuế 12/2026. Tránh tạo thêm bảng lương; chỉ quan sát gián tiếp qua mô phỏng (FE-BUG-024) |
| G6 – ≥ 14 ngày không lương / thai sản | Không thực hiện | Cần nghỉ không lương ≥ 14 ngày trong kỳ đang tính. Kỳ 11/2026 của NV mới đã dùng cho luồng chính; không chốt kỳ 12/2026 |
| G8 – NV lương NET | Không thực hiện | Cần NV NET thứ ba trong SGN 11/2026; ưu tiên thời gian cho G12 |
| G9 – OT ngày nghỉ / lễ / đêm, vượt 40 h | Không thực hiện | OT chỉ tạo được ở tháng 12 (không chốt). OT tháng 11 phải mở lại kỳ lần nữa |
| G10 – nghỉ ốm / phép có lương | Không thực hiện | Lý do như G9. Phép năm của A còn 0 ngày (FE-BUG-033) |
| G11 – hồi tố | Không thực hiện | Cần sửa lương / công sau duyệt rồi tính kỳ sau (12/2026). Không được chạy lương 12/2026 |
| G12 – mở khóa bảng lương đã duyệt cần người duyệt thứ hai | Không thực hiện | Sẽ mở lại bảng lương SGN đã duyệt, làm mất trạng thái cuối của luồng chính |
| G13 – nghỉ việc / quyết toán | Không thực hiện | Ngoài phạm vi vòng 2; cần kỳ lương sau |
| G15 – nhóm trả lương mật | Không thực hiện | Không có nhóm mật trong dữ liệu mẫu và không có user kiểm thử tương ứng |
| G16 – PDF phiếu lương có mật khẩu | Không thực hiện | Cần ESS và e-mail của NV mới (không có tài khoản, không có e-mail: phiếu A gửi lỗi "Không có địa chỉ e-mail") |

## So sánh với vòng 1

| Chỉ tiêu | Vòng 1 (HQ 12/2026, chốt sớm) | Vòng 2 (SGN 11/2026, sau P1) |
|---|---|---|
| Số bước / PASS / FAIL / BLOCKED | 60 / 42 / 17 / 1 | 57 / 50 / 7 / 0 |
| Phản hồi HTTP 5xx | 3 (duyệt bước cuối) | 0 |
| Lỗi HTTP 4xx ngoài ý muốn | 403 process-types, 404 contracts/current, 422 bank-files | 403 process-types (14), 404 contracts/current (2). Các 409 / 422 còn lại là kiểm tra nghiệp vụ đúng (`run-stale`, `insufficient-balance`, `payer-account-required`) |
| Số liệu NV mới | Đúng theo dữ liệu, nhưng kỳ chốt sớm (3/23 công) | Đúng tính tay cả tháng (A) và vào giữa tháng (B), gồm trần BH, 1 người phụ thuộc, thuế vượt 2 bậc |
| Close hold | Chỉ happy path | Happy path + gửi duyệt khi kỳ mở (bị chặn) + mở lại khi đang giữ (chặn, gửi yêu cầu) + từ chối (nhả hold) + duyệt (khóa kỳ) |
| Lỗi đã ghi | 30 (Major 10, Minor 16, Trivial 4) | 13 lỗi P1: 8 đã sửa, 4 sửa một phần, 1 không kiểm được. Lỗi mới 7 (Major 1, Minor 4, Trivial 2) |
| Lỗi Major còn mở | 10 | FE-BUG-013 (nhãn), 017, 031 (mới); 009 sửa một phần |
| Ca BA | – | G1, G3, G4, G5, G7, G12, G14 PASS; BA-07 PASS; thêm BA-08, BA-09, BA-10 |
