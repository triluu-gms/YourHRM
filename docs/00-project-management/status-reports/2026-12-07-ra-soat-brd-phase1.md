# Rà soát triển khai BRD Phase 1: module 01–04

| Mục | Giá trị |
|---|---|
| Ngày | 2026-12-07 |
| Phạm vi | Yêu cầu Phase 1 (MVP) của 01 Core, 02 People, 03 Time & Attendance, 04 Payroll ([mvp-scope.md](../../01-requirements/brd/mvp-scope.md) §9) |
| Thực hiện | BA + DEV, rà soát theo từng module |
| Nguồn đối chiếu | BRD module, backlog user story, [decision-log](../decision-log.md), mã backend (`backend/src`), frontend (`frontend/src/modules`), DDL và migration (`database/postgresql`) |
| Phương pháp | Mỗi BR Phase 1 được tìm bằng chứng ở backend (controller/service/bảng/job), frontend (trang/route) và test, rồi phân loại theo bảng dưới |
| Cập nhật gần nhất | 2026-12-14: đợt 4 dev (mục 8). Xác minh chi tiết Core/SaaS ở [2026-12-13-core-saas-verification.md](2026-12-13-core-saas-verification.md), dữ liệu master ở [2026-12-13-du-lieu-master-phap-ly.md](2026-12-13-du-lieu-master-phap-ly.md) (hai file này nằm trên nhánh `dev3`, `dev4`) |

**Phân loại**

| Trạng thái | Ý nghĩa |
|---|---|
| DONE | Có backend, frontend và test |
| N/A_UI | Yêu cầu chỉ ở backend (engine/API/quy tắc tính), đã làm |
| PARTIAL | Đã làm một phần, phần còn thiếu được ghi rõ |
| BE_ONLY | Có backend, chưa có giao diện ở chỗ cần giao diện |
| NOT_STARTED | Chưa làm |

Một bảng có trong DDL mà chưa có service hoặc API thì **không** được tính là đã làm.

---

## 1. Tóm tắt

| Module | BR Phase 1 | DONE + N/A_UI | PARTIAL | BE_ONLY | NOT_STARTED | Tỷ lệ xong |
|---|---|---|---|---|---|---|
| 01 Core | 45 | 29 (3 trong số này cần SaaS mới chạy thật) | 11 | 5 | 0 | ~64% |
| 02 People | 47 | 41 | 6 | 0 | 0 | ~87% (xong hết 2026-12-10, §3.2) |
| 03 T&A | 55 | 47 (7 N/A_UI) | 8 | 0 | 0 | ~85% |
| 04 Payroll | 71 | 62 (27 N/A_UI, kiểm bằng golden test/IT) | 9 | 0 | 0 | ~87% |
| **Tổng** | **218** | **179** | **34** | **5** | **0** | **~82%** |

Kết luận:
- Không module nào còn BR Phase 1 **chưa bắt đầu**. Phần lớn việc còn lại là các phần thiếu bên trong yêu cầu đã làm.
- Thứ cản go-live nằm ở các **mảng dùng chung giữa các module** (mục 2), không phải ở việc lẻ của từng module.

---

## 2. Vấn đề cản go-live dùng chung cho nhiều module

| # | Vấn đề | Ảnh hưởng | BR liên quan |
|---|---|---|---|
| X1 | **Cập nhật 2026-12-14: phần lớn đã có** (mục 8). Còn mở: lưu trữ tệp, quét virus, dịch vụ khóa production; bộ điều phối DSR cho Core/Payroll/T&A. <br>*Nội dung gốc:* **Chưa có module SaaS Platform** (`backend/src/modules` không có `saas-platform`). | Legal Parameter Service: mọi tham số pháp lý lấy từ stub `DevLegalParameters`, chỉ chạy ở profile `dev`. Chưa có adapter email production (email phiếu lương dừng ở QUEUED). Thiếu consent registry, DSR, xuất audit, support grant và break-glass, log đăng nhập/MFA. | PAY-010, PAY-102, CORE-041/070/091/093, PPL-151/153 |
| X2 | **Đã xong 2026-12-07** (`/core/imports`; loại import địa điểm, chức danh, ngạch bậc có từ `eccd20e`). Chỉ chạy production khi có lưu trữ tệp và dịch vụ khóa thật (X1). <br>*Nội dung gốc:* **UI import engine của Core vẫn là Placeholder** (`frontend/src/modules/core/areas/imports/routes.tsx`). Backend đã có. | Chưa có màn hình import số dư đầu kỳ (OB_*) cho People, Payroll, T&A; import chấm công Excel/ZKTeco/Hikvision; đối chiếu và sign-off. | CORE-110/111/112/114, ATT-025, PAY (go-live) |
| X3 | ~~**Lỗ hổng step-up khi ủy quyền quyết toán thuế qua ESS**~~: **đã sửa 2026-12-07** (mục 7). | Server chỉ kiểm `stepUpRef` do client gửi có rỗng không, không xác minh với token. FE không gửi trường này, nên ESS luôn bị lỗi. | PAY-058/104 |
| X4 | **Cập nhật 2026-12-14: đã đủ.** Core: khóa user hết hạn, `OrgUnitChanged` theo ngày hiệu lực, tính lại vùng lương khi có legal pack (`CoreJobScheduling`, `CoreLegalPackConsumer`). Payroll: phát hành phiếu lương mỗi giờ, kiểm tra cư trú ngày 1 hằng tháng (nhánh `dev1`). <br>*Nội dung gốc:* **Job đã viết nhưng chưa được lên lịch.** | Phiếu lương không tự phát hành theo giờ (`PayslipJobs.publishDue`). Kiểm tra cư trú 183 ngày hằng tháng không chạy. User hết hạn không bị khóa tự động. Vùng lương không được tính lại khi có legal pack mới. Có thể `OrgUnitChanged` chưa được phát vào ngày hiệu lực (chưa kiểm chứng). | PAY-101, PAY-065, CORE-030, CORE-007 |
| X5 | **Cập nhật 2026-12-14: có bản DRAFT, chưa ký** (nhánh `dev4`): ngày lễ 2026–2030, 34 tỉnh + ánh xạ 63→34, 54 dân tộc, 65 ngân hàng. Xã/phường chờ file chính thức của GSO; nghỉ bù hằng năm chờ thông báo của Chính phủ; mẫu file ngân hàng chờ Q15. <br>*Nội dung gốc:* **Chưa có dữ liệu master và dữ liệu pháp lý thật.** | Chỉ có seed mẫu cho dev: 34 tỉnh và xã/phường, ánh xạ 63→34 tỉnh, 54 dân tộc, ngân hàng. Chưa có lịch ngày lễ VN 2026–2030. Chưa có mẫu file chi lương của từng ngân hàng. XSD 05/KK, 05/QTT và mẫu VSS đang tự mô phỏng. | CORE-080/081/082, ATT-002, PAY-110, PAY-047/056/057/059 |

---

## 3. Yêu cầu chưa hoàn thành theo module

### 3.1 Module 01 Core

| BR | Tóm tắt | Trạng thái | Backend thiếu | Frontend thiếu | Ưu tiên |
|---|---|---|---|---|---|
| CORE-110 | Import engine | BE_ONLY | Mới có loại import OrgUnit và CostCentre; thiếu loại import cho địa điểm, chức danh, ngạch bậc (US-CORE-025) | `/core/imports` là Placeholder | M |
| CORE-111 | Import async, dry-run, file lỗi | BE_ONLY | Chưa test mức ≥ 50.000 dòng | Upload, theo dõi tiến độ, tải file lỗi, lịch sử | M |
| CORE-112 | Sinh template Excel | BE_ONLY | – | Nút tải template | M |
| CORE-114 | Chế độ import số dư đầu kỳ | BE_ONLY | – | Màn hình đối chiếu và sign-off | M |
| CORE-093 | Tìm kiếm và xuất audit | BE_ONLY | Phần export phụ thuộc SaaS (BR-SAAS-046) | `/core/audit` là Placeholder | M |
| CORE-002 | Thuộc tính pháp nhân | PARTIAL | Thiếu ảnh chữ ký và giấy tờ của người đại diện; OA-OD chưa kiểm tra theo legal pack | Chưa có UI gán letterhead và con dấu | M |
| CORE-007 | Tính lại vùng lương, phát `LocationRegionChanged` | PARTIAL | Chưa có listener cho `LegalParameterPackPublished` | – | M |
| CORE-011 | Đơn vị tổ chức | PARTIAL | Chưa hỗ trợ đơn vị cấp tập đoàn (`legal_entity = null`), vì DDL đặt NOT NULL | Cây tổ chức liên pháp nhân | M |
| CORE-030 | Quản lý user | PARTIAL | Chưa tự tạo user khi tuyển; chưa tự khóa user và chuyển giao task khi nghỉ việc; `deactivateExpiredUsers` chưa có scheduler | Màn xem trước user sẽ được tạo khi tuyển | M |
| CORE-032 | Data scope | PARTIAL | Thiếu scope theo quy tắc tùy chỉnh (loại nhân viên, khoảng ngạch bậc) | Lựa chọn scope này | M |
| CORE-054 | Thao tác workflow | PARTIAL | – | `TaskActionDrawer` không cho đính kèm tệp | M |
| CORE-061 | Vết phê duyệt in được | PARTIAL | Chưa render PDF hay trường trộn vết phê duyệt | Chưa có nút in | M |
| CORE-080/081/082 | Đơn vị hành chính, ánh xạ, danh mục toàn cục | PARTIAL | Loader và API đã có nhưng **chưa có dữ liệu thật** | – | M |
| CORE-102 | Mẫu văn bản sang PDF | PARTIAL | DOCX→PDF trả 503 (chưa triển khai Gotenberg) | UI letterhead và con dấu | M |
| CORE-041/070/091 | Break-glass, email, log sự kiện bảo mật | DONE phía Core, chờ SaaS | Chưa có implementation `SupportGrants` / `EmailDeliveryAdapter` ngoài bản test; chưa có nguồn đẩy sự kiện login/MFA | – | M |

**Cập nhật 2026-12-14** (xác minh của Dev3, chi tiết ở `2026-12-13-core-saas-verification.md` trên nhánh `dev3/core-tech-gaps`):
- 14/17 dòng ở bảng trên đã **DONE**. Bằng chứng nằm ở các commit `eccd20e` (import), `f77ab52` (trang audit), `9f5bc85` (vòng đời user, tính lại vùng, khóa payroll), `05f727a` (đính kèm workflow, in vết phê duyệt, letterhead, DOCX) và `7a1bdf1` (SaaS: `SaasSupportGrants`, `SaasEmailDeliveryAdapter`, sự kiện login/MFA từ Keycloak).
- CORE-002: phần frontend upload chữ ký và giấy tờ của người đại diện làm trên nhánh `dev3`.
- CORE-080/081/082: **PARTIAL**, chỉ có dữ liệu DRAFT (X5).
- CORE-011, CORE-032: đề xuất chuyển P2 (Q9).
- CORE-002 (tài liệu), CORE-054, CORE-102, CORE-110..114 xong phía Core, nhưng chỉ chạy production khi SaaS có lưu trữ tệp, quét virus và dịch vụ khóa thật (mục 8).

### 3.2 Module 02 People

| BR | Tóm tắt | Trạng thái | Backend thiếu | Frontend thiếu | Ưu tiên |
|---|---|---|---|---|---|
| PPL-057 | Văn bản HĐLĐ song ngữ, người ký được ủy quyền | **Xong 2026-12-10** | Merge field thiếu nội dung bắt buộc theo BLLĐ Đ21: CCCD, địa chỉ, địa điểm làm việc, thời giờ làm việc, lương, phụ cấp, BHXH. `hr.contract` không có các cột này. Chưa có danh sách người ký được ủy quyền. | Form hợp đồng chưa có các điều khoản này | M |
| PPL-130 | Quyết định có văn bản căn cứ pháp lý | **Xong 2026-12-10** | `hr.decision`, service và merge field đều chưa có trường căn cứ | Chi tiết quyết định chưa hiện căn cứ | M |
| PPL-140 | Sổ quản lý lao động | **Xong 2026-12-10** | Excel in mã thô thay vì nhãn (giới tính, quốc tịch, loại HĐ, TRUE/FALSE) và UUID pháp nhân ở header. Cột "Hình thức trả lương" lấy GROSS/NET thay vì thời gian/sản phẩm/khoán. Chưa có diễn biến lương. | – | M |
| PPL-035 | Tạm chuyển việc (Đ29), văn bản đồng ý | **Xong 2026-12-10** | `consentDocumentId` không lưu trên `hr.assignment` | Văn bản đồng ý nhập bằng ô UUID, không có upload hay picker | M |
| PPL-151 | Consent theo mục đích | **Xong 2026-12-10** (dùng consent registry của SaaS) | Đang dùng stub `PersonConsentRegistry.NONE`, chặn ghi tôn giáo và đảng viên/đoàn viên | Màn ghi consent (thuộc SaaS) | M |
| PPL-153 | DSR qua bộ điều phối SaaS | **Xong 2026-12-10** (trang "Quyền riêng tư" trên ESS) | Đã có handler export và anonymise; thiếu bộ điều phối và điểm vào ESS | Trang DSR trên ESS | M |
| *Lỗi phụ* | PPL-141/142, 040/055/054 | **Xong 2026-12-10** | Excel 141/142 in UUID pháp nhân ở header | Ô chọn phụ lục và hợp đồng hết hạn bắt dán UUID thô | – |

**Cập nhật 2026-12-10** (nhánh `core-people/phase1-gaps`):
- Toàn bộ hạng mục trên đã làm xong. Q1 (lương thử việc, BR-PPL-051/PAY-022/024), Q2, Q10, Q12 được cài theo đề xuất mặc định ở §4 và **chờ PO xác nhận** ([decision-log](../decision-log.md) §16).
- Q12 phía People: `people.EmployeeHired` v2 mang `nationalityCode`; `people.ContractChanged` v2 mang khoảng tạm hoãn (`suspendedFrom`, `suspendedUntil`). T&A chưa tiêu thụ (ATT-005/039).
- Đối chiếu acceptance criteria của 93 story People Phase 1: 66 DONE, 25 PARTIAL, 0 MISSING, 2 thuộc module khác. Chi tiết, thiếu sót R1–R14 và câu hỏi cho PO ở [2026-12-10-people-ac-audit.md](2026-12-10-people-ac-audit.md).
- Hai lỗi nghiêm trọng mà test cũ không bắt được, đã sửa: job hằng ngày của People chưa được lên lịch; vai trò hệ thống ESS và FORMER_EMPLOYEE thiếu quyền People.

Kiểm lại các nhận định của đợt rà soát DB trước:
- Bằng chứng người phụ thuộc **đã có**: qua `hr.hr_document`, và đăng ký bị chặn khi thiếu bằng chứng.
- `salary_record` không có `contract_id` **không vi phạm** BR-PPL-040.

### 3.3 Module 03 Time & Attendance

| BR | Tóm tắt | Trạng thái | Backend thiếu | Frontend thiếu | Ưu tiên |
|---|---|---|---|---|---|
| ATT-005 | Ngày lễ của lao động nước ngoài (Đ112(2)) | **Xong 2026-12-11** (đã gộp vào `core-people/phase1-gaps`) | Projection `att.ext_hr_person` (EmployeeHired v2, PersonalDataChanged, backfill `EmployeeDirectory`); lịch dự kiến (xử lý ngày, số ngày nghỉ phép, loại ngày OT) dùng quốc tịch; `PeopleStatusFeedIT` | – | M |
| ATT-039 | Đánh dấu ngày Not employed / Suspended | **Xong 2026-12-11** (đã gộp vào `core-people/phase1-gaps`) | Tiêu thụ `ContractChanged` v2 SUSPENDED/RESUMED → `att.ext_hr_contract_suspension`; ngày tạm hoãn = SUSPENDED (TH), xử lý lại (kỳ CLOSED giữ nguyên, kỳ LOCKED → retro), không tính hưởng phép [verify-legal]; NOT_EMPLOYED đã có sẵn; `PeopleStatusFeedIT`. Còn lại: phép đã tích lũy của tháng cũ không tự tính lại | – | M |
| ATT-036 | Nhân viên gửi điều chỉnh chấm công | **Xong 2026-12-11** | – | Còn: ở luồng ESS, tệp lưu trên yêu cầu phê duyệt, chưa lưu vào `timesheet_correction.attachment_document_ids` | M |
| ATT-040 | Đăng ký OT có sự đồng ý | **Xong 2026-12-11** | Còn: chưa báo quản lý khi nhân viên từ chối OT | – | M |
| ATT-061 | Đơn nghỉ theo ngày, nửa ngày, giờ | **Xong 2026-12-11** (ESS: loại nghỉ không số dư, đơn vị giờ, đính kèm) | Nghỉ theo giờ đã lên bảng công ngày (quy tắc phần còn lại của ca chờ BA xác nhận); ESS "bảng công của tôi" chưa hiện số giờ. Quản lý trực tiếp chưa có quyền xem tệp đính kèm | – | M |
| ATT-002 | Pack ngày lễ VN (âm lịch) | PARTIAL | Đã có công cụ đổi âm → dương (UTC+7) và tạo **bản nháp** Tết, Giỗ Tổ theo năm. Vẫn **chưa có dữ liệu phát hành** 2026–2030 (X5/Q7, cần pháp lý ký). Lưu ý: Tết 2030 ở VN là 02/02/2030 (TQ là 03/02) | – | M |
| ATT-025 | Import chấm công / bảng công | **Xong P1 2026-12-11** | Hủy lô (VOID, chặn khi kỳ CLOSED/LOCKED) đã có, trang `/attendance/punch-imports`. Ánh xạ cột theo tenant (US-ATT-017) chuyển P2 (Q9, decision-log §16) | – | M |
| *Cập nhật 2026-12-14* | Nhánh `dev2/ta-phase1-gaps` làm nốt phần "Còn" của ATT-036/040/061/039 | – | ATT-036: tệp đính kèm lưu trên `timesheet_correction`, HR/Payroll xem và tải được (có audit). ATT-040: báo người lập khi nhân viên từ chối OT. ATT-061: quản lý trực tiếp xem tệp đơn nghỉ (`att.leave_request.view_attachment`, `TEMPLATE_VERSION` 3); ESS hiện số giờ nghỉ theo giờ. ATT-039: phép đã tích lũy được tính lại bằng bút toán ADJUST [verify-legal] | – | M |
| ATT-015 | Gán lịch theo ngày hiệu lực | **Xong 2026-12-11** (import `ATT_SCHEDULE_ASSIGNMENT` qua Core) | – | – | S |

### 3.4 Module 04 Payroll

| BR | Tóm tắt | Trạng thái | Backend thiếu | Frontend thiếu | Ưu tiên |
|---|---|---|---|---|---|
| PAY-058/104 | Ủy quyền quyết toán qua ESS | **Đã sửa 2026-12-07** (mục 7) | – | – | M |
| PAY-010 | Tham số pháp lý theo ngày hiệu lực | PARTIAL | Phụ thuộc X1: chưa có LPS, chỉ có stub cho dev | – | M |
| PAY-102/104 | PDF phiếu lương có mật khẩu qua email | PARTIAL → **gần xong 2026-12-14**: ESS tự đăng nhập lại khi nhận 403 (nhánh `dev1`); adapter email đã có ở SaaS. Còn cấu hình Keycloak `acr` | Chưa có adapter email production; Keycloak chưa cấu hình `acr` cho step-up | Chưa có luồng xác thực lại khi nhận 403 | M |
| PAY-101 | Phát hành phiếu lương theo lịch | **Xong 2026-12-14** (nhánh `dev1`: job mỗi giờ, chống gửi trùng) | Chưa có job gọi `publishDue` | Đang dùng nút phát hành tay | M |
| PAY-075 | Phê duyệt và báo cáo cho người duyệt | **Xong 2026-12-14** (nhánh `dev1`: bảng lương Excel có khối chữ ký, tổng hợp, báo cáo chênh lệch; khối chữ ký chưa in họ tên; kỳ so sánh là kỳ APPROVED/PAID/CLOSED gần nhất, chờ PO xác nhận) | Thiếu US-PAY-035: bảng lương Excel có khối chữ ký, tổng hợp theo pháp nhân/phòng ban/cost centre, báo cáo chênh lệch | Nút xuất | M |
| PAY-110 | File chi lương theo 8 ngân hàng | PARTIAL | Engine mẫu đã có; chưa có mẫu đã kiểm chứng cho từng ngân hàng | – | M |
| PAY-087 | Trạng thái khóa pháp nhân cho Core | **Xong** (`9f5bc85`, `PayrollLockGuard`, `CorePayrollLockIT`) | Core chưa dùng `LegalEntityPayLocks` | – | S |
| PAY-065 | Kiểm tra cư trú 183 ngày hằng tháng | **Xong 2026-12-14** (nhánh `dev1`: ngày 1 hằng tháng, từng pháp nhân chạy độc lập) | Chưa có job hằng tháng | – | S |

Ghi chú: có 221 kịch bản golden PASS (đọc từ báo cáo build), nhưng **chuyên gia tư vấn chưa ký**. Các bản sửa FE-BUG-001..037 (`1b64a0c`) chưa được UAT kiểm lại.

---

## 4. Yêu cầu cần PO / BA / pháp lý xác nhận

| # | BR | Vấn đề | Câu hỏi | Đề xuất mặc định |
|---|---|---|---|---|
| Q1 | PPL-051, PAY-022/024 | % lương thử việc lưu ở 2 nơi. Payroll chỉ đọc `hr.salary_record.probation_pct` và áp cho toàn bộ hiệu lực của bản ghi lương, không dừng ở `probation_end_date`. `hr.contract.probation_pay_pct` không truyền sang Payroll. | Đâu là nguồn chuẩn? Hết thử việc thì ai tạo bản ghi lương 100%? | Hợp đồng là nguồn chuẩn. People tự sinh bản ghi lương mới tại `probation_end_date + 1`. Payroll cảnh báo khi % thử việc còn hiệu lực sau ngày kết thúc. |
| Q2 | PPL-057 | Điều khoản HĐLĐ chưa được lưu. Nguyên tắc tối thiểu hóa P3 mâu thuẫn với yêu cầu ghi CCCD trên HĐLĐ (Đ21). | Lưu snapshot điều khoản lúc ký hay thêm cột? Có cho phép CCCD vào mẫu hợp đồng khi có audit không? | Lưu snapshot jsonb `terms`. Cho phép CCCD khi có `view_sensitive` và audit. |
| Q3 | PPL-057, CORE | Chưa có ma trận người ký được ủy quyền. | Core có làm trong P1 không? | Nhập tay người ký kèm số giấy ủy quyền. |
| Q4 | X1 | SaaS có kịp giao LPS, email, consent, DSR, xuất audit trước go-live không? | – | Nếu không, làm phương án tạm trong từng module. |
| Q5 | ATT-036/040/061 | Phạm vi ESS ở P1. | Nhân viên tự gửi điều chỉnh, OT, nghỉ ốm/thai sản trên ESS, hay HR nhập hộ là đủ? | Bắt buộc với điều chỉnh (R2-06) và nghỉ không theo dõi số dư. Đồng ý OT qua ESS nên có. |
| Q6 | CORE-102 | DOCX→PDF chưa có Gotenberg; SP-5 (độ trung thực) chưa kiểm chứng. | P1 có chấp nhận xuất DOCX không? | Chấp nhận. Văn bản chuẩn ưu tiên mẫu HTML. |
| Q7 | X5 | Dữ liệu master và lịch ngày lễ do ai cung cấp, ký duyệt và phát hành? | – | Release file hoặc migration có review pháp lý. |
| Q8 | PAY-074 (BA-01) | Chốt kỳ công trước ngày cuối kỳ đang được miễn trừ `PERIOD_NOT_ENDED`. | Có cho miễn trừ không? | Không, hoặc chỉ kèm cảnh báo chặn. |
| Q9 | CORE-032, CORE-011, ATT-025 (US-017) | Data scope tùy chỉnh, đơn vị cấp tập đoàn, ánh xạ cột chấm công. | Chuyển sang P2? | Chuyển P2 và sửa BRD. |
| Q10 | PPL-003, Q7 BRD | NOTICE đang được suy ra, không lưu thành trạng thái. Cộng tác viên đang xử lý như một Employment. | Chấp nhận cả hai? | Chấp nhận và ghi vào decision-log. |
| Q11 | PPL-130 | Căn cứ pháp lý của quyết định. | Text tự do hay danh mục theo loại quyết định? | Danh mục mặc định, HR được sửa. |
| Q12 | ATT-005, ATT-039 | Quốc tịch từ People sang T&A; nguồn khoảng tạm hoãn. | People có được phát `nationalityCode` không? Ngày tạm hoãn có tính vào thời gian hưởng phép không? | Có phát `nationalityCode`. Không tính vào thời gian hưởng phép [verify-legal]. |
| Q13 | ATT-025 (US-020) | Dữ liệu chấm công thô bất biến nhưng cần "hủy lô". | Hủy theo nghĩa nào? | Đánh dấu lô VOID và xử lý lại; chặn khi kỳ đã CLOSED. |
| Q14 | PAY-113 (BA-06) | Hệ thống tài khoản kế toán. | TT200 hay TT99/2025? Tách bút toán chi trả? | TT99/2025, tách bút toán trích lương và chi trả. |
| Q15 | PAY-110 (Q9) | Ngân hàng của pilot. | Có file mẫu đã được ngân hàng chấp nhận không? | Chỉ làm mẫu cho ngân hàng của pilot. |
| Q16 | PAY-053 (BA-05) | Nhân viên chưa có tình trạng cư trú. | Mặc định "cư trú" cho quốc tịch VN? | Có; thiếu dữ liệu thì cảnh báo. |
| Q17 | PAY-063 (P2) | Chuyển pháp nhân trong năm thì quyết toán thế nào? | – | Giữ P2. P1 thêm cờ ngoại lệ trong `FinalisationEligibility`. |
| Q18 | PAY-076 (08/CK) | Cam kết 08/CK qua ESS chưa bắt buộc step-up. | Có bắt buộc step-up như ủy quyền quyết toán không? | Nên bắt buộc (bản khai có giá trị pháp lý). Hiện chỉ lưu bằng chứng khi phiên đã step-up. |
| Q19 | Tài liệu | BR-ATT-063: mvp-scope ghi P2 ở dòng 214 nhưng §9 và R2-07 ghi P1. BR-CORE-005 cho ghi đè vùng, mâu thuẫn với BR-CORE-006. `mvp-scope.md:345` đã lỗi thời. | – | ATT-063 là P1. Sửa CORE-005 cho khớp CORE-006. Sửa mvp-scope. |
| Q20 | Pháp lý | Cần chuyên gia xác nhận: XSD 05/KK, 05/QTT; mẫu VSS; sổ lao động theo NĐ145 Đ3; mẫu biến động lao động (Luật Việc làm 2025); mẫu 07/ĐK-NPT-TNCN; mọi `[verify-legal]` trong `legal-parameters.json`; 221 kịch bản golden. | – | Ký trước UAT vòng 3. |

---

## 5. Thứ tự xử lý đề xuất

| # | Việc | Liên quan | Trạng thái |
|---|---|---|---|
| 1 | Sửa lỗ hổng step-up khi ủy quyền quyết toán | X3, PAY-058/104 | **Xong 2026-12-07** |
| 2 | UI import engine của Core: upload, dry-run, file lỗi, đối chiếu, sign-off | X2 | **Xong 2026-12-07** (`/core/imports`, `/core/imports/$jobId`) |
| 3 | Chốt SaaS tối thiểu hoặc phương án tạm: LPS chạy production, adapter email | X1, Q4 | **Phần lớn xong** (`7a1bdf1`, `81c9d6b`). Còn lưu trữ tệp, quét virus, dịch vụ khóa production và DSR (mục 8) |
| 4 | Lên lịch các job còn thiếu (việc nhỏ) | X4 | **Xong 2026-12-14** (Payroll trên nhánh `dev1`) |
| 5 | Sửa 2 lỗi sai luật định của T&A: ngày lễ người nước ngoài, ngày tạm hoãn | ATT-005, ATT-039 | **Xong 2026-12-11** (loại ngày tạm hoãn khỏi thời gian hưởng phép: chờ pháp lý) |
| 6 | Chốt Q1/Q2, rồi làm migration `hr` cho điều khoản HĐLĐ và đồng bộ lương thử việc | PPL-057, PAY-022 | **Xong 2026-12-10** theo đề xuất mặc định, chờ PO xác nhận (decision-log §16) |
| 7 | Văn bản luật định của People: căn cứ quyết định, nhãn trong sổ lao động và báo cáo | PPL-130/140/141/142 | **Xong 2026-12-10** |
| 8 | Các phần ESS còn thiếu của T&A | ATT-036/040/061 | **Xong 2026-12-11** |
| 9 | Nạp dữ liệu master thật và lịch ngày lễ | X5 | **Có bản DRAFT** (nhánh `dev4`), chờ pháp lý ký và file xã/phường chính thức |
| 10 | Payroll: xuất Excel bảng lương, mẫu file ngân hàng của pilot, UAT vòng 3, chữ ký golden | PAY-075/110 | Xuất Excel **xong** (nhánh `dev1`). Mẫu ngân hàng chờ Q15; UAT vòng 3 và chữ ký golden chờ Q20 |

---

## 6. Giới hạn của đợt rà soát

- Đợt rà soát **không chạy test**. Trạng thái DONE dựa trên việc có code, endpoint và file test, chưa xác nhận test pass. Ngoại lệ: các test được chạy khi sửa mục 7.
- Chưa đối chiếu từng acceptance criteria của tất cả user story. Chưa kiểm NFR (hiệu năng, RLS, mã hóa PII).
- Chưa kiểm hiển thị responsive và i18n trên UI thật. Chưa kiểm luồng end-to-end giữa các module.
- Các căn cứ pháp lý được nêu theo hiểu biết của người rà soát và cần `[verify-legal]`.

---

## 7. Cập nhật: đã sửa lỗ hổng step-up ủy quyền quyết toán (2026-12-07)

**Vấn đề**
- `FinalisationAuthService.decide` chỉ kiểm `stepUpRef` do client gửi có rỗng hay không. Bất kỳ chuỗi nào cũng được nhận và lưu làm "bằng chứng" xác thực tăng cường.
- FE ESS không gửi trường này, nên nhân viên luôn nhận 422.
- Cam kết 08/CK qua ESS cũng lưu `stepUpRef` do client gửi.

**Cách sửa**
- `PayslipStepUp` được tổng quát hóa thành `internal/web/EssStepUp`. Component này đọc JWT đã xác thực: `acr`/`amr` thuộc `pay.payslip_step_up_acr_values` và `auth_time` không cũ quá `pay.payslip_step_up_max_age_seconds`. Bằng chứng do server tạo từ token (`acr`, `auth_time`, `jti`, không chứa PII).
- **Ủy quyền quyết toán trên ESS:** khi AUTHORISE, controller gọi `EssStepUp.require()`. Phiên chưa step-up nhận **403 `step-up-required`**, cùng chuẩn với đổi mật khẩu phiếu lương và đổi tài khoản ngân hàng. Bản C&B ghi nhận ủy quyền giấy không có bằng chứng.
- **Cam kết 08/CK:** chỉ lưu bằng chứng do server xác minh, và chỉ khi nộp qua ESS. Giá trị client gửi luôn bị bỏ qua. Có bắt buộc step-up hay không chờ quyết định Q18.
- Trường `stepUpRef` bị bỏ khỏi request API (`DecisionRequest`, `CommitmentRequest`) và khỏi kiểu dữ liệu FE.
- Hai setting step-up nay áp dụng cho mọi thao tác ESS nhạy cảm của Payroll. Mô tả setting đã cập nhật; key giữ nguyên.

**Kiểm thử**
- `FinalisationAuthIT`: từ chối khi không có step-up, khi step-up đã cũ, và khi client gửi `stepUpRef` giả. Bằng chứng lưu trong DB có dạng `acr=step-up;auth_time=…`.
- `CasualIncomeIT`: `stepUpRef` giả không được lưu.
- `PayslipPasswordIT`, `ArchitectureTest` và `ModularityTest` pass.
- FE payroll: 107/107 test pass, `tsc` sạch.

**Còn lại (thuộc PAY-102/104)**
- Cấu hình Keycloak phát `acr` cho phiên xác thực tăng cường.
- Làm luồng xác thực lại trên ESS khi nhận 403. Hiện ESS chỉ hiện thông báo "Vui lòng đăng nhập lại bằng xác thực mạnh rồi thử lại".

---

## 8. Cập nhật 2026-12-14: đợt hoàn thiện của 4 dev

Bốn nhánh rẽ từ `pay/pit` (893ad8e). **Đã merge vào `pay/pit` 2026-12-15** theo thứ tự `dev3` (`12601c9`) → `dev4` (`cc255f4`) → `dev2` (`3cc1c3a`) → `dev1` (`d0b3b53`), chưa push. Sau mỗi lần merge đều chạy toàn bộ test. Bản cuối: backend 811/812, frontend 587/592, `tsc` sạch. Toàn bộ 6 test lỗi đều lỗi y hệt trên `pay/pit` trước khi merge:
- `AssignmentIT.temporaryTransfersFollowArticle29` (People): test chờ `temp-transfer-overlap`, API trả `temp-transfer-consent-required`.
- 5 test frontend có upload ("Premature close" trên Node 24 + jsdom): `letterhead`, `imports`, `TransferConsentField`, `ess` (T&A), `master-data`.

Khi gộp `dev2` vào sau `dev3`, có 1 lỗi phát sinh: partition test do user `test` sở hữu làm hỏng kiểm tra chủ sở hữu của `SchemaMigrationIT`. Đã sửa ở `157e182`.

| Nhánh | Phạm vi | Commit | Test đã chạy |
|---|---|---|---|
| `dev1/pay-phase1-gaps` | PAY-101, PAY-065, PAY-075 (US-PAY-035), PAY-102/104 (ESS đăng nhập lại), bộ chọn job trên trang báo cáo job, kiểm tra `@Entitled` cho endpoint mới | 7 (gồm 1 merge `pay/pit`) | `:modules:payroll:test` 507/507, Architecture/Modularity, tsc, vitest payroll 113/113; IT: `RunRegisterIT` 2/2, `PayslipPublishIT` 2/2, `PayslipIT`/`PayslipEmailIT`/`PayslipPrintIT`/`PayslipPasswordIT`, `ResidencyCheckIT` 1/1, `PayrollRunIT` 5/5, `PayrollRetentionIT` 2/2 |
| `dev2/ta-phase1-gaps` | ATT-036, ATT-040, ATT-061, ATT-039 | 7 | IT: `EssRequestsIT` 4/4, `LeaveIT` 8/8, `PeopleStatusFeedIT` 7/7; vitest T&A + workflow 104/105 (test lỗi `ess.test.tsx` "Premature close" có sẵn trên `pay/pit`) |
| `dev3/core-tech-gaps` | Xác minh Core/SaaS, CORE-002 FE, CI, kiểm version schema khi khởi động | 4 | `SchemaVersionCheckTest`, `FrozenBaselineTest`, Architecture/Modularity, vitest employer 21/21, squawk; IT: `SchemaMigrationIT` 8/8, `SchemaVersionGuardIT` 4/4 |
| `dev4/master-legal-data` | Dữ liệu DRAFT: ngày lễ, tỉnh, dân tộc, ngân hàng; loader file xã/phường | 6 | `HolidayPackReleaseTest` 13/13, `LunarCalendarTest` 20/20, `MasterDataReleaseFilesTest` 8/8, Architecture/Modularity; IT: `ReleaseDataPlatformLoadIT` 3/3, `MasterDataIT` 3/3, `HolidayCalendarIT` 6/6 |

**Test tích hợp (IT):** đã chạy sau khi dọn Docker trên `/data01`. Lần đầu có 3 lỗi, đã sửa:
- `PayslipPublishIT`: thiết lập test thiếu tài khoản ESS.
- `ReleaseDataPlatformLoadIT`: thiếu `label_en` của dân tộc; tạm dùng tên bỏ dấu, ghi `[verify]`.
- `PeopleStatusFeedIT`: test thiếu partition; code xét kỳ khóa chỉ theo ngày cuối tháng, nay xét mọi ngày trong tháng.

Tất cả IT nêu trong bảng pass. Chưa chạy toàn bộ bộ IT của `:app:test` trên từng nhánh; nên chạy đủ sau mỗi lần merge.

**Chặn go-live mới phát hiện**
- `ObjectStorage`, quét virus và dịch vụ khóa (`DataKeys`, `SubjectKeys`) chỉ có bản dev. Trên production, upload tài liệu trả 503, import lỗi `key-service-unavailable`, People không mã hóa được dữ liệu P3.
- Chưa có xử lý DSR cho Core, Payroll và T&A (mới có ở People).
- Đồng bộ vai trò hệ thống (`syncSystemRoles`) chỉ chạy qua `CompanyGroupService`. Cần thêm bước đồng bộ khi deploy, nếu không tenant đang chạy sẽ không nhận quyền mới.

**Việc nhỏ còn lại**
- Payroll:
  - Khối chữ ký bảng lương chưa in họ tên, vì Payroll chưa có API lấy tên user.
  - Job mới chưa gửi thông báo khi có sự cố.
- T&A:
  - Tệp đính kèm điều chỉnh công đang lưu 2 lần (trên đơn và trên workflow).
  - Tính lại phép lỗi thì chỉ ghi log, không chạy lại.
- Core:
  - Ô quyết định OA-OD vẫn nhập id thô.
  - Xuất mốc chuỗi audit ra kho chỉ-ghi-một-lần.
  - `PermissionCatalogueIT` vẫn phụ thuộc thứ tự chạy.
- Dữ liệu:
  - Thống nhất mã dân tộc (`01` hay `KINH`) và mã VietinBank (`ICB` hay `CTG`) với seed dev.
  - Job phát hành thật chưa đọc `release-data/`.

**Chờ PO / pháp lý**
- Q9: CORE-011, CORE-032.
- Q15: ngân hàng pilot.
- Q18: step-up cho 08/CK.
- Q20: ký XSD, mẫu VSS, 221 kịch bản golden, dữ liệu DRAFT.
- Mới: kỳ so sánh của báo cáo chênh lệch là kỳ đã đóng hay kỳ đã duyệt.

**Đã sửa 6 test lỗi có sẵn (2026-12-15):**
- `AssignmentIT`: lỗi ở code, không phải ở test. `AssignmentService` kiểm tra tổng ngày tạm chuyển trong năm trước khi kiểm tra trùng khoảng. Với một đợt trùng đợt đang có, tổng ngày cộng cả đợt cũ nên API đòi văn bản đồng ý thay vì từ chối vì trùng. Nay kiểm tra trùng chạy trước.
- 5 test upload frontend: `File`/`Blob` của jsdom không serialize được bằng `FormData`/`fetch` của Node (undici). `src/test/setup.ts` nay đổi các file đó sang `File` của Node trước khi request đi (bọc ngoài MSW).
- Vì 5 test upload nay chạy hết luồng, máy bị tải thêm và test khác thỉnh thoảng quá thời gian chờ khi mỗi lõi CPU chạy một worker. Vitest nay giới hạn `maxWorkers: '50%'`.

Kết quả sau khi sửa: backend 812/812 (module `app`; 1514/1514 tính cả các module), frontend 592/592 (pass 4 lần liên tiếp), `tsc` sạch. CI có thể bật mà không đỏ do các test này.

---

## Phụ lục: tình trạng các phát hiện của đợt rà soát DB cùng ngày

| Phát hiện | Tình trạng |
|---|---|
| Chưa có Flyway; DDL baseline bị sửa tại chỗ; không có đường nâng cấp cho DB có dữ liệu | **Đã làm:** baseline `ddl/000–007` đóng băng (`BASELINE.sha256`), runner `SchemaMigrator` (`./gradlew :app:dbMigrate`), migration ở `database/postgresql/migrations/` |
| Cột v0.8 của `hr.contract` được ALTER tay | **Đã làm:** chuyển thành migration `hr/V202612071200` có CHECK và comment `pii:` |
| Chưa có CI chạy squawk và test nâng cấp từ bản release trước; app chưa kiểm version schema khi khởi động | **Đã làm 2026-12-14** (nhánh `dev3`): `.github/workflows/ci.yml` (build, squawk, test nâng cấp từ baseline), `SchemaVersionGuard` (mặc định không cho app khởi động khi DB thiếu migration), `./gradlew :app:dbCheck`. Migration mới phải có `SET statement_timeout`. CI chưa chạy thật vì chưa push |
| `DESIGN.md` lệch với DDL | Đã cập nhật §12; các phần khác chưa đồng bộ |
| `PermissionCatalogueIT` phụ thuộc thứ tự chạy (permission test `pay.test_balance.import` của `ImportIT` rò vào DB dùng chung) | Chưa sửa |
