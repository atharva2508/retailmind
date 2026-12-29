// Run with: npm test (Node's own test runner, no extra package)
import assert from "node:assert/strict";
import { test } from "node:test";
import { byDay, ORDER_COLUMNS, parseFileName, parseOrders, parseReturns, parseRows, STORE_CODES, templateCsv } from "../src/stockFile.ts";

Object.assign(STORE_CODES, { 1: "MAIN", 2: "NORTH", 3: "SOUTH" });

test("the file name gives the store, day and snapshot type", () => {
  assert.deepEqual(parseFileName("MAIN_20261212_SOD.csv"), { storeId: 1, asOf: "2026-12-12", snapshotType: "SOD" });
  assert.deepEqual(parseFileName("south_20261212_eod.CSV"), { storeId: 3, asOf: "2026-12-12", snapshotType: "EOD" });
});

test("a bad file name says what is wrong", () => {
  assert.throws(() => parseFileName("stock.csv"), /STORE_yyyyMMdd_SOD\.csv/);
  assert.throws(() => parseFileName("EAST_20261212_SOD.csv"), /EAST/);
  assert.throws(() => parseFileName("MAIN_20261399_SOD.csv"), /date/);
});

test("rows are read by header, in any column order, with Excel's BOM, CRLF, quotes and blank lines", () => {
  const text = '﻿held,SKU,bal,aud,rac\r\n2,"UCI-22197",120,124,4\r\n\r\n0,uci-1,5,5,0\r\n';
  assert.deepEqual(parseRows(text), [
    { sku: "UCI-22197", bal: 120, aud: 124, rac: 4, held: 2 },
    { sku: "uci-1", bal: 5, aud: 5, rac: 0, held: 0 },
  ]);
});

test("rows without a header use sku,bal,aud,rac,held", () => {
  assert.deepEqual(parseRows("A,1,2,1,0"), [{ sku: "A", bal: 1, aud: 2, rac: 1, held: 0 }]);
});

test("an empty or bad quantity is refused with its line, never read as zero", () => {
  assert.throws(() => parseRows("sku,bal,aud,rac,held\nA,1,1,0,0\nB,,5,0,0"), /Line 3.*bal/);
  for (const bad of ["1.5", "-1", "1e3", "abc", " "]) {
    assert.throws(() => parseRows(`sku,bal,aud,rac,held\nA,${bad},1,0,0`), /Line 2.*bal/, `accepted "${bad}"`);
  }
  assert.throws(() => parseRows("sku,bal,aud,rac,held\nA,1,1,0"), /Line 2/);
  assert.throws(() => parseRows("sku,bal,aud,rac\nA,1,1,0"), /held/);
  assert.throws(() => parseRows("sku,bal,aud,rac,held\n"), /no rows/i);
});

test("files go in by day, start of day before end of day", () => {
  const files = ["MAIN_20261212_EOD.csv", "MAIN_20261212_SOD.csv", "MAIN_20261211_EOD.csv"].map(parseFileName).sort(byDay);
  assert.deepEqual(files.map((f) => `${f.asOf} ${f.snapshotType}`), ["2026-12-11 EOD", "2026-12-12 SOD", "2026-12-12 EOD"]);
});

test("the template lists every product with quantities left blank, so it cannot be imported unfilled", () => {
  const text = templateCsv(["A", "B"]);
  assert.equal(text, "sku,bal,aud,rac,held\r\nA,,,,\r\nB,,,,\r\n");
  assert.throws(() => parseRows(text), /Line 2/);
});

const ORDER_HEADER = "order_id,line_no,sku,qty_ordered,qty_confirmed,qty_cancelled,qty_shipped,cancel_reason,created_at,confirmed_at,cancelled_at,shipped_at";
const RETURN_HEADER = "return_id,line_no,sku,qty,return_code,received_at,moved_to_bal_at,sent_to_vendor_at,source_order_id";

test("order and return files are known by name and sit between the two stock files of their day", () => {
  const files = ["MAIN_20261212_EOD.csv", "MAIN_20261212_RETURNS.csv", "main_20261212_orders.csv", "MAIN_20261212_SOD.csv"].map(parseFileName).sort(byDay);
  assert.deepEqual(files.map((f) => f.snapshotType), ["SOD", "ORDERS", "RETURNS", "EOD"]);
});

test("order rows carry every column, with blanks left out", () => {
  assert.equal(ORDER_COLUMNS.join(","), ORDER_HEADER);
  assert.deepEqual(parseOrders(`${ORDER_HEADER}\r\nA-1,1,SKU-1,5,5,0,0,,2026-12-12 09:00,2026-12-12 09:10,,\r\n`), [
    { orderId: "A-1", lineNo: 1, sku: "SKU-1", qtyOrdered: 5, qtyConfirmed: 5, qtyCancelled: 0, qtyShipped: 0, createdAt: "2026-12-12 09:00", confirmedAt: "2026-12-12 09:10" },
  ]);
});

test("return codes survive Excel dropping the leading zero", () => {
  const rows = parseReturns(`${RETURN_HEADER}\nR-1,1,SKU-1,1,3,2026-12-12 10:00,,,\nR-2,1,SKU-1,1,09,2026-12-12 10:00,,,A-1`);
  assert.deepEqual(rows.map((r) => r.returnCode), ["03", "09"]);
  assert.equal(rows[1].sourceOrderId, "A-1");
});

test("bad order and return files name the line or the column", () => {
  assert.throws(() => parseOrders("A-1,1,SKU-1,5,5,0,0,,2026-12-12 09:00,,,"), /header/i);
  assert.throws(() => parseOrders(ORDER_HEADER.replace(",shipped_at", "") + "\nA-1,1,SKU-1,5,5,0,0,,x,,"), /shipped_at/);
  assert.throws(() => parseOrders(`${ORDER_HEADER}\nA-1,1,SKU-1,5,,0,0,,2026-12-12 09:00,,,`), /Line 2.*qty_confirmed/);
  assert.throws(() => parseOrders(`${ORDER_HEADER}\n,1,SKU-1,5,5,0,0,,2026-12-12 09:00,,,`), /Line 2.*order_id/);
  // A comma inside a value would shift every column after it.
  assert.throws(() => parseReturns(`${RETURN_HEADER}\nR-1,1,SKU-1,1,03,2026-12-12 10:00,,,A-1,extra`), /Line 2/);
  assert.throws(() => parseReturns(`${RETURN_HEADER}\n`), /no rows/i);
});
