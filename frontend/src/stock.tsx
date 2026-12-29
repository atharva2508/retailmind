import { FormEvent, Fragment, ReactNode, useEffect, useMemo, useRef, useState } from "react";
import { api } from "./api";
import { ReconciliationTrend, SegmentedBar } from "./charts";
import { Banner, Card, count, day, daysAgo, ErrorBox, full, Loading, message, money, PageHead, Status, STORES, Tile, today, useLoad, when } from "./ui";

interface LowStockItem {
  productId: number;
  sku: string;
  name: string;
  available: number;
  status: string;
  absent: boolean;
  asOf: string;
  dataStatus: string;
}

interface Issue {
  issueType: string;
  count: number;
  from: string;
  to: string;
}

interface ReconciliationResult {
  storeCode: string;
  businessDate: string;
  expectedEodBal: number | null;
  balVariance: number | null;
  racVariance: number | null;
  overnightGap: number | null;
  status: string;
  asOf: string | null;
  components?: {
    sodBal: number;
    confirmed: number;
    customerCancelled: number;
    goodReturnsMoved: number;
    eodBal: number;
    sodRac: number;
    returnsReceived: number;
    badReturnsSent: number;
    expectedEodRac: number;
    eodRac: number;
  };
  products?: ProductOffBalance[];
}

interface ProductOffBalance {
  productId: number;
  sku: string | null;
  name: string | null;
  missing: "SOD" | "EOD" | null;
  sodBal: number | null;
  confirmed: number;
  customerCancelled: number;
  goodReturnsMoved: number;
  expectedEodBal: number | null;
  eodBal: number | null;
  balVariance: number | null;
  racVariance: number | null;
}

interface Summary {
  businessDate: string;
  status: string;
  dataStatus: string;
  lowStockCount: number;
  lowStockItems: LowStockItem[];
  fulfillmentIssuesCount: number;
  fulfillmentIssues: Issue[];
  pendingProposalCount: number;
  reconciliation: ReconciliationResult;
  recommendedActions: string[];
}

interface Product {
  id: number;
  sku: string;
  name: string;
  price: number;
  isEssential: boolean;
}

interface Details {
  sku: string;
  name: string;
  available: number | null;
  inCheckout: number | null;
  hold: number;
  goodReturn: number;
  unavailable: number;
  absent: boolean;
  asOf: string | null;
  dataStatus: string;
  promotion?: { label: string; endDate: string } | null;
}

const ISSUE_NAMES: Record<string, string> = {
  NOT_FOUND: "Order lines the store could not find",
  GOOD_RETURN_STALE: "Good returns waiting more than 2 days to go back to stock",
};

/** Explains freshness in words, so a number from an old snapshot is never read as current. */
export function Freshness({ status, asOf }: { status: string; asOf?: string | null }) {
  if (status === "STALE") {
    return (
      <Banner tone="warning">
        <strong>Stock data is out of date.</strong> Latest snapshot {when(asOf)}. Refresh the inventory feed before acting on these numbers.
      </Banner>
    );
  }
  if (status === "NO_DATA") {
    return (
      <Banner tone="critical">
        <strong>No stock snapshot for this store yet.</strong> Zero here means unknown, not empty shelves.
      </Banner>
    );
  }
  return null;
}

export function Dashboard({ storeId, showReconciliation, onOpenReconciliation }: { storeId: number; showReconciliation: boolean; onOpenReconciliation: () => void }) {
  const { data, error, loading, reload } = useLoad(() => api<Summary>("/api/dashboard/summary", { query: { storeId } }), [storeId]);

  return (
    <>
      <PageHead
        eyebrow={STORES[storeId] ?? `Store ${storeId}`}
        title="Overview"
        lede={data ? `Business date ${day(data.businessDate)}.` : undefined}
        actions={
          <button className="btn btn-ghost" type="button" onClick={reload}>
            Refresh
          </button>
        }
      />
      <Loading show={loading && !data} />
      <ErrorBox text={error} />
      {data && (
        <div style={{ display: "grid", gap: 20, opacity: loading ? 0.6 : 1 }}>
          <Freshness status={data.dataStatus} asOf={data.lowStockItems[0]?.asOf} />
          <div className="kpis">
            <Tile label="Store status" value={<Status value={data.status} />} />
            <Tile label="Stock data" value={<Status value={data.dataStatus} />} />
            <Tile label="Low-stock products" value={count(data.lowStockCount)} note="at or below reorder level" />
            <Tile label="Fulfillment issues" value={count(data.fulfillmentIssuesCount)} note="last 7 days" />
            <Tile label="Proposals to review" value={count(data.pendingProposalCount)} />
            <Tile label="Today's reconciliation" value={<Status value={data.reconciliation.status} />} note={data.reconciliation.status === "NO_DATA" ? "end-of-day snapshot not in yet" : undefined} />
          </div>

          {showReconciliation && (
            <Card
              title="Stock balance, last 14 days"
              sub="End-of-day stock against what orders and returns say it should be. Below zero means units went missing."
              actions={
                <button className="btn btn-ghost btn-sm" type="button" onClick={onOpenReconciliation}>
                  Open reconciliation
                </button>
              }
            >
              <ReconciliationTrend storeId={storeId} days={14} field="balVariance" title="Stock balance variance per day, last 14 days" />
            </Card>
          )}

          <div className="grid-2">
            <Card title="Low stock" sub="Lowest first">
              <LowStockTable items={[...data.lowStockItems].sort((a, b) => a.available - b.available)} />
            </Card>
            <div style={{ display: "grid", gap: 20, alignContent: "start" }}>
              <Card title="What to do next">
                <ul className="plain">
                  {data.recommendedActions.map((action) => (
                    <li key={action}>{action}</li>
                  ))}
                </ul>
              </Card>
              <Card title="Fulfillment issues" sub="Last 7 days">
                {data.fulfillmentIssues.length === 0 ? (
                  <p className="empty">None.</p>
                ) : (
                  <table>
                    <tbody>
                      {data.fulfillmentIssues.map((issue) => (
                        <tr key={issue.issueType}>
                          <td>{ISSUE_NAMES[issue.issueType] ?? issue.issueType}</td>
                          <td className="num">{count(issue.count)}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                )}
              </Card>
            </div>
          </div>
        </div>
      )}
    </>
  );
}

function LowStockTable({
  items,
  onPick,
  openId,
  renderDetails,
}: {
  items: LowStockItem[];
  onPick?: (productId: number) => void;
  openId?: number | null;
  renderDetails?: (productId: number) => ReactNode;
}) {
  if (items.length === 0) return <p className="empty">Nothing is at or below its reorder level.</p>;
  return (
    <div className="table-wrap">
      <table>
        <thead>
          <tr>
            <th>Product</th>
            <th className="num">Available</th>
            <th>Status</th>
            <th>Data</th>
            <th>As of</th>
          </tr>
        </thead>
        <tbody>
          {items.map((item) => (
            <Fragment key={item.productId}>
            <tr>
              <td>
                {onPick ? (
                  <button
                    id={`stock-low-${item.productId}`}
                    className="btn-link"
                    type="button"
                    aria-expanded={openId === item.productId}
                    aria-controls={openId === item.productId ? `details-low-${item.productId}` : undefined}
                    onClick={() => onPick(item.productId)}
                  >
                    {item.name}
                  </button>
                ) : (
                  item.name
                )}
                <div className="code">
                  {item.sku}
                  {item.absent && " · not in last file"}
                </div>
              </td>
              <td className="num">{count(item.available)}</td>
              <td>
                <Status value={item.status} />
              </td>
              <td>
                <Status value={item.dataStatus} />
              </td>
              <td className="sub">{when(item.asOf)}</td>
            </tr>
            {openId === item.productId && renderDetails && (
              <tr className="detail-row" id={`details-low-${item.productId}`}>
                <td colSpan={5}>{renderDetails(item.productId)}</td>
              </tr>
            )}
            </Fragment>
          ))}
        </tbody>
      </table>
    </div>
  );
}

export function Products({ storeId, canAdd }: { storeId: number; canAdd: boolean }) {
  const products = useLoad(() => api<Product[]>("/api/products"), []);
  const lowStock = useLoad(() => api<LowStockItem[]>("/api/products/low-stock", { query: { storeId } }), [storeId]);
  // The breakdown opens under the row that was clicked, in the table it was clicked in.
  const [picked, setPicked] = useState<{ id: number; from: "low" | "all" } | null>(null);
  const [search, setSearch] = useState("");
  const toggle = (id: number, from: "low" | "all") =>
    setPicked((current) => (current?.id === id && current.from === from ? null : { id, from }));
  const details = (id: number, from: "low" | "all") => (
    <ProductDetails
      productId={id}
      storeId={storeId}
      onClose={() => {
        setPicked(null);
        document.getElementById(`stock-${from}-${id}`)?.focus(); // back to the button that opened it
      }}
    />
  );

  const filtered = useMemo(() => {
    const term = search.trim().toLowerCase();
    const list = products.data ?? [];
    return term ? list.filter((p) => p.name.toLowerCase().includes(term) || p.sku.toLowerCase().includes(term)) : list;
  }, [products.data, search]);

  return (
    <>
      <PageHead eyebrow={STORES[storeId] ?? `Store ${storeId}`} title="Products & stock" lede="Pick a product to see where its units are in this store." />
      {canAdd && <NewProduct open={products.data?.length === 0} onAdded={products.reload} />}
      <Card title="Low stock" sub="Lowest first">
        <Loading show={lowStock.loading} />
        <ErrorBox text={lowStock.error} />
        {lowStock.data && (
          <>
            <LowStockTable
              items={[...lowStock.data].sort((a, b) => a.available - b.available)}
              onPick={(id) => toggle(id, "low")}
              openId={picked?.from === "low" ? picked.id : null}
              renderDetails={(id) => details(id, "low")}
            />
          </>
        )}
      </Card>
      <Card
        title="All products"
        sub={products.data ? `${filtered.length} of ${products.data.length}` : undefined}
        actions={
          <label>
            <span className="sr-only">Search products</span>
            <input className="search" type="search" placeholder="Search name or SKU" value={search} onChange={(e) => setSearch(e.target.value)} />
          </label>
        }
      >
        <Loading show={products.loading} />
        <ErrorBox text={products.error} />
        {products.data && filtered.length === 0 && <p className="empty">{products.data.length === 0 ? "No products yet." : `No product matches “${search}”.`}</p>}
        {filtered.length > 0 && (
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>Product</th>
                  <th className="num">Price</th>
                  <th>Essential</th>
                  <th>
                    <span className="sr-only">Actions</span>
                  </th>
                </tr>
              </thead>
              <tbody>
                {filtered.map((product) => (
                  <Fragment key={product.id}>
                  <tr>
                    <td>
                      {product.name}
                      <div className="code">{product.sku}</div>
                    </td>
                    <td className="num">{money(product.price)}</td>
                    <td>{product.isEssential ? "Yes" : "No"}</td>
                    <td className="num">
                      <button
                        id={`stock-all-${product.id}`}
                        className="btn btn-ghost btn-sm"
                        type="button"
                        aria-expanded={picked?.from === "all" && picked.id === product.id}
                        aria-controls={picked?.from === "all" && picked.id === product.id ? `details-all-${product.id}` : undefined}
                        onClick={() => toggle(product.id, "all")}
                      >
                        {picked?.from === "all" && picked.id === product.id ? "Hide stock" : "View stock"}
                      </button>
                    </td>
                  </tr>
                  {picked?.from === "all" && picked.id === product.id && (
                    <tr className="detail-row" id={`details-all-${product.id}`}>
                      <td colSpan={4}>{details(product.id, "all")}</td>
                    </tr>
                  )}
                  </Fragment>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Card>
    </>
  );
}

const EMPTY_PRODUCT = { sku: "", name: "", price: "" };

/** Later price changes go through a proposal, so this is the only place an admin types a price directly. */
function NewProduct({ open, onAdded }: { open: boolean; onAdded: () => void }) {
  const [product, setProduct] = useState(EMPTY_PRODUCT);
  const [error, setError] = useState<string | null>(null);
  const [added, setAdded] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function submit(event: FormEvent) {
    event.preventDefault();
    setBusy(true);
    setError(null);
    setAdded(null);
    try {
      const saved = await api<Product>("/api/products", { method: "POST", body: { ...product, price: Number(product.price), stock: 0 } });
      setAdded(saved.sku);
      setProduct(EMPTY_PRODUCT);
      onAdded();
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Card title="Add a product" sub="For all your stores. Stock comes from the daily files, under Inventory imports.">
      <details open={open || added != null || undefined}>
        <summary>New product</summary>
        <form onSubmit={submit}>
          <div className="row">
            <label>
              SKU
              <input value={product.sku} onChange={(e) => setProduct({ ...product, sku: e.target.value })} required maxLength={255} autoComplete="off" />
            </label>
            <label>
              Name
              <input value={product.name} onChange={(e) => setProduct({ ...product, name: e.target.value })} required maxLength={255} autoComplete="off" />
            </label>
            <label>
              Price
              <input type="number" value={product.price} onChange={(e) => setProduct({ ...product, price: e.target.value })} required min="0.01" max="99999999.99" step="0.01" />
            </label>
          </div>
          <ErrorBox text={error} />
          {added && (
            <p className="success" role="status">
              Added {added}.
            </p>
          )}
          <div className="actions">
            <button className="btn btn-primary" type="submit" disabled={busy}>
              {busy ? "Adding…" : "Add product"}
            </button>
          </div>
        </form>
      </details>
    </Card>
  );
}

function ProductDetails({ productId, storeId, onClose }: { productId: number; storeId: number; onClose: () => void }) {
  const { data, error, loading } = useLoad(() => api<Details>(`/api/products/${productId}/details`, { query: { storeId } }), [productId, storeId]);
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!loading) box.current?.scrollIntoView({ block: "nearest", behavior: "smooth" });
  }, [loading]);
  return (
    <div ref={box}>
    <Card
      title={data ? data.name : "Product stock"}
      sub={data ? `${data.sku} · ${STORES[storeId] ?? `store ${storeId}`} · as of ${when(data.asOf)}` : undefined}
      actions={
        <button className="btn btn-ghost btn-sm" type="button" onClick={onClose}>
          Close
        </button>
      }
    >
      <Loading show={loading} />
      <ErrorBox text={error} />
      {data && (
        <>
          <Freshness status={data.dataStatus} asOf={data.asOf} />
          {data.promotion && (
            <Banner tone="good">
              <strong>On promotion in this store: {data.promotion.label}</strong>, until {day(data.promotion.endDate)}. The shelf price is unchanged.
            </Banner>
          )}
          {data.absent && <Banner tone="warning">This product was missing from the last inventory file, so its stock is counted as zero.</Banner>}
          <div className="kpis">
            <Tile label="Available" value={count(data.available)} />
            <Tile label="In checkout" value={count(data.inCheckout)} />
            <Tile label="On hold" value={count(data.hold)} note="confirmed, not shipped" />
            <Tile label="Good returns" value={count(data.goodReturn)} note="code 03" />
            <Tile label="Unavailable" value={count(data.unavailable)} note="bad returns, code 09" />
          </div>
          {data.available != null && (
            <SegmentedBar
              label={`Where the units of ${data.name} are`}
              parts={[
                { label: "Available", value: data.available ?? 0, color: "var(--series-1)" },
                { label: "In checkout", value: data.inCheckout ?? 0, color: "var(--series-2)" },
                { label: "On hold", value: data.hold, color: "var(--series-3)" },
                { label: "Good returns", value: data.goodReturn, color: "var(--series-4)", lightFill: true },
                { label: "Unavailable", value: data.unavailable, color: "var(--series-5)" },
              ]}
            />
          )}
        </>
      )}
    </Card>
    </div>
  );
}

export function Reconciliation({ storeId }: { storeId: number }) {
  const yesterday = daysAgo(1);
  const [date, setDate] = useState(yesterday);
  const [asked, setAsked] = useState(yesterday);
  const { data, error, loading, reload } = useLoad(() => api<ReconciliationResult>(`/api/stores/${storeId}/reconciliation`, { query: { date: asked } }), [storeId, asked]);
  const detail = useRef<HTMLDivElement>(null);
  const [flash, setFlash] = useState(0);
  // The day detail sits below the charts, often out of view: bring it on screen, focus it and flash it,
  // so opening a day always visibly does something.
  const show = () => {
    const reduce = window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;
    detail.current?.scrollIntoView({ block: "start", behavior: reduce ? "auto" : "smooth" });
    detail.current?.focus({ preventScroll: true });
    setFlash((n) => n + 1);
  };
  const open = (value: string) => {
    setDate(value);
    if (value === asked) reload(); // same day again: fetch it fresh rather than do nothing
    else setAsked(value);
    show();
  };

  return (
    <>
      <PageHead
        eyebrow={STORES[storeId] ?? `Store ${storeId}`}
        title="Reconciliation"
        lede="Expected end-of-day stock = start-of-day stock − confirmed orders + customer cancels after confirmation + good returns moved back."
      />
      <div className="grid-2">
        <Card title="Stock balance (BAL), last 28 days" sub="Click a day to open it below.">
          <ReconciliationTrend storeId={storeId} days={28} field="balVariance" title="Stock balance variance per day, last 28 days" onPick={open} selected={asked} />
        </Card>
        <Card title="Returns awaiting check (RAC), last 28 days" sub="Returns received but not yet moved to stock or sent to the vendor.">
          <ReconciliationTrend storeId={storeId} days={28} field="racVariance" title="Returns variance per day, last 28 days" onPick={open} selected={asked} />
        </Card>
      </div>
      <div ref={detail} tabIndex={-1} className={flash ? "flash" : undefined} aria-label="Day detail" style={{ scrollMarginTop: 16, outline: "none" }}>
      <Card
        key={flash /* a new key replays the highlight */}
        title={data ? `Day detail: ${day(data.businessDate)}` : "Day detail"}
        actions={
          <form
            className="row"
            onSubmit={(event: FormEvent) => {
              event.preventDefault();
              open(date);
            }}
          >
            <label>
              <span className="sr-only">Business date</span>
              <input type="date" value={date} max={today()} onChange={(e) => setDate(e.target.value)} required />
            </label>
            <button className="btn btn-primary" type="submit">
              Open
            </button>
          </form>
        }
      >
        <Loading show={loading} />
        <ErrorBox text={error} />
        {data &&
          (data.status === "NO_DATA" ? (
            <Banner tone="critical">No start-of-day and end-of-day snapshots for this date, so there is nothing to reconcile.</Banner>
          ) : (
            <div style={{ display: "grid", gap: 18 }}>
              <div className="kpis">
                <Tile label="Result" value={<Status value={data.status} />} />
                <Tile label="Stock variance" value={signedCount(data.balVariance)} note={data.balVariance ? (data.balVariance < 0 ? "units missing" : "extra units") : "balanced"} />
                <Tile label="Returns variance" value={signedCount(data.racVariance)} note={data.racVariance ? "returns not where expected" : "balanced"} />
                <Tile label="Overnight change" value={signedCount(data.overnightGap)} note="stock added between days" />
              </div>
              {data.components && <DayBreakdown day={data} />}
              {data.products && <ProductsOffBalance products={data.products} />}
            </div>
          ))}
      </Card>
      </div>
    </>
  );
}

/** The reconciliation formula with this day's numbers, one line per step, for stock and for returns. */
function DayBreakdown({ day: d }: { day: ReconciliationResult }) {
  const c = d.components!;
  return (
    <div className="grid-2">
      <Formula
        title="Stock (BAL)"
        steps={[
          ["Start of day", c.sodBal, ""],
          ["Confirmed orders", c.confirmed, "−"],
          ["Customer cancels after confirmation", c.customerCancelled, "+"],
          ["Good returns moved back to stock", c.goodReturnsMoved, "+"],
        ]}
        expected={d.expectedEodBal!}
        actual={c.eodBal}
        variance={d.balVariance!}
      />
      <Formula
        title="Returns awaiting check (RAC)"
        steps={[
          ["Start of day", c.sodRac, ""],
          ["Returns received", c.returnsReceived, "+"],
          ["Good returns moved back to stock", c.goodReturnsMoved, "−"],
          ["Bad returns sent to the vendor", c.badReturnsSent, "−"],
        ]}
        expected={c.expectedEodRac}
        actual={c.eodRac}
        variance={d.racVariance!}
      />
    </div>
  );
}

function Formula({ title, steps, expected, actual, variance }: { title: string; steps: [string, number, string][]; expected: number; actual: number; variance: number }) {
  return (
    <table aria-label={`${title}: how the expected end-of-day count is worked out`}>
      <caption style={{ textAlign: "left", fontWeight: 600, paddingBottom: 6 }}>{title}</caption>
      <tbody>
        {steps.map(([label, value, sign]) => (
          <tr key={label}>
            <td>
              {sign && <span aria-hidden="true">{sign} </span>}
              {label}
              {sign && <span className="sr-only">{sign === "+" ? " (added)" : " (subtracted)"}</span>}
            </td>
            <td className="num">{full(value)}</td>
          </tr>
        ))}
        <tr>
          <td>
            <strong>= Expected end of day</strong>
          </td>
          <td className="num">
            <strong>{full(expected)}</strong>
          </td>
        </tr>
        <tr>
          <td>Actual end of day (snapshot)</td>
          <td className="num">{full(actual)}</td>
        </tr>
        <tr>
          <td>
            <strong>Variance</strong> <span className="sub">actual − expected</span>
          </td>
          <td className="num">
            <strong>{signedCount(variance)}</strong>
          </td>
        </tr>
      </tbody>
    </table>
  );
}

/** Products whose own numbers do not add up for the day, largest loss first. */
function ProductsOffBalance({ products }: { products: ProductOffBalance[] }) {
  if (products.length === 0) {
    return (
      <Banner tone="good">
        <strong>Every product adds up.</strong> No product's start, orders, cancels and returns differ from its end-of-day count.
      </Banner>
    );
  }
  return (
    <div style={{ display: "grid", gap: 8 }}>
      <h3 style={{ fontSize: "0.95rem" }}>
        Products off balance <span className="sub">({full(products.length)}, largest loss first)</span>
      </h3>
      <div className="table-wrap">
        <table>
          <thead>
            <tr>
              <th>Product</th>
              <th className="num">Start</th>
              <th className="num">− Confirmed</th>
              <th className="num">+ Cancels</th>
              <th className="num">+ Moved back</th>
              <th className="num">Expected</th>
              <th className="num">Actual</th>
              <th className="num">Stock diff.</th>
              <th className="num">Returns diff.</th>
            </tr>
          </thead>
          <tbody>
            {products.map((p) => (
              <tr key={p.productId}>
                <td>
                  {p.name ?? `Product ${p.productId}`}
                  <div className="code">{p.sku}</div>
                </td>
                {p.missing ? (
                  <td colSpan={8}>
                    <Status value="NO_DATA" /> <span className="sub">No {p.missing === "SOD" ? "start-of-day" : "end-of-day"} snapshot for this product, so it cannot be checked.</span>
                  </td>
                ) : (
                  <>
                    <td className="num">{full(p.sodBal)}</td>
                    <td className="num">{full(p.confirmed)}</td>
                    <td className="num">{full(p.customerCancelled)}</td>
                    <td className="num">{full(p.goodReturnsMoved)}</td>
                    <td className="num">{full(p.expectedEodBal)}</td>
                    <td className="num">{full(p.eodBal)}</td>
                    <td className="num">
                      <strong>{signedCount(p.balVariance)}</strong>
                    </td>
                    <td className="num">{signedCount(p.racVariance)}</td>
                  </>
                )}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}

function signedCount(value: number | null): string {
  if (value == null) return "–";
  return value > 0 ? `+${full(value)}` : full(value);
}

export function Fulfillment({ storeId }: { storeId: number }) {
  const [from, setFrom] = useState(daysAgo(7));
  const [to, setTo] = useState(today());
  const [range, setRange] = useState({ from: daysAgo(7), to: today() });
  const { data, error, loading } = useLoad(() => api<Issue[]>("/api/fulfillment-issues", { query: { storeId, from: range.from, to: range.to } }), [storeId, range]);

  return (
    <>
      <PageHead eyebrow={STORES[storeId] ?? `Store ${storeId}`} title="Fulfillment issues" lede="Orders the store could not find, and good returns still waiting to go back to stock." />
      <form
        className="row"
        onSubmit={(event: FormEvent) => {
          event.preventDefault();
          setRange({ from, to });
        }}
      >
        <label>
          From
          <input type="date" value={from} max={to} onChange={(e) => setFrom(e.target.value)} required />
        </label>
        <label>
          To
          <input type="date" value={to} min={from} onChange={(e) => setTo(e.target.value)} required />
        </label>
        <button className="btn btn-primary" type="submit">
          Show
        </button>
      </form>
      <Card title={`${day(range.from)} to ${day(range.to)}`}>
        <Loading show={loading} />
        <ErrorBox text={error} />
        {data &&
          (data.length === 0 ? (
            <p className="empty">No issues in this range.</p>
          ) : (
            <table>
              <thead>
                <tr>
                  <th>Issue</th>
                  <th className="num">Count</th>
                </tr>
              </thead>
              <tbody>
                {data.map((issue) => (
                  <tr key={issue.issueType}>
                    <td>{ISSUE_NAMES[issue.issueType] ?? issue.issueType}</td>
                    <td className="num">{count(issue.count)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          ))}
      </Card>
    </>
  );
}
