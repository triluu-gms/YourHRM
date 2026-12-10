# Rà soát acceptance criteria: Module 02 People, Phase 1 (2026-12-10)

| Mục | Giá trị |
|---|---|
| Phạm vi | 93 user story US-PPL-001…093 trong [people-backlog.md](../../01-requirements/user-stories/people-backlog.md) (toàn bộ là P1 theo [mvp-scope.md](../../01-requirements/brd/mvp-scope.md) §9.2) |
| Bổ sung cho | [2026-12-07-ra-soat-brd-phase1.md](2026-12-07-ra-soat-brd-phase1.md) §6: đợt đó chưa đối chiếu từng AC |
| Cách làm | Mỗi AC được đối chiếu với backend (controller/service/DDL + migration), frontend (route/trang) và test (IT backend, vitest frontend). Một AC chỉ là DONE khi backend thực thi được, có UI nếu là chức năng người dùng, và có test |
| Nhánh | `dev3/people-ac-audit` (tạo từ `core-people/phase1-gaps`) |
| Loại trừ | Lương thử việc / tự sinh bản ghi lương (PPL-051 phần lương), consent/DSR/nationalityCode trong sự kiện (PPL-151/153), lỗi build/merge: thuộc dev khác |

Ký hiệu đường dẫn: `BE` = `backend/src/modules/people/src/main/java/vn/yourhrm/people/internal`, `IT` = `backend/src/app/src/test/java/vn/yourhrm/people`, `FE` = `frontend/src/modules/people`.

---

## 1. Tổng hợp

| Trạng thái story | Trước khi sửa | Sau khi sửa (nhánh này) |
|---|---|---|
| DONE | 47 | 66 |
| PARTIAL | 44 | 25 |
| MISSING (cả story) | 0 | 0 |
| Loại trừ (chủ sở hữu khác) | 2 (US-PPL-084, 088) | 2 |

Không story nào thiếu hoàn toàn. Hai lỗ hổng xuyên suốt khiến nhiều story chỉ đạt PARTIAL dù code đã có. Cả hai đã được sửa trên nhánh này:

| # | Lỗ hổng | Ảnh hưởng | Đã sửa |
|---|---|---|---|
| G1 | **Không có scheduler cho job hằng ngày của People.** `EmploymentJobs`, `AssignmentJobs`, `ContractJobs`, `SeparationJobs`, `PersonJobs`, `ReportJobs` chỉ được gọi trong test. | Ở production: pre-hire không thành ACTIVE, thay đổi tương lai (phân công/lương) không publish, hợp đồng không EXPIRED, tạm hoãn tương lai không bắt đầu, nghỉ việc không chuyển TERMINATED / không phát `EmployeeTerminated`, mọi cảnh báo (giấy tờ, GPLĐ, hết hạn HĐ, thử việc, quyết toán, hạn báo cáo) không chạy, không có headcount snapshot. Story 019, 026, 036, 038, 040, 042, 049, 051, 054, 059, 066, 069, 070 | `PeopleJobScheduling` + `PeopleDailyJob` (`yhrm.people.jobs.enabled`, 00:20 giờ VN), migration `hr.job_tenants()` |
| G2 | **Vai trò hệ thống ESS / FORMER_EMPLOYEE thiếu quyền People.** Template ESS chỉ lấy quyền `*.self`; quyền ESS của People là `hr.ess.view/request`, và Core kiểm lại `hr.contract.view` / `hr.decision.view` khi tải tài liệu của chính mình. | Nhân viên thật bị 403 trên mọi trang `/people/me/*`; người đã nghỉ việc không tải được hợp đồng/quyết định. Test không phát hiện vì `EssIT` dùng role tự tạo. Story 065, 072–075, 077 | `SystemRoleService`: thêm `hr.ess.view`, `hr.ess.request` cho ESS; `hr.contract.view`, `hr.decision.view` vào nhóm "tài liệu của chính mình" (ESS và FORMER_EMPLOYEE, phạm vi SELF) |

---

## 2. Kết quả theo story

Cột "AC" tóm tắt các AC của story; cột "Thiếu" chỉ ghi AC chưa đạt. "(đã sửa)" = sửa trên nhánh này.

### EP-PPL-01 Cá nhân & dữ liệu cá nhân

| Story | AC | Trạng thái | Bằng chứng | Thiếu |
|---|---|---|---|---|
| 001 Nền tảng, RLS | tenant_id + RLS mọi bảng, test âm tính chéo tenant; quyền/phạm vi đăng ký ở Core; không tra person chéo tenant | DONE (đã sửa) | `003_hr.sql` §17; `PeopleFoundationIT.everyHrTableHasForcedRowLevelSecurity` (mới), `thePeoplePoolConnects…`; `BE/application/PeoplePermissionCatalogue` | – |
| 002 Person | tên có dấu + không dấu; tra cứu danh mục Core; tôn giáo/dân tộc nhạy cảm; audit | PARTIAL | `hr.person.full_name_search`; `PersonSupport.code()`; `IT/PersonApiIT`; `FE/areas/person/PersonTab.tsx` | Quốc tịch chỉ kiểm định dạng ISO-2, không đối chiếu danh mục Core |
| 003 Chống trùng | chặn CCCD / hộ chiếu+quốc tịch; cảnh báo MST/BHXH; không chéo tenant; bắt buộc định danh | DONE | `PersonService.createInternal`, `PersonRules.requireIdentifier`; `IT/PersonIdentifierRuleTest`, `PersonApiIT` | AC sửa ngày 07/12 chờ PO xác nhận (Q1) |
| 004 Gộp person | xem trước; trỏ lại bản ghi con; audit lý do; sự kiện | DONE | `PersonMergeService`; `IT/PersonMergeIT` | Chưa có test FE cho hộp gộp |
| 005 Địa chỉ | theo ngày hiệu lực; địa chỉ cũ chỉ đọc; đơn vị hành chính Core | DONE | `PersonAddressService`; `IT/PersonDetailsIT`; `FE/areas/person/AddressesTab.tsx` | – |
| 006 Liên hệ | kiểm định dạng; e-mail cá nhân cho OD-8 | DONE | `PersonContactService`; `IT/PersonDetailsIT`; `ContactsTab.tsx` | – |
| 007 Giấy tờ tùy thân | số, ngày/nơi cấp, hạn, scan; cảnh báo hết hạn; báo cáo sắp hết hạn | PARTIAL | `IdentityDocumentService`, `PersonJobService`; `ExpiringDocumentsPage.tsx` | **CCCD hiện hành** chỉ lưu trên `hr.person` (số), không có ngày cấp, nơi cấp, ngày hết hạn, scan; CHECK loại giấy tờ không cho CCCD hiện hành (Q4) |
| 008 MST cá nhân | mặc định số định danh; giữ MST cũ; kiểm định dạng | DONE | `PersonService` (`LP_PERSONAL_ID_AS_TAX_CODE_FROM`); `PersonApiIT` | Ngày áp dụng TT86 `[verify-legal]` |
| 009 BHXH/BHYT | mã BHXH 10 số; tình trạng sổ **kèm ngày**; nơi KCB | PARTIAL | `PersonRules.SI_NUMBER`; `hr.person.si_book_custody` | Không có ngày cho tình trạng lưu sổ (cần migration; xem §4) |
| 010 Trình độ | danh mục Core; hiện ở hồ sơ và sổ lao động | DONE | `QualificationService`; `hr.v_labour_book`; `PersonDetailsIT` | – |
| 011 Giấy phép lao động | chặn phân công / HĐ xác định thời hạn vượt GPLĐ trừ khi có gia hạn; cảnh báo 45/60 ngày | DONE (đã sửa) | `AssignmentService.requestChange` → `WorkPermitGuard` (mới gọi); `ContractService.checkWorkPermit`; `IT/PersonComplianceIT.workPermitsGuard…` | Người nước ngoài **chưa có** GPLĐ ACTIVE thì không bị chặn (Q5) |
| 012 Tình trạng đặc biệt | từ/đến; minh chứng; tự suy ra vị thành niên/cao tuổi; sự kiện | DONE | `SpecialStatusService`; `PersonComplianceIT`; `SpecialStatusesTab.tsx` | – |
| 013 Cư trú thuế | không chồng lấn; HR duyệt qua Core; trong `PersonalDataChanged` | DONE | `TaxResidencyService`; `PersonComplianceIT` | – |
| 014 Đề xuất 183 ngày | danh sách; duyệt → source payroll; từ chối kèm lý do | DONE | `PersonComplianceController`; `ResidencyProposalsPage.tsx` | – |
| 015 Danh sách nhân viên | tìm không dấu; collation VN; bộ lọc; p95 ≤ 1 s với 10.000 NV; xuất Excel có che | PARTIAL | `EmployeeDirectoryService`; `IT/PersonEmployeeDirectoryIT`; `FE/areas/employees/EmployeesListPage.tsx` (bộ lọc loại người LĐ / nhóm NV: đã sửa) | **Không có kiểm thử tải p95** |
| 016 Hồ sơ dạng tab | ẩn tab theo quyền; che mặc định; p95 ≤ 2 s | PARTIAL | `PersonEmployeeDirectoryIT.theProfileShows…`; `EmployeeProfilePage.tsx` | **Không có kiểm thử tải p95** |

### EP-PPL-02 Quan hệ lao động & kiêm nhiệm

| Story | AC | Trạng thái | Bằng chứng | Thiếu |
|---|---|---|---|---|
| 017 Employment | mã NV theo Core numbering; vòng đời trạng thái; cộng tác viên | DONE | `HireService`; `employment_no_uq`; `EmploymentLifecycleIT` | NOTICE được suy ra, không lưu (Q10 cũ) |
| 018 Wizard tuyển dụng | đối khớp; một giao dịch; giới hạn gói; đánh dấu thiếu dữ liệu | DONE | `HireService`; `IT/HireIT`; `FE/areas/person/HirePage.tsx` | – |
| 019 Phê duyệt tuyển dụng | process type; job ngày bắt đầu → ACTIVE + `EmployeeHired` | DONE (đã sửa) | `EmploymentJobService.runDaily` nay được lập lịch (`PeopleDailyJob`) | – |
| 020 Hủy pre-hire | chỉ PRE_HIRE; lý do; `HireCancelled`; đóng bản ghi con | DONE (đã sửa) | `HireController.cancel`; `HireIT`; nút hủy trên tab Employment (`EmploymentTab.tsx`) + test `employment.test.tsx` | – |
| 021 Kiêm nhiệm khác pháp nhân | ≤ 1 employment sống/pháp nhân; CONCURRENT; cùng pháp nhân bị chuyển hướng | DONE | `employment_person_le_ex`; `ConcurrentEmploymentIT` | – |
| 022 Employment chính | một chính/mục đích; sự kiện; buộc chỉ định lại | DONE | `PrimaryEmploymentService`; `PrimaryEmploymentIT` | Mục đích SOCIAL_INSURANCE đã bỏ (thay bằng 023); cần sửa văn bản AC |
| 023 Tham gia bảo hiểm | tính lại khi tuyển, nghỉ, đổi **hợp đồng**, đổi lương, gói tham số mới; miễn trừ có lý do; đổi BHYT bằng tham số | PARTIAL | `InsuranceParticipationService`; `InsuranceParticipationIT` | Không tính lại khi đổi hợp đồng: quy tắc hiện chỉ dựa trên ngày tuyển, nên không có tác dụng (Q6). Kết quả phát qua `InsuranceParticipationChanged` riêng thay vì kèm `PrimaryEmploymentChanged` |
| 024 Chống kê trùng NPT | NPT chỉ qua employment chính; chuyển khi đổi chính | DONE | `DependantService`; `FamilyDependantIT` | – |
| 025 Báo cáo ngoại lệ kiêm nhiệm | theo pháp nhân/ngày; liên kết sửa | DONE | `ConcurrentEmploymentReport`; `ConcurrentEmploymentPage.tsx` | – |
| 026 Headcount hằng ngày | ACTIVE cuối tháng theo pháp nhân, trừ SUSPENDED; gửi SaaS | DONE (đã sửa) | `EmploymentJobService.takeHeadcountSnapshot` nay chạy qua scheduler | – |

### EP-PPL-03 Gia đình, người phụ thuộc & ngân hàng

| Story | AC | Trạng thái | Bằng chứng | Thiếu |
|---|---|---|---|---|
| 027 Thành viên gia đình | CRUD có kiểm tra; số giấy tờ mã hóa, che | PARTIAL | `FamilyController`; `FamilyDependantIT`; `FamilyMembersTab.tsx` | Không xóa được thành viên (chỉ GET/POST/PUT); javadoc `FamilyMemberService` lỗi thời về quyền DELETE |
| 028 Đăng ký NPT | điều kiện theo tham số; một người kê/tháng; không đủ điều kiện → chặn | DONE | `DependantEligibility`; `pit_dependant_claim_ex` | Thu nhập chỉ là cờ có/không (Q8) |
| 029 Phê duyệt NPT | process type; `DependantChanged` | DONE | `FamilyWorkflowListener`; ESS `MyFamilyPage.tsx` | – |
| 030 Tờ khai NPT | danh sách tăng/giảm; Excel; PDF qua mẫu Core, font VN | PARTIAL | `DependantRegistrationReport`; `FamilyDependantIT.theRegistrationList…` | Không có mẫu mặc định `HR_DEPENDANT_REGISTRATION`; chưa có test FE |
| 031 Tài khoản ngân hàng | chia tách 100%/phần còn lại; cảnh báo tên chủ TK; mã hóa | DONE | `BankAccountService`; `BankAccountIT`; `BankAccountsTab.tsx` | – |
| 032 Duyệt đổi TK | process type; sự kiện không có số TK đầy đủ | DONE | `BankEvents.BankAccountChanged` (last4); `BankAccountIT` | – |

### EP-PPL-04 Phân công theo ngày hiệu lực

| Story | AC | Trạng thái | Bằng chứng | Thiếu |
|---|---|---|---|---|
| 033 Phân công | phiên bản mới kết thúc bản trước; không gap/chồng lấn; không có nhóm lương/lịch | DONE | `AssignmentService.apply`; `assignment_*_ex`; `AssignmentIT` | Chế độ thời giờ làm việc chỉ có trong điều khoản HĐ (Q11) |
| 034 Chia chi phí, quản lý | tổng 100%; quản lý theo vị trí = người giữ vị trí; vị trí trống → cấp trên | PARTIAL | `CostSplit`, `ManagerResolution`; `AssignmentRulesTest` | Quản lý được "chụp" lúc tạo phiên bản, không theo người giữ vị trí về sau (Q12) |
| 035 Danh mục lý do | mặc định; tenant tắt/thêm; lý do → process type + loại văn bản | DONE | `ChangeReason`, `ChangeReasonCatalogue`; `AssignmentIT.tenantsCanDisableAndAddChangeReasons` | Cấu hình bằng JSON setting, chưa có màn hình riêng |
| 036 Thay đổi công việc | process type; duyệt → phân công + quyết định (+ phụ lục); `AssignmentChanged` | PARTIAL | `AssignmentService.requestChange/apply`; `AssignmentIT` | Lý do loại `DECISION_AND_APPENDIX` không bắt buộc và không tạo nháp phụ lục (Q13) |
| 037 As-of / as-known | bản bị thay giữ lý do; as-known; cho phân công, lương, **hợp đồng** | PARTIAL | `AssignmentService.correct`, `SalaryService`; `AssignmentIT`, `SalaryIT` | `hr.contract` không bi-temporal (Q14) |
| 038 Thay đổi tương lai | job hằng ngày áp dụng; hủy; xử lý theo thứ tự | DONE (đã sửa) | `AssignmentDueJob` nay được lập lịch; `AssignmentIT.futureChanges…` | – |
| 039 Cờ hồi tố | theo kỳ khóa của Payroll; cờ + kỳ sớm nhất | DONE | `RetroFlags`; `AssignmentIT.aChangeDatedInAPayPeriod…`, `TerminationIT` | Chưa có test hồi tố cho lương và hợp đồng |
| 040 Điều chuyển tạm thời | > 60 ngày cần văn bản đồng ý; báo trước ≥ 3 ngày; cờ bảo vệ lương | DONE | `TemporaryTransferPolicy`; `AssignmentIT.temporaryTransfersFollowArticle29`; `TransferConsentField.tsx` | Tham số `[verify-legal]` |

### EP-PPL-05 Hồ sơ lương

| Story | AC | Trạng thái | Bằng chứng | Thiếu |
|---|---|---|---|---|
| 041 Hồ sơ lương | mã thành phần từ Payroll; NET thiếu net thỏa thuận bị từ chối; gắn quyết định/phụ lục | DONE | `SalaryRules`; `salary_record_net_ck`; `SalaryIT` | – |
| 042 Chỉ qua quyết định/phụ lục | không có API sửa trực tiếp; process type; `SalaryChanged` có số tiền | DONE | `SalaryController` (chỉ GET + change-requests); `SalaryIT` | – |
| 043 Khung lương, lương tối thiểu vùng | dưới tối thiểu chặn; ngoài khung cảnh báo kèm lý do; thử việc; NET quy đổi gross | DONE | `SalaryRules.business`; `GrossUpSimulator`; `SalaryIT` | Lý do vượt khung của người đề xuất là tùy chọn (Q15) |
| 044 Quyền compensation | đăng ký; áp cho API, màn hình, xuất, read API, ESS | DONE | `PeoplePermissionCatalogue`; `EmployeeSnapshotService`; `SalaryIT` | – |
| 045 Audit xem/đổi lương | log xem; mục đích lần đầu mỗi phiên; tìm theo nhân viên | DONE | `SalaryService.auditView`; `CompensationPurposes`; `SalaryPurpose.tsx` | Phiên mục đích lưu trong bộ nhớ từng node (Q16) |
| 046 Diễn biến lương | theo thời gian kể cả đính chính; liên kết PDF quyết định/phụ lục | DONE (đã sửa) | `CompensationTab.tsx` (`IssuedBy` + mở scan phụ lục) | – |

### EP-PPL-06 Hợp đồng lao động & phụ lục

| Story | AC | Trạng thái | Bằng chứng | Thiếu |
|---|---|---|---|---|
| 047 Loại hợp đồng | xác định thời hạn ≤ 36 tháng; đếm liên tiếp; số từ Core | DONE | `ContractService.check/definiteSeq`; `ContractIT` | – |
| 048 Thử việc | giới hạn theo cấp; một lần/công việc; % lương thử việc | DONE | `ProbationRules`; `ContractIT.probationIsLimited…` | Lương thử việc: loại trừ |
| 049 Kết quả thử việc | cảnh báo; đạt → nháp HĐ; không đạt → hồ sơ nghỉ; `ProbationStarted/Completed` | PARTIAL | `ProbationService`, `ContractMonitor.probationAlerts` (nay chạy theo lịch); `ContractIT` | **Không có sự kiện `ProbationStarted`** (Q17) |
| 050 Hai HĐ xác định thời hạn | đếm cả số import; HĐ thứ 3 bị chặn trừ ngoại lệ; lưu lý do ngoại lệ | DONE | `ContractService.definiteSeq`; `ContractIT` | Danh sách ngoại lệ `[verify-legal]` |
| 051 Theo dõi hết hạn | cảnh báo 45/30/15; `ContractExpiring`; cờ tự chuyển đổi; danh sách | DONE (đã sửa) | `ContractMonitor` nay được lập lịch; `ContractMonitorIT`; `ExpiryListPages.tsx` | – |
| 052 Gia hạn/chuyển đổi/chấm dứt từ danh sách | gia hạn, chuyển đổi, chấm dứt ngay từ danh sách | PARTIAL | `ContractService.renew/convert`; `ContractExpiryActionController` | Gia hạn và chuyển đổi chỉ có trên trang chi tiết hợp đồng, không có trên danh sách |
| 053 Phụ lục | không đổi thời hạn; ký → phiên bản lương/phân công | DONE | `ContractAppendixService`; `IntegrationIT.aSignedAppendix…` | Đổi lương qua phụ lục bỏ qua workflow lương (Q18) |
| 054 Tạm hoãn | lý do, từ/đến; SUSPENDED; nhắc quay lại; sự kiện | DONE (đã sửa) | `ContractSuspensionService`; `ContractMonitor.startDue/returnAlerts` nay chạy theo lịch | – |
| 055 Văn bản HĐ song ngữ | merge field; mẫu mặc định; người ký theo danh sách ủy quyền; PDF/A | PARTIAL | `ContractDocumentService`; `ContractLabourTermsIT` | Không có thân mẫu mặc định; người ký nhập tay số giấy ủy quyền (Q2/Q3 đợt 07/12) |
| 056 Ký giấy | nháp → đã ký; scan; `ContractSigned` | DONE | `ContractService.sign`; `ContractIT` | – |

### EP-PPL-07 Quyết định & thông báo

| Story | AC | Trạng thái | Bằng chứng | Thiếu |
|---|---|---|---|---|
| 057 Quyết định | số theo pháp nhân/năm; một QĐ/thay đổi; hủy/ban hành lại giữ dấu vết số; scan | DONE (đã sửa) | `DecisionService`; migration `V202612201010__decision_replaces.sql`; `DecisionIT`; `DecisionDetailPage.tsx` (liên kết hai chiều) | – |
| 058 Mẫu quyết định | merge field theo loại; PDF/A; đăng ký mẫu | PARTIAL | `DecisionDocuments`, `ContractDecisionFields`, `SeparationDecisionFields` | Thiếu merge field riêng cho HIRE, TRANSFER/PROMOTION/DEMOTION/JOB_CHANGE/TEMPORARY_TRANSFER, SALARY_CHANGE; không có thân mẫu mặc định |
| 059 Mẫu cảnh báo People | in-app + e-mail VI/EN; không dữ liệu nhạy cảm; mốc theo tenant | DONE (đã sửa) | các `*NotificationTemplates`; nay chạy qua `PeopleDailyJob` | – |

### EP-PPL-08 Chấm dứt HĐLĐ

| Story | AC | Trạng thái | Bằng chứng | Thiếu |
|---|---|---|---|---|
| 060 Căn cứ chấm dứt | 11 căn cứ có mã BHXH/BHTN; tenant chỉ thêm lý do con | DONE | `LegalGround`, `SeparationReasons`; `SeparationIT` | Mã `[verify-legal]` |
| 061 Hồ sơ chấm dứt | process type; NOTICE; thời điểm thu hồi quyền; quyết định | DONE | `SeparationService`; `SeparationIT`; `FE/areas/separation/*` | – |
| 062 Thời hạn báo trước | hai phía; ngành đặc thù; 45/30/3 từ tham số; số ngày thiếu | DONE | `NoticeCalculator`; `SeparationIT.noticeFollows…` | – |
| 063 Bảo vệ người lao động | dùng tình trạng đặc biệt + nghỉ T&A; ngoại lệ cần căn cứ + đính kèm + **HR Manager** duyệt | PARTIAL | `SeparationService.protection`; `AbsenceProtectionIT` | Bước duyệt mặc định là HR_ADMIN, không có bước HR Manager khi ngoại lệ (Q19) |
| 064 Trợ cấp thôi việc | điều kiện theo căn cứ; giai đoạn gồm lịch sử import; kết quả Payroll chỉ đọc | PARTIAL | `GroundRule`; `SeparationRecords.refreshDerivedPeriods` | Trạng thái quyết toán của Payroll chỉ được audit, UI hiện mã tham chiếu thô |
| 065 Nghỉ việc qua ESS | trang ESS; quản lý rồi HR duyệt; rút đơn | DONE (đã sửa) | `EssResignationController`; `TerminationIT`; `MyResignationPage.tsx`; quyền ESS (G2) | – |
| 066 Sự kiện chấm dứt | job đặt TERMINATED; payload đầy đủ; hạn quyết toán + cảnh báo | DONE (đã sửa) | `SeparationJobService` nay chạy theo lịch; `TerminationIT.theSchedulersDailyRun…` (mới) | – |
| 067 E-mail cá nhân | bắt buộc trừ khi ghi "không có"; chuyển Core | DONE | `SeparationService.personalEmail`; `separation.test.tsx` | – |

### EP-PPL-09 Sổ quản lý lao động & báo cáo

| Story | AC | Trạng thái | Bằng chứng | Thiếu |
|---|---|---|---|---|
| 068 Sổ quản lý lao động | trường theo NĐ 145; xuất Excel + PDF; theo ngày hiệu lực | PARTIAL | `LabourBookService`; `LabourBookIT`; `LabourBookPage.tsx` | PDF chỉ theo từng nhân viên, không có PDF cả sổ; cột đào tạo/kỷ luật là chỗ trống (Q20) |
| 069 Báo cáo 6 tháng | số liệu từ lịch sử; HR xem và chỉnh ghi chú; xuất theo mẫu; cảnh báo hạn | DONE (đã sửa) | `PUT /statutory-reports/{id}/notes` (`StatutoryReportService.updateNotes`); `LabourReportIT`; ô chỉnh ghi chú trên `StatutoryReportDetailPage.tsx` + test; cảnh báo nay chạy theo lịch | Mẫu `[verify-legal]` |
| 070 Biến động hằng tháng | theo pháp nhân/tháng; mẫu quy định; cảnh báo hạn | DONE (đã sửa) | `LabourReportService.fluctuation`; `LabourReportIT` | Mẫu chưa ban hành `[high-uncertainty]` |
| 071 Sổ đăng ký báo cáo | sinh lại giữ phiên bản; đánh dấu đã nộp + biên nhận | DONE | `StatutoryReportService`; `reports.test.tsx` | – |

### EP-PPL-10 ESS

| Story | AC | Trạng thái | Bằng chứng | Thiếu |
|---|---|---|---|---|
| 072 Hồ sơ của tôi | chỉ SELF; chỉ đọc; dùng được ở 360 px | PARTIAL | `EssService`; `EssIT`; `MyProfilePage.tsx`; quyền ESS (đã sửa) | Chưa kiểm hiển thị 360 px (không có test viewport) |
| 073 Quá trình làm việc | tài liệu qua signed URL; tab lương ẩn trừ khi bật cờ | DONE (đã sửa) | `EssService.downloadLink`; `EssIT.theSalaryTab…`; `MyDocumentsPage.tsx` | Khi tắt cờ, trang hiện câu "không hiển thị" thay vì ẩn hẳn tiêu đề (chấp nhận được) |
| 074 Gia đình / NPT trên ESS | yêu cầu vào duyệt HR; trạng thái; lỗi điều kiện trước khi gửi | DONE (đã sửa) | `EssFamilyController`; `FamilyDependantIT`; `ess.test.tsx` | – |
| 075 Đổi TK ngân hàng trên ESS | step-up; HR duyệt; e-mail | DONE (đã sửa) | `BankAccountService.requestOwn`; `BankAccountIT` | – |
| 076 Thẻ tác vụ People | tóm tắt + liên kết theo process type; số lương chỉ với quyền compensation | PARTIAL | `*Catalogues` summaries; Core `workflow/common.tsx` | Không có liên kết sâu tới bản ghi People; số lương không bao giờ hiện, kể cả với người có quyền (Q21) |
| 077 Tài liệu sau nghỉ việc | FORMER_EMPLOYEE chỉ thấy tài liệu của mình trong thời hạn | DONE (đã sửa) | `EssService.visibleForDocuments`; `EssIT`; `AccessControlIT` (quyền vai trò) | – |
| 078 Song ngữ, di động | nhãn VI/EN; kiểm 360/768/1280 px; tên có dấu | PARTIAL | 10 cặp `i18n/{vi,en}.json` cùng khóa (kiểm tay) | Không có test đối chiếu khóa VI/EN và test viewport |

### EP-PPL-11 Sự kiện & read API

| Story | AC | Trạng thái | Bằng chứng | Thiếu |
|---|---|---|---|---|
| 079 Outbox | outbox nối relay; JSON Schema có phiên bản kiểm trong CI; event_id idempotent; test rollback | DONE | `HrOutbox`; `EventContractIT`; `EventRollbackIT` | Repo chưa có CI pipeline, mới có test |
| 080 Sự kiện vòng đời | ~20 sự kiện chuẩn; payload tối thiểu; contract test với Payroll/T&A; cờ hồi tố | PARTIAL | `api/*Events.java`; 23 schema; `EventContractIT` | Không có contract test phía consumer theo schema; tên sự kiện dùng subtype (Q22) |
| 081 Read API | asOf/asKnownAt; lương chỉ với quyền; p95 ≤ 300 ms; batch theo pháp nhân | PARTIAL | `EmployeeSnapshotController`; `ReadApiIT` | **Không có kiểm thử hiệu năng p95** |
| 082 Inbox | inbox theo consumer + event_id; `OnboardingReadinessChanged`; dead letter cho vận hành | DONE | `InboundEventService`, `HrInbox`; `InboxIT`; `IntegrationInboxPage.tsx` | Dùng quyền `hr.import.run` cho trang vận hành |

### EP-PPL-12 PDPL

| Story | AC | Trạng thái | Bằng chứng | Thiếu |
|---|---|---|---|---|
| 083 Phân loại dữ liệu | mọi cột hr được phân loại; CI fail khi thiếu | DONE | `PersonalDataInventory`; `PersonPrivacyIT.everyHrColumnIsClassified` | Javadoc trỏ tới `PersonalDataInventoryTest` không tồn tại |
| 084 Consent | – | Loại trừ (PPL-151) | `PersonService` / `SpecialStatusService` `hasConsent`; `PersonConsentDsrIT` | – |
| 085 Che dữ liệu | che theo Core; hiện dữ liệu có log mục đích; xuất có che | DONE | `HrMasking`; `PersonController.unmask`; `PersonApiIT`; `person.test.tsx` | – |
| 086 Mã hóa | qua key service; blind index cho chống trùng và tìm chính xác; test log; script che cho bản non-prod | PARTIAL | `PiiCipher`; `PersonPrivacyIT`; tìm CCCD chính xác trong danh sách (đã sửa, `PersonEmployeeDirectoryIT`) | **Không có script che dữ liệu cho bản sao non-production** |
| 087 Log truy cập | ghi mọi thay đổi; log đọc nhạy cảm; trong cùng giao dịch | DONE | `audit.attach_row_audit`; `ReadApiIT`, `SalaryIT` | – |
| 088 DSR | – | Loại trừ (PPL-153) | `PeopleDsrHandler`; `DsrHandlersIT` | – |

### EP-PPL-13 Import số dư đầu kỳ

| Story | AC | Trạng thái | Bằng chứng | Thiếu |
|---|---|---|---|---|
| 089 Mẫu Excel | mẫu từ Core; sheet danh mục; chế độ chỉ kiểm tra | DONE | `onboarding/*Import`; `OpeningBalanceImportIT` | – |
| 090 Kiểm tra hợp lệ | theo dòng và chéo sheet; file lỗi; báo thuộc tính chưa ánh xạ | DONE | `EmployeeMasterImport`; `OpeningBalanceImportIT` | – |
| 091 Nạp idempotent | upsert theo khóa tự nhiên; lương source=opening; sự kiện một lần; hoàn tác theo lô | DONE | `OpeningBalanceImportIT` | Cờ tên `initial_load` (khác tên AC) |
| 092 Lịch sử làm việc | lưu thành bản ghi đã đóng; không sự kiện; hiện ở hồ sơ chấm dứt | PARTIAL | `ServiceHistoryImport`, `SalaryHistoryImport` | Giai đoạn RECOGNISED_PRIOR không được mang sang lần chấm dứt sau, nên không tính vào trợ cấp; chưa có test "không phát sự kiện" |
| 093 Đối soát | cấp cho BR-SAAS-072; chênh lệch theo nhân viên; xuất ký duyệt | DONE | `OpeningBalanceReportService`; `OpeningBalancePage.tsx` | Chưa có test FE |

---

## 3. Đã sửa trên nhánh `dev3/people-ac-audit`

| Commit | Story | Nội dung |
|---|---|---|
| `people: schedule the daily People jobs; ESS role holds the People self-service permissions` | 019, 026, 036, 038, 042, 049, 051, 054, 059, 066, 069, 070; 065, 072–075, 077 | G1 + G2 ở §1. Migration `hr/V202612201020__job_tenants.sql`. Test: `TerminationIT.theSchedulersDailyRunCoversEveryTenantWithoutAUserAndTerminatesOnce`, `AccessControlIT` |
| `people: job changes respect the work permit; re-issued decisions keep the number trail` | 011, 057 | `AssignmentService` gọi `WorkPermitGuard`; migration `hr/V202612201010__decision_replaces.sql` (`replaces_decision_id`), API trả `replacesDecisionId`/`replacedByDecisionId`, trang chi tiết liên kết hai chiều. Test: `PersonComplianceIT`, `DecisionIT`, `contracts.test.tsx` |
| `people: review notes on the 6-monthly report, pre-hire cancel from the profile, list category filters, appendix scan in salary history` | 069, 020, 015, 046 | `PUT /statutory-reports/{id}/notes` + ô chỉnh ghi chú; nút hủy pre-hire trên tab Employment; bộ lọc loại người lao động / nhóm nhân viên; mở scan phụ lục từ diễn biến lương. Test: `LabourReportIT`, `reports.test.tsx`, `employment.test.tsx`, `employees.test.tsx` |
| `people: exact CCCD search in the employee list; RLS check for every hr table` | 086, 001 | Tìm chính xác CCCD/CMND qua blind index; `PeopleFoundationIT.everyHrTableHasForcedRowLevelSecurity` |

Lưu ý vận hành: `yhrm.people.jobs.enabled` mặc định `true` (biến `YHRM_PEOPLE_JOBS_ENABLED`). Như các scheduler khác, chỉ bật trên **một** instance.

---

## 4. Khoảng trống còn lại (chưa sửa, có thể làm tiếp)

| # | Story | Việc | Cỡ |
|---|---|---|---|
| R1 | 015, 016, 081 | Kiểm thử tải p95 (danh sách 10.000 NV, hồ sơ, read API) dưới `tests/performance/` hoặc PerfIT | M |
| R2 | 086 | Script che dữ liệu cho bản sao non-production (`*_enc/_bidx/_last4`, tên, điện thoại, địa chỉ) + test | M |
| R3 | 007 | Ngày cấp, nơi cấp, hạn, scan của CCCD hiện hành (migration + PersonService + PersonTab), sau khi chốt Q4 | M |
| R4 | 009 | Cột ngày cho tình trạng lưu sổ BHXH (migration nhỏ) | S |
| R5 | 052 | Nút gia hạn / chuyển đổi trên danh sách hợp đồng sắp hết hạn | S |
| R6 | 058 | Merge field riêng cho quyết định tuyển dụng, điều chuyển/thăng chức, thay đổi lương | M |
| R7 | 068 | PDF cả sổ quản lý lao động | M |
| R8 | 092 | Mang RECOGNISED_PRIOR sang lần chấm dứt sau (ảnh hưởng tính trợ cấp; cần phối hợp Payroll) | M |
| R9 | 064 | Lưu và hiển thị trạng thái quyết toán của Payroll thay vì mã tham chiếu | S |
| R10 | 027 | Xóa thành viên gia đình chưa có kê khai; sửa javadoc | S |
| R11 | 072, 078 | Test viewport 360/768/1280 và test đối chiếu khóa VI/EN | S |
| R12 | 080 | Contract test phía Payroll/T&A theo JSON Schema | M |
| R13 | 039, 030, 093, 004 | Test bổ sung: hồi tố lương/hợp đồng; FE cho tờ khai NPT, đối soát, hộp gộp | S |
| R14 | – | Menu People: người có `hr.contract.view` phạm vi SELF (ESS) thấy các mục HR "Hợp đồng sắp hết hạn", "Sắp hết thử việc", "Căn cứ quyết định" (dữ liệu vẫn chỉ của chính họ). Cùng kiểu với `pay.payslip.view` của Payroll. Cần cơ chế menu theo phạm vi | S |

---

## 5. Câu hỏi cần PO / pháp lý quyết định

| # | Story | Câu hỏi |
|---|---|---|
| Q1 | 003, 018 | Xác nhận AC đã sửa ngày 07/12: bắt buộc CCCD hoặc hộ chiếu + quốc tịch (422 `identifier-required`). |
| Q4 | 007 | CCCD hiện hành cần lưu ngày cấp, nơi cấp, hạn, scan ở đâu: cột trên `hr.person` hay cho phép loại CCCD trong `hr.person_identity_doc`? |
| Q5 | 011 | Người nước ngoài **chưa có** GPLĐ ACTIVE (đang xin, hoặc miễn GPLĐ) có bị chặn tạo HĐ / phân công không? Hiện không chặn. `[verify-legal]` NĐ 219/2025 |
| Q6 | 023 | "FIRST_CONTRACT" nghĩa là employment tuyển trước (như hiện tại) hay HĐLĐ ký trước? Có cần loại trừ HĐ < 1 tháng khỏi BHXH bắt buộc không? Có cần `InsuranceParticipationChanged` đi kèm `PrimaryEmploymentChanged` như AC hay giữ sự kiện riêng (OUT-37)? BHYT FIRST_CONTRACT hay HIGHEST_SALARY (R3-03) `[verify-legal]` |
| Q8 | 028 | Chỉ ghi cờ "thu nhập vượt ngưỡng" (không lưu số tiền) có đủ theo TT111 không? |
| Q11 | 033 | Chế độ thời giờ làm việc theo HĐ thuộc phân công hay chỉ trong điều khoản HĐ (hiện tại)? |
| Q12 | 034 | Quản lý suy ra từ vị trí: cố định tại ngày hiệu lực (hiện tại) hay đi theo người giữ vị trí về sau? |
| Q13 | 036 | Lý do thay đổi công việc có kèm phụ lục: bắt buộc chọn phụ lục đã có, hay tự tạo nháp phụ lục khi duyệt? |
| Q14 | 037 | Chấp nhận as-known của hợp đồng ở mức Pattern A + audit, hay phải chuyển `hr.contract` sang bi-temporal (thay đổi lớn)? |
| Q15 | 043 | "Ngoài khung = cảnh báo kèm lý do": lý do của người đề xuất có bắt buộc khi vượt khung không? |
| Q16 | 045 | Mục đích xem lương "mỗi phiên" lưu trong bộ nhớ từng node có chấp nhận được không? |
| Q17 | 049 | Cần sự kiện `ProbationStarted` riêng hay `ContractChanged(SIGNED)` của HĐ có thử việc là đủ? (cập nhật catalogue sự kiện) |
| Q18 | 053 | Đổi lương qua phụ lục đã ký không đi qua workflow lương: có đúng ý không? |
| Q19 | 063 | Ai duyệt ngoại lệ chấm dứt người được bảo vệ (HR Manager hay HR Admin)? PROBATION_FAILED / ENTITY_CLOSURE có tính là do NSDLĐ chủ động không? |
| Q20 | 068 | Cột đào tạo / kỷ luật của sổ quản lý lao động để trống trong P1 có chấp nhận không? |
| Q21 | 076 | Thẻ tác vụ có hiển thị số lương cho người có quyền compensation không? |
| Q22 | 080 | Chấp nhận `ContractChanged.subtype` và `ProbationCompleted.result` thay cho các sự kiện riêng trong AC (GAP-020)? |
| Q23 | 058, 055, 030 | Sản phẩm có phải giao sẵn thân mẫu song ngữ mặc định (HĐ, phụ lục, quyết định, tờ khai NPT) hay tenant tự tải lên? |

Các giá trị luật định (`[verify-legal]`) vẫn cần tư vấn pháp lý xác nhận như đợt 07/12: mã BHXH/BHTN của căn cứ chấm dứt, ngành nghề báo trước dài hơn, tham số Điều 29, ngưỡng tuổi, mẫu 01/PLI, mẫu thông báo biến động hằng tháng, mẫu 07/ĐK-NPT-TNCN, ngày áp dụng TT86.

---

## 6. Kiểm thử đã chạy

| Lệnh | Kết quả |
|---|---|
| `cd backend && ./gradlew :app:test --tests 'vn.yourhrm.people.*' --tests 'vn.yourhrm.PeopleFoundationIT' --tests 'vn.yourhrm.AccessControlIT' --tests 'vn.yourhrm.ArchitectureTest' --tests 'vn.yourhrm.ModularityTest' --tests 'vn.yourhrm.attendance.EmploymentFeedIT'` | 44 lớp test, 192 test pass, 0 lỗi |
| `cd frontend && npx vitest run src/modules/people src/shared/navigation` | 12 file, 78 test pass |
| `cd frontend && npx eslint src/modules/people` | sạch |
| `cd frontend && npx tsc -b --noEmit` | 1 lỗi có sẵn ở `src/modules/platform/areas/console/tenants.test.tsx:362` (không thuộc People, không do nhánh này) |
