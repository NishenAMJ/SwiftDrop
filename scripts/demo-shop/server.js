#!/usr/bin/env node
/*
 * "Lanka Threads": a pretend online shop that sends its orders to SwiftDrop with a merchant API key.
 * Demo only. No dependencies: needs Node 18+ (built-in fetch).
 *
 *   node scripts/demo-shop/server.js
 *   SWIFTDROP_URL=https://swiftdrop-vertex.duckdns.org node scripts/demo-shop/server.js
 *
 * The API key stays in this process. The browser never sees it (only a masked prefix), which is how a
 * real shop backend should treat it: these keys are for server-to-server calls.
 */
'use strict';

const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');

const PORT = Number(process.env.PORT || 5050);
const SWIFTDROP_URL = (process.env.SWIFTDROP_URL || 'http://localhost:8080').replace(/\/+$/, '');

/** The shop's warehouse: SwiftDrop picks every parcel up from here. */
const PICKUP = {
  contactName: 'Lanka Threads Warehouse',
  contactPhone: '0112345678',
  streetAddress: '42 Galle Road',
  city: 'Colombo 03',
  postalCode: '00300',
  zoneCode: 'COLOMBO',
};

const PRODUCTS = {
  tee: { name: 'Batik T-shirt', price: 2500, weightKg: 0.25 },
  sarong: { name: 'Handloom sarong', price: 4200, weightKg: 0.6 },
  tea: { name: 'Ceylon tea gift box', price: 3100, weightKg: 0.8 },
};

const state = {
  apiKey: process.env.SWIFTDROP_API_KEY || null,
  orders: [], // newest first
  lastRequest: null, // the last order body sent, for the "send it again" duplicate demo
};

// Seeded from the clock so a restarted shop doesn't reuse references SwiftDrop has already seen.
let orderCounter = Math.floor(Date.now() / 1000) % 100000;

/** Today in Sri Lanka as YYYYMMDD. */
function colomboDate() {
  return new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Colombo' }).format(new Date()).replace(/-/g, '');
}

function maskKey(key) {
  return key ? `${key.slice(0, 12)}…${key.slice(-4)}` : null;
}

function json(res, status, body) {
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(JSON.stringify(body));
}

async function readJson(req) {
  let raw = '';
  for await (const chunk of req) {
    raw += chunk;
    if (raw.length > 100_000) throw new Error('Request too large');
  }
  return raw ? JSON.parse(raw) : {};
}

/** Calls SwiftDrop and records the call for the "behind the scenes" panel. Never logs the key or token. */
async function call(log, method, urlPath, headers, body) {
  const started = Date.now();
  const entry = { method, url: `${SWIFTDROP_URL}${urlPath}`, auth: headers['X-API-Key'] ? 'X-API-Key: ' + maskKey(headers['X-API-Key']) : 'Authorization: Bearer <token>' };
  try {
    const res = await fetch(entry.url, {
      method,
      headers: { Accept: 'application/json', ...(body ? { 'Content-Type': 'application/json' } : {}), ...headers },
      body: body ? JSON.stringify(body) : undefined,
      signal: AbortSignal.timeout(15_000),
    });
    const text = await res.text();
    let data = null;
    try { data = text ? JSON.parse(text) : null; } catch { data = null; }
    Object.assign(entry, { status: res.status, ms: Date.now() - started });
    log.push(entry);
    return { status: res.status, data };
  } catch (error) {
    Object.assign(entry, { status: 0, ms: Date.now() - started, note: 'SwiftDrop could not be reached' });
    log.push(entry);
    return { status: 0, data: null };
  }
}

/** Turns a SwiftDrop error (identity ProblemDetail or parcel ApiError) into one line for the shop owner. */
function explain(status, data, step) {
  if (status === 0) return `Could not reach SwiftDrop at ${SWIFTDROP_URL}. Is it running?`;
  const detail = data?.detail || data?.message;
  if (step === 'token') {
    if (status === 401 || status === 403) return 'SwiftDrop rejected the API key. It may be revoked, expired or mistyped, or the merchant is suspended.';
    if (status === 429) return 'Too many key exchanges. Wait a minute and try again.';
  }
  if (status === 409) return detail || 'SwiftDrop already has an order with this reference.';
  if (status === 400 && data?.fieldErrors) {
    return 'SwiftDrop rejected the order: ' + Object.entries(data.fieldErrors).map(([f, m]) => `${f}: ${m}`).join('; ');
  }
  return detail ? `SwiftDrop said: ${detail}` : `SwiftDrop returned HTTP ${status}.`;
}

/** The integration itself: exchange the key for a token, then create the order with it. */
async function sendToSwiftDrop(orderBody) {
  const log = [];
  if (!state.apiKey) {
    return { ok: false, log, error: 'No API key set. Paste one in "Shop settings" first.' };
  }

  // 1. Key -> short-lived access token. A real shop would cache it until it expires; the demo asks
  //    for a fresh one every time so that revoking the key shows up on the very next order.
  const token = await call(log, 'POST', '/api/v1/auth/token', { 'X-API-Key': state.apiKey });
  if (token.status !== 200 || !token.data?.accessToken) {
    return { ok: false, log, error: explain(token.status, token.data, 'token') };
  }
  log[log.length - 1].note = `token valid for ${Math.round((token.data.expiresIn || 900) / 60)} min`;

  // 2. Create the order.
  const created = await call(log, 'POST', '/api/integrations/merchant/orders',
    { Authorization: `Bearer ${token.data.accessToken}` }, orderBody);
  if (created.status !== 201) {
    return { ok: false, log, error: explain(created.status, created.data, 'order') };
  }
  return { ok: true, log, order: created.data };
}

function buildOrder(input) {
  const items = Object.entries(input.items || {})
    .map(([id, qty]) => ({ product: PRODUCTS[id], qty: Math.max(0, Math.min(20, Number(qty) || 0)) }))
    .filter((line) => line.product && line.qty > 0);
  if (items.length === 0) return { error: 'Add at least one item to the cart.' };

  const total = items.reduce((sum, l) => sum + l.product.price * l.qty, 0);
  const weight = items.reduce((sum, l) => sum + l.product.weightKg * l.qty, 0);
  const cod = input.payment === 'COD';
  orderCounter += 1;

  return {
    total,
    body: {
      merchantReference: `LT-${colomboDate()}-${orderCounter}`,
      description: items.map((l) => `${l.qty} x ${l.product.name}`).join(', ').slice(0, 255),
      weightKg: Math.max(0.01, Math.min(50, Math.round(weight * 100) / 100)),
      urgency: input.urgent ? 'URGENT' : 'NORMAL',
      urgentNote: input.urgent ? 'Customer chose express delivery' : undefined,
      paymentMethod: cod ? 'COD' : 'ONLINE',
      codAmount: cod ? total : undefined,
      pickupAddress: PICKUP,
      deliveryAddress: {
        contactName: String(input.name || '').trim(),
        contactPhone: String(input.phone || '').trim(),
        streetAddress: String(input.street || '').trim(),
        city: String(input.city || '').trim(),
        zoneCode: String(input.zone || '').trim(),
      },
    },
  };
}

function remember(result, total) {
  if (!result.ok) return;
  const o = result.order;
  state.orders.unshift({
    reference: o.merchantReference,
    trackingNumber: o.trackingNumber,
    customer: o.deliveryAddress?.contactName,
    city: o.deliveryAddress?.city,
    total,
    deliveryFee: o.deliveryFee,
    currency: o.currency,
    paymentMethod: o.paymentMethod,
    status: o.status,
    source: o.source,
    at: o.createdAt,
  });
  state.orders.length = Math.min(state.orders.length, 20);
}

const routes = {
  'GET /api/config': (req, res) => json(res, 200, {
    swiftdropUrl: SWIFTDROP_URL,
    key: maskKey(state.apiKey),
    products: PRODUCTS,
    pickup: { city: PICKUP.city, zoneCode: PICKUP.zoneCode },
    orders: state.orders,
    canResend: Boolean(state.lastRequest),
  }),

  'POST /api/key': async (req, res) => {
    const { apiKey } = await readJson(req);
    const key = typeof apiKey === 'string' ? apiKey.trim() : '';
    state.apiKey = key || null;
    json(res, 200, { key: maskKey(state.apiKey) });
  },

  'POST /api/checkout': async (req, res) => {
    const built = buildOrder(await readJson(req));
    if (built.error) return json(res, 400, { ok: false, log: [], error: built.error });
    const result = await sendToSwiftDrop(built.body);
    if (result.ok || result.log.length > 1) state.lastRequest = built; // order call was made: allow resend
    remember(result, built.total);
    json(res, result.ok ? 200 : 502, { ...result, sent: built.body });
  },

  // Sends the previous order again, unchanged: SwiftDrop should refuse it (same merchantReference).
  'POST /api/resend': async (req, res) => {
    if (!state.lastRequest) return json(res, 400, { ok: false, log: [], error: 'Place an order first.' });
    const result = await sendToSwiftDrop(state.lastRequest.body);
    remember(result, state.lastRequest.total);
    json(res, result.ok ? 200 : 502, { ...result, sent: state.lastRequest.body });
  },
};

async function handle(req, res) {
  try {
    const url = new URL(req.url, 'http://localhost');
    const handler = routes[`${req.method} ${url.pathname}`];
    if (handler) return await handler(req, res);
    if (req.method === 'GET' && (url.pathname === '/' || url.pathname === '/index.html')) {
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
      return fs.createReadStream(path.join(__dirname, 'index.html')).pipe(res);
    }
    json(res, 404, { error: 'Not found' });
  } catch (error) {
    json(res, 400, { ok: false, log: [], error: 'Bad request' });
  }
}

// Loopback only (the shop holds an API key), on IPv4 and IPv6: browsers may resolve localhost to either.
let listening = 0;
for (const host of ['127.0.0.1', '::1']) {
  const server = http.createServer(handle);
  server.on('error', (error) => {
    if (host === '::1' && (error.code === 'EADDRNOTAVAIL' || error.code === 'EAFNOSUPPORT')) return; // no IPv6 here
    console.error(error.code === 'EADDRINUSE'
      ? `Port ${PORT} is already in use. Stop the other process or run with PORT=5051.`
      : `Could not start on ${host}:${PORT}: ${error.message}`);
    process.exit(1);
  });
  server.listen(PORT, host, () => {
    if (++listening === 1) {
      console.log(`Lanka Threads demo shop: http://localhost:${PORT}`);
      console.log(`Sending orders to SwiftDrop at ${SWIFTDROP_URL}`);
    }
  });
}
