# 부하테스트

같은 시나리오를 세 번 측정해 비교한다.

| 세트 | 시점 | 상태 |
|---|---|---|
| ① | 기능 완성 전 (현재 상태) | [완료, 2026-12-30](set1/README.md) |
| ② | 기능 완성 후 | [완료, 2026-12-30](set2/README.md) |
| ③ | 병목 개선 후 | 예정 |

## 무엇을 재는가

| 시나리오 | 내용 | 부하 |
|---|---|---|
| browse | 상품 목록 50%, 상품 상세 30%, 검색 20%. 비로그인 | 초당 50 → 100 → 200 → 400 → 600건 |
| order | 장바구니 담기 → 주문 생성 → 결제 승인. 로그인 사용자 1,000명이 돌아가며 실행 | 초당 5 → 10 → 20 → 40 → 80건 |
| coupon | 한정 500장 쿠폰을 1,000명이 동시에 1회 요청 | 동시 1,000 |
| preorder | 한정 500개 사전예약을 1,000명이 동시에 1회 요청 | 동시 1,000 |

- browse와 order는 k6 `constant-arrival-rate`를 쓴다. 서버가 느려져도 정해진 속도로 요청을 보낸다. 단계마다 60초씩 재고 10초 쉰다.
- 가상 사용자는 최대 1,000명이다. 모자라서 보내지 못한 반복은 `dropped`로 센다.
- 요청 사이에 생각 시간(think time)을 두지 않는다. 그래서 "동시 접속자 수"가 아니라 "초당 처리량" 지표다.
- 결과표의 rps는 끝난 요청 수를 60초로 나눈 값이다. 포화된 단계는 60초 뒤 유예 시간에 끝난 요청도 들어가므로 실제보다 약간 높게 나온다.

**성공 기준(`ok`)**: 업무상 성공만 센다. 목록·장바구니·쿠폰은 200, 주문은 결제 주소가 있는 200, 결제는 302다. 게이트웨이 대기열 응답(202)은 성공이 아니다. order의 `ok`는 요청 단위 비율이다. 앞 단계가 실패하면 뒤 단계를 보내지 않는다.

**쿠폰 200의 의미**: ① 시점의 쿠폰 API는 접수만 하고 발급은 Kafka에서 비동기로 한다. 매진 뒤에도 200을 준다. 실제 발급 수는 DB에서 따로 센다.

## 환경

| 역할 | 사양 |
|---|---|
| 앱 서버 | EC2 `m6i.2xlarge` (8 vCPU, 32GiB), gp 볼륨 30GB. 앱·DB·Redis·Kafka·Elasticsearch·모니터링을 모두 이 한 대에서 Docker Compose로 실행 |
| 부하 서버 | EC2 `c6i.large` (2 vCPU, 4GiB), k6 v2.4.0 |
| 네트워크 | 같은 VPC, 같은 가용 영역(ap-northeast-2b). 사설 IP로 요청 |

- 부하 서버를 분리한 이유: 같은 서버에서 k6를 돌리면 k6가 쓰는 CPU가 결과에 섞인다.
- 평소 시연용 사양은 `t3.xlarge`다. T 계열은 CPU 크레딧에 따라 성능이 변해 측정에는 쓰지 않는다.
- 컨테이너 메모리 제한, 이미지 digest, JVM 옵션, DB 설정, 행 수, 인덱스는 세트마다 `env.txt`에 자동으로 기록한다.

**운영과 다른 점**

| 항목 | 측정 설정 | 이유 |
|---|---|---|
| Toss 결제 | 가짜 서버(`toss-mock.py`), 응답 지연 100ms 고정 | 외부 결제사에 부하를 주지 않기 위해 |
| 게이트웨이 동시 활성 사용자 | 5,000명 (운영 100명) | 대기열에 걸리지 않게 해 뒤쪽 서비스의 한계를 재기 위해 |
| 알림 메일 (② 부터) | 같은 서버의 가짜 메일 서버(mailpit) | 실제 메일을 보내지 않기 위해 |
| Prometheus, Grafana, Zipkin | 켬 | 원인 분석용. 서버 자원을 함께 쓴다 |

## 데이터

세트 시작 상태는 MySQL 스냅샷 하나로 고정한다.

- 과거 주문·결제 각 20만 건 (`db.sh bulk`). 인덱스가 없을 때의 영향을 보기 위한 양이다.
- 사용자 약 2.1만 명, 상품 약 650개는 이전 실험과 시드로 쌓인 데이터다.
- `seed.py`가 매번 새로 만드는 것: 측정용 사용자 1,000명의 토큰, 상품 20개(재고 100만), 한정 500개 사전예약, 한정 500장 쿠폰.

스냅샷은 EC2에 있다. ①은 `~/lt-set1/baseline.sql.gz`, ②와 ③은 새 스키마를 적용한 `~/lt-set1/baseline2.sql.gz`다(개인정보·비밀번호 해시가 들어 있어 커밋하지 않는다). Elasticsearch 색인은 되돌리지 않아 측정용 상품이 세트마다 조금씩 늘어난다.

## 순서

앱 서버의 `/opt/omisys`:

```bash
LOADTEST=1 ./start.sh                                # 측정용 설정과 모니터링을 켠다
loadtest/db.sh restore ~/lt-set1/baseline2.sql.gz    # DB·Redis 를 되돌리고 Kafka 토픽을 지운 뒤 앱을 재시작한다
# Eureka 에 11개 서비스가 모두 UP 이 될 때까지 기다린다
docker run --rm --network omisys-network -v /opt/omisys:/repo python:3.12-alpine \
  python -u /repo/loadtest/seed.py                   # loadtest/data.json 을 만든다
loadtest/env.sh > env.txt                            # 환경 기록
loadtest/stats.sh &                                  # 컨테이너 CPU·메모리 기록 (약 5초 간격)
```

부하 서버의 `~/k6` (`load.js`, `data.json`, `run.sh`, k6 실행 파일):

```bash
# 워밍업: 결과는 비교에 쓰지 않는다
./k6 run -e SET=warmup -e SCENARIO=browse -e RATES=50 -e STEP_SECONDS=40 -e BASE_URL=http://<사설IP>:19091 load.js
./k6 run -e SET=warmup -e SCENARIO=order  -e RATES=5  -e STEP_SECONDS=40 -e BASE_URL=http://<사설IP>:19091 load.js
BASE_URL=http://<사설IP>:19091 ./run.sh 1            # browse → order → coupon → preorder, 사이 30초
```

보조 측정(b): 앱을 재시작하지 않고 `seed.py`를 다시 실행한 뒤 coupon → preorder(사이 15초)만 한 번 더 잰다.

끝나면 `loadtest/db.sh verify`로 초과·중복 발급을 확인하고, 부하 서버는 삭제하고 앱 서버는 중지한다.

## 비교할 때 주의

- 세트마다 한 번씩만 쟀다. 반복 측정이 없어 오차 범위를 모르므로, 작은 차이는 개선이나 악화로 보지 않는다.
- 모든 구성 요소가 한 서버에 있으므로 수치는 이 구성에서만 의미가 있다. 서비스별로 서버를 나눈 환경의 성능이 아니다.
- 결제 응답 시간에는 가짜 Toss의 100ms가 들어 있다.
