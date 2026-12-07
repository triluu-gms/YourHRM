# E2E-CORE-PAY-001 – Kịch bản kiểm thử đầu-cuối: Core → People → Chấm công → Tính lương (phiên bản 2)

## Lịch sử thay đổi

| Phiên bản | Ngày | Thay đổi |
|---|---|---|
| 1 | 05/12/2026 | Bản đầu. Nhân viên mới vào làm 01/12/2026 thuộc HQ, kỳ lương 12/2026 (chốt công sớm có miễn trừ). Kết quả: [E2E-CORE-PAY-001-results.md](E2E-CORE-PAY-001-results.md) |
| 2 | 05/12/2026 | **Đổi sang kỳ đã qua 11/2026.** Không chốt công và không chạy lương kỳ 12/2026 (tránh lỗi BA-01: chốt trước ngày kết thúc kỳ). Hai nhân viên mới thuộc nhóm `SGN_MONTHLY`, bảng lương 11/2026 của nhóm này chưa duyệt: **A** vào làm 01/11/2026 (đủ tháng, lương cao), **B** vào làm 16/11/2026 (vào giữa tháng, chưa có tài khoản ngân hàng). Công tháng 11 được đưa vào bằng đường được hỗ trợ: mở lại kỳ có lý do → tính lại bảng công → HR điều chỉnh hàng loạt có lý do → chốt lại → Kết quả chấm công phiên bản mới.<br>**Chỉnh theo BA review** ([E2E-CORE-PAY-001-ba-review.md](E2E-CORE-PAY-001-ba-review.md)):<br>- Kỳ vọng ghi số tiền cả tháng theo phương pháp ngày công chuẩn của nhóm (`FIXED_DAYS` 24).<br>- MST cá nhân dùng số CCCD 12 số.<br>- `ALW_PHONE` miễn thuế theo preset "khoán theo quy chế".<br>- Bút toán dẫn chiếu **TT 99/2025**, không dẫn TT200.<br>- Bổ sung kiểm tra trạng thái kỳ công sau khi duyệt (BA-07).<br>**Bổ sung ca BA:** G1 (biểu lũy tiến), G3 (không cư trú 20 %), G4 (trần BH), G5 (lương tối thiểu vùng), G7 (vào giữa tháng), G12 (nhánh từ chối của close hold), G14 (D02-LT tăng mới). Các ca G khác ghi KHÔNG THỰC HIỆN kèm lý do ở file kết quả.<br>**Hồi quy:** kiểm lại các lỗi đã sửa 002, 003, 004, 005, 006, 007 (một phần), 009, 010, 011 (một phần), 014, 018, 019, 030 (một phần). Kiểm lại các lỗi còn mở. Kết quả: [E2E-CORE-PAY-001-results-r2.md](E2E-CORE-PAY-001-results-r2.md) |

## Thông tin chung

| Mục | Nội dung |
|---|---|
| Mã kịch bản | E2E-CORE-PAY-001 (v2) |
| Mục tiêu | Đưa **nhân viên mới** đi trọn một chu kỳ 11/2026 trên frontend: tiếp nhận và hồ sơ (People) → công tháng 11 qua mở lại kỳ, điều chỉnh, chốt lại (T&A) → tính lại, gửi duyệt, giữ kỳ, từ chối, duyệt, khóa kỳ, phiếu lương, file ngân hàng, bút toán, D02-LT (Payroll). Đối chiếu số liệu giữa các màn hình. Kiểm hồi quy các lỗi vòng 1 |
| Môi trường | Frontend http://localhost:8081, backend http://localhost:8080, Keycloak http://localhost:8180. Dữ liệu mẫu `scripts/sample-data`: 11/2026 HQ đã duyệt và khóa kỳ, MFG đã gửi duyệt, **SGN đã tính (chưa duyệt)**; 12/2026 đang mở |
| Ngày chạy | 05/12/2026 |
| Quy ước dữ liệu | Mã chạy `E2E-R2-<MMDDHHmm>` (lần chạy: `E2E-R2-12051921`, hậu tố `051921`) |
| Tài khoản | `admin`/`admin_dev` (chủ tenant); `hr.admin`/`Hr@12345` (duyệt HR, duyệt bảng lương); `manager.sales`/`Mgr@12345` (Lê Thị Mai, quản lý trực tiếp SGN-SALES); `employee`/`employee_dev` (ESS Nguyễn Văn An) |
| Ràng buộc | Không chốt công / không chạy lương 12/2026. Không sửa code, không reset, không seed, không khởi động lại dịch vụ |

## Dữ liệu kiểm thử

| Trường | Nhân viên A | Nhân viên B |
|---|---|---|
| Pháp nhân / nhóm trả lương | SGN – YourHRM SGN / `SGN_MONTHLY` | như A |
| Ngày vào làm | **01/11/2026** | **16/11/2026** (giữa tháng) |
| Họ tên / ngày sinh / giới tính | Phạm Kiểm Thử A051921 / 20/07/1996 / Nữ | Võ Kiểm Thử B051921 / 02/02/1997 / Nam |
| CCCD = MST cá nhân / mã số BHXH | `079196051921` / `7905192131` | `079197051921` / `7905192147` |
| Phân công | SGN-SALES, SALES_EXEC, ngạch G5, HCM-HO (vùng I), CC-SGN, QLTT Lê Thị Mai, FTE 1, OFFICIAL | như A, ngạch G2 |
| Hợp đồng | HĐLĐ xác định thời hạn 01/11/2026 – 31/10/2027, ký 01/11/2026 | 16/11/2026 – 15/11/2027, ký 16/11/2026 |
| Lương thỏa thuận | GROSS, cơ bản **60.000.000**, lương BHXH 60.000.000, `ALW_LUNCH` 730.000, `ALW_PHONE` 500.000 | GROSS, cơ bản 12.000.000, lương BHXH 12.000.000, `ALW_LUNCH` 730.000 |
| Địa chỉ | Thường trú 45 Lê Lợi, Phường Bến Thành, TP HCM, từ 01/11/2026 | – |
| Tài khoản ngân hàng | Vietcombank `0072051921 11`, chủ TK `PHAM KIEM THU A051921`, hiệu lực 01/11/2026, duyệt 2 bước | **Không có** (kiểm BANK_MISSING) |
| Người phụ thuộc | Con Phạm Gia Hân E2E, sinh 10/05/2020, giảm trừ **11/2026 – 05/2038**, có hồ sơ chứng minh | – |
| Công tháng 11 | Đủ lịch `SGN_T2_T7`: 21 ngày thường × 1 + 4 sáng thứ Bảy × 0,5 = **23 công** | 16–30/11: 11 ngày thường + 2 sáng thứ Bảy × 0,5 = **12 công** |
| Nghỉ / OT (chỉ để hồi quy, tháng 12, không chốt) | Nghỉ việc riêng không lương 08/12/2026; OT 09/12/2026 17:30–19:30 | – |

### Tham số pháp lý dùng để tính kỳ vọng (gói dev v1, 2026)

- Giảm trừ gia cảnh: bản thân 15.500.000; người phụ thuộc 6.200.000 mỗi người.
- Biểu thuế lũy tiến 5 bậc: 5 / 10 / 20 / 30 / 35 %, ngưỡng 10 / 30 / 60 / 100 triệu.
- Bảo hiểm người lao động: BHXH 8 %, BHYT 1,5 %, BHTN 1 %.
- Bảo hiểm doanh nghiệp: BHXH 17 %, BHYT 3 %, BHTN 1 %, TNLĐ-BNN 0,5 %, KPCĐ 2 %.
- Trần đóng:
  - BHXH/BHYT: 20 × mức tham chiếu 2.340.000 = **46.800.000**.
  - BHTN: 20 × lương tối thiểu vùng I 4.960.000 = **99.200.000**.
- Lương tối thiểu vùng: I 4.960.000; II 4.410.000; III 3.860.000; IV 3.450.000.
- Miễn thuế ăn ca 730.000 mỗi tháng.
- `ALW_PHONE` là khoản khoán theo quy chế, cấu hình miễn thuế.

### Kết quả mong đợi (tính tay) – SGN 11/2026, phương pháp `FIXED_DAYS` = 24

| Chỉ tiêu | A (đủ tháng) | B (vào 16/11) | Cách tính |
|---|---|---|---|
| Đơn giá ngày | 2.500.000 | 500.000 | Lương cơ bản / 24 |
| Ngày công hưởng lương | 23 | 12 | Theo Kết quả chấm công (lịch tháng 11 chỉ có 23 công, xem BA-08) |
| BASE_SALARY | **57.500.000** | **6.000.000** | Đơn giá × ngày công. Nếu nhóm trả đủ tháng khi đi làm đủ lịch thì A = 60.000.000 (cần BA chốt) |
| ALW_LUNCH / ALW_PHONE | 730.000 / 500.000 | 730.000 / – | Không chia theo ngày theo cấu hình hiện tại (BA-04) |
| Tổng thu nhập | 58.730.000 | 6.730.000 | |
| Thu nhập chịu thuế | 57.500.000 | 6.000.000 | Ăn ca ≤ 730.000 và ALW_PHONE miễn thuế |
| Mức đóng BHXH/BHYT | 46.800.000 (trần, G4) | 12.000.000 | min(lương BHXH, 46.800.000) |
| Mức đóng BHTN | 60.000.000 | 12.000.000 | min(lương BHXH, 99.200.000) |
| BH NLĐ | 3.744.000 + 702.000 + 600.000 = **5.046.000** | 960.000 + 180.000 + 120.000 = **1.260.000** | |
| Giảm trừ gia cảnh | 15.500.000 + 6.200.000 × 1 = **21.700.000** | 15.500.000 | |
| Thu nhập tính thuế | **30.754.000** | 0 (âm) | Chịu thuế − BH NLĐ − giảm trừ |
| Thuế TNCN (G1) | 500.000 + 2.000.000 + 754.000 × 20 % = **2.650.800** | 0 | Lũy tiến từng phần, vượt 2 bậc |
| Thực lĩnh | **51.033.200** | **5.470.000** | Tổng thu nhập − BH NLĐ − TNCN |
| BH + KPCĐ doanh nghiệp | 7.956.000 + 1.404.000 + 600.000 + 234.000 + 936.000 = **11.130.000** | 23,5 % × 12.000.000 = **2.820.000** | |
| Chi phí doanh nghiệp | 69.860.000 | 9.550.000 | |
| Ngoại lệ | Không | `BANK_MISSING` (Cảnh báo) | |
| File chi lương | 1 dòng 51.033.200 | Không có dòng | |

## Giai đoạn 0 – Truy cập

| Step ID | Vai trò / login | Màn hình / route | Thao tác | Dữ liệu | Kết quả mong đợi |
|---|---|---|---|---|---|
| E2E-00 | (chưa đăng nhập) | `/` → `/login` | Mở ứng dụng trong trình duyệt mới | – | Trang đăng nhập **không** báo "phiên làm việc đã hết hạn" (FE-BUG-001) |
| E2E-00b | admin | `/`, `/actuator/health` | Kiểm môi trường; kiểm bảng lương và kỳ công 11/2026 | – | Frontend và backend sống; SGN 11/2026 "Đã tính", kỳ công SGN 11/2026 "Đã chốt công" |

## Giai đoạn 1 – Core

Vòng 2 không chạy lại E2E-01…E2E-10 (Core không có thay đổi P1). Bổ sung một bước:

| Step ID | Vai trò / login | Màn hình / route | Thao tác | Dữ liệu | Kết quả mong đợi |
|---|---|---|---|---|---|
| E2E-10a | admin | Tổ chức › Pháp nhân › SGN `/core/legal-entities/{id}` | Tìm khu vực quản lý tài khoản ngân hàng chi lương của pháp nhân | Vietcombank, mục đích SALARY, mặc định | Thêm / xem được tài khoản chi lương của pháp nhân (US-CORE-005, BR-CORE-110). Tài khoản này là bên chi của file ngân hàng |

## Giai đoạn 2 – People: tiếp nhận và hồ sơ

| Step ID | Vai trò / login | Màn hình / route | Thao tác | Dữ liệu | Kết quả mong đợi |
|---|---|---|---|---|---|
| E2E-11A | admin | Nhân sự › Tiếp nhận `/people/hires/new` | Wizard: Định danh → Cá nhân → Quan hệ lao động + phân công → Hợp đồng & lương → Xem lại → Gửi | Dữ liệu A | Gửi thành công, cấp mã NV, quyết định tiếp nhận. Trạng thái, dữ liệu thiếu và cảnh báo khung lương hiển thị tiếng Việt (FE-BUG-010/011) |
| E2E-11B | admin | như trên | như trên | Dữ liệu B | như trên |
| E2E-12 | hr.admin | Việc của tôi `/core/workflow/tasks` | Phê duyệt 2 việc "Tuyển dụng" | – | Tóm tắt có "NV – Họ tên" (FE-BUG-009); không lỗi (FE-BUG-002) |
| E2E-13 | admin | Hồ sơ A | Mở | – | Đang làm việc; đúng đơn vị, chức danh, ngạch, địa điểm, QLTT; ngày vào 01/11/2026 |
| E2E-14 | admin | Hồ sơ A › Địa chỉ | Thêm thường trú | từ 01/11/2026 | Lưu thành công |
| E2E-15A | admin | Hồ sơ A › Hợp đồng › chi tiết | "Ghi nhận đã ký" + PDF | ngày ký 01/11/2026 | HĐ "Đang hiệu lực". Tab Hợp đồng không gây lỗi console (FE-BUG-022) |
| E2E-15B | admin | Hồ sơ B › Hợp đồng | như trên | ngày ký 16/11/2026 | như trên |
| E2E-16 | admin | Hồ sơ A › Lương thỏa thuận | Nhập mục đích → Xem lương | "Kiểm thử E2E" | GROSS 60.000.000, BHXH 60.000.000, ALW_LUNCH 730.000, ALW_PHONE 500.000, từ 01/11/2026 |
| E2E-17a | admin | Hồ sơ A › Tài khoản ngân hàng | Thêm tài khoản | hiệu lực 01/11/2026 | Chờ xác minh; tạo workflow 2 bước |
| E2E-17b | manager.sales | Việc của tôi | Phê duyệt bước 1 | – | Không lỗi; tóm tắt có NV (FE-BUG-002/009) |
| E2E-17c | hr.admin | Việc của tôi | Phê duyệt bước 2 | – | Không lỗi; tài khoản "Đang hoạt động" |
| E2E-18a | admin | Hồ sơ A › Gia đình | Thêm con + "Tải hồ sơ chứng minh" | PDF | Lưu, số định danh được che |
| E2E-18b | admin | Hồ sơ A › Người phụ thuộc | Đăng ký, "Kiểm tra điều kiện", Lưu | Con dưới 18, 11/2026 – 05/2038, hồ sơ chứng minh | Thông báo điều kiện bằng tiếng Việt; chờ duyệt |
| E2E-18d | hr.admin | Việc của tôi | Phê duyệt người phụ thuộc | – | "Đã duyệt" |
| E2E-19 | admin | Hồ sơ A, B | Kiểm banner "Hồ sơ còn thiếu" và tham gia bảo hiểm | – | A: không thiếu. B: chỉ thiếu "tài khoản ngân hàng". BH tham gia từ ngày vào làm |

## Giai đoạn 3 – Chấm công tháng 11/2026

| Step ID | Vai trò / login | Màn hình / route | Thao tác | Dữ liệu | Kết quả mong đợi |
|---|---|---|---|---|---|
| E2E-20 | admin | Kỳ chấm công SGN 11/2026 `/attendance/periods/{id}` | Xem chi tiết, danh mục kiểm tra | – | FIXED_DAYS 24, "Đã chốt công", phiên bản 1 |
| E2E-21 | admin | Kỳ › Rà soát / chốt / mở lại | "Mở lại kỳ" có lý do | "E2E R2: bổ sung công tháng 11…" | Kỳ "Đang mở"; ghi lại thời điểm và lý do mở lại |
| E2E-22G | admin | Chi tiết bảng lương SGN 11/2026 | **G12a**: Gửi duyệt khi kỳ công đang mở | – | Bị từ chối: thông báo tiếng Việt yêu cầu tính lại (dữ liệu công đã đổi) |
| E2E-23 | admin | Bảng công `/attendance/timesheets` | Lọc SGN, 01–30/11 → "Tính lại bảng công" cả pháp nhân | – | A và B có dòng ngày; ngày làm việc không có dữ liệu = Vắng (V); ngày trước khi vào làm của B = "Chưa / không còn làm việc" |
| E2E-24 | admin | Bảng công | Chọn 38 ngày Vắng của A và B → "Điều chỉnh hàng loạt" ký hiệu X + lý do | Lý do "nhân viên mới chưa đăng ký máy chấm công" | "Đã áp dụng 38 điều chỉnh"; ngày thường 1 công, sáng thứ Bảy 0,5 công; cờ "Đã điều chỉnh" |
| E2E-25 | admin | Kỳ › Chốt công lại | Chốt | – | Không còn điểm chặn; phát hành Kết quả chấm công **v2**, v1 bị thu hồi |
| E2E-26 | admin | Kết quả chấm công v2 | Xem các dòng | – | Cột Nhân viên "NV – Họ tên" (FE-BUG-005). A: WORKED_DAYS 23, STD_DAYS 24. B: NOT_EMPLOYED_DAYS 15 (01–15/11), STD_DAYS 12/24, WORKED_DAYS 12 |
| E2E-27a | admin | Đơn nghỉ `/attendance/leave-requests` | Tạo đơn phép năm A 08/12/2026 → Xem trước | – | Số dư khớp với số ngày phép còn lại trên phiếu lương |
| E2E-27b | admin | Đơn nghỉ | Tạo đơn nghỉ việc riêng không lương A 08/12/2026 → Gửi | – | Đơn chờ QLTT duyệt |
| E2E-27c | admin | Đơn nghỉ (danh sách) | Xem | – | Cột Nhân viên là "NV – Họ tên" (FE-BUG-006) |
| E2E-27d | manager.sales | Việc của tôi | Duyệt đơn nghỉ | – | Không lỗi; tóm tắt có NV |
| E2E-28a | admin | Làm thêm giờ `/attendance/overtime-requests` | Đăng ký OT A 09/12/2026 17:30–19:30, chưa tích đồng ý | – | Nháp, OT-WD 2 giờ |
| E2E-28b | admin | Chi tiết OT | "Ghi nhận đồng ý": chọn "Văn bản có chữ ký" → Gửi duyệt | – | Hộp thoại chỉ có "Văn bản có chữ ký" / "Quản lý ghi nhận"; chi tiết ghi đúng hình thức (FE-BUG-014) |
| E2E-28c | manager.sales | Việc của tôi | Duyệt OT | – | Không lỗi |

## Giai đoạn 4 – Tính lương 11/2026 (SGN_MONTHLY)

| Step ID | Vai trò / login | Màn hình / route | Thao tác | Dữ liệu | Kết quả mong đợi |
|---|---|---|---|---|---|
| E2E-29 | admin | Giá trị pháp lý `/payroll/legal-values` | SGN, 11/2026, thêm `salary.min_wage.monthly_by_region` | – | Giá trị đọc được (FE-BUG-016) |
| E2E-30 | admin | Bảng lương SGN 11/2026 | "Tính lại" | – | Lần tính #2, 3 NV (Yến, A, B) |
| E2E-31A | admin | Bảng lương › dòng A | Xem | – | Đúng bảng kỳ vọng A (G1, G4). Tỷ lệ 1,5 % / 0,5 % (FE-BUG-004); tên khoản tiếng Việt (FE-BUG-019) |
| E2E-31B | admin | Bảng lương › dòng B | Xem | – | Đúng bảng kỳ vọng B (G7: phân đoạn 16–30/11, 12/24) |
| E2E-32 | admin | Bảng lương › Ngoại lệ / Chấm công | Xem | – | Chỉ B có BANK_MISSING (FE-BUG-003); thông điệp tiếng Việt; tab Chấm công dùng v2 |
| E2E-33 | admin | Bảng lương | Gửi duyệt | – | "Đã gửi duyệt"; kỳ công "Đang giữ" |
| E2E-33G | admin | Kỳ công SGN 11/2026 | **G12b**: "Mở lại kỳ" khi đang giữ | Lý do | Không mở lại; hệ thống ghi yêu cầu giải phóng gửi bộ phận lương |
| E2E-33R | hr.admin | Việc của tôi | **G12c**: Từ chối bảng lương | Bình luận | Bảng lương "Bị từ chối"; hold được nhả (kỳ không còn "Đang giữ") |
| E2E-33C | admin | Kỳ công, bảng lương | Chốt lại kỳ (v3), tính lại (#3), gửi duyệt lại | – | Số liệu như lần #2 |
| E2E-34 | hr.admin | Việc của tôi | Phê duyệt bảng lương | – | Không lỗi (FE-BUG-002); "Đã duyệt" |
| E2E-34L | admin | Danh sách kỳ công | Xem SGN 11/2026 | – | **"Đã khóa kỳ"** (BA-07, BR-ATT-088) |
| E2E-35 | admin | Phiếu lương `/payroll/payslips` | Phát hành + công bố phiếu đến hạn | – | 3 phiếu; thực lĩnh A 51.033.200, B 5.470.000 |
| E2E-36 | admin | Phiếu lương A | Xem | – | Ngày công 23; khoản và tỷ lệ BH đúng; thực lĩnh = bảng lương |
| E2E-37 | admin | File chi lương `/payroll/bank-files` | Tạo file (VCB_SALARY_CSV, tài khoản chi SGN) → Tải về | – | Dòng A 51.033.200 đúng số TK; không có B; tổng = tổng thực lĩnh các NV có TK |
| E2E-38 | admin | Bút toán `/payroll/gl-journals` | Tạo bút toán | – | Cân Nợ/Có. Hạch toán theo **TT 99/2025** `[verify-legal]`: Nợ 642x / Có 3341 (lương, phụ cấp); Nợ 642x / Có 3383, 3384, 3386, 3382 (BH, KPCĐ doanh nghiệp); Nợ 3341 / Có 338x (BH NLĐ), Có 3335 (TNCN), Có 1121 (chi trả). Có trung tâm chi phí (FE-BUG-029) |
| E2E-38b | admin | Tờ khai BHXH `/payroll/si-declarations` | **G14**: Sinh D02-LT SGN 11/2026 | – | Có A và B, biến động tăng mới (TM) từ 11/2026 |
| E2E-39 | employee | `/payroll/me/payslips` | Xem danh sách | – | Cột Thực lĩnh có số (FE-BUG-018) |

## Giai đoạn 5 – Ca BA bổ sung, đối chiếu chéo, i18n

| Step ID | Vai trò / login | Màn hình / route | Thao tác | Dữ liệu | Kết quả mong đợi |
|---|---|---|---|---|---|
| E2E-G3 | admin | Bảng lương HQ 11/2026 (đã duyệt) › dòng NV00008 Smith John | Xem | – | Thuế TNCN = 20 % × thu nhập chịu thuế, không giảm trừ |
| E2E-G5 | admin | Mô phỏng `/payroll/simulation` | A, SGN 11/2026, bỏ qua bảng công, giả định lương 4.500.000 / BHXH 4.500.000 | – | Ngoại lệ tiếng Việt "Lương thấp hơn lương tối thiểu vùng" (Lỗi); mức đóng BH nâng lên 4.960.000 (vùng I) |
| E2E-40 | admin | Header › English, tải lại trang | Chuyển EN, F5, điều hướng | – | Giữ EN (FE-BUG-017) |
| E2E-42 | admin | Hồ sơ A › Lương vs dòng lương | Đối chiếu | – | 60.000.000 = đơn giá 2.500.000 × 24 (ngày công chuẩn); mức đóng BH = min(60.000.000, trần) |
| E2E-43 | admin | Kết quả chấm công vs dòng lương / phiếu | Đối chiếu | – | WORKED_DAYS A 23 = BASE_SALARY số lượng 23 = ngày công hưởng lương 23; B 12 = 12 |
| E2E-44 | admin | Bảng lương vs file ngân hàng | Đối chiếu | – | Thực lĩnh A = dòng file; tổng file = tổng thực lĩnh trừ NV không có TK |
| E2E-45 | admin | Bút toán vs bảng lương | Đối chiếu | – | Tổng Nợ = tổng Có; Có 3335 = tổng TNCN; Có 1121 = tổng thực lĩnh (BA-06) |
| E2E-46 | admin | Mô phỏng A | Đối chiếu giảm trừ gia cảnh | – | 21.700.000 = 15.500.000 + 6.200.000 × 1. Mô phỏng nêu rõ có cộng dồn bảng lương đã duyệt cùng tháng thuế hay không (FE-BUG-024) |
