#!/usr/bin/env python3
"""부하테스트용 사용자·상품·쿠폰·사전예약을 만들고 data.json 을 쓴다.

compose 네트워크 안에서 서비스에 직접 붙는다. 게이트웨이를 거치면 로그인 rate limit(초당 5회)에 막힌다.
토큰은 만료되므로 매 세트 직전에 다시 실행한다. 사용자는 재사용하고 상품·쿠폰·사전예약은 새로 만든다.

    docker run --rm --network omisys-network -v /opt/omisys:/repo python:3.12-alpine \
        python /repo/loadtest/seed.py
"""

import argparse
import base64
import json
import pathlib
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone

HERE = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "scripts" / "seed"))

import api  # noqa: E402
import images  # noqa: E402

PASSWORD = "Loadtest1!"
KST = timezone(timedelta(hours=9))
PRODUCT_COUNT = 20
PRODUCT_STOCK = 1_000_000


def call(service, method, path, body=None, claims=None):
    headers = {"Content-Type": "application/json"}
    if claims:
        headers[api.X_USER_CLAIMS] = urllib.parse.quote(json.dumps(claims))
    request = urllib.request.Request(
        "http://{}-service:8080{}".format(service, path),
        data=None if body is None else json.dumps(body, ensure_ascii=False).encode(),
        headers=headers,
        method=method,
    )
    with urllib.request.urlopen(request, timeout=60) as response:
        raw = response.read()
        return (json.loads(raw).get("data") if raw else None), response.headers


def sign_in(username):
    _, headers = call("auth", "POST", "/api/auth/sign-in", {"username": username, "password": PASSWORD})
    for cookie in headers.get_all("Set-Cookie") or []:
        if cookie.startswith("accessToken="):
            return cookie.split(";")[0].split("=", 1)[1]
    raise RuntimeError("accessToken 쿠키가 없습니다: " + username)


def token_claims(token):
    payload = token.split(".")[1]
    raw = json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
    return {"userId": raw["USER_ID"], "username": raw["USER_NAME"], "role": raw["USER_ROLE"]}


def prepare_user(index):
    username = "lt{:05d}".format(index)
    try:
        token = sign_in(username)
    except urllib.error.HTTPError:
        call("user", "POST", "/api/users/sign-up", {
            "username": username, "password": PASSWORD, "nickname": username,
            "email": username + "@loadtest.invalid",
        })
        token = sign_in(username)

    claims = token_claims(token)
    addresses, _ = call("user", "GET", "/api/address/me", claims=claims)
    if not addresses:
        call("user", "POST", "/api/address", {
            "alias": "집", "recipient": "부하테스트", "phoneNumber": "010-0000-0000",
            "zipcode": "00000", "address": "부하테스트 주소", "isDefault": True,
        }, claims)
        addresses, _ = call("user", "GET", "/api/address/me", claims=claims)
    return {"token": token, "addressId": addresses[0]["id"]}


def create_products(run_id):
    client = api.ProductApi("http://product-service:8080")
    category = next(sub for top in client.list_categories() for sub in top.get("subCategories") or [])
    origin, detail = images.pick(images.ensure_cache(), 0)
    return [
        client.create_product({
            "categoryId": category["categoryId"], "productName": "부하테스트 {} {}".format(run_id, i),
            "brandName": "loadtest", "mainColor": "블랙", "size": "FREE", "originalPrice": 30000,
            "discountPercent": 0, "stock": PRODUCT_STOCK, "description": "부하테스트용 상품",
            "limitCountPerUser": 0, "tags": ["loadtest"],
        }, images.read(origin), images.read(detail))
        for i in range(PRODUCT_COUNT)
    ]


def create_coupon(run_id, quantity):
    now = datetime.now(timezone.utc)
    start = (now - timedelta(hours=1)).strftime("%Y-%m-%dT%H:%M:%S.000+00:00")
    end = (now + timedelta(days=1)).strftime("%Y-%m-%dT%H:%M:%S.000+00:00")
    # 쿠폰은 존재하는 이벤트에만 만들 수 있다.
    event_id, _ = call("promotion", "POST", "/api/events", {
        "title": "loadtest-" + run_id, "content": "부하테스트",
        "startAt": start[:19], "endAt": end[:19],
    }, api.ADMIN_CLAIMS)
    call("promotion", "POST", "/api/coupons/event", {
        "name": "loadtest-" + run_id, "type": "EVENT", "discountType": "PRICE", "discountValue": 1000,
        "quantity": quantity, "eventId": event_id, "startDate": start, "endDate": end,
    }, api.ADMIN_CLAIMS)
    page, _ = call("promotion", "GET", "/api/coupons?size=20&sort=id,desc", claims=api.ADMIN_CLAIMS)
    return next(c["couponId"] for c in page["content"] if c["name"] == "loadtest-" + run_id)


def create_preorder(run_id, product_id, quantity):
    # 서버는 시간대 없는 LocalDateTime 을 KST 로 비교한다.
    now = datetime.now(KST).replace(tzinfo=None, microsecond=0)
    title = "loadtest-" + run_id
    call("product", "POST", "/api/preorders", {
        "productId": product_id, "preOrderTitle": title, "availableQuantity": quantity,
        "startDateTime": (now - timedelta(hours=1)).isoformat(),
        "endDateTime": (now + timedelta(days=1)).isoformat(),
        "releaseDateTime": (now + timedelta(days=2)).isoformat(),
    }, api.ADMIN_CLAIMS)
    page, _ = call("product", "GET", "/api/preorders/search?page=0&size=20")
    preorder_id = next(p["preOrderId"] for p in page["content"] if p["preOrderTitle"] == title)
    call("product", "PATCH", "/api/preorders/{}/open".format(preorder_id), claims=api.ADMIN_CLAIMS)
    return preorder_id


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--users", type=int, default=1000)
    parser.add_argument("--limited", type=int, default=500, help="쿠폰과 사전예약의 한정 수량")
    args = parser.parse_args()

    run_id = time.strftime("%m%d%H%M%S")
    with ThreadPoolExecutor(8) as pool:
        users = list(pool.map(prepare_user, range(args.users)))
    print("[info] 사용자 {}명".format(len(users)))

    products = create_products(run_id)
    # 사전예약 상품은 주문 시나리오와 섞이지 않게 따로 쓴다. 검증 쿼리가 이 상품의 주문을 센다.
    data = {
        "users": users,
        "products": products[1:],
        "preOrderProductId": products[0],
        "preOrderId": create_preorder(run_id, products[0], args.limited),
        "couponId": create_coupon(run_id, args.limited),
        "limited": args.limited,
    }
    (HERE / "data.json").write_text(json.dumps(data))
    print("[info] data.json 작성 완료 (run {})".format(run_id))


if __name__ == "__main__":
    main()
