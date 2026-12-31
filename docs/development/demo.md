# 시연 절차

평소에는 EC2를 꺼 두고 시연할 때만 켠다. 켜면 `omisys.service`가 의존성, 앱, 웹을 차례로 띄우므로 따로 실행할 명령은 없다.

- 주소: <https://15-164-53-199.sslip.io>
- 비용: 켜져 있는 동안 t3.xlarge 기준 시간당 약 $0.21. 꺼져 있어도 디스크와 고정 IP 요금은 나온다.

## 켜기

기본 AWS 프로파일은 다른 계정이므로 `omisys` 프로파일을 반드시 지정한다.

```bash
export AWS_PROFILE=omisys AWS_REGION=ap-northeast-2
ID=$(aws ec2 describe-instances --filters Name=ip-address,Values=15.164.53.199 \
  --query 'Reservations[0].Instances[0].InstanceId' --output text)
echo "$ID"                                       # i- 로 시작해야 한다. None 이면 다른 계정이다
aws ec2 start-instances --instance-ids "$ID"
```

**시연 10분 전에 켠다.** 화면은 2분쯤 뒤에 먼저 뜨지만 상품과 로그인은 서비스가 모두 등록된 뒤에야 된다. 2026-12-31에 재 보니 상품이 나오기까지 6분 40초가 걸렸다. 그전에는 "제품을 불러오지 못했습니다"가 나온다. 아래 명령이 200을 돌려주면 준비된 것이다.

```bash
curl -s -o /dev/null -w '%{http_code}\n' 'https://15-164-53-199.sslip.io/api/products/search?page=0'
```

끄는 것을 잊지 않도록 서버에서 자동 종료를 걸어 둔다.

```bash
sudo shutdown -h +120    # 2시간 뒤 종료. 취소는 sudo shutdown -c
```

## 끄기

```bash
aws ec2 stop-instances --instance-ids "$ID"    # ID 는 켤 때 찾은 값
```

데이터는 남는다. `terminate`는 서버를 삭제하는 명령이므로 쓰지 않는다.

## 계정

비밀번호는 저장소에 적지 않고 서버 파일에 둔다.

| 계정 | 용도 | 비밀번호 |
|---|---|---|
| `demo01` ~ `demo12` | 리뷰를 쓴 일반 회원 | `~/demo/password` |
| `demoadmin` | 관리자 (`/admin/orders`) | `~/demo/admin-password` |

이 계정들의 이메일은 실제로 없는 주소다. 이 계정으로 결제하면 알림 메일이 반송되므로 **주문·결제 시연은 직접 가입한 계정으로 한다.**

## 시연 순서

1. 홈에서 이벤트에 들어가 쿠폰을 받는다.
2. 상품을 검색해 장바구니에 담고 주문한다.
3. 결제한다. Toss 테스트 키라서 실제로 돈이 나가지 않는다.
4. `demoadmin`으로 로그인해 주문과 배송을 확인한다.

이벤트, 쿠폰, 사전예약은 **2027-01-30**에 끝난다. 그 뒤에 시연하려면 관리자 화면에서 새로 등록한다.

## 데이터

상품, 이벤트, 쿠폰, 사전예약, 리뷰는 `scripts/seed/demo.py`가 API로 넣는다. 여러 번 실행해도 이미 있는 것은 건너뛴다.

서버 `~/demo/final.sql.gz`는 2026-12-31 시연 준비를 마친 시점의 DB 백업이다. 개인정보가 있으므로 저장소에 넣지 않는다. 되돌릴 때는 `loadtest/db.sh restore ~/demo/final.sql.gz`를 쓰는데, Redis와 Kafka 토픽도 함께 비운다. **이 백업으로 되돌리는 것은 아직 시험하지 않았다.** 상품 검색 색인은 되돌리지 않는다.
