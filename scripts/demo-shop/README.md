# Demo shop: merchant API keys

"Lanka Threads" is a pretend online shop that sends its orders to SwiftDrop with a merchant API key.
It shows what the **Merchant → API keys** page is for: another company's system creating delivery orders with no one typing them in.

Demo only: it is not part of the app, is not built or deployed, and has no dependencies (Node 18+).

## Run

```bash
node scripts/demo-shop/server.js                     # SwiftDrop gateway at http://localhost:8080
# or against production:
SWIFTDROP_URL=https://swiftdrop-vertex.duckdns.org node scripts/demo-shop/server.js
```

Open http://localhost:5050. You can also start it with the key preset: `SWIFTDROP_API_KEY=sd_live_… node scripts/demo-shop/server.js`.

Locally it needs Postgres, identity-merchant-service (8081), parcel-pricing-service (8082) and api-gateway (8080) running.

## Demo script

1. In SwiftDrop, sign in as an approved merchant, open **API keys**, create a key and copy it.
2. In the shop, paste it under **Shop settings** and save.
3. Place an order. The right side shows the two calls the shop's server made:
   `POST /api/v1/auth/token` (key → 15-minute token), then `POST /api/integrations/merchant/orders`. You also get the tracking number and the fee SwiftDrop worked out.
4. In SwiftDrop, open **Orders**: the order is there.
5. Click **Send the last order again**: SwiftDrop refuses it (409), because the shop reference was already used.
6. Revoke the key in SwiftDrop, then place another order: the key exchange fails at once.

## Notes

- The key lives only in the shop's server process (memory). The browser only sees a masked prefix.
- The shop exchanges the key for a fresh token on every order so that step 6 shows straight away. A real integration would reuse the token until it expires.
- Orders and the key are forgotten when the server stops.
