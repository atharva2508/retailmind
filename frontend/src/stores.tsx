import { FormEvent, useState } from "react";
import { api } from "./api";
import { STORE_CODES } from "./stockFile";
import { Card, count, ErrorBox, Icon, message, PageHead, STORES } from "./ui";

const EMPTY = { name: "", storeCode: "" };

/** Admins only. onAdded reloads the store list that every screen uses, this one included. */
export function Stores({ onAdded }: { onAdded: () => void }) {
  const [form, setForm] = useState(EMPTY);
  const [error, setError] = useState<string | null>(null);
  const [added, setAdded] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const stores = Object.entries(STORES);

  async function submit(event: FormEvent) {
    event.preventDefault();
    setBusy(true);
    setError(null);
    setAdded(null);
    try {
      const store = await api<{ name: string }>("/api/stores", { method: "POST", body: form });
      setAdded(store.name);
      setForm(EMPTY);
      onAdded();
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <>
      <PageHead eyebrow="All stores" title="Stores" lede="Every store shares your products and prices. Stock, orders and staff are kept per store." />
      <Card title="Add a store">
        <form onSubmit={submit}>
          <div className="row">
            <label>
              Store name
              <input value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} required maxLength={100} autoComplete="off" />
            </label>
            <label>
              Store code
              <input
                value={form.storeCode}
                onChange={(e) => setForm({ ...form, storeCode: e.target.value })}
                required
                minLength={2}
                maxLength={20}
                pattern="[A-Za-z0-9\-]+"
                title="Letters, digits or hyphens"
                autoComplete="off"
                aria-describedby="new-store-code-help"
              />
            </label>
          </div>
          <p id="new-store-code-help" className="sub">
            Upload files start with the code, like NORTH_20261212_SOD.csv. Use 2 to 20 letters, digits or hyphens. It cannot be changed later.
          </p>
          <ErrorBox text={error} />
          {added && (
            <p className="success" role="status">
              <Icon name="check" />
              <span>Added {added}. Pick it under Store in the menu to work in it, and add its people under Users.</span>
            </p>
          )}
          <div className="actions">
            <button className="btn btn-primary" type="submit" disabled={busy}>
              {busy ? "Adding…" : "Add store"}
            </button>
          </div>
        </form>
      </Card>
      <Card title={`${count(stores.length)} ${stores.length === 1 ? "store" : "stores"}`}>
        <div className="table-wrap">
          <table>
            <thead>
              <tr>
                <th>Store</th>
                <th>Code</th>
              </tr>
            </thead>
            <tbody>
              {stores.map(([id, name]) => (
                <tr key={id}>
                  <td className="person">{name}</td>
                  <td className="code">{STORE_CODES[Number(id)]}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </Card>
    </>
  );
}
