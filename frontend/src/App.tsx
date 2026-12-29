import { FormEvent, ReactNode, useEffect, useState } from "react";
import { api, ApiError, login, logout, resume, Role, Session, setSessionLostHandler } from "./api";
import { Card, ErrorBox, Icon, Loading, message, PageHead, ROLE_NAMES, ScreenBoundary, STORES, useLoad, useTheme } from "./ui";
import { SignUpForm } from "./signup";
import { STORE_CODES } from "./stockFile";
import { Dashboard, Fulfillment, Products, Reconciliation } from "./stock";
import { Audit, Chat, Imports, Proposals } from "./work";
import { PasswordForm } from "./password";
import { Stores } from "./stores";
import { Users } from "./users";

type ScreenId = "dashboard" | "products" | "reconciliation" | "fulfillment" | "proposals" | "chat" | "imports" | "stores" | "users" | "audit" | "password";

const ALL: Role[] = ["ROLE_ADMIN", "ROLE_STORE_MANAGER", "ROLE_REVIEWER", "ROLE_USER"];

// Mirrors the @PreAuthorize rules of the API, so nobody is shown a screen that would only answer 403.
// The API still enforces every rule; this list only decides what the menu shows.
const SCREENS: { id: ScreenId; label: string; icon: string; group: string; roles: Role[] }[] = [
  { id: "dashboard", label: "Overview", icon: "dashboard", group: "Store", roles: ALL },
  { id: "products", label: "Products & stock", icon: "box", group: "Store", roles: ALL },
  { id: "reconciliation", label: "Reconciliation", icon: "scale", group: "Store", roles: ["ROLE_ADMIN", "ROLE_STORE_MANAGER", "ROLE_USER"] },
  { id: "fulfillment", label: "Fulfillment", icon: "truck", group: "Store", roles: ALL },
  { id: "proposals", label: "Pricing proposals", icon: "tag", group: "Work", roles: ALL },
  { id: "chat", label: "Ask RetailMind", icon: "chat", group: "Work", roles: ALL },
  { id: "imports", label: "Inventory imports", icon: "upload", group: "Admin", roles: ["ROLE_ADMIN"] },
  { id: "stores", label: "Stores", icon: "store", group: "Admin", roles: ["ROLE_ADMIN"] },
  { id: "users", label: "Users", icon: "users", group: "Admin", roles: ["ROLE_ADMIN", "ROLE_STORE_MANAGER"] },
  { id: "audit", label: "Audit trail", icon: "list", group: "Admin", roles: ["ROLE_ADMIN", "ROLE_STORE_MANAGER", "ROLE_REVIEWER"] },
];

export default function App() {
  const [session, setSession] = useState<Session | null>(null);
  const [starting, setStarting] = useState(true);
  const [theme, toggleTheme] = useTheme();

  useEffect(() => {
    setSessionLostHandler(() => setSession(null));
    resume()
      .then(setSession)
      .finally(() => setStarting(false));
  }, []);

  if (starting) return <p className="muted login-wrap">Loading…</p>;
  if (!session) return <Login onLogin={setSession} />;
  const signOut = async () => {
    await logout();
    setSession(null);
  };
  if (session.mustChangePassword) {
    return (
      <div className="login-wrap">
        <main className="card login">
          <Brand />
          <div>
            <h1>Choose your password</h1>
            <p className="muted">Hello {session.username}. Someone else set your password, so choose one only you know before you continue.</p>
          </div>
          <PasswordForm session={session} onChanged={setSession} onCancel={signOut} cancelLabel="Sign out" />
        </main>
      </div>
    );
  }
  return (
    <WithStores key={session.username} onSignOut={signOut}>
      {(organization, reloadStores) => <Shell session={session} organization={organization} onStoresChanged={reloadStores} theme={theme} onToggleTheme={toggleTheme} onLogout={signOut} onSession={setSession} />}
    </WithStores>
  );
}

interface StoreRow {
  id: number;
  storeCode: string;
  name: string;
  organizationName: string;
}

/** Every screen names the store it shows, so the names are loaded first. */
function WithStores({ onSignOut, children }: { onSignOut: () => void; children: (organization: string | null, reload: () => void) => ReactNode }) {
  const { data, error, reload } = useLoad(async () => {
    const list = await api<StoreRow[]>("/api/stores").catch((e: unknown) => {
      if (e instanceof ApiError && e.status === 403) return []; // no store yet: the shell explains it
      throw e;
    });
    for (const known of [STORES, STORE_CODES]) Object.keys(known).forEach((id) => delete known[Number(id)]); // the previous person's
    list.forEach((store) => {
      STORES[store.id] = store.name;
      STORE_CODES[store.id] = store.storeCode;
    });
    return list;
  }, []);
  if (data) return children(data[0]?.organizationName ?? null, reload);
  return (
    <div className="login-wrap">
      {error ? (
        <main className="card login">
          <Brand />
          <ErrorBox text={error} />
          <div className="actions">
            <button className="btn btn-primary" type="button" onClick={reload}>
              Try again
            </button>
            <button className="btn btn-ghost" type="button" onClick={onSignOut}>
              Sign out
            </button>
          </div>
        </main>
      ) : (
        <Loading show />
      )}
    </div>
  );
}

function Brand() {
  return (
    <div className="brand">
      <span className="brand-mark" aria-hidden="true">
        <Icon name="box" size={16} />
      </span>
      RetailMind
    </div>
  );
}

function Login({ onLogin }: { onLogin: (session: Session) => void }) {
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [signingUp, setSigningUp] = useState(false);

  if (signingUp) {
    return (
      <div className="login-wrap">
        <main className="card login">
          <Brand />
          <div>
            <h1>Create your store</h1>
            <p className="muted">You become its admin. Other organizations cannot see your data. If your company already uses RetailMind, ask your admin for an account instead.</p>
          </div>
          <SignUpForm onSignedUp={onLogin} onCancel={() => setSigningUp(false)} />
        </main>
      </div>
    );
  }

  async function submit(event: FormEvent) {
    event.preventDefault();
    setBusy(true);
    setError(null);
    try {
      onLogin(await login(username, password));
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="login-wrap">
      <main className="card login">
        <Brand />
        <div>
          <h1>Sign in</h1>
          <p className="muted">Store operations: stock, reconciliation, pricing.</p>
        </div>
        <form onSubmit={submit}>
          <label>
            Username
            <input value={username} onChange={(e) => setUsername(e.target.value)} autoComplete="username" required autoFocus />
          </label>
          <label>
            Password
            <input type="password" value={password} onChange={(e) => setPassword(e.target.value)} autoComplete="current-password" required />
          </label>
          <ErrorBox text={error} />
          <button className="btn btn-primary" type="submit" disabled={busy}>
            {busy ? "Signing in…" : "Sign in"}
          </button>
        </form>
        <p className="muted">
          New here?{" "}
          <button className="btn-link" type="button" onClick={() => setSigningUp(true)}>
            Create your store
          </button>
        </p>
      </main>
    </div>
  );
}

function Shell({ session, organization, onStoresChanged, theme, onToggleTheme, onLogout, onSession }: { session: Session; organization: string | null; onStoresChanged: () => void; theme: "light" | "dark"; onToggleTheme: () => void; onLogout: () => void; onSession: (session: Session) => void }) {
  const screens = SCREENS.filter((screen) => screen.roles.includes(session.role));
  const groups = [...new Set(screens.map((s) => s.group))];
  const [screen, setScreen] = useState<ScreenId>("dashboard");
  const [passwordSaved, setPasswordSaved] = useState(false);
  const isAdmin = session.role === "ROLE_ADMIN";
  // Admin may look at any store of their organization. Everyone else is fixed to their own store by the API anyway.
  const [adminStore, setAdminStore] = useState<number>(session.storeId ?? Number(Object.keys(STORES)[0]));
  const storeId = isAdmin ? adminStore : session.storeId;

  return (
    <div className="layout">
      <a className="skip" href="#content">
        Skip to content
      </a>
      <aside className="sidebar">
        <Brand />
        <nav aria-label="Main">
          <ul>
            {groups.map((group) => (
              <li key={group} className="nav-group">
                <span className="nav-label">{group}</span>
                <ul>
                  {screens
                    .filter((s) => s.group === group)
                    .map((item) => (
                      <li key={item.id}>
                        <button type="button" className="nav-item" aria-current={screen === item.id ? "page" : undefined} onClick={() => setScreen(item.id)}>
                          <Icon name={item.icon} />
                          {item.label}
                        </button>
                      </li>
                    ))}
                </ul>
              </li>
            ))}
          </ul>
        </nav>
        <div className="account">
          <div>
            <div className="account-name">{session.username}</div>
            <div className="account-role">{ROLE_NAMES[session.role]}</div>
            {organization && <div className="account-role person">{organization}</div>}
            <button
              className="btn-link account-role"
              type="button"
              aria-current={screen === "password" ? "page" : undefined}
              onClick={() => {
                setPasswordSaved(false);
                setScreen("password");
              }}
            >
              Change password
            </button>
          </div>
          {isAdmin ? (
            <label>
              Store
              <select value={adminStore} onChange={(e) => setAdminStore(Number(e.target.value))}>
                {Object.entries(STORES).map(([id, name]) => (
                  <option key={id} value={id}>
                    {name}
                  </option>
                ))}
              </select>
            </label>
          ) : (
            <div className="account-role">Store: {session.storeId != null ? STORES[session.storeId] ?? session.storeId : "not assigned"}</div>
          )}
          <div className="account-row">
            <button className="btn btn-ghost btn-sm" type="button" onClick={onToggleTheme} aria-label={`Switch to ${theme === "dark" ? "light" : "dark"} theme`}>
              <Icon name={theme === "dark" ? "sun" : "moon"} size={14} />
              {theme === "dark" ? "Light" : "Dark"}
            </button>
            <button className="btn btn-ghost btn-sm" type="button" onClick={onLogout}>
              <Icon name="logout" size={14} />
              Sign out
            </button>
          </div>
        </div>
      </aside>
      <main id="content" tabIndex={-1}>
        {screen === "password" ? (
          <>
            <PageHead title="Change password" lede="You stay signed in here. Everywhere else you are signed in, you will have to sign in again." />
            {passwordSaved ? (
              <p className="success" role="status">
                <Icon name="check" />
                <span>Your password is changed.</span>
              </p>
            ) : (
              <Card title={session.username} className="narrow">
                <PasswordForm
                  session={session}
                  onChanged={(next) => {
                    onSession(next);
                    setPasswordSaved(true);
                  }}
                  onCancel={() => setScreen("dashboard")}
                  cancelLabel="Cancel"
                />
              </Card>
            )}
          </>
        ) : storeId == null ? (
          <div className="banner critical" role="alert">
            <Icon name="cross" />
            <div>Your account has no store yet. Ask an admin to assign one; until then there is nothing to show.</div>
          </div>
        ) : (
          <ScreenBoundary key={`${screen}-${storeId}`}>
            <Screen id={screen} session={session} storeId={storeId} onNavigate={setScreen} onStoresChanged={onStoresChanged} />
          </ScreenBoundary>
        )}
      </main>
    </div>
  );
}

function Screen({ id, session, storeId, onNavigate, onStoresChanged }: { id: ScreenId; session: Session; storeId: number; onNavigate: (id: ScreenId) => void; onStoresChanged: () => void }) {
  const canReconcile = SCREENS.find((s) => s.id === "reconciliation")!.roles.includes(session.role);
  switch (id) {
    case "dashboard":
      return <Dashboard storeId={storeId} showReconciliation={canReconcile} onOpenReconciliation={() => onNavigate("reconciliation")} />;
    case "products":
      return <Products storeId={storeId} canAdd={session.role === "ROLE_ADMIN"} />;
    case "reconciliation":
      return <Reconciliation storeId={storeId} />;
    case "fulfillment":
      return <Fulfillment storeId={storeId} />;
    case "proposals":
      return <Proposals storeId={storeId} session={session} />;
    case "chat":
      return <Chat storeId={storeId} />;
    case "imports":
      return <Imports storeId={storeId} />;
    case "stores":
      return <Stores onAdded={onStoresChanged} />;
    case "users":
      return <Users session={session} />;
    case "audit":
      return <Audit />;
    case "password":
      return null; // shown by Shell: it must also work for an account without a store
  }
}
