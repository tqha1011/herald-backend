import type { HeraldEvent } from '../lib/board';
import { LANE_NAMES } from './Stage';

const TEXT: Record<HeraldEvent['stage'], (e: HeraldEvent) => string> = {
  ACCEPTED: () => 'accepted by the API',
  SENDING: (e) => `claimed by a worker, attempt ${e.attempt}`,
  PROVIDER_RESULT: (e) => `${e.provider} answered ${e.detail}`,
  BLOCKED: (e) => `held back: ${e.detail}`,
  STATE_CHANGED: (e) => `now ${e.detail}`,
};

export function Feed({ log, onSelect }: { log: HeraldEvent[]; onSelect: (id: string) => void }) {
  return (
    <section className="panel feed" aria-labelledby="feed-title">
      <header>
        <h2 id="feed-title">Event log</h2>
        <p className="note">Pick a line to see what the database has.</p>
      </header>
      {log.length === 0 ? (
        <p className="note">Nothing yet. Send an OTP to see its events arrive here.</p>
      ) : (
        <ol>
          {log.map((event) => (
            <li key={`${event.id}-${event.stage}-${event.attempt}-${event.at}`}
              className={event.stage === 'BLOCKED' || event.detail === 'DEAD' || event.detail === 'EXPIRED'
                || (event.stage === 'PROVIDER_RESULT' && event.detail !== 'OK') ? 'bad' : ''}>
              <button type="button" onClick={() => onSelect(event.id)}>
                <time dateTime={event.at}>{new Date(event.at).toLocaleTimeString('en-GB')}</time>
                <span className={`tag ${event.stream}`}><i />{LANE_NAMES[event.stream]}</span>
                <span className="what">{TEXT[event.stage](event)}</span>
              </button>
            </li>
          ))}
        </ol>
      )}
    </section>
  );
}
