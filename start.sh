#!/bin/bash

COMPOSE_DIR="$(cd "$(dirname "$0")" && pwd)"
LOG=/var/log/omisys-start.log

log()  { echo "[$(date '+%Y-%m-%d %H:%M:%S')] $*" | tee -a "$LOG"; }
warn() { echo "[$(date '+%Y-%m-%d %H:%M:%S')] WARN: $*" | tee -a "$LOG"; }
err()  { echo "[$(date '+%Y-%m-%d %H:%M:%S')] ERROR: $*" | tee -a "$LOG"; }

cd "$COMPOSE_DIR"

# 부하 측정 때만 LOADTEST=1 ./start.sh 로 실행한다. 모니터링과 측정용 override 가 함께 켜진다.
APP_COMPOSE=(docker compose)
if [ "${LOADTEST:-0}" = "1" ]; then
  APP_COMPOSE=(docker compose -f docker-compose.yml -f docker-compose-loadtest.yml)
fi

log "=== omisys startup begin ==="

# 1. 인프라 스택 기동
log "Pulling dep stack images..."
if ! docker compose -f docker-compose-dep.yml --profile search pull; then
  warn "Could not pull every dependency image. Starting with locally cached images."
fi

log "Starting dep stack..."
if ! docker compose -f docker-compose-dep.yml --profile search up -d; then
  err "Dep stack failed to start. Continuing anyway..."
fi
log "Dep stack started."

# 2. Elasticsearch 헬스체크 대기 (최대 5분)
log "Waiting for Elasticsearch..."
ELASTIC_PW=$(grep '^ELASTIC_PASSWORD=' "$COMPOSE_DIR/.env" | cut -d= -f2)
ES_READY=false
for i in $(seq 1 60); do
  if docker exec omisys-es01-1 curl -sf http://localhost:9200 \
       -u "elastic:${ELASTIC_PW}" > /dev/null 2>&1; then
    log "Elasticsearch ready (attempt $i)."
    ES_READY=true
    break
  fi
  sleep 5
done

if [ "$ES_READY" = false ]; then
  err "Elasticsearch not ready after 5 minutes. Services needing ES may fail."
fi

# 3. ES 는 평문 HTTP 다. 지문이 남아 있으면 product · search 가 HTTPS 로 붙어 실패하므로 비운다.
sed -i "s|^ELASTIC_FINGERPRINT=.*|ELASTIC_FINGERPRINT=|" "$COMPOSE_DIR/.env"

# 4. Kafka 헬스체크 대기 (최대 3분)
log "Waiting for Kafka..."
KAFKA_READY=false
for i in $(seq 1 36); do
  if docker exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --list > /dev/null 2>&1; then
    log "Kafka ready (attempt $i)."
    KAFKA_READY=true
    break
  fi
  sleep 5
done

if [ "$KAFKA_READY" = false ]; then
  warn "Kafka not ready after 3 minutes. Kafka-dependent services will retry automatically."
fi

# 5. 앱 서비스 스택 기동
log "Pulling app stack images..."
if ! "${APP_COMPOSE[@]}" pull; then
  warn "Could not pull every application image. Starting with locally cached images."
fi

log "Starting app stack..."
if ! "${APP_COMPOSE[@]}" up -d; then
  err "App stack failed to start cleanly. Containers with restart:always will self-heal."
fi
log "App stack started."

# 6. Config Server 헬스체크 대기 (최대 3분)
log "Waiting for Config Server..."
CONFIG_READY=false
for i in $(seq 1 36); do
  if docker exec config-server curl -sf http://localhost:8888/actuator/health > /dev/null 2>&1; then
    log "Config Server ready (attempt $i)."
    CONFIG_READY=true
    break
  fi
  sleep 5
done

if [ "$CONFIG_READY" = false ]; then
  warn "Config Server not ready after 3 minutes. Dependent services will retry automatically."
fi

# 7. Eureka Server 헬스체크 대기 (최대 5분)
log "Waiting for Eureka Server..."
EUREKA_READY=false
for i in $(seq 1 60); do
  if docker exec eureka-service curl -sf http://localhost:19090/actuator/health > /dev/null 2>&1; then
    log "Eureka Server ready (attempt $i)."
    EUREKA_READY=true
    break
  fi
  sleep 5
done

if [ "$EUREKA_READY" = false ]; then
  warn "Eureka Server not ready after 5 minutes. App services will retry automatically."
fi

# 8. 모니터링 스택 기동 (LOADTEST=1 일 때만)
if [ "${LOADTEST:-0}" = "1" ]; then
  log "Starting monitoring stack..."
  if ! docker compose -f docker-compose-monitoring.yml --profile loadtest up -d; then
    warn "Monitoring stack failed to start cleanly."
  else
    log "Monitoring stack started."
  fi
fi

# 9. 시연용 웹(프론트 + HTTPS). 측정 중에는 자원을 나눠 쓰지 않도록 내린다.
if [ "${LOADTEST:-0}" = "1" ]; then
  log "Stopping web stack for load test..."
  if ! docker compose -f docker-compose-web.yml down; then
    err "Web stack is still running. Load test results may be affected."
  fi
else
  log "Starting web stack..."
  if ! docker compose -f docker-compose-web.yml pull; then
    warn "Could not pull every web image. Starting with locally cached images."
  fi
  if ! docker compose -f docker-compose-web.yml up -d; then
    err "Web stack failed to start."
  fi
fi

log "=== omisys startup complete ==="
