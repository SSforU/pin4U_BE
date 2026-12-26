import http from 'k6/http';
import { check } from 'k6';
import crypto from 'k6/crypto';
import { Counter } from 'k6/metrics';

const base = __ENV.BASE_URL;
const secret = __ENV.HMAC_SECRET;
const place = 'kakao:WRITE-001';
const saved = new Counter('recommendations_saved');

if (!/^http:\/\/127\.0\.0\.1:\d+$/.test(base) || !secret || secret.length < 32) {
  throw new Error('전용 로컬 서버와 임시 인증 키가 필요합니다. scripts/check-recommendations.sh를 실행하세요.');
}

export function guestId() {
  const bytes = new Uint8Array(crypto.randomBytes(16));
  bytes[6] = (bytes[6] & 15) | 64;
  bytes[8] = (bytes[8] & 63) | 128;
  const hex = Array.from(bytes, (value) => value.toString(16).padStart(2, '0')).join('');
  return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-');
}

export function submit(slug, guest, expected) {
  const payload = '101.' + (Math.floor(Date.now() / 1000) + 300);
  const cookie = payload + '.' + crypto.hmac('sha256', secret, payload, 'hex');
  const response = http.post(base + '/api/requests/' + slug + '/recommendations', JSON.stringify({
    items: [{ external_id: place, recommender_nickname: '로컬테스트', guest_id: guest, tags: ['핫플'] }],
  }), {
    headers: { 'Content-Type': 'application/json' },
    cookies: { uid: cookie },
    redirects: 0,
    tags: { expected },
  });

  const data = response.status === 200 ? response.json('data') : null;
  const totals = data && data.totals;
  saved.add(totals ? totals.saved : 0);
  check(response, {
    ['result=' + expected]: () => totals && response.json('result') === 'success' &&
      ['saved', 'conflicts', 'invalid', 'not_found', 'out_of_radius'].every((key) =>
        totals[key] === (key === expected ? 1 : 0)) &&
      data[expected].length === 1 && data[expected][0].external_id === place &&
      (expected !== 'saved' || data.saved[0].recommended_count > 0) &&
      (expected !== 'invalid' || data.invalid[0].details.guest_id === 'invalid_uuid'),
  });
}
