import { Eraser, Flame, Megaphone, Receipt, RotateCcw, Send, Square, Unplug, Zap } from 'lucide-react';
import { AnimatePresence, motion } from 'motion/react';
import { useEffect, useRef, useState, type MouseEvent } from 'react';
import { Feed } from './components/Feed';
import { Inspector } from './components/Inspector';
import { LoadPanel } from './components/LoadPanel';
import { Providers } from './components/Providers';
import { failedSoFar, Rush, type RushState } from './components/Rush';
import { Stage, type StageHandle } from './components/Stage';
import { Timing } from './components/Timing';
import { burst, HEALTHY, tune, type ProviderConfig } from './lib/api';
import type { Lane, ProviderName } from './lib/board';
import { parseLoad, totalPerSecond, type Load } from './lib/load';
import { startRush, type RunningRush } from './lib/rush';
import { useBoard } from './lib/useBoard';

/** The simulator cannot be asked for its settings, so a reload keeps what this tab last sent. */
const SAVED = 'herald.providers';

function savedConfigs(): Record<ProviderName, ProviderConfig> {
  const saved = sessionStorage.getItem(SAVED);
  return saved ? JSON.parse(saved) : { primary: HEALTHY, secondary: HEALTHY };
}

const SAVED_LOAD = 'herald.load';

const LINK = { connecting: 'Connecting', live: 'Live', offline: 'Backend unreachable' };

export function App() {
  const { board, connection, now, reset } = useBoard();
  const stage = useRef<StageHandle>(null);
  const [selected, setSelected] = useState<string | null>(null);
  const [status, setStatus] = useState<{ text: string; failed: boolean; busy: boolean } | null>(null);
  const [configs, setConfigs] = useState(savedConfigs);
  const [rush, setRush] = useState<RushState | null>(null);
  const running = useRef<RunningRush | null>(null);
  const [load, setLoad] = useState(() => parseLoad(sessionStorage.getItem(SAVED_LOAD)));

  useEffect(() => sessionStorage.setItem(SAVED, JSON.stringify(configs)), [configs]);
  useEffect(() => sessionStorage.setItem(SAVED_LOAD, JSON.stringify(load)), [load]);

  useEffect(() => {
    if (!status || status.busy || status.failed) return;
    const timer = setTimeout(() => setStatus(null), 2500);
    return () => clearTimeout(timer);
  }, [status]);

  async function run(doing: string, done: string, action: () => Promise<void>) {
    setStatus({ text: doing, failed: false, busy: true });
    try {
      await action();
      setStatus({ text: done, failed: false, busy: false });
    } catch (e) {
      setStatus({ text: `${doing} failed: ${(e as Error).message}`, failed: true, busy: false });
    }
  }

  async function apply(provider: ProviderName, config: ProviderConfig) {
    await tune(provider, config);
    setConfigs((previous) => ({ ...previous, [provider]: config }));
  }

  const from = (event: MouseEvent, ...lanes: Lane[]) => stage.current?.launch(lanes, event.currentTarget);

  const send = (lane: Lane, count: number, what: string) => (event: MouseEvent) => {
    from(event, lane);
    void run(`Sending ${what}`, `Sent ${what}`, () => burst(lane, count));
  };

  /** Slow providers make a marketing backlog, then OTPs are sent into it. */
  const queueJump = (event: MouseEvent) => {
    from(event, 'MARKETING', 'OTP');
    void run('Filling the marketing lane, then sending OTPs into it', 'Watch the OTPs pass', async () => {
      const slow = { ...HEALTHY, latencyMs: 500 };
      await Promise.all([apply('primary', slow), apply('secondary', slow)]);
      await burst('MARKETING', 200);
      for (let i = 0; i < 6; i++) {
        await burst('OTP', 1);
        await new Promise((resolve) => setTimeout(resolve, 700));
      }
    });
  };

  const failover = (event: MouseEvent) => {
    from(event, 'TXN');
    void run('Breaking primary, then sending TXN', 'Primary is down, traffic moves to secondary', async () => {
      await apply('primary', { ...HEALTHY, errorRate: 1 });
      await burst('TXN', 40);
    });
  };

  /** A running rush hour follows the sliders on the spot. */
  const changeLoad = (next: Load) => {
    setLoad(next);
    running.current?.change(next);
  };

  /** Leaves the providers as they are, so one can be broken in the middle of it. */
  const rushHour = async (event: MouseEvent) => {
    if (rush?.sending) {
      running.current?.stop();
      return;
    }
    const button = event.currentTarget;
    stage.current?.launch(['OTP', 'TXN', 'MARKETING'], button, Infinity);
    const startedAt = Date.now();
    setRush({ startedAt, accepted: board.accepted, failed: failedSoFar(board), sending: true, refused: 0 });
    const mine = startRush(load);
    running.current = mine;
    let refused = 0;
    try {
      refused = (await mine.finished).failed;
    } catch (e) {
      setStatus({ text: `Rush hour failed: ${(e as Error).message}`, failed: true, busy: false });
    }
    // After a clear, a new rush may have begun by now.
    if (running.current !== mine) return;
    running.current = null;
    // The last events are still on their way; without this the rush would look finished for a moment.
    await new Promise((resolve) => setTimeout(resolve, 500));
    stage.current?.launch(['OTP', 'TXN', 'MARKETING'], button, 0);
    setRush((current) => (current?.startedAt === startedAt ? { ...current, sending: false, refused } : current));
  };

  const clear = () => {
    reset();
    running.current?.stop();
    running.current = null;
    setRush(null);
  };

  const restore = () => run('Restoring providers', 'Both providers are healthy', async () => {
    await Promise.all([apply('primary', HEALTHY), apply('secondary', HEALTHY)]);
  });

  return (
    <>
      <header className="masthead">
        <h1>Herald</h1>
        <p>OTPs stay fast while marketing drains</p>
        <div>
          <button type="button" className="quiet" onClick={clear}><Eraser size={16} />Clear</button>
          <p className={`link ${connection}`} role="status"><i aria-hidden="true" />{LINK[connection]}</p>
        </div>
      </header>

      <main>
        <Stage ref={stage} board={board} now={now} onSelect={setSelected}
          broken={{ primary: configs.primary.errorRate === 1, secondary: configs.secondary.errorRate === 1 }}
          onBreak={(name, broken) => run(broken ? `Breaking ${name}` : `Repairing ${name}`,
            broken ? `${name} now fails every call` : `${name} is healthy`,
            () => apply(name, broken ? { ...configs[name], errorRate: 1 } : HEALTHY))}>
          <AnimatePresence>
            {rush && <Rush rush={rush} seconds={load.seconds} board={board} now={now} onClose={() => setRush(null)} />}
          </AnimatePresence>
          <div className="controls">
            <div className="status" role="status">
              <AnimatePresence mode="wait">
                {status && (
                  <motion.p key={status.text} className={status.failed ? 'failed' : ''}
                    initial={{ opacity: 0, y: 8 }} animate={{ opacity: 1, y: 0 }}
                    exit={{ opacity: 0, transition: { duration: 0.12 } }} transition={{ duration: 0.2 }}>
                    {status.text}
                  </motion.p>
                )}
              </AnimatePresence>
            </div>
            <motion.div className="dock" role="toolbar" aria-label="Send messages and run scenarios"
              initial={{ opacity: 0, y: 32 }} animate={{ opacity: 1, y: 0 }}
              transition={{ type: 'spring', visualDuration: 0.45, bounce: 0.15, delay: 0.7 }}>
              <button type="button" className="primary" onClick={send('OTP', 1, 'an OTP')}>
                <Send size={17} />Send OTP
              </button>
              <button type="button" onClick={send('TXN', 20, '20 TXN')}><Receipt size={17} />20 TXN</button>
              <button type="button" onClick={send('MARKETING', 200, '200 marketing')}>
                <Megaphone size={17} />200 marketing
              </button>
              <hr />
              <button type="button" className={rush?.sending ? 'running' : ''} onClick={rushHour}
                disabled={!rush?.sending && totalPerSecond(load) === 0}>
                {rush?.sending ? <><Square size={17} />Stop</> : <><Flame size={17} />Rush hour</>}
              </button>
              <button type="button" onClick={queueJump}><Zap size={17} />Jump the queue</button>
              <button type="button" onClick={failover}><Unplug size={17} />Kill primary</button>
              <button type="button" onClick={restore}><RotateCcw size={17} />Restore</button>
            </motion.div>
          </div>
        </Stage>

        <p className="note pace">
          Lights are slowed down so each step can be seen. The times are the real ones. Click a light to inspect it.
        </p>

        <LoadPanel load={load} sending={rush?.sending ?? false} onChange={changeLoad} />

        <div className="decks">
          <Timing board={board} />
          <Providers configs={configs} onTune={(p, c) => run(`Tuning ${p}`, `${p} tuned`, () => apply(p, c))} />
          <Feed log={board.log} onSelect={setSelected} />
        </div>
      </main>

      <Inspector id={selected} onClose={() => setSelected(null)} />
    </>
  );
}
