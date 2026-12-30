# Kiểm chứng Core và SaaS sau rà soát BRD Phase 1

| Mục | Giá trị |
|---|---|
| Ngày | 2026-12-13 |
| Phạm vi | §3.1 (Core), §2 X1 và X4, Phụ lục (US-TECH-027/028) của [rà soát 2026-12-07](2026-12-07-ra-soat-brd-phase1.md) |
| Thực hiện | DEV (Dev3), nhánh `dev3/core-tech-gaps` tách từ `pay/pit` (`893ad8e`) |
| Nguồn đối chiếu | Mã backend (`backend/src`), frontend (`frontend/src/modules`), migration (`database/postgresql/migrations`), test (`backend/src/app/src/test`, `*.test.tsx`) |
| Phương pháp | Mỗi dòng được tìm bằng chứng cụ thể (class, endpoint, route FE, test). Không có bằng chứng thì không tính là đã làm. |

**Phân loại**

| Trạng thái | Ý nghĩa |
|---|---|
| DONE | Có backend, frontend (nếu cần giao diện) và test |
| PARTIAL | Làm một phần; phần thiếu được ghi rõ |
| OPEN | Chưa làm |
| P2 (Q9) | Đề xuất chuyển Phase 2 theo Q9 của rà soát 2026-12-07; chờ PO xác nhận và sửa BRD |

Nhiều dòng của §3.1 và X1 đã được làm sau ngày 2026-12-07 trong các commit `7a1bdf1` (SaaS phase 1), `eccd20e` (loại import Core), `f77ab52` (trang audit), `9f5bc85` (vòng đời user, tính lại vùng lương, chặn theo khóa lương), `05f727a` (đính kèm workflow, in vết phê duyệt, letterhead, DOCX fallback) và `81c9d6b` (entitlement).

---

## 1. Tóm tắt

| Nhóm | DONE | PARTIAL | OPEN | P2 (Q9) |
|---|---|---|---|---|
| §3.1 Core (17 dòng) | 14 | 1 | 0 | 2 |
| X1 SaaS (7 hạng mục) | 6 | 1 | 0 | – |
| X4 Job (4 hạng mục) | 4 | 0 | 0 | – |
| Phụ lục US-TECH-027/028 | 2 (làm trong đợt này) | 0 | 0 | – |

Kết luận:
- Mọi hạng mục X4 đã có lịch chạy và test. Phần lớn X1 đã có bản production.
- **Phát hiện mới, cản go-live:** `ObjectStorage`, `DataKeys`/`SubjectKeys` (KMS, keyring) và bộ quét virus **chỉ có bản dev/test** (`DevObjectStorage`, `DevKeys`, profile `dev`). Ở production: upload tài liệu trả 503 `storage-unavailable`, parse import báo `key-service-unavailable`, mã hóa P3 của People không có khóa. Vì vậy CORE-002 (tài liệu), CORE-054 (đính kèm), CORE-102 (lưu văn bản sinh ra) và CORE-110..114 (import) chỉ chạy thật được khi SaaS có các adapter này. Các dòng đó vẫn được đánh DONE theo phạm vi Core, kèm ghi chú.
- Đợt này đã sửa CORE-002 (UI tài liệu người đại diện), làm CI và kiểm tra version schema khi khởi động (US-TECH-027/028).

---

## 2. Ma trận §3.1 Module 01 Core

| BR | Trạng thái | Bằng chứng | Còn thiếu / ghi chú |
|---|---|---|---|
| CORE-110 Import engine | DONE | Loại import `CostCentreImport`, `OrgUnitImport`, `LocationImport`, `JobTitleImport`, `GradeImport` (`core/internal/application`); FE `/core/imports`, `/core/imports/$jobId` (`areas/imports/ImportsPage.tsx`, `ImportJobPage.tsx`); test `ImportIT`, `CatalogueImportIT`, `imports.test.tsx` | Chạy production cần `ObjectStorage` + `DataKeys` (mục 1) |
| CORE-111 Async, dry-run, file lỗi | DONE | `ImportService` (worker, validate, file lỗi); FE upload/tiến độ/tải file lỗi (`UploadDrawer.tsx`, `ImportJobPage.tsx`); test `ImportIT`, `ImportVolumePerfIT` (50.000 dòng, tag `perf`, `./gradlew :app:perfTest`) | Tiến độ bằng polling (không SSE) |
| CORE-112 Template Excel | DONE | Endpoint template trong `ImportController`; FE tab template (`TemplatesTab.tsx`); test `CatalogueImportIT.everyCatalogueTypeHasATemplateWithItsListsAndLabelsInBothLanguages` | – |
| CORE-114 Chế độ số dư đầu kỳ | DONE | Đối chiếu, waive, sign-off trong `ImportService`; FE ở `ImportJobPage.tsx`; test `ImportIT`, `saas/GoLiveIT` | – |
| CORE-093 Tìm kiếm và xuất audit | DONE | `AuditQueryService`, `GET /api/v1/core/audit/events`, `GET /audit/events/export`, báo cáo `core.audit_log` qua khung báo cáo SaaS (`AuditReportProvider`); FE `/core/audit` (`AuditPage.tsx`, `AuditExportButton.tsx`); test `AuditIT.exportsTheSearchAsExcelOrCsvMaskedAndAuditedAsAPersonalDataExport`, `ReportingFrameworkIT`, `audit.test.tsx` | Xuất anchor WORM (BR-CORE-092) chưa làm, xem mục 6 |
| CORE-002 Thuộc tính pháp nhân | DONE (đợt này) | Backend: cột `legal_rep_signature_doc_id`, `legal_rep_id_doc_id` (`core/V202612191200`), `LegalEntityService.checkRepresentativeDocument`, `checkOaOdRateAllowed` (khóa LPS `INSURANCE.OA_OD_ALLOWED_PCT`, fail closed); FE letterhead/con dấu (`LegalEntityLetterheadCard.tsx`); **mới:** `RepresentativeDocumentInput.tsx` trong `LegalEntityForm` và hiển thị trên `LegalEntityDetailPage`; test `LegalEntityApiIT` (`oa-od-rate-not-allowed`, `theRepresentativesSignatureAndIdDocumentAreDocumentsOfTheLegalEntity`), `employer.test.tsx` | Danh sách mức OA-OD được phép là `[verify-legal]`. Trường "Tài liệu quyết định OA-OD" vẫn nhập bằng mã UUID |
| CORE-007 Tính lại vùng lương | DONE | `CoreLegalPackConsumer` (bus consumer `core.LegalPackApplied`, fan-out mỗi tenant) → `MinWageRegions.recomputeAfterPackPublished`; `LocationRegionChanged` qua outbox; test `MinWageRegionIT.thePublishedPackEventIsAppliedOnceAndTheRegionChangeIsOutboxed`, `aNewLegalPackRemappingACommuneRecomputesTheAffectedLocationsOnly` | – |
| CORE-011 Đơn vị tổ chức | P2 (Q9) | Đơn vị cấp tập đoàn (`legal_entity = null`) mâu thuẫn DDL NOT NULL (xung đột (c)) | Đề xuất chuyển P2 và sửa BRD |
| CORE-030 Quản lý user | DONE | `UserProvisioningService` (tạo user từ `people.EmployeeHired`, thu hồi theo `TerminationScheduled`, chuyển task, FORMER_EMPLOYEE), bảng `core.user_employment`; `CoreJobScheduling` (00:05 và mỗi 15 phút); FE `/core/user-provisioning` (`UserProvisioningPage.tsx`); test `UserLifecycleIT` (6 kịch bản), `AccessControlIT`, `access.test.tsx` | – |
| CORE-032 Data scope | P2 (Q9) | Scope theo quy tắc tùy chỉnh (loại nhân viên, khoảng ngạch) cần thuộc tính People và DDL mới | Đề xuất chuyển P2 |
| CORE-054 Thao tác workflow | DONE | `WorkflowAttachmentService`, `POST/GET /workflow/instances/{id}/attachments`; FE `AttachmentInput.tsx` trong `TaskActionDrawer.tsx`; test `WorkflowAttachmentTrailIT.approversAttachFilesThatFollowTheRequestsVisibilityAndTheTrailPrints`, `attachments.test.tsx` | Chạy production cần `ObjectStorage` |
| CORE-061 Vết phê duyệt in được | DONE | `ApprovalTrailService`, `GET /workflow/instances/{id}/trail/pdf`, trường trộn `wf.*`; nút in trong `InstanceDetailPage.tsx`; test `WorkflowAttachmentTrailIT`, `attachments.test.tsx` | – |
| CORE-080/081/082 Đơn vị hành chính, ánh xạ, danh mục | PARTIAL | `MasterDataService`, `MasterDataReleaseLoader`, phát hành bốn mắt `MasterDataReleaseService` (SaaS); FE `/core/master-data`; test `MasterDataIT`, `saas/MasterDataReleaseIT` | **Chưa có dữ liệu thật** (34 tỉnh, xã/phường, 63→34, 54 dân tộc, ngân hàng): việc dữ liệu X5/Q7, không phải code |
| CORE-102 Mẫu văn bản sang PDF | DONE | `TemplateRenderer` (HTML→PDF/A), `GotenbergDocxPdfConverter` khi có `yhrm.documents.gotenberg.url`, fallback DOCX (Q6); FE letterhead/con dấu; test `DocumentTemplateIT`, `GotenbergDocxPdfConverterTest`, `letterhead.test.tsx` | Triển khai Gotenberg là việc hạ tầng; SP-5 chưa kiểm |
| CORE-041 Break-glass / support | DONE | `SaasSupportGrants` (bản thật của `SupportGrants`), duyệt qua workflow Core, `operator_access_log` + `audit.audit_event`; break-glass chỉ ghi nhận (tự động hóa là P2, BR-SAAS-036); FE `/core/support-sessions`; test `SupportAccessIT` (3 kịch bản) | – |
| CORE-070 Email | DONE | `SaasEmailDeliveryAdapter` → `SaasMailService`/`MailWorker` (`yhrm.saas.mail.enabled=true` mặc định); test `IdentityAuditTrailIT.anEmailNotificationSentThroughTheSaasMailPipelineReportsItsStatusToCore`, `PlatformOperationsIT` | – |
| CORE-091 Log sự kiện bảo mật | DONE | `IdentityEventCopyService` sao chép sự kiện đăng nhập/MFA/mật khẩu của Keycloak vào `audit.audit_event`; `CoreIdentitySecurityEvents`; test `IdentityAuditTrailIT.identityEventsAreCopiedIntoTheTenantAuditOnceAndFoundAsSecurityEvents` | Realm Keycloak phải bật lưu event (`eventsEnabled`) |

Ghi chú: CORE-041/070/091 nằm chung một dòng ở rà soát 2026-12-07; ở đây tách thành 3 dòng.

---

## 3. X1: SaaS Platform

| Hạng mục | Trạng thái | Bằng chứng | Còn thiếu |
|---|---|---|---|
| LPS production (`SaasLegalParameters`) | DONE | `saas/internal/application/legal/SaasLegalParameters.java`, bật mặc định (`yhrm.saas.lps.enabled=true`; profile dev vẫn dùng `DevLegalParameters`); soạn và phát hành gói `PackAuthoringService`, nạp gói VN ban đầu `PackSeedService`; test `LegalParameterServiceIT`, `PlatformBackOfficeIT` | Giá trị gói là `[verify-legal]` (Q20) |
| Adapter email | DONE | `SaasEmailDeliveryAdapter`, `MailWorker`; xem CORE-070 | – |
| Consent registry cho People | DONE | People không còn dùng `PersonConsentRegistry.NONE`: `PeoplePrivacyRegistrations.ConsentRegistry` gọi `ConsentChecks` do SaaS cài (`SaasConsentChecks`); test `PrivacyIT.consentIsGivenAndWithdrawnOnEssAgainstTheNoticeVersionAndPeopleSeesIt`, `people/PersonConsentDsrIT` | – |
| Điều phối DSR | PARTIAL | `DsrFanoutConsumer` phát `saas.DataSubjectRequestOpened` tới các `DataSubjectRequestHandler`; test `PrivacyIT.anAccessRequestFromEssFansOutToPeopleAndYieldsOneExportArchiveWithEvidence`, `anErasureNeedsVerifiedIdentityAndALiveEmploymentIsALegalHold` | **Chỉ People có handler** (`PeopleDsrHandler`). Thiếu handler của Core (user account, tài liệu có `subject_person_id`, yêu cầu workflow), Payroll và T&A. Cần quyết định lưu giữ dữ liệu của Core trước khi làm |
| Xuất audit | DONE | Xem CORE-093 | WORM anchor export chưa làm |
| Support grant / break-glass | DONE | Xem CORE-041 | – |
| Nguồn sự kiện đăng nhập/MFA | DONE | Xem CORE-091 | – |

---

## 4. X4: Job đã viết nhưng chưa lên lịch

| Hạng mục | Trạng thái | Bằng chứng |
|---|---|---|
| CORE-030 `deactivateExpiredUsers` có lịch | DONE | `CoreUserLifecycleJob.runDaily` bước `EXPIRED_USERS`, lịch `CoreJobScheduling` (`yhrm.core.jobs.enabled`, mặc định `true`, 00:05 giờ VN); test `UserLifecycleIT.theDailyJobRunsForEveryTenantAndAnnouncesOrgUnitsTakingEffect` |
| CORE-007 listener `LegalParameterPackPublished` | DONE | `CoreLegalPackConsumer` (bus, `globalDelivery = EACH_TENANT`); test `MinWageRegionIT` |
| `OrgUnitChanged` vào ngày hiệu lực | DONE | `OrgUnitService.publishTakingEffect(today)` trong bước `ORG_UNITS_EFFECTIVE` của job ngày; test `UserLifecycleIT.theDailyJobRunsForEveryTenantAndAnnouncesOrgUnitsTakingEffect` |
| PAY-087 `LegalEntityPayLocks` được Core dùng | DONE | SPI Core `LegalEntityPayrollLocks` do Payroll cài (`LegalEntityPayLockService`); `PayrollLockGuard` trong `LegalEntityService` và `LocationService` chặn thay đổi thuộc tính luật định bắt đầu trong kỳ lương đã khóa; test `payroll/CorePayrollLockIT.statutoryChangesInsideALockedPeriodAreRefused`, `LegalEntityPayLockIT` |

---

## 5. Phụ lục: US-TECH-027/028 (làm trong đợt này)

| Việc | Kết quả |
|---|---|
| CI | `.github/workflows/ci.yml`: job `backend` (`./gradlew build`, gồm IT Testcontainers, `ArchitectureTest`, `ModularityTest`), `frontend` (lint, typecheck, vitest, build), `migration-lint`, `upgrade-test` |
| squawk trên migration mới | `scripts/ci/lint-new-migrations.sh <base>`: chỉ lint file **thêm mới** dưới `database/postgresql/migrations`; kiểm tên `V<yyyyMMddHHmm>__<mô_tả>.sql`, version phải sau migration mới nhất cùng location; báo lỗi khi sửa migration đã merge. Luật trong `.squawk.toml` (squawk 2.75.0, bỏ `prefer-bigint-over-int/smallint` vì mô hình dùng `int`/`smallint` có chủ đích). `--assume-in-transaction` trừ file có `.sql.conf` `executeInTransaction=false` |
| Test nâng cấp | Postgres 17 nạp `ddl/000–007` bằng psql (đúng cách initdb của `infra/docker`), `dbCheck` phải báo "behind", `./gradlew :app:dbMigrate -PbaselineExisting`, chạy lại không thực thi gì, `dbCheck` pass |
| Kiểm tra version khi khởi động | Hàm `sys.schema_migrations_applied()` (migration `bootstrap/V202612221000`, SECURITY DEFINER dưới `yhrm_owner`, chỉ trả số version); `SchemaMigrator` cấp `SELECT` trên bảng history của location admin cho `yhrm_owner`; `SchemaVersionGuard` so migration đóng gói trong app (`db/migration/**`) với DB: `yhrm.schema-check.mode` = `fail` (mặc định, app không khởi động), `warn` (profile dev), `off`. DB mới hơn app chỉ được ghi log (expand/contract). `./gradlew :app:dbCheck` (`SchemaVersionCheckMain`) chạy cùng phép kiểm từ dòng lệnh, exit 1 khi DB thiếu migration |
| Test | `SchemaVersionCheckTest` (7 test, pass), `SchemaVersionGuardIT` (4 test: đủ migration, thiếu migration ở chế độ fail/warn/off, DB chưa có hàm kiểm) |

Lưu ý: migration mới phải có thêm `SET statement_timeout` (luật `require-statement-timeout`, DESIGN §12); README migration đã cập nhật.

---

## 6. Việc còn mở (không làm trong đợt này)

| # | Việc | Lý do chưa làm | Quy mô |
|---|---|---|---|
| 1 | Adapter production cho `ObjectStorage`, bộ quét virus, `DataKeys`/`SubjectKeys` (KMS, keyring `saas.tenant_key`/`subject_key`) | Cản go-live cho tài liệu, import, đính kèm và mã hóa P3. Cần chọn hạ tầng (S3-compatible trong VN, ClamAV, KMS) | Lớn |
| 2 | Handler DSR của Core, Payroll, T&A | Cần quyết định phần dữ liệu Core được giữ (user account, audit không bao giờ xóa) | Trung bình |
| 3 | Xuất anchor chuỗi audit sang lưu trữ WORM; chạy sealer trên scheduler SaaS | Phụ thuộc mục 1 | Trung bình |
| 4 | Dữ liệu master thật và lịch ngày lễ (X5) | Việc dữ liệu, cần nguồn được duyệt (Q7) | Dữ liệu |
| 5 | CORE-011, CORE-032 | Đề xuất P2 (Q9), chờ PO | – |
| 6 | Trường tài liệu quyết định OA-OD vẫn nhập UUID | Có thể dùng lại `RepresentativeDocumentInput` (loại `EVIDENCE`) | Nhỏ |
| 7 | `PermissionCatalogueIT` phụ thuộc thứ tự chạy (Phụ lục 2026-12-07) | Ngoài phạm vi Core/SaaS của đợt này | Nhỏ |

---

## 7. Giới hạn của đợt kiểm chứng

- Không chạy được các integration test cần PostgreSQL: Docker trên máy làm việc hết dung lượng (`/data01` đầy 100%, Testcontainers báo `no space left on device`). Các IT được nêu ở trên là bằng chứng có test, chưa xác nhận pass trong đợt này. `SchemaVersionGuardIT` và `SchemaMigrationIT` cần chạy lại trên CI hoặc máy có Docker.
- Đã chạy và pass: `SchemaVersionCheckTest` (7), `FrozenBaselineTest` (1), `ArchitectureTest` (15), `ModularityTest` (2); FE `employer.test.tsx` (21, gồm test mới cho tài liệu người đại diện), `tsc` và eslint sạch; squawk 2.75.0 trên migration mới: 0 lỗi.
- Workflow CI chưa chạy trên GitHub (không push theo yêu cầu).
