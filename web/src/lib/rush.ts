import type { Load } from './load';

export interface RunningRush {
  change: (load: Load) => void;
  stop: () => void;
  finished: Promise<{ sent: number; failed: number }>;
}

/** Runs the load in a worker until its time is over or it is stopped. */
export function startRush(load: Load): RunningRush {
  const worker = new Worker(new URL('./load.worker.ts', import.meta.url), { type: 'module' });
  const finished = new Promise<{ sent: number; failed: number }>((resolve, reject) => {
    worker.onmessage = ({ data }) => resolve(data);
    worker.onerror = (event) => reject(new Error(event.message || 'the worker did not start'));
  }).finally(() => worker.terminate());
  worker.postMessage(load);
  return { change: (next) => worker.postMessage(next), stop: () => worker.postMessage('stop'), finished };
}
