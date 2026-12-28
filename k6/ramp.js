// Ramp: the same mix as the demo page's rush hour (5% OTP, 20% TXN, 75% marketing) at rising rates,
// to see how much the API accepts and how long each lane takes.
//
//   k6 run k6/ramp.js
//   k6 run -e RATES=200,500,1000,2000 -e STEP=15 -e RUN=r1 -e BASE_URL=http://host:8080 k6/ramp.js
//
// Several instances: give their URLs with commas in BASE_URL, and each gets the same share.
//
// It prints what the API accepted. Dispatch latency per lane is in the database: k6/ramp.sql.
// Marketing takes minutes to drain after the last step, which is part of the picture.
import http from 'k6/http';
import { Counter } from 'k6/metrics';

const BASE_URLS = (__ENV.BASE_URL || 'http://localhost:8080').split(',');
const RATES = (__ENV.RATES || '200,500,1000,2000').split(',').map(Number);
const STEP = Number(__ENV.STEP || 15);
const WARMUP = Number(__ENV.WARMUP || 10);
const GAP = 3;
const RUN = __ENV.RUN || String(Date.now());
// A limit on the memory k6 takes. Requests it has no user for are reported as not sent.
const MAX_VUS = Number(__ENV.MAX_VUS || 1000);

const accepted = new Counter('accepted');

function scenario(name, rate, seconds, startAt) {
	return {
		executor: 'constant-arrival-rate',
		rate,
		timeUnit: '1s',
		duration: `${seconds}s`,
		startTime: `${startAt}s`,
		gracefulStop: '10s',
		preAllocatedVUs: Math.min(MAX_VUS, Math.max(50, Math.ceil(rate / 5))),
		maxVUs: Math.min(MAX_VUS, Math.max(200, rate)),
		env: { STEP_NAME: name },
	};
}

const scenarios = { warmup: scenario('warmup', RATES[0], WARMUP, 0) };
const thresholds = {};
RATES.forEach((rate, i) => {
	const name = `r${rate}`;
	scenarios[name] = scenario(name, rate, STEP, WARMUP + GAP + i * (STEP + GAP));
	// Always true: a threshold is how k6 is told to keep numbers per step.
	thresholds[`accepted{scenario:${name}}`] = ['count>=0'];
	thresholds[`http_req_duration{scenario:${name}}`] = ['max>=0'];
	thresholds[`http_req_failed{scenario:${name}}`] = ['rate>=0'];
	thresholds[`dropped_iterations{scenario:${name}}`] = ['count>=0'];
});

export const options = {
	scenarios,
	thresholds,
	discardResponseBodies: true,
	summaryTrendStats: ['med', 'p(95)', 'p(99)', 'max'],
};

function pick() {
	const r = Math.random();
	if (r < 0.05) return 'OTP';
	return r < 0.25 ? 'TXN' : 'MARKETING';
}

export default function () {
	const priority = pick();
	const res = http.post(`${BASE_URLS[(__VU + __ITER) % BASE_URLS.length]}/v1/notifications`,
		JSON.stringify({ channel: 'SMS', priority, recipient: '+84900000000', body: `ramp ${priority}` }),
		{
			headers: {
				'Content-Type': 'application/json',
				'Idempotency-Key': `${RUN}:${__ENV.STEP_NAME}:${__VU}-${__ITER}`,
				'X-Client-Id': 'k6-ramp',
			},
		});
	if (res.status === 202) accepted.add(1);
}

export function handleSummary(data) {
	const of = (metric, name) => data.metrics[`${metric}{scenario:${name}}`]?.values ?? {};
	const ms = (v) => (v === undefined ? '-' : v.toFixed(0));
	const lines = [
		`Run ${RUN}, ${STEP} s per step`,
		'',
		'| Asked req/s | Accepted req/s | Not sent by k6 | Failed | p50 ms | p95 ms | p99 ms | max ms |',
		'|---|---|---|---|---|---|---|---|',
	];
	for (const rate of RATES) {
		const name = `r${rate}`;
		const time = of('http_req_duration', name);
		// On http_req_failed, "passes" counts the requests that did fail.
		lines.push(`| ${rate} | ${((of('accepted', name).count ?? 0) / STEP).toFixed(0)} | ${of('dropped_iterations', name).count ?? 0} `
			+ `| ${of('http_req_failed', name).passes ?? 0} | ${ms(time.med)} | ${ms(time['p(95)'])} | ${ms(time['p(99)'])} | ${ms(time.max)} |`);
	}
	return { stdout: `\n${lines.join('\n')}\n` };
}
