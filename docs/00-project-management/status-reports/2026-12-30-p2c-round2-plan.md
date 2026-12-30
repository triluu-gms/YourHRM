# Kế hoạch P2C vòng 2: làm theo quyết định PM/BA (2026-12-30)

- Nguồn: decision-log §21 và 3 file quyết định `2026-12-30-p2c-decisions-{core-saas,people-rec,ta-pay}.md`, mục "Việc cho DEV".
- Nhánh gốc: `p2/complete`, tại commit chứa file này.
- Mỗi DEV làm trên một nhánh và một worktree riêng.

## Phân công

| DEV | Phạm vi | Nhánh | Worktree | Migration |
|---|---|---|---|---|
| R2-Dev1 | Core | `r2dev1/core` | `.claude/worktrees/p2c2-dev1` | V2027020310xx |
| R2-Dev2 | SaaS backend: xuất dữ liệu tenant, consent, adapter giả | `r2dev2/saas` | `.claude/worktrees/p2c2-dev2` | V2027020311xx |
| R2-Dev3 | SaaS PWA (frontend + BFF) | `r2dev3/pwa` | `.claude/worktrees/p2c2-dev3` | V2027020312xx |
| R2-Dev4 | Bàn giao ứng viên (People + Recruitment) | `r2dev4/handoff` | `.claude/worktrees/p2c2-dev4` | V2027020313xx |
| R2-Dev5 | Tích hợp People ↔ Payroll/T&A, kỷ luật, che dữ liệu | `r2dev5/people-int` | `.claude/worktrees/p2c2-dev5` | V2027020314xx |
| R2-Dev6 | Payroll | `r2dev6/payroll` | `.claude/worktrees/p2c2-dev6` | V2027020315xx |
| R2-Dev7 | Recruitment | `r2dev7/rec` | `.claude/worktrees/p2c2-dev7` | V2027020316xx |
| R2-Dev8 | T&A | `r2dev8/ta` | `.claude/worktrees/p2c2-dev8` | V2027020317xx |

## Việc của từng DEV

### R2-Dev1 – Core
- **CORE-P2C-01:** thêm `att.timesheet.view` cho LINE_MANAGER và tăng `TEMPLATE_VERSION` lên 7.
  - Cập nhật `AccessControlIT`.
  - Cập nhật `EssRequestsIT`: quản lý giờ thấy được file đính kèm của yêu cầu sửa công trong đơn vị mình.
  - `LeaveIT` phải vẫn đạt, vì ATT-061 vẫn giữ cho đơn nghỉ.
- **CORE-P2C-05:** chặn chế độ quét signature, hoặc không có máy quét nào, khi chạy profile production.
- **CORE-P2C-10:** API Core xóa giá trị trường tùy chỉnh của các bản ghi được chỉ định. People gọi API này khi ẩn danh hóa hoàn toàn một người. Dev1 làm cả phía People.
- **CORE-P2C-15:** `TenantExportContributor` cho Core, gồm số tài khoản ngân hàng của pháp nhân và `value_enc` của trường tùy chỉnh. Import staging khai báo `TRANSIENT_STAGING`, dùng SPI của R2-Dev2; nếu SPI chưa có thì ghi marker `P2C2-INTEGRATE`.
- **PAY-P2C-12:** seed luật SoD hệ thống `PAY_PIT_ISSUE_SIGN`, mức WARN, cho cả tenant mới và tenant đang có.
- Cập nhật BRD `01-core.md` §4.11 cho BR-CORE-011 và BR-CORE-031.

### R2-Dev2 – SaaS backend
- **SAAS-P2C-01/02:** cơ chế "loại trừ có chủ đích".
  - Khai báo trong SPI; cột `*_bidx` tự động bị loại trừ.
  - Manifest có danh sách `excludedColumns` với các lý do đóng.
  - Kèm migration, endpoint độ phủ và màn hình console.
  - Bảo đảm bí mật không lọt qua `saas.export_tenant_rows`.
- Áp dụng cơ chế đó ở các module khác: bỏ 3 cột `_bidx` khỏi `RecTenantExport`; khai báo `secret_sha256` và `wrapped_key` là `SECURITY_SECRET`; khai báo `pdf_password_enc` của Payroll là `SUBJECT_SECRET`.
- **SAAS-P2C-03:** kênh consent `CAREER_SITE` và `CANDIDATE_PORTAL`, kiểm tra kênh khớp loại chủ thể. Sửa phía Recruitment để truyền đúng kênh.
- **SAAS-P2C-09:** adapter giả không được khởi động ở profile production.
- **REC-P2C-02:** seed chính sách lưu giữ CANDIDATE 12 tháng và CANDIDATE_TALENT_POOL 24 tháng; tenant không được kéo dài.
- Cập nhật trạng thái BR-SAAS-076 (PWA, một phần) và BR-SAAS-078 (hoãn sang native) trong `06-saas-platform.md`.

### R2-Dev3 – SaaS PWA (SAAS-P2C-12)
- Đóng gói ESS web shell thành PWA: manifest, service worker và Web Push.
- Xác thực lại khi mở phiếu lương. Response phiếu lương đặt `no-store` và không bao giờ được service worker cache.
- Chấm công qua PWA chỉ chạy khi có mạng.
- Đo các chỉ tiêu hiệu năng của PWA.

### R2-Dev4 – Bàn giao ứng viên
- **PPL-P2C-11/13:** chuyển adapter vào Recruitment; thêm nhóm tài khoản ngân hàng vào gói bàn giao; tạo tài khoản lương chính khi HR nhận ứng viên.
- **PPL-P2C-12:**
  - Recruitment kiểm tra mã theo master data của Core.
  - Khi nhận, HR được ghi đè mã. Lỗi trả về đường dẫn trường bị sai. Drawer cho sửa.
- **PPL-P2C-09:** thông báo cần xem lại; bắt buộc ghi chú khi xử lý; có audit.
- **PPL-P2C-10:** điều chuyển nội bộ qua nút tạo sẵn, sau đó chuyển PROCESSED và gửi sự kiện ACCEPTED.
- **PPL-P2C-20:** offer có trường hợp đồng sau thử việc; truyền qua `CandidateHired`; dùng làm nguồn điền sẵn đầu tiên cho bản nháp kết quả thử việc.

### R2-Dev5 – People: tích hợp, kỷ luật, che dữ liệu
- **PPL-P2C-15:** script che dữ liệu che lương mặc định; cập nhật IT và runbook.
- **PPL-P2C-18:** "đóng không kỷ luật" được làm cả khi vụ ở OPEN; sau sa thải có nút mở thủ tục nghỉ việc với dữ liệu điền sẵn.
- **PAY-P2C-06:** chuyển `IncomeConfirmationSource` sang `people.api`, Payroll cài đặt nó. Dev5 làm cả phía Payroll.
- **PAY-P2C-07:** thêm `isReimbursementComponent` vào `CompensationCatalogue`, Payroll cài đặt; People trả 422 `unknown-pay-component`. Dev5 làm cả phía Payroll.
- **PAY-P2C-10:** chặn tài khoản lương ACTIVE thứ 3 trùng thời gian (422 `too-many-salary-accounts`).
- **ATT-P2C-08:** adapter nối `BusinessTripApproved` sang `BusinessTripFeed`, đặt trong `vn.yourhrm.integration`.
- Đổi các marker People còn lại thành ghi chú dẫn đến quyết định tương ứng.

### R2-Dev6 – Payroll
- **PAY-P2C-01:** tự trừ nợ BHXH. Gồm thành phần khóa `SI_ARREARS_RECOVERY`, setting theo pháp nhân, ghi nhận và hoàn lại khi đảo kỳ.
- **PAY-P2C-09:** nhận `people.MaterialLiabilityDecided` và mở lệnh khấu trừ DAMAGE_COMPENSATION, tối đa 30% lương thực nhận sau BHXH và thuế TNCN.
- Đổi các marker Payroll còn lại thành ghi chú, gồm `RunChecks`, `ProjectHoursImport`/`CostAllocationService` và `PitSignService` (sau khi Dev1 seed luật SoD).
- **Không đổi golden test.**

### R2-Dev7 – Recruitment
- **REC-P2C-01:** cảnh báo và nhãn "không gồm phụ cấp" trên ước tính offer.
- **REC-P2C-03:** CAPTCHA mặc định `none`; `stub` chỉ dùng ở dev/test; production không khởi động với stub; frontend ẩn trường CAPTCHA khi chưa có nhà cung cấp.
- **REC-P2C-04:** đo NFR-REC-002 cho `/careers*` gồm p95, WCAG 2.1 AA và JSON-LD; ghi số liệu.
- **REC-P2C-05:** lý do từ chối OTHER phải kèm ghi chú.
- **REC-P2C-06:** thông báo đăng tin thất bại gửi cả người tạo tin và recruiter của vị trí, không gửi trùng.
- **REC-P2C-07:** các ô xác nhận trước khi bật bộ đọc CV xuyên biên giới.
- **Không sửa phần bàn giao** (R2-Dev4) **và consent** (R2-Dev2).

### R2-Dev8 – T&A
- **ATT-P2C-05:** khóa thiết bị hết hạn mặc định 12 tháng, tối đa 24, không được để trống; cập nhật nhãn frontend.
- **ATT-P2C-07:** listener cho `core.ReorgRetroActivated`: kiểm tra cấu hình và gửi thông báo cho người có `att.period.close`.

## Quy tắc chung
Giữ nguyên "Quy tắc chung" của `2026-12-29-p1p2-completion-plan.md`:
- dùng init script `-I /home/luunt/.gradle/p2c-test.gradle`;
- mỗi lúc chỉ chạy một lệnh test Gradle;
- không push, không merge;
- khi phải sửa ngoài phạm vi của mình thì ghi marker `P2C2-INTEGRATE`.

Lưu ý thêm:
- Test Core nằm ở package `vn.yourhrm`, không phải `vn.yourhrm.core`. Chạy theo tên class.
- Báo cáo bằng tiếng Việt: `docs/00-project-management/status-reports/2026-12-30-p2c2-devN.md`.

## Thứ tự tích hợp dự kiến
R2-Dev2 → R2-Dev1 → R2-Dev4 → R2-Dev5 → R2-Dev6 → R2-Dev7 → R2-Dev8 → R2-Dev3.

R2-Dev2 đi trước vì tạo SPI loại trừ mà Core dùng; R2-Dev1 đi trước Dev5/Dev6 vì sửa vai trò hệ thống và seed luật SoD.
