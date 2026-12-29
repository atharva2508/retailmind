import { FormEvent, useState } from "react";
import { Session, signUp } from "./api";
import { ErrorBox, message } from "./ui";

const EMPTY = { organizationName: "", storeName: "", storeCode: "", username: "", email: "", password: "" };

/** Creates an organization with its first store. Whoever signs up becomes its admin. */
export function SignUpForm({ onSignedUp, onCancel }: { onSignedUp: (session: Session) => void; onCancel: () => void }) {
  const [form, setForm] = useState(EMPTY);
  const [again, setAgain] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const field = (name: keyof typeof EMPTY) => ({ value: form[name], onChange: (e: { target: { value: string } }) => setForm({ ...form, [name]: e.target.value }), required: true });

  async function submit(event: FormEvent) {
    event.preventDefault();
    setError(null);
    if (form.password !== again) {
      setError("The two passwords are not the same.");
      return;
    }
    setBusy(true);
    try {
      onSignedUp(await signUp(form));
    } catch (e) {
      setError(message(e));
      setBusy(false);
    }
  }

  return (
    <form onSubmit={submit}>
      <fieldset>
        <legend>Your store</legend>
        <label>
          Organization name
          <input {...field("organizationName")} maxLength={100} autoComplete="organization" autoFocus />
        </label>
        <label>
          Store name
          <input {...field("storeName")} maxLength={100} autoComplete="off" />
        </label>
        <label>
          Store code
          <input {...field("storeCode")} minLength={2} maxLength={20} pattern="[A-Za-z0-9\-]+" title="Letters, digits or hyphens" autoComplete="off" aria-describedby="store-code-help" />
        </label>
        <p id="store-code-help" className="sub">
          A short name for upload files, 2 to 20 letters, digits or hyphens. With MAIN, a file is called MAIN_20261212_SOD.csv.
        </p>
      </fieldset>
      <fieldset>
        <legend>Your account</legend>
        <label>
          Username
          <input {...field("username")} minLength={3} maxLength={50} pattern="[A-Za-z0-9._\-]+" title="Letters, digits, dot, underscore or hyphen" autoComplete="username" />
        </label>
        <label>
          Email
          <input {...field("email")} type="email" maxLength={255} autoComplete="email" />
        </label>
        <label>
          Password (8 or more characters)
          <input {...field("password")} type="password" minLength={8} maxLength={72} autoComplete="new-password" />
        </label>
        <label>
          Password again
          <input type="password" value={again} onChange={(e) => setAgain(e.target.value)} required minLength={8} maxLength={72} autoComplete="new-password" />
        </label>
      </fieldset>
      <ErrorBox text={error} />
      <div className="actions">
        <button className="btn btn-primary" type="submit" disabled={busy}>
          {busy ? "Creating…" : "Create store"}
        </button>
        <button className="btn btn-ghost" type="button" onClick={onCancel}>
          Back to sign in
        </button>
      </div>
    </form>
  );
}
