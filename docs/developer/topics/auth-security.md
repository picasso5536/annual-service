# 개발자 문서 — 로그인과 보안

장 번호는 전체 문서에서 이어진다. 목차와 쓰는 규칙은 [developer-guide.md](../developer-guide.md).

마지막 정리: 2026-10-30

## 1. 로그인 방식 (서버 세션)

**로그인 = 서버 세션 방식이다.**

- **흐름**: 로그인에 성공하면 서버가 세션을 만들어 DB(`spring_session` 표)에 저장하고, 브라우저에는 세션 ID 쿠키만 준다.
- **토큰을 쓰지 않는 이유**: JWT 같은 토큰을 브라우저에 두지 않는다. 퇴사·비밀번호 변경 때 서버에서 세션을 지우면 즉시 로그아웃시킬 수 있기 때문이다.
- **DB 저장(Spring Session JDBC)**: 세션을 DB에 두므로 서버를 재시작해도 로그인이 유지된다.
- **세션 쿠키**:
  - `HttpOnly`: 스크립트에서 읽을 수 없다.
  - `Secure`: HTTPS에서만 보낸다(로컬은 끔).
  - `SameSite=Lax`
  - 만료일이 없어 브라우저를 닫으면 끝난다.
- **CSRF 방지**: 서버가 준 `XSRF-TOKEN` 쿠키 값을 화면이 `X-XSRF-TOKEN` 헤더에 실어 보낸다. 다른 사이트가 몰래 요청을 보내도 통과하지 못한다.
- **세션 고정 방지**: 로그인할 때 이전 세션을 버리고 세션 ID와 CSRF 토큰을 새로 발급한다.
- **역할 재확인**: 역할·재직 상태는 세션에 저장된 값을 믿지 않고 요청마다 DB에서 다시 읽는다(`AccountStateFilter`). 역할을 바꾸면 다음 요청부터 바로 적용된다.
- **경로는 디코딩한 값으로 판단한다**: 필터·감사 기록·실시간 신호가 "어느 API인지" 볼 때는 `RequestPaths.of(request)` 를 쓴다. `getRequestURI()` 는 디코딩 전 값이라 쓰지 않는다. 경로에 영문·숫자·`-._~` 를 퍼센트 인코딩한 요청은 `EncodedPathRejectFilter` 가 400 으로 막는다(한글·쿼리는 그대로).

관련 코드: `config/SecurityConfig`, `auth/AuthService`, `security/AccountStateFilter`, `security/EncodedPathRejectFilter`, `common/web/RequestPaths`

변경 이력:
- 2026-10-14 SEC-H1: `getRequestURI()` 로 판단해 `/%61pi/...` 처럼 한 글자만 인코딩해도 `/api/` 가 아닌 것으로 보여 `AccountStateFilter` 검사를 건너뛰었다. 디코딩한 경로로 판단하고 인코딩한 경로는 거절하게 고쳤다.

## 1-1. CSRF 와 요청마다 계정 상태 확인

**CSRF 방지 = Spring Security 의 SPA 방식으로, 서버가 준 `XSRF-TOKEN` 쿠키 값을 화면이 `X-XSRF-TOKEN` 헤더에 실어 보내야 데이터를 바꾸는 요청이 통과하는 방식이다.**

- **발급**: `csrf.spa()` + `CookieCsrfTokenRepository.withHttpOnlyFalse()`. 쿠키는 스크립트가 읽을 수 있어야 하므로 HttpOnly 가 아니다(세션 쿠키와 다르다). 로그인 전에는 공개 경로 `GET /api/auth/csrf` 로 받는다.
- **검사**: GET·HEAD·OPTIONS 는 검사하지 않고, POST/PUT/PATCH/DELETE 는 쿠키 값과 헤더 값이 같아야 한다. 다른 사이트의 스크립트는 우리 쿠키를 읽을 수 없어 헤더를 만들 수 없다. 세션 쿠키의 `SameSite=Lax`(1장)가 한 겹 더 막는다.
- **교체**: 로그인·로그아웃 때 토큰을 새로 발급한다(세션 고정 방지와 같은 이유). 저장소를 빈으로 두어 `AuthService` 가 같은 저장소로 교체한다.
- **화면**: `api/client.ts` 의 axios 설정(`xsrfCookieName`·`xsrfHeaderName`)이 같은 출처 요청에 쿠키 값을 헤더로 자동으로 붙인다. 403 이 오면 CSRF 가 아니라 권한이 바뀐 경우로 보고 내 정보를 한 번 다시 받는다(그 사이 팀장 → 사원 등).
- **공개 경로**(`SecurityConfig.PUBLIC_PATHS`): 로그인, CSRF 토큰, 비밀번호 재설정, 라이선스 상태, Swagger, `/actuator/health`. 그 밖의 `/api/**` 는 로그인이 필요하고, 화면 파일(SPA)은 공개다.
- **응답 헤더**: 기본(X-Frame-Options DENY, nosniff, HTTPS 면 HSTS)에 더해 CSP(`default-src 'self'`, 스크립트는 같은 출처만, 스타일만 inline 허용, `frame-ancestors 'none'`), Referrer-Policy `strict-origin-when-cross-origin`, Permissions-Policy(위치·마이크·카메라 끔)를 보낸다.

**계정 상태 확인 = 로그인한 요청마다 그 사람을 DB 에서 다시 읽어 재직 여부·권한·비밀번호 변경 필요를 지금 값으로 바꾸는 방식이다(`AccountStateFilter`).**

- **왜**: 세션에 든 사용자 정보는 로그인한 순간의 값이다. 퇴사·휴직·권한 변경을 다음 요청부터 바로 적용하려면 요청마다 다시 읽어야 한다. 그래서 권한을 바꾼 사람을 로그아웃시킬 필요가 없다(팀장 교체, 19장).
- **위치**: 보안 필터 체인에서 `AnonymousAuthenticationFilter` 앞, 인가(`@PreAuthorize`) 판단 전. `/api/` 로 시작하는 요청만 본다(디코딩한 경로, SEC-H1).
- **처리**:
  - DB 에 없거나 재직이 아니면 세션을 지우고 401. 화면은 로그인으로 간다.
  - 비밀번호 변경이 필요한 계정(임시 비밀번호)은 허용 목록(로그인·CSRF·내 정보·로그아웃·유휴 로그아웃·내 비밀번호 변경·라이선스)의 요청만 통과하고 나머지는 403 `PASSWORD_CHANGE_REQUIRED`.
  - 그 밖에는 새로 읽은 사용자로 이 요청의 `SecurityContext` 만 바꾼다. 세션에는 저장하지 않으므로 다음 요청도 다시 읽는다.
- **비용**: 요청마다 직원 조회 1번(권한 줄은 EAGER 라 같은 조회에 든다, 19장). 회사 규모에서는 문제가 없다.
- **읽을 수 없는 세션**: 배포 뒤 클래스가 바뀌어 세션의 인증 정보를 역직렬화할 수 없으면 `SessionTolerantSecurityContextRepository` 가 그 세션을 버리고 미인증으로 처리한다(500 대신 재로그인).
- 테스트: `AccountStateFilterTest`, `*ControllerAccessTest`

관련 코드: `config/SecurityConfig`, `security/AccountStateFilter`, `security/SessionTolerantSecurityContextRepository`, `security/RestAuthEntryPoints`, `frontend/src/api/client.ts`

## 2. 로그인 세션 만료 (자동 로그아웃)

**세션 만료 = 클릭·키보드·스크롤 입력이 10분 동안 없으면 그 브라우저만 자동으로 로그아웃시키는 방식이다.**

- **시간**: 서버 설정 하나로 정한다(`SESSION_TIMEOUT`, 기본 `10m`). 서버가 로그인 응답과 `/api/auth/me` 로 이 값을 화면에 알려 주고, 화면도 같은 시간으로 센다.
  - 10분은 2026-10-27 사용자 결정으로 그대로 둔다(회사 확인 질문이었음).
- **무엇을 사용으로 치나**:
  - 화면이 사람의 입력(클릭·터치, 키보드, 스크롤)을 센다.
  - 마우스 이동은 치지 않는다. 마우스가 조금만 밀려도 시간이 다시 차기 때문이다.
  - 알림 새로 고침·실시간 갱신처럼 화면이 스스로 하는 요청도 치지 않는다.
- **화면 표시**:
  - 상단 바에 "세션 만료 09:59" 가 줄어들고, 마지막 1분은 주황색이 된다.
  - 1분 전에 안내 창이 뜨고, "계속 사용" 을 누르면 다시 10분이 시작된다.
- **로그아웃 처리**: 시간이 다 되면 `POST /api/auth/idle-logout` 으로 그 브라우저의 세션만 지운다. 휴대폰 등 다른 기기 로그인은 남는다. 그 세션으로 연 실시간 연결도 서버가 바로 닫는다(6장, SEC-L10). 저장하지 않은 입력은 묻지 않고 버린다.
- **여러 탭**:
  - 같은 브라우저의 탭들은 마지막 입력 시각을 `localStorage` 로 나눠 본다. 한 탭에서 쓰고 있으면 다른 탭도 로그아웃되지 않는다.
  - 한 탭이 로그아웃하면 나머지 탭도 로그인 화면으로 간다.
- **서버 쪽 만료**:
  - 서버 세션도 10분 동안 요청이 없으면 끝난다.
  - 쓰는 동안은 화면이 2분마다 서버에 알려 연장한다.
  - 화면이 떠 있는 동안은 알림 1분 새로 고침이 서버 세션을 살려 두므로, 실제로 끊는 쪽은 화면의 타이머다.
- **로그인 유지는 없다**: 로그인 화면의 "아이디 저장" 은 아이디만 브라우저에 기억하고 비밀번호는 저장하지 않는다.

알고 둔 한계:
- **최대 수명은 없다(SEC-L9)**:
  - 서버 세션은 마지막 요청부터 10분이라, 요청이 계속 오면 끝없이 이어진다. 로그인한 지 몇 시간이 지났는지는 보지 않는다.
  - 그래서 세션 쿠키를 가져간 사람이 몇 분마다 요청을 보내면 그 로그인을 계속 쓸 수 있다. 화면의 10분 타이머는 사람 입력만 세지만, 쿠키만 가진 사람은 화면 없이 API 를 부르면 된다.
  - 2026-10-20 사용자 결정: 고치지 않고 기록만 한다(사내망 전용이라 쿠키를 가져가기 어렵고, 쿠키는 HttpOnly).
  - 필요해지면 로그인 시각을 세션 속성에 두고, 정한 시간(예: 12시간)이 지나면 요청을 거부하고 다시 로그인하게 한다(`AccountStateFilter` 에서 검사).

관련 코드: `lib/useIdleLogout.ts`, `components/IdleLogoutWarning.tsx`, `AuthService`, `application.yml` 의 `spring.session.timeout`

변경 이력:
- 2026-10-14: 마우스 이동을 사용으로 치지 않게 했다.
- 2026-10-14: "로그인 유지(30일)"를 없앴다.

## 3. 로그아웃과 강제 로그아웃

**로그아웃 = 버튼을 누르면 그 사람의 모든 기기 세션을 지우는 방식이다.**

- **로그아웃 버튼**: 다른 기기에 열려 있던 화면은 실시간 신호(6장)를 받아 바로 로그인 화면으로 간다.
- **강제 로그아웃**: 퇴사 처리, 비밀번호 재설정 때는 서버가 그 사람의 세션을 모두 지운다.
- **본인 비밀번호 변경**: 바꾼 그 브라우저만 새 세션 ID로 남고 나머지 기기는 끊긴다.
- **데이터 복원 뒤**: 모든 사람의 세션을 지운다.
- 세션 삭제는 모두 `SessionTerminator` 를 거친다. 지운 뒤 `RealtimeHub` 가 그 사람의 화면에 신호를 보내고, 화면은 `/auth/me` 를 다시 확인해 세션이 없으면 로그인 화면으로 간다.

관련 코드: `auth/SessionTerminator`, `realtime/RealtimeHub`

## 4. 로그인 시도 제한

**로그인 시도 제한 = 같은 접속 IP에서 15분 안에 5번 틀리면 그 IP의 로그인을 15분 동안 막는 방식이다.**
- **한도 5번(2026-10-22 사용자 요청, 예전 10번)**: 틀린 로그인 안내에 그 IP의 실패 횟수를 붙인다("… (2 / 5)"). 5번째로 틀려 막힌 순간과 막힌 동안의 안내는 같은 문장에 남은 시간을 붙인다: "너무 많은 로그인 요청이 들어왔습니다. 잠시 후 다시 시도해주세요. (15분)"(`AuthService.blockedMessage`). 횟수는 IP 합계라 없는 아이디·퇴사자로 틀려도 똑같이 늘어, 계정이 있는지 알려 주지 않는다(`LoginAttemptService.failures`, `AuthService.failureMessage`).

- **계정은 잠그지 않는다**: 누가 남의 아이디로 일부러 틀려도 본인은 자기 PC에서 로그인할 수 있게 하려는 것이다.
- **잊는 시간**: 마지막 실패 뒤 15분 동안 더 틀리지 않으면 횟수를 잊는다. 몇 주에 걸친 실수가 쌓여 막히지 않게 하려는 것이다.
- **성공 처리**: 로그인에 성공하면 그 아이디로 틀린 횟수만 지운다. IP 기록 전체를 지우면 "남의 계정으로 9번 틀리고 → 자기 계정으로 로그인" 을 되풀이해 제한을 피할 수 있다.
- **비교 전에 먼저 센다**: 시도는 비밀번호를 비교하기 전에 실패로 먼저 세고, 맞으면 되돌린다. 비교 뒤에 세면 한꺼번에 보낸 요청이 모두 "아직 안 막힘"을 보고 들어와 한도를 훨씬 넘게 맞혀 볼 수 있다. 5번째 시도가 맞는 비밀번호면 되돌려지므로 막히지 않는다.
- **막힌 동안의 요청**: DB를 쓰지 않고 429만 돌려준다. 이벤트 로그의 "로그인 차단"은 IP·차단 기간마다 처음 한 번만 남긴다.
- **접속 IP를 얻는 방법**:
  - 운영에서 앱 앞에는 늘 Caddy 가 있다. 앱 포트 8080 은 도커 내부망에만 열려(`expose`) Caddy 를 거치지 않는 요청이 없다.
  - Caddy 는 `X-Forwarded-For` 를 실제 접속 주소로 채워 넘긴다. Caddy 2.5 부터는 믿을 프록시(`trusted_proxies`)를 정하지 않으면 클라이언트가 보낸 `X-Forwarded-For` 를 쓰지 않는다. 클라이언트가 넣은 `Forwarded` 헤더는 `frontend/Caddyfile` 에서 지운다.
  - 앱은 `server.forward-headers-strategy: native` 다. Tomcat `RemoteIpValve` 가 사설망(도커 내부망) 주소에서 온 요청의 `X-Forwarded-For` 만 믿고 `getRemoteAddr()` 를 그 값으로 바꾼다. `framework` 는 클라이언트가 넣은 `Forwarded` 를 먼저 믿어 IP를 바꿔 가며 제한을 피할 수 있으므로 쓰지 않는다.
  - 그래서 모든 요청이 Caddy 의 IP 로 보이지 않고(한 사람 때문에 전 직원이 막히지 않음), 헤더를 넣어 IP를 속일 수도 없다. 비밀번호 찾기 제한(5장)도 같은 값을 쓴다.
  - 이 내용은 설정과 코드로 확인했다. 운영 서버를 설치한 뒤 실제 접속 IP로 막히는지는 아직 확인하지 않았다.
- **DB 연결**: 로그인 전체를 트랜잭션으로 묶지 않는다. 묶으면 비밀번호 비교 동안 연결을 쥔 채 감사 기록(`REQUIRES_NEW`)이 연결을 하나 더 기다린다. 그러면 틀린 로그인을 동시에 30개쯤 보내는 것만으로 연결 풀이 바닥나 앱 전체가 30초씩 멈춘다.
  - 조회·기록은 각자 짧은 트랜잭션이다. 로그인 성공 뒤 내 정보만 짧은 읽기 전용 트랜잭션으로 읽는다(부서 이름 지연 로딩, open-in-view 꺼짐).
  - 비밀번호 찾기도 같다: 토큰 발급만 트랜잭션이고 감사 기록은 그 뒤에 남긴다.
- **저장 위치**: 기록은 서버 메모리에 있어 서버를 재시작하면 지워진다(18장).
- **이벤트 로그의 로그인 실패 기록**:
  - 있는 계정은 사용자 칸에 "이름 (아이디)" 로 남긴다. 누가 입력했는지 모르므로 그 직원이 한 일로 연결하지는 않는다.
  - 없는 아이디는 앞 두 글자만 남기고 가린다. 아이디 칸에 비밀번호를 잘못 넣은 경우에 대비한 것이다.
  - @ 뒤도 가린다: "Spring@2026!" → "Sp***@***". 단, @ 뒤가 **직원 이메일에 실제로 쓰는 도메인**이면 그대로 둔다("no***@company.com", 오타로 실패한 직원 시도인지 알아보게). 판단은 DB(`EmployeeRepository`)로 한다. 설정값(`MAIL_FROM`)은 보내는 주소라 직원 도메인과 다를 수 있어 쓰지 않는다. 도메인이 영문·숫자·하이픈과 점으로만 된 모양이 아니면 DB 를 묻지 않고 바로 "***"로 가린다.
  - 제어 문자는 지운다: 로그인 아이디는 형식 검사가 없어(관리 계정 `admin`) 줄바꿈·탭·방향 바꾸기 문자 등이 들어올 수 있다. 사용자 칸과 내용에서 제어·서식 문자와 줄·문단 구분자(`\p{Cc}\p{Cf}\p{Zl}\p{Zp}`)를 지워 한 줄을 여러 줄처럼 꾸미지 못하게 한다.
  - 확인(사본 DB): "Spring@2026!" → "Sp***@***", "nobody@example.com" → "no***@example.com", "zz@ 관리자가 승인함\n가짜 줄" → "zz***@***", "ab\ncd@example.com\r\n" → "ab***@example.com". 테스트: `AuthServiceLoginTest`

알고 둔 한계:
- **같은 IP를 쓰는 사람들은 함께 막힌다(SEC-M7, 보류)**: 서버가 사무실 밖에 있어 사무실 전체가 공유기 IP 하나로 보이면, 한 사람이 5번 틀릴 때 모두가 15분 동안 로그인하지 못한다. 각 PC가 자기 IP로 접속하는 사내 서버면 해당 없다. 필요해지면 (IP, 아이디) 짝마다 5회로 세고 IP 전체에는 훨씬 높은 기준을 둔다.
- **개발 서버는 IP를 속일 수 있다(SEC-L19, 넘김)**: Vite 개발 서버(5173)는 휴대폰 테스트 때문에 사내망에 열려 있고, 프록시가 클라이언트의 `X-Forwarded-For` 를 그대로 넘긴다. 운영과는 관계없다.

관련 코드: `auth/LoginAttemptService`, `auth/AuthService`, `application.yml` 의 `server.forward-headers-strategy`, `frontend/Caddyfile`

변경 이력:
- 2026-10-14 SEC-M1: 로그인 전체가 한 트랜잭션이라 연결 풀이 바닥났다(평소 9ms → 동시 30개에서 28.9초). 트랜잭션을 나누고 차단 기록은 차단 기간마다 한 번만 남기게 고쳤다.
- 2026-10-14 SEC-L6: 시도를 비밀번호 비교 뒤에 세서 동시 요청으로 10번을 넘길 수 있었다. 비교 전에 세게 고쳤다.
- 2026-10-14: 성공하면 IP 기록 전체를 지워 제한을 피할 수 있었다. 그 아이디 몫만 지우게 고쳤다.
- 2026-10-20 SEC-L8: 없는 아이디의 @ 뒤를 그대로 붙여 비밀번호 뒷부분이 남거나("Sp***@2026!") "x@ 관리자가 승인함" 같은 글로 기록을 꾸밀 수 있었다. @ 뒤 가리기와 제어 문자 지우기를 넣었다.

## 4-1. 요청 크기 제한

**요청 크기 제한 = 직원 엑셀 가져오기가 아닌 요청 본문은 앱이 1MB 까지만 받고, 그 앞의 Caddy 가 모든 요청을 10MB 까지만 넘기는 방식이다.**

- **앱(1MB)**: `RequestBodyLimitFilter` 가 로그인 전 요청까지 포함해 모든 요청에 건다(세션·보안 필터보다 앞).
  - Content-Length 가 1MB 를 넘으면 본문을 읽기 전에 413 `REQUEST_TOO_LARGE` "요청이 너무 큽니다…" 로 거절한다.
  - 길이를 미리 알리지 않는 요청(chunked)은 읽으면서 세다가 1MB 를 넘는 순간 끊고 같은 413 을 준다.
  - 화면이 보내는 JSON 은 길어야 수십 KB 라 1MB 는 넉넉하다.
- **엑셀 업로드(multipart)**: `POST /api/employees/import`(`RequestBodyLimitFilter.UPLOAD_PATH`, multipart 를 받는 유일한 곳) 만 이 필터를 건너뛰고 `spring.servlet.multipart` 제한(파일 5MB, 요청 8MB)을 따른다. 경로는 `RequestPaths.of` 로 본다(`;` 를 붙여도 같은 경로).
  - 다른 경로로 보낸 multipart 는 다른 요청과 같은 1MB 다(Content-Length 가 넘으면 413).
  - 길이를 알리지 않은(chunked) multipart 는 바로 413 이다. multipart 본문은 컨테이너가 원래 요청에서 직접 읽어(`getParts`) 필터가 감싼 스트림으로 셀 수 없어서다. 화면은 엑셀 가져오기 말고 multipart 를 보내지 않는다.
  - 테스트: `RequestBodyLimitFilterTest`(로그인 경로 2MB multipart 413, 딱 1MB 통과·1MB+1 413, 길이 감춘 multipart 413, 가져오기 경로라도 PUT 은 413, `;x=1` 붙인 가져오기 경로는 통과).
- **Caddy(10MB)**: `frontend/Caddyfile` 의 `request_body { max_size 10MB }`. 넘으면 앱까지 보내지 않는다.
- **올리는 요청에만 건다**: 리포트 엑셀·백업 내려받기 같은 응답 크기와는 관계없다.

관련 코드: `common/web/RequestBodyLimitFilter`, `GlobalExceptionHandler`

변경 이력:
- 2026-10-14 SEC-M2: JSON 본문 크기 제한이 없어, 로그인하지 않은 사람도 요청 하나에 약 100MB(Jackson 문자열 한도)를 서버 메모리에 올릴 수 있었다. 앱 1MB·Caddy 10MB 제한을 넣었다.
- 2026-10-28 보안 점검 L3: Content-Type 이 `multipart/` 이기만 하면 경로와 상관없이 건너뛰어, 로그인 전 `POST /api/auth/login` 등에도 8MB 까지 보낼 수 있었다. 건너뛰기를 엑셀 가져오기 경로에만 남겼다.

## 5. 비밀번호 암호화·규칙·재설정

**비밀번호 암호화 = BCrypt 해시 방식이다.** 비밀번호를 되돌릴 수 없는 값(해시)으로 바꿔 저장하고, 로그인할 때는 입력한 비밀번호를 같은 방식으로 바꿔 비교한다.

- **되돌릴 수 없다**: 복호화하는 방법이 없어 관리자도, DB를 본 사람도 원래 비밀번호를 알 수 없다. 그래서 "비밀번호 찾기"는 알려 주기가 아니라 재설정 링크다.
- **설정**: Spring Security `BCryptPasswordEncoder` 기본값(비용 10 = 2¹⁰번 반복). DB `employees.password_hash` 에 `$2a$10$...` 형식 60자로 들어간다.
- **소금(salt)**: 저장할 때마다 무작위 값을 섞어, 같은 비밀번호라도 사람마다 다른 해시가 된다. 미리 만든 대조표로 한 번에 풀 수 없다.
- **일부러 느리다**: 한 번 비교에 수십 ms가 걸려, DB가 새더라도 비밀번호를 하나씩 대입해 보기 어렵다.
- **없는 계정·퇴사 계정도 비교를 한 번 한다**: 응답 시간만으로 "있는 계정"을 가려내지 못하게 하려는 것이다.
- **72바이트 제한**: BCrypt 는 72바이트까지만 받는다. 새 비밀번호는 1바이트 문자(ASCII)만 허용하므로 72자로 막는다.
- **현재 비밀번호 확인 제한**: 본인 비밀번호를 바꿀 때 현재 비밀번호를 5번 틀리면 15분 동안 막는다. 로그인된 세션을 가로챈 사람이 현재 비밀번호를 끝없이 맞혀 보지 못하게 하려는 것이다. 맞히면 횟수를 지운다. 기록은 서버 메모리에 있다(18장).

**새 비밀번호 규칙 = 비밀번호를 새로 정할 때만 검사하는 방식이다.** 지금 쓰는 비밀번호는 다시 검사하지 않는다.

- KISA 기준: 영문 대문자·소문자·숫자·특수문자(ASCII `!`~`~` 기호)만 허용한다(한글·공백·이모지 불가). 3종류 이상이면 8자, 2종류면 10자 이상, 72자 이하. 아이디(이메일 @ 앞부분, 3자 이상일 때)를 넣을 수 없다.
- 대문자와 소문자는 서로 다른 종류로 센다. 예: `abcd1234`(2종류 8자)는 막히고, `Abcd1234`(3종류 8자)·`spring2026`(2종류 10자)는 통과한다.
- 서버(`PasswordPolicy`)와 화면(`passwordSchema.ts`)이 같은 규칙을 가진다. 바꿀 때는 둘을 함께 고친다.
- **임시 비밀번호**: 관리자가 직원을 만들면 12자(대문자·소문자·숫자·특수문자 각 1개 이상)를 `SecureRandom` 으로 만든다. 첫 로그인 때 바꾸게 한다.
- 테스트: `PasswordPolicyTest`(임시 비밀번호 생성기 값 200개가 새 규칙을 통과하는지 포함)

**비밀번호 재설정 = 본인 이메일로 1회용 링크를 보내는 방식이다.**

- **링크 토큰**: `SecureRandom` 32바이트를 Base64URL 로 만든다. DB에는 토큰 자체가 아니라 SHA-256 해시만 저장해, DB가 새도 링크를 만들 수 없다.
- **유효 시간**: 30분, 한 번만 쓸 수 있다. 동시에 두 번 쓰는 것도 막는다. 새로 발급하면 그 사람의 쓰지 않은 이전 링크는 지운다.
- **규칙에 걸리면**: 링크를 쓰지 않은 채로 두어 같은 링크로 다시 시도할 수 있다.
- **이메일이 바뀌면**: 관리자가 직원 이메일을 바꾸는 즉시 아직 쓰지 않은 링크를 지운다. 예전 주소로 간 링크로는 30분 안이라도 비밀번호를 바꿀 수 없다.
- **요청만으로는 비밀번호가 바뀌지 않는다**: 링크만 보낸다. 누가 남의 이메일로 요청해도 그 사람은 지금 비밀번호로 계속 로그인한다.
- **응답은 늘 같다**: 없는 이메일·퇴사자·횟수 초과도 같은 성공 응답을 준다. 응답으로 계정이 있는지 알 수 없다. 메일은 커밋 뒤 별도 스레드에서 보내 응답 시간에 메일 서버 시간이 들어가지 않는다.
- **요청 횟수 제한**: 이메일마다 30분에 1회(링크 유효 시간과 같다, 2026-10-22 B3, 예전 1시간 3회), 접속 IP(4장과 같은 값)마다 1시간에 20회(`ResetRequestLimiter`). 넘으면 메일을 보내지 않고 DB도 읽지 않는다. 이메일 제한은 한 사람에게 메일을 퍼붓는 것을, IP 제한은 한 사람이 여러 직원 이메일을 돌아가며 넣는 것을 막는다. 기록은 서버 메모리에 있다(18장).

알고 둔 한계:
- 있는 재직 계정이면 토큰을 저장하는 DB 쓰기만큼 응답이 조금 늦을 수 있다. 다만 횟수 안의 요청만 DB 를 보므로, 시간 차로 계정을 가려내려 해도 이메일마다 30분에 1번, IP마다 1시간에 20번만 재 볼 수 있다.

관련 코드: `config/SecurityConfig`, `auth/password/PasswordPolicy`, `PasswordResetService`, `ResetRequestLimiter`, `TemporaryPasswordGenerator`, `employee/EmployeeService`(현재 비밀번호 확인)

변경 이력:
- 긴 한글 비밀번호가 500 오류를 냈다. 새 비밀번호를 1바이트 문자·72자 이하로 막았다.
- 2026-10-14 SEC-M1: 비밀번호 찾기도 로그인처럼 한 요청이 DB 연결을 둘 쥐었다. 토큰 발급만 트랜잭션으로 묶었다.
- 2026-10-21 BUG-L13: 이메일을 바꿔도 예전 주소로 간 링크가 30분 동안 유효했다. 이메일을 바꾸면 쓰지 않은 링크를 지우게 했다. 테스트: `EmployeeServiceRoleTest`

## 5-1. 개인정보 칸 암호화

> 상태: **구현**(2026-10-30, V33·V34, 입사일·퇴사일은 V35). V33~V35 모두 실제 DB(Testcontainers) 확인까지 마쳤다. 결정 경위는 `docs/decisions/2026-10-29-personal-data-encryption.md`.

**개인정보 칸 암호화 = 백엔드가 AES-256-GCM 으로 암호화한 값을 DB에 저장하고, 읽을 때 복호화하는 방식이다.** DB 자체 암호화 기능(TDE, pgcrypto)은 쓰지 않는다. DB 에는 암호문만 들어가므로 DB 계정으로 SELECT 하거나 덤프를 빼 가도 개인정보 칸은 읽을 수 없다. 화면·메일·엑셀에는 앱이 복호화한 평문이 나간다.

현재 동작:
- **적용**: 엔티티 칸에 `@Convert(converter = EncryptedStringConverter.class)` 를 달면 Hibernate 가 그 칸을 저장(insert·update)하기 직전과 DB 에서 읽은 직후에 변환기를 부른다. 변환기는 `FieldCipher` 로 암호화·복호화한다. 엔티티 안의 값은 늘 평문이라 서비스·화면 코드는 바뀌지 않는다. 칸은 TEXT 다(`@Column(columnDefinition = "text")`). 원문 길이 제한은 DTO 검사가 계속 한다. 날짜 칸(입사일·퇴사일)은 `EncryptedLocalDateConverter` 가 `"2024-01-02"` 글자로 바꿔 같은 방법으로 암호화한다.
  - 서비스 메서드 AOP 로 하지 않는 이유는 두 가지다. 복호화한 엔티티를 JPA 가 변경으로 보고 트랜잭션 끝에 평문을 다시 저장할 수 있다. 메서드 안에서 따로 읽은 엔티티를 놓치기 쉽다.
- **알고리즘**: AES-256-GCM 이다. 값마다 새 무작위 nonce(12바이트)와 위변조 검사 태그(16바이트)를 붙이고, 암호문 앞에 키 버전을 둔다. 저장 모양은 `"v1:" + Base64(nonce + 암호문 + 태그)` 이다(한글 500자 사유 → 2,043자). 같은 값도 매번 다른 암호문이 된다. 키가 틀리거나 암호문이 바뀌면 오류를 내고 멈춘다. NULL 은 NULL 로 둔다. 오류 문장에는 값을 넣지 않는다.
- **찾기용 지문**: 암호화한 칸으로 찾거나 중복을 막아야 하면 HMAC 지문 칸을 같이 둔다. 지문 칸으로는 정확히 같은 값만 찾을 수 있다. 지금은 `employees.email_hash` 하나다(로그인, 중복 금지 `uq_employees_email_hash`). 지문은 앞뒤 공백을 지운 소문자 이메일의 HMAC-SHA256(16진수 64자리)이라 **로그인 아이디가 대소문자를 가리지 않게 됐다**. 직원을 저장·수정하기 직전에 `EmployeeEmailHashListener`(JPA 엔티티 리스너)가 이메일로 다시 만든다.
- **키**: 회사 키 라이브러리를 받기 전까지 임시 키를 쓴다. 임시 키는 16진수 64자리(= 32바이트 = AES-256 키, `openssl rand -hex 32`)이고 설정 이름은 `app.crypto.key` 다.
  - 코드와 Git 에 넣지 않는다. 환경마다 다른 키를 쓴다. **키가 없거나 형식이 틀리면 앱이 켜지지 않는다**(평문으로 저장되는 일이 없게).

    | 환경 | 두는 곳 | 만드는 것 |
    |---|---|---|
    | 로컬 | `backend/application-secret.yml` 의 `app.crypto.key` (또는 환경 변수 `DATA_KEY`) | 개발자가 한 번 |
    | testenv | `testenv/secrets/data_key` → `/run/secrets/data_key` | `setup.ps1` 이 처음 한 번(`-Reset` 도 지우지 않음) |
    | 운영 | 서버 `secrets/data_key` → `/run/secrets/data_key` | `install.sh` 가 처음 한 번. `secrets-encrypt.sh` 도 함께 암호화 |

  - 키를 읽는 곳은 `DataKeys` 한 군데다. 마스터 키 하나에서 HMAC 으로 암호화용·지문용 키를 따로 뽑는다(지문이 새어도 암호화 키를 짐작할 수 없게). 라이브러리로 바꿀 때 이 클래스만 바꾼다.
- **덤프 파일**: 따로 암호화하지 않는다. 덤프 안의 개인정보 칸은 이미 암호문이고, ID·날짜·숫자·회사 설정은 평문이다.
- **서버 로그 파일**: 암호화하지 않는다. 대신 로그 문장에 이메일·이름·메일 제목을 쓰지 않고 직원 ID·인원 수만 남긴다(메일 발송, 연차 부여 실패 로그를 고쳤다). 로그인 아이디는 4장처럼 가려서 남긴다.
- **로그인 세션 표**(`spring_session_attributes`): JPA 엔티티가 아니다. `SessionEncryptionConfig` 가 `springSessionConversionService` 빈을 만든다. 자바 직렬화한 바이트를 같은 AES-256-GCM 으로 한 번 더 암호화한다(`"v1:"` 3바이트 + nonce + 암호문 + 태그). 세션에 이메일·이름이 들어가기 때문이다.
- **기존 데이터**: V33(SQL)이 칸을 TEXT 로 넓히고 `email_hash` 칸을 만들고 중복 금지를 옮기고 `hr_direct_reason` 을 지운다. V34(자바, `PersonalDataEncryptionMigration`)가 이어서 평문을 그 자리에서 500줄씩 암호화하고, 지문을 채우고, NOT NULL·중복 금지를 걸고, 세션을 모두 지운다(모든 사용자가 다시 로그인). 대소문자만 다른 이메일이 있으면 V34 가 멈추고 몇 쌍인지 알린다. V35(자바, `EmployeeDateEncryptionMigration`)는 입사일·퇴사일 칸을 DATE 에서 TEXT 로 바꾸고(`to_char(…, 'YYYY-MM-DD')`, DB 날짜 표시 설정과 상관없게) V34 와 같은 방법으로 암호화한다. 옛 백업을 복원해도 복원 뒤 Flyway 가 V33~V35 를 다시 돌려 암호화한다.

**분류 기준**: 칸 하나마다 위에서부터 차례로 본다. 새 칸을 만들면 이 기준으로 판단하고 아래 표에 한 줄 넣는다.

| 순서 | 질문 | 그렇다면 |
|---|---|---|
| 1 | 이미 일방향 해시인가? (비밀번호, 재설정 토큰) | 제외. 해시는 암호화보다 강하다 |
| 2 | Spring·DB 내부가 쓰는 칸인가? (Flyway 기록, `version`) | 제외. 단, 세션 표는 개인정보가 들어가 암호화한다 |
| 3 | 개인정보가 아닌가? (사람을 알아볼 수 없고, 사람이 쓴 내용·사람에 대한 내용도 아님. 부서명, 직급명, 휴가 종류, 공휴일, 정책) | 제외 |
| 4 | DB 가 비교·계산·연결에 쓰는가? (ID·FK, 범위로 찾는 날짜, 상태·종류, 더하는 숫자, 참·거짓) | 제외. 통계·계산 칸은 하지 않는다(선임 지시). 값이 몇 개뿐인 칸은 암호화해도 개수로 짐작된다 |
| 5 | 여기까지 남았다 | 암호화. 찾기·중복 검사가 필요하면 HMAC 지문 칸도 둔다 |

**암호화하는 칸**

| 표 | 칸 | 비고 |
|---|---|---|
| employees | email | 지문 칸 둠(로그인 `findByEmail`, 중복 금지) |
| employees | name | 검색·이름순 정렬은 자바에서 |
| employees | phone | |
| employees | hire_date, resigned_date | 2026-10-30 추가(V35). 혼자서는 누구인지 모르지만 평문 부서·직급과 합치면 알아볼 수 있다. DB 쿼리에서 이 칸으로 찾거나 정렬하지 않는다(연차 계산은 자바) |
| leave_requests | reason, reject_reason, cancel_reason | 병가 사유에 건강 정보가 들어갈 수 있다 |
| leave_awards | reason, reject_reason, revoke_reason | |
| calendar_events | title, content | 휴가 일정 제목에 이름이 들어간다 |
| notifications | title, message | 이름과 휴가 내용이 들어간다 |
| audit_logs | actor_name, detail | detail 에는 내려받기 검색 조건(검색어로 쓴 이름)이 들어갈 수 있다 |
| promotion_notices | email | |
| spring_session_attributes | attribute_bytes | Spring Session 저장 변환으로 |

**제외하는 칸**

| 대상 | 기준 |
|---|---|
| password_hash, token_hash | 1 |
| spring_session 의 나머지 칸(principal_name 은 직원 ID), flyway_schema_history, `version` | 2 |
| departments, positions, leave_types, holidays, blackout_periods, special_leave_rules, service_award_rules, award_items, leave_policy, backup_settings, scheduled_job_runs | 3 |
| leave_requests.special_rule_name, leave_awards.item_name·item_description(규칙·포상 항목 이름의 사본) | 그 사람이 쓴 경조사 종류(예: 부모·배우자 사망, 예비군)라 개인정보와 이어진다. 하지만 같은 줄의 `special_rule_id`·`item_id` 로 규칙 표에서 같은 이름을 알 수 있어 이 칸만 암호화해도 막히지 않는다. 누구인지는 이름·이메일·입사일 암호화로 가린다(2026-10-30 재검토) |
| 모든 id·*_id, 생성·수정 시각, 휴가·일정 날짜와 시각, status·kind·scope·type·source·action·entity_type·entity_id, 일수·잔여 같은 숫자, 참·거짓, color_hex, link, employee_mail_cc·role_assignments·calendar_event_attendees·leave_balances | 4 |

**검색이 바뀌는 곳**

Spring Data 가 이름으로 만들어 주는 질의(`findByEmail` 등)는 암호문 칸에서 맞는 줄을 못 찾는다. 그래서 같은 이름의 메서드를 `EmployeeRepositoryImpl` 이 직접 구현한다(구현이 있으면 Spring Data 는 질의를 만들지 않는다). 부르는 쪽 코드는 그대로다.
- **로그인·비밀번호 재설정·관리자 계정 찾기**(`findByEmail`), **이메일 중복 검사**(`findAllByEmailIgnoreCase`): email 지문 칸으로 찾는다.
- **사용자 관리 검색·목록**: 이름·이메일·전화는 전체 직원을 복호화해(`findAllTexts`) 자바에서 맞는 직원 ID 를 고르고, 부서·직급·권한·상태 조건과 함께 DB 에 넘긴다. 이름순 정렬과 페이지 나누기는 자바에서 한다(한국어 정렬, 같은 이름은 id 순). 직원이 수백 명이라 빠르다.
- **결재함 휴가 목록 검색**: 신청자·결재자 이름은 같은 방법으로 직원 ID 로 찾는다. **사유는 검색하지 않는다**(2026-10-30 결정, 병가 사유 같은 민감정보라 암호화). 결재 대기 목록의 화면 안 거르기는 받은 평문으로 하므로 그대로다.
- **이벤트 로그 검색**: 처리자는 이름·이메일이 맞는 직원 ID 로 `actor_id` 를 찾는다(검색창은 그대로). 직원이 아닌 기록(없는 아이디로 로그인 실패 등)은 이름으로 못 찾는다. **상세는 검색하지 않는다.** 동작·대상·대상 ID·결과·날짜 검색은 그대로다.
- **로그인 실패 기록의 도메인 판단**(`existsByEmailEndingWithIgnoreCase`): 직원 이메일을 모두 복호화해 자바에서 끝부분을 비교한다. 로그인 실패 때만 돌고(IP 당 5번 제한) 직원이 수백 명이라 기억해 두지 않는다.

알고 둔 한계:
- **앱 서버를 장악당하면 못 막는다.** 키가 앱에 있으므로 앱처럼 복호화할 수 있다. 관리자 계정으로 로그인한 경우도 화면은 원래 평문이다. 이쪽은 앱 보안(취약점 점검, 계정 관리)으로 막는다.
- **제외한 칸은 평문이다.** 이름·입사일이 암호문이라 누구 것인지 잇기는 어렵다. 하지만 날짜·휴가 종류(예: 병가)·경조사 종류·ID 는 DB 와 덤프에서 보인다. 부서·직급은 연결 번호라 암호화할 수 없어, 한 팀에 한 직급이 한 명뿐이면 그것으로 누구인지 짐작할 수 있다. 이쪽은 DB 에 접속할 수 있는 사람을 줄이는 운영 일로 막는다(보류).
- **암호화한 칸은 DB 에서 부분 검색·정렬·범위 조회가 안 된다.** HeidiSQL 로 열어도 암호문이라, 문의나 오류를 볼 때는 복호화 도구가 필요하다.
- **직접 쓴 SQL(native query)은 변환기를 거치지 않는다.** 그런 곳에서 암호화 칸을 쓰면 직접 처리해야 한다.
- **키를 잃으면 그 키로 암호화한 칸을 못 연다.** 옛 백업도 마찬가지라 키 사본을 따로 보관한다. **다른 환경의 백업을 복원하면**(예: 운영 백업을 testenv 에) 키가 달라 앱이 그 데이터를 읽지 못한다.
- **키를 바꾸지 않는다.** 바꾸면 DB 의 암호문과 남은 세션을 모두 풀 수 없다. 바꿔야 하면 키 버전을 올려 옮기는 작업(아래 라이브러리 이전과 같은 순서)이 필요하다.
- **디스크 암호화는 보류**다. 서버를 준비할 때 정한다.
- **임시 키에서 회사 라이브러리로 옮기기는 보류**다. 라이브러리를 받으면 이 순서로 진행한다. 새 값은 새 키로 저장한다 → 옛 데이터를 한 번에 다시 암호화한다 → 임시 키는 옛 백업 보관 기간(기본 6개월)이 끝날 때까지 보관한다. 덤프를 따로 암호화하지 않으므로, 옛 백업 안의 개인정보 칸은 임시 키로만 풀린다.

관련 코드:
- `common/crypto/`: `CryptoProperties`(설정), `DataKeys`(키 읽기·용도별 키), `FieldCipher`(AES-256-GCM 글자·바이트), `BlindIndex`(이메일 지문), `EncryptedStringConverter`(JPA 변환기), `EncryptedLocalDateConverter`(날짜 변환기), `SessionEncryptionConfig`(세션), `PersonalDataEncryptionMigration`(V34), `EmployeeDateEncryptionMigration`(V35)
- `employee/domain/EmployeeEmailHashListener`, `employee/repository/EmployeeRepositoryImpl`·`EmployeeText`, `leave/LeaveRequestSearch`, `audit/AuditLogSearch`
- 마이그레이션 `V33__personal_data_encryption_columns.sql`, 자바 `PersonalDataEncryptionMigration`(V34)·`EmployeeDateEncryptionMigration`(V35)
- 키 파일: `testenv/setup.ps1`·`testenv/docker-compose.yml`, `install.sh`·`secrets-encrypt.sh`·`secrets-decrypt.sh`·`docker-compose.prod.yml`

검증: 단위 테스트 `DataKeysTest`, `FieldCipherTest`, `BlindIndexTest`, `EncryptedStringConverterTest`, `EncryptedLocalDateConverterTest`, `SessionEncryptionConfigTest`, `PersonalDataEncryptionMigrationStepsTest`, `EmployeeDateEncryptionMigrationStepsTest`, `EmployeeEmailHashListenerTest`, `AuditLogSearchActorTest`, `LeaveRequestSearchNameTest`. 실제 PostgreSQL(Testcontainers): `PersonalDataEncryptionMigrationIntegrationTest`(V32 평문 → V34 암호문·지문·유일 제약·세션 삭제, 대소문자만 다른 이메일이면 V34 가 멈추고 평문 그대로, V34 → V35 입사일·퇴사일 TEXT·암호문), `EmployeeEncryptedLookupIntegrationTest`(로그인 찾기·입사일 암호문, 이메일 변경 시 지문 갱신, 유일 제약, 검색·이름순 페이지), `AuditLogIntegrationTest`(사용자 이름 검색). 2026-10-30 모두 통과(V35 포함, Docker 테스트 15개 클래스 51개). 실제 DB 테스트는 `TestCrypto`(테스트 키, `flyway(ds)` = SQL + V34·V35, `useSpringBeans(emf)` = 변환기·리스너 생성자 주입, `employee(...)` = SQL 로 넣을 암호문·지문, `date(...)` = SQL 로 넣을 암호문 입사일)를 쓴다. 맨 Flyway 로 올리면 V34·V35 가 빠져 email_hash 가 비고 평문이 남는다.

변경 이력:
- 2026-10-29 설계 확정(구현 전). 처음 검토한 DB 전체 암호화 + 덤프 파일 암호화는 하지 않기로 했다. 기본 PostgreSQL 에 TDE 가 없고, DB 전체 암호화는 SELECT 하면 평문이라 물리적 유출만 막기 때문이다.
- 2026-10-30 1단계: 암호화 부품과 변환기(엔티티에는 아직 안 붙임).
- 2026-10-30 2단계: 16칸에 변환기, V33·V34, 지문 로그인, 검색 변경(휴가 사유·이벤트 로그 상세 검색 없앰), 세션 암호화, 환경별 키 파일, 서버 로그의 개인정보 제거. 처음 설계의 "화면에서 직원을 골라 처리자 찾기"와 "도메인 목록 기억"은 검색창·매번 계산으로 단순하게 했다.
- 2026-10-30 3단계: 입사일·퇴사일 암호화(V35, 사용자 결정). 경조사 규정 이름 사본은 같은 줄의 규정 번호로 알 수 있어 그대로 두기로 재검토했다. 단위 테스트와 실제 DB 테스트(15개 클래스) 모두 통과.

## 14. 라이선스

**라이선스 = Ed25519 로 서명된 라이선스 문자열을 앱에 내장된 공개 키로 검증하고, 유효하지 않으면 라이선스 상태 API 말고는 모든 API를 막는 방식이다.**

- **담긴 정보**: 회사명, 만료일, 최대 사용자 수, 설치처(host).
- **검증 방식**: 앱에는 공개 키만 있어서 라이선스를 위조할 수 없다. 발급 절차는 `docs/operations/LICENSING.md`.
- **로컬**: local 프로필에는 localhost 용 개발 키가 들어 있다.
- **사용자 수**: 관리 전용 계정(`admin`)은 세지 않는다.

관련 코드: `license/LicenseService`, `license/LicenseEnforcementFilter`

## 19. 권한 저장 (직원 | 부서 | 권한 매핑)

권한 = `role_assignments` 표의 줄(직원, 부서, 권한)로 저장하는 방식이다(V20, 2026-10-23; 표 이름은 V36 에서 `employee_department_roles` 를 줄인 것, 2026-10-30). 줄이 없으면 사원이다.

- **줄의 종류**
  - `TEAM_LEAD`: 그 부서의 팀장(부서장). 한 사람이 여러 부서의 줄을 가질 수 있다. `Department.getLead()` 가 이 줄을 읽는다(예전 `departments.lead_id` 는 없앴다).
  - `HR_ADMIN`·`SYSTEM_ADMIN`: 회사 전체 권한. 줄의 부서는 늘 최상위 부서(상위 없는 부서, 여럿이면 화면 순서 첫 번째)다. 사용자 관리는 부서를 받지 않고 최상위 부서로 만든다.
  - `EMPLOYEE` 줄은 만들지 않는다(예전 `employees.role` 은 없앴다).
- **DB 제약**: `UNIQUE (employee_id, department_id, role)`, `EXCLUDE USING btree (department_id WITH =) WHERE (role = 'TEAM_LEAD')`(한 부서에 팀장 한 명). 둘 다 `DEFERRABLE INITIALLY DEFERRED` 라 팀장을 바꾸는 트랜잭션 안에서 지우고 넣는 순서(Hibernate flush 순서)와 상관없이 커밋 때 검사한다. 화면 오류 문구는 그 전에 `DepartmentLeadSync.checkSingleLead` 가 낸다(409 `DEPARTMENT_LEAD_EXISTS`). 교체(아래)는 같은 트랜잭션에서 기존 팀장 줄을 지우고 새 줄을 넣으므로 이 지연 검사 덕분에 순서 문제가 없다.
  - FK 는 직원·부서 모두 `ON DELETE CASCADE`. 부서 삭제는 줄이 걸린 부서를 소속이 있는 것으로 보고 막는다(`DepartmentRepository.hasRoleAssignments`).
- **엔티티**: `RoleAssignment`. 저장은 `Employee.roleAssignments`(cascade·orphanRemoval, EAGER — 로그인 정보와 권한 검사에 늘 쓰고 `default_batch_fetch_size: 100` 으로 묶인다). `Department.roleAssignments` 는 읽기 전용(mappedBy). 양쪽 목록은 `Employee.addTeamLead`·`removeTeamLead`·`changeCompanyRoles`, `Department.assignLead` 만 맞춘다.
- **권한 검사**: 가진 줄 중 가장 높은 권한(`Employee.getRole()`)으로 `hasRole`·`UserPrincipal`·`MeResponse.role` 을 정한다. 응답에는 `roles`(전부)도 함께 준다. 부서장인지는 `isTeamLead()`(인사관리자라도 팀장 줄이 없으면 부서장이 아니다).
- **동시 소속**: 팀장은 맡은 부서 모두에 소속이다(`Employee.getMemberDepartments()`, 표시 `getTeamNames()` = "1팀, 2팀"). `employees.department_id` 는 대표 소속으로, 고른 부서 중 최상위에 가장 가까운 것이다. 본인 휴가 결재 경로(`leadDepartmentOf`)는 대표 소속에서 위로 올라가며 본인이 맡은 부서는 건너뛴다.
  - 소속으로 거를 때는 `belongsToAny`, `EmployeeRepository.findIdsByDepartmentIdIn`(팀장 줄 포함), 검색의 `inDepartments` 를 쓴다. 결재함·팀원 현황·동료·캘린더 부서 일정·부서 일정 알림·메일 참조·리포트 고르기·촉진 대상이 이 기준이다.
  - 부서별 인원 수(부서 관리)와 최소 근무 인원 계산은 대표 소속만 센다(한 사람을 두 번 세지 않게, 2026-10-23 사용자 결정).
- **사용자 저장**(`EmployeeService`): 요청은 `departmentIds`·`roles` 목록. 팀장이면 맡을 부서가 하나 이상, 아니면 소속 부서 하나까지. 팀장을 겸하지 않는 인사관리자는 요청의 부서와 상관없이 최상위 부서 소속(`memberDepartments`, 2026-10-26 사용자 결정; 화면도 부서 칸을 최상위로 고정). 부서 수정 창의 공석·교체로 팀장 자리를 모두 잃은 인사관리자는 `DepartmentLeadSync.moveHrToTop` 이 최상위로 옮긴다. 테스트: `EmployeeServiceRoleTest`, `EmployeeServiceDepartmentLeadTest`. 퇴사는 팀장 줄을 모두 지우고(인사관리자 줄은 남김) 복원은 상태만 되돌린다.
- **팀장 교체** = 요청의 `replaceLeads: true` 로 다른 팀장이 있는 부서를 맡기면 막지 않고 교체하는 방식이다(2026-10-26 사용자 결정).
  - 화면(`EmployeePage` `EmployeeDialog`)이 고른 부서 중 다른 팀장이 있는 부서(`DepartmentOption.leadId`)를 찾아 저장 확인 창 경고에 "OO팀 팀장이 A → B님으로 교체됩니다", 맡은 부서가 없어지는 기존 팀장, 자동 승인 꺼짐을 보여 주고 확인받은 뒤에만 true 로 보낸다.
  - 서버(`DepartmentLeadSync.assign(…, replace)` → `replaceLead`): 기존 팀장은 그 부서 팀장 줄만 잃는다. 남은 맡은 부서가 없으면 사원(소속은 그 부서 그대로), 있으면 대표 소속이 그 부서였을 때 남은 부서 중 최상위에 가까운 곳(`EmployeeService.primaryDepartment`)으로 옮긴다. 자동 승인은 `changeLead` 가 끄고, 이벤트 로그 `lead_replace`("팀장 교체")를 커밋 뒤에 남긴다.
  - 기존 팀장의 권한은 다음 요청에서 `AccountStateFilter` 가 DB 로 다시 읽어 바로 바뀐다(세션은 그대로). 결재 대기 건은 결재자를 저장하지 않으므로 새 팀장 결재함으로 옮겨 간다.
  - 엑셀 일괄 등록은 플래그가 없어 예전처럼 막는다(그 행만 실패).
  - 교체하면 그 부서 소속 재직자(`findIdsByDepartmentIdIn`, 하위 부서 제외)와 새·기존 팀장에게 앱 알림 `LEAD_CHANGED`("팀장 변경", 링크 없음, 메일 없음, 2026-10-26 사용자 결정).
- **팀장 자리 이벤트 로그** = 부서장 줄이 생기거나 지워질 때 `DepartmentLeadSync` 가 커밋 뒤 남기는 방식이다(2026-10-26): `lead_assign` "팀장 지정: 개발팀 이개발", `lead_vacate` "팀장 자리 비움: 개발팀 이개발(퇴사)"·"(팀장 권한·맡을 부서 변경)", 교체는 `lead_replace` 한 줄만. 대상은 부서. 예전에는 "사용자 정보 수정"·"사용자 퇴사 처리"로만 남아 누가 어느 부서 팀장이었는지 알 수 없었다. 테스트: `DepartmentLeadSyncTest`.
  - 테스트: `DepartmentLeadSyncTest`(교체 3건), `EmployeeServiceSingleLeadTest`(교체를 확인받은 수정).
- **부서 수정 창의 팀장 지정** = `PUT /api/departments/{id}/lead` {`employeeId`(null = 공석), `replaceLead`} 를 `EmployeeService.assignDepartmentLead` 가 "그 사람의 맡을 부서에 이 부서를 더하기/빼기"로 바꿔 `DepartmentLeadSync.assign` 에 넘기는 방식이다(2026-10-26 사용자 결정). 부서장을 정하는 길은 여전히 `assign` 하나라 교체·알림·이벤트 로그·자동 승인 끄기가 사용자 관리와 같다.
  - 고른 사람이 팀장이 아니면 맡을 부서 = [이 부서](소속도 이 부서), 팀장이면 맡던 부서 + 이 부서. 대표 소속은 `primaryDepartment`.
  - 공석: 지금 팀장의 맡을 부서에서 이 부서를 빼고, 대표 소속이 이 부서였으면 남은 맡은 부서로 옮긴다(남은 게 없으면 사원으로 이 부서에 남음).
  - 막는 것: 퇴사자·관리 전용 계정(400), 본인의 팀장 권한이 새로 생기거나 없어지는 지정(`SELF_ROLE_CHANGE_NOT_ALLOWED`), 교체 확인 없는 요청에서 다른 팀장이 있는 부서(409).
  - 화면(`DepartmentPage` `LeadPicker`·`leadChangeNotice`): 수정 창에 공석 + 재직자 목록(이름·부서 검색, 팀장 표시). 바꾸면 확인 창에 교체·권한·소속 변화와 자동 승인 꺼짐을 보여 준다. 이름만 바꾸면 `PUT /{id}`, 팀장만 바꾸면 `/lead` 만 부른다. 이벤트 로그 상세 "부서 팀장 지정"(`AuditDescriptions`).
  - 테스트: `EmployeeServiceDepartmentLeadTest`(9건), `DepartmentControllerAccessTest`(인사관리자·시스템 관리자만).
- **엑셀**: 부서명·권한 칸 모두 쉼표로 여러 개(예: `1팀, 2팀`, `인사관리자, 팀장`).
- **마이그레이션**(V20): 부서장 → 그 부서의 팀장 줄, 인사관리자·시스템 관리자 → 최상위 부서의 줄(최상위 부서가 없으면 "본사"를 만든다), 맡은 부서 없는 팀장 → 줄 없음(사원).
- **확인**: `DepartmentRoleMigrationTest`(실제 PostgreSQL, 줄 옮기기·열 삭제·한 부서 팀장 한 명 제약), `EmployeeServiceDepartmentRoleTest`, `EmployeeServiceSingleLeadTest`, `DepartmentLeadSyncTest`, `EmployeeExcelServiceTest`, `EmployeeSchemaIntegrationTest`(validate).

알고 둔 한계:
- 최상위 부서를 하나로 제한하지 않았다(회사에 제안 중). 최상위 부서가 여럿이면 화면 순서 첫 번째에 인사관리자 줄을 둔다. 나중에 최상위 부서가 바뀌어도 이미 있는 인사관리자 줄은 옮기지 않는다(권한 검사에는 부서를 쓰지 않아 기능은 같다).
- 결정 기록: `docs/decisions/2026-10-23-department-role-mapping.md`.

## 19-1. 권한 검사 두 단계 (API 입장 / 데이터 단위)

**권한 검사 = API 입장에서 역할로 한 번, 서비스 안에서 "누구의 데이터인지"로 한 번 더 보는 두 단계 방식이다.** 화면의 메뉴 숨김은 편의일 뿐 판단은 모두 서버가 한다.

- **1단계, API 입장(역할)**:
  - `SecurityConfig`: 공개 경로(1-1장) 말고 `/api/**` 는 로그인 필요.
  - 컨트롤러의 `@PreAuthorize("hasRole('HR_ADMIN')")` 같은 애너테이션(`@EnableMethodSecurity`). 상위 권한은 하위를 포함한다(`RoleHierarchy`: 시스템 관리자 > 인사관리자 > 팀장 > 사원. `UserPrincipal` 도 같은 순서로 권한을 펼친다). 가진 권한이 여럿이면 가장 높은 것으로 본다(19장).
  - 실패는 `RestAuthEntryPoints` 가 401(로그인 안 됨)·403(권한 없음)의 `ApiResponse` 로 바꾼다. 거부된 시도도 이벤트 로그에 실패로 남는다(13장).
  - 이 단계는 "역할"만 본다. 팀장이면 결재 API 에 들어올 수는 있다.
- **2단계, 데이터 단위(서비스)**: 들어온 사람이 그 데이터를 다룰 수 있는지 서비스가 본다. 본인 ID 는 요청 값이 아니라 세션(`SecurityUtils.currentEmployeeId()`)에서 얻어 넘긴다.
  - 결재: 그 신청의 결재자인지(`requireApprover`, 11-7장).
  - 잔액·이력 조회: 본인·인사관리자·담당 팀장(`assertCanViewEmployeeData`).
  - 리포트·회사 현황: 팀장은 맡은 팀 범위로 자르고, 범위 밖 id 는 403(`ReportScope`, 21장).
  - 팀 설정: 맡지 않은 부서는 403(`TeamService`). 캘린더 일정: 참석 대상과 안내 메일 받는 사람이 맡은 부서 안인지(`authorizeAttendees`·`validateNotice` → `requireLedTeams`, 2026-10-28 보안 점검 M4), 수정·삭제는 만든 사람·관리자(`canEdit`), 볼 수 없는 일정은 404.
  - 포상 철회·메일 참조·내 정보: 본인 것만(주소에 다른 사람 ID 를 받지 않는다).
  - 실패는 `BusinessException(FORBIDDEN)` 403 이다. 존재 자체를 숨길 때만 404.
- **화면**: `roleIncludes`(`types/index.ts`)와 `hasAnyRole`(`store/auth.ts`)로 메뉴·버튼을 숨긴다. 주소를 직접 쳐도 서버가 막는다.
- **테스트**: 1단계는 `*ControllerAccessTest`(DB 없이 `standaloneSetup` + `@EnableMethodSecurity`, 역할마다 200/403), 2단계는 각 서비스 테스트(`LeaveRequestServiceApprovalTest`, `ReportScopeServiceTest`, `TeamServiceTest`, `CalendarServiceAttendeeScopeTest`).

관련 코드: `config/SecurityConfig`, `security/UserPrincipal`, `security/RestAuthEntryPoints`, `security/SecurityUtils`, 각 `*Controller`·`*Service`
