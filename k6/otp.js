// B2 / B3 (docs/specs/04-benchmarks.md): steady OTP traffic only, on an idle system or on top of a
// marketing backlog. Dispatch latency is read from the database (sent_at - created_at), not from k6.
//
//   k6 run k6/otp.js
//   k6 run -e RATE=20 -e DURATION=60s -e BASE_URL=http://host:8080 k6/otp.js
import http from 'k6/http';
import { check } from 'k6';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const RUN = __ENV.RUN || String(Date.now());

export const options = {
	scenarios: {
		otp: {
			executor: 'constant-arrival-rate',
			rate: Number(__ENV.RATE || 20),
			timeUnit: '1s',
			duration: __ENV.DURATION || '60s',
			preAllocatedVUs: 50,
			maxVUs: 200,
		},
	},
	thresholds: {
		http_req_failed: ['rate<0.001'],
		dropped_iterations: ['count==0'],
	},
};

export default function () {
	const digits = String(Math.floor(Math.random() * 1e8)).padStart(8, '0');
	const res = http.post(`${BASE_URL}/v1/notifications`,
		JSON.stringify({ channel: 'SMS', priority: 'OTP', recipient: `+8490${digits}`, body: 'Your code is 123456' }),
		{
			headers: {
				'Content-Type': 'application/json',
				'Idempotency-Key': `${RUN}-${__VU}-${__ITER}`,
				'X-Client-Id': 'k6-otp',
			},
		});
	check(res, { 'status is 202': (r) => r.status === 202 });
}
