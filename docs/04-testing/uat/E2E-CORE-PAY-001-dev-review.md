# E2E-CORE-PAY-001 – Đánh giá kỹ thuật của Developer

Đầu vào: [E2E-CORE-PAY-001-results.md](E2E-CORE-PAY-001-results.md) (30 lỗi FE-BUG-001..030), bằng chứng trong `evidence/E2E-CORE-PAY-001/`.

| Mục | Giá trị |
|---|---|
| Ngày đánh giá | 2026-12-05 |
| Build | `a9caaeb` (nhánh `pay/pit`, working tree có thay đổi chưa commit), backend pid 2803058 :8080, Vite :8081 |
| Phương pháp | Đọc mã nguồn FE/BE, đọc log backend (`~/.gradle/daemon/9.8.1/daemon-2764491.out.log`, stdout của `bootRun`), truy vấn chỉ đọc DB `yhrm` (container `yhrm-postgres`), probe Playwright chỉ đọc (`scratchpad/e2e/devreview/probe1.mjs`). Không sửa code, không restart, không reset DB, không tạo dữ liệu mới. |
| Phạm vi | Chỉ đánh giá kỹ thuật. Câu hỏi về hành vi nghiệp vụ mong đợi được đánh dấu **[BA]**; BA đang đánh giá song song. |

## 1. Tóm tắt

| Kết luận | Số lượng | Defect |
|---|---|---|
| Xác nhận (Confirmed) | 25 | 001–022, 028, 029, 030 |
| Không tái hiện được | 0 | (riêng một phần của 010, thông báo `payer-account-required` ở E2E-37, đã có bản dịch nên nhiều khả năng UI hiển thị tiếng Việt, xem mục 010) |
| Không phải lỗi kỹ thuật | 5 | 023, 024, 025 (đúng thiết kế hiện tại, cần BA quyết định), 026, 027 (cải tiến UX / thuật ngữ) |

**Lỗi bắt nguồn từ backend nhưng lộ ra trên frontend:** 002 (Core – SSE thông báo), 003 (Payroll – projection TK ngân hàng không ai ghi), 014 (T&A – hình thức đồng ý OT bị gán cứng), 019 (Payroll – khoản hệ thống được seed với tên = mã), 029 (Payroll – không snapshot TTCP). Các lỗi có một phần backend: 009, 010, 011, 015, 016, 017, 018, 020.

**Đối chiếu số liệu:** đã kiểm tra `pay.result_line` của NV00020 trong bảng lương `01a243fa-…`: SI_EE 8 % × 30.000.000 = 2.400.000, HI_EE 1,5 % = 450.000, UI_EE 1 % = 300.000, tổng **3.150.000**; thực lĩnh = 7.632.173 − 3.150.000 − 0 = **4.482.173**. DB lưu `rate` đúng là 1.5 và 0.5. **Không có lỗi tính toán.** Việc đóng BH trên mức đủ tháng khi chỉ làm 3 ngày (do chốt công sớm) là câu hỏi **[BA]**, không phải lỗi engine.

### Các nguyên nhân gốc chính

| # | Nguyên nhân gốc | Vị trí | Defect bị ảnh hưởng |
|---|---|---|---|
| R1 | `NotificationStreams.push` gọi `emitter.completeWithError()` trên một SSE emitter đã chết; lệnh này ném `IllegalStateException` ra khỏi callback `afterCommit`, nên request trả 500 dù transaction đã commit | `backend/src/modules/core/.../application/NotificationStreams.java:44-46`, `NotificationService.java:162`, `:396-400` | 002 |
| R2 | `RunStore.personsWithBank` đọc `pay.ext_hr_bank_split`, nhưng không có listener nào ghi bảng này (`PeopleListener` không xử lý `people.BankAccountChanged`). Bảng có 0 dòng, trong khi `hr.bank_account` có 17 dòng ACTIVE | `backend/src/modules/payroll/.../infra/run/RunStore.java:810-819`, `application/run/RunCalculator.java:397,423`, `application/inbound/PeopleListener.java` | 003 |
| R3 | Cột "Đơn giá" dùng `formatMoney` (VND, 0 chữ số thập phân), nên 1.5 → "2" và 0.5 → "1" | `frontend/src/shared/format.ts:26-32`; dùng ở `payroll/areas/runs/RunTabs.tsx:109`, `payslips/PayslipContentView.tsx:74`, `runs/SimulationPage.tsx:318` | 004 |
| R4 | Locale antd bị bọc 2 lớp: Vite 8 (Rolldown) prebundle `antd/locale/vi_VN` (CJS) thành `export default require_vi_VN()`, nên giá trị import ra là `{ default: {...locale} }`. `ConfigProvider` không thấy `Form`, `DatePicker`… nên rơi về tiếng Anh. Probe xác nhận: `keys = ["default"]`, `hasForm = false`; nhãn trên form là "(optional)" | `frontend/src/app/providers.tsx:9-10,21,28`; `node_modules/.vite/deps/antd_locale_vi___VN.js` (cuối file) | 012 (toàn bộ "(optional)", "Select date", "100 / page", nút "Cancel") |
| R5 | API của T&A chỉ trả `employmentId` / `payGroupId`; projection `att.ext_*` không có mã NV, họ tên hay mã nhóm. FE hiển thị `id.slice(0,8)` hoặc `slice(-8)`. Với UUIDv7, 8 ký tự đầu là tiền tố thời gian nên trùng nhau | `time-attendance/areas/periods/components.tsx:44-51` (`ShortId`), `leave/components.tsx:72-78` (`EmploymentRef`), `schedules/ScheduleAssignmentsPage.tsx:134`, `overtime/OvertimeRequestDetailPage.tsx:149` | 005, 006, 007, 008 |
| R6 | Thông điệp từ server chỉ có tiếng Anh (backend không đọc `Accept-Language`); FE hiển thị `detail` / `message` thô thay vì ánh xạ theo `code` | `shared/components/ProblemAlert.tsx:26-28`, `people/areas/person/HirePage.tsx:718`, `payroll/areas/runs/RunTabs.tsx:182,195`; BE `payroll/.../domain/run/RunChecks.java:94-126` | 010, một phần 011 |
| R7 | Việc đổi ngôn ngữ chỉ đổi trong bộ nhớ, không lưu. Khi tải lại, `/me.locale = vi-VN` ghi đè. Backend không có API cho người dùng tự đổi locale | `shared/layouts/AdminLayout.tsx:141-144`, `app/App.tsx:27-35`, `core/.../web/MeController.java` (chỉ có GET) | 017 |

## 2. Bảng tổng hợp

Ước lượng: S ≤ 0,5 ngày · M ≤ 2 ngày · L > 2 ngày. Rủi ro hồi quy: Thấp / TB / Cao.

| ID | Kết luận | Tầng | Nguyên nhân (ngắn) | Ước lượng | Rủi ro | Nhóm |
|---|---|---|---|---|---|---|
| 001 | Confirmed | FE | Mọi 401 đều gắn `reason=unauthenticated` | S | Thấp | G9 |
| 002 | Confirmed | **BE** (Core) | R1 – SSE emitter chết ném lỗi trong afterCommit | S | Thấp | G1 |
| 003 | Confirmed | **BE** (Payroll) | R2 – projection `ext_hr_bank_split` rỗng | M | TB | G2 |
| 004 | Confirmed | FE | R3 – tỷ lệ định dạng như tiền | S | Thấp | G3 |
| 005 | Confirmed | FE + thiếu API | R5 | M (cả nhóm) | Thấp | G4 |
| 006 | Confirmed | FE + thiếu API | R5 | (G4) | Thấp | G4 |
| 007 | Confirmed | FE + thiếu API | R5, bộ lọc là ô nhập UUID | (G4) | Thấp | G4 |
| 008 | Confirmed | FE | R5 – `assignmentKey`, `workflowInstanceId` thô | (G4) | Thấp | G4 |
| 009 | Confirmed | BE + FE | Summary do module nguồn tạo không có NV; schema không có nhãn; FE in key thô | L | TB | G6 |
| 010 | Confirmed (một phần không tái hiện) | BE + FE | R6 | M | Thấp | G5 |
| 011 | Confirmed | FE (+ BE) | Thiếu key i18n; severity BE `WARN`/`BLOCK` ≠ FE `WARNING`/`BLOCKING` | M | Thấp | G5 |
| 012 | Confirmed | FE / build | R4 | S | TB (cần test build prod) | G5 |
| 013 | Confirmed | FE | Thiếu `required` có điều kiện trên form | S | Thấp | G7 |
| 014 | Confirmed | **BE** (T&A) + FE | `consent()` gán cứng `"ESS"` | M | TB | G9 |
| 015 | Confirmed | BE (People) + FE | People chỉ kiểm tra định dạng, checksum chỉ có ở Payroll | S (+ xác nhận pháp lý) | TB | G7 |
| 016 | Confirmed | FE + BE | `JSON.stringify` wrapper; danh sách khóa chỉ gồm khóa mà cấu hình tham chiếu | M | Thấp | G8 |
| 017 | Confirmed | FE + BE | R7 | M | Thấp | G5 |
| 018 | Confirmed | BE + FE | List ESS trả `content = null`, FE đọc `content.totals.net` | S | Thấp | G8 |
| 019 | Confirmed | **BE** (seed khoản hệ thống) + FE | `componentIds` seed `name = name_en = code` | S | Thấp | G5 |
| 020 | Confirmed | FE (+ default DB) | `calc_mode` mặc định PROVISIONAL trước lần tính đầu | S | Thấp | G8 |
| 021 | Confirmed | FE | Gọi `/core/process-types` không kiểm tra quyền | S | Thấp | G6 |
| 022 | Confirmed (Trivial) | FE/BE contract | Dùng 404 để biểu thị "không có" | S | Thấp | G9 |
| 023 | Không phải lỗi KT | – | Năm thuế = năm của tháng thuế 01/2027, đúng dữ liệu **[BA]** | S (đổi nhãn) | Thấp | G8 |
| 024 | Không phải lỗi KT | – | Mô phỏng cộng dồn các bảng lương trước đó trong cùng tháng thuế theo thiết kế; FE không hiển thị phần này **[BA]** | M | Thấp | G8 |
| 025 | Không phải lỗi KT | – | FE khớp BE: xem file chi cần `pay.bankfile.generate` **[BA]** | S | Thấp | G9 |
| 026 | Không phải lỗi KT (cải tiến) | FE | UX wizard tiếp nhận **[BA/UX]** | M | Thấp | G9 |
| 027 | Không phải lỗi KT | FE i18n | Thuật ngữ **[BA]** | S | Thấp | G9 |
| 028 | Confirmed (Trivial) | FE | Prop antd đã deprecated | S | Thấp | G9 |
| 029 | Confirmed | **BE** (Payroll) + data-seed | `run_employee.cost_centre_id` không bao giờ được ghi; seed chỉ có 3/30 phân công có TTCP | M | TB | G2 |
| 030 | Confirmed | FE | Không dùng `kind = INFORMATION` của dòng lương | S | Thấp | G3 |

## 3. Nhóm lỗi trùng / chung nguyên nhân

- **G1 – Workflow / thông báo:** 002.
- **G2 – Đường dữ liệu People → Payroll:** 003 (TK ngân hàng), 029 (TTCP). Cả hai đều là dữ liệu Payroll cần nhưng không được chuyển sang.
- **G3 – Định dạng dòng lương:** 004, 030 (cùng bảng `RunTabs`/`PayslipContentView`, sửa chung một lần).
- **G4 – UUID thay cho tên:** 005, 006, 007, 008. Phần "yêu cầu của ai" của 009 cũng thiếu cùng loại thông tin. Gốc chung: T&A không có trường hiển thị, và People không có API tra cứu hàng loạt theo danh sách `employmentId`. Hook `useEmployeeLabels()` (`time-attendance/areas/timesheets/components.tsx:53-63`) đã làm việc này cho bảng công, nhưng chỉ tải trang đầu 200 NV.
- **G5 – i18n:** 012 (locale antd, R4), 017 (lưu ngôn ngữ, R7), 010 (thông điệp server, R6), 011 (enum thô), 019 (tên khoản hệ thống), 027 (thuật ngữ).
- **G6 – Hộp việc workflow:** 009, 021.
- **G7 – Kiểm tra form:** 013, 015.
- **G8 – Ngữ nghĩa màn hình Payroll:** 016, 018, 020, 023, 024.
- **G9 – Lẻ:** 001, 014, 022, 025, 026, 028.

## 4. Chi tiết từng lỗi

### FE-BUG-001 – Lần đầu vào báo "Phiên làm việc đã hết hạn"
- **Kết luận:** Confirmed. **Tầng:** FE.
- **Nguyên nhân:** `frontend/src/app/App.tsx:20-24`: listener `onUnauthenticated` điều hướng mọi 401 (kể cả `GET /core/me` khi chưa từng đăng nhập) tới `/login?reason=unauthenticated`. `shared/layouts/LoginPage.tsx:64-69` hiển thị `error.unauthenticated` = "Phiên làm việc đã hết hạn…".
- **Sửa:** Chỉ gắn `reason` khi trước đó đã có session, tức `queryClient.getQueryData(meQueryOptions().queryKey)` khác rỗng *trước khi* `removeQueries`; nếu không có thì điều hướng mà không kèm `reason`. **S**, rủi ro thấp.

### FE-BUG-002 – Duyệt bước cuối trả HTTP 500 dù đã áp dụng ⚠ lỗi backend
- **Kết luận:** Confirmed bằng log backend. Cả 3 lần (01:57:27, 02:05:41, 02:16:45 UTC) có cùng stack trace:
  ```
  ERROR ProblemDetailsExceptionHandler : Unhandled exception
  java.lang.IllegalStateException: A non-container (application) thread attempted to use the AsyncContext after an error had occurred ...
    at ResponseBodyEmitter.completeWithError(ResponseBodyEmitter.java:305)
    at vn.yourhrm.core.internal.application.NotificationStreams.push(NotificationStreams.java:45)
    at vn.yourhrm.core.internal.application.NotificationService.lambda$deliver$2(NotificationService.java:162)
    at vn.yourhrm.core.internal.application.NotificationService$1.afterCommit(NotificationService.java:399)
    ... AbstractPlatformTransactionManager.triggerAfterCommit ...
    at vn.yourhrm.core.internal.web.WorkflowController.act(WorkflowController.java:96)
  ```
- **Tầng:** BE (Core). Đây là lỗi backend lộ ra trên FE.
- **Nguyên nhân:**
  1. Bước duyệt cuối gửi thông báo cho người yêu cầu (admin / owner). Admin còn các SSE emitter đã chết trong map, do các tab / context Playwright đóng `notifications/stream` (`ERR_ABORTED` trong `network-failures.json`).
  2. `NotificationStreams.java:42-46`: `send()` ném lỗi, sau đó `completeWithError(e)` *lại* ném `IllegalStateException` vì Tomcat đã xử lý lỗi async. Lệnh này nằm ngoài `try`, nên exception thoát khỏi `push`.
  3. `push` chạy trong `afterCommit` (`NotificationService.java:396-400`). Transaction đã commit (TK ngân hàng, đơn nghỉ, bảng lương đều đã được áp dụng), nhưng exception lan lên `WorkflowController.act`, nên client nhận 500.
  4. Bước không phải bước cuối (thông báo cho người duyệt kế tiếp, không có emitter chết) thì không lỗi. Vì vậy lỗi chỉ xảy ra *tùy lúc*. Trên production, người dùng đóng tab cũng tạo ra emitter chết như vậy.
  5. Rủi ro phụ: exception trong một `TransactionSynchronization.afterCommit` làm Spring bỏ qua các synchronization đăng ký sau nó (ví dụ email, các `afterCommit` khác trong cùng request).
- **Sửa (S):**
  - `NotificationStreams.push`: bọc `completeWithError` trong `try/catch (Exception)`, rồi gỡ emitter khỏi danh sách (`emitters.get(key).remove(emitter)`). Nên dọn key rỗng.
  - `NotificationService.afterCommit`: bọc `action.run()` trong `try/catch` và `log.warn` (best-effort). Tác dụng phụ sau commit không bao giờ được làm hỏng response.
  - Thêm unit test: emitter đã `complete` + `push` thì không ném lỗi.
- **Rủi ro:** thấp.

### FE-BUG-003 – BANK_MISSING cho mọi NV ⚠ lỗi backend
- **Kết luận:** Confirmed. `select count(*) from pay.ext_hr_bank_split` = **0**, còn `hr.bank_account` có 17 ACTIVE và 1 PENDING_VERIFICATION.
- **Tầng:** BE (Payroll).
- **Nguyên nhân:** `RunCalculator.java:397` gọi `store.personsWithBank(...)`, hàm này (`RunStore.java:810-819`) chỉ đọc `pay.ext_hr_bank_split`. Không có code nào ghi vào bảng này (grep toàn repo chỉ thấy câu SELECT và DDL `005_pay.sql:860`). `PeopleListener` không có handler cho `people.BankAccountChanged` (`people/api/BankEvents.java:21-36`). Kết quả: `bankKnown = false` cho mọi NV, và `RunChecks.java:112-114` báo BANK_MISSING. Ngược lại, file chi lương đọc trực tiếp People qua `PayeeBankAccounts` (`BankPaymentFileService.java:173`), nên vẫn ra 14 NV.
- **Sửa (M):** chọn một trong hai phương án:
  - (a) *Nhanh, khuyến nghị:* trong `RunCalculator` dùng `PayeeBankAccounts` (API People, đã dùng cho file chi) để lấy tập person có TK ACTIVE tại `periodEnd`. Bỏ phụ thuộc vào projection.
  - (b) Thêm `@TransactionalEventListener on(BankAccountChanged)` vào `PeopleListener` + `ProjectionStore.upsertBankSplit`, kèm job backfill cho dữ liệu hiện có.
  - Có thể làm (a) ngay, rồi (b) khi cần projection cho mục đích khác.
- **Rủi ro:** TB. Sau khi sửa, BANK_MISSING chỉ còn báo cho An (TK chờ duyệt). Nếu tenant cấu hình `BANK_MISSING: BLOCK` (`RunSettings.java:43`) thì hành vi chặn bảng lương sẽ thay đổi. Cần chạy lại golden / regression bảng lương.

### FE-BUG-004 – Tỷ lệ BH hiển thị bị làm tròn (1,5 → "2", 0,5 → "1")
- **Kết luận:** Confirmed. DB `pay.result_line.rate` của HI_EE = `1.50000000` và OA_OD_ER = `0.50000000`, tức dữ liệu đúng.
- **Tầng:** FE.
- **Nguyên nhân:** `shared/format.ts:26-32` `formatMoney` dùng `maximumFractionDigits: 0` cho VND. Cột "Đơn giá" dùng nó ở `payroll/areas/runs/RunTabs.tsx:109`, `payroll/areas/payslips/PayslipContentView.tsx:74` (dùng chung cho drawer phiếu lương C&B và ESS `MyPayslipsPage`), và `runs/SimulationPage.tsx:318`. Cột này chứa cả đơn giá tiền (1.304.348) lẫn tỷ lệ % (khi `quantity` là cơ sở đóng).
- **Sửa (S):** Định dạng theo loại dòng. Nếu `componentType`/`kind` là CONTRIBUTION (hoặc mã thuộc `*_EE`/`*_ER`) thì dùng `formatNumber` với tối đa 4 chữ số thập phân, thêm hậu tố "%". Trường hợp còn lại giữ `formatMoney`. Tốt hơn nữa: BE trả `rateUnit: 'PERCENT' | 'MONEY'` trên `LineRow` / `PayslipLine`. Cần kiểm tra thêm mẫu PDF phiếu lương (render ở BE / document service) nếu có in đơn giá.
- **Rủi ro:** thấp. Có thể gộp với 030.

### FE-BUG-005 / 006 / 007 / 008 – UUID cắt ngắn thay cho NV / nhóm trả lương (nhóm G4)
- **Kết luận:** Confirmed cả 4.
- **Tầng:** FE, cộng thêm khoảng trống API.
- **Nguyên nhân:**
  - API T&A (`/attendance/attendance-periods`, `/attendance-results/{id}/lines`, `/leave-requests`) chỉ trả id. Probe xác nhận `PeriodView` có `payGroupId` nhưng không có mã nhóm. Các projection `att.ext_hr_employment`, `att.ext_pay_pay_group_assignment` không có mã NV, họ tên hay mã nhóm. Đây là chủ ý tối thiểu hóa PII theo schema-per-module.
  - FE không resolve id ra tên:
    - 005: `periods/AttendanceResultPage.tsx:56,97` và `periods/PeriodDetailPage.tsx:177,197,226` dùng `ShortId` (`periods/components.tsx:44-51`, `id.slice(0,8)`).
    - 006: `leave/LeaveRequestsPage.tsx:125`, `LeaveRequestDetailPage.tsx:66`, `LeaveJobsPage.tsx:169` dùng `EmploymentRef` (`leave/components.tsx:72-78`, `slice(-8)`; comment ghi "no name lookup by id in T&A yet").
    - 007: `periods/PeriodsListPage.tsx:87` (`ShortId`) và bộ lọc dạng `Input` UUID (`:52-60`).
    - 008: `schedules/ScheduleAssignmentsPage.tsx:134` (hiển thị `assignmentKey`) và `overtime/OvertimeRequestDetailPage.tsx:149` (`workflowInstanceId` thô).
  - Cùng mẫu ở `reports/PeriodReports.tsx:80,228` và `reports/TimesheetReports.tsx:304`.
  - Với UUIDv7, `slice(0,8)` là tiền tố thời gian, nên các bản ghi tạo cùng lúc trùng nhau (`01a243d6`).
- **Sửa (M cho cả nhóm):**
  1. People: thêm API tra cứu hàng loạt `GET /people/employees/lookup?employmentIds=…` (hoặc `POST`), trả `employeeNo`, `fullName`, có áp data scope.
  2. FE: tạo component dùng chung `<EmploymentName id>` (batch qua DataLoader / TanStack query theo trang hiện tại) thay cho `ShortId`/`EmploymentRef` trên mọi trang T&A. `useEmployeeLabels` hiện có có thể dùng tạm, nhưng giới hạn 200 NV.
  3. Nhóm trả lương: `<PayGroupName id>` dựa trên danh sách nhóm của Payroll (`/payroll/pay-groups`). Nếu người dùng T&A không có quyền xem nhóm, cần BE T&A đưa `payGroupCode` vào projection (`ext_pay_*`). Bộ lọc 007 đổi thành `Select`.
  4. 008: thay `assignmentKey` bằng mô tả "đơn vị / chức danh" hoặc ẩn; `workflowInstanceId` thành link `/core/workflow/requests/{id}`.
- **Rủi ro:** thấp (chỉ hiển thị). Cần cân nhắc hiệu năng khi có nhiều dòng (batch theo trang).

### FE-BUG-009 – Hộp việc không cho biết yêu cầu của ai
- **Kết luận:** Confirmed. Probe `GET /core/workflow/tasks` (manager.it) trả `summary: {"channel":"HR","bankCode":"VCB","splitType":"REMAINDER","validFrom":"2025-08-01"}`, không có trường NV, `requesterName: "owner@dev.yourhrm.local"`.
- **Tầng:** BE + FE.
- **Nguyên nhân:**
  - BE: summary do module nguồn tạo, ví dụ `people/.../bank/BankAccountService.java:324-332` chỉ đưa bankCode / splitType / validFrom / channel. Có `subjectPersonId` trong `StartRequest` (`shared/workflow/api/WorkflowService.java:51-54`) nhưng task view không trả mã hay tên của đối tượng. `core.process_type.summary_schema` không có nhãn VI/EN cho từng key. Core không phụ thuộc People, nên không tự resolve được.
  - FE: `core/areas/workflow/common.tsx:30-45` (`SummaryCell`) và `:48-60` (`SummaryList`) in nguyên `key: value`.
  - `requesterName` là login vì user seed không có display name (data-seed).
- **Sửa (L):**
  1. Quy ước mới: mọi module khi `workflow.start` thêm `subjectLabel` (ví dụ "NV00020 – Lê Kiểm Thử 050839") vào summary, và thêm `title`/`x-label-vi`/`x-label-en` cho từng thuộc tính trong `summary_schema`. Áp dụng cho hr.BANK_ACCOUNT_CHANGE, HIRE, DEPENDANT, TRANSFER, att.LEAVE, att.OVERTIME, pay.RUN_APPROVAL…
  2. Task API trả `subjectLabel` và schema.
  3. FE hiển thị cột "Đối tượng", dùng nhãn từ schema và định dạng giá trị (ngày, tiền, enum, id → tên).
- **Rủi ro:** TB (chạm nhiều module, cần migrate summary của các instance đang mở hoặc chấp nhận dữ liệu cũ không có nhãn).

### FE-BUG-010 – Thông điệp server tiếng Anh trên UI tiếng Việt
- **Kết luận:** Confirmed, trừ một phần.
- **Tầng:** BE + FE (R6).
- **Nguyên nhân theo từng trường hợp:**
  - *Người phụ thuộc (E2E-18b):* tiêu đề đã dịch ("Thành viên không đủ điều kiện…", key `error.dependant-ineligible` ở `people/areas/family/i18n/vi.json:109`), nhưng `ProblemAlert.tsx:26-28` in thêm `detail` tiếng Anh làm description (ảnh `FE-dependant-no-endmonth-422.png`). Lý do cụ thể (con < 18 → 05/2038) chỉ có trong `detail` tiếng Anh, sinh ở `people/.../family/DependantEligibility.java:83`.
  - *Cảnh báo tiếp nhận:* `people/areas/person/HirePage.tsx:718` hiển thị `w.message ?? w.code`, tức message tiếng Anh từ BE.
  - *Ngoại lệ bảng lương:* message được BE ghi cứng tiếng Anh và lưu vào `run_employee.exceptions` (`payroll/.../domain/run/RunChecks.java:94-126`). FE in nguyên (`RunTabs.tsx:182,195`).
  - *File chi lương `payer-account-required` (E2E-37):* **không tái hiện được trên UI**. `BankFilesPage.tsx:37` → `useFeedback.failed` tra `error.payer-account-required`, và key có ở `payroll/common/i18n/problems.vi.json:158`. Harness không chụp được toast (không có `ui-error` lúc 02:20:02); tester ghi theo body network.
- **Sửa (M):**
  - FE: `ProblemAlert` không hiển thị `detail` khi đã có bản dịch theo `code`. Chỉ hiện `detail` ở chế độ dev hoặc khi không có bản dịch.
  - BE: thêm `params` / `violations[]` có cấu trúc (code + tham số, ví dụ `{code:'end-month-required', maxMonth:'2038-05'}`) để FE dịch.
  - Ngoại lệ bảng lương: FE ánh xạ `exception.<code>` kèm tham số (pct, ngưỡng). Lâu dài: BE lưu `params` JSON cạnh message.
  - HirePage: dịch `warnings[].code`.
- **Rủi ro:** thấp.

### FE-BUG-011 – Enum / trạng thái thô
- **Kết luận:** Confirmed.
- **Tầng:** FE chủ yếu, một phần BE.
- **Nguyên nhân (một số vị trí điển hình):**
  - `HirePage.tsx:694` (`status` thô trong `doneSubtitle`), `:723` (`missingData.join(', ')`).
  - `shared/components/StatusTag.tsx:29` fallback `defaultValue: status` khi thiếu key, ví dụ `PENDING_VERIFICATION`.
  - `people/areas/employment/CompensationTab.tsx:125,220`: `salary.actions` thiếu `HIRE` (`employment/i18n/vi.json:184-189`).
  - **Không khớp enum severity:** BE dùng `BLOCK`/`WARN`/`OFF` (`RunChecks.java`), FE `SeverityTag` (`payroll/areas/runs/components.tsx:45-48`) chỉ có `BLOCKING`/`ERROR`/`WARNING`/`INFO` (`runs/i18n/vi.json:56`). Hệ quả là hiển thị "WARN" thô và **màu sai** (WARN có màu xanh thay vì vàng).
  - Thông báo "Import ATT_PUNCH_EXCEL: COMMITTED": template BE `core/.../CoreNotificationTemplates.java:64-66` chèn mã thô.
  - Ghi chú mô phỏng "attendance-overridden · tax-residency-unknown…" là mã cảnh báo BE, FE chưa map.
- **Sửa (M):** bổ sung key i18n cho từng enum; sửa `SeverityTag` theo `BLOCK`/`WARN`; template thông báo dùng nhãn (`importTypeLabel`, `statusLabel`). Đề xuất thêm một test quét các enum từ OpenAPI và đối chiếu với key i18n.
- **Rủi ro:** thấp.

### FE-BUG-012 – Locale antd không phải tiếng Việt
- **Kết luận:** Confirmed bằng probe: `import('/node_modules/.vite/deps/antd_locale_vi___VN.js')` trả `{default: {default: {...}}}`, nên `Object.keys(viVN) = ["default"]`; `viVN.default.Form.optional = "(Tùy chọn)"`. Nhãn thực tế trên `/people/hires/new` là "(optional)".
- **Tầng:** FE / build (Vite 8, Rolldown, CJS interop).
- **Nguyên nhân:** `app/providers.tsx:9-10` `import viVN from 'antd/locale/vi_VN'`. File `antd/locale/vi_VN.js` là `module.exports = require('../lib/locale/vi_VN')` (CJS, `__esModule`); prebundle Rolldown sinh `export default require_vi_VN()`. Kết quả `ConfigProvider` nhận object không có `Form`/`DatePicker`/`Pagination`/`Modal`, rơi về en_US. Hệ quả: "(optional)", "Select date/month", "Start date/End date", "100 / page", nút "Cancel" mặc định của `Modal` (`payroll/areas/gl/forms.tsx:255-258` không đặt `cancelText`).
- **Sửa (S):** `import viVN from 'antd/es/locale/vi_VN'` và `enUS from 'antd/es/locale/en_US'` (ESM, có sẵn), hoặc unwrap `(m as any).default ?? m`. Thêm test kiểm tra `viVN.Form.optional` tồn tại.
- **Rủi ro:** TB. Cần kiểm tra cả `vite build` (prod) lẫn vitest. Mọi form trong app đổi nhãn, nên selector E2E dựa trên "(optional)" (ví dụ `lib.mjs:fi()`) phải cập nhật.

### FE-BUG-013 – Form người phụ thuộc: "(optional)" nhưng thực chất bắt buộc
- **Kết luận:** Confirmed.
- **Tầng:** FE.
- **Nguyên nhân:** `people/areas/family/DependantsTab.tsx:224` (`toMonth`) và `:231` (`evidenceDocumentIds`) không có `rules`. BE bắt buộc: `DependantEligibility.java:83` (`end-month-required` cho con < 18) và `DependantService.java:357` (`evidence-required`). Nút "Kiểm tra điều kiện" (`DependantService.validate`, `:127`) không kiểm tra hồ sơ, vì hồ sơ được kiểm tra sau eligibility.
- **Sửa (S):** `evidenceDocumentIds` `required` (min 1). `toMonth` `required` khi lý do là con < 18, tự gợi ý tháng sinh + 18 năm. Cho phép tải hồ sơ ngay trong drawer. BE: đưa `evidence-required` vào kết quả `validate`.
- **Rủi ro:** thấp.

### FE-BUG-014 – OT: HR ghi nhận đồng ý nhưng lưu "Tự xác nhận trên ESS" ⚠ lỗi backend
- **Kết luận:** Confirmed.
- **Tầng:** BE (T&A) + FE.
- **Nguyên nhân:** `time-attendance/.../application/overtime/OvertimeService.java:172-180`: `consent(id)` luôn gọi `store.recordConsent(id, "ESS")`, bất kể người gọi là NV hay HR. Endpoint `POST /overtime-requests/{id}/consent` (`OvertimeController.java:70-74`) không nhận body. FE `OvertimeRequestDetailPage.tsx:41-48,105` chỉ có nút xác nhận, không chọn hình thức hay chứng từ. Trong khi đó, form tạo mới có chọn `consentMethod` (`overtime/components.tsx:161-166`).
- **Sửa (M):** endpoint nhận `{consentMethod: PAPER|MANAGER_RECORDED, evidenceDocumentId?}`. `ESS` chỉ được phép khi actor là chính NV (endpoint ESS). FE mở modal chọn hình thức và đính kèm. Lưu ý: `OvertimeService.java:514` chỉ coi `ESS`/`PAPER` là đồng ý hợp lệ, nên `MANAGER_RECORDED` có thể chặn bước gửi duyệt **[BA]** (Điều 107 BLLĐ: HR ghi nhận có được không).
- **Rủi ro:** TB (bằng chứng pháp lý; dữ liệu cũ đã ghi sai `ESS` cần rà soát).

### FE-BUG-015 – MST sai số kiểm tra vẫn được chấp nhận
- **Kết luận:** Confirmed.
- **Tầng:** BE (People) + FE.
- **Nguyên nhân:** People là SoR nhưng chỉ kiểm tra định dạng: `people/.../domain/person/PersonRules.java:26` (`^(\d{10}|\d{12})$`). FE `HirePage.tsx:334` dùng `PATTERNS.TAX_CODE`. Checksum chỉ có ở Payroll: `payroll/.../domain/pit/TaxCodes.java` (`INVALID_CHECK_DIGIT`, `:21`), được ghi chú `[verify-legal]` cho trọng số.
- **Sửa (S):** chuyển thuật toán checksum sang module dùng chung (`shared/common`) và dùng ở People. Có thể chọn cảnh báo thay vì chặn, vì MST 12 số (CCCD) không có checksum kiểu cũ. FE kiểm tra tương tự. Cần tư vấn thuế xác nhận trọng số **[BA/pháp lý]**.
- **Rủi ro:** TB (dữ liệu seed hoặc hiện có có thể không qua checksum; nên bắt đầu ở mức cảnh báo).

### FE-BUG-016 – Giá trị pháp lý hiển thị JSON thô; mặc định chỉ 3 khóa
- **Kết luận:** Confirmed.
- **Tầng:** FE + BE.
- **Nguyên nhân:** `payroll/areas/formulas/LegalValuesPage.tsx:26-30` `show()` gọi `JSON.stringify` trên wrapper `{value, overridden}`. BE `RunConfigSnapshotService.preview` (`:72-81`) chỉ lấy các khóa mà *cấu hình thành phần* tham chiếu (`keys(period, extraKeys)`), không gồm khóa kernel dùng (tỷ lệ BH, biểu thuế, giảm trừ).
- **Sửa (M):** FE unwrap `value` và render theo kiểu (số / tiền / %, bảng bậc thuế thành bảng). BE trả thêm các khóa kernel (danh mục từ legal pack) hoặc cung cấp endpoint danh mục để chọn.
- **Rủi ro:** thấp.

### FE-BUG-017 – Không giữ ngôn ngữ EN sau khi tải lại
- **Kết luận:** Confirmed bằng code và probe (`localStorage` chỉ có `yhrm.workspace`; `/me.locale = "vi-VN"`).
- **Tầng:** FE + BE.
- **Nguyên nhân:** `shared/layouts/AdminLayout.tsx:141-144` `onLanguage` chỉ gọi `changeLanguage(next)` (đổi trong bộ nhớ). `app/App.tsx:27-35` mỗi lần query `me` cập nhật thì đặt lại ngôn ngữ theo `me.locale`. Vì vậy ngôn ngữ về VI khi tải lại, và có thể cả khi `/me` refetch giữa phiên. `core/.../web/MeController.java` chỉ có GET; không có API cho người dùng tự đổi `locale`.
- **Sửa (M):** BE `PATCH /api/v1/core/me/preferences {locale}` (S). FE gọi API này rồi `invalidate(me)`; tạm thời có thể lưu `localStorage` và ưu tiên nó hơn `me.locale` (S).
- **Rủi ro:** thấp.

### FE-BUG-018 – ESS "Phiếu lương của tôi": cột Thực lĩnh trống, cột không tiêu đề
- **Kết luận:** Confirmed.
- **Tầng:** BE + FE.
- **Nguyên nhân:** BE `PayslipSelfService.java:45` gọi `payslips.view(p, false)`, mà `PayslipService.java:314-318` đặt `content = null` khi `withContent = false`. FE `payroll/areas/ess/MyPayslipsPage.tsx:57` đọc `p.content.totals.net`, nên luôn trống. Cột không tiêu đề là cột `state` (`:58-62`, `title: ''`), chỉ có chữ khi SUPERSEDED, và cột PDF.
- **Sửa (S):** thêm `netAmount` (và `grossAmount`) vào `PayslipView` ở BE. FE dùng trường này; gộp trạng thái vào cột tháng hoặc đặt tiêu đề "Trạng thái".
- **Rủi ro:** thấp.

### FE-BUG-019 – Mã khoản hệ thống thay cho tên ⚠ lỗi backend
- **Kết luận:** Confirmed. DB `pay.salary_component`: các dòng `is_system = true` có `name = name_en = code` (BASE_SALARY, SI_EE, OT_PAY, UNPAID_DEDUCTION…).
- **Tầng:** BE (seed) + FE.
- **Nguyên nhân:** `payroll/.../infra/run/RunStore.java:821-830` `componentIds()` tự seed khoản hệ thống với `name = :name = code`. Màn mô phỏng có tên đúng vì lấy tên trực tiếp từ dòng kernel (`domain/calc/GrossToNet.java:285`, "Lương cơ bản theo ngày công"). Dòng bảng lương thì join `salary_component`. FE `RunTabs.tsx:102` in `code` + `componentName`, nên thành "BASE_SALARY BASE_SALARY". GL: `domain/gl/GlJournalBuilder.java:118` dùng mã khoản làm "Diễn giải".
- **Sửa (S):** seed tên VI/EN từ `KernelCodes` / kernel, kèm migration `update … set name/name_en … where is_system and name = code`. FE không lặp khi `name == code`. GL dùng tên khoản (theo `PayrollLabels`) cho diễn giải.
- **Rủi ro:** thấp.

### FE-BUG-020 – Bảng lương mới tạo báo "Tạm tính (chưa chốt công)"
- **Kết luận:** Confirmed. Sau khi tính, DB = FINAL.
- **Tầng:** FE, với nguồn gốc từ default DB.
- **Nguyên nhân:** `database/postgresql/ddl/005_pay.sql:1199` `calc_mode DEFAULT 'PROVISIONAL'`. Chế độ chỉ được quyết định khi tính (`RunCalculator.java:237-240`). FE `payroll/areas/runs/RunDetailPage.tsx:160,214` hiển thị nhãn và alert ngay từ DRAFT.
- **Sửa (S):** FE ẩn `calcMode`/alert khi run chưa được tính (status DRAFT hoặc chưa có `calculatedAt`). Hoặc BE trả `calcMode = null` trước lần tính đầu.
- **Rủi ro:** thấp.

### FE-BUG-021 – Hộp việc của quản lý gọi `/core/process-types` bị 403
- **Kết luận:** Confirmed (12 lần 403 trong `network-failures.json`).
- **Tầng:** FE.
- **Nguyên nhân:** `core/areas/workflow/TasksPage.tsx:31` `useQuery(processTypesQuery)` không có điều kiện. API yêu cầu `WORKFLOW_DEFINITION_VIEW` tenant-wide (`core/.../web/WorkflowDefinitionController.java:55-56`). Bộ lọc đã lấy được loại quy trình từ chính danh sách task (`:34-43`).
- **Sửa (S):** `enabled: usePermission(CORE.WORKFLOW_DEFINITION_VIEW)` (`shared/auth/me.ts:71`).
- **Rủi ro:** thấp.

### FE-BUG-022 – Tab Hợp đồng gây console 404
- **Kết luận:** Confirmed (Trivial).
- **Tầng:** FE/BE contract.
- **Nguyên nhân:** `people/areas/contracts/api.ts:287` gọi `/contracts/current`; BE trả 404 khi không có HĐ hiệu lực (ngữ nghĩa "không có", không phải lỗi). Trình duyệt luôn log 4xx. UI vẫn xử lý đúng.
- **Sửa (S):** BE trả `200 null` / `204`, hoặc FE lấy từ danh sách HĐ.
- **Rủi ro:** thấp.

### FE-BUG-023 – Phiếu 12/2026 ghi "Lũy kế năm 2027"
- **Kết luận:** Không phải lỗi kỹ thuật. `PayslipContent.Ytd.taxYear` là năm của *tháng thuế*; tháng thuế của bảng lương này là 01/2027 (theo ngày chi trả 05/01/2027). FE `PayslipContentView.tsx:99` hiển thị đúng dữ liệu.
- **[BA]:** quyết định nhãn ("Lũy kế năm tính thuế 2027, tính từ tháng thuế 01/2027"). Đổi nhãn i18n là S.

### FE-BUG-024 – Mô phỏng cộng dồn bảng lương đã duyệt cùng tháng thuế
- **Kết luận:** Không phải lỗi kỹ thuật. Assembler lấy thu nhập và thuế đã kê khai trước đó trong cùng tháng thuế (`CalcInputAssembler.java:454`, `pit.prior(...)`) để tính thuế theo tháng đúng quy định. Mô phỏng dùng cùng assembler.
- **Khoảng trống FE:** `SimulationPage` không hiển thị phần "đã tính trong tháng thuế". **[BA]** chọn mô phỏng độc lập hay hiển thị phần lũy kế. M nếu cần thêm khối hiển thị (BE đã có dữ liệu `prior`).

### FE-BUG-025 – hr.viewer bị chặn trang File chi lương
- **Kết luận:** Không phải lỗi kỹ thuật. FE (`payroll/menu.ts:100`, route) khớp BE: list / get / download file chi đều yêu cầu `pay.bankfile.generate` (`BankPaymentFileController.java:50-62`). `pay.bankfile.view` theo định nghĩa chỉ dùng cho *mẫu* file (`PayrollPermissions.java:107-117`). Menu đã ẩn mục này; tester mở bằng URL.
- **[BA]:** có cần quyền "xem file chi" tách riêng hay không. Nếu có: BE thêm quyền và FE tách nút tạo (M).

### FE-BUG-026 – UX wizard tiếp nhận / ô "mã tài liệu"
- **Kết luận:** Không phải lỗi kỹ thuật (cải tiến).
- **Ghi chú kỹ thuật:** mã phụ cấp nên là `Select` từ `/payroll/salary-components` (Payroll đã có `payroll/common/Pickers.tsx`). Địa điểm và TTCP mặc định của đơn vị: Core có dữ liệu org unit, FE có thể điền sẵn. Bước Xem lại thiếu trường. Các ô "mã tài liệu" nên dùng upload component của document service. Ước lượng M. **[BA/UX]** ưu tiên.

### FE-BUG-027 – "Loại nhân viên" và "Nhóm nhân viên"
- **Kết luận:** Không phải lỗi kỹ thuật. Đây là thuật ngữ trong file i18n; đổi chuỗi là S. **[BA]** chốt thuật ngữ.

### FE-BUG-028 – Cảnh báo React / antd trong console
- **Kết luận:** Confirmed (Trivial). `console-errors.json`: `destroyInactiveTabPane` ×23 (`payroll/areas/gl/GlMappingsPage.tsx:35`, `runs/RunDetailPage.tsx:171`, `inputs/InputsPage.tsx:70`, `ess/MyTaxPage.tsx:58`, `payslips/PayslipsPage.tsx:76`), `addonAfter` ×12 (10 chỗ), `rowKey` có `index` (`runs/SimulationPage.tsx:312`, `people/areas/ess/MyProfilePage.tsx:95,114,131,149`), "circular references" ×9 (cảnh báo của rc-field-form khi giá trị form chứa object vòng, cần khoanh vùng thêm).
- **Sửa (S):** `destroyOnHidden`, `Space.Compact`, `rowKey` ổn định.

### FE-BUG-029 – Bút toán GL không có TTCP / đơn vị ⚠ lỗi backend
- **Kết luận:** Confirmed. `pay.run_employee` của run: 15 dòng, `cost_centre_id` 0/15, `org_unit_id` 15/15. `pay.gl_journal_line`: 64 dòng, đều không có TTCP và đơn vị. `pay.gl_mapping.segment_rules = {"cost_centre":"DEBIT"}`, tức mapping yêu cầu TTCP ở vế Nợ.
- **Tầng:** BE (Payroll) + data-seed.
- **Nguyên nhân:**
  - TTCP: `RunStore.java:721-727` insert `run_employee` không có cột `cost_centre_id`. `GlJournalStore.java:46-58` đọc `e.cost_centre_id`, nên luôn null. Payroll không có projection TTCP của phân công.
  - Seed: `hr.assignment` chỉ 3/30 dòng có `cost_centre_id`.
  - Đơn vị: mapping không cấu hình `org_unit`, nên trống là đúng theo cấu hình `GlJournalBuilder.java:129-131` **[cần kiểm tra cấu hình]**.
- **Sửa (M):** snapshot TTCP mặc định của phân công (People API / projection `ext_hr_assignment`) vào `run_employee.cost_centre_id` khi tạo run. Bổ sung TTCP cho dữ liệu mẫu (`scripts/sample-data`).
- **Rủi ro:** TB. Số dòng và cách gộp GL sẽ thay đổi (tách theo TTCP).

### FE-BUG-030 – UNPAID_DEDUCTION hiển thị như khoản dương
- **Kết luận:** Confirmed. DB: `source_ref.kind = "INFORMATION"`, `component_type = INFORMATION` (dòng thông tin, không cộng vào tổng: `GrossToNet.java:300`).
- **Tầng:** FE.
- **Nguyên nhân:** `ResultLine.kind` có trong API (`payroll/areas/runs/api.ts:154`), nhưng `RunTabs.tsx:101-123` không dùng.
- **Sửa (S):** hiển thị dòng `kind = INFORMATION` dạng mờ / nghiêng kèm tag "Thông tin", tách nhóm, không in đậm số tiền. Áp dụng tương tự cho phiếu lương.
- **Rủi ro:** thấp. Gộp với 004.

## 5. Thứ tự sửa đề xuất

| Đợt | Lỗi | Lý do | Ước lượng |
|---|---|---|---|
| 1 | **002** (Core SSE / afterCommit) | 500 giả trên mọi quy trình duyệt; người dùng bấm lại; có thể làm mất các tác vụ sau commit | S |
| 1 | **012** (locale antd) | Sửa 1 dòng, xóa phần lớn chữ tiếng Anh trên mọi form | S |
| 1 | **004 + 030** (định dạng dòng lương) | Phiếu lương gửi NV in sai tỷ lệ | S |
| 2 | **003** (BANK_MISSING) | Danh sách ngoại lệ vô dụng; nguy cơ chặn bảng lương nếu cấu hình BLOCK | M |
| 2 | **019, 018, 020, 021, 001** | Các sửa nhỏ, độc lập, giá trị cao | 5 × S |
| 3 | **017** (lưu ngôn ngữ, BE + FE) | Yêu cầu NFR-SAAS-013 | M |
| 3 | **014** (đồng ý OT) | Bằng chứng pháp lý sai; cần BA chốt cách ghi nhận của HR | M |
| 4 | **005–008** (UUID → tên, API tra cứu People) | Đối chiếu kết quả chấm công hiện không làm được | M |
| 4 | **011 + 010** (enum, thông điệp server, severity) | i18n tổng thể; làm cuốn chiếu theo module | M |
| 5 | **009** (ngữ cảnh hộp việc) | Cần quy ước chung cho mọi module | L |
| 5 | **013, 015** (kiểm tra form; 015 cần xác nhận checksum) | | S + S |
| 6 | **029** (TTCP trên GL) + **016** (giá trị pháp lý) | | M + M |
| 7 | **022, 028** | Trivial | S |
| Chờ BA | 023, 024, 025, 026, 027 | Quyết định nghiệp vụ / UX | – |

**Ghi chú kiểm thử lại:**
- Sau khi sửa 012, các script E2E dùng regex `(optional)` (`scripts/lib.mjs`, hàm `fi()`) phải cập nhật thành "(Tùy chọn)".
- Sau khi sửa 003, chạy lại bảng lương HQ 12/2026 trên môi trường mới. Bảng lương hiện tại đã APPROVED và đã có file chi / GL, không tính lại được.
- Lỗi 002 tái hiện được bằng cách mở `notifications/stream` của người yêu cầu, ngắt kết nối đột ngột, rồi duyệt bước cuối.

## 6. Kết quả sửa lỗi P1

Phạm vi: FE-BUG-002, 003, 004, 005, 006, 009, 010, 014, 018, 019 (phần phiếu lương). Có làm thêm phần rẻ của 007 (tên nhóm trả lương), 030 (đánh dấu dòng thông tin) và một phần 011 (mức BLOCK/WARN). **Không** sửa BA-01 và các lỗi không phải P1. Không commit. Không khởi động lại backend/frontend. Không reset DB, không chạy seed.

**Cần khởi động lại backend** để có hiệu lực mọi thay đổi BE. Lưu ý: khi chạy test, Gradle đã build lại các jar module trong `build/libs` mà backend đang chạy dùng, nên cần khởi động lại sớm.
**Không có thay đổi DDL, migration hay seed bắt buộc.** Có hai ghi chú dữ liệu ở FE-BUG-019 và FE-BUG-009.

### FE-BUG-002 – Duyệt bước cuối trả 500 khi luồng SSE đã chết
- **File:** `core/.../application/NotificationStreams.java`, `NotificationService.java`. Test mới: `core/src/test/.../NotificationStreamsTest.java`.
- **Thay đổi:**
  - Gửi SSE: bắt mọi `Exception`, gỡ emitter (`drop`, nguyên tử theo `compute`/`computeIfPresent`, xóa key khi danh sách rỗng), gọi `completeWithError` trong try/catch riêng.
  - `afterCommit` của thông báo là best-effort: lỗi chỉ ghi `WARN`, không làm hỏng giao dịch đã commit, không chặn các synchronization phía sau.
- **Test:** `NotificationStreamsTest` 4/4. `NotificationIT` 6/6, `WorkflowApiIT` 5/5.
- **Restart:** có.

### FE-BUG-003 – BANK_MISSING sai dù NV có tài khoản ACTIVE
- **File:**
  - `people/api/PayeeBankAccounts.java`: thêm `personsWithActiveAccount(personIds, asOf)`.
  - `people/.../bank/BankAccountService.java`: một câu SQL trên `hr.bank_account` (ACTIVE, hiệu lực tại ngày). Không giải mã, không PII.
  - `payroll/.../run/RunCalculator.java`: lấy tập NV có tài khoản từ People, đúng nguồn của file chi lương. Ngày kiểm tra là ngày chi trả, nếu không có thì lấy cuối kỳ. Chỉ khi không có module People mới quay về projection cũ.
- **Test:** `PayrollRunIT`: thêm tài khoản ACTIVE rồi tính lại thì không còn BANK_MISSING. `BankAccountIT`: test `personsWithActiveAccount`. Cả hai đều pass.
- **Restart:** có. Bảng lương HQ 12/2026 đã APPROVED nên không tự đổi. Cần một lần tính mới (môi trường mới, hoặc bảng lương chưa duyệt) để thấy kết quả.

### FE-BUG-004 (+030) – Tỷ lệ BH bị làm tròn
- **File:**
  - `frontend/src/shared/format.ts`: thêm `isPercentRate`, `formatPercent`, `formatRate`. Dòng là tỷ lệ % khi `kind` là `EMPLOYEE_/EMPLOYER_CONTRIBUTION`, hoặc khi số lượng × đơn giá / 100 = số tiền.
  - `payroll/areas/runs/RunTabs.tsx`, `SimulationPage.tsx`, `payslips/PayslipContentView.tsx` (dùng chung cho C&B và ESS): cột "Đơn giá" dùng `formatRate`. Kết quả: 1,5 %, 0,5 %, 17 %; đơn giá tiền vẫn là VND.
  - 030: dòng `kind = INFORMATION` hiển thị mờ, nghiêng, gắn tag "Thông tin, không cộng", số tiền không in đậm (`runs/components.tsx` `ComponentLabel`).
- **Test:** mới `shared/format.test.ts` (3 case); `runs.test.tsx` (1,5 %, dòng thông tin).
- **Restart:** không (chỉ FE).

### FE-BUG-005 / 006 (+007) – UUID thay cho NV / nhóm trả lương
- **BE:**
  - `people/api/EmployeeDirectory.java`: thêm `EmployeeLabel` và `labels(ids, asOf)`. Một câu SQL, theo scope `hr.employee.view` và masking của người gọi, tối đa `MAX_BATCH`.
  - Cài đặt ở `EmployeeSnapshotService.java`.
  - T&A: mới `internal/application/EmploymentLabels.java` (an toàn khi People vắng hoặc lỗi) và `internal/web/EmployeeLabelled.java` (`@JsonUnwrapped` row + `employeeNo`/`employeeName`).
  - `LeaveController` (`GET /leave-requests`, `/leave-requests/{id}`) và `PeriodController` (`GET /attendance-results/{id}/lines`) trả thêm hai trường này. Các trường cũ giữ nguyên, nên tương thích ngược.
- **FE:**
  - Mới `time-attendance/common/Labels.tsx`: `EmployeeLabel` ("NV00020 – Họ tên", fallback 8 ký tự **cuối** của id) và `PayGroupName` (mã – tên từ `/payroll/pay-groups`, fallback id khi không có quyền). Thêm `usePayGroups` trong `common/lookups.ts`.
  - Dùng ở `leave/LeaveRequestsPage.tsx`, `LeaveRequestDetailPage.tsx` (`EmploymentRef`), `periods/AttendanceResultPage.tsx` (dòng + nhóm), `PeriodDetailPage.tsx`, `PeriodsListPage.tsx` (007: tên nhóm).
  - `ShortId` đổi sang 8 ký tự cuối, vì tiền tố UUIDv7 bị trùng.
- **Test:** `LeaveIT` (list/detail có `employeeNo`/`employeeName`, row được unwrap); `ReadApiIT` (`labels` theo scope / LE / tenant); `PeriodCloseIT` (lines unwrap); vitest `leave.test.tsx`, `periods.test.tsx`.
- **Restart:** có.
- **Còn mở:** bộ lọc nhóm trả lương ở danh sách kỳ (007) vẫn là ô nhập UUID. Id NV trong checklist kỳ, LeaveJobs và báo cáo T&A vẫn là id rút gọn (008 / P2).

### FE-BUG-009 – Hộp việc không cho biết yêu cầu của ai
- **BE:**
  - People: mới `internal/application/ApprovalSubjects.java`. `HireService`, `DependantService` (thêm `memberName`) và `BankAccountService` ghi `employeeNo`/`employeeName` vào summary.
  - T&A: `LeaveRequestService` và `OvertimeService` lấy nhãn qua `EmployeeDirectory.approvalSubject(employmentId)` (API mới). API này không theo scope người gửi, vì NV gửi trên ESS không có `hr.employee.view`, và chỉ trả dữ liệu hiển thị P1.
  - Schema summary: mới `shared/workflow/api/SummarySchemas.aboutEmployee`, dùng trong Bank/Family/Leave/OvertimeCatalogues.
- **FE:**
  - `core/areas/workflow/common.tsx`: summary có nhãn tiếng Việt theo key (`summaryKey.*` trong i18n `core-workflow`). Key chưa có bản dịch được "người hóa" từ camelCase. Giá trị có/không được dịch. Id UUID bị ẩn ở dạng gọn. `employeeNo`/`employeeName` gộp thành "NV – Họ tên".
  - `TasksPage.tsx`: thêm cột "Nhân viên".
- **Test:** `LeaveIT` (`request_summary->>'employeeNo'`), `workflow.test.tsx`.
- **Restart:** có. Schema process type được upsert khi khởi động.
- **Dữ liệu:** các yêu cầu đã khởi tạo trước khi sửa không có key NV trong summary. Chỉ yêu cầu mới mới có.

### FE-BUG-010 (+ severity của 011) – Thông điệp tiếng Anh
- **FE:**
  - `shared/components/ProblemAlert.tsx`: khi `code` có bản dịch thì không in `detail` tiếng Anh (chỉ in khi UI là EN). Nếu problem có `violations[]` thì dịch từng mục theo `error.violation-<code>` với `{month}` dạng MM/YYYY.
  - Người phụ thuộc: thêm 15 bản dịch vi/en `violation-*` (`people/areas/family/i18n`). `DependantsTab.tsx` dịch danh sách vi phạm khi bấm "Kiểm tra điều kiện".
  - Tiếp nhận: `person/HirePage.tsx` dịch cảnh báo theo `hire.warning.<code>`, trạng thái theo `hire.hireStatus.*`, dữ liệu thiếu theo `hire.missingItem.*`.
  - Ngoại lệ bảng lương: `runs/components.tsx` có `ExceptionMessage`/`exceptionText` dịch theo `exceptionCode.<code>` (bỏ hậu tố `:x`; lấy `{pct}` từ thông điệp server). Có 33 mã vi/en (RunChecks + kernel). Dùng ở `RunTabs.tsx` và `SimulationPage.tsx`.
  - `SeverityTag` nhận `BLOCK`/`WARN` (màu đỏ/vàng, nhãn "Chặn"/"Cảnh báo").
  - File chi lương `payer-account-required`: đã có bản dịch từ trước (xem mục 4). Với `ProblemAlert` mới, detail tiếng Anh không còn hiện.
- **Test:** mới `shared/components/ProblemAlert.test.tsx` (3); `family.test.tsx`, `person.test.tsx`, `runs.test.tsx` (ngoại lệ tiếng Việt, BLOCK/WARN).
- **Restart:** không (chỉ FE).
- **Còn mở:** BE vẫn ghi thông điệp tiếng Anh vào `run_employee.exceptions`. Hướng lâu dài là lưu `params` có cấu trúc. Hiện FE dịch theo mã.

### FE-BUG-014 – HR ghi nhận đồng ý OT bị lưu là ESS
- **BE:**
  - `OvertimeController`: `POST /overtime-requests/{id}/consent` nhận body tùy chọn `{consentMethod}`.
  - `OvertimeService.consent(id, method)`: không truyền thì mặc định `ESS` nếu là chính NV, ngược lại `MANAGER_RECORDED`. Người khác chọn `ESS` thì trả 403 `consent-not-allowed`; mã sai trả 422 `invalid-consent-method`.
- **FE:** `overtime/OvertimeRequestDetailPage.tsx` mở hộp thoại bắt buộc chọn "Văn bản có chữ ký" hoặc "Quản lý ghi nhận" (không có ESS). `api.ts`/`queries.ts` gửi `consentMethod`.
- **Test:** `OvertimeIT` (ESS bởi admin → 403, SMS → 422, rỗng → MANAGER_RECORDED); `overtime.test.tsx`.
- **Restart:** có.
- **Còn mở:** chưa có cột người ghi nhận / chứng từ đồng ý (cần DDL). Người ghi nhận lấy từ `updated_by` và nhật ký kiểm toán.

### FE-BUG-018 – Cột thực lĩnh trống ở ESS
- **BE:** `PayslipService.PayslipView` thêm `grossAmount`, `netAmount`. Lấy từ `content.totals` kể cả ở danh sách không trả `content`.
- **FE:**
  - `payslips/api.ts` thêm hai trường.
  - `ess/MyPayslipsPage.tsx` và `payslips/PayslipsPage.tsx` dùng `netAmount`.
  - Cột trạng thái ESS có tiêu đề "Ghi chú".
- **Test:** `PayslipIT` (list có gross/net); `ess.test.tsx`.
- **Restart:** có.

### FE-BUG-019 (phiếu lương) – Tên khoản hệ thống là mã
- **BE:**
  - Mới `payroll/.../domain/calc/SystemComponentNames.java` (tên vi/en của các khoản kernel, quyết toán TNCN, quyết toán nghỉ việc).
  - `RunStore.componentIds` tạo khoản hệ thống với tên thật. `on conflict` tự sửa dòng cũ có `is_system` và `name = code`.
- **FE:** `ComponentLabel` không lặp "MÃ MÃ" khi tên trùng mã.
- **Test:** mới `SystemComponentNamesTest` (2); `PayrollRunIT` (tên BASE_SALARY); `PayslipIT` (`nameVi` của dòng đầu).
- **Restart:** có.
- **Dữ liệu dev (không có migration, Flyway tắt):**
  - Danh mục `pay.salary_component` tự sửa ở lần **tính lương kế tiếp** của mỗi tenant.
  - Muốn sửa ngay, chạy một lần (không bắt buộc): `update pay.salary_component set name = <vi>, name_en = <en> where is_system and name = code` theo bảng tên trong `SystemComponentNames`.
  - Phiếu lương **đã phát hành** giữ tên mã trong snapshot JSON, chỉ đổi khi phát hành lại.

### Lệnh kiểm thử và kết quả
- `cd backend && ./gradlew --offline compileJava compileTestJava`: OK.
- `./gradlew --offline :modules:core:test --tests '*NotificationStreamsTest' :modules:payroll:test --tests '*SystemComponentNamesTest' --tests '*RunDomainTest'`: OK (4/4, 2/2, 7/7).
- `./gradlew --offline :app:test --tests '*PayrollRunIT' --tests '*PayslipIT' --tests '*BankAccountIT' --tests '*ReadApiIT' --tests '*OvertimeIT' --tests '*LeaveIT' --tests '*IntegrationCataloguesIT' --tests '*PeriodCloseIT' --tests '*FamilyDependantIT' --tests '*NotificationIT' --tests '*WorkflowApiIT' --tests '*IntegrationIT' --tests '*ModularityTest' --tests '*ArchitectureTest'`:
  - Lần 1: 64 test, 4 lỗi do test (assert số dạng double, world không có `hr.person`, world T&A không có dữ liệu People) và do summary T&A dùng scope của người gửi ESS. Đã sửa.
  - Lần 2 (Leave, Overtime, PeriodClose, PayrollRun, Payslip, ReadApi, Modularity, Architecture): 35/35 pass.
- `cd frontend && npm run typecheck`: OK. `npm run lint`: OK. `npm test`: 51 file, 358/358 pass. Có một lần chạy riêng nhóm suite thì `reports.test.tsx` bị timeout do tải máy; chạy lại riêng thì pass, và lần chạy toàn bộ cũng pass.

### Khác
- `HQ_MONTHLY` (untracked ở gốc repo) và thay đổi trong `scripts/sample-data/payroll.mjs` có sẵn từ trước khi sửa, không do lần sửa này tạo ra, nên giữ nguyên.
- BA-07 (khóa kỳ chấm công sau khi duyệt lương) chưa kiểm tra trong đợt này.

## 7. Vòng 2: đánh giá và sửa lỗi

Đầu vào: [kết quả vòng 2](E2E-CORE-PAY-001-results-r2.md) (FE-BUG-031..037, lỗi cũ còn mở), [đánh giá BA §8](E2E-CORE-PAY-001-ba-review.md). Ngày 06/12/2026. Không commit, không khởi động lại server, không ghi DB.

**Cần khởi động lại backend** (Core, Payroll, T&A). Không có DDL hay migration. Schema `pay.RUN_APPROVAL` được upsert khi khởi động.

### 7.1 Tóm tắt

| Lỗi | Kết luận DEV | Tầng | Trạng thái |
|---|---|---|---|
| 031 | Confirmed. BE đã có `POST`/`PUT`, FE không có màn hình | FE | **Đã sửa** |
| 032 | Confirmed. Cột số lượng không có `render` | FE | **Đã sửa** (dòng lương + mô phỏng) |
| 033 | Confirmed. Phiếu lương dùng số dự kiến quyết toán; T&A đúng | BE (Payroll, T&A) + FE | **Đã sửa** |
| 034 | Confirmed | FE | **Đã sửa** |
| 035 | Confirmed. Kernel tự đặt tên dòng BH | BE (kernel) + FE | **Đã sửa** |
| 036 | Confirmed. Không có phân lịch trước ngày vào làm thì mặc định REST_DAY | BE (T&A) | **Đã sửa** |
| 037 | Confirmed. Tóm tắt phê duyệt không có nhóm / pháp nhân | BE (Payroll) + FE | **Đã sửa** |
| 001, 012, 013, 016, 017, 021 | Như §4 | FE (+ BE cho 017) | **Đã sửa** |
| 008 | Như §4 | FE | **Đã sửa** (link quy trình duyệt) |
| 019 (GL), 029 | Như §4 | BE + FE | **Đã sửa** (cột Đơn vị: cấu hình mẫu) |
| 024 | Như §4; BA §4.3 | BE + FE | **Đã sửa** |
| BA-04 (2) | Ký hiệu "X" do admin đặt cho giờ làm = 0 | BE (T&A) | **Đã sửa** |
| BA-06, BA-10 | Chờ tư vấn pháp lý (BA §8.5) | BE (Payroll) | Chưa sửa |
| 009, 011 (phần còn lại), 022, 026, 028 | P2/P3 | | Chưa sửa (037 có dịch thêm giá trị tóm tắt) |

### 7.2 Chi tiết

#### FE-BUG-031 – Tài khoản chi trả của pháp nhân
- **Nguyên nhân:** `LegalEntityBankAccountController` có `GET/POST/PUT` từ trước. FE chỉ gọi `GET` trong hai ô chọn của Payroll.
- **FE:**
  - Mới `core/areas/employer/LegalEntityBankAccounts.tsx`: card "Tài khoản ngân hàng chi trả" trên trang pháp nhân.
    - Bảng gồm ngân hàng, chi nhánh, `••••1234`, chủ TK, tiền tệ, mục đích (Chi lương / Nộp BHXH / Nộp thuế / KPCĐ / Chung), mặc định, trạng thái.
    - Thêm/sửa cần `core.legal_entity.update`. Ngân hàng và chi nhánh chọn từ danh mục; số TK chỉ ghi (khi sửa, để trống là giữ số cũ); gửi `version`. Bản dịch vi/en cho 8 mã lỗi của server.
  - `payroll/common/outputs.tsx`: ô "Tài khoản chi" trống thì hiện link "Thêm tài khoản chi ở trang pháp nhân".
- **Test:** `employer.test.tsx` (+3).
- **Còn mở:** ảnh con dấu, chữ ký (US-CORE-005) chưa có trường ở BE.

#### FE-BUG-037 – Hộp việc phê duyệt bảng lương
- **BE:** `RunApprovalService` đưa vào tóm tắt `subjectLabel` ("SGN_MONTHLY – Lương tháng … · 11/2026"), `payGroupName`, `legalEntityCode`, `runNo`, `periodLabel`. `PayrollProcessTypes` cập nhật schema.
- **FE:** `core/areas/workflow/common.tsx`: cột "Nhân viên / đối tượng" dùng `subjectLabel` khi không có NV; tháng ISO thành MM/YYYY; dịch giá trị theo `summaryValue.<key>.<value>` (REGULAR → "Định kỳ").
- **Test:** `workflow.test.tsx`, `WorkflowApiIT`, `PayrollRunIT`.
- **Dữ liệu:** yêu cầu duyệt đã mở trước bản sửa giữ tóm tắt cũ.

#### FE-BUG-033 – Số dư phép trên phiếu lương
- **Nguyên nhân:** phiếu lương lấy số dư qua API quyết toán nghỉ việc (`LeaveSettlements.settlement`), API này cộng phần phép chia theo tháng đến hôm nay (`prorationDelta`). T&A dùng số dư trong sổ trừ đơn chờ duyệt.
- **Bằng chứng DB:** `att.leave_balance_ledger` của NV00020 chỉ có `ACCRUE 1.0` (tháng 11), ghi lúc 18:30 UTC 05/12, **sau** lần chạy vòng 2. Lúc QA chạy, sổ = 0: T&A **đúng**, phiếu lương (2 = dự kiến 11–12/2026) **sai**.
- **Sửa:**
  - API mới `attendance/api/LeaveBalances.ledgerBalances(employmentId, asOf)`: số dư sổ, đang chờ, còn dùng được, tên loại phép vi/en.
  - `PayslipService.leave()` dùng "còn dùng được" tại ngày phát hành.
  - `PayslipContent.Leave` thêm `nameVi`/`nameEn` (đọc được snapshot cũ); PDF và FE in "Nghỉ phép năm 2026: 1".
- **Test:** `LeaveIT`, `payslips.test.tsx`, `PayslipComposerTest` (cập nhật chuỗi kỳ vọng theo định dạng mới).
- **Nguyên nhân thật của E2E-27a:** đợt cộng phép hằng tháng chỉ chạy tay, chưa có lịch. Không ai chạy thì mọi NV mới có số dư 0. **Cần PO ưu tiên** (xem 7.4).
- **Dữ liệu:** phiếu 11/2026 đã phát hành giữ snapshot "ANNUAL (2026): 2" đến khi phát hành lại.

#### FE-BUG-032 / 035 – Định dạng và tên khoản (dòng lương, mô phỏng)
- `runs/RunTabs.tsx`: cột số lượng dùng `formatNumber` ("46.800.000"; ngày công vẫn "23", "0,5").
- Kernel `GrossToNet` lấy tên dòng BH từ `SystemComponentNames`: mô phỏng, dòng lương, phiếu lương cùng tên.
- `SimulationPage.tsx`: `formatQuantity` cho cơ sở đóng BH / thu nhập tính thuế; tỷ lệ BH dùng `formatPercent` ("1,5 % / 3 %"); bỏ `index` trong `rowKey`.
- **Test:** `runs.test.tsx`, `SystemComponentNamesTest`, `SimulationIT`.

#### FE-BUG-024 – Mô phỏng cộng dồn bảng lương đã duyệt
- **Nguyên nhân:** `PitStore.prior` cộng mọi bảng lương trong tháng thuế, kể cả bảng lương REGULAR mà mô phỏng thay thế.
- **Sửa:**
  - `CalcInputAssembler.PitOptions.replacesRegularOfPeriodId`: mặc định bỏ qua REGULAR cùng nhóm/kỳ.
  - Cờ `asAdditionalPayment` (mặc định `false`) giữ hành vi cũ khi cần.
  - Response có `prior` (thu nhập, BH, thuế đã khấu trừ, số lần chi). FE hiện thành khối "Đã tính trong tháng thuế".
- **Test:** `PitLedgerIT` (cả hai chế độ), `runs.test.tsx`.

#### FE-BUG-019 (GL) / 029 – Bút toán
- **Diễn giải:** `GlJournalBuilder`/`GlMappingService` dùng tên tiếng Việt của khoản lương (khoản hệ thống còn tên = mã thì lấy từ `SystemComponentNames`). `GlMappingStore.insertSystemComponent` tạo khoản với tên thật. FE `gl/components.tsx` hiện tên ở cột "Khoản lương" và "Diễn giải" (mã ở tooltip), kể cả với bút toán cũ.
- **TTCP:** `CalcInputAssembler` lấy TTCP của phân công chính tại cuối kỳ; `RunCalculator`/`RunStore` ghi vào `run_employee.cost_centre_id` và snapshot.
- **Cột Đơn vị** trống do `segment_rules` mẫu chỉ có `cost_centre`: cần sửa dữ liệu mẫu, không phải code.
- **Test:** `GlJournalExportIT`, `gl.test.tsx`. Chưa có IT cho việc ghi TTCP (không có world test nào có cả `hr.assignment` lẫn bảng lương).
- **Dữ liệu:** chỉ bảng lương tính mới/lại có TTCP; bút toán GL1 đã tạo phải tạo lại để thấy tên. Seed chỉ 3/30 phân công có TTCP.

#### FE-BUG-034 – D02-LT
- `insurance/SiDeclarationsPage.tsx`: loại BH theo thứ tự "BHXH, BHYT, BHTN, TNLĐ-BNN"; nhóm khóa `changeType.*` ("Tăng (Tăng mới)"). Test mới.

#### FE-BUG-036 – Loại ngày trước ngày vào làm
- `TimesheetProcessor`: ngày ngoài thời gian làm việc, không có lịch, lấy loại ngày theo mẫu lịch gần nhất (`WorkScheduleResolver.standardDayInputs`); trạng thái vẫn NE.
- **Hạn chế:** ngày lễ trước ngày vào làm hiện "Ngày làm việc".
- **Test:** `TimesheetIT.daysBeforeTheHireKeepTheirScheduledDayType`.
- **Dữ liệu:** kỳ SGN 11/2026 đã khóa nên không tính lại được.

#### BA-04 (phần 2) – Ký hiệu "X" cho giờ làm = 0
- `DayCalculator`: ký hiệu loại WORK do admin đặt trên ngày làm việc tính giờ làm = giờ chuẩn của ca (trừ khi dữ liệu chấm nhiều hơn), nên có ngày ăn ca. CT/WFH giữ nguyên theo cấu hình ký hiệu.
- **Test:** `DayCalculatorTest` (+2).

#### FE-BUG-001, 012, 013, 017, 021, 016, 008
- **012:** mới `app/antdLocale.ts` (`unwrapLocale` bóc các lớp `default`), dùng trong `providers.tsx`. Test `antdLocale.test.ts`.
- **017:**
  - BE `PATCH /api/v1/core/me/preferences {locale}` (`vi-VN`/`en-US`, sai → 422 `invalid-locale`), ghi `core.user_account.locale`.
  - FE lưu `localStorage` (`yhrm.language`) và gọi PATCH. `App.tsx` chỉ nghe đúng query `['core','me']`: trước đây cả `['core','me','check',…]` cũng kéo ngôn ngữ về VI giữa phiên.
  - Test `UserApiIT.userChangesOwnLocale`, `language.test.ts`.
- **001:** chỉ gắn `reason=unauthenticated` khi trước đó đã có `/me` trong cache.
- **021:** `TasksPage` chỉ gọi process-types khi có `core.workflow_definition.view`.
- **013:** `DependantsTab`: hồ sơ bắt buộc khi lưu; "đến tháng" bắt buộc với con < 18 và tự điền tháng tròn 18 tuổi. Test `family.test.tsx`.
- **016:** mới `formulas/legalValueFormat.ts`: bỏ wrapper, định dạng %/VND/số theo tên khóa, map theo vùng, biểu thuế theo bậc, tag "Ghi đè". Test mới (5). **Còn mở:** BE nên trả đơn vị cho từng khóa; danh mục khóa kernel chưa có.
- **008:** `time-attendance/common/Labels.tsx` `WorkflowRequestLink` thay id thô ở chi tiết OT và đơn nghỉ.

### 7.3 Kiểm thử

| Lệnh | Kết quả |
|---|---|
| `cd frontend && npm run typecheck && npm run lint` | Sạch |
| `npx vitest run` (toàn bộ) | 54 file, **373/373** pass |
| `./gradlew --offline compileJava compileTestJava` | OK |
| `:modules:payroll:test :modules:time-attendance:test :modules:core:test :modules:people:test` | Pass (sau khi cập nhật kỳ vọng `PayslipComposerTest` theo định dạng mới của 033) |
| `:app:test` PayrollRunIT, PayslipIT, SimulationIT, PitLedgerIT, GlJournalExportIT, GlMappingIT, LegalEntityBankAccountIT, UserApiIT, WorkflowApiIT, LeaveIT, OvertimeIT, TimesheetIT, PeriodCloseIT, SiDeclaration*, BankAccountIT, ReadApiIT, NotificationIT, ModularityTest, ArchitectureTest | **BUILD SUCCESSFUL** |

Chưa kiểm trên app đang chạy (cần khởi động lại backend).

### 7.4 Ghi chú cho kiểm thử vòng 3 và câu hỏi mở

- **Script E2E:** selector theo "(optional)", "Select date", "Cancel" (`lib.mjs` `fi()`) phải đổi sang "(Tùy chọn)", "Chọn ngày", "Hủy".
- **E2E-37:** bỏ workaround API; tạo TK chi trên trang pháp nhân SGN.
- **Dữ liệu dev đã khóa** (SGN 11/2026) không tự đổi: phiếu lương đã phát hành, bút toán GL1, bảng công NV00021, 38 ngày đã điều chỉnh, yêu cầu duyệt đã mở. Muốn thấy bản sửa 033/036/037/029/GL cần kỳ hoặc bảng lương mới (môi trường mới, BA §8.6).
- **Dữ liệu mẫu (`scripts/sample-data`):** TK chi lương cho mọi pháp nhân; TTCP cho phân công; `org_unit` trong `segment_rules` GL; SGN_MONTHLY dùng ngày công theo lịch (BA-08); ngưỡng ăn ca 15 ngày (BA-04).
- **Câu hỏi cho BA/PO:**
  1. Số dư phép trên phiếu lương lấy tại **ngày phát hành** (đang làm) hay **cuối kỳ lương** (BA §8.3 ghi "đến 30/11/2026")? Đổi sang cuối kỳ là S.
  2. **Đợt cộng phép hằng tháng chưa có lịch tự động** (job thuộc bộ lập lịch SaaS). Đây là nguyên nhân gốc của E2E-27a; đề xuất xếp P1 vòng 3.
  3. Ký hiệu CT/WFH có được tính giờ chuẩn của ca như "X" không?
  4. BA-10 (lương trên D02-LT) và BA-06 (Có 1121 chỉ theo số thực chi): sửa sau khi tư vấn pháp lý xác nhận.
