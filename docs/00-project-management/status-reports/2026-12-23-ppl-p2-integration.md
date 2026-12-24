# People Phase 2: tích hợp với Core P2 (2026-12-23)

Nhánh `ppl/p2-integrate` (tách từ `ppl/p2` @ 13d7259), worktree `.claude/worktrees/agent-a05953aeeee9cda46`. Chưa push, chưa merge vào `ppl/p2`.

## Điểm đã nối

| # | Điểm | File chính | Test |
|---|---|---|---|
| 1 | Vị trí / người giữ vị trí (BR-PPL-038) | `people/internal/infra/position/CorePositionDirectory` (adapter `PositionDirectory` dùng `core.api.Positions`; mode `core.position_control` đọc qua `core.api.Settings`, đọc lỗi thì coi là OFF), `PeoplePositionHolders` (People cài `core.api.PositionHolders` và `OrgUnitMembers` bằng `PositionIncumbencyService.holders/members`; holder có thêm `photoDocumentId` lấy từ `hr.person`) | `PositionIncumbencyIT` chạy trên vị trí Core thật: STRICT chặn, chuyển sang SOFT thì chỉ cảnh báo; Core đọc holders/members của People (`/api/v1/core/positions/{id}/holders`); `Positions.checkAssignment` trả BLOCK theo holders của People |
| 2 | Tái cơ cấu (BR-PPL-039) | `people/internal/infra/reorg/CoreReorgPackageSource` (adapter dùng `core.api.ReorgMappings`; `mappingCompleted` chạy trong transaction Core riêng **sau khi** transaction People commit), `CoreReorgListener` (`@TransactionalEventListener(AFTER_COMMIT)` cho `OrgRestructured`, gọi `ReorgActivations` trong cặp transaction Core + People mới; eventId suy từ packageId; bỏ qua gói có `employeeMappingCount = 0`) | `ReorgMappingIT` viết lại: gói Core thật (MERGE, auto-mapping, Tenant Owner tự duyệt, kích hoạt) → People chuyển NV → gói Core `ACTIVE`, hoặc `ACTIVATED_WITH_ERRORS` với lỗi `position-full` (STRICT); HR sửa rồi chạy lại. `ReorgPackageIT` vẫn xanh |
| 3 | Ủy quyền phê duyệt (BR-PPL-122) | `people/internal/infra/mss/CoreApprovalDelegations` (adapter dùng `core.api.WorkflowDelegations`; gói ACTIVE chưa bắt đầu thì hiển thị SCHEDULED, đã hết hạn thì EXPIRED) | `MssIT`: ủy quyền ghi vào `core.approval_delegation`; quy tắc trùng kỳ của Core (409 `delegation-overlap`); thu hồi → REVOKED |
| 4a | Neo lưu trữ tài liệu (BR-PPL-133/154, BR-CORE-104) | `EmployeeDocumentService.computeRetention` gọi thẳng `core.api.DocumentRetention.anchorSubject(person, "EMPLOYEE_FILE", ngày nghỉ việc)`; bỏ port `CoreDocumentRetention`. Comment ở chỗ purge (~dòng 511) không còn marker: Core purge file theo neo này | `DocumentsP2IT`: `core.document` của NV đã nghỉ có `EMPLOYEE_FILE` neo `2019-12-31` |
| 4b | Ký điện tử HĐLĐ (BR-PPL-058/134, BR-CORE-103) | `people/internal/infra/documents/PlatformDocumentSigning`: `DocumentSigning` chạy qua port nền tảng `shared.common.esign.ESignatureProvider`, đúng port mà `ESignService` của Core dùng. **Core chưa có nhà cung cấp thật** (Q-06): không có bean provider thì vẫn trả 503 `esign-unavailable` như trước | `DocumentsP2IT` (ký từng người qua `TestESignatureProvider.signBy/declineBy`), `ESignIT` vẫn xanh |
| 6a | Kỷ luật → nâng bậc (BR-PPL-042/081) | `DisciplineService.applyOutcome`: khi duyệt chế tài `EXTEND_RAISE` thì gọi `GradeProgressionService.extendForDiscipline(employment, sanction_months, sanction_from, caseId, …)`. Idempotent theo vụ việc | `DisciplineIT`: có `hr.grade_progression_extension` DISCIPLINE, 6 tháng, từ ngày chế tài |
| 6b | Tạm ứng quá hạn trong job ngày (BR-PPL-151) | `api/ExpenseJobs`; `CashAdvanceService.requestOverdueDeductionsDue(today)` quét cả tenant, không theo phạm vi người dùng; `PeopleDailyJob` thêm bước `cashAdvances` | `ExpenseIT.theDailyJobSendsOverdueAdvancesWithConsentToPayroll` (chỉ khoản có đồng ý; chạy 2 lần chỉ ra 1 sự kiện); `TerminationIT` cập nhật danh sách bước |

### Sửa code Core (lý do)
- `core.api.Positions#inOrgUnit(orgUnitId, asOf)`, cài trong `PositionService`: People cần liệt kê cả vị trí **trống** của một đơn vị cho màn hình định biên. API cũ chỉ tra được theo id.
- `core.api.WorkflowDelegations` (mới) + `WorkflowDelegationsService` bọc `DelegationService`: `DelegationService` nằm trong `core.internal`, People không có cách nào khác để gọi.
- `OrgPositionBusConsumers.ReorgMappingConsumer`: đọc thêm `failures[].errorCode`. People công bố tên trường `errorCode` còn Core chỉ đọc `error`, nên mã lỗi bị mất khi đi qua bus.

### Test support
- Đã xóa `TestPositionDirectory`, `TestReorgPackageSource`, `TestApprovalDelegations`, `PeopleOrgTestBeans`, `TestDocumentSigning`.
- `TestESignatureProvider` thêm ký/từ chối theo từng người ký, mỗi người ký có một chứng thư. API cũ cho Core vẫn giữ.
- `OrgPositionTestBeans` là bean giả của Core cho `ReorgPackageIT`/`PositionApiIT`, dùng holders/members với employment bịa. Đã thêm `@Primary ReorgActivations` không làm gì, để tắt lần chạy ánh xạ của People trong ngữ cảnh này (employment bịa không có trong `hr`); hai IT này tự gửi `people.ReorgMappingCompleted`. Chuỗi thật do `ReorgMappingIT` phủ. Các bean `@Primary PositionHolders/OrgUnitMembers` ở đây đè cài đặt của People nên không bị trùng bean. Ở các ngữ cảnh khác, Core dùng cài đặt thật của People.

## Điểm còn giữ marker và lý do
| Marker | Lý do |
|---|---|
| `AppraisalCycleService` ~245: lọc đơn vị gồm cây con | `core.api` chưa có lookup cây tổ chức (chỉ có `OrgStructureLabels`, `Positions`). Đã sửa comment cho rõ |
| `MssPages.tsx`: bộ chọn người dùng khi ủy quyền | Core chưa công bố lookup người dùng cho People |
| `BusinessTripFeed`, `TrainingService` ~707 | T&A chưa có |
| `MaterialLiabilityDecided`, `ExpenseConfigService` ~134, `TrainingBondService` ~282, `IncomeConfirmationSource` | Payroll chưa có API/sự kiện |
| `CashAdvanceService` ~168 (consent registry), `RetentionPurgeService`, `NationalContractRegistry`, `VneidConnector` | SaaS chưa có |
| Ký điện tử: không có marker, nhưng chưa có nhà cung cấp thật | Q-06 (chọn vendor), lớp tích hợp SaaS |

## Kết quả test
- Từng IT của mỗi điểm nối: xanh (PositionIncumbencyIT, PositionApiIT, ReorgMappingIT, ReorgPackageIT, MssIT, DocumentsP2IT, ESignIT, DisciplineIT, ExpenseIT, TerminationIT).
- Lệnh (a) People + kiến trúc (2026-12-24): BUILD SUCCESSFUL, 256 test, 0 lỗi (Gradle dùng kết quả của lượt chạy xanh trước đó trên cùng mã nguồn).
- Lệnh (b) Core workflow/org/position/reorg (2026-12-24): BUILD SUCCESSFUL, 0 lỗi.
- Frontend vitest People: 103/103.
- Frontend: `npx tsc --noEmit -p .` sạch. Worktree không có `node_modules` nên tạo symlink tới `node_modules` của repo chính (không commit).

## Cần PM/BA chốt
1. **Kiểm soát vị trí**: People vẫn ra quyết định theo quy tắc riêng (`PositionIncumbencyService.decide`) trên ngân sách FTE của Core. Khác Core ở chỗ khi STRICT, People **không** đòi phải có vị trí (Core có lý do `position-required`) và không kiểm `position-other-legal-entity`. Cần chốt có chuyển hẳn sang `Positions.checkAssignment` hay không.
2. **`OrgStructureLookup`** (kiểm đơn vị/vị trí có tồn tại khi phân công, suy ra quản lý theo vị trí) vẫn là stub `NONE`. Điểm này không có marker PPL-INTEGRATE; nếu bật thì mọi IT People phải dùng đơn vị/vị trí có thật ở Core. Đề xuất làm thành một việc riêng, có thể dựa trên `Positions.find` cộng một lookup đơn vị của Core.
3. **Tái cơ cấu chạy lại**: sau khi HR sửa và chạy lại batch, People công bố lại `people.ReorgMappingCompleted`, nhưng Core giữ nguyên `ACTIVATED_WITH_ERRORS` (idempotent) và trạng thái mapping FAILED. Cần chốt Core có cập nhật gói sau khi sửa không (cần thêm API ở Core).
4. **Ký điện tử**: port nền tảng không có vai trò người ký (EMPLOYEE/EMPLOYER). Việc ký bằng chứng thư tổ chức (BR-PPL-134) phụ thuộc nhà cung cấp, cần chốt khi chọn vendor (Q-06).
5. **Neo lưu trữ khi tái tuyển dụng**: People chưa xóa neo `EMPLOYEE_FILE` ở Core (`anchorSubject(..., null)`) khi rehire. Cần chốt cách làm: xóa neo khi có employment sống, hay giữ lại theo từng employment.
