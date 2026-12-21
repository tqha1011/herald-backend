// B1 (docs/specs/04-benchmarks.md): steady open-model load on POST /v1/notifications, all priorities.
//
//   k6 run k6/baseline.js
//   k6 run -e RATE=500 -e DURATION=3m -e BASE_URL=http://host:8080 k6/baseline.js
//
// Measures how fast the API accepts (202), not delivery time. constant-arrival-rate keeps sending at
// the target rate even when the server slows down, so latency is not hidden by coordinated omission.
// Record hardware, JDK, commit, sim settings and RATE next to the result in docs/results/.
import http from 'k6/http';
import { check } from 'k6';
import { uuidv4 } from 'https://jslib.k6.io/k6-utils/1.4.0/index.js';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const RATE = Number(__ENV.RATE || 200);
const DURATION = __ENV.DURATION || '2m';
const WARMUP = __ENV.WARMUP || '1m';
const VUS = Number(__ENV.VUS || 100);

function scenario(name, duration, startTime) {
	return {
		executor: 'constant-arrival-rate',
		rate: RATE,
		timeUnit: '1s',
		duration,
		startTime,
		preAllocatedVUs: VUS,
		maxVUs: VUS * 5,
		tags: { phase: name },
		exec: 'send',
	};
}

export const options = {
	scenarios: {
		// JIT warm-up, discarded: thresholds below only look at phase:measure.
		warmup: scenario('warmup', WARMUP, '0s'),
		measure: scenario('measure', DURATION, WARMUP),
	},
	thresholds: {
		'http_req_duration{phase:measure}': ['p(50)<1000', 'p(95)<1000', 'p(99)<1000'],
		'http_req_failed{phase:measure}': ['rate<0.001'],
		'checks{phase:measure}': ['rate>0.999'],
		'dropped_iterations{phase:measure}': ['count==0'],
	},
	summaryTrendStats: ['min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

// 20% OTP sms, 30% txn email, 50% marketing sms.
function pick() {
	const r = Math.random();
	const digits = String(Math.floor(Math.random() * 1e8)).padStart(8, '0');
	if (r < 0.2) {
		return { channel: 'SMS', priority: 'OTP', recipient: `+8490${digits}`, body: 'Your code is 123456', expiresInSeconds: 300 };
	}
	if (r < 0.5) {
		return { channel: 'EMAIL', priority: 'TXN', recipient: `user${digits}@example.com`, subject: 'Your receipt', body: 'Thanks for your order' };
	}
	return { channel: 'SMS', priority: 'MARKETING', recipient: `+8491${digits}`, body: 'Big sale today' };
}

export function send() {
	const res = http.post(`${BASE_URL}/v1/notifications`, JSON.stringify(pick()), {
		headers: {
			'Content-Type': 'application/json',
			'Idempotency-Key': uuidv4(),
			'X-Client-Id': 'k6',
		},
	});
	check(res, { 'status is 202': (r) => r.status === 202 });
}
