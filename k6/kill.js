// Kill test load (k6/killtest.py): steady TXN traffic, which has no deadline, so every accepted
// notification has to reach SENT however long the recovery takes.
import http from 'k6/http';
import { check } from 'k6';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const RUN = __ENV.RUN || String(Date.now());

export const options = {
	scenarios: {
		txn: {
			executor: 'constant-arrival-rate',
			rate: Number(__ENV.RATE || 40),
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
		JSON.stringify({ channel: 'SMS', priority: 'TXN', recipient: `+8490${digits}`, body: 'Thanks for your order' }),
		{
			headers: {
				'Content-Type': 'application/json',
				'Idempotency-Key': `${RUN}-${__VU}-${__ITER}`,
				'X-Client-Id': 'k6-kill',
			},
		});
	check(res, { 'status is 202': (r) => r.status === 202 });
}
