#!/usr/bin/env bash
# 로컬 전용. 기존 서버와 DB를 받지 않고 매 실행마다 새로 시작한다.
set -euo pipefail
cd "$(dirname "$0")/.."
for tool in docker k6 java openssl; do
    command -v "$tool" >/dev/null || { echo "$tool 실행 파일이 필요합니다." >&2; exit 1; }
done
./gradlew --console=plain bootJar
jar=$(find build/libs -name 'pin4U_BE-*.jar' ! -name '*-plain.jar' -print)
[[ -f "$jar" ]] || { echo "실행 가능한 jar를 하나만 남겨 주세요." >&2; exit 1; }
umask 077
log=$(mktemp build/k6-server.XXXXXX)
db=""
app=""
cleanup() {
    if [[ -n "$app" ]]; then
        kill "$app" 2>/dev/null || true
        wait "$app" 2>/dev/null || true
    fi
    if [[ -n "$db" ]]; then docker stop "$db" >/dev/null; fi
}
trap cleanup EXIT
trap 'exit 1' INT TERM

password=$(openssl rand -hex 32)
secret=$(openssl rand -hex 32)
db=$(POSTGRES_PASSWORD="$password" docker run --rm -d -p 127.0.0.1::5432 \
    -e POSTGRES_PASSWORD -e POSTGRES_DB=pin4u_check postgres:16-alpine)
port=$(docker port "$db" 5432/tcp | sed 's/127\.0\.0\.1://')
[[ "$port" =~ ^[0-9]+$ ]]
sql() { docker exec -i "$db" psql -X -qAt -U postgres -d pin4u_check -v ON_ERROR_STOP=1 "$@"; }

for i in {1..40}; do
    if docker exec "$db" pg_isready -h 127.0.0.1 -U postgres -d pin4u_check >/dev/null; then break; fi
    sleep 1
done

env -i PATH="$PATH" HOME="$HOME" \
    SPRING_DATASOURCE_URL="jdbc:postgresql://127.0.0.1:$port/pin4u_check" \
    SPRING_DATASOURCE_USERNAME=postgres SPRING_DATASOURCE_PASSWORD="$password" \
    APP_AI_ENABLED=false APP_KAKAO_ENABLED=false AUTH_HMAC_SECRET="$secret" \
    java -jar "$jar" --server.address=127.0.0.1 --server.port=0 --management.server.port=-1 \
    --spring.config.location=classpath:/application.yml --spring.profiles.active=check >"$log" 2>&1 &
app=$!
for i in {1..90}; do
    if grep -q 'Started Pin4uApplication' "$log"; then break; fi
    if ! kill -0 "$app" 2>/dev/null; then break; fi
    sleep 1
done
http_port=$(sed -nE 's/.*Tomcat started on port ([0-9]+).*/\1/p' "$log")
if [[ ! "$http_port" =~ ^[0-9]+$ ]] || ! grep -q 'Started Pin4uApplication' "$log"; then
    echo "서버 시작 실패. 로그 파일 $log" >&2
    exit 1
fi

sql <<'SQL'
INSERT INTO users (id,nickname,preference_text,created_at,updated_at)
VALUES (101,'부하테스트','카페',now(),now());
INSERT INTO stations (code,name,line,lat,lng) VALUES ('T0001','테스트역','2호선',37.4979,127.0276);
INSERT INTO requests (slug,station_code,owner_user_id,request_message,created_at)
VALUES ('perf-write-001','T0001',101,'지속 등록',now()), ('perf-write-002','T0001',101,'동시 등록',now());
INSERT INTO places (external_id,id_old,place_name,category_name,x,y,created_at,updated_at)
VALUES ('kakao:WRITE-001','WRITE001','테스트 카페','카페','127.0276','37.4979',now(),now());
SQL

run_check() {
    local file=$1 slug=$2 expected=$3 actual
    env -i PATH="$PATH" HOME="$HOME" K6_NO_USAGE_REPORT=true HMAC_SECRET="$secret" \
        BASE_URL="http://127.0.0.1:$http_port" k6 run --quiet "$file"
    actual=$(sql -v slug="$slug" <<'SQL'
SELECT a.recommended_count, count(n.id), count(DISTINCT n.guest_id),
       (SELECT count(*) FROM ai_summary_job WHERE request_slug=:'slug')
FROM request_place_aggregates a LEFT JOIN recommendation_notes n ON n.rpa_id=a.id
WHERE a.request_id=:'slug' GROUP BY a.id;
SQL
    )
    echo "$slug 집계|노트|고유 게스트|요약 작업 = $actual"
    [[ "$actual" = "$expected|$expected|$expected|0" ]]
}
run_check k6/theme3-concurrency.js perf-write-002 50
run_check k6/theme2-async.js perf-write-001 150
