import { X } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { detail, type NotificationDetail } from '../lib/api';

/** What the database says about one message, next to what the events said. */
export function Inspector({ id, onClose }: { id: string | null; onClose: () => void }) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [data, setData] = useState<NotificationDetail | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (!id) {
      dialog.current?.close();
      return;
    }
    setData(null);
    setError(null);
    dialog.current?.showModal();
    let current = true;
    detail(id).then(
      (d) => current && setData(d),
      (e: Error) => current && setError(e.message),
    );
    return () => {
      current = false;
    };
  }, [id]);

  return (
    <dialog ref={dialog} className="inspector" onClose={onClose} aria-labelledby="inspector-title"
      onClick={(e) => e.target === dialog.current && onClose()}>
      <div>
        <header>
          <h2 id="inspector-title">Message {id?.slice(-6)}</h2>
          <button type="button" onClick={onClose} aria-label="Close"><X size={18} /></button>
        </header>
        {error && <p role="alert">Could not load it: {error}. Is the backend running?</p>}
        {!data && !error && <p className="note">Loading…</p>}
        {data && (
          <>
            <dl>
              <dt>Public id</dt><dd><code>{data.id}</code></dd>
              <dt>Priority</dt><dd>{data.priority}</dd>
              <dt>Status</dt><dd>{data.status}</dd>
              <dt>Last provider</dt><dd>{data.lastProvider ?? '–'}</dd>
              <dt>Last error</dt><dd>{data.lastError ?? '–'}</dd>
            </dl>
            <h3>Provider calls</h3>
            {data.attempts.length === 0 ? (
              <p className="note">No provider has been called yet.</p>
            ) : (
              <table>
                <thead>
                  <tr><th scope="col">Attempt</th><th scope="col">Outcome</th><th scope="col">Took</th><th scope="col">Code</th></tr>
                </thead>
                <tbody>
                  {data.attempts.map((a) => (
                    <tr key={a.attemptNo}>
                      <td>{a.attemptNo}</td>
                      <td>{a.outcome}</td>
                      <td>{a.latencyMs ?? '–'} ms</td>
                      <td>{a.errorCode ?? '–'}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </>
        )}
      </div>
    </dialog>
  );
}
