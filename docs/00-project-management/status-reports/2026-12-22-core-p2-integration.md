# Core Phase 2 — báo cáo tích hợp (nhánh `core/p2`)

Ngày: 2026-12-22. Người tích hợp: Claude (worktree `core-p2-integrate`, nhánh `core/p2`).
Kế hoạch: [2026-12-22-core-phase2-plan.md](2026-12-22-core-phase2-plan.md). Báo cáo dev:
[dev1](2026-12-22-core-p2-dev1.md), [dev2](2026-12-22-core-p2-dev2.md), [dev3](2026-12-22-core-p2-dev3.md),
[dev4](2026-12-22-core-p2-dev4.md). Quyết định CORE-P2-01/02: [decision-log §17](../decision-log.md).

## 1. Đã gộp

Thứ tự theo kế hoạch Dev4 → Dev3 → Dev1 → Dev2, nền `core/p2` = `a0daca3`:

| Merge | Nhánh (đỉnh) | Số commit | Phạm vi |
|---|---|---|---|
| `2e86a55` | `dev4/core-p2-audit-retention` (`1d75c14`) | 11 | Audit P1 còn thiếu (WORM anchor, sealer trên scheduler SaaS, kiểm tra chuỗi định kỳ), BR-CORE-087/088/092/094/103/104 |
| `6496807` | `dev3/core-p2-access-config` (`f131fef`) | 12 | BR-CORE-036/037/071/072/073/083/086, NFR-CORE-013 |
| `5057991` | `dev1/core-p2-org-position` (`8176d3b`) | 10 | BR-CORE-013..016, 022..024 |
| `50bd933` | `dev2/core-p2-workflow` (`2873479`) | 9 | BR-CORE-051/053/055/057/058/059, NFR-CORE-012, tự duyệt Tenant Owner trong engine |

Tổng sau 4 merge (so với `a0daca3`): 268 file, +33 162 / −478 dòng. 13 migration mới trong `database/postgresql/migrations/core/`
(`V202612241000` … `V202612241350`), đúng dải của từng dev, không trùng số.

## 2. Xung đột và cách giải quyết

| File | Merge | Cách giải quyết |
|---|---|---|
| `recruitment/internal/opening/CandidateCipher.java`, `recruitment/internal/privacy/CandidateCipher.java` | Dev4, Dev1, Dev2 | Các dev tự sửa trùng tên bean (`openingCandidateCipher`, `privacyCandidateCipher`) trên nền cũ; `core/p2` đã gộp thành một cipher duy nhất `recruitment/internal/candidate/CandidateCipher` (commit `8a7f69a`). **Xóa hai file cũ**, giữ bản hợp nhất của `core/p2`. |
| `core/api/CorePermissions.java`, `CorePermissionCatalogue.java`, `frontend/src/modules/core/permissions.ts` | Dev3, Dev1 | Giữ cả các khối `// Dev<N> core-p2` (chỉ cộng thêm, không trùng mã). |
| `frontend/src/modules/core/menu.ts` | Dev3 | Giữ mục của cả hai bên. |
| `backend/src/app/src/main/resources/dev/seed-dev-tenant.sql` | Dev1 | Giữ khối "1c. Dev3" và "1c. Dev1" nối tiếp nhau. |

Rà các file chung gộp tự động (tìm trùng lặp ngữ nghĩa sau merge):
- `seed-dev-tenant.sql`: không có mã quyền / setting trùng; mọi quyền của `CorePermissions` đều có trong seed. Thiếu dòng
  `core.process_type` cho `core.REORG` của Dev1 → đã thêm (xem 3.1).
- `menu.ts`, `core/index.ts`, `app/router.tsx`: không trùng key / đường dẫn; mọi đường dẫn menu đều có route.
- `shared/i18n/{vi,en}/common.json` và các `extendCommon` của area: không trùng key JSON; nhãn `nav.*` mỗi key một nơi
  (khác biệt duy nhất `nav.home` của module platform là có chủ đích, ngoài Core).
- `MasterDataService`, `NotificationService`: chỉ Dev3 sửa; `DocumentService`: chỉ Dev4 sửa trong vòng này → không có
  chỉnh sửa chồng chéo.
- `CorePermissions` / `CorePermissionCatalogue` / `permissions.ts`: không trùng hằng số hay mã quyền.

## 3. Các việc tích hợp

| # | Việc | Trạng thái | Commit |
|---|---|---|---|
| 1 | Tenant Owner tự duyệt qua engine (CORE-P2-02) | Xong | `4b8444b` |
| 2 | Tái cơ cấu → xác định lại người duyệt (BR-CORE-058) | Xong | `b915f44` |
| 3 | Resolver POSITION_HOLDER → SPI `PositionHolders` | Xong | `dd441d8` |
| 4 | Job định kỳ Core → SPI `ScheduledTask` / `PlatformTaskScheduler` | Xong | `4b322f7` |
| 5 | SoD SAME_ACTOR trong engine | **Chưa làm** (giữ marker, lý do bên dưới) | `0237a71` (chú thích) |
| 6 | Config transfer nhập `WORKFLOW_DEFINITIONS` qua designer (bản nháp) | Xong | `3599606` |
| — | Sửa lỗi do gộp: DSR Core (Dev4) xóa nhầm tài khoản đang dùng (xem 3.7) | Xong | `64c176a` |

### 3.1 Tenant Owner tự duyệt (CORE-P2-01/02)
- `PositionCatalogues` (`core.REORG`) và `AccessConfigCatalogues` (`core.ROLE_GRANT`): bước đầu `ROLE_IN_SCOPE roleCode=TENANT_OWNER`
  + `.withSelfApproval()`. Seed dev: `allows_self_approval = true` cho `core.ROLE_GRANT`, thêm dòng `core.REORG` (giống câu
  upsert mà `ProcessTypeRegistrar` sinh cho release job). Môi trường thật: release job chạy câu upsert registrar in ra.
- `ReorgService`: bỏ `isTenantOwner` và audit `REORG_SELF_APPROVE`; `RoleGrantService`: bỏ lối tắt owner,
  `SELF_APPROVED_NOTE`, audit `SELF_APPROVE` (và phụ thuộc `AuditWriter`). Cả hai luôn gọi `WorkflowService.start`;
  `WorkflowCompleted` được engine phát ngay trong `start` và listener áp dụng kết quả; nếu `StartResult.status = APPROVED`
  service gọi lại `applyOutcome` (idempotent) để chắc chắn kết quả có trước khi trả response.
- Hành vi giữ nguyên: owner → duyệt và áp dụng ngay (gói đến ngày thì kích hoạt sau commit; cấp vai trò tạo assignment
  ngay, 202 `APPROVED`); người khác → chờ Tenant Owner. Kiểm tra quyền hồi tố + lý do của gói vẫn chạy trước khi trình;
  SoD BLOCK vẫn chặn owner (kiểm tra trước khi tạo yêu cầu).
- Vết: instance `APPROVED`, nhật ký `SELF_APPROVE` (actor = owner) trong lịch sử phê duyệt, audit `WORKFLOW_SELF_APPROVE`,
  callback `ACKED`. Khác trước: yêu cầu cấp vai trò tự duyệt không còn `decisionNote`, nay có `workflowInstanceId`.
- Test: `ReorgPackageIT` (owner trình gói hồi tố → instance APPROVED + `SELF_APPROVE` + audit, không còn
  `REORG_SELF_APPROVE`), `RoleGrantAndSodIT` (owner → instance APPROVED + `SELF_APPROVE` + audit + callback ACKED; SoD BLOCK
  vẫn 422).
- Frontend: thông báo của drawer gán vai trò và trang gói tái cơ cấu thống nhất "tự duyệt (ghi vào lịch sử phê duyệt và
  nhật ký kiểm toán)"; trang gói hiển thị "Đã duyệt: Chủ sở hữu tenant tự duyệt…" khi trình xong mà không còn
  `PENDING_APPROVAL` (test vitest mới).

### 3.2 Tái cơ cấu → xác định lại người duyệt
- `WorkflowReresolutionService` gom các đơn vị của `OrgUnitChanged` (sửa trực tiếp P1, và từng đơn vị khi kích hoạt gói)
  và `OrgRestructured` (`core.ReorgActivated`: đơn vị bị ảnh hưởng, tạo mới, di chuyển, đổi quản lý, đích của ánh xạ)
  theo transaction, chạy **một lần** sau commit (lý do "Reorg package <mã> activated"). Transaction rollback (mô phỏng)
  không kích hoạt. Hạn chế: đơn vị đã đóng không còn version hôm nay nên yêu cầu nộp trên đơn vị đó không được xác định lại.
- Test mới `ReorgPackageIT.anActivatedPackageReResolvesOpenApprovalsUnderTheChangedUnits` (gói CHANGE_MANAGER → task chuyển
  sang quản lý mới, một dòng `RERESOLVE` có mã gói). `WorkflowP2IT`, `OrgUnitApiIT` vẫn xanh.

### 3.3 POSITION_HOLDER
- `ApproverChainResolver`: `positionId` → `PositionHolders.holders` → `employment_id` → `core.user_account`. Chưa có People
  thì không ai giữ vị trí, bước dùng fallback. Kiểm tra định nghĩa đòi `positionId`; designer cho chọn resolver này.
- Test mới `ReorgPackageIT.aPositionHolderStepGoesToTheHolderOfThePosition` (dùng stand-in `OrgPositionTestBeans`).

### 3.4 Scheduler
- `CoreJobTasks` thay `CoreJobScheduling` (job ngày: vòng đời user, sự kiện hiệu lực, **kích hoạt gói tái cơ cấu đến hạn**
  của Dev1; thu hồi quyền 15 phút), `AccessConfigJobScheduling` (hết hạn vai trò 00:10, gửi thông báo đến hạn mỗi phút) và
  `WorkflowSlaScheduling` (SLA 15 phút). Task `core.DailyLifecycle`, `core.AccessRevocations`, `core.RoleGrantExpiry`,
  `core.NotificationDispatch`, `core.WorkflowSla`; cùng cron và công tắc `yhrm.core.jobs.enabled`; một runner mỗi task qua
  advisory lock của `PlatformTaskScheduler` như `AuditTasks`. Core không còn `@Scheduled`.
- Test cũ gọi job trực tiếp giữ nguyên; unit test mới `CoreJobTasksTest` (tên duy nhất, cron hợp lệ giờ VN, lỗi một tenant
  không chặn tenant khác).

### 3.5 SoD SAME_ACTOR trong engine — chưa làm
Quy tắc SAME_ACTOR so sánh hai **mã quyền** (A rồi B), nhưng bước workflow không gắn với quyền nào nên engine không biết
một lần duyệt trước đó đã dùng quyền A hay không. Muốn làm cần ánh xạ bước → quyền trong `ProcessTypeDefinition` /
`StepTemplate` (đổi SPI dùng chung của mọi module + quyết định nghiệp vụ). Không phải thay đổi gọn → giữ marker
`SodService:198`, bổ sung chú thích; trước mắt module chủ sở hữu gọi `checkSameActor` quanh hành động của mình.

### 3.6 Config transfer — WORKFLOW_DEFINITIONS
- Nhập qua `WorkflowDefinitionService.saveDraft`: luôn là **bản nháp**, không bao giờ xuất bản; admin xem và xuất bản trong
  designer. Kế hoạch: CREATE / UPDATE (nháp) / UNCHANGED (version đang hiệu lực giống hệt) / ERROR (kiểm tra của designer,
  loại quy trình chưa đăng ký, mã thuộc loại quy trình khác). Có ghi chú cần rà khi điều kiện / người duyệt chứa id của môi
  trường nguồn. Bản xuất thêm `reresolveOnOrgChange`. Nhãn UI đổi "chỉ xuất" → "nhập thành bản nháp".
- `ConfigTransferIT` mở rộng: xuất có định nghĩa, nhập lại môi trường nguồn = UNCHANGED, môi trường đích = CREATE → một
  version DRAFT, nhập lần hai = UPDATE.

### 3.7 Lỗi phát hiện khi chạy toàn bộ test
Lần chạy đầu: 2 test `PrivacyIT` (SaaS) hỏng do `CoreDsrHandler` của Dev4 (Dev4 không chạy `PrivacyIT`):
- Gói DSR truy cập nay có thêm `core.json` (dữ liệu Core của chủ thể) → cập nhật kỳ vọng của test (đúng thiết kế).
- Yêu cầu xóa bị People từ chối (hợp đồng còn hiệu lực) nhưng Core vẫn ẩn danh tài khoản: handler chỉ xét
  `core.user_employment`, bỏ sót liên kết P1 qua `user_account.employment_id` → người dùng mất quyền (403). Sửa: tài khoản
  có `employment_id` mà không có dòng `user_employment` tương ứng và còn ACTIVE/INVITED/LOCKED được coi là còn dùng →
  REFUSED (fail closed). `PrivacyIT` 5/5, `CoreDsrIT` 1/1.

## 4. Marker `CORE-INTEGRATE` còn lại (theo module chủ)

| Module | Vị trí | Việc |
|---|---|---|
| People | `api/PositionHolders` | Cài SPI người giữ vị trí (hr.assignment.position_id + FTE) |
| People | `api/OrgUnitMembers` | Cài SPI thành viên đơn vị |
| People | `api/Positions` (`checkAssignment`) | Gọi trước khi lưu phân công (BR-CORE-023) |
| People | `api/ReorgMappings` | Tiêu thụ `core.ReorgActivated`, chuyển phân công, phát `people.ReorgMappingCompleted` |
| People, Payroll | `api/RetiredMasterDataReferences` | Báo tham chiếu tới mã danh mục bị loại |
| People | `api/DocumentRetention` (`anchorSubject`) | Gọi khi nghỉ việc |
| People | `CoreCustomFieldTargets` | Đăng ký target custom field `hr.*` |
| T&A | `api/WorkflowWorkingCalendar` | Lịch làm việc cho SLA (C-14) |
| T&A | `DelegationService` | Gợi ý ủy quyền khi người duyệt nghỉ phép (C-15) |
| SaaS | `NotificationService:279` | Adapter PUSH / ZALO_ZNS / SMS |
| SaaS | `ESignService` | Webhook nhà cung cấp ký điện tử qua integration hub |
| SaaS | `V202612241350__exchange_rate_table.sql` | Nguồn tỷ giá SBV / ngân hàng |
| Core (chờ quyết định) | `SodService:198` | SAME_ACTOR trong engine (mục 3.5) |
| (test) | `support/OrgPositionTestBeans` | Stand-in của People cho IT, bỏ khi People cài SPI |

Đã gỡ: `ReorgService:646/821`, `RoleGrantService:256`, `WorkflowReresolutionService:97`, `ApproverChainResolver:347`,
`WorkflowSlaScheduling`, `ConfigTransferService:576`.

## 5. Kết quả test toàn bộ

Trên `64c176a` (mọi commit tích hợp), Docker/Testcontainers thật:

| Bộ | Lệnh | Kết quả |
|---|---|---|
| Backend toàn bộ | `./gradlew test --continue --rerun-tasks` (44 phút) | **1 616 test / 314 lớp: 1 612 pass, 4 skipped (sẵn có), 0 lỗi** — `:app` 892, `:modules:payroll` 507, `:shared:expression` 93, `:modules:core` 55, `:modules:saas-platform` 43, `:shared:auth` 20, `:shared:common` 6 |
| Frontend typecheck | `npx tsc -b --noEmit` | sạch |
| ESLint | 84 file `.ts/.tsx` thay đổi trong vòng (từ `a0daca3`) | sạch |
| Vitest | `npx vitest run` | **93 file, 668 test pass** |

Ghi chú: lần chạy toàn bộ đầu (trước `64c176a`) có 2 lỗi `PrivacyIT` (mục 3.7). Một lần vitest chạy song song với
Gradle có 16 test quá thời gian (15–30 s) ở nhiều module (payroll, saas, platform, core) do máy quá tải; chạy lại riêng: 668/668
pass — không liên quan đến tích hợp.

Squawk: chưa cài trên máy (`which squawk` không có) → **bỏ qua** lint 13 migration mới; CI chạy
`scripts/ci/lint-new-migrations.sh` trên file migration thêm mới.

## 6. Câu hỏi cần PM/BA chốt (gom từ 4 báo cáo dev)

**Dev1 — tổ chức, vị trí**
1. `core.org_change_mode` mặc định DIRECT (giữ P1); tenant mới có nên mặc định PACKAGE_EXCEPT_RENAME?
2. Hồi tố: mọi gói có ngày hiệu lực trước ngày trình đều cần `core.reorg.backdate`, kể cả khi chưa có kỳ lương khóa (BRD
   P-02 7b nói chỉ khi vượt kỳ đã khóa; BR-CORE-015 nói mọi gói hồi tố).
3. SPLIT: đơn vị nguồn mặc định đóng, giữ lại bằng `closeSource=false` — xác nhận.
4. Ảnh người giữ trên sơ đồ cần endpoint ảnh của People; xuất PNG chưa làm.
5. Người có `core.org_chart.view` có được thấy tên người giữ vị trí không (hiện có)?
6. C-25: tự cập nhật ngân sách FTE / tạo vị trí PROPOSED khi nhận `rec.StaffingPlanApproved` — ghi đè hay cộng dồn, ngày
   hiệu lực?

**Dev2 — workflow**
7. Lịch làm việc mặc định khi chưa có T&A (C-14): T2–T6, 08:00–12:00 và 13:00–17:00. Có cần sáng thứ Bảy / giờ làm theo
   tenant?
8. Thu hồi / hết hạn ủy quyền: task đang chờ của người được ủy quyền trả về người ủy quyền (đang làm vậy) — xác nhận.
9. Trang duyệt từ link e-mail chỉ hiện tên quy trình, bước, người gửi (BR-CORE-074). Có cần tóm tắt nội dung (sẽ lộ qua
   link không cần đăng nhập)?

**Dev3 — quyền, thông báo, cấu hình**
10. Giá trị custom field P3 mã hóa bằng DEK theo giá trị dưới KEK tenant, không theo DEK chủ thể → chưa crypto-shred theo
    người.
11. Bản tin tổng hợp chỉ có tiêu đề + link; trạng thái gửi theo dõi trên delivery "carrier".
12. Giờ yên lặng chỉ áp dụng e-mail không bắt buộc; bắt buộc xác định theo loại (SECURITY, WORKFLOW, PAYSLIP) hoặc theo sự
    kiện (`mandatory`).
13. Người dùng tắt hẳn một loại → không tạo thông báo cho họ.
14. SoD SAME_ACTOR trong engine: cần ánh xạ bước → quyền (mục 3.5).

**Dev4 — audit, lưu trữ, ký điện tử, tỷ giá**
15. Sàn lưu trữ `RETENTION.AUDIT_SECURITY_YEARS`, `RETENTION.AUDIT_GENERAL_YEARS`, `RETENTION.ACCOUNTING_DOCUMENT_YEARS`,
    `RETENTION.<CLASS>_YEARS` [verify-legal] phải có trong gói tham số pháp lý; chưa có thì không purge.
16. Phân nhóm event audit (SECURITY / PAYROLL_ACCOUNTING / GENERAL) — BA xác nhận.
17. Thời hạn giữ bản WORM của anchor (mặc định 11 năm).
18. Adapter object storage có object lock thật (S3 Object Lock / MinIO) — hạ tầng SaaS.
19. Advisory lock kiểu session của scheduler cần kết nối SaaS trực tiếp (không qua PgBouncer transaction mode) — nay áp dụng
    cho cả 5 job Core chuyển sang scheduler (mục 3.4).
20. `audit.purge_partition` cần owner `yhrm_owner` (BYPASSRLS) — DBA xác nhận.
21. DSR: diff audit cũ có thể chứa dữ liệu P1 (tên, email), giữ nguyên vì audit không xóa — DPO xác nhận.
22. Nguồn tỷ giá tham chiếu (SBV / ngân hàng) chưa có: job release / integration hub + policy cho dòng sentinel.
23. Kiểm tra chuỗi FULL mỗi ngày có thể tốn khi chuỗi dài — cân nhắc `yhrm.audit.verify.full-day=SUNDAY`.
24. Tenant muốn giữ tài liệu lâu hơn sàn (`saas.retention_policy` override) chưa nối; ngưỡng ARCHIVED đang là property
    hệ thống, chưa là setting tenant.
25. Nhà cung cấp ký điện tử (Q-06) và webhook; hiện chỉ ký PDF.
26. Phân phối thông báo master data chạy đồng bộ cho mọi tenant — với nhiều tenant nên chuyển sang job queue.

## 7. Việc tiếp theo
- People cài các SPI ở mục 4, rồi thêm IT đầu-cuối People ↔ Core (ánh xạ nhân viên khi tái cơ cấu, kiểm soát vị trí,
  POSITION_HOLDER thật).
- Quyết định mục 3.5 (ánh xạ bước → quyền) rồi làm SAME_ACTOR trong engine.
- Lint migration bằng squawk khi có công cụ.
