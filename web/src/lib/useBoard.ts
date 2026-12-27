import { useEffect, useState } from 'react';
import { advance, applyEvents, clearBoard, emptyBoard, type Board, type HeraldEvent } from './board';

export type Connection = 'connecting' | 'live' | 'offline';

/** Events are buffered and applied in batches: a burst would otherwise render once per event. */
export function useBoard(): { board: Board; connection: Connection; now: number; reset: () => void } {
  const [board, setBoard] = useState(emptyBoard);
  const [connection, setConnection] = useState<Connection>('connecting');
  const [now, setNow] = useState(() => Date.now());

  useEffect(() => {
    let buffer: HeraldEvent[] = [];
    let source: EventSource;
    let retry: ReturnType<typeof setTimeout>;

    const connect = () => {
      source = new EventSource('/v1/stream');
      source.onopen = () => setConnection('live');
      source.onmessage = (message) => buffer.push(JSON.parse(message.data));
      source.onerror = () => {
        setConnection('offline');
        // EventSource gives up for good on an error status, such as a proxy with no backend behind it.
        if (source.readyState === EventSource.CLOSED) retry = setTimeout(connect, 2000);
      };
    };
    connect();

    const frame = setInterval(() => {
      const events = buffer;
      buffer = [];
      const at = Date.now();
      setBoard((previous) => advance(applyEvents(previous, events, at), at));
    }, 80);
    const clock = setInterval(() => setNow(Date.now()), 1000);

    return () => {
      source.close();
      clearTimeout(retry);
      clearInterval(frame);
      clearInterval(clock);
    };
  }, []);

  return { board, connection, now, reset: () => setBoard(clearBoard) };
}
