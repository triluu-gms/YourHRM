# Quét bảo mật trong CI (NFR-SAAS-009)

Workflow: `.github/workflows/security.yml`. Chạy trên mọi pull request, mỗi lần push lên `main`, hằng đêm (02:17 giờ VN, để bắt advisory mới cho code không đổi) và chạy tay.

## Các bước quét

| Job | Công cụ | Quét gì | Chặn merge khi |
|---|---|---|---|
| `dependency-review` (PR) | GitHub dependency review | Thư viện **mới thêm** trong PR | Có lỗ hổng mức high/critical, hoặc giấy phép AGPL/SSPL |
| `dependency-graph` (main) | `gradle/actions/dependency-submission` | Nộp cây phụ thuộc Gradle của `backend/` lên dependency graph (Dependabot alert, dependency review) | — |
| `osv-scan` | OSV-Scanner | Phiên bản đã resolve thật của mọi project Gradle (lockfile sinh tạm bằng `scripts/ci/gradle-lockfiles.init.gradle`, kể cả `infra/keycloak-extensions`) và `frontend/package-lock.json` | Có lỗ hổng chưa được chấp nhận trong `osv-scanner.toml` |
| `npm-audit` | `npm audit --omit=dev` | Thư viện runtime của frontend | Có lỗ hổng high/critical |
| `codeql` | CodeQL, bộ `security-extended` | SAST cho Java/Kotlin và JavaScript/TypeScript (bỏ thư mục test, build) | Có cảnh báo mới mức error (thiết lập trong branch protection → code scanning) |
| `secrets` | gitleaks | Toàn bộ lịch sử git | Có chuỗi giống secret ngoài allow-list `.gitleaks.toml` (chỉ gồm credential dev/test: `test-only-*`, `*_dev`) |
| `iac` | Trivy (config) | `infra/`: Dockerfile, compose, Kubernetes, Terraform | Chỉ báo cáo (SARIF) cho tới khi có manifest production; sau đó đổi `exit-code` thành `1` |

Kết quả SARIF (OSV, CodeQL, Trivy) nằm ở tab **Security → Code scanning** của repo.

## Thiết lập trên GitHub (DevOps, một lần)

1. Bật Dependency graph, Dependabot alerts, Code scanning (Advanced setup, vì workflow tự chạy CodeQL) và Secret scanning + push protection.
2. Branch protection của `main`: required checks `dependency-review`, `osv-scan`, `npm-audit`, `codeql (java-kotlin)`, `codeql (javascript-typescript)`, `secrets`; "Code scanning results" chặn mức error trở lên.
3. Dependabot version updates (tùy chọn): `.github/dependabot.yml` cho `gradle` (`/backend`), `npm` (`/frontend`), `github-actions` (`/`).

## Chạy trên máy

```bash
export JAVA_HOME=/u02/code/jdk25
scripts/ci/security-scan.sh   # lockfile Gradle + OSV-Scanner + npm audit (cần osv-scanner trên PATH)
```

Lockfile `gradle.lockfile` chỉ là đầu vào của quét, đã nằm trong `.gitignore`; script tự xóa sau khi quét.

## Xử lý phát hiện

| Mức | Hạn xử lý | Cách |
|---|---|---|
| Critical | 2 ngày làm việc (bản đang chạy production: hotfix) | Nâng phiên bản / thay thư viện; nếu không có bản sửa: biện pháp giảm thiểu + chấp nhận có thời hạn |
| High | 7 ngày | Như trên |
| Medium | 30 ngày | Gom vào đợt nâng cấp định kỳ |
| Low | Đợt nâng cấp tiếp theo | — |

Chấp nhận rủi ro (khi lỗ hổng không chạm tới YourHRM): thêm mục vào `osv-scanner.toml` với `id`, `ignoreUntil` (tối đa 90 ngày), `reason` (vì sao không áp dụng, ai chấp nhận, ticket). Hết hạn thì quét báo lại. Cảnh báo CodeQL sai: dismiss trên GitHub với lý do "false positive" kèm giải thích; không tắt query toàn cục.

Secret bị lộ: **coi như đã lộ** dù đã xóa commit. Thu hồi và tạo lại secret trong vault trước, rồi mới dọn lịch sử. Báo Security Officer; nếu là secret production thì đánh giá theo quy trình sự cố (BR-SAAS-084).

## Chưa có / cần quyết định

- Quét image container (Trivy image) và DAST (OWASP ZAP với môi trường staging) cần pipeline build image và môi trường staging (NFR-SAAS-006, hạ tầng production chưa có).
- Pentest định kỳ bởi bên thứ ba và mức chặn cụ thể cho từng loại phát hiện: Security Officer / PO chốt.
