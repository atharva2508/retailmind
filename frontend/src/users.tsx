import { FormEvent, useEffect, useRef, useState } from "react";
import { api, Role, Session } from "./api";
import { Card, count, ErrorBox, Icon, Loading, message, PageHead, ROLE_NAMES, STORES, useLoad, when } from "./ui";

interface UserRow {
  id: number;
  username: string;
  email: string;
  role: Role;
  storeId: number | null;
  createdAt: string;
  canManage: boolean;
}

const ROLE_HELP: Record<Role, string> = {
  ROLE_USER: "Views their own store.",
  ROLE_REVIEWER: "Approves or rejects other people's price proposals for their store.",
  ROLE_STORE_MANAGER: "Runs one store: creates price proposals, adds and removes its staff.",
  ROLE_ADMIN: "Full access to every store, including uploads and users.",
};

function RoleSelect({ value, onChange, label }: { value: Role; onChange: (role: Role) => void; label?: string }) {
  return (
    <select value={value} aria-label={label} onChange={(e) => onChange(e.target.value as Role)}>
      {(Object.keys(ROLE_HELP) as Role[]).map((role) => (
        <option key={role} value={role}>
          {ROLE_NAMES[role]}
        </option>
      ))}
    </select>
  );
}

function StoreSelect({ value, onChange, optional, label }: { value: number | null; onChange: (storeId: number | null) => void; optional: boolean; label?: string }) {
  return (
    <select value={value ?? ""} aria-label={label} required={!optional} onChange={(e) => onChange(e.target.value ? Number(e.target.value) : null)}>
      <option value="">{optional ? "All stores" : "Choose a store"}</option>
      {Object.entries(STORES).map(([id, name]) => (
        <option key={id} value={id}>
          {name}
        </option>
      ))}
    </select>
  );
}

/** Admins manage everyone. Store managers see their store's people and add or remove staff. The API enforces both. */
export function Users({ session }: { session: Session }) {
  const isAdmin = session.role === "ROLE_ADMIN";
  const list = useLoad(() => api<UserRow[]>("/api/users"), []);
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [editing, setEditing] = useState<{ id: number; role: Role; storeId: number | null; password: string } | null>(null);
  const [deleting, setDeleting] = useState<number | null>(null);
  const [resetting, setResetting] = useState<{ id: number; password: string } | null>(null);

  // The list can be long: bring the result to the person who is working further down.
  const noticeRef = useRef<HTMLParagraphElement>(null);
  useEffect(() => {
    if (notice) noticeRef.current?.focus();
  }, [notice]);
  const rowErrorRef = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (error) rowErrorRef.current?.scrollIntoView({ block: "nearest" });
  }, [error]);

  const openRow = editing?.id ?? resetting?.id ?? deleting;

  /** One row is open at a time, for one thing. */
  function closeRow() {
    setError(null);
    setEditing(null);
    setDeleting(null);
    setResetting(null);
  }

  async function act(done: string, run: () => Promise<unknown>): Promise<boolean> {
    setBusy(true);
    setNotice(null);
    setError(null);
    try {
      await run();
      setNotice(done);
      closeRow();
      list.reload();
      return true;
    } catch (e) {
      setError(message(e));
      return false;
    } finally {
      setBusy(false);
    }
  }

  const waiting = (list.data ?? []).filter((u) => u.storeId == null && u.role !== "ROLE_ADMIN").length;

  return (
    <>
      <PageHead
        eyebrow={isAdmin ? "All stores" : STORES[session.storeId!]}
        title="Users"
        lede={isAdmin ? "Create accounts, choose what each person can do, and remove people who leave." : "Add staff to your store and remove people who leave. Only an admin can give other roles."}
      />
      {notice && (
        <p className="success" role="status" tabIndex={-1} ref={noticeRef}>
          <Icon name="check" />
          <span>{notice}</span>
        </p>
      )}
      <ErrorBox text={openRow == null ? error : null} />
      <NewUser isAdmin={isAdmin} busy={busy} onCreate={(user) => {
          closeRow();
          return act(`${user.username.toLowerCase()} can now sign in. Give them the temporary password; they choose their own the first time.`, () => api("/api/users", { method: "POST", body: user }));
        }}
      />
      <Card title={list.data ? `${count(list.data.length)} ${list.data.length === 1 ? "user" : "users"}` : "Users"} sub={waiting > 0 ? `${count(waiting)} registered themselves and cannot see anything until you give them a store.` : undefined}>
        <Loading show={list.loading} />
        <ErrorBox text={list.error} />
        {list.data && (
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>User</th>
                  <th>Role</th>
                  <th>Store</th>
                  <th>Created</th>
                  <th>
                    <span className="sr-only">Actions</span>
                  </th>
                </tr>
              </thead>
              <tbody>
                {list.data.map((u) => {
                  const edit = editing?.id === u.id ? editing : null;
                  // Their store's manager may know the password of a staff account, so a higher role needs a new one.
                  const needsPassword = edit != null && u.role === "ROLE_USER" && u.storeId != null && edit.role !== "ROLE_USER";
                  return (
                    <tr key={u.id}>
                      <td className="person">
                        <b>{u.username}</b>
                        {u.username === session.username && " (you)"}
                        <div className="sub">{u.email}</div>
                      </td>
                      <td>{edit ? <RoleSelect label={`Role of ${u.username}`} value={edit.role} onChange={(role) => setEditing({ ...edit, role })} /> : ROLE_NAMES[u.role]}</td>
                      <td>
                        {edit ? (
                          <StoreSelect label={`Store of ${u.username}`} value={edit.storeId} optional={edit.role === "ROLE_ADMIN"} onChange={(storeId) => setEditing({ ...edit, storeId })} />
                        ) : u.role === "ROLE_ADMIN" ? (
                          "All stores"
                        ) : u.storeId != null ? (
                          STORES[u.storeId] ?? u.storeId
                        ) : (
                          "Not assigned"
                        )}
                      </td>
                      <td>{when(u.createdAt)}</td>
                      <td>
                        {edit ? (
                          <form
                            key="edit"
                            onSubmit={(event) => {
                              event.preventDefault();
                              act(
                                needsPassword ? `Saved ${u.username}. Give them the temporary password; they choose their own when they sign in.` : `Saved ${u.username}. It takes effect right away.`,
                                () => api(`/api/users/${u.id}`, { method: "PUT", body: { role: edit.role, storeId: edit.storeId, password: needsPassword ? edit.password : undefined } }),
                              );
                            }}
                          >
                            {needsPassword && (
                              <label>
                                Temporary password for {u.username} (8 or more characters)
                                <input type="password" value={edit.password} onChange={(e) => setEditing({ ...edit, password: e.target.value })} required minLength={8} maxLength={72} autoComplete="new-password" />
                              </label>
                            )}
                            <div className="actions">
                              <button className="btn btn-primary btn-sm" type="submit" disabled={busy || (edit.storeId == null && edit.role !== "ROLE_ADMIN")}>
                                Save
                              </button>
                              <button className="btn btn-ghost btn-sm" type="button" onClick={closeRow}>
                                Cancel
                              </button>
                            </div>
                            {needsPassword && <p className="sub">Needed for a higher role, because the store's manager may know the current one. It signs them out everywhere.</p>}
                          </form>
                        ) : deleting === u.id ? (
                          // Its own key, so it is a new element and Keep really gets the focus: a second Enter must not delete.
                          <div key="delete" className="actions" role="group" aria-label={`Delete ${u.username}? This cannot be undone, and the username cannot be used again.`}>
                            <button className="btn btn-danger btn-sm" type="button" disabled={busy} onClick={() => act(`Deleted ${u.username}. They no longer have access.`, () => api(`/api/users/${u.id}`, { method: "DELETE" }))}>
                              Yes, delete {u.username}
                            </button>
                            <button className="btn btn-ghost btn-sm" type="button" autoFocus onClick={closeRow}>
                              Keep
                            </button>
                            <span className="sub">This cannot be undone, and the username cannot be used again.</span>
                          </div>
                        ) : resetting?.id === u.id ? (
                          <form
                            key="reset"
                            onSubmit={(event) => {
                              event.preventDefault();
                              act(`Reset the password of ${u.username}. Give them the temporary one; they choose their own when they sign in.`, () => api(`/api/users/${u.id}/password`, { method: "PUT", body: { password: resetting.password } }));
                            }}
                          >
                            <label>
                              Temporary password for {u.username} (8 or more characters)
                              <input type="password" value={resetting.password} onChange={(e) => setResetting({ id: u.id, password: e.target.value })} required minLength={8} maxLength={72} autoComplete="new-password" autoFocus />
                            </label>
                            <div className="actions">
                              <button className="btn btn-primary btn-sm" type="submit" disabled={busy}>
                                Reset password
                              </button>
                              <button className="btn btn-ghost btn-sm" type="button" onClick={closeRow}>
                                Cancel
                              </button>
                            </div>
                            <p className="sub">This signs them out everywhere.</p>
                          </form>
                        ) : (
                          u.canManage && (
                            <div className="actions">
                              {isAdmin && (
                                <button
                                  className="btn btn-ghost btn-sm"
                                  type="button"
                                  aria-label={`Change role or store of ${u.username}`}
                                  onClick={() => {
                                    closeRow();
                                    setEditing({ id: u.id, role: u.role, storeId: u.storeId, password: "" });
                                  }}
                                >
                                  Change
                                </button>
                              )}
                              <button
                                className="btn btn-ghost btn-sm"
                                type="button"
                                aria-label={`Reset password of ${u.username}`}
                                onClick={() => {
                                  closeRow();
                                  setResetting({ id: u.id, password: "" });
                                }}
                              >
                                Reset password
                              </button>
                              <button
                                className="btn btn-danger btn-sm"
                                type="button"
                                aria-label={`Delete ${u.username}`}
                                onClick={() => {
                                  closeRow();
                                  setDeleting(u.id);
                                }}
                              >
                                Delete
                              </button>
                            </div>
                          )
                        )}
                        {openRow === u.id && (
                          <div ref={rowErrorRef}>
                            <ErrorBox text={error} />
                          </div>
                        )}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </Card>
    </>
  );
}

interface NewUserBody {
  username: string;
  email: string;
  password: string;
  role: Role;
  storeId: number | null;
}

const EMPTY: NewUserBody = { username: "", email: "", password: "", role: "ROLE_USER", storeId: null };

function NewUser({ isAdmin, busy, onCreate }: { isAdmin: boolean; busy: boolean; onCreate: (user: NewUserBody) => Promise<boolean> }) {
  const [user, setUser] = useState(EMPTY);

  async function submit(event: FormEvent) {
    event.preventDefault();
    if (await onCreate(user)) setUser(EMPTY);
  }

  return (
    <Card title="Add a user" sub={isAdmin ? undefined : "They will be staff in your store: they can look, but not change prices or stock."}>
      <form onSubmit={submit} autoComplete="off">
        <div className="row">
          <label>
            Username
            <input
              value={user.username}
              onChange={(e) => setUser({ ...user, username: e.target.value })}
              required
              minLength={3}
              maxLength={50}
              pattern="[A-Za-z0-9._\-]+"
              title="Letters, digits, dot, underscore or hyphen"
              autoComplete="off"
            />
          </label>
          <label>
            Email
            <input type="email" value={user.email} onChange={(e) => setUser({ ...user, email: e.target.value })} required maxLength={255} autoComplete="off" />
          </label>
          <label>
            Temporary password (8 or more characters)
            <input type="password" value={user.password} onChange={(e) => setUser({ ...user, password: e.target.value })} required minLength={8} maxLength={72} autoComplete="new-password" />
          </label>
          {isAdmin && (
            <>
              <label>
                Role
                <RoleSelect value={user.role} onChange={(role) => setUser({ ...user, role })} />
              </label>
              <label>
                Store
                <StoreSelect value={user.storeId} optional={user.role === "ROLE_ADMIN"} onChange={(storeId) => setUser({ ...user, storeId })} />
              </label>
            </>
          )}
        </div>
        {isAdmin && (
          <p className="sub" role="status">
            {ROLE_NAMES[user.role]}: {ROLE_HELP[user.role]}
          </p>
        )}
        <div className="actions">
          <button className="btn btn-primary" type="submit" disabled={busy}>
            Add user
          </button>
        </div>
      </form>
    </Card>
  );
}
