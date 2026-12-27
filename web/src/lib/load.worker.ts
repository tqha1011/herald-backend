import { send } from './api';
import { runLoad, type Load } from './load';

/** Sending hundreds of requests a second from the page itself would compete with drawing it. */
let load: Load;
const stop = new AbortController();

self.onmessage = ({ data }: MessageEvent<Load | 'stop'>) => {
  if (data === 'stop') {
    stop.abort();
    return;
  }
  const first = load === undefined;
  load = data;
  if (first) void runLoad(() => load, send, stop.signal).then((result) => self.postMessage(result));
};
