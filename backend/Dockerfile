# ---- Runtime only: 미리 빌드한 실행 jar 를 그대로 구동 ----
# jar 는 로컬에서 `gradlew :backend:bootJar` 로 만들어 backend/app.jar 로 둔다.
# (jar 는 순수 JVM 바이트코드라 빌드 OS와 무관하게 리눅스에서 실행됨)
# 재현성 위해 변형 태그 고정(권장: 운영 CI 에서 @sha256:... 다이제스트로 추가 고정)
FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
ENV TZ=Asia/Seoul
# healthcheck 용 curl, DB 백업용 pg_dump(postgresql-client-16) 설치 + 비-root 사용자 생성 (컨테이너 하드닝)
# Ubuntu(jammy) 기본 저장소의 클라이언트는 14 버전이라 DB(16) 백업을 거부한다 → PostgreSQL 공식 저장소(PGDG)에서 설치
# /backups: 백업 폴더(docker-compose.prod.yml 이 서버 폴더를 연결). 주인은 appuser
# PGDG 서명 키는 받은 뒤 지문을 확인한다: 키가 하나이고 그 지문이 아래 값일 때만 계속한다(2026-11-20 점검 L10).
# 값은 https://www.postgresql.org/download/linux/ubuntu/ 의 "Verify the key" 에 실린 것. PGDG 가 키를 바꿔 빌드가 멈추면
# 그 페이지의 새 값을 확인해 이 값을 고친다(만료일만 늘린 키는 지문이 같아 멈추지 않는다)
ARG PGDG_KEY_FINGERPRINT=B97B0AFCAA1A47F044F244A07FCC7D46ACCC4CF8
RUN apt-get update && apt-get install -y --no-install-recommends curl ca-certificates gnupg \
    && install -d /usr/share/postgresql-common/pgdg \
    && curl -fsSL -o /usr/share/postgresql-common/pgdg/apt.postgresql.org.asc \
       https://www.postgresql.org/media/keys/ACCC4CF8.asc \
    && fpr="$(gpg --batch --show-keys --with-colons /usr/share/postgresql-common/pgdg/apt.postgresql.org.asc \
       | awk -F: '$1=="pub"{p=1;next} p&&$1=="fpr"{print $10;p=0}')" \
    && if [ "$fpr" != "$PGDG_KEY_FINGERPRINT" ]; then \
         echo "PGDG 서명 키 지문이 예상과 다릅니다(받은 값: $fpr). 빌드를 멈춥니다." >&2; exit 1; \
       fi \
    && echo "deb [signed-by=/usr/share/postgresql-common/pgdg/apt.postgresql.org.asc] https://apt.postgresql.org/pub/repos/apt jammy-pgdg main" \
       > /etc/apt/sources.list.d/pgdg.list \
    && apt-get update && apt-get install -y --no-install-recommends postgresql-client-16 \
    && rm -rf /var/lib/apt/lists/* \
    && useradd -r -u 10001 appuser \
    && mkdir -p /backups && chown appuser:appuser /backups
COPY app.jar app.jar
USER appuser
EXPOSE 8080
# 켤 때(최대 2분)는 5초마다 검사해 곧 healthy 를 표시하고, 그 뒤 운영 중에는 5분마다 검사한다.
# 결과는 docker ps 의 STATUS 표시에만 쓰인다(자동 재시작·알림 없음). 급할 때는 /actuator/health 를 직접 부른다.
# --start-interval 은 서버 Docker Engine 25 이상에서만 동작한다. 낮은 버전은 무시하고 5분마다만 검사한다(healthy 표시가 최대 5분 늦음, 다른 컨테이너가 기다리지 않아 실행에는 영향 없음).
HEALTHCHECK --interval=5m --timeout=3s --start-period=2m --start-interval=5s --retries=3 \
  CMD curl -fsS http://localhost:8080/actuator/health || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]
