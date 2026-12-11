// Mixed hold traffic at constant arrival rates (open model), two scenarios:
//   holds: ORDERS_PER_S arrivals/s; each POSTs /holds and, on 201, POSTs /holds/book.
//   reads: READS_PER_HOLD * ORDERS_PER_S arrivals/s, alternating quote preview and
//          hub-state by arrival number (so R = 1 is one of each per two orders).
// Hubs are drawn by fixture weight from HUBS (hubs.json from prepare.clj) with a seeded
// PRNG per arrival, so a rerun sends the same hub sequence. Every hub-scoped request sends
// X-Hub-Key for the balancer. Acknowledged bookings are summed per hub as
// bench_booked_g{hub:<route_key>} for the capacity check.
import http from 'k6/http';
import exec from 'k6/execution';
import { Counter } from 'k6/metrics';

const base = __ENV.BASE;
const ordersPerS = Number(__ENV.ORDERS_PER_S);
const readsPerHold = Number(__ENV.READS_PER_HOLD);
const duration = __ENV.DURATION || '20s';
const day = __ENV.DAY;
const weightG = Number(__ENV.WEIGHT_G || 1);
const seed = Number(__ENV.SEED || 20251111);
const runId = __ENV.RUN_ID;
const maxVUs = Number(__ENV.MAX_VUS || 3000);

const input = JSON.parse(open(__ENV.HUBS));
const hubs = input.hubs.filter((h) => h.count > 0);
const total = hubs.reduce((s, h) => s + h.count, 0);
const cumulative = [];
hubs.reduce((s, h) => { cumulative.push((s + h.count) / total); return s + h.count; }, 0);
const samples = input.quote_samples;

const bookedG = new Counter('bench_booked_g');
const status = {
  hold201: new Counter('bench_hold_201'), hold409: new Counter('bench_hold_409'),
  book200: new Counter('bench_book_200'), unexpected: new Counter('bench_unexpected'),
};

function rng(n) { // mulberry32 seeded by (seed, scenario stream, arrival number)
  let t = (seed ^ Math.imul(n + 1, 0x9e3779b1)) >>> 0;
  t = Math.imul(t ^ (t >>> 15), t | 1);
  t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
  return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
}
function pickHub(n) {
  const u = rng(n);
  return hubs[cumulative.findIndex((c) => u < c)] || hubs[hubs.length - 1];
}

const scenario = (rate, fn) => ({
  executor: 'constant-arrival-rate', rate, timeUnit: '1s', duration, exec: fn,
  preAllocatedVUs: Math.min(maxVUs, 200), maxVUs, gracefulStop: '10s',
});
const thresholds = {};
for (const r of ['holds', 'book', 'state', 'quote']) thresholds[`http_req_duration{route:${r}}`] = ['max>=0'];
for (const h of input.hubs) thresholds[`bench_booked_g{hub:${h.route_key}}`] = ['count>=0'];

export const options = {
  scenarios: Object.assign(
    { holds: scenario(ordersPerS, 'holdLifecycle') },
    readsPerHold > 0 ? { reads: scenario(ordersPerS * readsPerHold, 'read') } : {},
  ),
  thresholds,
  summaryTrendStats: ['avg', 'med', 'p(99)', 'p(99.9)', 'max', 'count'],
  discardResponseBodies: false,
};

const json = { headers: { 'Content-Type': 'application/json' } };

export function holdLifecycle() {
  const n = exec.scenario.iterationInTest;
  const h = pickHub(2 * n);
  const id = `${runId}-${n}`;
  const params = { headers: { 'Content-Type': 'application/json', 'X-Hub-Key': h.route_key } };
  const target = { hold_id: id, vehicle: h.vehicle, hub: h.hub, day };
  const res = http.post(`${base}/holds`, JSON.stringify({ ...target, account_id: id, weight_g: weightG }),
    { ...params, tags: { route: 'holds' } });
  if (res.status === 201) {
    status.hold201.add(1);
    const b = http.post(`${base}/holds/book`, JSON.stringify(target), { ...params, tags: { route: 'book' } });
    if (b.status === 200 && b.json('status') === 'booked') {
      status.book200.add(1);
      bookedG.add(weightG, { hub: h.route_key });
    } else {
      status.unexpected.add(1, { route: 'book', code: String(b.status) });
    }
  } else if (res.status === 409) {
    status.hold409.add(1);
  } else {
    status.unexpected.add(1, { route: 'holds', code: String(res.status) });
  }
}

export function read() {
  const n = exec.scenario.iterationInTest;
  if (n % 2 === 0) {
    const r = http.post(`${base}/quote-preview`, JSON.stringify(samples[(n / 2) % samples.length]),
      { ...json, tags: { route: 'quote' } });
    if (r.status !== 200) status.unexpected.add(1, { route: 'quote', code: String(r.status) });
  } else {
    const h = pickHub(2 * n + 1);
    const q = `vehicle=${h.vehicle}&hub=${encodeURIComponent(h.hub)}&day=${day}`;
    const r = http.get(`${base}/hub-state?${q}`, { headers: { 'X-Hub-Key': h.route_key }, tags: { route: 'state' } });
    if (r.status !== 200) status.unexpected.add(1, { route: 'state', code: String(r.status) });
  }
}

export function handleSummary(data) {
  return { [__ENV.SUMMARY]: JSON.stringify(data) };
}
