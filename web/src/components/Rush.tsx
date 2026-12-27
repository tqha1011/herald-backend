import { X } from 'lucide-react';
import { motion } from 'motion/react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { percentile, tally, type Board, type Lane } from '../lib/board';
import { duration } from '../lib/format';
import { Count } from './Count';

/** Counters when the rush began: the board may already have had messages on it. */
export interface RushState {
  startedAt: number;
  accepted: number;
  failed: number;
  sending: boolean;
  /** Requests the API refused or that never got there. */
  refused: number;
}

const total = (counts: Record<Lane, number>) => counts.OTP + counts.TXN + counts.MARKETING;
export const failedSoFar = (board: Board) => total(board.failed);

/** How hard the gateway is being pushed, and what came out of it once the queues are empty. */
export function Rush({ rush, seconds, board, now, onClose }: {
  rush: RushState; seconds: number; board: Board; now: number; onClose: () => void;
}) {
  const rate = useRates(board, now);
  const left = Math.max(0, Math.ceil(seconds - (now - rush.startedAt) / 1000));
  const waiting = tally(board).unfinished;
  const phase = rush.sending ? 'sending' : waiting > 0 ? 'draining' : 'done';
  const accepted = board.accepted - rush.accepted;
  const failed = failedSoFar(board) - rush.failed;

  const done = phase === 'done';
  const samples = useRef(board.samples);
  samples.current = board.samples;
  // Worked out once: sorting thousands of times on every event would stutter.
  const p95 = useMemo(() => {
    const of = (lane: Lane) => duration(percentile(
      samples.current.filter((s) => s.lane === lane && s.seenAt >= rush.startedAt).map((s) => s.ms), 0.95));
    return done ? { otp: of('OTP'), marketing: of('MARKETING') } : null;
  }, [done, rush.startedAt]);

  return (
    <motion.section className="rush" aria-label="Rush hour" initial={{ opacity: 0, y: -16 }} animate={{ opacity: 1, y: 0 }}
      exit={{ opacity: 0, y: -12, transition: { duration: 0.15 } }}
      transition={{ type: 'spring', visualDuration: 0.35, bounce: 0.15 }}>
      <header>
        <h3>{phase === 'sending' ? 'Rush hour' : phase === 'draining' ? 'Working through the queue' : 'Rush hour over'}</h3>
        {phase === 'sending' && <span>{left} s left</span>}
        {phase === 'draining' && <span><Count value={waiting} /> to go</span>}
        {phase !== 'sending' && <button type="button" aria-label="Close" onClick={onClose}><X size={16} /></button>}
      </header>
      {p95 ? (
        <>
          <p className="rates result"><span><strong>{accepted.toLocaleString('en')}</strong> accepted</span>
            <span><strong>{failed.toLocaleString('en')}</strong> dead or expired</span></p>
          <p>p95: OTP {p95.otp}, marketing {p95.marketing}</p>
          {rush.refused > 0 && <p className="refused">{rush.refused} requests did not reach the API</p>}
        </>
      ) : (
        <p className="rates">
          <span><strong><Count value={rate.in} /></strong>/s in</span>
          <span><strong><Count value={rate.out} /></strong>/s out</span>
        </p>
      )}
      {phase === 'sending' && (
        <div className="bar" aria-hidden="true">
          <i style={{ scale: `${1 - left / seconds} 1` }} />
        </div>
      )}
    </motion.section>
  );
}

/** Messages accepted and finished over the last three seconds, per second. */
function useRates(board: Board, now: number): { in: number; out: number } {
  const latest = useRef(board);
  latest.current = board;
  const history = useRef<{ at: number; in: number; out: number }[]>([]);
  const [rate, setRate] = useState({ in: 0, out: 0 });

  useEffect(() => {
    const { accepted, sent, failed } = latest.current;
    const point = { at: now, in: accepted, out: total(sent) + total(failed) };
    const points = [...history.current, point].slice(-4);
    history.current = points;
    const first = points[0]!;
    const seconds = (now - first.at) / 1000;
    if (seconds > 0) {
      setRate({ in: Math.max(0, point.in - first.in) / seconds, out: Math.max(0, point.out - first.out) / seconds });
    }
  }, [now]);

  return rate;
}
