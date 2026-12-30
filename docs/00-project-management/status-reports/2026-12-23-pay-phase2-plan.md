# Payroll Phase 2 (module 04): phân công 4 dev

Ngày: 2026-12-23. Nhánh nền: `pay/p2` = `ta/p2` (`6cbd147`, T&A P2 Dev1–4 đã merge, trên nền People P2 Dev2–4 + Core P2) + `core/p2` mới nhất (`1107932`, các vòng quyết định CORE-P2-03..37) + `ppl/p2` (`3229e8d`). Các commit merge: `d942225`, `56d111e`. Backend `compileJava compileTestJava` chạy qua.
Nguồn: BRD [04-payroll.md](../../01-requirements/brd/modules/04-payroll.md), phase theo [mvp-scope.md](../../01-requirements/brd/mvp-scope.md) §9.4 và §11, backlog [payroll-backlog.md](../../01-requirements/user-stories/payroll-backlog.md), skill `yhrm-payroll` + `yhrm-conventions`. DDL baseline `pay` đã đóng băng: thay đổi = migration `database/postgresql/migrations/pay/`.

Phạm vi P2:
- Trọn BR: BR-PAY-006, 011, 013, 021, 048, 049, 063, 064, 073, 079, 080, 090, 094, 111, 112, 114, 124; NFR-PAY-012, 013.
- Phần P2 của BR đã có P1: 029 (nhập dữ liệu đầu vào biến đổi qua API), 059 (ký số chứng từ thuế TNCN qua dịch vụ ký điện tử, truyền đi qua adapter), 070/077 (quy tắc điều kiện hưởng và tính theo tỷ lệ của Tết/tháng 13, R2-14), 086 (sự kiện People P2: RewardApproved, SecondmentChanged, AppraisalFinalised, AdvanceDeductionRequested, TrainingRefundRequested/Cancelled), 091 (khoản vay có lãi).
- Ngoài phạm vi: ứng dụng mobile (BR-PAY-101 phần mobile, IF-PAY-P-11), nộp trực tiếp T-VAN/I-VAN/host-to-host/API ERP (thuộc SaaS BR-SAAS-059..064; Payroll chỉ dựng interface adapter + adapter giả nếu cần), hồ sơ hưởng chế độ BHXH 01B-HSB.

People P2 Dev1 (`dev1/ppl-p2-assignment-org`: biệt phái `SecondmentChanged`) chưa merge vào nền: chỗ cần thì định nghĩa interface/record nhỏ phía Payroll, đánh dấu `// PAY-INTEGRATE: <việc>`. Các sự kiện People đã có trong `vn.yourhrm.people.api`: `RewardApproved`, `AppraisalFinalised`, `AdvanceDeductionRequested`, `ExpenseReimbursementApproved`, `TrainingRefundRequested`, `TrainingRefundCancelled`. Core có `ExchangeRates` (API) và `ESignService`.

## Phân công

| Dev | Nhánh | Phạm vi | Báo cáo tiến độ | Dải migration `pay/` |
|---|---|---|---|---|
| Dev1 | `dev1/pay-p2-config-costing` | Cấu hình, công thức, chi phí: BR-PAY-006 (IDE công thức: tô sáng cú pháp, chế độ thử một nhân viên/kỳ có giá trị trung gian, lịch sử phiên bản + so sánh khác biệt), 011 (template khởi tạo VN cho tenant mới), 013 (hợp đồng đa tiền tệ, quy đổi theo tỷ giá Core, lưu tỷ giá trên kết quả), 021 (phạm vi quy đổi net→gross cấu hình được theo thành phần), 124 (API ước tính chi phí lương gross↔net + chi phí NSDLĐ, IF-PAY-P-15, luôn bật), 029 phần API (đẩy dữ liệu đầu vào biến đổi qua API client SaaS), 114 (phân bổ chi phí theo thời gian/dự án/trung tâm chi phí vào GL) | `2026-12-23-pay-p2-dev1.md` | `V202701041000`–`V202701041059` |
| Dev2 | `dev2/pay-p2-runs-control` | Kỳ lương & kiểm soát: BR-PAY-073 (kỳ lương cho tập con / một người / mô phỏng không ghi sổ), 079 (kỳ lương đảo ngược), 080 (quy tắc chặn khóa kỳ cấu hình được), 070/077 phần P2 (quy tắc điều kiện hưởng và tính theo tỷ lệ Tết/tháng 13, kể cả phần tháng 13 theo tỷ lệ trong quyết toán nghỉ việc), NFR-PAY-012 (500 nhân viên < 30 phút thao tác, test hiệu năng), 013 (50 pháp nhân / 10k nhân viên mỗi pháp nhân: phân lô, chỉ mục, test tải) | `2026-12-23-pay-p2-dev2.md` | `V202701041100`–`V202701041159` |
| Dev3 | `dev3/pay-p2-insurance-pit` | Luật định BHXH & thuế: BR-PAY-048 (điều chỉnh BHXH hồi tố kèm lãi chậm đóng, theo LPS), 049 (theo dõi nợ BHXH theo pháp nhân/kỳ), 063 (thu nhập từ đơn vị cũ cùng tập đoàn cho quyết toán TNCN), 064 (tùy chọn tính lại thuế TNCN hồi tố theo kỳ phát sinh thay vì tháng chi trả), 059 phần P2 (ký số chứng từ khấu trừ thuế TNCN qua dịch vụ ký Core/SaaS, trạng thái phát hành, interface truyền cơ quan thuế + adapter giả) | `2026-12-23-pay-p2-dev3.md` | `V202701041200`–`V202701041259` |
| Dev4 | `dev4/pay-p2-payments-people` | Chi trả, khoản vay, sự kiện People: BR-PAY-090 (tạm ứng lương qua loại kỳ Advance, khấu trừ ở kỳ chính), 091 phần P2 (khoản vay có lãi, lịch trả theo dư nợ giảm dần), 094 (hoàn ứng chi phí qua lương, tiêu thụ `ExpenseReimbursementApproved`), 086 phần P2 (RewardApproved, AppraisalFinalised, AdvanceDeductionRequested, TrainingRefundRequested/Cancelled, SecondmentChanged qua `PAY-INTEGRATE`), 111 (chi trả chia tách nhiều tài khoản / tiền mặt), 112 (kiểm soát file thanh toán: hash, khóa, import trạng thái từ ngân hàng) | `2026-12-23-pay-p2-dev4.md` | `V202701041300`–`V202701041359` |

Báo cáo tiến độ nằm trong `docs/00-project-management/status-reports/` trên nhánh của từng dev, viết tiếng Việt, gồm: đã làm (BR, file, test), test đã chạy và kết quả, "Cần PM/BA chốt", "Việc tiếp theo".

## Quy tắc chung để 4 nhánh merge được

- Mỗi dev chỉ ghi vào bảng/gói của mình. Dev1: `pay.formula_version*`/`pay.formula_trial*`, `pay.starter_template*`, `pay.fx*`, `pay.net_scope*`, `pay.cost_estimate*`, `pay.input_api*`, `pay.cost_allocation*`. Dev2: `pay.run_scope*`, `pay.run_reversal*`, `pay.close_block*`, `pay.bonus_rule*`/`pay.bonus_eligibility*`. Dev3: `pay.si_retro*`, `pay.si_debt*`, `pay.prior_employer_income*`, `pay.pit_retro*`, `pay.pit_certificate_sign*`. Dev4: `pay.advance*`, `pay.loan_interest*`, `pay.expense_claim*`, `pay.people_event*`, `pay.split_payment*`/`pay.payment_method*`, `pay.bank_file_control*`/`pay.bank_status*`.
- Điểm chạm chung (vòng đời kỳ lương `run`, động cơ tính `calc`, `PayrollRunService`, gross-to-net): sửa tối thiểu, tách logic mới vào lớp riêng với hook rõ ràng; ghi trong báo cáo dòng nào đã chạm. Dev2 sở hữu các loại/phạm vi kỳ lương và trạng thái kỳ; Dev3 sở hữu bước BHXH/TNCN; Dev4 sở hữu khấu trừ và chi trả; Dev1 sở hữu công thức, tiền tệ và GL.
- Không làm thay đổi kết quả bộ golden hiện có (`golden`, `golden-retro`): tính năng mới mặc định tắt hoặc chỉ có hiệu lực khi được cấu hình.
- Chỗ cần phần của dev khác: định nghĩa interface nhỏ trong gói của mình, đánh dấu `// PAY-INTEGRATE: <dev, việc>`. Phê duyệt dùng workflow Core (đã có Core P2: tự phê duyệt, SLA, leo thang, SoD).
- Sự kiện: mỗi file một lớp trong `vn.yourhrm.payroll.api`, tên `payroll.<Event>`; payload không chứa số tiền lương cá nhân hay PII nhóm cao.
- Mã quyền: chỉ thêm phần của mình trong `PayrollPermissions.java`, `PayrollPermissionCatalogue.java` và `frontend/src/modules/payroll/permissions.ts`, đặt trong một khối có chú thích `// Dev<N> pay-p2`. Menu/i18n tương tự.
- Gói Java: `vn.yourhrm.payroll.internal.{application,domain,infra,web}/<vùng>`; vùng mới đặt tên riêng (`formula`, `template`, `fx`, `estimate`, `costalloc`, `runscope`, `reversal`, `closeblock`, `bonus`, `siretro`, `sidebt`, `pitretro`, `pitsign`, `advance`, `expense`, `peopleevents`, `payment`...).
- Frontend: `frontend/src/modules/payroll/areas/<area>` (hoặc theo cấu trúc hiện có), i18n VI/EN, vitest.
- Test tích hợp: `backend/src/app/src/test/java/vn/yourhrm/payroll/`; unit test trong `backend/src/modules/payroll/src/test`. Tiền là `BigDecimal`/numeric, làm tròn theo quy tắc trong `yhrm-conventions`.
- Migration: tên `V<yyyyMMddHHmm>__<mô_tả>.sql` trong dải của mình, có `SET statement_timeout`, RLS theo tenant, chạy `scripts/ci/lint-new-migrations.sh`.
- Build: `export JAVA_HOME=/u02/code/jdk25`.

## Thứ tự tích hợp dự kiến

Dev2 → Dev1 → Dev3 → Dev4 vào `pay/p2` (Dev2 đổi vòng đời/loại kỳ lương mà các dev khác dựa vào; Dev1 đổi công thức/tiền tệ dùng trong tính toán; Dev3 sửa bước BHXH/TNCN; Dev4 cuối vì khấu trừ và chi trả đọc kết quả của cả ba), sau đó gom các điểm `PAY-INTEGRATE`, chạy toàn bộ test kể cả golden.

## Theo dõi

Đọc báo cáo và `git log` của 4 nhánh. Dev nào dừng giữa chừng (hết limit, lỗi) thì chạy lại để làm tiếp từ mục "Việc tiếp theo" trong báo cáo của dev đó.
