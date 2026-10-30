# 개발자 문서

이 시스템에 쓰인 기술과 동작 방식을 항목별로 적는다. 휴가 규칙 자체는 `docs/policy/policy-overview.md`, 설치·운영 절차는 `docs/operations/DEPLOY.md`, 결정 과정은 `docs/decisions/` 에 있다.

마지막 정리: 2026-10-30

**이 문서를 쓰는 규칙**

- 항목은 **"무엇 = 어떤 방식이다"** 로 시작하고, 그 아래는 이 순서로 적는다.
  1. **현재 동작**: 지금 코드가 하는 일, 정한 값(시간·횟수), 그렇게 한 이유, 확인한 결과
  2. **알고 둔 한계**: 알면서 고치지 않은 것, 그 이유, 필요해지면 고칠 방법
  3. **관련 코드**: 클래스 이름까지만 적는다. 메서드 이름은 들어가는 곳 하나를 가리킬 때만 쓴다.
  4. **변경 이력**: "예전에는 …였다"는 여기에만 날짜·점검 번호와 함께 한 줄씩 적는다. 자세한 경위는 `docs/decisions/` 에 둔다.
- 테스트는 클래스 이름만 적는다. 무엇을 확인하는지는 테스트의 `@DisplayName` 을 본다. 이 문서에는 테스트 이름만으로 드러나지 않는 확인 결과(부하 수치, "잠금을 빼면 실패한다" 같은 것)만 남긴다.
- 값이나 방식을 바꾸면 그 항목과 위의 "마지막 정리" 날짜를 같이 고친다.
- 서버 메모리에 상태를 두는 기능을 새로 만들면 18장 표에도 넣는다.
- 새 장은 내용이 가장 가까운 주제 파일(`docs/developer/topics/*.md`)에 넣는다. 번호는 전체에서 이어 붙이고(기존 번호는 바꾸지 않는다) 아래 "문서" 표에도 한 줄 넣는다.
- "마지막 정리" 날짜는 고친 파일의 것을 고친다(주제 파일마다 따로 있다).

**점검 번호**: 점검마다 번호를 따로 매겨 L4·L13 처럼 같은 번호가 다른 문제를 가리킨다. 이 문서에서는 접두어를 꼭 붙인다.

| 접두어 | 점검 | 대장 |
|---|---|---|
| `SEC-` | 2026-10-14 보안 취약점 분석(H1, M1~M7, L1~L23) | 결정·진행 `docs/decisions/2026-10-14-security-review.md` |
| `BUG-` | 2026-10-21 오류 분석 | 따로 대장 파일이 없다. 고친 커밋 메시지 끝에 "(오류 분석 L6)"처럼 번호가 있다 |

---

##  문서

 자세한 내용은 아래 문서를 참고해주세요.

| 장 | 제목 | 파일 |
|---|---|---|
| 0 | 전체 그림 | [architecture.md](topics/architecture.md) |
| 0-1 | API 응답과 오류 규약 | [architecture.md](topics/architecture.md) |
| 0-2 | 기동 순서 | [architecture.md](topics/architecture.md) |
| 1 | 로그인 방식 (서버 세션) | [auth-security.md](topics/auth-security.md) |
| 1-1 | CSRF 와 요청마다 계정 상태 확인 | [auth-security.md](topics/auth-security.md) |
| 2 | 로그인 세션 만료 (자동 로그아웃) | [auth-security.md](topics/auth-security.md) |
| 3 | 로그아웃과 강제 로그아웃 | [auth-security.md](topics/auth-security.md) |
| 4 | 로그인 시도 제한 | [auth-security.md](topics/auth-security.md) |
| 4-1 | 요청 크기 제한 | [auth-security.md](topics/auth-security.md) |
| 5 | 비밀번호 암호화·규칙·재설정 | [auth-security.md](topics/auth-security.md) |
| 5-1 | 개인정보 칸 암호화 (AES-256-GCM, V33·V34) | [auth-security.md](topics/auth-security.md) |
| 6 | SSE 실시간 갱신 | [realtime-jobs-backup.md](topics/realtime-jobs-backup.md) |
| 7 | Cron 자동 작업 (스케줄러) | [realtime-jobs-backup.md](topics/realtime-jobs-backup.md) |
| 8 | 자동 백업과 복원 | [realtime-jobs-backup.md](topics/realtime-jobs-backup.md) |
| 9 | 공휴일 동기화 | [realtime-jobs-backup.md](topics/realtime-jobs-backup.md) |
| 10 | 연차 부여·이월·당겨쓴 연차 | [accrual.md](topics/accrual.md) |
| 10-1 | 연차 발생량과 기산일 | [accrual.md](topics/accrual.md) |
| 11 | 휴가 결재와 동시 처리 | [leave-requests.md](topics/leave-requests.md) |
| 11-1 | 여러 날짜 골라 신청 (묶음 신청) | [leave-requests.md](topics/leave-requests.md) |
| 11-2 | 신청 가능 날짜 범위 | [leave-requests.md](topics/leave-requests.md) |
| 11-3 | 자동 승인 (팀 설정) | [leave-requests.md](topics/leave-requests.md) |
| 11-4 | 연속 사용 한도와 병가 남은 연차 | [leave-requests.md](topics/leave-requests.md) |
| 11-5 | 휴가 단위와 차감 일수 계산 | [leave-requests.md](topics/leave-requests.md) |
| 11-6 | 휴가 상태 흐름 (신청 → 결재 → 차감, 취소·반려 환원) | [leave-requests.md](topics/leave-requests.md) |
| 11-7 | 결재자 결정 규칙 | [leave-requests.md](topics/leave-requests.md) |
| 11-8 | 병가·공가 규칙과 연차 사용 금지 기간 | [leave-requests.md](topics/leave-requests.md) |
| 11-9 | 휴가 종류 설정 표 | [leave-requests.md](topics/leave-requests.md) |
| 11-10 | 팀장 담당 범위 (위 팀장 빼기) | [leave-requests.md](topics/leave-requests.md) |
| 11-11 | 최상위 부서 팀장 공석 자동 승인 | [leave-requests.md](topics/leave-requests.md) |
| 12 | 메일과 알림 | [mail-audit.md](topics/mail-audit.md) |
| 12-1 | 연차 사용 촉진 | [mail-audit.md](topics/mail-audit.md) |
| 13 | 이벤트 로그 (감사 기록) | [mail-audit.md](topics/mail-audit.md) |
| 14 | 라이선스 | [auth-security.md](topics/auth-security.md) |
| 15 | DB 마이그레이션 (Flyway) | [data-frontend.md](topics/data-frontend.md) |
| 15-1 | DB 표 목록 | [data-frontend.md](topics/data-frontend.md) |
| 16 | 입력 중인 화면 보호 | [data-frontend.md](topics/data-frontend.md) |
| 16-1 | 화면 데이터 흐름 | [data-frontend.md](topics/data-frontend.md) |
| 17 | 부서 이동 (부서 구조 잠금) | [organization-reports.md](topics/organization-reports.md) |
| 17-1 | 부서 행 저장 (바뀐 칸만, 자동 승인 저장 다시 확인) | [organization-reports.md](topics/organization-reports.md) |
| 18 | 서버를 늘릴 때 바꿀 것 (서버 한 대 전제) | [architecture.md](topics/architecture.md) |
| 19 | 권한 저장 (직원 | 부서 | 권한 매핑) | [auth-security.md](topics/auth-security.md) |
| 19-1 | 권한 검사 두 단계 (API 입장 / 데이터 단위) | [auth-security.md](topics/auth-security.md) |
| 20 | 반차·시간차 시각 | [leave-requests.md](topics/leave-requests.md) |
| 21 | 리포트 범위 (팀장은 맡은 팀) | [organization-reports.md](topics/organization-reports.md) |
| 22 | 일반 포상휴가 | [organization-reports.md](topics/organization-reports.md) |
| 22-1 | 포상 자동 승인 한 번만과 포상 칸 한도 | [organization-reports.md](topics/organization-reports.md) |
| 23 | 직급 목록 | [organization-reports.md](topics/organization-reports.md) |
| 24 | 연차 사용 현황 엑셀 | [organization-reports.md](topics/organization-reports.md) |
| 24-1 | 엑셀 파일 암호화 (사유 필수, 비밀번호는 메일로만) | [organization-reports.md](topics/organization-reports.md) |

---

## 부록: 로컬 실행과 관련 문서

```powershell
docker compose up -d postgres            # DB: localhost:5432, annual_leave / leave / leave1234
.\gradlew.bat :backend:bootRun           # API 8080 (local 프로필), 로그인 계정은 CLAUDE.md
cd frontend; npm ci; npm run dev         # 화면 5173
.\gradlew.bat :backend:test              # 백엔드 테스트(Docker 필요)
cd frontend; npm run build               # 화면 타입 검사 + 빌드
```

| 알고 싶은 것 | 문서 |
|---|---|
| 개발 안내서(HTML): 1부 실행·배포·운영, 2부 코드 고치는 법, 3부 이 문서를 쉬운 말로 옮긴 구조 설명 | `docs/developer/developer-handbook.html` (3부는 주제 파일이 기준이다. 배포 방법이나 규칙을 바꾸면 해당 장도 고친다) |
| 휴가 규칙 | `docs/policy/policy-overview.md` |
| 결정 기록·열린 질문(❓) | `docs/decisions/` |
| 보안 점검 항목·결정(SEC-) | `docs/decisions/2026-10-14-security-review.md` 결정·진행 표 |
| 설치·백업·복원 절차 | `docs/operations/DEPLOY.md` |
| 보안 설정 | `docs/security/SECURITY.md` |
| 라이선스 발급 | `docs/operations/LICENSING.md` (난독화는 사내 배포라 쓰지 않음, `docs/security/SECURITY.md` 5장) |
| 코드 구조·작업 규칙(AI 도우미용) | `CLAUDE.md` |
