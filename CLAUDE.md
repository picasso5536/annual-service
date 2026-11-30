# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

Internal annual-leave (연차) management system: Spring Boot 4.1 / Java 21 backend + React 18 / TypeScript / Vite frontend, PostgreSQL 16. The UI, docs, commit messages and test `@DisplayName`s are Korean (test method names are English). `C:\projects\AGENTS.md` (parent folder) also applies.

**Always reply to the user in Korean**: every answer, plan, report, question and summary, every time, even when the question, code or tool output is in English (user rule, 2026-11-10). Code, identifiers and this file stay in English.

## Sub-agents: split work by role (user rule, 2026-11-11)

When a request has several independent parts, split it into roles and run sub-agents (the Agent tool) in parallel instead of doing everything in the main session.
- Typical splits: one agent per file group when updating several docs; implementation, security review and test runs as separate agents for a feature; one agent per area for a code-vs-doc check.
- Project agents (`~/.claude/agents/`): `feature-dev` (implements on its own worktree branch, never merges), `security-reviewer` (finds H/M/L issues, edits nothing), `test-runner` (runs the non-Docker backend tests and the frontend build, reports only). `doc-writer` targets the old `developer-guide.md` / `topics/*.md`, which were deleted on 2026-11-30, so use `general-purpose` agents for docs.
- Give each agent a narrow brief: its goal, its files, the sources of truth (code first), and the rules that apply to it (no commits or merges unless asked, no Docker, no edits outside its files). Agents running at the same time must not edit the same file.
- The main session stays the lead: it splits the work, checks each agent's result against the code before accepting it, commits, and reports to the user. After assigning work, show the user a list of what is running, what is left and what is done.
- Do small tasks (a few tool calls, one known file) directly; an agent is not worth it there.

## Commands

Run from the repo root on Windows (use `./gradlew` on Unix).

```powershell
docker compose up -d postgres                 # local DB: localhost:5432, annual_leave / leave / leave1234
.\gradlew.bat :backend:bootRun                 # API on 8080; bootRun forces --spring.profiles.active=local
.\gradlew.bat :backend:test                    # all backend tests (Testcontainers ones need Docker)
.\gradlew.bat :backend:test --tests "*LeaveRequestServiceSickLeaveTest*"   # one class
.\gradlew.bat :backend:bootJar                 # runs `npm run build` and bundles frontend/dist into the jar
cd frontend; npm ci; npm run dev               # Vite on 5173, proxies /api → 8080
cd frontend; npm run build                     # `tsc && vite build`; this is the frontend type check
```

- **Don't run Testcontainers tests** (`*IntegrationTest`, `*MigrationTest`): the machine is short on memory (user rule, 2026-10-26). Gradle's `--tests` cannot exclude, so pass an init script that does, kept outside the repo (e.g. in the scratchpad):
  ```groovy
  // no-docker-tests.gradle → .\gradlew.bat -I <path>\no-docker-tests.gradle :backend:test
  allprojects { tasks.withType(Test).configureEach { filter {
    excludeTestsMatching "*IntegrationTest"; excludeTestsMatching "*MigrationTest"; failOnNoMatchingTests = false } } }
  ```
  Use it with `--tests` patterns too: `*AutoApproval*` also matches `AutoApprovalConcurrencyIntegrationTest`.
  - Exception (2026-11-09): before a merge into main, run the integration tests once too (plain `.\gradlew.bat :backend:test`, or `--tests "*IntegrationTest" --tests "*MigrationTest"`). They share one container (`common/SharedPostgres`). Docker needs the user's OK, so ask in one line first.
- There is no frontend test runner and no linter (the unused ESLint and `npm run lint` were removed on 2026-11-04).
- If the repo path contains non-ASCII (e.g. Korean) characters, Gradle test workers fail with `ClassNotFoundException`. Run tests through an ASCII junction (see README).
- Release (air-gapped install only, 2026-11-16, `docs/decisions/2026-11-16-single-release-bundle.md`): with Docker Desktop on and `frontend/node_modules` present, `.\scripts\package-deploy.ps1` builds the jar (`bootJar` → `backend\app.jar`) and the three images itself and writes one `annual-leave-release.tar` (default: Desktop): `annual-leave/` with `images.tar`, `docker-compose.prod.yml`, `install.sh`, `setup.sh`, `install-common.sh` (no jar, Dockerfiles or DEPLOY.md). The script writes the tar itself (`Write-ReleaseTar`: folders 755, files 644, owner 0:0) and refuses to finish if a re-read shows group/other write; Windows `tar.exe -cf` wrote 777/666 and its mtree option breaks above 2GB (2026-11-20 review M3). On the server: `tar --no-same-owner --no-same-permissions -xf` it in `/home/annual-leave` (`install.sh`/`setup.sh` stop if the install folder, scripts, compose, `images.tar`, `.env` or `secrets/`, or the folder directly above the install folder, are not root-owned or are group/other-writable, `check_install_perms`), then in `annual-leave/` run `install.sh` once per server (loads and deletes `images.tar`, prepares secrets, backup folder and `.env`; never installs Docker or overwrites `.env`), edit `.env`, then `setup.sh`, also for every update (loads `images.tar` if present, creates the DB (on an empty volume it first stops and removes any container attached to it, e.g. a `leave-postgres` started by an early `up -d`), converts values to `ENC`, asks for mail/holiday values, starts; never builds). Compose uses fixed images `annual-leave-backend`/`annual-leave-web:latest` with `pull_policy: never`. Steps: developer doc chapter 3; `docs/operations/DEPLOY.md` follows the same order for operators (2026-11-16).
- **Default profile is `prod`** (`application.yml`). Running the jar directly without `SPRING_PROFILES_ACTIVE=local` uses the prod config. `bootJar` leaves `application-local.yml` (plain dev DB account, localhost license key) out of the jar (2026-11-12), so a jar never runs the local profile on its own; the dev compose `full` backend bind-mounts that file.
  - Local secrets (holiday API key, SMTP, master key `app.crypto.key`) live in the gitignored `backend/application-secret.yml`, in plain text (`ENC(…)` values also work there). Without the master key the app does not start.
  - The first admin login on a fresh DB is `admin` / `admin1234!` (from `V1__baseline.sql`). The first login must change both the ID and the password before anything else works (2026-11-12), so an existing local DB keeps whatever ID was chosen then.
- `testenv/` is the test environment for functional testing and vulnerability scans: the release jar with the `prod` profile behind Caddy at http://localhost:8088 (plain HTTP like DEPLOY.md mode B, so `SESSION_COOKIE_SECURE=false`), plus mailpit (http://localhost:8025) that catches all mail. It is a separate compose project (`annual-leave-test`) that never touches the dev DB, 8080 or 5173. `.\testenv\setup.ps1` builds and starts it (`-Reset` starts over with an empty DB like a first install: `admin` first login, departments/positions by hand, users by Excel; `-Reset -Seed` loads the fake test data with admin `sysop`, 2026-11-24); accounts are listed in `testenv/README.md`.
  - Rebuild it whenever main's app code changes, after dumping its DB first: `docker exec annual-leave-test-postgres-1 pg_dump -U leave -d annual_leave -Fc -f /tmp/testenv.dump` then `docker cp annual-leave-test-postgres-1:/tmp/testenv.dump <scratchpad>\testenv-<when>.dump` (PowerShell 5.1 `>` corrupts binary output; Git Bash `>` is fine) (restore with `pg_restore --clean --if-exists --no-owner --single-transaction` while the backend container is stopped). Never delete or change `testenv/secrets/data_key` or `testenv/secrets/master_key` (same value; `setup.ps1` copies the old name once).
  - OWASP ZAP scans run against it. The ZAP context includes `http://localhost:8088.*` and excludes logout, idle-logout, login, `/api/realtime`, backup restore, password change and backup create (`.*/api/backups`). Before Active Scan, log in once through Manual Explore, close that browser window (the 10-minute idle logout would end the scan's session), and Set Active the single fresh session in HTTP Sessions. A scan writes data (edits employees, adds audit rows, mails to mailpit), so dump before and restore after. Findings and what was left as is: `docs/decisions/2026-11-03-zap-active-scan.md`.
- To run a second backend next to the user's 8080 for verification, use `SERVER_PORT=18080` and set `CORS_ORIGINS` to include the extra Vite origin.
- Vite listens on all interfaces (`server.host: true`) so phones on the LAN can test. The proxy rewrites `Origin` to localhost. Verification copies of `vite.config.ts` should set `host: false`.
- Shell edits can leave the user's long-running Vite (5173) on stale code. This happens with `sed -i`, `mv`, or several quick edits to one file. Re-save the file afterwards, then check what is actually served with `curl http://localhost:5173/src/...`.
- Worktrees (`.claude/worktrees/`) usually link `frontend/node_modules` to main's as a junction. Before `git worktree remove`, drop the junction alone with `cmd /c rmdir <worktree>\frontend\node_modules`, so main's `node_modules` is not deleted with it; stop Gradle first (`gradlew --stop`). If removal fails with "Filename too long", delete with `cmd /c rmdir /s /q "\\?\<absolute path>"`, then `git worktree prune`.
  - To build testenv from a worktree, copy main's `testenv/secrets/` into it first. Otherwise `setup.ps1` creates new secrets and the backend cannot reach the existing DB.

## Architecture

### Backend (`backend/src/main/java/com/company/leave/`, packaged by domain)

**Request/response conventions**
- Every endpoint returns `common/dto/ApiResponse` (`{success, data, error}`).
- Failures throw `BusinessException(ErrorCode, message?)`. `GlobalExceptionHandler` maps them to the HTTP status in `ErrorCode`.
- The frontend shows `error.message` to users, so messages are user-facing Korean sentences.
  - Bean Validation failures answer the generic "입력값이 올바르지 않습니다." (per-field texts go only in `details`, which the frontend doesn't show), except `@SingleLine`, whose sentence becomes the message.
- Single-line text fields in request DTOs (names, phone, titles, codes) carry `common/validation/SingleLine(label = "…")`, which rejects control characters (`Character.isISOControl`). A `\r` in an employee name once broke every report Excel (ZAP Z1). Multi-line fields (reasons, content, mail body) don't get it.
- Collection query params can contain `null` (`?statuses=,`). Pass them through `common/web/RequestParams.withoutNulls`/`withoutNullsSet` before `IN` conditions or `EnumSet.copyOf`. An empty result means "no filter".
- List search keywords all go through `common/search/SearchKeywords.tokens`, which rejects more than 100 chars or 10 distinct words (400). Each word adds conditions; 300 words took 30 s and 1000 overflowed the stack (2026-11-10, L6). Server search boxes have `maxLength={100}`.
- Malformed query strings (Tomcat `InvalidParameterException`, e.g. `?=abc`) are mapped to 400 `INVALID_INPUT` in `GlobalExceptionHandler.handleBadRequest`. New request-format exceptions belong in that list, not the 500 fallback. `java.time.DateTimeException` (date overflow such as `plusYears` on year +999999995) has its own handler: 400 `INVALID_INPUT` plus one warn line, no stack (2026-11-20 review L1).

**Security**
- Server sessions are stored in the DB via Spring Session JDBC (`spring_session` tables), not JWT.
- The CSRF cookie is `XSRF-TOKEN` (`SecurityConfig.xsrfCookieRepository`). It is `SameSite=Lax` like the `SESSION` cookie, and deliberately not HttpOnly because axios reads it into `X-XSRF-TOKEN`.
- `/actuator/health` is public (container health check); `/actuator/info` (app name, description, build time) is SYSTEM_ADMIN only (`SecurityConfig.ACTUATOR_INFO_PATHS`); the `/actuator` link list is off (`management.endpoints.web.discovery.enabled: false`). Prod container logs are capped at 10MB × 3 per container (`x-logging` in `docker-compose.prod.yml`).
  - Prod compose splits networks (2026-11-20 review L8): web on `front`, backend on `front` + `back`, postgres on `back` (`internal: true`, no way out). backend and web have `cap_drop: [ALL]` (web adds back `NET_BIND_SERVICE`); postgres keeps its caps (its entrypoint starts as root). No `read_only`. testenv has the same layout but `back` is not internal (it publishes 127.0.0.1:15432). New containers join `back` only if they need the DB.
  - `backend/Dockerfile` (and `Dockerfile.source`) checks the PGDG apt signing key fingerprint (`PGDG_KEY_FINGERPRINT`) and stops the image build if it differs (2026-11-20 review L10). If PGDG rotates its key, `package-deploy.ps1` stops with "PGDG 서명 키 지문이 예상과 다릅니다"; verify the new key and update that ARG.
- Security headers come from `SecurityConfig`. The CSP string is `CONTENT_SECURITY_POLICY`, which includes `form-action 'self'`, and `SecurityConfigHeadersTest` asserts it. `style-src 'unsafe-inline'` stays for Radix inline styles.
- Authorization uses `@PreAuthorize` per controller or method. Roles: `SYSTEM_ADMIN`, `HR_ADMIN`, `TEAM_LEAD`, `EMPLOYEE`.
  - Roles are rows in `role_assignments` (employee | department | role, V20, renamed from `employee_department_roles` in V36; entity `employee/domain/RoleAssignment`, owned by `Employee.roleAssignments`). No row = `EMPLOYEE`. One person can hold several (e.g. HR_ADMIN + TEAM_LEAD). `TEAM_LEAD` rows are per department (one per department, DB exclusion constraint; giving a led department to someone else replaces the old lead only when the request has `replaceLeads`, which the UI sends after a confirm); `HR_ADMIN`/`SYSTEM_ADMIN` rows always sit on the top department, and an HR admin who leads no department also *belongs* to the top department (`EmployeeService.memberDepartments`, `TeamLeadAssigner.moveHrToTop`; 2026-10-26). There is no `employees.role` or `departments.lead_id` any more (`Department.getLead()` reads the TEAM_LEAD row). Rules: `docs/decisions/2026-10-23-department-role-mapping.md`.
  - Permission checks use the highest held role (`Employee.getRole()`). Higher roles include lower ones: `SYSTEM_ADMIN > HR_ADMIN > TEAM_LEAD > EMPLOYEE` (`RoleHierarchy` bean, `Role.includes`, `Employee.hasRole`; `UserPrincipal` expands the reachable authorities). "Is this person a department lead" is `Employee.isTeamLead()`/`holds`, not `hasRole(TEAM_LEAD)`. Frontend checks go through `roleIncludes` in `types/index.ts`.
  - An HR admin editing themselves cannot remove HR_ADMIN (`SELF_ROLE_CHANGE_NOT_ALLOWED`) but may grant/remove TEAM_LEAD and change led departments, also through the department lead dialog. System-admin accounts (`system_account` or SYSTEM_ADMIN holders) can be updated or sent a reset mail only by SYSTEM_ADMIN (403 `SYSTEM_ACCOUNT_EDIT_FORBIDDEN`); the user list hides their edit button for others (2026-11-23).
  - A team lead belongs to every department they lead (`Employee.getMemberDepartments()`, display `getTeamNames()` = "1팀, 2팀"); `employees.department_id` is the primary one (closest to the top). Filter by membership with `belongsToAny` / `EmployeeRepository.findIdsByDepartmentIdIn`, not `getDepartmentId()`.
  - `SYSTEM_ADMIN` belongs only to the system account (`system_account`; its ID is `admin` until the first login changes it, so check the flag, never the ID). For leave approval it acts like HR.
  - The admin can take leave like an employee, but is excluded from report Excel, the report 회사 현황 tab (headcount, today's leave and usage-rate cards, graphs, per-employee usage; `DashboardService` filters `isSystemAccount`), the user Excel export and license counts.
- Use `SecurityUtils.currentEmployeeId()` in controllers.
- Personal-data columns (19: employee email/name/phone, leave/award/absence reasons, calendar title/content, notification title/message, audit actor_name/detail, promotion email) are AES-256-GCM encrypted via `@Convert(converter = EncryptedStringConverter.class)` (`common/crypto/`, V33/V34; absence reasons V38); employee hire/resigned dates too via `EncryptedLocalDateConverter` (V35, columns are TEXT); sessions too (`SessionEncryptionConfig`).
  - The key is the master key `app.crypto.key` (64 hex chars, read only through `MasterKey`): testenv/prod read Docker secret `master_key`, falling back to `MASTER_KEY`, then the old name `data_key`/`DATA_KEY` (renamed 2026-11-12; `install.sh`/`setup.sh`/`testenv/setup.ps1` copy `data_key` to `master_key` and never touch `data_key`). Never change it; old data, backups and `ENC` settings need it. Never change the HMAC labels in `DataKeys`/`ConfigCipher`.
- Production settings are encrypted as `ENC(v1:…)` (2026-11-12): DB name/user/password, `MAIL_USERNAME`, `MAIL_FROM`, mail password, holiday API key (DB host/port stay plain). `ConfigDecryptingEnvironmentPostProcessor` (registered in `META-INF/spring.factories`) decrypts every `ENC(` value from any property source at startup with a key derived from the master key (label `annual-leave/config-encryption/v1`, separate from the field keys); anything else is used as plain text, so local `application-secret.yml` stays plain. A bad or undecryptable `ENC` stops startup, naming only the setting.
  - The tool is in the jar: `java -Dloader.main=com.company.leave.common.crypto.ConfigCipherTool -cp app.jar org.springframework.boot.loader.launch.PropertiesLauncher encrypt|decrypt [--key-file f]`, value on stdin only. On the server `setup.sh encrypt-config|decrypt-config|init-db` runs it through the backend image.
  - The prod postgres container gets no `POSTGRES_*` values (it can't decrypt them and uses them only on an empty volume); `setup.sh` creates the DB once from temporary plain files and then keeps only `ENC`. `application-prod.yml` builds the JDBC URL from `DB_HOST`/`DB_PORT`/`DB_NAME`. Rules: `docs/decisions/2026-11-12-config-encryption.md`.
  - Never filter or sort those columns in SQL/JPQL (ciphertext differs every time). Find by email through `email_hash` (`EmployeeRepositoryImpl.findByEmail`); text search loads `findAllTexts()` and matches in Java. Leave reason and audit detail are not searchable.
  - Native SQL/JdbcTemplate bypasses the converter. Rules: `docs/decisions/2026-10-29-personal-data-encryption.md`.
- Session lifetime is one value, `SESSION_TIMEOUT` (`spring.session.timeout`, default `10m`), sent to the frontend as `MeResponse.idleTimeoutSeconds`.
  - Prod sets it in `.env` (`docker-compose.prod.yml` passes `${SESSION_TIMEOUT:-10m}`; 2026-11-16). Only `^[1-9][0-9]*[mh]$` is accepted (a bare number would be read as seconds): `setup.sh` (`install-common.sh` `check_session_timeout`) and the app (`config/SessionTimeoutSettingCheck`, registered in `META-INF/spring.factories`) stop on anything else, without printing the value.
  - `lib/useIdleLogout.ts` counts only human input (not polling or SSE) and calls `POST /api/auth/idle-logout`, which ends just this browser's session. The normal logout ends all of the user's sessions.
  - There is no "remember me". The login screen only remembers the ID in `localStorage`.
- Login throttling is per IP in memory (`auth/LoginAttemptService`).
  - `tryAcquire` counts the attempt *before* the password check, so concurrent requests cannot exceed the limit (5). Each failure message shows the IP's count, e.g. "(2 / 5)". A successful login removes only that ID's count.
  - While an IP is blocked, only the first request is audited; the rest never touch the DB.
- `AuthService.login` and `PasswordResetService.requestReset` are deliberately **not** `@Transactional`. Holding a connection across BCrypt while the audit write (`REQUIRES_NEW`) waited for a second one starved the pool (security review M1). Keep DB work there in short `TransactionTemplate` blocks.
- A self-service reset request (`PasswordResetService.requestReset`) for an account still in `password_change_required` sends a guide mail (`AccountMailEvents.FirstPasswordGuide`, no token: log in with the emailed temporary password first). The admin reset (`issue`) always sends a link. The screen answer is the same either way.
- Filters, aspects and interceptors that branch on the URL use `common/web/RequestPaths.of(request)` (decoded, `;` stripped), never `getRequestURI()`. Before this, `/%61pi/...` skipped `AccountStateFilter` (security review H1).
  - The order of our pre-session filters is fixed in `common/web/FilterOrders` (2026-11-16): `EncodedPathRejectFilter` (MIN) → `LicenseEnforcementFilter` (+1) → `MaintenanceFilter` (+2) → `RequestBodyLimitFilter` (+3), all before Spring Session (MIN+50) and the security chain. New filters there get a constant in that class.
  - `security/EncodedPathRejectFilter` returns 400 for percent-encoded letters, digits and `-._~` in the path.
- `common/web/RequestBodyLimitFilter` caps non-multipart request bodies at 1MB (413 `REQUEST_TOO_LARGE`), chunked bodies included.
  - Multipart (only the employee Excel import) keeps the `spring.servlet.multipart` limits of 5MB per file and 8MB per request. `file-size-threshold` is also 5MB, so an accepted upload (it holds names, emails and phone numbers) stays in memory and never becomes a temp file. Because DispatcherServlet parses multipart before `@PreAuthorize` runs, `SecurityConfig` also requires HR_ADMIN for `POST /api/employees/import` (and sub-paths) at URL level, so other roles get 403 before the body is read (2026-11-20 review M2).
  - Production Caddy caps every request body at 10MB.
  - These limits apply to uploads only, never to downloads such as report Excel or backups.
- New-password rules live in `auth/password/PasswordPolicy` and are mirrored in `frontend/src/features/auth/passwordSchema.ts`. Change both together.
- First login of the initial admin (2026-11-12): "must change the login ID" is not a column; it is `system_account` AND the ID still `admin` (case and spaces ignored, `Employee.isLoginIdChangeRequired`, `MeResponse.loginIdChangeRequired`). `AccountStateFilter` then answers 403 `INITIAL_ACCOUNT_CHANGE_REQUIRED` to everything except login, csrf, me, logout, idle-logout, the three password-reset paths, `GET /api/license` (`ALLOWED_BEFORE_INITIAL_ACCOUNT_CHANGE`) and `POST /api/auth/initial-account` (`auth/InitialAccountService`: current password, new ID (must not contain `admin`, case-insensitive; no `@` so the account never gets mail; unused), new password by `PasswordPolicy`, must not contain `admin` (this change only) and different from the current one; ends all sessions; writes its own audit row "초기 계정 설정" with the old ID and the new ID masked to its first two characters + `***`, never a password). The frontend shows a 새 아이디 field in the forced password dialog only in this case. Rules: `docs/decisions/2026-11-12-initial-admin-account.md`.
- `license/LicenseEnforcementFilter` blocks every API except license status when there is no valid signed license key. Format, signature and host are checked once at startup; expiry is re-evaluated on every check (Seoul date, valid through `expiresAt`), so a license expiring while running blocks immediately.
  - `application-local.yml` carries a localhost dev key.
  - Deployment is internal only, so release jars are plain `bootJar` builds (`docs/operations/LICENSING.md` covers license keys). The ProGuard build was removed on 2026-11-16.

**Audit log**
- `audit/AuditAspect` records every POST/PUT/PATCH/DELETE under `/api/**`, plus file downloads by GET: backup download (`.../download`) and any GET ending in `/export` (none today; the Excel exports are POST since 2026-10-30).
  - It skips `/api/auth/**` (`AuthService` writes login rows itself, with its own masking and block rules) and backup restore (`RestoreService` writes the row after the restore, since the restore rewinds the audit table too).
  - Scheduled jobs are not requests: `JobRunRecorder.run` writes one `job_run` / `jobs` row as `SYSTEM` per automatic run. `runManual` (the admin "run now" buttons) writes none, because that request is already audited.
- A service row can replace the request row: after saving its own row (after commit, and only if `AuditService.record` returned true) the service calls `AuditRequestLine.replacedByService()`, and `AuditAspect` then skips that request's success row. Used by force cancel (leave, confirmed absence) and self approval (leave, absence, award), so each writes one row. A failed request still gets its failure row.
- A failed request's audit row ends with " · reason": the `BusinessException` message only; any other exception records just its class name, the raw message (SQL, table, constraint names) stays in the server log (2026-11-20 review L4).
- `AuditLabels` maps actions and entities to the Korean labels shown in the event-log screen. Add labels when you add endpoints.
- `AuditDescriptions` turns each endpoint (method + path pattern) into the Korean "상세" text, e.g. "사용자 정보 수정", instead of the raw URL. Add a line there too for new endpoints.
- Event-log queries always carry a period (`audit/AuditLogPeriod`, 2026-11-23): `GET /api/audit-logs?from&to` (Seoul dates, inclusive; default last 6 months; at most 1 year, `from ≥ to − 1 year + 1 day`; years 1900~9999; else 400 `INVALID_INPUT`), and the total count is taken inside it too, so the yearly partitioning of `audit_logs` reads only the touched years. `GET /api/audit-logs/years` lists years from the oldest record to this year for the screen's year picker. Rules: `docs/decisions/2026-11-23-audit-log-period-and-partitioning.md`.
- `audit_logs` is partitioned by Seoul year (V39, 2026-11-23): `PARTITION BY RANGE (created_at)`, partitions `audit_logs_y2026` = `['2026-01-01 00:00:00+09', '2027-01-01 00:00:00+09')`, PK `(id, created_at)`, `id` is `GENERATED ALWAYS AS IDENTITY` (an INSERT with an id is rejected; use `OVERRIDING SYSTEM VALUE` only in migrations), `idx_audit_created` on the parent, no DEFAULT partition, so a row in a year without a partition is not saved. `audit/AuditLogPartitions` creates this and next year's partitions (int year only) at startup, daily at 00:20 and right after a restore. The entity keeps a single `@Id`; `ddl-auto: validate` accepts the partitioned parent.

**Leave domain (`leave/`)**
- `LeaveRequestService` is the core: apply, approve, reject, cancel, HR force-register, blackout handling.
- `plan(...)` is the single validation path. Both the preview (`GET /leave-requests/eligibility`) and the real submit go through it. Change rules there so the preview and submit stay identical.
  - Date range (`validateDateRange`, first in `plan`): employees start from today (sick leave too; past dates are HR force-register). The start must not be before the hire date, for force-register too (2026-11-10). The upper bound is the end of the next leave period (only the current period for deducting types when the policy's next-period reservation is off; force-register always gets the next period). Hire dates themselves are accepted only up to today (`EmployeeService.requireHireDateNotFuture`, create, update and Excel import).
  - Same-day overlap rules (2026-10-23): cancel-requested leave blocks everything; half days AM+PM allowed, AM+AM / PM+PM blocked; half + hourly allowed when the hourly time window does not overlap the half-day window; hourly windows must not overlap; total ≤ 1 day.
  - Max consecutive days (policy `maxConsecutiveDays`, 0 = off): `validateConsecutive` merges the request with the employee's adjacent pending/approved/cancel-requested leave via `leave/ConsecutiveUse`. Adjacency is by workday (weekends and holidays bridge but don't count); only DEDUCT types count (half 0.5, hourly hours ÷ 8); 경조사·병가·공가 bridge without counting. HR force-register is exempt, and approval does not re-check (2026-10-27).
  - Sick leave (EXHAUST_FIRST) needs remaining annual leave < 1 day and no pending annual request (`requireAnnualExhausted`), but no longer forfeits the remainder (2026-10-27). A sick-leave span must end before the next period start (`requireWithinOnePeriod`, in `plan` and again on approval; 2026-11-12, Fable review M4): the new-period dates are applied as annual leave. `forfeited_days` and `restoreForfeit` remain only to undo old records on cancel. On the period's first day before the grant job runs, the check uses the expected entitlement (`awaitingGrant`, Fable review L11).
  - Leave requests keep the period fixed at submit time (`appliedYear`, `next_period_deducted_days`); changing the grant basis, the fiscal start or a hire date never recalculates them. The policy tab and the user edit dialog warn (not block) before such a save: `GET /api/leave-requests/future-count[?employeeId=]` (HR_ADMIN+, `leave/FutureLeaveCountService`) counts PENDING/APPROVED/CANCEL_REQUESTED requests that have not ended (end date today or later, Seoul; ongoing leave included, the screen says "끝나지 않은 휴가(진행 중 포함)"); the hire-date warning is skipped under the fiscal-year basis (Fable review L10).
  - Hourly leave stores `start_time`/`end_time` (V21). Times come from `leave/domain/LeaveTimes`: an hourly window is start + hours (no lunch handling, must not cross midnight), and half days split only at noon (AM = before 12:00, PM = from 12:00). There are no company work hours (flexible work; the V21 `leave_policy` work-hour columns were dropped in V26, 2026-10-26). Old hourly rows have no times.
- Multi-date selection: the `/batch` endpoints (leave apply, HR register, eligibility, calendar events, blackouts) take a list of `common/dto/DateSpan` (max 31).
  - Each span becomes its own request or event, so approval and notifications are per span.
  - A batch is all-or-nothing, and errors are prefixed with the failing date.
  - `plan(..., extraPending)` counts the earlier spans of the same batch.
  - Frontend: `lib/dateSpans.ts`. Rules: `docs/decisions/2026-10-14-multi-date-selection.md`.
- `accrual/`:
  - `LeaveAccrualCalculator` computes the entitlement.
  - `LeavePeriodCalculator` handles leave periods: hire-date or fiscal-year anniversaries, and leave that spans an anniversary (`nextPeriodDeduction`).
  - `WorkdayCalculator` computes days (weekends and holidays excluded) and deductions.
- Balance: `remaining = granted + awarded + carriedOver − used − expired`.
  - `awarded` is general award leave (`award/`, V25): approved requests or HR grants add an item's days to the current period. HR alone approves, with an auto-approve switch; HR can revoke within the current period, even into negative. It expires with the period, like granted leave. Rules: `docs/policy/policy-overview.md` "일반 포상".
  - `LeaveGrantService` (the daily batch, at the policy's `grant_run_time`, default 01:00) grants the current period. When a new period starts, the previous positive remainder expires (no carry-over).
  - A negative previous remainder (borrowed leave) becomes a negative `carriedOver`, i.e. it is repaid from the new period.
- Cancel (`LeaveRequestService.cancel`): the owner's cancel follows the owner rules (approved leave: cancel request before start, never after; self-approvers are confirmed at once). HR/SYSTEM_ADMIN cancelling someone else's approved leave is a force cancel (reason required). The force-cancel dialog sends `force=true`, which makes an admin's **own** leave a force cancel too (2026-10-27); `force` from a non-admin is ignored.
- `LeaveCharges` charges and restores balances per period. A leave can split between `appliedYear` and `appliedYear + 1` (`next_period_deducted_days`).
- `LeaveMessenger` creates in-app notifications (`notification/`). Mail is sent after commit via events and `@TransactionalEventListener` in `mail/*MailService`.
  - Mail never goes to SYSTEM_ADMIN holders (2026-11-19 user decision): `mail/SystemAdminMailGuardConfig` wraps the `JavaMailSender` bean in `SystemAdminRecipientFilter`, which drops their To/Cc/Bcc (by role rows + `findByEmail`) and skips a mail with no one left. In-app notifications still reach them.
  - SMTP STARTTLS: `MAIL_STARTTLS` (app default `false` for local and testenv mailpit, `true` in `docker-compose.prod.yml`). `MAIL_STARTTLS_REQUIRED` follows it unless set, so prod never falls back to plaintext (ZAP Z3).
  - Notification `type` and `link` drive the frontend bell (action button, title color).

**Realtime refresh (`realtime/`)**
- `RealtimeHub` keeps SSE connections (`GET /api/realtime`). Signals carry no data, only the origin tab ID (`X-Client-Id`).
- `RealtimeChangeInterceptor` broadcasts after every successful POST/PUT/PATCH/DELETE under `/api/**`. Personal ones (notifications, own password) go only to the actor. `JobRunRecorder.run` broadcasts after each scheduled job.
- `/api/auth/**` and `/api/realtime` never broadcast (`RealtimeConfig`).
- New endpoints need nothing extra. New background work that changes data outside a request or job should call `RealtimeHub.broadcast(null)`.
- Deleting sessions goes through `auth/SessionTerminator`, which calls `RealtimeHub.signOut`, or `signOutExcept` when one session is kept (own password change: the changing browser gets no signal); open tabs then re-check `/auth/me` and, if the session is gone, go to login with `SIGNED_OUT_ELSEWHERE_NOTICE` (`lib/useRealtime.ts`). Logout ends **all** of that user's sessions.

**Policy (`policy/`)**
- One `leave_policy` row.
- Leave types: `annualDeductionMode` (DEDUCT / EXHAUST_FIRST / NONE) drives the rules. `paid` came with the original project and is stored but used nowhere; keep it (2026-10-27 user decision).
- Positions (`position/`, V32): a list HR/SYSTEM_ADMIN manage (add, rename, delete, drag to reorder; order is display only) and assign in user management. Employees only see their own.
- Special leave rules (경조사·공가; a rule can be 0.5 day and have an annual limit). Seeds: five 경조사 rules and 공가 예비군. Company-specific rules such as a birthday half day are not seeded; HR adds them, like 민방위 (2026-11-10).
  - 공가 (`OFFICIAL`) is `NONE` like 경조사: no annual-leave condition, no deduction, allowed in blackout periods. Only 병가 (`SICK`, `EXHAUST_FIRST`) has the "remaining < 1 day" rule. Don't group 공가 with 병가 (2026-11-09 user correction).
- Blackout periods. Saving one auto-rejects or cancels overlapping leave depending on `BlackoutConflictMode`.

**Departments (`department/`)**
- Departments form a tree through `parent` with exactly one top department (the company, 2026-10-26): `create` requires a parent once a top exists, and `move` to the top is rejected (`DEPARTMENT_PARENT_REQUIRED`). A department's lead is set from user management ("맡을 부서") or the department edit dialog (`PUT /api/departments/{id}/lead`, `EmployeeService.assignDepartmentLead`, which turns it into "add/remove this department from that person's 맡을 부서"); both go through `TeamLeadAssigner.assign`, and the department create/update API never takes a lead. Resigning vacates the person's lead rows; nothing refills them automatically.
- `DepartmentService.move/create/delete` take a PostgreSQL advisory lock (`DepartmentRepository.lockTree`) before reading anything. Without it, two concurrent moves (A under B, B under A) both passed the cycle check (security review M3).
- Walk up the tree with `Department.selfAndAncestors()`, which stops at an already-visited department, never with a raw `getParent()` loop. `findSubtreeIds` uses `UNION`, so it also ends if a cycle ever exists.

**Leave of absence (`absence/`, V38)**: rules in `docs/decisions/2026-11-17-leave-of-absence.md`.
- During a confirmed (APPROVED) absence covering today, `AccountStateFilter` answers 403 `ABSENCE_LOGIN_BLOCKED` (message names the period) to everything except `ALLOWED_DURING_ABSENCE`: login, csrf, logout, idle-logout and the three password-reset paths (2026-11-20 review L2). `/api/auth/me` stays blocked on purpose so the screen goes to login. This check runs before the initial-admin and password-change checks.
- Leave cannot be applied for or HR-registered on any day of an approved **or pending** absence (`LeaveRequestService.plan`, `AbsenceStatusLookup.approvedOverlapping`/`pendingOverlapping`, separate messages; pending since 2026-11-20 review L5, user decision). The other direction stays open: an absence may be applied for over existing leave, which is rejected/cancelled when the absence is confirmed.
- `AuthService.login` refuses a correct password during absence with the same code, creates no session and writes a "로그인 거부(휴직 중)" audit row (action `AuditLabels.LOGIN_ABSENCE_BLOCKED`, not `LOGIN`, so the label is searchable; the encrypted detail is never searched); a wrong password never reveals the absence.
- When an approval (manual or auto), HR registration or end-date change makes a confirmed absence cover today, `LeaveOfAbsenceService.onConfirmedRangeChanged` ends all of the person's sessions after commit (`SessionTerminator`). Before the start date nothing is cut; the filter blocks from that day.
- For types that don't count as attendance, `AbsenceAccrualEffects` re-grants the affected periods through `MaintenanceMode.runDataJob` (refused with `MAINTENANCE` during a restore).

**Award leave approvals**: HR/SYSTEM_ADMIN approve award requests in 운영 › 관리 › 결재 › 포상 결재 (the second sidebar in `layouts/adminNav.tsx` since 2026-11-19, which replaced the 결재함 menu; still `/approvals?tab=award`, `lib/pageSections.approvalTabs`), not on the 포상 관리 page; the "대기 N" next to 관리 adds pending awards for them.

**Report Excel (`report/LeaveReportService`)**
- POI draws the user's template (`연차_사용현황_2026.xlsx`, not read at runtime) cell by cell: a year summary sheet, then one "이름_팀" sheet per employee. Rules: `docs/decisions/2026-10-27-report-excel-format.md`.
- 사용 and 남은 연차 are Excel formulas. When the system balance differs from 연차 + 추가일 − counted days (borrowed-leave repayment, expiry), the difference is appended as a constant.
- 추가일 = general award (`awarded`) only. 경조사·공가·병가 are listed in their own tables, not counted (whether 경조사 joins 추가일 is on hold).
- The summary sheet ends with 경조사·공가·병가 tables and a "휴직 사용 내역" table (번호·팀·이름·종류·휴직 기간·일수, no reason); each employee sheet ends with its own "휴직 내역".
- Leave reason cells (employee sheet 사유 and 병가 table, summary 병가 table) go through `LeaveReportService.oneLine`: line breaks become one space, trimmed, blank → "-" (the request form's reason is multi-line).
- The download is named `연차_사용현황_{year}_{yyyyMMdd}.xlsx` (Seoul download date, `ReportController`; ASCII fallback `leave-usage_{year}_{yyyyMMdd}.xlsx`), and the password mail uses the same name.
- Styles (line colors, outlines, gridlines, no freeze panes or autofilter, title size, color legend) are user-requested and asserted in `LeaveReportServiceTest`.
- Both Excel exports (`POST /api/reports/leave-usage/export`, `POST /api/employees/export`) go through `excel/ProtectedExportService`: a required reason (≤ 200 chars), a fresh 12-char password, POI Agile encryption, and the password mailed synchronously to the downloader (or, for `admin` with no address, to a chosen active employee). No file if the mail fails (502 `EXPORT_MAIL_FAILED`). Reason and recipient go only into the audit detail (`audit/AuditNotes`), never the password. Rules: `docs/decisions/2026-10-30-encrypted-excel-export.md`.

**Mail HTML (`mail/MailLayout`)**
- Every mail has a text body and an HTML body built from the same `Content`; most tests assert on the text body.
- The HTML follows the user's mockup: brand header, status circle, heading, tinted callout, rounded table, status pill, blue button. Color comes from the "처리 상태" row (`MailLayout.lookOf`). Use tables only (Gmail strips SVG, Outlook drops flex) and glyphs for icons.

**Scheduled jobs (`batch/`, `backup/`)**
- Jobs: holiday sync 00:10, event-log partitions 00:20 (`batch/AuditPartitionScheduler`, key `audit-log-partition`: creates this and next year's `audit_logs` partitions if missing; also an `ApplicationRunner` at `@Order(1)` that runs and records only when one is missing), accrual (daily at `leave_policy.grant_run_time`, set on the 연차 정책 tab, default 01:00), password-reset token cleanup 04:30 (`batch/ResetTokenCleanupScheduler`, deletes used or expired tokens only, decided inside the DELETE), promotion 09:00, and auto backup.
  - Holiday sync (00:10 and startup) goes through `HolidaySyncService.syncWithFallback`: with a key it syncs this and next year from the API; if this year failed or there is no key, it fills whichever of the eight fixed solar holidays (`calendar/holiday/FixedHolidays`) are missing for the current Seoul year, even when other holidays (e.g. a pre-inserted 설날) exist; existing dates are never re-inserted or renamed (review M3, 2026-11-12). With no key, 00:10 is "skipped" only when all eight exist. Startup runs when this year is empty, or with no key when a fixed date is missing; with a key and existing holidays it never calls the API at startup. No lunar, substitute or election holidays (air-gapped servers add them with psql). An API failure is still recorded as a failure, with the inserted count (2026-11-12, `docs/decisions/2026-11-12-holiday-airgap-fallback.md`).
- Accrual and auto backup are registered dynamically on `TaskScheduler` (from `leave_policy` and `backup_settings`); they are not fixed `@Scheduled` jobs and are rescheduled on startup, on save and after a restore.
- Jobs that change leave data (accrual, holiday sync, including manual runs, and the absence re-grant in `absence/AbsenceAccrualEffects`) and the event-log partition job (DDL; `JobRunRecorder.DATA_JOBS`) never run during a restore: `MaintenanceMode.runDataJob`/`tryStartJob` and `RestoreService` wait for each other. Jobs skipped during a restore are recorded after it ends (`MaintenanceMode.runAfterEnd`).
- Every job records runs through `JobRunRecorder` and must appear in `AutomationService`, which is the 자동화 tab.
  - The promotion auto-send settings are not on that tab. They sit in 촉진 · 미사용 › 자동 설정 (`?tab=promotion&sub=auto`, `PromotionAutoSettings.tsx`), next to 수동 발송; the job row on the 자동화 tab links there (2026-11-06).
  - `scheduled_job_runs` is not encrypted and its message also reaches server logs, so job messages name employees only as `JobRunRecorder.employeeRef(id)` ("직원 #12"); `AutomationService.withNames` shows names on the tab (2026-10-30). Never put names or emails in a job message or a log line.

**Backup and restore (`backup/`)**
- Uses `pg_dump` / `pg_restore` / `psql`. The tools come from `app.backup.pg-bin`.
- Restore drops and recreates the `public` schema, then runs Flyway, then creates any missing this/next-year `audit_logs` partitions (`AuditLogPartitions.ensureQuietly`; a backup from last year may lack this year's, and the restore audit row needs it).
- The restore pre-check (`RestoreService.verify`) also decrypts one encrypted employee name from the backup (`BackupService.encryptedEmployeeNameInDump`, system account first) with the current master key and rejects the backup if it fails, before touching the DB (2026-11-20 review L3). No encrypted value found means no check. A future key-rotation feature must also try the old keys there. A restore run by hand on the server (`pg_restore`/`psql`) skips all of these checks and the post-restore leave re-grant.
- `MaintenanceFilter` returns 503 `MAINTENANCE` for `/api/**` while a restore runs. `MaintenanceSchedulingAspect` skips scheduled jobs during that time.
- In prod the container's `/backups` is the host folder `BACKUP_DIR`, by default `backups/` inside the install folder (`./backups` in `docker-compose.prod.yml`; was `/var/backups/annual-leave` until 2026-11-12). `install-common.sh` `prepare_backup_dir` chowns it to uid 10001 on every `install.sh`/`setup.sh` run and refuses relative paths, system folders, `//`/`.`/`..`, the install folder or its parents, `secrets/`, symlinks resolving to any of those, and non-empty folders not owned by 10001 (review N1). It also warns (does not stop) when a server account with uid 10001 exists, since that account could read and write backups (review L9).

**Startup**
- The initial admin account (`admin`, role `SYSTEM_ADMIN`) and the top department "전체" come from plain INSERTs at the end of `V1__baseline.sql` (2026-11-12; `CoreDataInitializer` and `app.admin.initial-password` were removed). The other seeds (policy, leave types, special rules) are still inserted by `config/init/LeaveDataInitializer` (ApplicationRunner).
- Holidays come from `HolidayStartupSync` (`@Order(3)`, when this year has none (API first, else the fixed solar holidays) or, with no key, when a fixed solar holiday is missing); there is no hard-coded holiday year any more (2026-11-12).

**Database migrations**
- Flyway lives in `resources/db/migration`. History was squashed into `V1__baseline.sql`; there is no production DB yet. Add new `V{n}__*.sql` files. V37 dropped the nine unused legacy columns (only `leave_requests.forfeited_days` remains); V38 added leave of absence (`absence/`; absence limits, 2026-11-20: 10 years everywhere (per absence, type max 1~3650 days / 1~120 months, empty max = 10 years), start date ≤ today + 10 years, dates ≤ 9999-12-31). V39 partitions `audit_logs` by Seoul year (see "Audit log"; an earlier unapplied V39 draft for 100-year absence limits was dropped). V40 adds `leave_requests.direct_registered` (set by HR direct registration; every mail about such a leave labels the reason row "등록 사유", rows before V40 stay false). V40 is the last migration; new changes start at V41.
- Never edit an applied migration.
  - One exception (2026-11-12, senior directive): the initial admin INSERTs were added to `V1__baseline.sql` itself, because there is no production DB yet. Its checksum changed, so existing dev/testenv DBs and backups made before that fail Flyway validate and must be recreated. The restore pre-check (`RestoreService.verify`) compares the backup's `flyway_schema_history` checksums with the jar's and rejects such backups before touching the DB (review M7). Don't repeat this; new changes go in new files. V34/V35 are Java migrations; see `resources/db/migration/README.md`.
- `ddl-auto: validate` stays on.
- Queries are Spring Data JPA: derived methods, `@Query` JPQL, and Criteria API `Specification`s (`leave/LeaveRequestSearch`, `audit/AuditLogSearch`; user search in `employee/repository/EmployeeRepositoryImpl`). QueryDSL was removed (2026-11-12, user decision).

### Frontend (`frontend/src/`)

- `api/*.ts`: one axios client per domain. Each call is wrapped in `unwrap()` to return `data`.
  - `api/client.ts` handles CSRF, sends a lost session (401) to `/login`, and turns a 503 `MAINTENANCE` into a full-screen overlay (`store/maintenance.ts`).
- `features/<domain>/`: pages and dialogs. `layouts/AppLayout.tsx` holds the sidebar, header, notification bell and unread notice. `components/ui/` holds shadcn/Radix primitives.
- State:
  - TanStack Query handles server state. After mutations, invalidate the related keys, e.g. `["dashboard"]`, `["notifications"]`, `["leavePreview"]`.
  - `lib/useRealtime.ts` (in `AppLayout`) invalidates all queries when another tab or user changes data; hidden tabs disconnect.
  - Screens that copy server data into an editable form use `lib/useServerForm.ts`, so a realtime refresh never wipes unsaved input (`ChangedElsewhereNotice`). Don't copy query data into form state with a plain `useEffect`.
  - Such forms also call `lib/useUnsavedChanges.ts`: leaving the page (menu, back, logout) with unsaved input asks "저장 / 저장 안 함 / 취소" (`components/UnsavedChangesGuard.tsx`, `useBlocker`, which is why `main.tsx` uses `createBrowserRouter`). Forced redirects (session lost, restore) call `discardAll()` first.
  - zustand `store/auth.ts` holds the user and `hasAnyRole`.
- Shared Korean formatting lives in `lib/leaveFormat.ts` (days, half-day labels, period split).
- Paged lists (2026-11-10): 15 rows per page (`LIST_PAGE_SIZE`; the event log keeps 30) with 이전 · n/N · 다음 and ←/→ (`useArrowKeyNavigation`).
  - Lists loaded in one request page on the client with `lib/useClientPaging.ts` + `components/PageButtons.tsx` (team, 결재 대기, 포상 결재). Server-paged lists (휴가 목록, 신청 내역, 이벤트 로그, 사용자 관리) keep their own page state.
  - Wrap a paged table in `PagedTableBox` (`components/ui/table.tsx`): it keeps the tallest height seen and fills the rest gray. Server-paged queries need `placeholderData: (prev) => prev`, or the remembered height resets while the next page loads.
  - So the table doesn't jump between pages, use `table-fixed` with fixed column widths (truncate + `title` for long text), and keep every row one line high (buttons in cells use `-my-1`).
- `types/index.ts` mirrors backend DTOs. Update both sides together.

## Testing conventions

- **Unit tests**:
  - JUnit 5 + AssertJ + Mockito.
  - English lowerCamelCase method names, each with a Korean `@DisplayName` saying what it checks (2026-11-03; before that, method names were Korean). The class keeps its Korean `@DisplayName`; `@Nested` classes get English names and a Korean `@DisplayName` too. Helper methods are English and get no `@DisplayName`. Fields, local variables, parameters and constants are English too (`devTeam`, `hrAdmin`, `MONDAY`); Korean stays only in comments, strings and `@DisplayName`.
  - Example: `@Test @DisplayName("취소 요청 중인 반차가 있는 날에는 반차 시간차도 신청할 수 없다") void rejectsHalfDayOrHourlyOnDayWithCancelRequestedHalfDay()`.
- **Authorization tests** (`*ControllerAccessTest`) use no DB:
  - Build an `AnnotationConfigApplicationContext` with `@EnableMethodSecurity`, register the controller and its mocked services, and drive it with `MockMvcBuilders.standaloneSetup`.
  - Authenticate by putting a `UserPrincipal` in `SecurityContextHolder`.
- **Real-DB tests** (e.g. `RestoreIntegrationTest`) use Testcontainers PostgreSQL.
- **Coverage**: `.\gradlew.bat :backend:test :backend:jacocoTestReport` writes `backend/build/reports/jacoco/test/html/index.html` (`dto/` and the main class are excluded). Use it to find untested code, not as a percentage target.
- **Test comments** (the user reads tests to learn intent; 2026-10-21):
  - A Korean Javadoc on each test class says which feature and rules it guards, with the rule source when there is one (`docs/policy/policy-overview.md` section, decision record, security/error review ID).
  - Each test gets a short Korean comment on *why* it exists (the rule, the past bug, the boundary that is easy to get wrong).
  - Every test body uses given/when/then comments, each followed by a short Korean note on that step: `// given: 회계연도 기준, 7월 1일 입사`, `// when: 다음 해 1월 1일 부여 작업 실행`, `// then: 비례 연차 7.5일`. Use `// when & then:` when the call and the check are one statement (e.g. `assertThatThrownBy`).
  - Don't narrate the code (e.g. "assertThat 으로 비교한다").
- Leave-calculation changes need regression tests for anniversaries, fiscal boundaries, carryover, cancellation and concurrent state transitions.

## Docs to keep in sync

- `docs/policy/policy-overview.md`: plain-language Korean summary of every leave rule. Update it when rules change.
- The developer document is `docs/developer/developer-reference.html` (since 2026-10-30). There is no separate doc session any more: work that changes a mechanism or its values also updates the matching chapter, in formal prose, without date or review-ID tags, and checks for duplicate ids and broken `#` links afterwards. The older `developer-guide.md` and `topics/*.md` were deleted on 2026-11-30 (as was `_notUse/`). `docs/developer/mail-samples.html` shows every mail the app sends; update it when mail text changes. The user deleted `developer-handbook.html` (2026-11-09).
- `docs/decisions/YYYY-MM-DD-topic.md`: decision records (❓ marks open items).
- `docs/decisions/2026-10-14-security-review.md`: security review items (H/M/L numbers are IDs local to that review).
  - When an item is fixed or decided, add a row to its 결정·진행 table with the commit.
- `docs/decisions/2026-11-19-fable-review.md`: 2026-11-19 static review (code L1–L5, doc A/B/C). Its fixes are merged; the follow-up static review (code, vulnerabilities, docs, all non-Docker checks) was handed to the review session on 2026-11-23 and reports to `docs/decisions/2026-11-23-static-review.md`.
  - Developer-reference items (B2, B3, B5, B7, C) go to the developer-doc session.
- `docs/decisions/2026-11-03-zap-active-scan.md`: ZAP findings (Z1…), the scan log, false positives and items left as is with reasons, and what ZAP can't see (login endpoint, access logs, SMTP).
- `docs/operations/DEPLOY.md`: production install, backup and restore, and server security (chapter 17; `docs/security/SECURITY.md` was folded into it on 2026-11-23). Also `README.md`, `docs/operations/RUN.md`.

## Repo rules

- Never commit `backend/application-secret.yml`, `.env*` files (including `.env.prod.example`), dumps (`*.dump`), or real employee data.
- Commits: grouped by feature, Korean message, ending with the `Co-Authored-By` line.
- **No remote.** This code must not be uploaded to Git hosting. The GitHub repository was deleted and `origin` was removed on 2026-10-20. Never add a remote, push, or suggest pushing; the history lives only in this local repository and its worktrees.
- Ask before dependency changes, new DB migrations, or anything touching shared or production state.
