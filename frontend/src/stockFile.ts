// Reads the daily files: MAIN_20261212_SOD.csv (stock), and the same name ending in EOD, ORDERS or RETURNS.
// Only the shape is checked here, to give a clear message before sending. The API checks everything again.

/** Code of each store the signed-in person can use. Filled by App when they sign in. */
export const STORE_CODES: Record<number, string> = {};

const STOCK_COLUMNS = ["sku", "bal", "aud", "rac", "held"];
export const ORDER_COLUMNS = ["order_id", "line_no", "sku", "qty_ordered", "qty_confirmed", "qty_cancelled", "qty_shipped", "cancel_reason", "created_at", "confirmed_at", "cancelled_at", "shipped_at"];
export const RETURN_COLUMNS = ["return_id", "line_no", "sku", "qty", "return_code", "received_at", "moved_to_bal_at", "sent_to_vendor_at", "source_order_id"];

/** In the order one day's files are imported. */
const FILE_TYPES = ["SOD", "ORDERS", "RETURNS", "EOD"] as const;
export type FileType = (typeof FILE_TYPES)[number];

export interface StockRow {
  sku: string;
  bal: number;
  aud: number;
  rac: number;
  held: number;
}

export interface DayFile {
  storeId: number;
  asOf: string;
  snapshotType: FileType;
}

export function parseFileName(name: string): DayFile {
  const match = /^([A-Za-z0-9-]+)_(\d{4})(\d{2})(\d{2})_(SOD|EOD|ORDERS|RETURNS)\.csv$/i.exec(name.trim());
  if (!match) throw new Error("Name the file STORE_yyyyMMdd_SOD.csv, or ending in _EOD, _ORDERS or _RETURNS. For example MAIN_20261212_SOD.csv.");
  const code = match[1].toUpperCase();
  const store = Object.entries(STORE_CODES).find(([, known]) => known === code);
  if (!store) throw new Error(`Unknown store ${code}. Use ${Object.values(STORE_CODES).join(", ")}.`);
  const asOf = `${match[2]}-${match[3]}-${match[4]}`;
  const parsed = new Date(`${asOf}T00:00:00Z`);
  if (Number.isNaN(parsed.getTime()) || parsed.toISOString().slice(0, 10) !== asOf) throw new Error(`${asOf} is not a real date.`);
  return { storeId: Number(store[0]), asOf, snapshotType: match[5].toUpperCase() as FileType };
}

interface Line {
  text: (column: string) => string;
  required: (column: string) => string;
  whole: (column: string) => number;
}

function readLines(text: string, expected: string[], headerRequired: boolean): Line[] {
  const lines = text
    .replace(/^﻿/, "") // Excel puts a byte-order mark in front of UTF-8 files
    .split(/\r?\n/)
    .map((line, index) => ({ number: index + 1, cells: line.split(",").map((cell) => cell.trim().replace(/^"(.*)"$/, "$1").trim()) }))
    .filter(({ cells }) => cells.some(Boolean));

  let columns = expected;
  const first = lines[0]?.cells.map((cell) => cell.toLowerCase());
  if (first?.includes("sku")) {
    const missing = expected.filter((column) => !first.includes(column));
    if (missing.length) throw new Error(`The header has no ${missing.join(", ")} column.`);
    columns = first;
    lines.shift();
  } else if (first && headerRequired) {
    throw new Error(`The first line must be the header: ${expected.join(",")}`);
  }
  if (lines.length === 0) throw new Error("The file has no rows.");

  return lines.map(({ number, cells }) => {
    // A comma inside a value would shift every column after it.
    if (cells.length > columns.length) throw new Error(`Line ${number} has ${cells.length} values, but there are ${columns.length} columns.`);
    const cell = (column: string) => cells[columns.indexOf(column)] ?? "";
    const required = (column: string) => {
      if (!cell(column)) throw new Error(`Line ${number}: ${column} is missing.`);
      return cell(column);
    };
    const whole = (column: string) => {
      // Digits only. Number("") is 0, so an empty cell would otherwise be recorded as zero.
      if (!/^\d+$/.test(cell(column))) throw new Error(`Line ${number} (${cell("sku")}): ${column} must be a whole number, 0 or more. Found "${cell(column)}".`);
      return Number(cell(column));
    };
    return { text: cell, required, whole };
  });
}

export function parseRows(text: string): StockRow[] {
  return readLines(text, STOCK_COLUMNS, false).map((line) => ({
    sku: line.required("sku"),
    bal: line.whole("bal"),
    aud: line.whole("aud"),
    rac: line.whole("rac"),
    held: line.whole("held"),
  }));
}

/** Leaves out blank cells: "not yet" for a time, "none" for a reason. */
const filled = (line: Line, names: Record<string, string>) =>
  Object.fromEntries(Object.entries(names).map(([name, column]) => [name, line.text(column)]).filter(([, value]) => value));

export function parseOrders(text: string) {
  return readLines(text, ORDER_COLUMNS, true).map((line) => ({
    orderId: line.required("order_id"),
    lineNo: line.whole("line_no"),
    sku: line.required("sku"),
    qtyOrdered: line.whole("qty_ordered"),
    qtyConfirmed: line.whole("qty_confirmed"),
    qtyCancelled: line.whole("qty_cancelled"),
    qtyShipped: line.whole("qty_shipped"),
    createdAt: line.required("created_at"),
    ...filled(line, { cancelReason: "cancel_reason", confirmedAt: "confirmed_at", cancelledAt: "cancelled_at", shippedAt: "shipped_at" }),
  }));
}

export function parseReturns(text: string) {
  return readLines(text, RETURN_COLUMNS, true).map((line) => ({
    returnId: line.required("return_id"),
    lineNo: line.whole("line_no"),
    sku: line.required("sku"),
    qty: line.whole("qty"),
    returnCode: line.required("return_code").padStart(2, "0"), // Excel saves 03 as 3
    receivedAt: line.required("received_at"),
    ...filled(line, { movedToBalAt: "moved_to_bal_at", sentToVendorAt: "sent_to_vendor_at", sourceOrderId: "source_order_id" }),
  }));
}

/** Oldest day first; within a day: start of day, orders, returns, end of day. */
export function byDay(a: DayFile, b: DayFile): number {
  return a.asOf.localeCompare(b.asOf) || FILE_TYPES.indexOf(a.snapshotType) - FILE_TYPES.indexOf(b.snapshotType);
}

/** Every product with blank quantities: an unfilled template is refused, not imported as zero stock. */
export function templateCsv(skus: string[]): string {
  return [STOCK_COLUMNS.join(","), ...skus.map((sku) => `${sku},,,,`)].join("\r\n") + "\r\n";
}
