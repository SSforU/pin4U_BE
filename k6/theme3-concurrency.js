import { guestId, submit } from './recommendations.js';

export const options = {
  scenarios: {
    concurrency_test: { executor: 'per-vu-iterations', vus: 50, iterations: 1, maxDuration: '30s' },
  },
  thresholds: {
    checks: ['rate==1'],
    http_req_failed: ['rate==0'],
    http_reqs: ['count==150'],
    recommendations_saved: ['count==50'],
  },
};

export default function () {
  const id = guestId();
  submit('perf-write-002', id, 'saved');
  submit('perf-write-002', id, 'conflicts');
  submit('perf-write-002', 'invalid', 'invalid');
}
