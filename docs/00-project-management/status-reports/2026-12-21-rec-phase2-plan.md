# Recruitment Phase 2 (module 05): phân công 4 dev

Ngày: 2026-12-21. Nhánh nền: `rec/p2` (skeleton module `recruitment`, commit `88466b0`).
Nguồn: BRD [05-recruitment.md](../../01-requirements/brd/modules/05-recruitment.md), phase theo [mvp-scope.md](../../01-requirements/brd/mvp-scope.md) §9.5 (BR-REC-012 là P3, không làm), DDL `database/postgresql/ddl/006_rec.sql` (baseline đã đóng băng, thay đổi = migration `migrations/rec/`).

## Phân công

| Dev | Nhánh | Phạm vi BR | Bảng `rec` sở hữu (ghi) | Dải migration `rec/` | Báo cáo tiến độ |
|---|---|---|---|---|---|
| Dev1 | `dev1/rec-plan-requisition` | BR-REC-001..011, 013..019; NFR-REC-002/003 (career site); P6, P7, P8, P11 (REC_PLAN, REC_REQUISITION); R-01, R-02 | staffing_plan, staffing_plan_line, requisition, job_opening, job_posting | `V202612231000`–`V202612231059` | `2026-12-21-rec-p2-dev1.md` |
| Dev2 | `dev2/rec-candidates-pipeline` | BR-REC-020..032; NFR-REC-008/010; R-03, R-04, R-09 | candidate, candidate_file, application, stage_history, pipeline_template, pipeline_stage, screening (nếu cần migration) | `V202612231100`–`V202612231159` | `2026-12-21-rec-p2-dev2.md` |
| Dev3 | `dev3/rec-interview-offer` | BR-REC-033..047; P11 (REC_OFFER), P13; R-07, R-08 | interview, interview_panel, scorecard, assessment, offer | `V202612231200`–`V202612231259` | `2026-12-21-rec-p2-dev3.md` |
| Dev4 | `dev4/rec-hire-referral-privacy` | BR-REC-048..063; NFR-REC-004/005/009/011; P1–P5, P9, P10, P14–P16; R-05, R-06, R-10..R-13 | preboarding_item, hire_handoff, referral_program, referral, candidate_consent_ref, chi phí tuyển dụng, legal hold | `V202612231300`–`V202612231359` | `2026-12-21-rec-p2-dev4.md` |

Báo cáo tiến độ nằm trong `docs/00-project-management/status-reports/` trên nhánh của từng dev.

## Quy tắc chung để 4 nhánh merge được

- Mỗi dev chỉ ghi vào bảng của mình. Khi cần đổi trạng thái `rec.application` (Dev3: chuyển sang Offer; Dev4: Hired/HireCancelled), dùng một lớp nhỏ trong gói của mình ghi `application` + `stage_history`, đánh dấu `// REC-INTEGRATE: thay bằng API pipeline của Dev2`. Bước tích hợp sẽ gom về một chỗ.
- Mã quyền: chỉ thêm vào phần của mình trong `api/RecruitmentPermissions.java`, `internal/application/RecruitmentPermissionCatalogue.java` (method `planning()` / `candidates()` / `selection()` / `hiring()`), và `frontend/src/modules/recruitment/permissions.ts`.
- Gói Java: `vn.yourhrm.recruitment.internal.<area>` (Dev1 `plan`, `requisition`, `opening`; Dev2 `candidate`, `pipeline`; Dev3 `interview`, `offer`; Dev4 `hire`, `referral`, `privacy`, `cost`). Sự kiện và API công khai trong `vn.yourhrm.recruitment.api`, mỗi file một lớp.
- Frontend: `frontend/src/modules/recruitment/areas/{planning|candidates|selection|hiring}`, mỗi area tự có `routes.tsx`, `menu.ts`, i18n riêng.
- Test tích hợp: `backend/src/app/src/test/java/vn/yourhrm/recruitment/<area>/`. Dữ liệu của slice khác trong test: chèn trực tiếp bằng SQL admin.
- Build: `export JAVA_HOME=/u02/code/jdk25`.

## Thứ tự tích hợp dự kiến

Dev2 → Dev1 → Dev3 → Dev4 vào `rec/p2`, sau đó gom các điểm `REC-INTEGRATE` và chạy toàn bộ test.

## Theo dõi

Lịch kiểm tra trong phiên Claude Code: 01:11 và 06:11 hằng ngày. Mỗi lần: đọc báo cáo và `git log` của 4 nhánh. Dev nào dừng giữa chừng (hết limit, lỗi) thì chạy lại để làm tiếp từ mục "Việc tiếp theo" trong báo cáo của dev đó.
