# Core Phase 2: vòng sửa theo quyết định CORE-P2-03..28, Dev A

Ngày: 2026-12-23. Nhánh: `dev1/core-p2-decisions` (tách từ `core/p2` tại `bb2a813`). Không push, không merge.
Phạm vi Dev A: Q1 (CORE-P2-03), Q2 (CORE-P2-04), Q6 (CORE-P2-08), Q8 (CORE-P2-10), Q14 (CORE-P2-16).

## Đã làm

### Q1 / CORE-P2-03: chế độ thay đổi tổ chức cho tenant mới
- `CompanyGroupService.provision()`: khi lần khởi tạo này tạo hồ sơ công ty (tenant mới), ghi `core.org_change_mode` = `PACKAGE_EXCEPT_RENAME` ở mức TENANT. Tenant đã có hồ sơ (tenant hiện có, hoặc sự kiện gửi lại) không bị đụng tới; mặc định của định nghĩa vẫn là DIRECT. Bỏ qua nếu định nghĩa setting chưa được đăng ký hoặc tenant đã có giá trị.
- Test: `TenantLifecycleIT.provisioningCreatesAWorkingTenantAndTheOwnerActivatesIt` kiểm tra giá trị sau khi khởi tạo.

### Q2 / CORE-P2-04: tái cơ cấu hồi tố và kỳ lương đã khóa
- Giữ nguyên (a): gói hồi tố cần `core.reorg.backdate` + lý do.
- (b) Dùng API Payroll đã có: `core.api.LegalEntityPayrollLocks` (C-16 / IF-PAY-P-20) do `LegalEntityPayLockService` của Payroll cài đặt. Không cần `CORE-INTEGRATE`.
- Component mới `ReorgPayrollLocks`: pháp nhân bị ảnh hưởng = pháp nhân của gói + pháp nhân của các đơn vị trong thay đổi. Gói có ngày hiệu lực ≤ ngày khóa muộn nhất bị chặn:
  - phân tích tác động: issue `reorg-period-locked` mức BLOCKING (trước đây là WARNING `payroll-locked`);
  - trình duyệt: 409 `reorg-period-locked` (kèm `lockedThrough`, `effectiveDate`);
  - kích hoạt: kiểm tra lại (Payroll có thể khóa kỳ sau khi trình), lỗi ghi vào `error_message`, gói giữ trạng thái SCHEDULED.
- Khi kích hoạt gói hồi tố: sự kiện mới `core.ReorgRetroActivated` (`core.api.ReorgRetroActivated`, ghi outbox) với `legalEntityIds`, `affectedOrgUnitIds`, `affectedFrom` (= ngày hiệu lực), `affectedThrough` (= hôm qua). Thông báo `core.ReorgRetroActivated` gửi thêm cho người có `pay.run.update` và `att.period.close` trên từng pháp nhân bị ảnh hưởng (ngoài người tạo gói và HR admin), nội dung có khoảng kỳ cần tính lại.
- Test: `ReorgPackageIT.aRetroPackageCrossingALockedPayrollPeriodIsRefusedAndTheAffectedPeriodsArePublished` (kỳ lương APPROVED thật qua `RunFixtures`, nay public).

### Q8 / CORE-P2-10: thông báo khi task trả về người ủy quyền
- Trước đây chỉ có thông báo "việc cần phê duyệt" theo từng task (sự kiện `StepAssigned`), và thông báo này có thể bị khử trùng lặp 24 h với lần giao ban đầu, nên người ủy quyền có thể không nhận được gì.
- Thêm thông báo tổng hợp `core.DelegationTasksReturned` (nhóm WORKFLOW, VI/EN, IN_APP + EMAIL): "Ủy quyền phê duyệt cho {người được ủy quyền} đã kết thúc: N việc đang chờ được trả lại cho bạn", link tới hộp việc. Gửi một lần cho mỗi ủy quyền (dedupe `delegation-returned:<id>`), chỉ khi có ít nhất một task được trả lại, cho cả thu hồi (`revoke`) và hết hạn (`housekeeping`).
- Test: `WorkflowP2IT.aSelfDelegationMovesPendingAndNewTasksAndRevokingGivesThemBack` mở rộng: thu hồi và hết hạn đều trả task và tạo đúng một thông báo.

### Q14 / CORE-P2-16: SoD SAME_ACTOR trong engine workflow
- `ProcessTypeDefinition.approvalPermission` (mới, mặc định `null`; `withApprovalPermission(...)`) và `StepTemplate.permission` (ghi đè theo bước, lưu trong `steps` của phiên bản định nghĩa). Constructor cũ giữ nguyên nên mọi loại quy trình hiện có không đổi: không khai báo quyền thì không kiểm tra.
- Migration `V202612261000__workflow_sod_same_actor.sql`: `core.process_type.approval_permission`, `core.workflow_task.permission_code`, hành động trail mới `SOD_EXCLUDE`. `ProcessTypeRegistrar` đăng ký cột mới (cả SQL cho release job). `GET /process-types` trả thêm `approvalPermission`.
- Snapshot chuỗi duyệt (`ResolvedStep.permission`) ghi quyền của từng bước lúc trình (bước ghi đè, nếu không thì quyền của loại quy trình). Mỗi task lưu `permission_code`.
- Khi mở một bước (`WorkflowEngine.openSlot`): những người đã **duyệt** một bước trước của cùng yêu cầu bằng quyền A mà có quy tắc SAME_ACTOR ACTIVE, BLOCK (A → quyền của bước này, áp cho loại quy trình hoặc mọi loại) thì bị loại khỏi bước, ghi trail `SOD_EXCLUDE` kèm mã quy tắc. Người được ủy quyền bị loại cũng không nhận task thay. Không còn ai: áp dụng fallback của định nghĩa ngay lúc đó (SKIP: bỏ qua bước, ghi `SKIP`; ESCALATE_UP: quản lý kế tiếp phía trên những người duyệt của bước; LE_HR_ADMIN; FAIL hoặc fallback không tìm được ai: hành động mở bước bị từ chối 422 `sod-approver-unresolved`).
- Lúc trình: bước có cùng người duyệt với bước trước không còn bị "gộp" (SKIPPED vì trùng người duyệt) nếu SoD cấm một người làm cả hai.
- Gỡ đánh dấu `CORE-INTEGRATE` ở `SodService.sameActorRules` (trước là dòng 198).
- Frontend: nhãn trail `SOD_EXCLUDE` (VI/EN), kiểu `approvalPermission` trong `ProcessTypeView`.
- Test: `WorkflowP2IT.sameActorSodKeepsTheFirstApproverOutOfTheConflictingStep` (không quy tắc: không đổi; bước pool: người duyệt bước 1 bị loại; bước một người: không bị gộp, fallback ESCALATE_UP lên giám đốc, duyệt xong).

## Test đã chạy và kết quả
- `ReorgPackageIT` 7/7, `TenantLifecycleIT` 11/11, `WorkflowP2IT` 7/7, `WorkflowApiIT` 5/5, `RoleGrantAndSodIT` 6/6.

## Cần PM/BA chốt
- Q14: quy tắc SAME_ACTOR mức **WARN** hiện không loại người duyệt trong engine (chỉ BLOCK loại). Đề xuất giữ: WARN dùng cho cảnh báo của module chủ sở hữu qua `checkSameActor`.
- Q14: quy tắc có hướng (A ở bước trước, B ở bước sau), đúng với `checkSameActor` hiện có. Muốn cấm cả hai chiều thì tạo hai quy tắc.
- Q14: chưa có module nào khai báo `approvalPermission` cho loại quy trình thật (ví dụ `pay.RUN_APPROVAL`); mỗi module tự khai báo khi cần. Màn thiết kế quy trình chưa có ô chọn quyền theo bước (API đã nhận trường `permission`).

## Việc tiếp theo
- Q6 / CORE-P2-08: đề xuất định biên từ `rec.StaffingPlanApproved`.
