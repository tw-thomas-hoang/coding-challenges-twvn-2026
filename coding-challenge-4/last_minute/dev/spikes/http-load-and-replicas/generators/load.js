// Generator comparison: one GET per arrival at a constant arrival rate (open model).
// RATE, DURATION, MAX_VUS, TARGET and SUMMARY come from the environment.
import http from 'k6/http';
import exec from 'k6/execution';
import { Counter, Trend } from 'k6/metrics';

const rate = Number(__ENV.RATE || 100);
const badStatus = new Counter('bench_bad_status');
// Time from the arrival's scheduled start to its actual start and to its completion.
// The schedule is reconstructed as scenario start + iterationInTest / rate. In k6 0.57.0
// a dropped arrival advances the scheduler without consuming an iteration number, so
// these two trends are valid only for runs with zero dropped_iterations.
const startLag = new Trend('bench_start_lag', true);
const fromIntended = new Trend('bench_from_intended', true);

export const options = {
  scenarios: {
    arrivals: {
      executor: 'constant-arrival-rate',
      rate,
      timeUnit: '1s',
      duration: __ENV.DURATION || '2s',
      preAllocatedVUs: Number(__ENV.MAX_VUS || 100),
      maxVUs: Number(__ENV.MAX_VUS || 100),
      gracefulStop: '5s',
    },
  },
  summaryTrendStats: ['med', 'p(99)', 'p(99.9)', 'max', 'count'],
};

export function setup() {
  console.log('BENCH_INJECTION_START');
}

export default function () {
  const intended = exec.scenario.startTime + (exec.scenario.iterationInTest * 1000) / rate;
  startLag.add(Date.now() - intended);
  const response = http.get(__ENV.TARGET, { timeout: '5s' });
  fromIntended.add(Date.now() - intended);
  badStatus.add(response.status !== 200 ? 1 : 0);
}

export function handleSummary(data) {
  return { [__ENV.SUMMARY]: JSON.stringify(data) };
}
