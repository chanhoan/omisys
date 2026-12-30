// 사용법: k6 run -e SCENARIO=browse|order|coupon|preorder -e SET=1 load.js
// 데이터는 seed.py 가 만든 data.json 을 읽는다.
import http from 'k6/http';
import { Counter, Rate } from 'k6/metrics';
import { SharedArray } from 'k6/data';
import exec from 'k6/execution';

const BASE = __ENV.BASE_URL || 'http://localhost:19091';
const SCENARIO = __ENV.SCENARIO || 'browse';
const SET = __ENV.SET || 'dev';
const STEP_SECONDS = Number(__ENV.STEP_SECONDS || 60);
const GAP_SECONDS = 10;

const users = new SharedArray('users', () => JSON.parse(open('./data.json')).users);
const target = new SharedArray('target', () => {
  const { products, couponId, preOrderId } = JSON.parse(open('./data.json'));
  return [{ products, couponId, preOrderId }];
})[0];

// 세 세트에 같은 값을 쓴다. 바꾸면 이전 세트와 비교할 수 없다.
const STEPS = { browse: [50, 100, 200, 400, 600], order: [5, 10, 20, 40, 80] };
const REQUESTS = {
  browse: ['list', 'detail', 'search'],
  order: ['cart', 'order', 'pay'],
  coupon: ['coupon'],
  preorder: ['preorder'],
};
const KEYWORDS = ['티셔츠', '니트', '운동화', '가방', '셔츠'];
const STATUS_CODES = [0, 200, 201, 202, 302, 400, 401, 403, 404, 409, 429, 500, 502, 503, 504];

const ok = new Rate('biz_ok'); // 업무상 성공. 대기열 202 는 성공이 아니다.
const statuses = new Counter('biz_status');

function buildScenarios() {
  const steps = __ENV.RATES ? __ENV.RATES.split(',').map(Number) : STEPS[SCENARIO];
  if (!steps) {
    // 폭주 시나리오: 모든 사용자가 동시에 한 번씩 누른다.
    return { burst: { executor: 'per-vu-iterations', vus: users.length, iterations: 1, maxDuration: '2m', exec: SCENARIO } };
  }
  return Object.fromEntries(steps.map((rate, i) => [`r${rate}`, {
    executor: 'constant-arrival-rate',
    rate,
    timeUnit: '1s',
    duration: `${STEP_SECONDS}s`,
    startTime: `${i * (STEP_SECONDS + GAP_SECONDS)}s`,
    gracefulStop: `${GAP_SECONDS}s`,
    preAllocatedVUs: Math.min(rate * 2, 500),
    maxVUs: 1000,
    exec: SCENARIO,
  }]));
}

const scenarios = buildScenarios();

// 하위 태그 지표는 threshold 가 있어야 요약에 나온다. 합격 기준이 아니라 출력용이다.
const thresholds = {};
for (const step of Object.keys(scenarios)) {
  thresholds[`biz_ok{scenario:${step}}`] = ['rate>=0'];
  thresholds[`dropped_iterations{scenario:${step}}`] = ['count>=0'];
  for (const name of REQUESTS[SCENARIO]) {
    thresholds[`http_req_duration{scenario:${step},name:${name}}`] = ['max>=0'];
    thresholds[`http_reqs{scenario:${step},name:${name}}`] = ['count>=0'];
  }
  for (const code of STATUS_CODES) {
    thresholds[`biz_status{scenario:${step},status:${code}}`] = ['count>=0'];
  }
}

export const options = {
  scenarios,
  thresholds,
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

const pick = (list) => list[Math.floor(Math.random() * list.length)];

function record(res, success) {
  ok.add(success);
  statuses.add(1, { status: String(res.status) });
}

function params(name, user) {
  const headers = { 'Content-Type': 'application/json' };
  if (user) headers.Authorization = `Bearer ${user.token}`;
  return { headers, tags: { name }, redirects: 0 };
}

export function browse() {
  const dice = Math.random();
  let res;
  if (dice < 0.5) {
    res = http.get(`${BASE}/api/products/search?page=${1 + Math.floor(Math.random() * 5)}&size=20`, params('list'));
  } else if (dice < 0.8) {
    res = http.get(`${BASE}/api/products/detail/${pick(target.products)}`, params('detail'));
  } else {
    res = http.get(`${BASE}/api/search?keyword=${encodeURIComponent(pick(KEYWORDS))}&page=1&pageSize=20`, params('search'));
  }
  record(res, res.status === 200);
}

export function order() {
  const user = users[exec.scenario.iterationInTest % users.length];
  const productId = pick(target.products);

  // 주문 서비스는 서버 장바구니에 같은 수량으로 담긴 상품만 받는다.
  const cart = http.post(`${BASE}/api/carts/products`, JSON.stringify({ productId, quantity: 1 }), params('cart', user));
  record(cart, cart.status === 200);
  if (cart.status !== 200) return;

  const body = JSON.stringify({
    orderType: 'STANDARD',
    pointPrice: 0,
    addressId: user.addressId,
    orderProductInfos: [{ productId, quantity: 1 }],
  });
  const res = http.post(`${BASE}/api/orders`, body, params('order', user));
  const checkoutUrl = res.status === 200 ? res.json('data.checkoutUrl') : null;
  record(res, Boolean(checkoutUrl));
  if (!checkoutUrl) {
    // 남겨 두면 다음에 같은 상품을 담을 때 수량이 2가 되어 주문이 연쇄로 거절된다.
    http.del(`${BASE}/api/carts/products/${productId}`, null, params('cleanup', user));
    return;
  }

  const paid = http.get(`${BASE}/payments/success?paymentKey=${checkoutUrl.split('paymentKey=')[1]}`, params('pay'));
  record(paid, paid.status === 302);
}

export function coupon() {
  const user = users[exec.vu.idInTest - 1];
  const res = http.post(`${BASE}/api/coupons/event/${target.couponId}`, null, params('coupon', user));
  record(res, res.status === 200);
}

export function preorder() {
  const user = users[exec.vu.idInTest - 1];
  const res = http.post(`${BASE}/api/preorders/${target.preOrderId}/order?addressId=${user.addressId}`, null, params('preorder', user));
  record(res, res.status === 200);
}

export function handleSummary(summary) {
  const metric = (key) => (summary.metrics[key] || {}).values;
  const rows = [`set=${SET} scenario=${SCENARIO}`, 'step request count rps p50 p95 p99 max(ms)'];
  for (const step of Object.keys(scenarios)) {
    for (const name of REQUESTS[SCENARIO]) {
      const time = metric(`http_req_duration{scenario:${step},name:${name}}`);
      const count = (metric(`http_reqs{scenario:${step},name:${name}}`) || {}).count;
      if (!time || !count) continue;
      const rps = step === 'burst' ? '-' : (count / STEP_SECONDS).toFixed(1);
      const times = [time.med, time['p(95)'], time['p(99)'], time.max].map(Math.round);
      rows.push([step, name, count, rps, ...times].join(' '));
    }
    const rate = (metric(`biz_ok{scenario:${step}}`) || {}).rate;
    const dropped = (metric(`dropped_iterations{scenario:${step}}`) || {}).count || 0;
    const codes = STATUS_CODES
      .map((code) => [code, (metric(`biz_status{scenario:${step},status:${code}}`) || {}).count])
      .filter(([, count]) => count)
      .map(([code, count]) => `${code}:${count}`);
    rows.push(`${step} ok=${rate === undefined ? '-' : (rate * 100).toFixed(2)}% dropped=${dropped} status=${codes.join(',')}`);
  }
  const text = `${rows.join('\n')}\n`;
  return {
    stdout: text,
    [`results/set${SET}-${SCENARIO}.json`]: JSON.stringify(summary, null, 1),
    [`results/set${SET}-${SCENARIO}.txt`]: text,
  };
}
