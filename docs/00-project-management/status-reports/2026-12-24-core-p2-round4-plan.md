# Core Phase 2 — vòng 4: các điểm People nêu (CORE-P2-38..42)

Ngày: 2026-12-24. Nhánh nền: `core/p2-r4` (tách từ `core/p2` tại `9a88a80`; PR #13 giữ nguyên trên `core/p2`).
Nguồn: mục "Cần PM/BA chốt" của `2026-12-23-ppl-p2-integration.md` (nhánh `ppl/p2`), quyết định decision-log §17 CORE-P2-38..42.

## Phân công

| Dev | Nhánh | Phạm vi | Báo cáo | Dải migration |
|---|---|---|---|---|
| Dev A (Core) | `dev1/core-p2-r4` (từ `core/p2-r4`) | CORE-P2-39 API `core.api.OrgStructure`; CORE-P2-41 `core.api.UserDirectory` + REST tra cứu người dùng; CORE-P2-40 cập nhật gói khi nhận lại kết quả ánh xạ; CORE-P2-38 rà `Positions.checkAssignment` đủ cho People (lý do, mã lỗi, cảnh báo) | `2026-12-24-core-p2-r4-devA.md` | `core/V202612271000`–`V202612271059` |
| Dev B (People) | `dev2/ppl-p2-core-r4` (từ `ppl/p2`, merge `dev1/core-p2-r4` khi Dev A xong) | CORE-P2-38 People chuyển sang `checkAssignment`; CORE-P2-39 cài `OrgStructureLookup`, lọc cây con trong `AppraisalCycleService`; CORE-P2-41 bộ chọn người dùng trên MSS; CORE-P2-42 neo lưu trữ khi tuyển lại | `2026-12-24-ppl-p2-core-r4-devB.md` | `hr/` nếu cần, `V202612271100`–`V202612271159` |

Dev B bắt đầu sau Dev A, vì cần các API mới của Core.

## Quy tắc
- Không push, không merge vào `core/p2`, `core/p2-r4` hay `ppl/p2`; PM tích hợp.
- `ppl/p2` do phiên People quản lý: Dev B chỉ làm trên nhánh riêng, ghi rõ các file People đã đổi để phiên People review.
- Build: `export JAVA_HOME=/u02/code/jdk25`. Không chạy vitest cùng lúc với test backend (timeout).
