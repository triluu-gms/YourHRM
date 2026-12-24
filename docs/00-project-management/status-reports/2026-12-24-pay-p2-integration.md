# Payroll Phase 2 – Báo cáo tích hợp `pay/p2`

Ngày: 2026-12-24 · Nhánh: `pay/p2` (worktree `pay-p2-base`) · Chưa push.

## 1. Merge 4 nhánh (thứ tự Dev2 → Dev1 → Dev3 → Dev4)

| Thứ tự | Nhánh | Commit merge | Xung đột |
|---|---|---|---|
| 1 | `dev2/pay-p2-runs-control` | 09fdb3fd | Không |
| 2 | `dev1/pay-p2-config-costing` | cae23367 | 7 file |
| 3 | `dev3/pay-p2-insurance-pit` | 469e27c3 | 7 file |
| 4 | `dev4/pay-p2-payments-people` | 9fb313bd | 8 file |

Mọi xung đột đều do hai nhánh cùng thêm vào một chỗ: `PayrollPermissions`, `PayrollPermissionCatalogue`, `permissions.ts`, `RunCalculator`, `RunChecks`, `RunApprovalService`, i18n menu, `index.ts` (route). Giữ phần thêm của cả hai bên; kiểm tra từng nhân viên trong `RunCalculator` chạy cả `FX_DEFAULT_POLICY`, `PIT_RETRO_ORIGIN_PARAMS_MISSING`, `BANK_ACCOUNTS_ABOVE_LIMIT`.

## 2. Quyết định PO/PM PAY-P2-30..41

Chi tiết: `2026-12-24-pay-p2-round2-decisions.md`; decision-log §18; commit 73e8789e.

## 3. Việc tích hợp

| Mục | Thay đổi |
|---|---|
| PAY-P2-10 – TNCN khi đảo ngược kỳ | `REVERSED` vào `PitStore.FROZEN`: kỳ gốc vẫn tính trong lũy kế tháng và tờ khai đã nộp. Kỳ đảo ngược có tháng thuế riêng (`Reversals.taxMonth`: tháng áp dụng, không sớm hơn tháng thuế kỳ gốc) và ghi các dòng `pit_withholding` âm (`ReversalStore.copyNegatedPit`); số dư lũy kế (YTD) ghi vào cùng tháng đó. |
| PAY-P2-33 – trả lại tháng đã đảo ngược | Kỳ REGULAR mới của cùng kỳ lương trình duyệt được: phiên bản kết quả công đã được kỳ REVERSED tiêu thụ (T&A đã LOCKED) **kế thừa close hold** đã khóa nó (`RunStore.versionsLockedByReversedRun`, `RunApprovalService.submit`), không xin hold mới. Trigger `payroll_run` (mọi phiên bản phải có hold ACTIVE khi SUBMITTED/APPROVED) giữ nguyên. |
| PAY-P2-35 | Ngoại lệ `RETRO_PAID_ON_REVERSED_ORIGIN` (WARN, nâng được BLOCK) trên kỳ REGULAR khi nhân viên có truy lĩnh đã trả với gốc là kỳ REVERSED cùng kỳ lương; nhãn VI/EN. |
| Quy tắc chặn đóng kỳ (BR-PAY-080) | Thêm 4 quy tắc đếm theo ngoại lệ kỳ lương: `FX_DEFAULT_POLICY` (gợi ý WARN), `PIT_RETRO_ORIGIN_PARAMS_MISSING` (WARN), `BANK_ACCOUNTS_ABOVE_LIMIT` (BLOCK), `RETRO_PAID_ON_REVERSED_ORIGIN` (WARN); mặc định vẫn OFF. Migration V202701041400 (mở rộng CHECK, NOT VALID) + V202701041401 (VALIDATE). Nhãn VI/EN màn quy tắc đóng kỳ. |
| PAY-P2-30 | `GlMapping` và cột `pay.gl_mapping.chart_of_accounts` mặc định `TT99` (V202701041400). |
| PAY-P2-40 | Bỏ `componentCode` khỏi `pay.advance_rules`; tạm ứng luôn chi qua `ADVANCE_PAY` (cờ khóa). |
| `AccessControlIT` | Tenant được provision mặc định `core.org_change_mode = PACKAGE_EXCEPT_RENAME` (Core P2): test đặt `DIRECT` trước khi dựng cây tổ chức. |
| Migration (squawk) | Tách `VALIDATE CONSTRAINT` khỏi V202701041250 (Dev3) sang V202701041251 và khỏi V202701041300 (Dev4) sang V202701041301; ghi lý do `squawk-ignore` cho chỉ mục không CONCURRENTLY (PAY-P2-16) và DROP CONSTRAINT mở rộng CHECK. |
| Ghi chú `PAY-INTEGRATE` | Đã xóa các ghi chú đã xử lý (PAY-P2-10, đăng ký close rule). |

## 4. Kết quả kiểm tra

Chạy trên `pay/p2` sau mọi thay đổi tích hợp (JDK 25, máy dùng chung tải cao):

| Kiểm tra | Kết quả |
|---|---|
| Backend `compileJava compileTestJava` | Đạt (chỉ warning cũ) |
| `:modules:payroll:test` (gồm GoldenRunnerTest, GoldenPackTest, YflGoldenTest) | 563/563, file golden không đổi |
| `:app:test` nhóm 1: `vn.yourhrm.payroll.*` (gồm GoldenPackVerificationIT, RunReversalIT mở rộng), ArchitectureTest, `people.BankAccountIT` | 106 lớp, 245/245 |
| `:app:test` nhóm 2: ModularityTest, AccessControlIT, `vn.yourhrm.migration.*`, ReorgPackageIT | 7 lớp, 36/36 |
| Squawk 2.75 (`scripts/ci/lint-new-migrations.sh 56d111e`) | 29 file, 0 lỗi |
| Frontend `tsc --noEmit`, `eslint src/modules/payroll` | Sạch |
| Vitest `src/modules/payroll` (`--maxWorkers=3`) | 25 file, 153/153 |

Chưa chạy toàn bộ `:app:test` của mọi module (chỉ các nhóm trên).

## 5. Còn tồn (không chặn)

- Core: seed quy tắc SoD hệ thống `PAY_PIT_ISSUE_SIGN` để tenant chỉnh mức trên màn SoD (PAY-P2-23).
- People: giới hạn 2 tài khoản lương khi nhập/duyệt (PAY-P2-25); Payroll đã chặn ở kỳ lương.
- T&A: nguồn giờ dự án ATT (IF-PAY-C-26) cho phân bổ chi phí (PAY-P2-07).
- Go-live: test tải 10.000 NV/pháp nhân, DBA review chỉ mục, squawk trong CI, adapter ký số thật (PAY-P2-16/21); `baseline.pay.cost_estimate` seed qua bước release (PAY-P2-04).
- Chờ pháp lý: PAY-P2-17, 21, 22, 24, 37 `[verify-legal]`; file mẫu ngân hàng (PAY-P2-29).
- Backlog: chi trả người nhận vãng lai qua file ngân hàng (PAY-P2-39).
- Đo tải test: chạy chung `AccessControlIT` với nhóm payroll bị hết heap test (768m) – chạy tách nhóm; cân nhắc tăng `maxHeapSize` của `:app:test`.
