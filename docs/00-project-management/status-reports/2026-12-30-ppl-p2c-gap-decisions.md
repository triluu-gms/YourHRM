# People P2C – PM/BA chốt 4 lỗ hổng nghiệp vụ (PPL-P2C-05..08)

Ngày: 2026-12-30 · Vai trò: PM/BA (người dùng ủy quyền quyết định nghiệp vụ) · Nguồn: [2026-12-29-p2c-dev2.md](2026-12-29-p2c-dev2.md) §2, mục "Lỗ hổng backend phát hiện khi làm FE", điểm 5–8. Người làm: Dev8 (People).

Mã quyết định: PPL-P2C-05..08 (số đuôi = số điểm trong báo cáo Dev2), ghi vào decision-log §20.

Căn cứ: BRD People ([02-people.md](../../01-requirements/brd/modules/02-people.md)) BR-PPL-050/051/052, BR-PPL-070, BR-PPL-090..094, BR-PPL-121, BR-PPL-130, C2; BLLĐ 2019 Điều 24–27 `[verify-legal]`; code hiện tại `AppraisalController`, `AppraisalCycleController`, `AppraisalConfigController`, `EssAppraisalController`, `AppraisalService`, `ProbationService`, `ProbationRules`, Core `SystemRoleService`.

Nguyên tắc chung: chọn phương án tối thiểu, an toàn. Không thêm quyền mới. Ghi đọc chỉ trả 404 khi đối tượng ngoài phạm vi (như hiện nay). Mọi thao tác ghi đều có audit Core như các thao tác khác của People.

## Tóm tắt

| Mã | Chủ đề | Quyết định ngắn | Đổi `SystemRoleService`? |
|---|---|---|---|
| PPL-P2C-05 | Quyền đọc đánh giá, KPI, mục tiêu | Đọc = **một trong** `hr.appraisal.view/update/review/calibrate`, theo phạm vi dữ liệu của quyền đang có; quản lý trực tiếp qua `review`; nhân viên chỉ qua `/me`, thêm `/me/kpis` và mục tiêu cấp trên của chu kỳ. | Không |
| PPL-P2C-06 | Đánh giá chéo (peer) | Quản lý trực tiếp hoặc HR chỉ định; peer là nhân viên đang làm việc, không phải chính người được đánh giá hay quản lý đánh giá; peer chỉ đọc bối cảnh tối thiểu của đúng phiếu được giao; ẩn danh với nhân viên; **không tính điểm**, chỉ để tham khảo. | Không |
| PPL-P2C-07 | Kết quả thử việc | Một màn hình trên hợp đồng; ĐẠT → hợp đồng tiếp theo (DRAFT, điền sẵn) hoặc tiếp tục; KHÔNG ĐẠT → quyết định + mở nghỉ việc lý do "không đạt thử việc"; **không gia hạn thử việc**; HR ghi nhận, người ký quyết định là người phê duyệt. | Không |
| PPL-P2C-08 | Mở lại mục tiêu khi đã có check-in | Cho phép đến hết giai đoạn MID_REVIEW; quản lý trực tiếp hoặc HR; bắt buộc lý do; mục tiêu đã có check-in **không sửa tại chỗ** mà bị thay thế (giữ lại cùng check-in, không tính điểm); audit. | Không |

---

## PPL-P2C-05 – Ai được đọc đánh giá, KPI và mục tiêu

**Hiện trạng.** `GET /appraisals/{id}`, `GET /kpis`, `GET /appraisal-cycles/{id}/goals` gắn `@RequiresPermission(hr.appraisal.review)`. Người dùng HR chỉ có `view` + `update` (vai trò tùy chỉnh của tenant) bị 403, dù `AppraisalService.detail` đã cho phép `view` hoặc `review`. `HR_ADMIN` hệ thống có mọi quyền `hr.*` nên không gặp lỗi; vai trò `LINE_MANAGER` chỉ có `hr.appraisal.review`; ESS dùng `hr.ess.*`.

**Quyết định.**

1. **Đọc phiếu đánh giá (HR/MSS)** – `GET /appraisals/{id}` và `GET /appraisal-cycles/{id}/appraisals`: được phép khi người dùng có **ít nhất một** trong `hr.appraisal.view`, `hr.appraisal.update`, `hr.appraisal.review`, `hr.appraisal.calibrate` **trên chính nhân viên đó** (phạm vi dữ liệu của quyền tương ứng, lấy hợp các phạm vi). Không có quyền nào trên nhân viên → 404. Không có quyền nào trong cả bốn → 403. Nội dung trả về như hiện nay (gồm tự đánh giá, đánh giá của quản lý, đánh giá chéo có tên người đánh giá, check-in).
2. **Thư viện KPI** – `GET /kpis`: một trong bốn quyền trên (danh mục cấu hình của tenant, không có dữ liệu cá nhân). Tạo/sửa KPI giữ `hr.appraisal.update`.
3. **Mục tiêu cấp công ty / đơn vị của chu kỳ** – `GET /appraisal-cycles/{id}/goals`: một trong bốn quyền trên. Đây là mục tiêu của tổ chức, không phải mục tiêu cá nhân, nên không lọc theo phạm vi nhân viên. Thêm/phân rã giữ `hr.appraisal.update`.
4. **Quản lý trực tiếp** (vai trò `LINE_MANAGER`, `hr.appraisal.review`, phạm vi suy ra = cấp dưới / đơn vị quản lý): đọc như mục 1–3 cho nhân viên trong phạm vi; không bao giờ mở phiếu của chính mình qua API quản lý (giữ lỗi `own-appraisal`). Quyền ghi giữ nguyên: mục tiêu, check-in, đánh giá của quản lý, chỉ định peer = `review`; hủy phiếu, thử việc = `update`; hiệu chỉnh = `calibrate`. Người chỉ có `view` không ghi được gì.
5. **Nhân viên** (ESS, phạm vi SELF): chỉ qua `/me/appraisals…` như hiện nay – đánh giá của quản lý và xếp loại chỉ hiện khi FINALISED, đánh giá chéo **không bao giờ** hiện. Bổ sung hai API đọc để tự đề xuất mục tiêu:
   - `GET /me/kpis` (`hr.ess.request`): chỉ KPI đang hoạt động, các trường mã, tên, mô tả, đơn vị, nhóm.
   - `GET /me/appraisals/{id}/cycle-goals` (`hr.ess.request`, phiếu của chính mình): mục tiêu COMPANY và ORG_UNIT của đơn vị nhân viên cùng các đơn vị cấp trên, để chọn `parentGoalId` khi phân rã.
6. Không thêm ghi log đọc riêng ngoài cơ chế hiện có của People.

**Lý do.** `view` theo danh mục quyền là "Xem kết quả đánh giá", nên người có `view` phải đọc được phiếu; `update` quản lý chu kỳ thì cần thấy phiếu để hủy hay xử lý thử việc. Mỗi quyền vẫn giữ phạm vi dữ liệu riêng nên không mở rộng ngoài phạm vi đã cấp. KPI và mục tiêu tổ chức không phải dữ liệu cá nhân.

**Việc cho Dev8.** `@RequiresPermission` chỉ nhận một quyền và không có `anyOf`: bỏ annotation ở 3 endpoint (controller vẫn `@Entitled("module.hr")`), kiểm tra trong service bằng trợ giúp mới `EmployeeAccess.canAny(Set<String>, employmentId, asOf)` (404 ngoài phạm vi) và kiểm tra "giữ ít nhất một quyền" qua `AuthorizationService` (403). Không sửa `shared/auth` trong vòng này. Danh sách phiếu của chu kỳ lọc theo hợp phạm vi của bốn quyền. Test: HR chỉ `view`+`update` mở được phiếu/KPI/mục tiêu; người ngoài phạm vi → 404; người không có quyền nào → 403; quản lý không mở phiếu của mình.

**`SystemRoleService`:** không đổi (`HR_ADMIN` đã có mọi `hr.appraisal.*`, `LINE_MANAGER` có `review`, ESS dùng `hr.ess.*`).

---

## PPL-P2C-06 – Đánh giá chéo (peer / 360)

**Hiện trạng.** Quản lý chỉ định peer (`POST /appraisals/{id}/peer-reviewers`, `review`) khi chu kỳ bật `peerReviewEnabled`; peer thấy danh sách việc (`GET /me/peer-reviews`) và ghi đánh giá, nhưng không đọc được mục tiêu/mẫu nên không làm được màn hình. Điểm cuối cùng chỉ dựa trên điểm của quản lý (peer không tính). Nhân viên không bao giờ thấy đánh giá chéo.

**Quyết định.**

1. **Ai là peer:** nhân viên có employment ACTIVE trong cùng tenant (mọi pháp nhân trong tenant), **không phải** chính người được đánh giá (mọi employment của cùng người), **không phải** người quản lý đánh giá của phiếu (`reviewer_employment_id`). Tối đa **10** peer mỗi phiếu. Chỉ khi chu kỳ bật `peerReviewEnabled`; không áp dụng cho phiếu thử việc.
2. **Ai chỉ định / gỡ:** quản lý trực tiếp (`hr.appraisal.review` trên nhân viên) hoặc HR (`hr.appraisal.update` trên nhân viên). Chỉ định được từ khi chu kỳ ở GOAL_SETTING đến hết MANAGER_REVIEW. Thêm API gỡ `DELETE /appraisals/{id}/peer-reviewers/{reviewId}` – chỉ khi phiếu peer chưa SUBMITTED (xóa bản nháp). Nhân viên không tự chọn peer ở P2. Gửi thông báo (notification centre) cho peer khi được chỉ định.
3. **Peer đọc gì** – API mới `GET /me/peer-reviews/{reviewId}` (`hr.ess.request`, chỉ khi người gọi là `reviewer_employment_id` của dòng PEER đó, ngược lại 404): họ tên, mã NV, chức danh, đơn vị của người được đánh giá; tên chu kỳ và hạn các giai đoạn; **mẫu đánh giá** (năng lực, thang điểm, trọng số); **danh sách mục tiêu đã duyệt** (loại, tiêu đề, mô tả, đơn vị, chỉ tiêu, trọng số) và bản đánh giá của chính peer. **Không** trả: check-in/giá trị thực tế, tự đánh giá, đánh giá của quản lý, đánh giá của peer khác, điểm, xếp loại, đề xuất, lương.
4. **Khi nào ghi được:** như hiện nay – đến trước CALIBRATION (khi phiếu chuyển CALIBRATION hoặc đóng, bản nháp chưa gửi bị bỏ qua). Peer chấm theo mục tiêu/năng lực và nhận xét; không có đề xuất PASS/FAIL.
5. **Ẩn danh và điểm:** ẩn danh với **nhân viên** (không bao giờ thấy nội dung hay tên peer). Quản lý trực tiếp và HR trong phạm vi (PPL-P2C-05) thấy đầy đủ kèm tên. Peer không thấy đánh giá của nhau. Đánh giá chéo **không tính vào điểm cuối cùng** và không vào `AppraisalFinalised`; màn hình quản lý và hiệu chỉnh hiển thị điểm trung bình peer (chỉ tham khảo) và số phiếu đã gửi / được mời.

**Lý do.** BR-PPL-092 coi 360/peer là tùy chọn; giữ điểm chính thức do quản lý chịu trách nhiệm (tránh tranh chấp khi dùng điểm cho thưởng/lương qua BR-PPL-093). Peer chỉ cần đủ bối cảnh để chấm – tối thiểu hóa dữ liệu cá nhân (NĐ 13/2023): kết quả thực hiện và nhận xét của người khác là dữ liệu P2 không cần cho peer.

**Việc cho Dev8.** Kiểm tra mới trong `addPeers` (không phải quản lý đánh giá, ≤ 10, không phải phiếu thử việc, giai đoạn), cho phép actor HR; endpoint gỡ peer; `GET /me/peer-reviews/{reviewId}` với DTO riêng (không dùng `Detail`); thông báo; điểm trung bình peer trong view quản lý/hiệu chỉnh. Test: peer đọc được phiếu được giao, 404 với phiếu khác; nhân viên không thấy peer; điểm cuối không đổi khi có peer.

**`SystemRoleService`:** không đổi (peer dùng `hr.ess.view`/`hr.ess.request` của ESS).

---

## PPL-P2C-07 – Kết quả thử việc

**Hiện trạng.** Hai đường ghi: `POST /contracts/{id}/probation-result` (`hr.contract.update`) và `POST /appraisals/{id}/probation-result` (`hr.appraisal.update`, kết quả = đề xuất của phiếu thử việc đã FINALISED). `ProbationService` đã: chặn ghi sau ngày cuối thử việc, ĐẠT theo **hợp đồng thử việc riêng** bắt buộc điều khoản hợp đồng tiếp theo (tạo DRAFT từ ngày hôm sau), ĐẠT theo **điều khoản thử việc trong HĐLĐ** thì hợp đồng tiếp tục (có thể kết thúc sớm), KHÔNG ĐẠT thì không có hợp đồng tiếp theo và phát `ProbationCompleted` để mở nghỉ việc; tạo quyết định PROBATION_RESULT. `ProbationRules` đã kiểm tra thời gian tối đa theo cấp, một lần cho một công việc, không thử việc với HĐ < 1 tháng, lương ≥ 85 %. Thiếu màn hình vì chưa rõ điều khoản hợp đồng tiếp theo lấy từ đâu.

**Quyết định (luồng cuối thử việc).**

1. **Cảnh báo:** giữ danh sách `probations-ending` và cảnh báo N ngày trước (BR-PPL-052) cho HR và quản lý trực tiếp.
2. **Đánh giá thử việc (khuyến nghị, không bắt buộc):** quản lý trực tiếp chấm phiếu thử việc và đề xuất ĐẠT/KHÔNG ĐẠT (BR-PPL-094); HR FINALISE. Đây là cách quản lý "đề xuất" kết quả (BR-PPL-121); quản lý không tự ghi kết quả.
3. **Một màn hình "Kết quả thử việc" trên hợp đồng**, người ghi là HR:
   - Có phiếu thử việc FINALISED → kết quả khóa theo đề xuất của phiếu, gọi `/appraisals/{id}/probation-result`. Muốn kết quả khác thì phải hủy phiếu (HR, có lý do) rồi ghi trực tiếp.
   - Có phiếu thử việc đang mở (chưa FINALISED, chưa hủy) → chặn ghi trực tiếp (409 `probation-appraisal-open`).
   - Không có phiếu → HR chọn ĐẠT/KHÔNG ĐẠT, gọi `/contracts/{id}/probation-result` (`hr.contract.update`).
4. **ĐẠT – hợp đồng thử việc riêng:** form điều khoản hợp đồng tiếp theo, **điền sẵn** theo thứ tự: (a) loại hợp đồng và thời hạn dự kiến đã ghi khi tuyển (bàn giao tuyển dụng IN-11 / điều khoản hợp đồng dự kiến lưu cùng hợp đồng thử việc, nếu có); (b) nếu không có, mặc định của tenant trong cài đặt hợp đồng (Dev8 thêm khóa `contract.after_probation.default_type`, mặc định `DEFINITE` 12 tháng); ngày bắt đầu = ngày sau ngày cuối thử việc; chức danh, pháp nhân, người ký, điều khoản Điều 21 (`LabourTerms`) sao từ hợp đồng thử việc; `probationDays` = trống (không thử việc lần hai). HR sửa được trước khi lưu; validation như tạo hợp đồng (HĐ xác định thời hạn ≤ 36 tháng, giấy phép lao động…). Hợp đồng tạo ở DRAFT và đi luồng ký thường. Lương: bản ghi lương hiện tại tiếp tục, 100 % từ ngày sau thử việc (`ProbationPaySync`); thay đổi mức lương phải qua quyết định/phụ lục riêng (BR-PPL-040).
5. **ĐẠT – điều khoản thử việc trong HĐLĐ:** không cần điều khoản mới; cho phép kết thúc sớm (`endsOn`).
6. **KHÔNG ĐẠT:** không có hợp đồng tiếp theo; quyết định PROBATION_RESULT; `ProbationCompleted(FAIL)` mở hồ sơ nghỉ việc lý do **"không đạt thử việc"** (BR-PPL-070), ngày chấm dứt = ngày sau ngày thông báo kết quả, muộn nhất ngày sau ngày cuối thử việc; không thời hạn báo trước, không trợ cấp thôi việc `[verify-legal]`.
7. **Thông báo kết quả cho người lao động** (Điều 27): sinh văn bản quyết định từ mẫu PROBATION_RESULT, gửi thông báo ESS + e-mail, lưu ngày thông báo = ngày kết quả. Ngày kết quả không được sau ngày cuối thử việc (giữ `probation-result-late`).
8. **Quá hạn chưa ghi:** nếu người lao động vẫn tiếp tục làm việc sau ngày cuối thử việc thì chỉ được ghi **ĐẠT muộn**, bắt buộc lý do (lưu trong quyết định và audit); **KHÔNG ĐẠT muộn bị chặn** – muốn chấm dứt phải dùng căn cứ chấm dứt thông thường `[verify-legal]`. Cảnh báo HR hằng ngày từ ngày cuối thử việc đến khi ghi.
9. **Gia hạn thử việc: không hỗ trợ.** Không kéo dài, không thử việc lần hai cho cùng công việc (Điều 25; giữ `probation-already-done`). Mỗi bên chấm dứt thử việc trước hạn (Điều 27 khoản 2) đi qua luồng nghỉ việc, không qua màn này. `[verify-legal]` cho trường hợp thỏa thuận kéo dài trong giới hạn tối đa – tạm thời không cho.
10. **Ai ghi, ai duyệt:** HR ghi (`hr.contract.update`, hoặc `hr.appraisal.update` qua phiếu). Không thêm workflow phê duyệt ở P2: người ký trên quyết định PROBATION_RESULT (người đại diện / người được ủy quyền) là người phê duyệt; quyết định theo dãy số của pháp nhân (BR-PPL-130). Người ghi không được ghi kết quả thử việc của chính mình.

**Lý do.** Code đã đúng phần lớn luật; chỉ thiếu nguồn điền sẵn và vài quy tắc biên. Không gia hạn là phương án an toàn nhất theo Điều 25 (một lần, thời gian tối đa). ĐẠT muộn bảo vệ người lao động đã tiếp tục làm việc; KHÔNG ĐẠT muộn sẽ là chấm dứt trái luật.

**Việc cho Dev8.** Endpoint `GET /contracts/{id}/probation-result/draft` trả điều khoản điền sẵn (mục 4) và trạng thái phiếu thử việc; kiểm tra phiếu đang mở; ĐẠT muộn có lý do; khóa cài đặt mặc định; chặn tự ghi cho chính mình; màn hình FE trên hợp đồng và trong danh sách thử việc sắp hết. Test: ĐẠT hợp đồng riêng tạo DRAFT đúng ngày; KHÔNG ĐẠT mở nghỉ việc; muộn ĐẠT cần lý do, muộn KHÔNG ĐẠT 422.

**`SystemRoleService`:** không đổi.

---

## PPL-P2C-08 – Mở lại mục tiêu khi đã có check-in

**Hiện trạng.** `saveGoals` chỉ cho sửa khi `goals_status` DRAFT/RETURNED và phiếu DRAFT; mục tiêu đã có check-in không bị xóa và chặn thay thế (`goals-have-checkins`). Không có API mở lại sau khi APPROVED.

**Quyết định.**

1. **Cho phép mở lại** mục tiêu cá nhân của một phiếu, API `POST /appraisals/{id}/goals/reopen` `{reason, version}`.
2. **Ai:** quản lý trực tiếp (`hr.appraisal.review` trên nhân viên, không phải phiếu của mình) hoặc HR (`hr.appraisal.update`). Nhân viên không tự mở lại; muốn đổi thì đề nghị quản lý ngoài hệ thống.
3. **Đến khi nào:** phiếu chu kỳ – khi chu kỳ đang ở GOAL_SETTING hoặc MID_REVIEW và phiếu chưa đóng; từ SELF_REVIEW trở đi bị chặn (409 `goals-reopen-closed`). Phiếu thử việc – khi đánh giá của quản lý chưa SUBMITTED và phiếu chưa FINALISED. Chỉ khi `goals_status` = APPROVED hoặc SUBMITTED (SUBMITTED: hủy workflow `hr.APPRAISAL_GOALS` đang chờ).
4. **Lý do bắt buộc** (không trống, ≤ 500 ký tự).
5. **Hiệu lực:** `goals_status` → RETURNED; sau đó sửa và gửi lại như luồng hiện có (quản lý đặt → duyệt ngay; nhân viên đề xuất → workflow). **Mục tiêu đã có check-in không sửa tại chỗ và không bị xóa:** khi lưu lại, mục tiêu có check-in được giữ nguyên nếu gửi lại không đổi (theo `id`); nếu bị bỏ hoặc đổi chỉ tiêu/trọng số/tiêu đề thì dòng cũ chuyển **SUPERSEDED** (giữ cùng toàn bộ check-in, chỉ đọc, không tính điểm, không cần trọng số) và tạo dòng mới. Mục tiêu chưa có check-in sửa/xóa như hiện nay. Tổng trọng số 100 % chỉ tính trên các mục tiêu đang hiệu lực.
6. **Audit và thông báo:** sự kiện audit `APPRAISAL_GOALS_REOPENED` (người làm, lý do, danh sách mục tiêu trước khi mở) và audit khi mục tiêu bị SUPERSEDED; thông báo cho nhân viên (và cho quản lý khi HR mở). Không giới hạn số lần, mỗi lần đều audit. Màn hình phiếu hiện mục tiêu SUPERSEDED trong phần "lịch sử" kèm check-in.
7. Mục tiêu cấp công ty/đơn vị của chu kỳ không thuộc quyết định này (giữ quy tắc hiện tại của HR).

**Lý do.** Mục tiêu thay đổi giữa kỳ là thực tế (đổi công việc, đổi ưu tiên); khóa cứng sẽ buộc HR hủy phiếu. Giữ dòng cũ cùng check-in bảo toàn bằng chứng tiến độ (cần khi có khiếu nại xếp loại), và chặn từ SELF_REVIEW để không đổi mục tiêu sau khi đã bắt đầu chấm.

**Việc cho Dev8.** Migration: `hr.kpi_goal` thêm `status` (`ACTIVE`/`SUPERSEDED`, mặc định ACTIVE), `superseded_at`, `superseded_by` (uuid), `superseded_reason` – theo quy ước PII (`pii:P0/P1`); `GoalItem` thêm `id` tùy chọn; chấm điểm, `submitGoals`, đánh giá chỉ dùng mục tiêu ACTIVE; endpoint reopen; hủy workflow đang chờ. Test: mở lại sau check-in giữ check-in trên dòng SUPERSEDED; chặn ở SELF_REVIEW; thiếu lý do 422; nhân viên không mở được.

**`SystemRoleService`:** không đổi.

---

## Điểm cần pháp lý xác nhận

- PPL-P2C-07 mục 6: không báo trước, không trợ cấp thôi việc khi không đạt thử việc (BLLĐ Điều 27).
- PPL-P2C-07 mục 8: ĐẠT muộn khi người lao động tiếp tục làm việc; chặn KHÔNG ĐẠT muộn.
- PPL-P2C-07 mục 9: có được thỏa thuận kéo dài thử việc trong giới hạn tối đa hay không (tạm thời: không).

Dev làm ngay theo phương án tạm; pháp chế ký trước go-live như TA-P2-02.
