import { ChangeEvent, FormEvent, useEffect, useRef, useState } from "react";
import { api, ApiError, Session } from "./api";
import { byDay, DayFile, FileType, ORDER_COLUMNS, parseFileName, parseOrders, parseReturns, parseRows, RETURN_COLUMNS, STORE_CODES, templateCsv } from "./stockFile";
import { Card, count, ErrorBox, Icon, Loading, message, PageHead, Status, STORES, today, useLoad, when } from "./ui";

interface Proposal {
  id: number | null;
  storeId: number | null;
  proposalType: string;
  targetSku: string;
  status: string;
  creatorType: string;
  createdBy: string | null;
  rationale: string;
  proposedValues: string;
  reviewerUsername: string | null;
  reviewComment: string | null;
  basePrice: number | null;
  createdAt: string | null;
  decidedAt: string | null;
  appliedAt: string | null;
  expiresAt: string | null;
}

function describeChange(values: string, basePrice: number | null): string {
  try {
    const parsed = JSON.parse(values) as { newPrice?: number; discountPercent?: number; mechanic?: string; startDate?: string; endDate?: string };
    if (parsed.mechanic) return `${dealLabel(parsed)}, ${parsed.startDate} to ${parsed.endDate}`;
    if (parsed.newPrice != null) return `New price ${parsed.newPrice}${basePrice != null ? ` (was ${basePrice})` : ""}`;
    if (parsed.discountPercent != null) return `${parsed.discountPercent}% off${basePrice != null ? ` ${basePrice}` : ""}`;
  } catch {
    // shown raw below
  }
  return values;
}

export function Proposals({ storeId, session }: { storeId: number; session: Session }) {
  const role = session.role;
  const canCreate = role === "ROLE_ADMIN" || role === "ROLE_STORE_MANAGER" || role === "ROLE_REVIEWER";
  const canReview = role === "ROLE_ADMIN" || role === "ROLE_REVIEWER";
  const canApply = role === "ROLE_ADMIN";

  const list = useLoad(() => api<Proposal[]>("/api/proposals"), []);
  const suggestions = useLoad(() => api<Proposal[]>("/api/proposals/suggestions", { query: { storeId } }), [storeId]);
  const [notice, setNotice] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const [draft, setDraft] = useState<{ sku: string; discount: string } | null>(null);
  const [applied, setApplied] = useState(0);

  async function act(label: string, run: () => Promise<unknown>) {
    setNotice(null);
    setActionError(null);
    try {
      await run();
      setNotice(label);
      list.reload();
    } catch (e) {
      setActionError(message(e));
    }
  }

  const visible = (list.data ?? []).filter((p) => role !== "ROLE_ADMIN" || p.storeId === storeId);

  return (
    <>
      <PageHead
        eyebrow={STORES[storeId] ?? `Store ${storeId}`}
        title="Pricing proposals"
        lede="A price changes only when a store manager proposes it, a reviewer approves it, and an admin applies it. Nobody can approve their own proposal."
        actions={
          <button className="btn btn-ghost" type="button" onClick={list.reload}>
            Refresh
          </button>
        }
      />
      {notice && (
        <p className="success" role="status">
          <Icon name="check" />
          <span>{notice}</span>
        </p>
      )}
      <ErrorBox text={actionError} />

      {canCreate && (
        <NewProposal
          storeId={storeId}
          draft={draft}
          onCreated={() => {
            setDraft(null);
            setNotice("Proposal created. It now waits for a reviewer.");
            setActionError(null);
            list.reload();
          }}
        />
      )}

      <RunningPromotions storeId={storeId} refresh={applied} />

      <Card title="Suggested discounts" sub="Low-stock products in this store">
        <Loading show={suggestions.loading} />
        <ErrorBox text={suggestions.error} />
        {suggestions.data && suggestions.data.length === 0 && <p className="sub">No low-stock products to suggest a discount for.</p>}
        {suggestions.data && suggestions.data.length > 0 && (
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>SKU</th>
                  <th>Why</th>
                  <th>Suggestion</th>
                  {canCreate && (
                    <th>
                      <span className="sr-only">Actions</span>
                    </th>
                  )}
                </tr>
              </thead>
              <tbody>
                {suggestions.data.map((s) => (
                  <tr key={s.targetSku}>
                    <td>{s.targetSku}</td>
                    <td>{s.rationale}</td>
                    <td>{describeChange(s.proposedValues, null)}</td>
                    {canCreate && (
                      <td>
                        <button
                          className="btn btn-ghost btn-sm"
                          type="button"
                          onClick={() => {
                            const parsed = JSON.parse(s.proposedValues) as { discountPercent?: number };
                            setDraft({ sku: s.targetSku, discount: String(parsed.discountPercent ?? 10) });
                          }}
                        >
                          Use as draft
                        </button>
                      </td>
                    )}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Card>

      <Card title="All proposals">
        <Loading show={list.loading} />
        <ErrorBox text={list.error} />
        {list.data && visible.length === 0 && <p className="sub">No proposals yet.</p>}
        {visible.length > 0 && (
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>#</th>
                  <th>SKU</th>
                  <th>Change</th>
                  <th>Status</th>
                  <th>By</th>
                  <th>Reviewed by</th>
                  <th>Expires</th>
                  <th>
                    <span className="sr-only">Actions</span>
                  </th>
                </tr>
              </thead>
              <tbody>
                {visible.map((p) => (
                  <tr key={p.id}>
                    <td>{p.id}</td>
                    <td>{p.targetSku}</td>
                    <td>
                      {describeChange(p.proposedValues, p.basePrice)}
                      <div className="sub">{p.rationale}</div>
                    </td>
                    <td>
                      <Status value={p.status} />
                    </td>
                    <td>{p.createdBy ?? p.creatorType}</td>
                    <td>
                      {p.reviewerUsername ?? "–"}
                      {p.reviewComment && <div className="sub">{p.reviewComment}</div>}
                    </td>
                    <td>{when(p.expiresAt)}</td>
                    <td>
                      <div className="actions">
                        {canReview && p.status === "PENDING_REVIEW" && p.createdBy !== session.username && (
                          <>
                            <button className="btn btn-primary" type="button" onClick={() => act(`Proposal ${p.id} approved.`, () => review(p.id!, "APPROVE"))}>
                              Approve
                            </button>
                            <button className="btn btn-danger btn-sm" type="button" onClick={() => act(`Proposal ${p.id} rejected.`, () => review(p.id!, "REJECT"))}>
                              Reject
                            </button>
                          </>
                        )}
                        {canApply && p.status === "APPROVED" && (
                          <button
                            className="btn btn-primary"
                            type="button"
                            onClick={() => {
                              const promo = p.proposalType === "PROMOTION";
                              const question = promo
                                ? `Apply proposal ${p.id}? The deal starts running for ${p.targetSku} in this store on its start date. The shelf price stays the same.`
                                : `Apply proposal ${p.id}? This changes the live price of ${p.targetSku} in every store.`;
                              if (window.confirm(question)) {
                                act(promo ? `Proposal ${p.id} applied. The promotion is on.` : `Proposal ${p.id} applied. The price of ${p.targetSku} is changed.`, () =>
                                  api(`/api/proposals/${p.id}/apply`, { method: "POST" }).then(() => setApplied((n) => n + 1)),
                                );
                              }
                            }}
                          >
                            Apply
                          </button>
                        )}
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Card>
    </>
  );
}

function review(id: number, decision: "APPROVE" | "REJECT") {
  const comment = window.prompt(decision === "APPROVE" ? "Comment (optional)" : "Why is it rejected? (optional)") ?? "";
  return api(`/api/proposals/${id}/review`, { method: "POST", body: { decision, reviewComment: comment } });
}

type ChangeKind = "price" | "discount" | "promotion";
type Mechanic = "BUY_X_GET_Y_FREE" | "MULTIBUY_PRICE" | "BUY_X_GET_Y_PERCENT_OFF" | "AMOUNT_OFF";

interface DealTerms {
  mechanic: Mechanic;
  buyQty: string;
  getQty: string;
  dealPrice: string;
  percentOff: string;
  amountOff: string;
}

const MECHANICS: { value: Mechanic; label: string }[] = [
  { value: "BUY_X_GET_Y_FREE", label: "Buy X get Y free" },
  { value: "MULTIBUY_PRICE", label: "X for a set price" },
  { value: "BUY_X_GET_Y_PERCENT_OFF", label: "Buy X get Y at % off" },
  { value: "AMOUNT_OFF", label: "Amount off each" },
];

// The deals shoppers know by name, one click each.
const PRESETS: { name: string; terms: Partial<DealTerms> }[] = [
  { name: "Buy 1 get 1 free", terms: { mechanic: "BUY_X_GET_Y_FREE", buyQty: "1", getQty: "1" } },
  { name: "3 for 2", terms: { mechanic: "BUY_X_GET_Y_FREE", buyQty: "2", getQty: "1" } },
  { name: "Buy 3 get 2 free", terms: { mechanic: "BUY_X_GET_Y_FREE", buyQty: "3", getQty: "2" } },
  { name: "2 for a set price", terms: { mechanic: "MULTIBUY_PRICE", buyQty: "2", dealPrice: "" } },
  { name: "Second one half price", terms: { mechanic: "BUY_X_GET_Y_PERCENT_OFF", buyQty: "1", getQty: "1", percentOff: "50" } },
];

const START_TERMS: DealTerms = { mechanic: "BUY_X_GET_Y_FREE", buyQty: "1", getQty: "1", dealPrice: "", percentOff: "50", amountOff: "" };

/** Same wording as the server's PromotionDeal.label(). */
export function dealLabel(t: { mechanic?: string; buyQty?: number | string; getQty?: number | string; dealPrice?: number | string; percentOff?: number | string; amountOff?: number | string }): string {
  switch (t.mechanic) {
    case "BUY_X_GET_Y_FREE":
      return Number(t.getQty) === 1 && Number(t.buyQty) >= 2 ? `${Number(t.buyQty) + 1} for ${t.buyQty}` : `Buy ${t.buyQty || "?"} get ${t.getQty || "?"} free`;
    case "MULTIBUY_PRICE":
      return `${t.buyQty || "?"} for ${t.dealPrice || "?"}`;
    case "BUY_X_GET_Y_PERCENT_OFF":
      return `Buy ${t.buyQty || "?"} get ${t.getQty || "?"}${Number(t.percentOff) === 50 ? " half price" : ` at ${t.percentOff || "?"}% off`}`;
    case "AMOUNT_OFF":
      return `${t.amountOff || "?"} off`;
    default:
      return "Promotion";
  }
}

function plusDays(days: number): string {
  const d = new Date();
  d.setDate(d.getDate() + days);
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}

function NewProposal({ storeId, draft, onCreated }: { storeId: number; draft: { sku: string; discount: string } | null; onCreated: () => void }) {
  const [sku, setSku] = useState("");
  const [kind, setKind] = useState<ChangeKind>("discount");
  const [amount, setAmount] = useState("10");
  const [type, setType] = useState("DISCOUNT");
  const [deal, setDeal] = useState<DealTerms>(START_TERMS);
  const [startDate, setStartDate] = useState(today());
  const [endDate, setEndDate] = useState(plusDays(13));
  const [rationale, setRationale] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    if (draft) {
      setSku(draft.sku);
      setKind("discount");
      setAmount(draft.discount);
      setType("DISCOUNT");
    }
  }, [draft]);

  const setTerm = (field: keyof DealTerms, value: string) => setDeal((current) => ({ ...current, [field]: value }));

  function proposedValues(): string {
    if (kind === "price") return JSON.stringify({ newPrice: Number(amount) });
    if (kind === "discount") return JSON.stringify({ discountPercent: Number(amount) });
    const terms: Record<string, unknown> = { mechanic: deal.mechanic, startDate, endDate };
    if (deal.mechanic !== "AMOUNT_OFF") terms.buyQty = Number(deal.buyQty);
    if (deal.mechanic === "BUY_X_GET_Y_FREE" || deal.mechanic === "BUY_X_GET_Y_PERCENT_OFF") terms.getQty = Number(deal.getQty);
    if (deal.mechanic === "MULTIBUY_PRICE") terms.dealPrice = Number(deal.dealPrice);
    if (deal.mechanic === "BUY_X_GET_Y_PERCENT_OFF") terms.percentOff = Number(deal.percentOff);
    if (deal.mechanic === "AMOUNT_OFF") terms.amountOff = Number(deal.amountOff);
    return JSON.stringify(terms);
  }

  async function submit(event: FormEvent) {
    event.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await api("/api/proposals", {
        method: "POST",
        body: {
          proposalType: kind === "price" ? "PRICE_CHANGE" : kind === "promotion" ? "PROMOTION" : type,
          targetSku: sku.trim(),
          storeId,
          rationale: rationale.trim() || undefined,
          proposedValues: proposedValues(),
        },
      });
      setSku("");
      setRationale("");
      onCreated();
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }

  const qtyInput = (field: "buyQty" | "getQty", label: string, min: number) => (
    <label>
      {label}
      <input type="number" min={min} max={20} step={1} value={deal[field]} onChange={(e) => setTerm(field, e.target.value)} required style={{ width: 90 }} />
    </label>
  );

  return (
    <Card title="New proposal">
      <form onSubmit={submit}>
        <div className="row">
          <label>
            SKU
            <input value={sku} onChange={(e) => setSku(e.target.value)} placeholder="UCI-22197" required maxLength={255} />
          </label>
          <label>
            Change
            <select
              value={kind}
              onChange={(e) => {
                const next = e.target.value as ChangeKind;
                setKind(next);
                setAmount(next === "price" ? "" : "10"); // a percent is not a price: start the amount over
                if (next === "discount" && type === "PROMOTION") setType("DISCOUNT");
              }}
            >
              <option value="discount">Percent off</option>
              <option value="price">New price</option>
              <option value="promotion">Promotion deal</option>
            </select>
          </label>
          {/* A new price is simply a price change and a deal is a promotion; only a percent off has a choice of type. */}
          {kind === "discount" ? (
            <label>
              Type
              <select value={type} onChange={(e) => setType(e.target.value)}>
                <option value="DISCOUNT">Discount</option>
                <option value="CLEARANCE">Clearance</option>
              </select>
            </label>
          ) : (
            <label>
              Type
              <input value={kind === "price" ? "Price change" : "Promotion"} readOnly aria-readonly="true" />
            </label>
          )}
          {kind !== "promotion" && (
            <label>
              {kind === "discount" ? "Percent off" : "New price"}
              <input
                type="number"
                value={amount}
                onChange={(e) => setAmount(e.target.value)}
                min={0.01}
                max={kind === "discount" ? 99.99 : 99999999.99}
                step="0.01"
                required
              />
            </label>
          )}
        </div>

        {kind === "promotion" && (
          <fieldset className="deal">
            <legend>Deal</legend>
            <div className="suggestions" role="group" aria-label="Common deals">
              {PRESETS.map((preset) => (
                <button key={preset.name} type="button" className="chip" onClick={() => setDeal({ ...START_TERMS, ...deal, ...preset.terms })}>
                  {preset.name}
                </button>
              ))}
            </div>
            <div className="row">
              <label>
                Kind of deal
                <select value={deal.mechanic} onChange={(e) => setTerm("mechanic", e.target.value)}>
                  {MECHANICS.map((m) => (
                    <option key={m.value} value={m.value}>
                      {m.label}
                    </option>
                  ))}
                </select>
              </label>
              {deal.mechanic !== "AMOUNT_OFF" && qtyInput("buyQty", deal.mechanic === "MULTIBUY_PRICE" ? "How many" : "Buy", deal.mechanic === "MULTIBUY_PRICE" ? 2 : 1)}
              {(deal.mechanic === "BUY_X_GET_Y_FREE" || deal.mechanic === "BUY_X_GET_Y_PERCENT_OFF") && qtyInput("getQty", "Get", 1)}
              {deal.mechanic === "MULTIBUY_PRICE" && (
                <label>
                  For (total)
                  <input type="number" min={0.01} step="0.01" value={deal.dealPrice} onChange={(e) => setTerm("dealPrice", e.target.value)} required style={{ width: 110 }} />
                </label>
              )}
              {deal.mechanic === "BUY_X_GET_Y_PERCENT_OFF" && (
                <label>
                  % off those
                  <input type="number" min={1} max={99} step="1" value={deal.percentOff} onChange={(e) => setTerm("percentOff", e.target.value)} required style={{ width: 90 }} />
                </label>
              )}
              {deal.mechanic === "AMOUNT_OFF" && (
                <label>
                  Amount off each
                  <input type="number" min={0.01} step="0.01" value={deal.amountOff} onChange={(e) => setTerm("amountOff", e.target.value)} required style={{ width: 110 }} />
                </label>
              )}
              <label>
                From
                <input type="date" value={startDate} min={today()} onChange={(e) => setStartDate(e.target.value)} required />
              </label>
              <label>
                To
                <input type="date" value={endDate} min={startDate} onChange={(e) => setEndDate(e.target.value)} required />
              </label>
            </div>
            <p className="sub" aria-live="polite">
              Shoppers will see: <strong>{dealLabel(deal)}</strong>. The shelf price does not change; the server checks the deal is a real saving and allows one promotion per product at a time.
            </p>
          </fieldset>
        )}

        <label>
          Why
          <textarea value={rationale} onChange={(e) => setRationale(e.target.value)} maxLength={4000} placeholder="Reason for the change" />
        </label>
        <ErrorBox text={error} />
        <div className="actions">
          <button className="btn btn-primary" type="submit" disabled={busy}>
            {busy ? "Creating…" : "Create proposal"}
          </button>
        </div>
      </form>
    </Card>
  );
}

interface RunningPromotion {
  id: number;
  sku: string | null;
  name: string | null;
  label: string;
  startDate: string;
  endDate: string;
  status: "ACTIVE" | "UPCOMING" | "ENDED";
  shelfPrice?: number;
  effectiveUnitPrice?: number;
  savingPercent?: number;
}

/** Deals running in this store, coming up, or ended in the last 30 days. */
function RunningPromotions({ storeId, refresh }: { storeId: number; refresh: number }) {
  const { data, error, loading } = useLoad(() => api<RunningPromotion[]>("/api/promotions", { query: { storeId } }), [storeId, refresh]);
  return (
    <Card title="Promotions in this store" sub="Running, coming up, or ended in the last 30 days">
      <Loading show={loading && !data} />
      <ErrorBox text={error} />
      {data && data.length === 0 && <p className="empty">No promotions. Approved and applied promotion proposals show up here.</p>}
      {data && data.length > 0 && (
        <div className="table-wrap">
          <table>
            <thead>
              <tr>
                <th>Product</th>
                <th>Deal</th>
                <th className="num">Shelf price</th>
                <th className="num">Per unit with deal</th>
                <th>Dates</th>
                <th>Status</th>
              </tr>
            </thead>
            <tbody>
              {data.map((p) => (
                <tr key={p.id}>
                  <td>
                    {p.name ?? "–"}
                    <div className="code">{p.sku}</div>
                  </td>
                  <td>
                    <strong>{p.label}</strong>
                  </td>
                  <td className="num">{p.shelfPrice != null ? Number(p.shelfPrice).toFixed(2) : "–"}</td>
                  <td className="num">
                    {p.effectiveUnitPrice != null ? Number(p.effectiveUnitPrice).toFixed(2) : "–"}
                    {p.savingPercent != null && <div className="sub">{p.savingPercent}% saving</div>}
                  </td>
                  <td className="sub">
                    {p.startDate} to {p.endDate}
                  </td>
                  <td>
                    <Status value={p.status === "ACTIVE" ? "RUNNING" : p.status} />
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </Card>
  );
}

interface ChatAnswer {
  engine: string;
  answer: string;
  toolCalls: { toolName: string; args: Record<string, string> }[];
}

interface ChatLine {
  from: "me" | "bot";
  text: string;
  meta?: string;
}

export function Chat({ storeId }: { storeId: number }) {
  const [lines, setLines] = useState<ChatLine[]>([]);
  const [text, setText] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const end = useRef<HTMLDivElement>(null);

  useEffect(() => {
    end.current?.scrollIntoView({ block: "end" });
  }, [lines]);

  async function send(event: FormEvent) {
    event.preventDefault();
    const question = text.trim();
    if (!question) return;
    setText("");
    setError(null);
    setLines((current) => [...current, { from: "me", text: question }]);
    setBusy(true);
    try {
      const reply = await api<ChatAnswer>("/api/chat", { method: "POST", body: { message: question, storeId } });
      const tools = reply.toolCalls.map((call) => call.toolName).join(", ");
      setLines((current) => [
        ...current,
        { from: "bot", text: reply.answer, meta: `${reply.engine === "claude" ? "Claude" : "Keyword routing"}${tools ? ` · used ${tools}` : ""}` },
      ]);
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <>
      <PageHead
        eyebrow={STORES[storeId] ?? `Store ${storeId}`}
        title="Ask RetailMind"
        lede="Read-only questions about this store. It can look things up but never changes stock, prices or orders."
      />
      <Card title="Conversation">
        <div className="chat-log" aria-live="polite">
          {lines.length === 0 && (
            <div className="suggestions">
              {["Which products are running low?", "Give me the dashboard summary", "Show reconciliation", "Any fulfillment issues?"].map((q) => (
                <button key={q} type="button" className="chip" onClick={() => setText(q)}>
                  {q}
                </button>
              ))}
            </div>
          )}
          {lines.map((line, index) => (
            <div key={index} className={`bubble ${line.from}`}>
              <span className="sr-only">{line.from === "me" ? "You:" : "RetailMind:"}</span>
              {line.text}
              {line.meta && <span className="meta">{line.meta}</span>}
            </div>
          ))}
          {busy && <p className="sub">Thinking…</p>}
          <div ref={end} />
        </div>
        <ErrorBox text={error} />
        <form className="row" onSubmit={send}>
          <label style={{ flex: 1 }}>
            Your question
            <input value={text} onChange={(e) => setText(e.target.value)} maxLength={2000} disabled={busy} required />
          </label>
          <button className="btn btn-primary" type="submit" disabled={busy}>
            Send
          </button>
        </form>
      </Card>
    </>
  );
}

interface ImportRecord {
  id: number;
  storeId: number;
  storeCode: string;
  fileName: string;
  snapshotType: string;
  status: string;
  rowCount: number;
  asOf: string;
  receivedAt: string;
}

interface ImportResult {
  rowCount: number;
  unknownSkuCount: number;
  missingSkuCount: number;
  checksum: string;
  audMismatchCount?: number; // stock files only
  audMismatchSkus?: string[]; // the first five
  created?: number; // order and return files only
  updated?: number;
}

const STOCK = { path: "/api/admin/inventory-imports/synthetic", parse: parseRows as (text: string) => object[], maxRows: 50_000 };
const FILE_KINDS: Record<FileType, typeof STOCK & { label: string }> = {
  SOD: { ...STOCK, label: "Stock, start of day" },
  ORDERS: { path: "/api/admin/order-imports", parse: parseOrders, maxRows: 10_000, label: "Orders" },
  RETURNS: { path: "/api/admin/return-imports", parse: parseReturns, maxRows: 10_000, label: "Returns" },
  EOD: { ...STOCK, label: "Stock, end of day" },
};

const sendFile = (fileName: string, file: DayFile, rows: object[]) =>
  api<ImportResult>(FILE_KINDS[file.snapshotType].path, { method: "POST", body: { ...file, fileName, rows } });

interface PickedFile {
  name: string;
  file?: DayFile;
  rows?: object[];
  status: "READY" | "IMPORTING" | "IMPORTED" | "DUPLICATE" | "FAILED";
  note?: string;
}

const MAX_FILE_BYTES = 5_000_000;

const audWarning = (r: ImportResult) =>
  r.audMismatchCount
    ? `Check aud: it is not bal + rac for ${count(r.audMismatchCount)} ${r.audMismatchCount === 1 ? "product" : "products"} (${r.audMismatchSkus!.join(", ")}${r.audMismatchCount > r.audMismatchSkus!.length ? ", …" : ""})`
    : "";

/** Upload one CSV per store, day and kind; any number at once. Each file succeeds or fails on its own. */
function UploadDays({ storeId, skus, coverage, onImported }: { storeId: number; skus: string[] | null; coverage: string; onImported: () => void }) {
  const [files, setFiles] = useState<PickedFile[]>([]);
  const [busy, setBusy] = useState(false);
  const ready = files.filter((f) => f.status === "READY").length;
  const done = files.length > 0 && ready === 0 && !busy;
  const imported = files.filter((f) => f.status === "IMPORTED").length;

  async function pick(event: ChangeEvent<HTMLInputElement>) {
    const input = event.target;
    const picked = await Promise.all(
      [...(input.files ?? [])].map(async (f): Promise<PickedFile> => {
        try {
          const file = parseFileName(f.name);
          if (f.size > MAX_FILE_BYTES) throw new Error("The file is larger than 5 MB.");
          const kind = FILE_KINDS[file.snapshotType];
          const rows = kind.parse(await f.text());
          if (rows.length > kind.maxRows) throw new Error(`The file has ${count(rows.length)} rows. The most is ${count(kind.maxRows)}.`);
          return { name: f.name, file, rows, status: "READY" };
        } catch (e) {
          return { name: f.name, status: "FAILED", note: message(e) };
        }
      }),
    );
    // Oldest day first; files that cannot be read go last.
    picked.sort((a, b) => (a.file && b.file ? byDay(a.file, b.file) : Number(!a.file) - Number(!b.file)));
    setFiles(picked);
    input.value = ""; // so the same file can be picked again after correcting it
  }

  async function importAll() {
    setBusy(true);
    const update = (index: number, change: Partial<PickedFile>) => setFiles((all) => all.map((f, i) => (i === index ? { ...f, ...change } : f)));
    // One at a time: keeps day order and stays under the API's rate limit.
    for (const [index, f] of files.entries()) {
      if (f.status !== "READY") continue;
      update(index, { status: "IMPORTING" });
      try {
        const r = await sendFile(f.name, f.file!, f.rows!);
        const notes = [r.created && `${count(r.created)} new`, r.updated && `${count(r.updated)} updated`, r.missingSkuCount && `${count(r.missingSkuCount)} products not in the file, set to zero`, r.unknownSkuCount && `${count(r.unknownSkuCount)} unknown SKUs skipped`, audWarning(r)];
        update(index, { status: "IMPORTED", note: notes.filter(Boolean).join("; ") });
      } catch (e) {
        // 409 also means "this would change a recorded order", which is a failure the user must see.
        const repeat = e instanceof ApiError && e.status === 409 && e.message.includes("already imported");
        update(index, { status: repeat ? "DUPLICATE" : "FAILED", note: message(e) });
      }
    }
    setBusy(false);
    onImported();
  }

  function downloadTemplate(type: FileType) {
    const text = type === "ORDERS" ? `${ORDER_COLUMNS.join(",")}\r\n` : type === "RETURNS" ? `${RETURN_COLUMNS.join(",")}\r\n` : templateCsv(skus!);
    const url = URL.createObjectURL(new Blob([text], { type: "text/csv" }));
    const link = document.createElement("a");
    link.href = url;
    link.download = `${STORE_CODES[storeId]}_${today().replace(/-/g, "")}_${type}.csv`;
    link.click();
    URL.revokeObjectURL(url);
  }

  return (
    <Card
      title="Upload daily files"
      sub="Stock, orders and returns: one CSV for each store, day and kind. Pick as many as you like."
    >
      <label>
        CSV files
        <input type="file" accept=".csv,text/csv" multiple disabled={busy} onChange={pick} aria-describedby="upload-help" />
      </label>
      <p id="upload-help" className="sub">
        Name each file store_date_kind, for example <span className="code">{STORE_CODES[storeId] ?? "MAIN"}_20261212_ORDERS.csv</span>. Stores: {Object.values(STORE_CODES).join(", ")}. Kinds: SOD (stock at
        start of day), EOD (stock at end of day), ORDERS, RETURNS.
      </p>
      <div className="actions">
        <button className="btn btn-ghost btn-sm" type="button" disabled={!skus?.length} onClick={() => downloadTemplate("SOD")}>
          Stock template
        </button>
        <button className="btn btn-ghost btn-sm" type="button" onClick={() => downloadTemplate("ORDERS")}>
          Orders template
        </button>
        <button className="btn btn-ghost btn-sm" type="button" onClick={() => downloadTemplate("RETURNS")}>
          Returns template
        </button>
      </div>
      <details>
        <summary>What goes in each file</summary>
        <ul className="sub">
          <li>
            <b>Stock:</b> one line for each product. {coverage}
            <ul>
              <li>
                <span className="code">bal</span>: good stock the store can sell.
              </li>
              <li>
                <span className="code">rac</span>: returns received, waiting to go back to stock or to the vendor.
              </li>
              <li>
                <span className="code">aud</span>: everything in the store, so bal + rac.
              </li>
              <li>
                <span className="code">held</span>: the part of bal that is in customers&apos; checkouts.
              </li>
              <li>Example: bal 120, rac 4, aud 124, held 2. Available to sell: 120 − 2 = 118.</li>
            </ul>
          </li>
          <li>
            <b>Orders:</b> every order line that was placed or changed that day. Fill a time only once that step has happened, like 2026-12-12 09:10. cancel_reason is CUSTOMER or
            NOT_FOUND.
          </li>
          <li>
            <b>Returns:</b> every return received, moved or sent that day. return_code is 03 (good, can go back to stock) or 09 (bad, goes to the vendor).
          </li>
          <li>To move an order or return forward, send the same line again in a later day&apos;s file with the new step filled in. What is already recorded cannot be changed.</li>
          <li>One bad line refuses the whole orders or returns file, so a sale is never skipped silently.</li>
        </ul>
      </details>
      {files.length > 0 && (
        <div className="table-wrap">
          <table>
            <thead>
              <tr>
                <th>File</th>
                <th>Result</th>
                <th>Store</th>
                <th>Day</th>
                <th>Kind</th>
                <th className="num">Rows</th>
              </tr>
            </thead>
            <tbody>
              {files.map((f, index) => (
                <tr key={index}>
                  <td className="code">{f.name}</td>
                  <td>
                    <Status value={f.status} />
                    {f.note && <div className="sub">{f.note}</div>}
                  </td>
                  <td>{f.file ? STORES[f.file.storeId] : "–"}</td>
                  <td style={{ whiteSpace: "nowrap" }}>{f.file?.asOf ?? "–"}</td>
                  <td>{f.file ? FILE_KINDS[f.file.snapshotType].label : "–"}</td>
                  <td className="num">{f.rows ? count(f.rows.length) : "–"}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <p className="sub" role="status">
        {busy ? "Importing…" : done ? `${imported} of ${files.length} files imported.` : files.length > 0 ? `${ready} of ${files.length} files ready to import.` : ""}
      </p>
      <div className="actions">
        <button className="btn btn-primary" type="button" disabled={busy || ready === 0} onClick={importAll}>
          {busy ? "Importing…" : ready > 0 ? `Import ${ready} ${ready === 1 ? "file" : "files"}` : "Import"}
        </button>
      </div>
    </Card>
  );
}

export function Imports({ storeId }: { storeId: number }) {
  const history = useLoad(() => api<ImportRecord[]>("/api/admin/inventory-imports"), []);
  const [type, setType] = useState<"SOD" | "EOD">("SOD");
  const [asOf, setAsOf] = useState(today());
  const [csv, setCsv] = useState("");
  const catalogue = useLoad(() => api<{ sku: string }[]>("/api/products"), []);
  const needed = catalogue.data ? Math.max(1, Math.ceil(catalogue.data.length * 0.5)) : null;
  const coverage =
    needed != null
      ? `A file must cover at least ${count(needed)} of the ${count(catalogue.data!.length)} products (half). Products left out are recorded as zero stock.`
      : "A file must cover at least half of all products. Products left out are recorded as zero stock.";
  const [error, setError] = useState<string | null>(null);
  const [result, setResult] = useState<ImportResult | null>(null);
  const [busy, setBusy] = useState(false);
  const fileName = `${STORE_CODES[storeId] ?? "STORE"}_${asOf.replace(/-/g, "")}_${type}.csv`;

  async function submit(event: FormEvent) {
    event.preventDefault();
    setError(null);
    setResult(null);
    setBusy(true);
    try {
      setResult(await sendFile(fileName, { storeId, asOf, snapshotType: type }, parseRows(csv)));
      history.reload();
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <>
      <PageHead eyebrow={STORES[storeId] ?? `Store ${storeId}`} title="Inventory imports" lede="Load each day's stock, orders and returns." />
      <UploadDays storeId={storeId} skus={catalogue.data?.map((p) => p.sku) ?? null} coverage={coverage} onImported={history.reload} />
      <Card title="Or paste one stock snapshot" sub={`For ${STORES[storeId] ?? `store ${storeId}`}`}>
        <form onSubmit={submit}>
          <div className="row">
            <label>
              Snapshot
              <select value={type} onChange={(e) => setType(e.target.value as "SOD" | "EOD")}>
                <option value="SOD">Start of day (SOD)</option>
                <option value="EOD">End of day (EOD)</option>
              </select>
            </label>
            <label>
              Business date
              <input type="date" value={asOf} max={today()} onChange={(e) => setAsOf(e.target.value)} required />
            </label>
            <label>
              File name
              <input value={fileName} readOnly aria-describedby="file-name-help" />
            </label>
          </div>
          <p id="file-name-help" className="sub">
            The file name is built from the store, date and type, as the API requires.
          </p>
          <label>
            Rows (CSV: sku,bal,aud,rac,held)
            <textarea
              value={csv}
              onChange={(e) => setCsv(e.target.value)}
              required
              aria-describedby="coverage-help"
              placeholder={"sku,bal,aud,rac,held\nUCI-22197,120,124,4,2\n…"}
            />
          </label>
          <p id="coverage-help" className="sub">
            {coverage}
          </p>
          <ErrorBox text={error} />
          {result && (
            <p className="success" role="status">
              <Icon name="check" />
              Imported {result.rowCount} rows. Unknown SKUs: {result.unknownSkuCount}. Products not in the file, set to zero: {result.missingSkuCount}. {audWarning(result)}
            </p>
          )}
          <div className="actions">
            <button className="btn btn-primary" type="submit" disabled={busy}>
              {busy ? "Importing…" : "Import"}
            </button>
          </div>
        </form>
      </Card>
      <Card title="Recent imports">
        <Loading show={history.loading} />
        <ErrorBox text={history.error} />
        {history.data && history.data.length === 0 && <p className="sub">No imports yet.</p>}
        {history.data && history.data.length > 0 && (
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>File</th>
                  <th>Store</th>
                  <th>Type</th>
                  <th>Date</th>
                  <th className="num">Rows</th>
                  <th>Status</th>
                  <th>Received</th>
                </tr>
              </thead>
              <tbody>
                {history.data.map((record) => (
                  <tr key={record.id}>
                    <td>{record.fileName}</td>
                    <td>{record.storeCode}</td>
                    <td>{record.snapshotType}</td>
                    <td>{record.asOf}</td>
                    <td className="num">{record.rowCount}</td>
                    <td>
                      <Status value={record.status} />
                    </td>
                    <td>{when(record.receivedAt)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Card>
    </>
  );
}

interface AuditEvent {
  id: number;
  actionType: string;
  entityType: string;
  entityId: number | null;
  storeId: number | null;
  actorUsername: string;
  details: string;
  occurredAt: string;
}

export function Audit() {
  const { data, error, loading, reload } = useLoad(() => api<AuditEvent[]>("/api/audit/events"), []);
  return (
    <>
      <PageHead
        title="Audit trail"
        lede="Newest 200 events you are allowed to see. Entries cannot be changed or deleted."
        actions={
          <button className="btn btn-ghost" type="button" onClick={reload}>
            Refresh
          </button>
        }
      />
      <Loading show={loading} />
      <ErrorBox text={error} />
      {data && (
        <Card title={`${count(data.length)} events`}>
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>When</th>
                  <th>Action</th>
                  <th>What</th>
                  <th>Store</th>
                  <th>Who</th>
                  <th>Details</th>
                </tr>
              </thead>
              <tbody>
                {data.map((event) => (
                  <tr key={event.id}>
                    <td>{when(event.occurredAt)}</td>
                    <td>{event.actionType}</td>
                    <td>
                      {event.entityType}
                      {event.entityId != null && ` #${event.entityId}`}
                    </td>
                    <td>{event.storeId ?? "–"}</td>
                    <td>{event.actorUsername}</td>
                    <td>{event.details}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </Card>
      )}
    </>
  );
}
