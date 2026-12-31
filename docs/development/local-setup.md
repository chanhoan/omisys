# 로컬 개발 환경 구성 (원격 의존성 + 로컬 애플리케이션)

> 서버에 올려 둔 사이트를 시연하는 방법은 [demo.md](demo.md)에 있다.

개발 중에는 **의존성만 원격 EC2에 상주**시키고, **애플리케이션 13개는 로컬 IDE에서 `local` 프로파일로 직접 실행**한다.
로컬에서 Docker를 쓰지 않으므로 Windows 바인드 마운트·I/O 문제가 발생하지 않고, 목데이터를 원격 DB에 한 번만 채우면 여러 PC에서 같은 데이터로 이어서 개발할 수 있다.

```
[로컬 PC]                                  [원격 EC2 t3.large]
IDE(Spring Boot × N, local 프로파일)
   |  localhost:3306 / 6379 / 29092 / 9200
   |
   +---- SSH 터널 (22번 포트만 사용) -----> MySQL / Redis / Kafka / Elasticsearch
```

---

## 0. 사전 준비

| 항목 | 값 |
|---|---|
| SSH 키 | 저장소 루트에 `omisys.pem` 이름으로 배치 |
| `.env.local` 의 `OMISYS_DEP_HOST` | `ubuntu@<Elastic IP>` |
| 로컬 포트 | 6379 / 29092 / 9200 이 비어 있을 것 (MySQL 포트는 LOCAL_MYSQL_PORT 로 우회 가능) |

`.env.local` 에 호스트를 적는다. 이 파일은 어차피 DB 비밀번호 때문에 PC 마다 만들어야 하므로 추가 부담이 아니다.

```bash
OMISYS_DEP_HOST=ubuntu@1.2.3.4
```

키는 저장소 루트에 `omisys.pem` 이름으로 둔다. 경로는 여기로 고정이라 설정할 값이 없다.

```
<repo>/omisys.pem
```

키 권한은 스크립트가 실행할 때 알아서 맞춘다. 직접 `chmod` 할 필요가 없다.

- WSL 에서 Windows 드라이브(`/mnt/c/...`) 위의 키는 항상 `0777` 로 보이고 `chmod` 도 먹지 않는다.
  이때는 `~/.ssh/omisys-tunnel.pem` 으로 600 사본을 만들어 그 사본으로 접속한다.
- PowerShell 에서는 키 파일 ACL 을 소유자 전용으로 정리한 뒤 접속한다.

> `.pem` 과 `.env.local` 은 `.gitignore` 대상이다. 저장소에 커밋하지 않는다.

---

## 1. 의존성 서버 기동 (원격 EC2에서 1회)

용도에 따라 프로파일을 골라 기동한다. `profiles`가 붙은 서비스는 **`--profile` 없이는 뜨지 않으며, 다른 서비스의 `depends_on` 대상이어도 자동 기동되지 않는다.**

| 목적 | 명령 | 메모리 |
|---|---|---|
| 개발 (기본) | `docker compose -f docker-compose-dep.yml up -d` | 1.95GB |
| 개발 + 검색 | `docker compose -f docker-compose-dep.yml --profile search up -d` | 3.55GB |
| 부하테스트 | `LOADTEST=1 ./start.sh` (서버에서) | 8.75GB |

- **기본(1.95GB)**: 통합 MySQL 0.9 + Redis 0.25 + Kafka 0.8. 대부분의 서비스 개발은 여기서 끝난다.
- **`search`(3.55GB)**: Elasticsearch(`setup` + `es01`)가 추가된다. **product · search 서비스를 로컬에서 띄울 때는 이 프로파일이 필요하다.** 그 외 서비스 작업에는 불필요하다.
  - t3.large(7.6GiB)에서 실측하면 **1.9GiB / 25%** 로 여유가 있다. ES 컨테이너 하나가 1.45GiB를 쓰므로 `mem_limit`이 힙(1g)의 2.5배인 2560m로 잡혀 있다. **4GB 인스턴스로는 이 프로파일이 뜨지 않는다.**
- **`loadtest`(8.75GB)**: Prometheus · Grafana · Zipkin과 애플리케이션 컨테이너까지 전부 올린 데모/부하테스트 구성. t3 계열은 CPU 크레딧이 소진되면 스로틀되므로 **부하테스트 구간에는 c5/m5 등 고정 성능 인스턴스를 쓴다.**

기동 확인:

```bash
docker compose -f docker-compose-dep.yml ps
docker compose -f docker-compose-dep.yml config --services              # es01 · setup 미포함
docker compose -f docker-compose-dep.yml --profile search config --services  # es01 · setup 포함
```

---

## 2. SSH 터널 기동 (로컬)

터널을 열어 두면 애플리케이션은 의존성이 로컬에 있다고 믿고 동작한다. **터널은 애플리케이션보다 먼저 띄운다.**

PowerShell:

```powershell
.\scripts\tunnel.ps1
```

Git Bash / 리눅스:

```bash
./scripts/tunnel.sh
```

포워딩되는 포트는 다음과 같다. 터널 창은 열어 둔 채로 두고, 종료는 `Ctrl+C`다.

| 로컬 포트 | 원격 대상 | 사용 서비스 |
|---|---|---|
| 3306 | 통합 MySQL (`omisys-mysql`) | user · product · order · payment · promotion · review · notification · delivery |
| 6379 | `cart-cache` | order (장바구니) |
| 6380 | `product-cache` | product (상품 캐시 · 재고 락) |
| 6381 | `coupon-cache` | promotion (쿠폰 발행 락) |
| 6382 | `gateway-cache` | gateway (대기열) |
| 6383 | `auth-cache` | auth (리프레시 토큰) |
| 29092 | Kafka (`OUTSIDE` 리스너) | 이벤트 발행·구독 전 서비스 |
| 9200 | Elasticsearch | product · search (`search` 프로파일 필요) |

### 로컬에 MySQL이 이미 떠 있다면

3306을 다른 프로세스가 잡고 있으면 터널이 `bind: Permission denied`로 **기동 자체에 실패한다.**
로컬 MySQL을 끄는 대신 다른 포트로 포워딩하면 된다.

```bash
LOCAL_MYSQL_PORT=13306 ./scripts/tunnel.sh
```

```powershell
$env:LOCAL_MYSQL_PORT = "13306"; .\scripts\tunnel.ps1
```

애플리케이션 쪽도 **같은 값**을 환경변수로 받아야 한다 — `*-local.yml`이 `localhost:${LOCAL_MYSQL_PORT:3306}`을 쓴다.
기본값이 3306이므로 **충돌이 없는 PC는 아무것도 설정하지 않아도 된다.**

점유 중인 프로세스 확인:

```powershell
Get-NetTCPConnection -LocalPort 3306 -State Listen |
  Select-Object OwningProcess, @{n='Name';e={(Get-Process -Id $_.OwningProcess).ProcessName}}
```

연결 확인:

```bash
mysql -h 127.0.0.1 -P "${LOCAL_MYSQL_PORT:-3306}" -u omisys_user -p -e "SHOW DATABASES;"
redis-cli -h 127.0.0.1 -p 6379 ping
curl -s http://localhost:9200 -k -u elastic:<password>
```

> `omisys_user` 계정은 `omisys_user` 스키마만 보여야 한다. 다른 스키마가 보이면 `docs/migrations/mysql/01-init-schemas.sh`의 `GRANT` 범위를 다시 확인한다.

### `bind: Permission denied` 가 3306 이외의 포트에서 날 때

권한 문제가 아니라 **그 포트를 이미 누가 잡고 있다는 뜻이다.** 원인은 대개 터널이 두 개 떠 있는 것이다.

WSL 을 `networkingMode=mirrored` 로 쓰면(`%USERPROFILE%\.wslconfig`) WSL 과 Windows 가 **포트를 공유한다.**
그래서 WSL 에서 `tunnel.sh` 를 띄운 채 PowerShell 에서 `tunnel.ps1` 을 띄우면 뒤에 뜬 쪽이 포트를 못 잡는다.
종료된 터널의 예약이 잠시 남아 `netstat` 에는 안 보이는데도 bind 가 막히는 경우도 있다.

- **터널은 한 셸에서만 띄운다.** WSL 이면 `tunnel.sh`, PowerShell 이면 `tunnel.ps1` 중 하나로 고정한다.
- 떠 있는 터널 확인: `Get-Process ssh` (Windows), `pgrep -af "ssh -i"` (WSL)
- 예약이 남아 안 풀리면 `wsl --shutdown` 으로 정리한다.

두 스크립트 모두 `ExitOnForwardFailure=yes` 로 뜨기 때문에, 포트를 하나라도 못 잡으면 **절반만 연결된 채 살아남지 않고 즉시 종료된다.**
절반만 포워딩된 터널은 애플리케이션이 엉뚱한 곳에서 죽게 만들기 때문이다.

---

## 3. 애플리케이션 실행 (IDE)

### 환경변수 준비 (1회)

```bash
cp .env.local.example .env.local
```

값을 채운다. 비밀번호는 EC2에서 가져온다.

```bash
ssh -i <key.pem> ubuntu@<host> "cat /opt/omisys/.env"
```

`.env.local` 과 `*.pem` 은 `.gitignore` 대상이다. 커밋하지 않는다.

IntelliJ는 **EnvFile 플러그인**으로 `.env.local` 을 Run Configuration에 걸면 서비스마다 다시 입력할 필요가 없다.
셸에서 `./gradlew bootRun` 으로 띄운다면 이렇게 읽는다.

```bash
set -a; . ./.env.local; set +a
```

### 기동 순서

1. **config-server** — `local` 프로파일. `GIT_NAME` · `GIT_TOKEN` 이 필요하다(설정 저장소가 private).
   `curl http://localhost:8888/user/local` 이 JSON을 돌려주면 정상이다.
2. **eureka-service** — `local` 프로파일. 서비스 간 Feign 호출을 쓰지 않는 작업이라면 건너뛰어도 되지만,
   그 경우 애플리케이션 로그에 Eureka 연결 실패 경고가 반복된다.
3. **작업 대상 서비스** — 필요한 것만 `local` 프로파일로 띄운다. 13개를 전부 올릴 필요는 없다.

IntelliJ 기준 Run Configuration:

- **Active profiles**: `local`
- **Environment variables**: `.env.local` (EnvFile 플러그인)
- **VM options**(로컬 메모리가 부족할 때만): `-Xmx256m -XX:MaxMetaspaceSize=128m`

### 왜 CONFIG_SERVER_URI 와 EUREKA_URI 가 필요한가

각 서비스의 `application.yml` 은 기본값으로 **Docker 호스트명**(`config-server:8888`, `eureka-service:19090`)을 쓴다.
컨테이너 안에서는 맞지만 로컬 IDE에서는 해석되지 않아, 터널까지 가지도 못하고 **부트스트랩 단계에서 기동이 실패한다.**

```yaml
uri: ${CONFIG_SERVER_URI:http://config-server:8888}
defaultZone: ${EUREKA_URI:http://eureka-service:19090/eureka/}
```

기본값이 기존 값이라 **컨테이너 배포는 아무것도 바뀌지 않는다.** 로컬에서만 두 변수를 `localhost` 로 덮어쓴다.

Config Server 주소만은 환경변수여야 한다 — 설정을 받아오기 *전에* 필요한 값이라 설정 저장소에 둘 수 없다.

> Config 저장소(`chanhoan/omisys_config`)를 수정했다면 **푸시만 하면 반영된다.** Config Server 는
> 설정 요청마다 원격을 다시 읽으므로 재시작할 필요가 없다 — `clone-on-start: true` 는 기동 시점에
> 한 번 클론한다는 뜻이지 그 뒤로 갱신하지 않는다는 뜻이 아니다.
> 다만 **설정을 받아 가는 쪽 서비스는 재시작해야 한다.** 값은 기동 시 한 번만 주입된다.

### 연결 확인

애플리케이션 로그에서 HikariPool이 커넥션을 잡았는지 본다.

```
HikariPool-1 - Added connection com.mysql.cj.jdbc.ConnectionImpl@...
Started UserApplication in 12.51 seconds
```

원격 DB에 테이블이 실제로 생겼는지도 확인할 수 있다(`ddl-auto: update`).

```bash
ssh -i <key.pem> ubuntu@<host> \
  'cd /opt/omisys; set -a; . ./.env; set +a; \
   docker exec -e MYSQL_PWD="$USER_MYSQL_PASSWORD" omisys-mysql \
     mysql -uomisys_user -N -e "USE omisys_user; SHOW TABLES;"'
```

### 필수 환경변수

`local` 프로파일은 터널 너머의 **공유 MySQL**에 붙는다. 그 인스턴스에는 스키마별 계정만 있고 예전의 개인 계정은 없으므로,
실행하려는 서비스의 자격증명을 환경변수로 넘겨야 한다. 이름은 `prod`·`docker-compose.yml`·`01-init-schemas.sh`와 같아서 **`.env` 한 벌로 전부 맞춰진다.**

| 변수 | 기본값 | 비고 |
|---|---|---|
| `<SVC>_MYSQL_DATABASE` | `omisys_<svc>` | 스키마명을 바꾸지 않았다면 생략 가능 |
| `<SVC>_MYSQL_USER` | `omisys_<svc>` | 위와 동일 |
| `<SVC>_MYSQL_PASSWORD` | **없음** | 미설정 시 기동이 실패한다 (잘못된 계정으로 붙는 것보다 낫다) |

`<SVC>`는 `USER` · `PRODUCT` · `ORDER` · `PAYMENT` · `PROMOTION` · `REVIEW` · `NOTIFICATION` · `DELIVERY` 중 하나다.
**`search-service`는 product 스키마를 공유하므로 `PRODUCT_*` 를 쓴다.**

Elasticsearch를 쓰는 서비스(`product` · `search`)는 두 개가 더 필요하다.

| 변수 | 기본값 | 비고 |
|---|---|---|
| `ELASTIC_PASSWORD` | **없음** | `search` 프로파일로 ES를 띄운 경우 필수 |
| `ELASTIC_FINGERPRINT` | 빈 값 | HTTPS 인증서 지문. 평문 HTTP면 비워 둔다 |

예시 — order-service 하나만 띄울 때:

```bash
ORDER_MYSQL_PASSWORD=<원격 omisys_order 계정 비밀번호>
```

여러 서비스를 자주 띄운다면 IDE의 EnvFile 플러그인으로 `.env` 하나를 공유하는 편이 낫다.
`.env`와 `.pem`은 커밋하지 않는다.

---

### 목데이터 시딩

상품·카테고리 목데이터는 `scripts/seed/` 가 만든다.

```bash
python3 scripts/seed/seed.py --dry-run      # 전송 없이 생성 결과만 확인
python3 scripts/seed/seed.py --count 300    # 실제 투입
```

product 서비스 주소는 Eureka(`localhost:19090`)에서 찾으므로 포트를 외울 필요가 없다.
못 찾으면 `--base-url http://localhost:18083` 으로 직접 준다.

**SQL 로 직접 INSERT 하지 않고 API 를 거치는 이유가 있다.** 상품 생성은 S3 업로드와
outbox → Kafka → Elasticsearch 색인을 함께 태운다. DB 에 바로 넣으면 이미지도 검색도
통째로 빈 채로 남는다.

- 인증은 `X-User-Claims` 헤더로 처리한다. 게이트웨이가 JWT 를 검증한 뒤 넣어 주는 헤더를
  시더가 직접 만들어 붙이므로 로그인 절차가 필요 없다.
- 이미지는 picsum.photos 에서 24쌍만 받아 `scripts/seed/.cache/` 에 두고 돌려 쓴다.
  저작권 부담이 없고 API 키도 필요 없다. 사진이 그 상품일 필요는 없고, 실제 바이너리가
  S3 로 올라가는 것이 목적이다.
- `--seed` 값이 같으면 같은 카탈로그가 나온다. 카테고리는 이름이 겹치면 건너뛰므로
  여러 번 돌려도 중복이 쌓이지 않는다.

> 서비스를 띄운 뒤 터널을 다시 연결했다면 **서비스를 재시작해야 한다.** 커넥션 풀이
> 끊어진 터널을 붙잡고 있어 요청이 응답 없이 멈춘다.

### 시연용 데이터 (패션 상품·사전예약·이벤트·리뷰)

`seed.py` 가 검색·페이징용 대량 데이터라면, `demo.py` 는 사람이 보는 시연용이다. 서버에서
compose 네트워크 안에서 실행한다(로컬 IDE 실행 방식은 지원하지 않는다).

```bash
python3 scripts/seed/demo.py --dry-run                 # 데이터 검사 (어디서나)

read -rs DEMO_PASSWORD && export DEMO_PASSWORD         # 8~15자. 시연 계정 demo01~12 의 비밀번호
docker run --rm -e DEMO_PASSWORD \
    -e PAYMENT_TOSS_BASE_URL="$(docker exec payment-service printenv TOSS_BASE_URL)" \
    --network omisys-network -v /opt/omisys:/repo python:3.12-alpine \
    python /repo/scripts/seed/demo.py
```

- 리뷰는 주문과 결제를 거치므로 `LOADTEST=1 ./start.sh` 로 띄운 상태(가짜 Toss, 메일 차단)에서만
  만든다. 아니면 리뷰만 건너뛰고 종료 코드 1 로 끝난다. 나머지는 그대로 만들어진다.
- 다시 실행하면 이미 있는 것은 건너뛴다. 사전예약·이벤트·쿠폰 기간은 만든 시점부터 30일이고
  다시 실행해도 늘리지 않는다.
- 상품 추가는 `demo_photos.json`(사진)과 `demo_catalog.json`(상품)만 고친다. 사진은 CC0/Public
  domain, 1MB 미만 JPEG, 짧은 변 600px 이상이다. `sha256sum` 값을 함께 적고
  `python3 scripts/seed/photos.py` 로 확인한다. 사진 파일은 커밋하지 않는다.
- 테스트: `python3 -m unittest discover -s scripts/seed`

### 상품 이미지 저장 구조

상품 이미지는 **버킷 하나**(`omisys-products`, `ap-northeast-2`)에 프리픽스로 나눠 담는다.

```
omisys-products/origin/<uuid>.jpg    상품 대표 이미지 (썸네일도 이 URL 을 함께 쓴다)
omisys-products/detail/<uuid>.jpg    상세 이미지
```

DB 에 저장되는 URL 은 S3 가 아니라 **CloudFront** 를 가리킨다. 버킷은 OAC 로만 열려 있어
직접 접근이 막혀 있으므로, 퍼블릭 액세스 차단 4개를 모두 켠 채로 두어야 한다.

- 버킷 정책은 직접 쓰지 말고 CloudFront 배포 생성 화면이 제시하는 것을 붙여넣는다.
  `Principal` 이 `*` 가 아니라 `cloudfront.amazonaws.com` 이고 배포 ARN 으로 조건이 걸린다.
- 버킷 이름과 CloudFront 도메인은 config 저장소의 `aws.s3.bucket-name` 과 `aws.cdn.base-url`
  에 있다. local 과 prod 가 같은 값을 쓴다.
- 앱에 필요한 IAM 권한은 `s3:PutObject` · `s3:GetObject` · `s3:DeleteObject` 다.

> **리사이즈 파이프라인은 없다.** `thumbnailImgUrl` 은 원본과 같은 이미지를 가리킨다.
> 별도 크기가 필요해지면 시더가 축소본을 함께 올리는 편이 낫다 — 상품 등록은 관리자만 하는
> 저빈도 작업이라 앱에 리사이즈를 넣을 이유가 약하다.

---

## 4. 보안 주의

> **보안그룹에는 SSH 22번만 열어 둔다.** 본인 IP(`/32`)로 제한하고, **MySQL 3306 · Redis 6379 · Kafka 29092 · Elasticsearch 9200 은 절대 인바운드로 개방하지 않는다.**

모든 트래픽은 SSH 위로 흐르므로 추가 개방이 필요 없고, 이것이 가장 안전한 구성이다. DB 포트를 공개로 열면 인증이 약한 계정 하나로 전체 데이터가 노출된다.

그 밖에:

- `.pem` 키 파일과 `.env`는 저장소에 커밋하지 않는다. 커밋 전 `.gitignore` 확인.
- 스키마 계정 비밀번호는 `01-init-schemas.sh`가 환경변수에서 읽는다. 파일에 적어 두지 않는다.
- `*-local.yml`도 자격증명을 환경변수로 받는다. 평문 계정을 되돌리지 않는다 — 그 계정은 공유 인스턴스에 존재하지 않는다.

---

## 5. 트러블슈팅

| 증상 | 원인 | 조치 |
|---|---|---|
| `bind: Address already in use` | 로컬에 MySQL/Redis가 이미 떠 있음 | 로컬 서비스를 끄거나, 터널 로컬 포트를 `-L 13306:localhost:3306`처럼 바꾸고 `*-local.yml` 포트를 맞춘다 |
| Kafka 컨슈머가 붙지 않음 | `KAFKA_ADVERTISED_LISTENERS`의 `OUTSIDE://localhost:29092`가 변경됨 | 광고 주소를 원복한다. 이 값과 29092 포워딩은 정확히 짝을 이뤄야 한다 |
| 유휴 상태에서 터널이 끊김 | 중간 장비의 유휴 타임아웃 | 스크립트에 `-o ServerAliveInterval=30`이 들어 있다. 그래도 끊기면 터널을 재기동한다 (HikariCP가 재연결하지만 그 순간 요청은 실패한다) |
| product/search 기동 실패 | Elasticsearch 미기동 | 원격에서 `--profile search`로 다시 올린다 |
| `Communications link failure` | 터널이 안 떠 있음 | 터널 창이 살아 있는지 확인 후 3306 접속을 재검증한다 |
| 로컬 PC 메모리 부족 | 서비스를 너무 많이 띄움 | 작업 대상 서비스만 실행하고, VM options에 `-Xmx256m`을 개별 지정한다 |
