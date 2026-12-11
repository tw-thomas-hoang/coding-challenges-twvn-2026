// Little's law control: VUS virtual users loop GET /hub-state with no think time, so the
// number in the system is known (VUS). Compare VUS with http_reqs rate x mean duration.
import http from 'k6/http';

export const options = {
  scenarios: { closed: { executor: 'constant-vus', vus: Number(__ENV.VUS), duration: __ENV.DURATION || '10s' } },
  summaryTrendStats: ['avg', 'med', 'p(99)', 'max'],
};

export default function () {
  http.get(`${__ENV.BASE}/hub-state?vehicle=truck&hub=nam&day=2025-11-11`);
}

export function handleSummary(data) {
  return { [__ENV.SUMMARY]: JSON.stringify(data) };
}
