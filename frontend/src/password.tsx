import { FormEvent, useState } from "react";
import { changePassword, Session } from "./api";
import { ErrorBox, message } from "./ui";

/** Used for a change you ask for, and for the one you must make after someone else chose your password. */
export function PasswordForm({ session, onChanged, onCancel, cancelLabel }: { session: Session; onChanged: (session: Session) => void; onCancel: () => void; cancelLabel: string }) {
  const [current, setCurrent] = useState("");
  const [next, setNext] = useState("");
  const [again, setAgain] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function submit(event: FormEvent) {
    event.preventDefault();
    setError(null);
    if (next !== again) {
      setError("The two new passwords are not the same.");
      return;
    }
    setBusy(true);
    try {
      onChanged(await changePassword(current, next));
    } catch (e) {
      setError(message(e));
      setBusy(false);
    }
  }

  return (
    <form onSubmit={submit}>
      {/* Lets password managers update the right account. */}
      <input type="text" value={session.username} autoComplete="username" readOnly hidden />
      <label>
        {session.mustChangePassword ? "Temporary password" : "Current password"}
        <input type="password" value={current} onChange={(e) => setCurrent(e.target.value)} autoComplete="current-password" required autoFocus />
      </label>
      <label>
        New password (8 or more characters)
        <input type="password" value={next} onChange={(e) => setNext(e.target.value)} autoComplete="new-password" required minLength={8} maxLength={72} />
      </label>
      <label>
        New password again
        <input type="password" value={again} onChange={(e) => setAgain(e.target.value)} autoComplete="new-password" required minLength={8} maxLength={72} />
      </label>
      <ErrorBox text={error} />
      <div className="actions">
        <button className="btn btn-primary" type="submit" disabled={busy}>
          {busy ? "Saving…" : "Save new password"}
        </button>
        <button className="btn btn-ghost" type="button" onClick={onCancel}>
          {cancelLabel}
        </button>
      </div>
    </form>
  );
}
