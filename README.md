# RetailMind

RetailMind helps a store chain answer three daily questions:

1. **What can we sell right now?** Stock for each store and product, split into what is available, in checkouts, on hold or returned.
2. **Is any stock missing?** Each day's stock files are checked against the day's orders and returns.
3. **What should we discount or promote?** Anyone in charge of a store can propose it. A person approves it. The AI never changes anything.

It has a Java API, a PostgreSQL database and a React web app.

![Overview screen: stock health and open issues for one store](docs/images/overview.png)

## The stock words

Each store sends its stock twice a day: at the **start of day (SOD)** and at the **end of day (EOD)**. Every product has four numbers:

| Column | What it means | Example |
|---|---|---|
| `bal` | Good stock the store can sell | 120 |
| `rac` | Returns received, waiting to go back to stock or to the vendor | 4 |
| `aud` | Everything physically in the store: `bal + rac` | 124 |
| `held` | The part of `bal` that is in customers' checkouts right now | 2 |

Available to sell is `bal - held`, so 118 here.

The app shows this as five groups:

| On screen | Meaning |
|---|---|
| Available | Can be sold now |
| In checkout | Held while a customer pays |
| On hold | Confirmed orders that have not shipped yet |
| Good returns | Returned in good condition (code `03`), not yet back in stock |
| Unavailable | Returned damaged (code `09`), not yet sent to the vendor |

## Example: one product, one day

A store starts the day with 100 units to sell and 2 returns waiting. During the day:

- 10 units are confirmed on orders, so `bal` goes down by 10
- a customer cancels 1 confirmed unit, so `bal` goes up by 1
- 3 returns arrive, so `rac` goes up by 3
- 2 good returns go back on sale, so `rac` goes down by 2 and `bal` goes up by 2
- 1 damaged return goes to the vendor, so `rac` goes down by 1

| | Start | Expected at end of day |
|---|---|---|
| `bal` | 100 | 100 - 10 + 1 + 2 = **93** |
| `rac` | 2 | 2 + 3 - 2 - 1 = **2** |

If the end-of-day file says `bal` is 91, two units are missing. The Reconciliation screen marks the day as a **variance** and shows which products are off.

![Reconciliation screen: expected against counted stock for one day](docs/images/reconciliation.png)

## Run it

You need Java 17, Maven, Docker and Node.js 22.

**1. Settings.** Copy `.env.example` to `.env` and fill in:

- `DB_PASSWORD`: any password for the local database
- `JWT_SECRET`: at least 32 characters. `openssl rand -base64 48` makes a good one
- the four `SEED_..._PASSWORD` lines: passwords for the demo users

**2. Database and API.** From the project folder:

```bash
docker compose up -d
mvn spring-boot:run
```

The API is ready when http://localhost:8080/api/health says `UP`. The tables and a few demo products are created on the first start.

**3. Web app.** In a second terminal:

```bash
cd frontend
npm install
npm run dev
```

Open http://localhost:3000 and sign in with a demo user and the password you chose:

| User | Can do |
|---|---|
| `admin` | Everything, in every store of their organization: uploads, approving, applying changes, users |
| `store_manager` | See their own store, create proposals, add and remove its staff |
| `reviewer` | Approve or reject other people's proposals for their store |
| `user` | View their own store |

### Start your own organization

Choose **Create your store** on the sign-in page. You enter an organization, a first store and your account, and you become the admin. You start with no products, so add them under **Products & stock**, then upload a day of stock.

Each organization has its own stores, products, prices, users and audit trail, and cannot see anyone else's. The demo users and data are one organization, "RetailMind Demo". Add more stores under **Stores** (admins only); they share products and prices. Email addresses are not verified.

### Add realistic data (optional)

The demo data is three products. For 150 real products with four weeks of orders and returns, download [Online Retail II](https://archive.ics.uci.edu/dataset/502/online+retail+ii) (Daqing Chen, CC BY 4.0), unzip it, and run this in a bash terminal (Git Bash on Windows):

```bash
python tools/import_uci_online_retail.py online_retail_II.xlsx uci.sql
docker exec -i springboot-postgres-api-db psql -U postgres -d products_db -v ON_ERROR_STOP=1 -1 < uci.sql
```

The orders, returns, products and prices are real. The dataset has no stock counts, so the script generates those, with a few units missing on some days. Dates are moved so the data ends yesterday.

## Upload a day

Sign in as `admin` and open **Inventory imports**. You can pick many files at once.

![Upload screen: daily files with a result for each one](docs/images/upload.png)

Name each file `STORE_yyyyMMdd_KIND.csv`, for example `MAIN_20261212_SOD.csv`. The first part is the store's code; the demo stores are `MAIN`, `NORTH` and `SOUTH`.

| Kind | Columns |
|---|---|
| `SOD`, `EOD` | `sku,bal,aud,rac,held` |
| `ORDERS` | `order_id,line_no,sku,qty_ordered,qty_confirmed,qty_cancelled,qty_shipped,cancel_reason,created_at,confirmed_at,cancelled_at,shipped_at` |
| `RETURNS` | `return_id,line_no,sku,qty,return_code,received_at,moved_to_bal_at,sent_to_vendor_at,source_order_id` |

- A stock file must cover at least half of the products. Products left out are recorded as zero stock.
- To move an order or return forward, send the same line in a later day's file with the new step filled in. What is already recorded cannot change.
- One bad line refuses a whole orders or returns file, so a sale is never skipped silently.
- Files can be up to 30 days old. Times look like `2026-12-12 09:10`.

The screen has a template for each kind.

## Prices and promotions

A change goes through three steps, and each one is recorded in the audit trail:

1. **Propose:** a new price, a percentage off, or a promotion such as buy 1 get 1 free or 2 for a fixed price.
2. **Approve or reject:** an admin or reviewer, but never the person who proposed it. Proposals expire after 7 days.
3. **Apply:** an admin. It is refused if the price changed in the meantime.

A new price or discount applies in all stores of the organization. A promotion applies to one store for its dates and leaves the shelf price alone.

## Users

Admins and store managers have a **Users** screen.

- **An admin** creates accounts with any role, changes a person's role or store, and deletes accounts.
- **A store manager** adds and removes staff in their own store. They cannot create reviewers: someone who could, could approve their own proposals through a second account.
- **Resetting a password** follows the same limits as deleting. It sets a temporary password and signs the person out everywhere.
- A new account and a reset password are both temporary: at the next sign-in the person must choose their own before they can open anything.
- **Giving store staff a higher role** needs a new temporary password, because their manager may know the current one.
- Nobody can change or delete their own account there, and the last admin cannot be removed.
- **Deleting** ends access immediately and erases the email and password. The username stays reserved, because proposals and the audit trail refer to people by username.

An admin only manages their own organization. Signing up on the sign-in page always starts a new organization, so colleagues need an account from their admin.

To change your own password, use **Change password** under your name. You need the current one, and your other sessions end.

## Ask questions

**Ask RetailMind** answers questions such as "what is low on stock?". With an `ANTHROPIC_API_KEY` in `.env`, Claude answers; without one, or without API credit, the app picks a lookup by keyword and states its figures. It understands low stock, a product by SKU, reconciliation for a day, fulfillment issues, discount suggestions and the store summary. Both use the same six read-only lookups and only see the signed-in user's store.

`POST /api/mcp` offers the same lookups to MCP clients such as Claude Code. It needs the same login token, which lasts 15 minutes.

## How it is built

```mermaid
flowchart LR
    UI[React web app] --> API[Spring Boot API]
    MCP[MCP client] --> API
    CSV[Daily CSV files] --> UI
    API --> DB[(PostgreSQL)]
    API -. optional .-> Claude
```

- Java 17, Spring Boot 3.3, Spring Security with JWT, JPA, Flyway, PostgreSQL 16
- React 18, TypeScript, Vite

| Folder | Contents |
|---|---|
| `src/main/java/.../controller` | API endpoints and who may call them |
| `src/main/java/.../service` | The rules. Start with `InventoryService` (stock and reconciliation) |
| `src/main/java/.../ai` | Chat and the MCP endpoint |
| `src/main/resources/db/migration` | Database schema, one file for each change |
| `frontend/src` | Web app |
| `tools` | Importer for the Online Retail II data |

Run the tests:

```bash
mvn verify
npm --prefix frontend test
```

The backend tests use an in-memory database, so they do not need Docker.

## Not built yet

- Answers from policy documents (RAG)
- Fetching store files automatically; today they are uploaded by hand
- Adding or editing stores
- A "forgot password" link. It needs email, so people ask their admin or store manager for a reset

[HLD.md](HLD.md) and [design-notes.md](design-notes.md) are the original design. They describe some things that were built differently or not at all.
