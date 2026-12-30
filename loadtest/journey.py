#!/usr/bin/env python3
"""가짜 Toss 로 띄운 서버에서 가입부터 리뷰까지 실제로 한 번씩 돌려 본다. 하나라도 어긋나면 종료 코드 1.

seed.py 로 data.json 을 만든 뒤 실행한다.
    docker run --rm -e ADMIN_USER_ID=<관리자 번호> --network omisys-network -v /opt/omisys:/repo python:3.12-alpine \
        python /repo/loadtest/journey.py
"""

import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

import seed
from seed import api

GATEWAY = "http://gateway-service:19091"
DATA = json.loads((seed.HERE / "data.json").read_text())
# 주문 취소는 user 서비스에서 권한을 다시 조회하므로 실제 관리자 계정의 번호가 필요하다.
ADMIN_USER_ID = int(os.environ.get("ADMIN_USER_ID", "1"))
FAILED = []


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


OPENER = urllib.request.build_opener(NoRedirect)


def http(method, url, body=None, headers=None):
    request = urllib.request.Request(url, method=method, headers={"Content-Type": "application/json", **(headers or {})},
                                     data=None if body is None else json.dumps(body).encode())
    try:
        response = OPENER.open(request, timeout=60)
    except urllib.error.HTTPError as error:
        response = error
    raw = response.read()
    try:
        data = json.loads(raw).get("data")
    except (ValueError, AttributeError):
        data = None
    return response.status, data, response.headers.get("Location") or ""


def user_call(user, method, path, body=None):
    return http(method, GATEWAY + path, body, {"Authorization": "Bearer " + user["token"]} if user else None)


def admin_call(service, method, path, body=None):
    claims = urllib.parse.quote(json.dumps({**api.ADMIN_CLAIMS, "userId": ADMIN_USER_ID}))
    return http(method, "http://{}-service:8080{}".format(service, path), body, {api.X_USER_CLAIMS: claims})


def check(name, ok, detail=""):
    print("{} {} {}".format("통과" if ok else "실패", name, "" if ok else detail), flush=True)
    if not ok:
        FAILED.append(name)


def eventually(read, expected, seconds=20):
    """Kafka 를 거치는 상태는 몇 초 늦게 바뀐다."""
    value = read()
    deadline = time.time() + seconds
    while value != expected and time.time() < deadline:
        time.sleep(1)
        value = read()
    return value


def order_state(user, order_id):
    return (user_call(user, "GET", "/api/orders/{}".format(order_id))[1] or {}).get("orderState")


def stock(product_id):
    return user_call(None, "GET", "/api/products/detail/" + product_id)[1]["product"]["stock"]


def delivery_of(order_id, user_id):
    page = admin_call("delivery", "GET", "/api/deliveries/all?size=50&userId={}".format(user_id))[1]
    return next((d for d in page["content"] if d["orderId"] == order_id), None)


def place_order(user, product_id):
    user_call(user, "POST", "/api/carts/products", {"productId": product_id, "quantity": 1})
    status, data, _ = user_call(user, "POST", "/api/orders", {
        "orderType": "STANDARD", "pointPrice": 0, "addressId": user["addressId"],
        "orderProductInfos": [{"productId": product_id, "quantity": 1}]})
    check("주문 생성", status == 200, (status, data))
    return data["orderId"], data["checkoutUrl"]


def pay(checkout_url):
    return http("GET", GATEWAY + "/payments/success?paymentKey=" + checkout_url.split("paymentKey=")[1])[2]


def account():
    name = "jn" + time.strftime("%d%H%M%S")
    sign_up = lambda **change: user_call(None, "POST", "/api/users/sign-up", {
        "username": name, "password": seed.PASSWORD, "nickname": name, "email": name + "@loadtest.invalid", **change})[0]
    check("가입: 잘못된 이메일은 400", sign_up(email="x") == 400)
    check("가입", sign_up() == 200)
    check("가입: 이메일 중복은 409", sign_up(username=name[::-1]) == 409)
    status = http("POST", GATEWAY + "/api/auth/sign-in", {"username": "nobody99", "password": seed.PASSWORD})[0]
    check("없는 아이디 로그인은 401", status == 401, status)


def public_reads():
    for path in ("/api/events", "/api/reviews?productId=" + DATA["products"][0]):
        check("비로그인 조회 " + path.split("?")[0], user_call(None, "GET", path)[0] == 200)
    check("비로그인 리뷰 등록은 401", user_call(None, "POST", "/api/reviews", {})[0] == 401)


def buy_and_review(user, user_id):
    product_id = DATA["products"][0]
    order_id, _ = place_order(user, product_id)
    status, data, _ = user_call(user, "POST", "/api/orders/{}/checkout".format(order_id))
    check("결제창 다시 열기", status == 200 and data["checkoutUrl"], (status, data))
    check("결제 승인 후 결과 화면으로 이동", "status=success" in pay(data["checkoutUrl"]))
    state = eventually(lambda: order_state(user, order_id), "주문 완료")
    check("주문 상태: 주문 완료", state == "주문 완료", state)
    check("배송 생성", eventually(lambda: delivery_of(order_id, user_id) is not None, True))
    check("배송 전 구매 확정은 409", user_call(user, "PATCH", "/api/orders/{}/purchase-confirm".format(order_id))[0] == 409)

    delivery_id = delivery_of(order_id, user_id)["deliveryId"]
    status = admin_call("delivery", "PATCH", "/api/deliveries/{}/invoice?courier=CJ_LOGISTICS&invoiceNumber=1234567890".format(delivery_id))
    check("송장 등록", status[0] == 200, status)
    state = eventually(lambda: order_state(user, order_id), "배송중")
    check("주문 상태: 배송중", state == "배송중", state)
    admin_call("delivery", "PATCH", "/api/deliveries/{}/state/DELIVERED".format(delivery_id))
    state = eventually(lambda: order_state(user, order_id), "배송 완료")
    check("주문 상태: 배송 완료", state == "배송 완료", state)

    status = user_call(user, "PATCH", "/api/orders/{}/purchase-confirm".format(order_id))
    check("구매 확정", status[0] == 200, status)
    status = user_call(user, "POST", "/api/reviews", {"productId": product_id, "orderId": order_id, "rating": 5, "content": "잘 받았습니다"})
    check("리뷰 등록", status[0] == 200, status)


def cancel_paid_order(user, user_id):
    product_id = DATA["products"][1]
    before = stock(product_id)
    order_id, url = place_order(user, product_id)
    pay(url)
    eventually(lambda: order_state(user, order_id), "주문 완료")
    eventually(lambda: delivery_of(order_id, user_id) is not None, True)
    status = admin_call("order", "PATCH", "/api/orders/{}/cancel".format(order_id))
    check("관리자 주문 취소", status[0] == 200, status)
    detail = user_call(user, "GET", "/api/orders/{}".format(order_id))[1]
    check("취소: 주문과 결제 상태", (detail["orderState"], detail["payment"]["state"]) == ("주문 취소", "CANCEL"),
          (detail["orderState"], detail["payment"]))
    check("취소: 재고 복구", eventually(lambda: stock(product_id), before) == before)
    state = eventually(lambda: delivery_of(order_id, user_id)["state"], "CANCELED")
    check("취소: 배송도 취소", state == "CANCELED", state)


def preorder(user):
    path = "/api/preorders/{}/order?addressId={}".format(DATA["preOrderId"], user["addressId"])
    find = lambda: next((o["orderId"] for o in user_call(user, "GET", "/api/orders/me?size=20")[1]["content"]
                         if o["orderType"] == "사전예약" and o["orderState"] == "결제 대기중"), None)
    check("사전예약", user_call(user, "POST", path)[0] == 200)
    check("사전예약 중복은 409", user_call(user, "POST", path)[0] == 409)
    eventually(lambda: find() is not None, True)
    order_id = find()
    check("사전예약 주문 생성", order_id is not None)
    if order_id is None:
        return
    status = user_call(user, "PATCH", "/api/orders/{}/cancel".format(order_id))
    check("사전예약 주문 취소", status[0] == 200, status)
    status = eventually(lambda: user_call(user, "POST", path)[0], 200)
    check("취소하면 슬롯이 반환되어 다시 예약 가능", status == 200, status)


def coupon(user, user_id):
    path = "/api/coupons/event/{}".format(DATA["couponId"])
    mine = lambda: sum(c["couponId"] == DATA["couponId"] for c in user_call(user, "GET", "/api/coupons/me?size=50")[1]["content"])
    user_call(user, "POST", path)
    user_call(user, "POST", path)
    eventually(mine, 1)
    time.sleep(3)
    check("쿠폰은 두 번 눌러도 한 장", mine() == 1, mine())


def main():
    user = DATA["users"][int(sys.argv[1]) if len(sys.argv) > 1 else -1]
    user_id = seed.token_claims(user["token"])["userId"]
    for step in (account, public_reads, lambda: buy_and_review(user, user_id), lambda: cancel_paid_order(user, user_id),
                 lambda: preorder(user), lambda: coupon(user, user_id)):
        try:
            step()
        except Exception as error:  # 한 단계가 깨져도 나머지를 마저 확인한다
            check("예외 없이 진행", False, repr(error))
    print("실패 {}건".format(len(FAILED)))
    sys.exit(bool(FAILED))


if __name__ == "__main__":
    main()
