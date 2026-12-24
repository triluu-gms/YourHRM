# Dữ liệu master và dữ liệu pháp lý: bản nháp (13/12/2026)

Phạm vi: rà soát BRD Phase 1 ngày 07/12/2026, mục §2 X5, §3.1 CORE-080/081/082, §3.3 ATT-002, §3.4 PAY-110 và §4 Q7/Q15/Q20. Branch `dev4/master-legal-data`.

> **Không bộ dữ liệu nào dưới đây đã được duyệt về mặt pháp lý.** Mọi dòng đều có `status = DRAFT` và cột `source`. Loader từ chối dòng DRAFT trừ khi gọi với `allowDraft` (chỉ dùng cho dev và test). Theo mặc định của Q7, dữ liệu chỉ được phát hành dưới dạng release file hoặc migration sau khi đã qua review pháp lý. Để phát hành, người ký duyệt đổi `DRAFT` thành `APPROVED` trong một commit có review, sau đó release job nạp file. Đến nay chưa có bộ nào được phát hành.

## 1. Các bộ dữ liệu

| # | Bộ dữ liệu | File (dưới `database/postgresql/release-data/`) | Số dòng | Nguồn | Trạng thái | Người ký duyệt |
|---|---|---|---|---|---|---|
| 1 | Ngày nghỉ lễ VN 2026–2030 (ATT-002) | `att/vn-public-holidays-2026-2030.DRAFT.csv` | 55 (11 ngày × 5 năm) | BLLĐ 2019 Điều 112(1). Ngày âm lịch được đổi bằng `LunarCalendar` theo múi giờ UTC+7 và đối chiếu với bảng trăng non của NASA GSFC. | DRAFT `[verify-legal]` | Tư vấn pháp lý lao động, C&B lead, PO T&A |
| 2 | 34 tỉnh sau sắp xếp 2025 và 29 mã tỉnh cũ không còn dùng (CORE-080) | `core/admin_unit.province-2025.DRAFT.csv` | 63 | NQ 202/2025/QH15 Điều 1; mã theo QĐ 19/2025/QĐ-TTg Phụ lục I; mã cũ theo QĐ 124/2004/QĐ-TTg | DRAFT `[verify-legal]` | Tư vấn pháp lý, PO Core |
| 3 | Ánh xạ tỉnh 63 → 34 (CORE-081) | `core/admin_unit_mapping.province-2025.DRAFT.csv` và bảng đối chiếu `core/reference/province_63_to_34.DRAFT.csv` | 29 MERGE, bảng đối chiếu 63 dòng | NQ 202/2025/QH15 Điều 1 | DRAFT `[verify-legal]` | Tư vấn pháp lý, PO Core |
| 4 | 54 dân tộc (CORE-082) | `core/code_list.ethnicity.DRAFT.csv`, `core/code_value.ethnicity.DRAFT.csv` | 1 + 54 | QĐ 121-TCTK/PPCĐ ngày 02/3/1979, mã 01–54 | DRAFT `[verify-legal]` | Tư vấn pháp lý, DPO (dân tộc là dữ liệu nhạy cảm) |
| 5 | Ngân hàng: mã, BIN NAPAS, SWIFT (CORE-082) | `core/bank.napas-vietqr.DRAFT.csv` | 65 | Danh sách ngân hàng NAPAS/VietQR (`api.vietqr.io/v2/banks`, đọc ngày 13/12/2026) | DRAFT `[verify]` | Tài chính / Payroll lead (đối chiếu với NHNN và NAPAS) |
| 6 | Xã/phường sau 01/07/2025 (khoảng 3.321 đơn vị) | **Không có trong repo**: không tự gõ dữ liệu | – | QĐ 19/2025/QĐ-TTg Phụ lục II, file xuất từ danhmuchanhchinh.gso.gov.vn | Chưa có | PO Core |

### Ghi chú theo bộ dữ liệu

**1. Ngày lễ**
- Mỗi năm có 11 ngày: 1/1, 5 ngày Tết, Giỗ Tổ 10/3 âm lịch, 30/4, 1/5, 2/9 và một ngày liền kề.
- Tết 2030 là 02/02/2030 theo lịch Việt Nam (UTC+7); ngày 03/02 là ngày theo UTC+8.
- Có hai giá trị **mặc định dự thảo** mà người duyệt phải thay bằng thông báo của Chính phủ từng năm:
  - Cách chia 5 ngày Tết: 1 ngày trước mùng 1 và 4 ngày từ mùng 1.
  - Ngày liền kề 2/9: chọn ngày nối với cuối tuần. Quy tắc này khớp với các thông báo 2022–2025.
- **TODO:** chưa có dòng nghỉ bù (SUBSTITUTE) hoặc hoán đổi ngày làm việc. Các dòng này phụ thuộc thông báo hằng năm của Chính phủ và không được tự suy ra. Nghỉ bù theo ngày nghỉ hằng tuần của từng nhân viên đã được tính lúc xử lý công (BR-ATT-003).
- Ngày quốc khánh của lao động nước ngoài không có trong pack.
- Nạp file: `HolidayPackRelease.upsertSql(...)` chạy với role `yhrm_platform` vào template của sentinel tenant (`att.holiday_calendar` có `source = PLATFORM_TEMPLATE`). Sau đó tenant sao chép hoặc chấp nhận template theo từng năm qua API lịch.
- Đã sửa: tham chiếu pháp lý của Giỗ Tổ là Điều 112(1)(e), không phải (c).

**2–3. Tỉnh**
- 11 tỉnh không sắp xếp giữ mã và `valid_from = 2008-08-01` (ngày cả nước bắt đầu có 63 tỉnh; đây là giá trị đơn giản hóa).
- 23 tỉnh mới có `valid_from = 2025-07-01`.
- 29 mã cũ không còn dùng có `valid_to = 2025-07-01` và `replaced_by_code`.
- **Hạn chế của mô hình:** `core.admin_unit` dùng mã làm khóa chính. Vì vậy tỉnh cũ có mã được tỉnh mới dùng lại (ví dụ 15 Yên Bái → 15 Lào Cai, 24 Bắc Giang → 24 Bắc Ninh) không có dòng riêng. Khi tra cứu, mã đó chuyển thẳng sang tỉnh mới, và địa chỉ dạng "OLD" hiển thị tên mới. Tên cũ chỉ có trong bảng đối chiếu. Muốn giữ đủ lịch sử thì cần đổi DDL thành khóa (mã, valid_from).
- Chưa có cấp huyện cũ (705 đơn vị), xã cũ và ánh xạ xã cũ → xã mới.

**4. Dân tộc**
- `label_en` bắt buộc (NOT NULL trong DDL) nhưng chưa có nguồn tên tiếng Anh chính thức. Giá trị dự phòng là tên tiếng Việt bỏ dấu (ví dụ Tày → Tay), đã ghi trong cột `source` và cần kiểm tra lại `[verify]`.
- `value_code` là mã 2 chữ số chính thức. Seed dev và test People đang dùng mã chữ (`KINH`, `TAY`), nên cần thống nhất trước khi nạp vào môi trường có dữ liệu thật.
- Migration `core/V202612211100__platform_global_code_value.sql` cho `yhrm_platform` ghi các dòng toàn cục của `core.code_value`. Trước migration này, release job không ghi được danh mục.

**5. Ngân hàng**
- File đã loại ví điện tử, công ty tài chính và các thương hiệu số (CAKE, Timo, TNEX…).
- Mã ngân hàng là mã VietQR. Những điểm cần thống nhất:
  - VietinBank là `ICB`, trong khi seed dev và comment DDL `pay.bank_file_template` dùng `CTG`.
  - Bốn mã VietQR có khoảng trắng đã được chuẩn hóa thành `BNP_HN`, `BNP_HCM`, `IBK_HN` và `IBK_HCM`.
- Còn thiếu mã ngân hàng của NHNN và tên tiếng Anh, vì chưa có nguồn đã kiểm chứng.
- Ba mục cần kiểm tra lại, đã ghi trong cột `source`:
  - Tên của STB.
  - SWIFT của MBV: nguồn ghi một mã không phải của Việt Nam nên để trống.
  - BIN 999888 của VBSP.

**6. Xã/phường**
- Loader đã nhận được file chính thức. Đặt file `gso_commune.<phần>.xlsx` hoặc `.csv` vào cùng thư mục với file tỉnh, rồi `MasterDataReleaseFiles` đọc file qua `GsoCommuneFile`.
- Định dạng nhận: bảng phẳng, mỗi dòng một xã, có các cột Mã TP / Mã / Tên / Cấp, cho phép một dòng tiêu đề phía trên. Mã lưu dạng số sẽ được bù số 0 ở đầu.
- Mỗi dòng được kiểm tra: mã 5 chữ số, không trùng, tỉnh cha có trong release. Số lượng chuẩn để đối chiếu là 3.321.
- Cách lấy file: trên danhmuchanhchinh.gso.gov.vn, chọn cấp xã và xuất Excel; hoặc chuyển Phụ lục II của QĐ 19/2025/QĐ-TTg (Công báo) sang dạng bảng phẳng.
- Tên file không có `.APPROVED.` thì được tính là DRAFT.

## 2. PAY-110: còn thiếu gì để có mẫu file chi lương đã kiểm chứng

- Engine mẫu đã có: `pay.bank_file_template` cùng `BankFileLayout` và `BankFileConformance`, hỗ trợ CSV, XLSX, fixed-width và XML.
- Theo Q15, chỉ làm mẫu cho **ngân hàng của pilot**. Ngân hàng đó chưa được xác định.
- **Không có mẫu nào được tự dựng.**

**Hồ sơ cần cho mỗi ngân hàng:**
1. Đặc tả file chính thức của kênh doanh nghiệp (chi lương / thanh toán theo lô) mà ngân hàng cấp cho khách hàng pilot, có số phiên bản.
2. Định dạng, encoding (UTF-8 hay Windows-1258/TCVN3), có dấu hay không dấu, ký tự phân cách, header/footer, độ rộng trường.
3. Quy tắc tách chuyển khoản cùng ngân hàng và liên ngân hàng (NAPAS 247 / Citad): mã ngân hàng hoặc chi nhánh nhận theo mã nào (BIN, mã NHNN hay mã nội bộ), cùng hạn mức theo dòng và theo file.
4. Một file mẫu được ngân hàng chấp nhận, kèm kết quả upload thử trên môi trường test hoặc kênh thật của khách hàng pilot.
5. Biên bản xác nhận của ngân hàng hoặc của kế toán khách hàng rằng file do YourHRM sinh ra upload thành công (dùng `BankFileConformance` để đối chiếu).

| Ngân hàng (BR-PAY-110) | Mã trong file release | Đặc tả | File mẫu được chấp nhận | Trạng thái |
|---|---|---|---|---|
| Vietcombank | VCB | Chưa có | Chưa có | Chờ Q15 |
| BIDV | BIDV | Chưa có | Chưa có | Chờ Q15 |
| Techcombank | TCB | Chưa có | Chưa có | Chờ Q15 |
| VietinBank | ICB (seed dev: CTG) | Chưa có | Chưa có | Chờ Q15 |
| ACB | ACB | Chưa có | Chưa có | Chờ Q15 |
| MB | MB | Chưa có | Chưa có | Chờ Q15 |
| VPBank | VPB | Chưa có | Chưa có | Chờ Q15 |
| Sacombank | STB | Chưa có | Chưa có | Chờ Q15 |

**Người cung cấp và ký duyệt:**
- Khách hàng pilot cung cấp đặc tả và file mẫu từ ngân hàng của mình.
- Payroll lead cấu hình template.
- Kế toán của khách hàng pilot xác nhận đã upload thành công.

## 3. Kiểm thử

- `HolidayPackReleaseTest` và `LunarCalendarTest` đạt.
  - Ngày âm lịch 2026–2030 được so với bảng tham chiếu, nguồn ghi trong test.
  - File release trùng với output của generator.
  - Pack DRAFT không phát hành được.
- `MasterDataReleaseFilesTest` đạt (8 test):
  - Số lượng đúng: 34 / 63 tỉnh, 29 ánh xạ, 54 dân tộc, 65 ngân hàng.
  - Mã và BIN không trùng.
  - Đủ 63 tỉnh cũ đều được ánh xạ.
  - Mọi dòng là DRAFT và có nguồn.
  - Đọc được file xã theo định dạng GSO (dùng fixture).
- `ReleaseDataPlatformLoadIT` đạt (3 test, nạp với role `yhrm_platform` trong transaction rồi rollback): pack ngày lễ, 54 dân tộc từ file release, và chặn dòng của tenant. `MasterDataIT` đạt (3 test).

## 4. Việc còn mở

- Ký duyệt pháp lý cho bộ 1–4 trước UAT vòng 3 (Q20), và xác nhận nguồn của bộ 5.
- Nhận thông báo nghỉ lễ và nghỉ bù hằng năm của Chính phủ để bổ sung vào pack.
- Lấy file xã/phường chính thức, kèm danh mục huyện/xã cũ và bảng ánh xạ xã.
- Thống nhất mã dân tộc (số hay chữ) và mã VietinBank (ICB hay CTG) với seed dev và dữ liệu People.
- Xác định ngân hàng của pilot và lấy hồ sơ PAY-110 (§2).
- Release job thật trên môi trường chưa được nối vào việc đọc thư mục `release-data`. `DevReleaseJob` cũng chưa nạp các file này.
