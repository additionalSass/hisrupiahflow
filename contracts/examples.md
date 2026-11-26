# Wallet and partner examples

These examples use illustrative identifiers. A live session supplies its own CSRF token and a fresh idempotency key for each new monetary command. Obtain recipient handles from the resolver and preserve the command key while retrying a failed network request. Import **openapi.yaml** into an OpenAPI 3.1-capable viewer for the full schema.

## On-us P2P

| Call | Example request body | Expected result |
|---|---|---|
| POST /api/v1/recipients/resolve | `{"number":"710000000002"}` | A sender-bound handle, a display name and the last four digits. Use the actual recipient number from the Receive screen. |
| POST /api/v1/transfer-intents | `{"handle":"<resolved handle>","currency":"IDR","amount":"1250000"}` | HTTP 201 with the prepared payment ID and its receipt location. |
| POST /api/v1/transfer-intents/{id}/confirm | `{}` | HTTP 200 with the posted payment ID and state. Both wallet positions have committed. |
| GET /api/v1/transactions/{id}/receipt | Empty | Whole-rupiah amount, method, participants, state transitions and linked operations. Unrelated subjects receive 404. |

Both manual number and receive-QR resolution lead to the same P2P confirmation endpoint. For step-up, issue **POST /api/v1/mfa/challenges** with purpose **ACTION** and the intent ID, then verify the eight-digit code at **POST /api/v1/mfa/challenges/{challengeId}/verify**. The approval belongs to that session and intent.

## Synthetic bank order

The mTLS wallet client registers a top-up with **POST /bank/v1/top-up-orders**. The user-facing wallet API accepts a whole-rupiah string. The separate partner API expresses the amount in a currency object.

~~~json
{
  "partnerReferenceNo": "13c64056-7aad-446a-a072-7cbd59929acb",
  "owner": "00000000-0000-4000-8000-000000000001",
  "type": "TOPUP",
  "amount": {"value":"10000000.00","currency":"IDR"},
  "beneficiary": "",
  "scenario": "NORMAL"
}
~~~

The bank returns its own **bankReferenceNo**, the echoed **partnerReferenceNo** and a payment token. Once the simulated bank customer approves the order, the bank books a cash movement and sends a signed JWS with the stable event ID, bank movement reference, amount, order reference and outcome. Each retry has a fresh delivery nonce and dispatch time. A bank status inquiry returns the immutable fact history when a delivery is late.

## Settlement evidence

The statement response wraps CSV and a manifest as JSON. The CSV header is **movement_ref,order_ref,kind,currency,amount,booked_at**. The manifest carries the Jakarta day, row count, credit/debit totals, opening/closing positions, bank order states, revision and SHA-256 of the exact UTF-8 CSV. Prefer downloading the actual bank export so hashes, references and ordering match.

An altered manual import must have its own revision and a content hash matching its new CSV. **POST /api/v1/admin/statements** accepts the day, manifest and CSV. An amount mismatch or missing movement becomes a finding. Neither import nor review can create a journal.
