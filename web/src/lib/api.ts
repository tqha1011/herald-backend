import type { Lane, ProviderName } from './board';

export interface ProviderConfig {
  latencyMs: number;
  errorRate: number;
  timeoutRate: number;
  rateLimitPerSec: number;
  dedupe: boolean;
}

export const HEALTHY: ProviderConfig = {
  latencyMs: 50, errorRate: 0, timeoutRate: 0, rateLimitPerSec: 1000, dedupe: true,
};

export interface Attempt {
  attemptNo: number;
  outcome: string;
  latencyMs: number | null;
  errorCode: string | null;
  startedAt: string;
}

export interface NotificationDetail {
  id: string;
  channel: string;
  priority: Lane;
  status: string;
  attemptCount: number;
  lastProvider: string | null;
  lastError: string | null;
  createdAt: string;
  sentAt: string | null;
  attempts: Attempt[];
}

async function expectOk(response: Response): Promise<Response> {
  if (!response.ok) throw new Error(`${response.status} ${response.statusText}`);
  return response;
}

export async function send(priority: Lane): Promise<void> {
  await expectOk(await fetch('/v1/notifications', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'Idempotency-Key': crypto.randomUUID(),
      'X-Client-Id': 'control-room',
    },
    body: JSON.stringify({ channel: 'SMS', priority, recipient: '+84900000000', body: `demo ${priority}` }),
  }));
}

/** Sends {@code count} notifications, a few at a time, so the browser stays responsive. */
export async function burst(priority: Lane, count: number): Promise<void> {
  let left = count;
  const lane = async () => {
    while (left > 0) {
      left -= 1;
      await send(priority);
    }
  };
  await Promise.all(Array.from({ length: Math.min(count, 8) }, lane));
}

export async function tune(provider: ProviderName, config: ProviderConfig): Promise<void> {
  await expectOk(await fetch(`/sim/providers/${provider}/channels/SMS`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(config),
  }));
}

export async function detail(id: string): Promise<NotificationDetail> {
  const response = await expectOk(await fetch(`/v1/notifications/${id}`));
  return response.json();
}
