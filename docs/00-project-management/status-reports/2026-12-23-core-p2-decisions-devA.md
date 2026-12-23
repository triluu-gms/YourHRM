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

### Q6 / CORE-P2-08: đề xuất thay đổi định biên từ kế hoạch nhân sự
- Sự kiện công khai của Recruitment: `rec.StaffingPlanApproved` (`vn.yourhrm.recruitment.api.StaffingPlanApproved`: `planId`, `legalEntityId`, `planCode`, `planVersion`, `supersededPlanId`, `periodStart/End`, `lines[]` với `positionId`, `proposedPositionRef`, `plannedHc`, `plannedFte`). Core không phụ thuộc Recruitment (Recruitment đã phụ thuộc Core), nên đọc payload JSON qua bus vào DTO riêng.
- Migration `V202612261010__headcount_proposals.sql`: `core.headcount_proposal` (một đề xuất cho mỗi phiên bản kế hoạch, unique `(tenant, source, plan_id)`; PENDING / APPLIED / DISMISSED / SUPERSEDED) và `core.headcount_proposal_line` (FTE hiện tại lúc nhận và FTE kế hoạch tuyệt đối; PENDING / APPLIED / UNCHANGED / DISMISSED / NO_POSITION / FAILED). RLS, row audit, comment `pii:` mọi cột.
- Consumer `core.StaffingPlanHeadcount` (`OrgPositionBusConsumers.StaffingPlanConsumer`) → `HeadcountProposalService.receive`: idempotent (inbox + một đề xuất mỗi phiên bản kế hoạch), hiệu lực = `periodStart`; dòng có FTE bằng hiện tại là UNCHANGED; dòng chưa có vị trí Core (vị trí đề xuất) hoặc vị trí không hiệu lực ngày đó là NO_POSITION (chỉ hiển thị). Phiên bản kế hoạch mới làm đề xuất đang chờ của phiên bản cũ thành SUPERSEDED. Thông báo `core.HeadcountProposalReceived` cho người có `core.position.update` trên pháp nhân. Không tự áp dụng.
- REST `/api/v1/core/headcount-proposals`: GET danh sách (`?status=`) và chi tiết (`core.position.view` trên pháp nhân), POST `/{id}/apply` (`lineIds` tùy chọn, `note`, `version`), POST `/{id}/dismiss` (`reason` bắt buộc, `version`) cần `core.position.update`. Áp dụng = ghi đè `fte_budget` qua `PositionService.changeFrom` từ ngày hiệu lực (quyền của người áp dụng trên từng vị trí), tất cả hoặc không; dòng chờ không chọn thành DISMISSED. Lỗi: 409 `stale-version`, `proposal-not-pending`; 422 `nothing-to-apply`, `line-not-pending`, `reason-required`. Audit `HEADCOUNT_PROPOSAL_RECEIVED/APPLY/DISMISS`.
- Frontend (khu vực vị trí): trang `/core/positions/headcount-proposals` (+ `/$proposalId` cho link thông báo), nút "Đề xuất định biên" trên trang Vị trí; drawer chi tiết với chọn dòng, áp dụng, bỏ qua kèm lý do; VI/EN; vitest `headcountProposals.test.tsx` (3 test).
- Test: `HeadcountProposalIT` (payload thật của record Recruitment; gửi lại cùng sự kiện và cùng phiên bản trong sự kiện khác: một đề xuất; không tự áp dụng; người ngoài 403; version cũ 409; áp dụng ghi đè từ 2027-01-01, trước đó giữ nguyên; áp dụng lần hai 409; v2 bị v3 thay thế; bỏ qua cần lý do).

## Test đã chạy và kết quả
Lần chạy cuối (sau mọi thay đổi), tất cả xanh, 0 lỗi, 0 bỏ qua:
- Backend `:app:test`: `WorkflowApiIT` 5, `WorkflowP2IT` 7, `ReorgPackageIT` 7, `PositionApiIT` 2, `RoleGrantAndSodIT` 6, `ArchitectureTest` 15, `ModularityTest` 2, `HeadcountProposalIT` 1, `TenantLifecycleIT` 11, `CorePayrollLockIT` 1, `StaffingPlanIT` 3, `PermissionCatalogueIT` 2, `WorkflowAttachmentTrailIT` 2, `IntegrationCataloguesIT` 3, `migration.*` (SchemaMigrationIT 8, SchemaVersionCheckTest 7, SchemaVersionGuardIT 4, FrozenBaselineTest 1) = 87 test.
- Backend `:modules:core:test` (unit): 55 test. Tổng backend 142/142.
- Frontend: `tsc -b --noEmit` sạch; `vitest run src/modules/core/areas/positions src/modules/core/areas/workflow` 35/35. Chạy cả `src/modules/core src/shared`: 225/226, test hỏng là `employer.test.tsx > LocationDetailPage > closes the location with its version` (không đụng tới; chạy riêng khu vực employer thì 26/26 xanh, nghi chậm khi chạy song song).

## Cần PM/BA chốt
- Q14: quy tắc SAME_ACTOR mức **WARN** hiện không loại người duyệt trong engine (chỉ BLOCK loại). Đề xuất giữ: WARN dùng cho cảnh báo của module chủ sở hữu qua `checkSameActor`.
- Q14: quy tắc có hướng (A ở bước trước, B ở bước sau), đúng với `checkSameActor` hiện có. Muốn cấm cả hai chiều thì tạo hai quy tắc.
- Q14: chưa có module nào khai báo `approvalPermission` cho loại quy trình thật (ví dụ `pay.RUN_APPROVAL`); mỗi module tự khai báo khi cần. Màn thiết kế quy trình chưa có ô chọn quyền theo bước (API đã nhận trường `permission`).

- Q6: dòng kế hoạch của **vị trí đề xuất** (chưa có trong Core) chỉ hiển thị (NO_POSITION); Core không tự tạo vị trí PROPOSED. Admin tạo vị trí, phiên bản kế hoạch sau sẽ mang `positionId`. Cần BA xác nhận.
- Q6: Recruitment vẫn để `core_sync_status = PENDING` và Javadoc của `StaffingPlanApproved` vẫn ghi "Core has no position-write API yet". Đề xuất Recruitment cập nhật (hoặc Core phát sự kiện phản hồi khi đề xuất được áp dụng/bỏ qua) ở vòng sau.
- Q2: khoảng kỳ bị ảnh hưởng gửi đi là `[ngày hiệu lực, hôm qua]` theo ngày, không theo kỳ lương/kỳ công; Payroll và T&A tự ánh xạ sang kỳ của mình.

## Việc tiếp theo
- Không còn việc dở trong phạm vi Dev A. Vòng sau (nếu PM/BA chốt): ô chọn quyền theo bước trong màn thiết kế quy trình; module khai báo `approvalPermission` cho loại quy trình thật; Recruitment cập nhật `core_sync_status` theo kết quả đề xuất.
