// 기존 파일명을 유지한다. 추천 등록은 RequestCreatedEvent를 발행하지 않는다.
import { sleep } from 'k6';
import { guestId, submit } from './recommendations.js';

export const options = {
  scenarios: {
    write_load: { executor: 'per-vu-iterations', vus: 5, iterations: 30, maxDuration: '90s' },
  },
  thresholds: {
    checks: ['rate==1'],
    http_req_failed: ['rate==0'],
    http_reqs: ['count==150'],
    recommendations_saved: ['count==150'],
    http_req_duration: ['p(95)<2000'],
  },
};

export default function () {
  submit('perf-write-001', guestId(), 'saved');
  sleep(1);
}
