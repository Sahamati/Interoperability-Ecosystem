# IOP Gateway — Integration Guide for the fip-core

> **Disclaimer:** Please review and verify the contents of this document against the applicable system requirements and specifications.
>
> Kindly note that this document is subject to change as development, integration, and testing progress.

|  |  |
|---|---|
| **Audience** | FIP core application teams (AA ecosystem participants) |
| **Version** | Draft 5.0, 2026-11-23. Combined edition: single-tenant (default) and multi-tenant (`multiTenant: on`). The single-tenant-only edition is kept in `archive/` for reference |
| **Covers** | How the fip-core sends and receives messages through the fip-iop-gw, when to call it, how the fip-core gives it keys and its list of linked AAs, and how the fip-iop-gw is configured |

All identifiers in examples are illustrative.

## Changes needed in the fip-core

To work with the fip-iop-gw, the fip-core needs the changes below. "Yes" means needed in production.

| # | Change in the fip-core | Needed | Section |
|---|---|---|---|
| 1 | Call the fip-iop-gw's internal APIs (`/fip-sgw/*`) instead of the Direct APIs when the AA that sent the request (Origin-AA) is not directly connected to the FIP. Keep using the Direct APIs for directly connected participants. | Yes | 2, 3.3 |
| 2 | Send `Target-Entity` and `Correlation-Id` on every message call (section 3.3), `Core-Entity-Id` in multi-tenant mode while the fip-iop-gw serves more than one FIP, and `Authorization` with the internal API token when configured. Optionally send `Preferred-Hop`, `Http-Retries`, `Route-Retries` and the fip-core's own `x-jws-signature`. | Yes | 3.4 |
| 3 | Create a non-empty correlation id for each new flow, and keep it on every message of that flow. | Yes | 2 |
| 4 | Handle the responses: the Target's payload and signature; Target errors (with a payload, or a status with an empty body); errors from the fip-iop-gw (`IOP-Gw-Error: true`, for example `503 AllRoutesUnavailable`). | Yes | 3.6 – 3.10 |
| 5 | Implement the Direct API `POST /Accounts/link/reverify`, used by directly connected AAs. | Yes | 4.7 |
| 6 | Expose the `/fip-core/*` APIs (including `POST /fip-core/Accounts/link/reverify`) to receive messages from participants that are not directly connected. The payloads are those of the Direct APIs. | Yes | 4.3 – 4.5, 4.7 |
| 7 | Return `Correlation-Id` unchanged on every `/fip-core/*` message and Heartbeat response. | Yes | 4.6 |
| 8 | Check `Authorization` on every `/fip-core/*` call (the token the fip-iop-gw sends to the fip-core). | Recommended | 4.4, 7 |
| 9 | De-duplicate incoming messages on `txnid`: retries can deliver a message twice, and the fip-core must not process it twice; answer a repeat with `409 IdempotencyError`. | Yes | 4.5 |
| 10 | Serve the key endpoints `GET /fip-core/keys/signing` and `GET /fip-core/keys/decryption` over HTTPS, checking the key-fetch token. | Yes | 5.1 |
| 11 | Push new key sets to `/fip-sgw/keys/*` when keys rotate. | Recommended | 5.2 |
| 12 | Serve `GET /fip-core/linkedAAs` with the AAs the FIP is linked to. | Yes | 6.1 |
| 13 | Push the list to `/fip-sgw/linkedAAs` when it changes. | Recommended | 6.2 |
| 14 | Set the fip-iop-gw's configuration and provide its tokens, certificates and credentials before starting it. | Yes | 8 |
| 15 | Read `Core-Entity-Id` on every call from the fip-iop-gw (messages, Heartbeat, key pull, linkedAAs pull) and act for that entity. | Multi-tenant mode, when more than one FIP | Single-tenant and multi-tenant mode, 4.4, 5, 6 |
| 16 | In multi-tenant mode: give each FIP its own entity file, keys (with decryption key `kid`s not used by any other entity on the gateway), tokens and credentials. | Multi-tenant mode only | Single-tenant and multi-tenant mode, 8.6 |
| 17 | In multi-tenant mode, when the fip-iop-gw serves more than one FIP: put an application gateway in front of it that sets `Target-Id` from the URL on `/iop/Heartbeat` calls only (and removes any `Target-Id` sent by the caller), so that the heartbeat reaches the right FIP. | Multi-tenant mode, when more than one FIP | Single-tenant and multi-tenant mode |

## Single-tenant and multi-tenant mode

The fip-iop-gw runs in one of two modes, chosen with `multiTenant` in the main configuration file
(section 8). Changing the mode needs a restart.

| Item | Single-tenant mode (default) | Multi-tenant mode |
|---|---|---|
| Switch in the main file | `multiTenant: off` (or `false`), or not set | `multiTenant: on` (or `true`) |
| FIPs per fip-iop-gw | One | One or more |
| Where the FIP's settings are | All in the main file (sections 8.2, 8.3) | Common settings in the main file; each FIP's own settings in its entity file (sections 8.2, 8.3, 8.6) |
| `Core-Entity-Id` | Never sent to the fip-core; ignored if the fip-core sends it | Always sent to the fip-core; from the fip-core required while more than one FIP is loaded |
| `Target-Id` and application gateway | `Target-Id` is ignored; no application gateway is needed to set it | `Target-Id` used only on `/iop/Heartbeat`, set by the FIP's application gateway; needed while more than one FIP is loaded |

In both modes, an encrypted message received on `/iop` without a `kid` in the encrypted payload's
header is refused with `400 InvalidRequest`.

### Multi-tenant mode only

In multi-tenant mode one fip-iop-gw can serve **more than one FIP**. One or more fip-cores can connect
to the same fip-iop-gw, and one fip-core can send for several FIPs.

| Item | How it works |
|---|---|
| Configuration | Settings common to all FIPs are in the main configuration file. Each FIP has its own **entity file** with its entity id, keys, token service credentials, fip-core settings, internal API token, linked AAs and route preference (sections 8.2 and 8.6). Only entity files with `enable: true` are loaded. |
| Adding or removing a FIP | The fip-iop-gw reads the entity files again every minute (`entityRescanSeconds`, default 60): a new file adds a FIP, a changed file reloads it, and a removed file or `enable: false` removes it. No restart is needed. Changes to the main file need a restart. |
| Calls from the fip-core | A request names the FIP it is sent for with `Core-Entity-Id: <FIP entity id>`. The fip-iop-gw signs, sends and opens the reply as that FIP, and checks the internal API token against that FIP's token. **While more than one FIP is loaded, `Core-Entity-Id` is required**; without it, or with one that names no FIP loaded on the fip-iop-gw, the call is refused with `400 InvalidRequest`. With only one FIP loaded it is optional: a call without it is for that FIP, and a call with another id is refused. A fip-core that may later serve more than one FIP should always send it. |
| Calls to the fip-core | Every request (messages, Heartbeat, key pull, linkedAAs pull) carries `Core-Entity-Id`: the FIP the call is for, even when only one FIP is loaded (a fip-core serving one FIP may ignore it). Each FIP can have its own fip-core URL and token. Responses carry no `Core-Entity-Id`. |
| Which FIP a received message is for | The fip-iop-gw reads the `kid` in the encrypted payload's header and finds the FIP whose decryption key has that `kid`. A message without a `kid` is refused with `400 InvalidRequest`. A decryption key `kid` must therefore be used by **one FIP only** on a fip-iop-gw: a FIP whose `kid` is already used by another is not loaded. A reply to a call from the fip-core is opened only if its `kid` is one of that FIP's decryption keys; a reply without a `kid`, or with another FIP's `kid`, gives the fip-core `502 BadGateway`. |
| Error replies to other participants | Some errors on `/iop` are found before the fip-iop-gw knows which FIP a call is for (for example a wrong api-key, a message without a `kid`, or no FIP loaded). With only one FIP loaded, these errors are signed by that FIP. With no FIP, or more than one, loaded, they are sent unsigned and without `errorSource`. Every other error is signed by the FIP the call is for. |
| No FIP loaded | The fip-iop-gw still starts. `/iop` calls get `503 ServiceUnavailable` and calls from the fip-core `400 InvalidRequest`. |

**`/iop/Heartbeat` and `Target-Id`.** A heartbeat has no encrypted payload, so the fip-iop-gw cannot find
the FIP from a `kid`. `Target-Id` is used only on a `/iop/Heartbeat` addressed to the FIP. When the
fip-iop-gw serves more than one FIP, the FIP's own application gateway (for example a reverse proxy)
in front of the fip-iop-gw must, for `/iop/Heartbeat` only, set `Target-Id: <FIP entity id>` from the
URL the call arrived on, for example one URL per FIP, published as that FIP's `baseurl` in the
Central Registry. It must remove any `Target-Id` sent by the caller first.

| Case | Result |
|---|---|
| More than one FIP loaded, heartbeat without `Target-Id` | `400 InvalidRequest` |
| More than one FIP loaded, `Target-Id` names no FIP loaded on the fip-iop-gw | `400 InvalidRequest` |
| Only one FIP loaded | `Target-Id` is not needed: the heartbeat is for that FIP, and the fip-iop-gw calls its fip-core with that FIP's `Core-Entity-Id` |
| Any other `/iop` call | The fip-iop-gw ignores `Target-Id`: it finds the FIP from the `kid` |

Other participants never send this header.

## 1. Terminology

| Term | Meaning |
|---|---|
| fiu-core | The FIU's own application as it is today: the system that sends consent and FI requests and receives notifications. |
| aa-core | The AA's own application as it is today. |
| fip-core | The FIP's own application as it is today. |
| fiu-iop-gw, aa-iop-gw, fip-iop-gw | The IOP Gateway, run by the FIU, AA or FIP in front of its core. It handles the IOP security (signatures, encryption) and routing. |
| Internal APIs | The APIs the fip-iop-gw offers to the fip-core: `/fip-sgw/*`. |
| Target | The participant that finally receives a message. |
| Initiator | The participant that created a message (the first sender of a flow). |
| Correlation-Id (`correlationId`) | The id of one flow, in **standard UUID format** (RFC 4122, for example `9a1c6e2f-4b7d-4e8a-a3c5-1f0b2d7e6c94`). The Initiator creates it; it stays the same on every message of the flow and is never created by the IOP Gateway. The fip-core sends it in the `Correlation-Id` header; the IOP message carries it as `correlationId`. |
| Route (hop) | The AA that carries a message to a Target that is not directly connected. |
| Connected-AA | An AA directly connected to an FIU. It carries messages between the FIU and other AAs. |
| Inter-AA | An AA directly connected to a FIP. It carries messages between the FIP and other AAs. |
| Customer-AA / Origin-AA | The AA that holds the customer's consent (Customer-AA, towards FIUs) / that sends requests to a FIP (Origin-AA). |
| linkedAAs | The AAs the FIP is linked to: the only AAs the fip-iop-gw uses as routes (section 6). |
| AIG | AA Interoperability Graph, published by the Central Registry: which AAs can reach which participant. |
| Direct APIs | The existing ReBIT APIs as of today (for example `/Consent`, `/FI/request`, `/FI/Notification`), which participants call on each other when they are directly connected. The IOP Gateway carries exactly the same payloads. |
| ReBIT specifications | The AA ecosystem API specifications that define the Direct APIs. |

## 2. When to call the fip-iop-gw

| Situation | Does the fip-core call the fip-iop-gw? |
|---|---|
| The AA is **directly connected** to the FIP | **No.** The fip-core calls that AA's Direct APIs. |
| The AA is **not directly connected** to the FIP | **Yes.** The fip-core calls the fip-iop-gw (`/fip-sgw/*`). The fip-iop-gw sends the message through one of the FIP's Inter-AAs. |
| An AA that is not directly connected sends a request | **No call needed.** The fip-iop-gw receives it and calls the fip-core (`/fip-core/*`), see section 4. |

**Every message must carry a correlation id.**

- All AA ecosystem participants must send a non-empty `correlationId` in every IOP message.
- The Initiator creates it for the flow. It stays the same on every message of that flow.
- It must be in standard UUID format (section 1).
- The fip-iop-gw never creates one. It refuses a message without one, or with one that is not a UUID, with `400 InvalidRequest`.
- When the fip-core sends through the fip-iop-gw, the mandatory `Correlation-Id` header (section 3.4)
  provides it.

## 3. Sending messages through the fip-iop-gw

### 3.1 Who calls

| Caller | Callee | Connection |
|---|---|---|
| fip-core | fip-iop-gw | The fip-iop-gw's internal APIs (`/fip-sgw/*`). HTTPS always; plain HTTP as well if the fip-iop-gw is configured with an HTTP listener. |

### 3.2 How it works

**Sending the request.** For each call, the fip-iop-gw:

1. **Signs the payload.** If the fip-core sends its own `x-jws-signature` (RFC 7797), the fip-iop-gw
   checks it first. The fip-iop-gw then signs the payload with the FIP's signing key: the signature inside
   the encrypted payload is a standard JWS (RFC 7515), so the fip-core's RFC 7797 signature is not
   carried in it.
2. **Encrypts** the signed payload for the Target.
3. **Builds the IOP request** around the encrypted payload (`ver`, `timestamp`, `txnid`,
   `correlationId`, `Target`, `encryptedPayload`) and **signs it**. The request carries only `Target`;
   the route sets `Initiator` when it forwards the request. Its `txnid` is **not** the
   payload's: it identifies the transaction between the fip-iop-gw and the route, a new one for each
   route.
4. **Chooses a route** (section 3.11) and sends the IOP request to that AA.

**Receiving the response.** When the answer comes back, the fip-iop-gw:

1. **Checks the signature of the Inter-AA** on the answer.
2. **Decrypts** the Target's encrypted reply (`encryptedPayload`, in success and error answers alike;
   the HTTP status tells them apart).
3. **Checks the Target's signature** on the reply.
4. **Returns the Target's reply** to the fip-core: the Target's payload, the Target's status and
   the Target's signature (`x-jws-signature`).

A Heartbeat has no encrypted payload: sending steps 1 and 2 are skipped, and the IOP request
(always `POST /iop/Heartbeat`) carries only the `Target`, without `encryptedPayload`. `/iop/Heartbeat` is only for a Target that is
not directly connected: a directly connected participant (for example the route itself) is
checked with the Direct API `GET /Heartbeat`.

### 3.3 APIs

| Method | Path | Caller | Callee | `Target-Entity` type | Same payload as the Direct API | Use |
|---|---|---|---|---|---|---|
| `POST` | `/fip-sgw/Consent/Notification` | fip-core | fip-iop-gw | `AA` | `/Consent/Notification` | Consent notification to the AA |
| `POST` | `/fip-sgw/FI/Notification` | fip-core | fip-iop-gw | `AA` | `/FI/Notification` | FI notification to the AA |
| `POST` | `/fip-sgw/Account/link/Notification` | fip-core | fip-iop-gw | `AA` | `/Account/link/Notification` | Account link notification to the AA |
| `GET` | `/fip-sgw/Heartbeat` | fip-core | fip-iop-gw | `AA` | `/Heartbeat` | Heartbeat towards the AA (no body) |

The Target (`Target-Entity`) is the **Origin-AA** (the AA that sent the original request).

### 3.4 Request headers

| Header | Mandatory | Value |
|---|---|---|
| `Authorization` | Yes, if the fip-iop-gw is configured with an internal API token for this FIP | `Bearer <internal API token>` (in multi-tenant mode, the token of the FIP named in `Core-Entity-Id`, or of the only FIP loaded). Without it (or with a wrong one) the call is refused with `400`. |
| `Core-Entity-Id` | Multi-tenant mode only: yes, while the fip-iop-gw has more than one FIP loaded; otherwise optional | Multi-tenant mode only; ignored in single-tenant mode. The entity id of the FIP the call is sent for. Missing (with more than one FIP loaded), empty, or not an entity loaded on the fip-iop-gw: refused with `400 InvalidRequest`. With one FIP loaded, a call without it is for that FIP, and a call with another id is refused. |
| `Target-Entity` | Yes | The final recipient, as compact JSON: `{"type":"<AA\|FIU\|FIP>","id":"<entity id>"}`. The type must match the API (section 3.3). The Target must be marked interop ready in the Central Registry. |
| `Correlation-Id` | Yes | The flow's correlation id, in standard UUID format (see section 1). It is carried in the IOP message and returned on every response. A missing value, or one that is not a UUID, is refused with `400 InvalidRequest`. |
| `x-jws-signature` | No | The fip-core's own detached JWS over the request body (RFC 7797 unencoded payload: protected header `{"alg": "RS256", "kid", "b64": false, "crit": ["b64"]}`, signed over the raw body), made with one of the FIP's registered signing keys. The fip-iop-gw checks it: if it does not verify, the call is refused with `400`. The fip-iop-gw signs the payload either way (section 3.2). |
| `Preferred-Hop` | No | The entity id of the AA the core prefers as the route. Used first only if it is an eligible route (section 3.11); otherwise ignored. |
| `Http-Retries` | No | How many times to retry the same route when it does not answer (no connection, or a timeout). An error answer from the route, `502`/`503`/`504` included, is not retried on that route. **`0` means: do not retry.** Default `2`; capped by the gateway (by default at `3`; a lower cap also lowers the default). Waits 200 ms, doubling up to 2 s, between retries. |
| `Route-Retries` | No | How many **other** routes to try after the first route fails (section 3.7). **`0` means: do not try another route.** Default `2`; capped by the gateway (by default at `2`; a lower cap also lowers the default). |

No other header is needed. `Content-Type` is not required.

### 3.5 Request body

- The request body is **exactly the same payload** the FIP would send to a directly connected
  participant in the matching Direct API call (column "Same payload as the Direct API" in section 3.3).
- Example: `POST /fip-sgw/FI/Notification` carries exactly the payload the FIP would send in the Direct API `/FI/Notification` call to an AA it is directly connected to.
- The body must contain `txnid`. Its `ver` is used only in the gateway's error bodies back to the core; the envelope sent on `/iop` always carries `gwApi.ver` (default `1.0.0`), never the payload's `ver`.
- A Heartbeat (`GET`) has no body.
- Retries and further routes resend the **same payload, with the same `txnid` in the payload**.
  A duplicate delivery is still possible, so every Target **must** de-duplicate on the payload's
  `txnid` (section 4.5).

### 3.6 Response body

What the core receives depends on what comes back from the Inter-AA. Section 3.7 shows how each answer is handled.

| Outcome | Status | Body |
|---|---|---|
| The Target answered (success or error) | The Target's status | **Exactly the same payload** the Target returns in the matching Direct API call, as the Target signed it (decrypted by the gateway). |
| The Target answered an error without a payload | The Target's status (passed on by the Inter-AA) | Empty. |
| Every route failed | `503` | An `ErrorResponse` with `errorCode` `AllRoutesUnavailable` (section 3.9). |
| The fip-iop-gw refused the call | 400, 404, 405, 413, 500, 502, 503 or 504 | An `ErrorResponse` (section 3.9). |

### 3.7 How the gateway handles an error from the Inter-AA

This applies only when the Inter-AA answers with an error (status `4xx` or `5xx`). Success
answers (`2xx`, `3xx`) are opened and passed on as in section 3.6.

| Payload from the Inter-AA | `encryptedPayload` in the payload | `errorCode` in the payload | What the fip-iop-gw does | Status to the core | Body to the core | `IOP-Gw-Error` |
|---|---|---|---|---|---|---|
| Yes | Yes | Any | Answers the core | The Inter-AA's status | The Target's error payload (decrypted), with the Target's signature | Not set |
| Yes | No | `IopDownstreamError` | Answers the core | The Inter-AA's status | Empty | Not set |
| Yes | No | Anything else | Tries another route (see below); if every route fails, answers the core | `503` | Generated: `errorCode` `AllRoutesUnavailable` | `true` |
| No | No | None | Tries another route (see below); if every route fails, answers the core | `503` | Generated: `errorCode` `AllRoutesUnavailable` | `true` |

- **Another route** is tried within the limits of section 3.11: up to `Route-Retries`
  other routes. The same route is first retried (up to `Http-Retries` times) only when it
  did not answer at all; an error answer, `502`, `503` or `504` included, moves to the next
  route at once.
- When the Inter-AA does not answer at all (no connection, or a timeout), it is handled like the
  last row.
- `IopDownstreamError` without `encryptedPayload` means the Inter-AA reached the Target, but the Target
  answered an error without a payload. Another route would reach the same Target, so the
  gateway does not try one.

### 3.8 Response headers

| Header | Present | Value |
|---|---|---|
| `x-jws-signature` | When the Target answered with a payload | **The Target's** detached JWS over the body, taken from the Target's signed payload: a standard detached JWS (RFC 7515, base64url-encoded payload), **not** RFC 7797. Already checked by the gateway; the core may store it as proof of what the Target sent. Checking it is optional: to check it, verify RS256 over `BASE64URL(header) + "." + BASE64URL(body)` with the other party's signing key from the Central Registry, not with an RFC 7797 verifier. Never present on an empty body or on an error generated by the gateway. |
| `Correlation-Id` | Always (when the request carried one) | The value the core sent. |
| `Forwarding-Hop` | When the answer came through a Inter-AA | The entity id of the Inter-AA that carried the call. Not present when every route failed. |
| `IOP-Gw-Error` | Only on errors generated by the fip-iop-gw | `true`. The body is then the gateway's `ErrorResponse` (section 3.9). Without this header, an error came from the Target, through the Inter-AA. |
| `Allow` | On `405` | The method the API accepts. |

No `Content-Type` is sent.

### 3.9 Error codes

Errors generated by the fip-iop-gw itself carry `IOP-Gw-Error: true` and have this body (not signed):

```json
{
  "ver": "2.0.0",
  "txnid": "3f2b8c1e-7d4a-4c9e-9b1f-2a6d5e8c4b71",
  "timestamp": "2026-11-07T11:33:34.509Z",
  "errorCode": "InvalidRequest",
  "errorMsg": "Target-Entity header must be {\"type\":...,\"id\":...}"
}
```

- `ver` and `txnid` come from the request body. `ver` defaults to the gateway's configured
  version. For a Heartbeat, `txnid` is the one the gateway created for the call.
- `errorMsg` explains the specific cause.

| Status | `errorCode` | When |
|---|---|---|
| `400` | `InvalidRequest` | `Target-Entity` missing, invalid or of the wrong type; the Target is not registered or not marked interop ready; `Correlation-Id` missing or not in standard UUID format; `Http-Retries` or `Route-Retries` not a non-negative number; the body is not a JSON object with `txnid`; the core's `x-jws-signature` does not verify; no interop-ready linked AA can reach the Target |
| `400` | `InvalidSecurity` | The internal API token is missing or wrong (when one is configured) |
| `404` | `InvalidURI` | The API is not available for the FIP |
| `405` | `InvalidRequest` | Wrong HTTP method (see `Allow`) |
| `413` | `InvalidRequest` | The request body is too large |
| `500` | `InternalError` | The gateway cannot sign the payload or encrypt it for the Target (for example, no encryption key published for the Target) |
| `502` | `BadGateway` | The AIG is not available; the answer of the Inter-AA has an invalid signature, cannot be decrypted, or is malformed (in multi-tenant mode, a reply whose `kid` is missing or is not that FIP's cannot be decrypted) |
| `400` | `SignatureDoesNotMatch` | The Target's signature on the reply does not verify |
| `503` | `AllRoutesUnavailable` | Every route failed: no Inter-AA answered, or each answered an error that is not from the Target (section 3.7) |
| `400` | `InvalidRequest` | Multi-tenant mode only: `Core-Entity-Id` missing while more than one FIP is loaded, empty, or not an entity loaded on the fip-iop-gw |
| `503` | `ServiceUnavailable` | The gateway is not ready yet: registry, keys or linkedAAs not loaded, or access token unavailable |
| `504` | `GatewayTimeout` | The core's request was cancelled while the gateway waited to retry |

### 3.10 Error examples

**1. The fip-iop-gw rejects the call** — for example, `POST /fip-sgw/FI/Notification` with a Target (`aa-test-002`) that is
not marked interop ready. No route is used.

```http
HTTP/1.1 400 Bad Request
Correlation-Id: 9a1c6e2f-4b7d-4e8a-a3c5-1f0b2d7e6c94
IOP-Gw-Error: true

{
  "ver": "2.0.0",
  "txnid": "3f2b8c1e-7d4a-4c9e-9b1f-2a6d5e8c4b71",
  "timestamp": "2026-11-07T11:33:34.509Z",
  "errorCode": "InvalidRequest",
  "errorMsg": "Target is not interop ready"
}
```

**2. The Inter-AA rejects the call** — for example, the Inter-AA (`aa-test-001`) answers `400`
with `errorCode` `InvalidRoute` (it cannot route to the Target). The gateway tries the other
routes allowed by `Route-Retries`. When none is allowed or left, every route has failed.
`InvalidRoute` is the code the IOP Gateway uses when, as a hop, it cannot route to the Target. **It is not yet confirmed as a ReBIT IOP error code.**


```http
HTTP/1.1 503 Service Unavailable
Correlation-Id: 9a1c6e2f-4b7d-4e8a-a3c5-1f0b2d7e6c94
IOP-Gw-Error: true

{
  "ver": "2.0.0",
  "txnid": "3f2b8c1e-7d4a-4c9e-9b1f-2a6d5e8c4b71",
  "timestamp": "2026-11-07T11:33:34.509Z",
  "errorCode": "AllRoutesUnavailable",
  "errorMsg": "no route could deliver the call (1 tried)"
}
```

**3. The Target returns an error without a body** — for example, `POST /fip-sgw/Consent/Notification` and the Target
(`aa-test-002`) answers `500` with no payload. The Inter-AA (`aa-test-001`) answers `IopDownstreamError`
without `encryptedPayload`. The core receives the status with an **empty body**. This answer is final:
the gateway does not retry it or try another route.

```http
HTTP/1.1 500 Internal Server Error
Correlation-Id: 9a1c6e2f-4b7d-4e8a-a3c5-1f0b2d7e6c94
Forwarding-Hop: aa-test-001
```

**4. The Target returns an error** — for example, `POST /fip-sgw/Consent/Notification` and the Target (`aa-test-002`) answers `400`
with an error payload. The core receives **the Target's own error payload**, exactly as the
Target signed it, with the Target's status and signature. Its content is defined by the Target.

```http
HTTP/1.1 400 Bad Request
x-jws-signature: <the Target's detached JWS over the body>
Correlation-Id: 9a1c6e2f-4b7d-4e8a-a3c5-1f0b2d7e6c94
Forwarding-Hop: aa-test-001

{
  "ver": "2.0.0",
  "txnid": "3f2b8c1e-7d4a-4c9e-9b1f-2a6d5e8c4b71",
  "timestamp": "2026-11-07T11:33:34.509Z",
  "errorCode": "InvalidRequest",
  "errorMsg": "FI request is invalid for the consent"
}
```

### 3.11 How the route is chosen

The fip-core does not need to choose a route. The fip-iop-gw does it as follows.

**Which AAs can be a route** — an AA is eligible only if **all** of these hold:

- It is in the FIP's **linkedAAs** (section 6).
- The **AIG** says it can reach the Target. The fip-iop-gw uses the AA graph (`GET /v1/aig/aa`). It lists only AAs and the AAs each is linked to (no FIUs or FIPs); an AA qualifies if the AIG links it to the Target AA, in either direction. It loads the AIG from the
  Central Registry at start-up and every 6 hours by default, with its own access token, and keeps a copy.
- It is marked interop ready in the Central Registry.
- It has a base URL (`baseurl`) in the Central Registry, and the fip-iop-gw has an api-key to send to it.
- It is not the Target itself, Heartbeat included.

The **Target** must also be marked interop ready in the Central Registry; otherwise the call is
refused with `400 InvalidRequest` before any route is chosen.

**In which order the routes are tried:**

1. The core's `Preferred-Hop`, if it is eligible.
2. The gateway's **hop-preference policy** (`hopPreference.interAAs`), in the configured order.
3. The other eligible AAs, in **random order** (this spreads the load across them).

**How many routes and retries:** the first route, plus up to `Route-Retries` other routes.

| Inter-AA's answer | Retry the same route | Try the next route |
|---|---|---|
| No answer (no connection, or a timeout) | Yes, up to `Http-Retries` | Yes, up to `Route-Retries` |
| Any error not from the Target, `502`/`503`/`504` included (for example `400 InvalidRoute`\*) | No | Yes, up to `Route-Retries` |
| An error with `encryptedPayload`, or with `IopDownstreamError` | No | No (the answer goes to the core, section 3.7) |
| Success | No | No |

"Not from the Target" means: no `encryptedPayload` in the payload, and `errorCode` is not
`IopDownstreamError` (section 3.7).

\* `InvalidRoute` is the code the IOP Gateway uses when, as a hop, it cannot route to the Target: the Target is unknown to the hop, or is not linked to the hop AA. Linked means: an FIU Target lists the hop AA as a Connected-AA in the AIG; a FIP Target lists the hop AA as an Inter-AA in the AIG; an AA Target is in the hop AA's linkedAAs. The hop then does not call the Target. If the hop cannot check this (its AIG is not loaded), it answers `503 ServiceUnavailable`; both answers lead to the next route. **It is not yet confirmed as a ReBIT IOP error code.**

### 3.12 Retries

The fip-iop-gw retries a call from the fip-core as follows.

| | |
|---|---|
| Sends to | A Inter-AA (`/iop`), chosen as in section 3.11 |
| Retries the same route | `Http-Retries` header: default 2, capped by the gateway (by default at 3; a lower cap also lowers the default) |
| … when | The Inter-AA does not answer (no connection, or a timeout). An error answer from the Inter-AA, `502`/`503`/`504` included, is never retried on the same route |
| Tries another route | `Route-Retries` header: default 2, capped by the gateway (by default at 2; a lower cap also lowers the default). After the retries when the Inter-AA does not answer; at once on any error from the Inter-AA that is not from the Target (for example `503` or `400 InvalidRoute`) |
| Never retries | Success; an answer with `encryptedPayload` (the Target's error); `IopDownstreamError` without `encryptedPayload` |
| Wait between attempts | 200 ms, doubling, at most 2 s |
| Most sends per call (defaults) | (1 + 2 routes) × (1 + 2 retries) = 9 |
| When all attempts fail | The fip-core gets `503 AllRoutesUnavailable` with `IOP-Gw-Error: true` |

**Received in response to an `/iop/*` API from the Inter-AA**

| StatusCode | ErrorCode | EncryptedPayload | Inference | RetryHttp | RetryRoute |
|---|---|---|---|---|---|
| — (no response) | — | — | The Inter-AA could not be reached, or did not answer in time | Yes, up to `Http-Retries` | Yes, after the retries |
| `2xx`, `3xx` | — | — | Success: the Target's answer. The fip-core gets the Target's payload, status and signature | No | No |
| Any `4xx`/`5xx` | Any | Present | The Target answered with an error. The fip-core gets the Target's error payload, status and signature | No | No |
| `4xx` | `IopDownstreamError` | Absent | The Target answered `4xx` without a payload. The fip-core gets the same status with an empty body | No | No |
| `5xx` | `IopDownstreamError` | Absent | The Target failed (`5xx` without a payload), or the Inter-AA could not reach it (`502`) or got no answer in time (`504`). Every route leads to the same Target. The fip-core gets the same status with an empty body | No | No |
| `502`, `503`, `504` | Other than `IopDownstreamError`, or none | Absent | The Inter-AA itself is unavailable | No | Yes, at once |
| `400` | `InvalidRoute`\* | Absent | The Inter-AA cannot route to the Target | No | Yes, at once |
| Any other `4xx`/`5xx` | Other than `IopDownstreamError`, or none | Absent | The Inter-AA refused the call, or failed | No | Yes, at once |

- **StatusCode:** the HTTP status code of the Inter-AA's response.
- **ErrorCode:** the `errorCode` set by the Inter-AA.
- **EncryptedPayload:** the `encryptedPayload` field: the Target's encrypted answer, forwarded by the Inter-AA.
- **RetryHttp:** whether the same route is retried. **RetryRoute:** whether a different route is tried.
- When every route has failed, the fip-core gets `503 AllRoutesUnavailable` with `IOP-Gw-Error: true`.

\* See the note in section 3.11.

1. **Errors from beyond the Inter-AA are final.** `IopDownstreamError` without `encryptedPayload` means the
   Target could not be reached, or answered an error without a payload. Every route leads to the
   same Target, so the fip-iop-gw neither retries nor tries another route.
2. **Every resend carries the same payload and `correlationId`.** The payload's `txnid` stays the
   same; the IOP request's own `txnid` is the same on retries of one route and new for each
   route. Every Target, including the fip-core, **must** de-duplicate on the payload's `txnid`.
   A Target answers a repeated `txnid` with `409 IdempotencyError`, so after a lost answer the
   fip-core may receive `409 IdempotencyError` instead of the response to the first copy.
3. **Fit within the fip-core's own timeout.** One call can take up to
   (1 + `Route-Retries`) × (1 + `Http-Retries`) × (forwarding timeout + 2 s): about 4.8 minutes
   with the defaults (3 × 3 × 32 s), and about 6.4 minutes at the gateway's caps (3 × 4 × 32 s).
   Choose `Http-Retries` and `Route-Retries` so that this fits the fip-core's HTTP client timeout
   for the internal APIs; for example, with a 60 s timeout, send `Http-Retries: 0` and
   `Route-Retries: 0` (one attempt, at most 32 s).

## 4. Receiving messages from the fip-iop-gw

### 4.1 Who calls

| Caller | Callee | Connection |
|---|---|---|
| fip-iop-gw | fip-core | `<fip-core base URL>/fip-core/<api>`, as set in the gateway configuration (HTTPS or plain HTTP). Expose these endpoints only to the fip-iop-gw. |

| Message comes from | `Initiator-Entity` |
|---|---|
| An Origin-AA, delivered by one of the FIP's Inter-AAs | `{"type":"AA","id":"<Origin-AA id>"}` |

### 4.2 How it works

For IOP calls addressed to the FIP, the fip-iop-gw:

1. **Checks the calling AA** (its api-key and its signature on the message).
2. **Decrypts** the payload.
3. **Checks the Initiator's signature** on the payload.
4. **Calls the fip-core** with the plaintext payload (section 4.3).
5. **Signs and encrypts the fip-core's response** for the Initiator and returns it through the
   route.

### 4.3 APIs the fip-core must expose

| Method | Path | Caller | Callee | Same payload as the Direct API | Called for |
|---|---|---|---|---|---|
| `POST` | `/fip-core/Accounts/discover` | fip-iop-gw | fip-core | `/Accounts/discover` | Account discovery |
| `POST` | `/fip-core/Accounts/link` | fip-iop-gw | fip-core | `/Accounts/link` | Account linking |
| `POST` | `/fip-core/Accounts/link/verify` | fip-iop-gw | fip-core | `/Accounts/link/verify` | Account link verification |
| `POST` | `/fip-core/Accounts/link/reverify` | fip-iop-gw | fip-core | `/Accounts/link/reverify` | Account link re-verification |
| `POST` | `/fip-core/Accounts/delink` | fip-iop-gw | fip-core | `/Accounts/delink` | Account delinking |
| `POST` | `/fip-core/Consent` | fip-iop-gw | fip-core | `/Consent` | Consent artefact |
| `POST` | `/fip-core/FI/request` | fip-iop-gw | fip-core | `/FI/request` | FI data request |
| `POST` | `/fip-core/FI/fetch` | fip-iop-gw | fip-core | `/FI/fetch` | FI data fetch |
| `POST` | `/fip-core/Consent/Notification` | fip-iop-gw | fip-core | `/Consent/Notification` | Consent notification |
| `GET` | `/fip-core/Heartbeat` | fip-iop-gw | fip-core | `/Heartbeat` | Heartbeat |

### 4.4 Request headers the fip-core receives

| Header | Mandatory | Value |
|---|---|---|
| `Authorization` | Yes, if the gateway is configured with a token for calls to the core | `Bearer <token>`. If a token is configured, the fip-core should reject calls without it or with a different value. |
| `Core-Entity-Id` | Multi-tenant mode only (always sent there) | The entity id of the FIP the call is for. Not sent in single-tenant mode. A fip-core serving one FIP may ignore it. |
| `Initiator-Entity` | Yes | The Initiator, as compact JSON `{"type":"…","id":"…"}`. |
| `Correlation-Id` | Yes | The flow's correlation id, copied unchanged from the IOP message (the gateway never creates one). |
| `Forwarding-Hop` | Yes | The entity id of the AA that delivered the call. |
| `x-jws-signature` | Yes, when there is a body | The Initiator's detached JWS over the body, taken from the Initiator's signed payload. It is a standard detached JWS (RFC 7515, base64url-encoded payload), **not** RFC 7797, because it is the Initiator's own signature. Already checked by the gateway; the core may store it as proof of what the Initiator sent. Checking it is optional: to check it, verify RS256 over `BASE64URL(header) + "." + BASE64URL(body)` with the other party's signing key from the Central Registry, not with an RFC 7797 verifier. |

The role api-key header of the calling AA and `Content-Type` are **not** sent to the core.

### 4.5 Request body

- The body is **exactly the same payload** the Initiator would send in the matching Direct API call
  (column "Same payload as the Direct API" in section 4.3): the exact bytes the Initiator signed.
- Example: `POST /fip-core/Accounts/discover` carries exactly the payload an AA sends in the Direct API `/Accounts/discover` call to a FIP.
- **Duplicates.** The same message can arrive more than once, with the same `txnid` in the
  payload, because gateways retry and try other routes. The fip-core **must** de-duplicate on the
  payload's `txnid`: a repeated `txnid` must not be processed again. Answer it with `409` and `errorCode`
  `IdempotencyError` (as in the ReBIT specification).
- A Heartbeat (`GET /fip-core/Heartbeat`, called when the fip-iop-gw receives `POST /iop/Heartbeat`) has no body and no `x-jws-signature`.

### 4.6 Response

- The response body is **exactly the same payload** the FIP returns in the matching Direct API call.
- Use the appropriate HTTP status. A status of 400 or above is an error; 2xx and 3xx are passed on as success.
- Respond within the gateway's configured core timeout (30 seconds by default).
- Heartbeat: return the status as JSON (for example `{"status":"UP"}`).

**Response headers**

| Header | Mandatory | Value |
|---|---|---|
| `Correlation-Id` | Yes | The value received in the request, unchanged. |
| `x-jws-signature` | No | The fip-core's own detached JWS over the response body (RFC 7797 unencoded payload: protected header `{"alg": "RS256", "kid", "b64": false, "crit": ["b64"]}`, signed over the raw body), made with one of the FIP's registered signing keys. If it is sent and does not verify, the Initiator receives `500 InternalError`. The gateway signs the response either way. |

`Content-Type` is not required.

**errorSource.** On an error reply (status `400` or above) the fip-iop-gw adds `errorSource`
`{"type": "FIP", "id": "<the FIP's id>"}` to the reply envelope, for errors from the fip-core and for
its own errors as Target. The fip-core does not set it.

**If the fip-iop-gw cannot use the response**, the Initiator receives this error instead:

| Status | `errorCode` | When |
|---|---|---|
| `500` | `InternalError` | The fip-core is unreachable, or its response is unreadable or larger than the gateway's limit |
| `500` | `InternalError` | The response has no `Correlation-Id`, or a different value |
| `500` | `InternalError` | The response carries an `x-jws-signature` that does not verify with the FIP's signing keys |
| `500` | `InternalError` | The gateway cannot sign or encrypt the response for the Initiator |

### 4.7 Account link re-verification

AAs re-verify the `linkRefNumber` for a given `customerAddress`, so that they can attest user
handles that already exist. The request and response payloads are defined in the FIP ReBIT API
specification.

| API | Implemented by | Called by | When |
|---|---|---|---|
| `POST /Accounts/link/reverify` (Direct API) | fip-core | An AA directly connected to the FIP | Always needed |
| `POST /fip-core/Accounts/link/reverify` | fip-core | fip-iop-gw | Needed when the fip-core works with the fip-iop-gw |
| `POST /iop/Accounts/link/reverify` | fip-iop-gw | An Inter-AA, on behalf of the Origin-AA | Served by the fip-iop-gw; the fip-core does not implement it |

How a re-verification reaches the fip-core through the fip-iop-gw:

| Step | Who | What |
|---|---|---|
| 1 | Origin-AA, through an Inter-AA | Sends `POST /iop/Accounts/link/reverify` to the fip-iop-gw, with the request encrypted in `encryptedPayload`. |
| 2 | fip-iop-gw | Checks the request, decrypts it, and calls `POST /fip-core/Accounts/link/reverify` with the decrypted payload: the same payload as the Direct API. |
| 3 | fip-core | Processes it and answers with the same payload as the Direct API response (section 4.6). |
| 4 | fip-iop-gw | Signs and encrypts the reply for the Origin-AA, and returns it through the Inter-AA. |

## 5. Key provisioning

The FIP's private **signing** keys (to sign messages and replies) and **decryption** keys (to
decrypt incoming messages) reach the fip-iop-gw in one of two ways, chosen in the gateway
configuration separately for each key type:

- **From the fip-core** (production): the fip-iop-gw pulls them (section 5.1), and the fip-core can push
  them (section 5.2).
- **Key files** mounted on the gateway: **for testing only** (section 8.1).

### 5.1 Key pull

| Caller | Callee | Connection |
|---|---|---|
| fip-iop-gw | fip-core | **HTTPS only.** The key base URL is set in the gateway configuration and can differ from the other core endpoints. |

| Method | Path | Caller | Callee | Returns |
|---|---|---|---|---|
| `GET` | `/fip-core/keys/signing` | fip-iop-gw | fip-core | The signing key set |
| `GET` | `/fip-core/keys/decryption` | fip-iop-gw | fip-core | The decryption key set |

- **Request headers:** only `Authorization: Bearer <key-fetch token>` (set in the gateway configuration;
  in multi-tenant mode, in that FIP's entity file). The fip-core must reject requests without it. In
  multi-tenant mode the request also carries `Core-Entity-Id` (the FIP whose keys are asked for).
- **When:** at start-up, then every hour by default, and every 30 seconds while the gateway has
  no keys of that type.
- **Response headers:** none are needed. The gateway reads only the status and the body.
- **Response body** (`200`):

```json
{
  "keys": [
    {
      "kid": "<kid>",
      "privateKey": "-----BEGIN PRIVATE KEY-----\n...\n-----END PRIVATE KEY-----\n",
      "active": true,
      "applied": "2026-11-01T00:00:00Z",
      "expiry": null
    }
  ]
}
```

| Field | Mandatory | Value |
|---|---|---|
| `kid` | Yes | Key id, unique in the set: the kid under which the public key is published in the Central Registry |
| `privateKey` | Yes | PEM, PKCS#8 or PKCS#1, RSA of at least 2048 bits |
| `active` | Yes | `true` to allow use; `false` to keep the key listed but unused |
| `applied` | Yes | From when the key may be used: RFC 3339 timestamp, or `YYYY-MM-DD` (00:00 UTC) |
| `expiry` | No | Until when the key may be used (same formats), after `applied`; `null` or absent for no expiry |

- The set is accepted only as a whole. If any entry is invalid, or the status is not `200`, the gateway keeps its current keys.

### 5.2 Key push

| Caller | Callee | Connection |
|---|---|---|
| fip-core | fip-iop-gw | **HTTPS only.** The fip-iop-gw's plain-HTTP listener, if any, refuses key push with `403`. |

| Method | Path | Caller | Callee | Use |
|---|---|---|---|---|
| `POST` | `/fip-sgw/keys/signing` | fip-core | fip-iop-gw | Replace the signing key set |
| `POST` | `/fip-sgw/keys/decryption` | fip-core | fip-iop-gw | Replace the decryption key set |

- The fip-core can replace a key set at once, without waiting for the next pull.
- **Request headers:** only `Authorization: Bearer <internal API token>`, when one is configured for the
  FIP. In multi-tenant mode also `Core-Entity-Id` (the FIP whose keys these are; optional with one FIP
  loaded).
- **Request body:** the same as the pull response (section 5.1).
- **Response headers:** none. Replies, success or error, are not signed.
- These endpoints exist only for a key type the gateway takes from the fip-core (in multi-tenant mode, for the FIP named in `Core-Entity-Id`); otherwise `404`.
- The next scheduled pull replaces the set again, so the fip-core's `GET` endpoints must return the
  same set.

| Status | `errorCode` | When |
|---|---|---|
| `400` | `InvalidRequest` | The key set is invalid (empty, duplicate or missing `kid`, a key that is not RSA of at least 2048 bits, missing or invalid `active` / `applied` / `expiry`). Multi-tenant mode only: `Core-Entity-Id` missing while more than one FIP is loaded, empty, or not loaded; or a decryption key `kid` already used by another entity on the fip-iop-gw. The current set is kept |
| `400` | `InvalidSecurity` | The internal API token is missing or wrong (when one is configured) |
| `403` | `InvalidSecurity` | Sent over plain HTTP: key push is accepted only over HTTPS |
| `404` | `InvalidURI` | The gateway does not take this key type from the fip-core (in multi-tenant mode, for the FIP named in `Core-Entity-Id`), or the path is for a gateway running in another `mode` (AA, FIU or FIP) |
| `405` | `InvalidRequest` | Not `POST` |
| `413` | `InvalidRequest` | The request body is too large |

**Examples**

Request: `POST /fip-sgw/keys/signing` with a current key and the next one. In multi-tenant mode the
request also carries `Core-Entity-Id: fip-test-001`.

```http
POST /fip-sgw/keys/signing
Authorization: Bearer <internal API token>

{
  "keys": [
    {
      "kid": "fip-test-001-sig-2026-10",
      "privateKey": "-----BEGIN PRIVATE KEY-----\n<base64 key data>\n-----END PRIVATE KEY-----\n",
      "active": true,
      "applied": "2026-10-01T00:00:00Z",
      "expiry": "2026-12-01T00:00:00Z"
    },
    {
      "kid": "fip-test-001-sig-2026-12",
      "privateKey": "-----BEGIN PRIVATE KEY-----\n<base64 key data>\n-----END PRIVATE KEY-----\n",
      "active": true,
      "applied": "2026-12-01",
      "expiry": null
    }
  ]
}
```

Success — each entry repeats the key's validity and adds `usable` (can it be used now). No key material is returned.

```http
HTTP/1.1 200 OK

{
  "keys": [
    {"kid": "fip-test-001-sig-2026-10", "active": true, "applied": "2026-10-01T00:00:00Z", "expiry": "2026-12-01T00:00:00Z", "usable": true},
    {"kid": "fip-test-001-sig-2026-12", "active": true, "applied": "2026-12-01T00:00:00Z", "expiry": null, "usable": false}
  ]
}
```

Error — an invalid set (the same `kid` twice). The current set is kept. (`ver` is the gateway's configured version; `txnid` is empty because a key set has none.)

```http
HTTP/1.1 400 Bad Request

{
  "ver": "1.0.0",
  "txnid": "",
  "timestamp": "2026-11-07T11:33:34.509Z",
  "errorCode": "InvalidRequest",
  "errorMsg": "key list: duplicate kid \"fip-test-001-sig-2026-10\""
}
```

Error — missing or wrong internal API token.

```http
HTTP/1.1 400 Bad Request

{
  "ver": "1.0.0",
  "txnid": "",
  "timestamp": "2026-11-07T11:33:34.509Z",
  "errorCode": "InvalidSecurity",
  "errorMsg": "invalid or missing internal API token"
}
```

### 5.3 How the gateway uses the keys

- A key is used only while `active` is `true`, from `applied` until `expiry`, checked at every
  use. Rotations can therefore be scheduled in advance.
- **Signing:** each signature uses one usable signing key **chosen at random**, with its `kid` in
  the signature header. Every key that can be usable must have its public key published.
- **Decryption:** every usable decryption key is tried, matched by the `kid` of the incoming
  message.
- With no usable signing key the gateway cannot send or answer messages; with no usable
  decryption key it cannot accept encrypted messages. Keep at least one key usable at all times.

### 5.4 Rotation order

| Key type | Order |
|---|---|
| Signing | 1. Publish the new public key in the Central Registry. 2. Wait for participants to pick it up (their registry refresh interval). 3. Add the new private key to the set, `applied` now or later. 4. Set `expiry` (or `active: false`) on the old key. |
| Decryption | 1. Add the new private key to the set first. 2. Publish the new public encryption key in the Central Registry. 3. Keep the old private key until participants have switched (at least their registry refresh interval). 4. Then set its `expiry` (or `active: false`). |

### 5.5 Security

- The fip-iop-gw keeps the keys **in memory only**. They are never written to its persistent cache,
  to disk, or to any temporary storage. After a restart it pulls them again.
- **Key pull and key push work only over HTTPS.** In single-tenant mode the gateway refuses an
  `http://` key URL at start-up; in multi-tenant mode it makes that FIP's entity file invalid (the FIP
  is not loaded and the error is logged). The plain-HTTP listener refuses key push.
- The fip-core must check the key-fetch token, serve the key endpoints only to the fip-iop-gw, and never
  log key material.

## 6. Linked AAs (linkedAAs)

The fip-iop-gw uses as routes only the AAs the FIP is linked to. The list reaches the gateway in one
of two ways, chosen in the gateway configuration:

- **From the fip-core** (production): the fip-iop-gw pulls the list, and the fip-core can push it. Both
  may use HTTP or HTTPS.
- **In the gateway configuration:** **for testing only** (section 8.1).

### 6.1 Pull

| Method | Path | Caller | Callee | Returns |
|---|---|---|---|---|
| `GET` | `/fip-core/linkedAAs` | fip-iop-gw | fip-core | The list of linked AAs |

- **Request headers:** only `Authorization: Bearer <token>` (set in the gateway configuration; in
  multi-tenant mode, in that FIP's entity file). In multi-tenant mode the request also carries
  `Core-Entity-Id` (the FIP whose list is asked for).
- **When:** at start-up, then every hour by default, and every 30 seconds while the gateway has
  no list. The gateway keeps the list in memory and in its persistent cache, so a restart can
  use the last list even if the fip-core is down.
- **Response** (`200`, no response headers needed):

```json
{
  "linkedAAs": [
    "aa-test-002",
    "aa-test-003"
  ]
}
```

- The list must not be empty and must not repeat an id. Otherwise the gateway keeps its current list.

### 6.2 Push

| Method | Path | Caller | Callee | Use |
|---|---|---|---|---|
| `POST` | `/fip-sgw/linkedAAs` | fip-core | fip-iop-gw | Replace the list |

- **Request headers:** only `Authorization: Bearer <internal API token>`, when one is configured for the
  FIP. In multi-tenant mode also `Core-Entity-Id` (the FIP whose list this is; optional with one FIP
  loaded).
- **Request body:** the same as the pull response.
- **Response:** `200` with the new list, no response headers. Errors:

| Status | `errorCode` | When |
|---|---|---|
| `400` | `InvalidRequest` | The list is empty or repeats an id. Multi-tenant mode only: `Core-Entity-Id` missing while more than one FIP is loaded, empty, or not loaded. The current list is kept |
| `400` | `InvalidSecurity` | The internal API token is missing or wrong (when one is configured) |
| `404` | `InvalidURI` | The gateway does not take the list from the fip-core (in multi-tenant mode, for the FIP named in `Core-Entity-Id`), or the path is for a gateway running in another `mode` (AA, FIU or FIP) |
| `405` | `InvalidRequest` | Not `POST` |
| `413` | `InvalidRequest` | The request body is too large |

In multi-tenant mode the request below also carries `Core-Entity-Id: fip-test-001`.

```http
POST /fip-sgw/linkedAAs
Authorization: Bearer <internal API token>

{
  "linkedAAs": [
    "aa-test-002",
    "aa-test-003"
  ]
}
```

## 7. Security notes

- The fip-iop-gw's internal APIs always run over HTTPS. A plain-HTTP listener can be added for the
  message APIs; use it only on a trusted network segment, since messages then travel
  unencrypted. Key push is never accepted there.
- If the fip-iop-gw is configured with an internal API token, the fip-core must send it on every call
  and keep it secret. Without a token, anyone who can reach the internal APIs can send messages
  as the FIP: restrict network access to them.
- Expose the `/fip-core/*` endpoints only to the fip-iop-gw, and configure a token for calls to the core
  so the fip-core can check `Authorization` on every call.
- Key endpoints: HTTPS only, check the key-fetch token, serve them only to the fip-iop-gw, never log
  key material.
- Multi-tenant mode only: with more than one FIP on one fip-iop-gw, give each FIP its own internal API token, key-fetch
  token and credentials file, so that one FIP's token cannot be used to send as another.
- Multi-tenant mode only: the application gateway in front of the fip-iop-gw must remove any `Target-Id` a caller
  sends, and set its own from the URL on `/iop/Heartbeat` only. The fip-iop-gw ignores `Target-Id` on every other `/iop` call,
  and on every call in single-tenant mode.

## 8. Configuring the fip-iop-gw before start-up

The fip-iop-gw runs in single-tenant mode unless the main configuration file sets `multiTenant: on`
(section "Single-tenant and multi-tenant mode"). Sections 8.2 and 8.3 show the single-tenant
configuration first, then the multi-tenant one.

### 8.1 Production and testing

Wherever the fip-iop-gw can take something either from an API or from its configuration, **use the
API in production**. The configuration alternative is **for testing only**.

| What | Production: from the API | Testing only: from the configuration |
|---|---|---|
| Participants, their keys and interop flags | The Central Registry | A list of entities with public key files |
| Which AAs can reach a Target (AIG) | The Central Registry's AIG APIs | A graph in the configuration |
| Linked AAs | The fip-core (section 6) | A list in the configuration |
| The FIP's signing and decryption keys | The fip-core (section 5) | Key files mounted on the gateway |
| Public keys of the api-key token issuer | The issuer's key URL (JWKS) | Public key files |
| The FIP's access token (api-key on `/iop` calls, bearer token for the Central Registry and AIG) | The Sahamati token service | A fixed api-key |

### 8.2 Production configuration

This is a production configuration for the fip-iop-gw in single-tenant mode (the default): one FIP,
all settings in one file, everything from the APIs. Replace the ids, URLs and file paths with the
FIP's own; the Central Registry, token service and issuer URLs are provided by Sahamati. All values
shown are illustrative.

```yaml
mode: FIP
multiTenant: off                       # default; single-tenant
logging:
  level: INFO
  audit: true                          # IOPGW_AUDIT record per request and response (no bodies)
  statsIntervalSeconds: 60             # IOPGW_STATS record with "|"-separated counts

# Public listener for /iop calls from other AAs (HTTPS)
listenAddr: ":8443"
tls:
  certFile: /etc/iopgw/tls/server.crt
  keyFile: /etc/iopgw/tls/server.key

self:
  id: fip-test-001                       # the FIP's entity id in the Central Registry
  signingKey:                          # from the fip-core (section 5)
    source: api
    token: "${IOPGW_KEYS_TOKEN}"
  decryptionKeys:                      # from the fip-core (section 5)
    source: api
    token: "${IOPGW_KEYS_TOKEN}"

# Access token from the Sahamati token service (section 8.5)
tokenService:
  baseUrl: https://iam.example.invalid/iam/v1
  path: /entity/token/generate        # access token
  credentialsFile: /etc/iopgw/secrets/credentials.json

# The fip-core
core:
  baseUrl: http://fip-core.internal:8080        # message calls (http or https)
  keysBaseUrl: https://fip-core.internal:8443   # key pull (https only)
  pathPrefix: /fip-core
  token: "${IOPGW_CORE_TOKEN}"                   # sent to the fip-core on every call
  timeoutSeconds: 30

# Checking the api-key of calling AAs
apiKey:
  mode: jwt
  senderIdClaim: azp
  issuer: https://token.example.invalid/auth/realms/sahamati
  issuerKeysUrl: https://token.example.invalid/auth/realms/sahamati/protocol/openid-connect/certs

jws:
  algorithm: RS256

# Participants, keys and interop flags: from the Central Registry
cr:
  source: api
  baseUrl: https://cr.example.invalid
  entityInfoPath: /v2/entityInfo

# AA Interoperability Graph: from the Central Registry
aigSource: api
aigBaseUrl: https://cr.example.invalid
aaAigPath: /v1/aig/aa                   # an AA's peer-AAs

# Internal APIs (/fip-sgw) for the fip-core
gwApi:
  listenAddr: "10.0.0.10:9443"         # internal interface only; always HTTPS
  tls:
    certFile: /etc/iopgw/tls/internal.crt
    keyFile: /etc/iopgw/tls/internal.key
  token: "${IOPGW_GWAPI_TOKEN}"      # the fip-core sends it as Authorization: Bearer
  maxRetries: 3                        # cap on Http-Retries
  maxRouteRetries: 2                   # cap on Route-Retries

# Linked AAs: from the fip-core (section 6)
linkedAAs:
  source: api
  token: "${IOPGW_LINKED_TOKEN}"

hopPreference:
  interAAs: [aa-test-002]              # tried first, in this order

forwarding:
  timeoutSeconds: 30

cache:
  dir: /var/lib/iopgw/cache
```

#### Multi-tenant production configuration

In multi-tenant mode the main file holds the settings common to all FIPs, and each FIP has its own
entity file (section 8.6). Compared with the single-tenant file above, the main file adds
`multiTenant: on`, `entityConfigPath` and `entityRescanSeconds`. The FIP's own settings move to the
entity file: `self` (as `entityId`, `signingKey` and `decryptionKeys`), `core`, `gwApi.token`,
`linkedAAs`, `hopPreference` and `tokenService.credentialsFile`. All values shown are illustrative.

```yaml
mode: FIP
multiTenant: on                        # multi-tenant: FIP settings in entity files
logging:
  level: INFO
  audit: true                          # IOPGW_AUDIT record per request and response (no bodies)
  statsIntervalSeconds: 60             # IOPGW_STATS record with "|"-separated counts

# Public listener for /iop calls from other AAs (HTTPS)
listenAddr: ":8443"
tls:
  certFile: /etc/iopgw/tls/server.crt
  keyFile: /etc/iopgw/tls/server.key

# Entity files: one file per FIP entity (section 8.6)
entityConfigPath: /etc/iopgw/entities
entityRescanSeconds: 60              # new, changed and removed entity files are picked up

# Access token from the Sahamati token service (section 8.5)
tokenService:
  baseUrl: https://iam.example.invalid/iam/v1
  path: /entity/token/generate        # access token

# Checking the api-key of calling AAs
apiKey:
  mode: jwt
  senderIdClaim: azp
  issuer: https://token.example.invalid/auth/realms/sahamati
  issuerKeysUrl: https://token.example.invalid/auth/realms/sahamati/protocol/openid-connect/certs

jws:
  algorithm: RS256

# Participants, keys and interop flags: from the Central Registry
cr:
  source: api
  baseUrl: https://cr.example.invalid
  entityInfoPath: /v2/entityInfo

# AA Interoperability Graph: from the Central Registry
aigSource: api
aigBaseUrl: https://cr.example.invalid
aaAigPath: /v1/aig/aa                   # an AA's peer-AAs

# Internal APIs (/fip-sgw) for the fip-core
gwApi:
  listenAddr: "10.0.0.10:9443"         # internal interface only; always HTTPS
  tls:
    certFile: /etc/iopgw/tls/internal.crt
    keyFile: /etc/iopgw/tls/internal.key
  maxRetries: 3                        # cap on Http-Retries
  maxRouteRetries: 2                   # cap on Route-Retries

forwarding:
  timeoutSeconds: 30

cache:
  dir: /var/lib/iopgw/cache
```

Entity file `/etc/iopgw/entities/fip-test-001.yaml` (one per FIP):

```yaml
entityId: fip-test-001                    # the FIP's entity id in the Central Registry
enable: true                         # only true loads the entity
signingKey:                          # from the fip-core (section 5)
  source: api
  token: "${IOPGW_KEYS_TOKEN}"
decryptionKeys:                      # from the fip-core (section 5)
  source: api
  token: "${IOPGW_KEYS_TOKEN}"

# Credentials for the Sahamati token service (section 8.5)
tokenService:
  credentialsFile: /etc/iopgw/secrets/fip-test-001/credentials.json

gwApi:
  token: "${IOPGW_GWAPI_TOKEN}"      # the fip-core sends it as Authorization: Bearer

# The fip-core
core:
  baseUrl: http://fip-core.internal:8080        # message calls (http or https)
  keysBaseUrl: https://fip-core.internal:8443   # key pull (https only)
  pathPrefix: /fip-core
  token: "${IOPGW_CORE_TOKEN}"                   # sent to the fip-core on every call
  timeoutSeconds: 30

# Linked AAs: from the fip-core (section 6)
linkedAAs:
  source: api
  token: "${IOPGW_LINKED_TOKEN}"

hopPreference:
  interAAs: [aa-test-002]              # tried first, in this order
```

### 8.3 Local testing configuration

**For local testing only.** This is the single-tenant file (the default). Here every item that
production takes from an API is set in the configuration file instead (section 8.1):

- **Participants and their public keys** (`cr.source: config`, `entities`) instead of the Central
  Registry.
- **The AIG** (`aigSource: config`, `aig`) instead of the AIG API.
- **Linked AAs** (`linkedAAs.source: config`, `linkedAAs.aas`) instead of `GET /fip-core/linkedAAs`.
- **The FIP's signing and decryption keys** (`source: file`) instead of the fip-core's key endpoints.
- **Api-keys** (`apiKey.mode: static`, `self.outboundApiKey`) instead of the token service and its
  issuer.
- **Routes preferred** (`hopPreference`), as in production.

Key files, peer public keys and TLS files are read from `./local/`. The api-keys and the internal
API token are environment variables: `IOPGW_OUTBOUND_API_KEY`, `IOPGW_GWAPI_TOKEN` and one
`IOPGW_TEST_..._API_KEY` per calling participant. All ids, addresses and values are illustrative.

```yaml
# LOCAL TESTING ONLY: everything below comes from this file, not from the APIs.
mode: FIP
multiTenant: off                       # default; single-tenant
logging:
  level: DEBUG
  audit: true
  statsIntervalSeconds: 60

listenAddr: "127.0.0.1:8443"           # /iop listener (HTTPS)
tls:
  certFile: ./local/tls/server.crt
  keyFile: ./local/tls/server.key

self:
  id: fip-test-001
  signingKey:                          # key file instead of the fip-core's key API
    source: file
    kid: fip-test-001-sig
    file: ./local/keys/fip-test-001-sig.pem
    active: true
    applied: "2026-11-01"
  decryptionKeys:                      # key files instead of the fip-core's key API
    source: file
    keys:
      - { kid: fip-test-001-enc, file: ./local/keys/fip-test-001-enc.pem, active: true, applied: "2026-11-01" }
  outboundApiKey: "${IOPGW_OUTBOUND_API_KEY}"   # fixed api-key towards other AAs (no token service)

core:
  baseUrl: http://127.0.0.1:8080       # the fip-core running locally
  pathPrefix: /fip-core
  timeoutSeconds: 30

apiKey:                                # fixed api-keys instead of the token issuer
  mode: static
  static:
    "${IOPGW_TEST_AA_002_API_KEY}": aa-test-002   # api-key the Inter-AA sends to this gateway

jws:
  algorithm: RS256

cr:
  source: config                       # participants from this file, not the Central Registry
entities:
  - id: aa-test-002                       # Inter-AA: the route
    type: AA
    baseUrl: https://127.0.0.1:9002
    signingPublicKeys:
      - { kid: aa-test-002-sig, file: ./local/peers/aa-test-002-sig.pub.pem }
    encryptionPublicKeys:
      - { kid: aa-test-002-enc, file: ./local/peers/aa-test-002-enc.pub.pem }
  - id: aa-test-003                       # Origin-AA: the Target (reached through aa-test-002)
    type: AA
    baseUrl: https://127.0.0.1:9003
    signingPublicKeys:
      - { kid: aa-test-003-sig, file: ./local/peers/aa-test-003-sig.pub.pem }
    encryptionPublicKeys:
      - { kid: aa-test-003-enc, file: ./local/peers/aa-test-003-enc.pub.pem }

aigSource: config                      # AIG graph from this file, not the AIG API
aig:
  aa:                                  # per AA: the AAs it is linked to (both directions count)
    - aa-test-002: [aa-test-003]

gwApi:                                 # internal APIs (/fip-sgw) for the fip-core
  listenAddr: "127.0.0.1:8444"         # always HTTPS
  httpListenAddr: "127.0.0.1:8081"     # plain HTTP for local calls (no key push)
  tls:
    certFile: ./local/tls/internal.crt
    keyFile: ./local/tls/internal.key
  token: "${IOPGW_GWAPI_TOKEN}"
  maxRetries: 3
  maxRouteRetries: 2

linkedAAs:
  source: config                       # list from this file, not the fip-core's API
  aas: [aa-test-002]

hopPreference:
  interAAs: [aa-test-002]

forwarding:
  timeoutSeconds: 30

cache:
  dir: ./local/cache
```

#### Multi-tenant local testing configuration

In multi-tenant mode the local test file is split in the same way as in production (section 8.2):
the main file is the single-tenant file above with `multiTenant: on`,
`entityConfigPath: ./local/entities` and `entityRescanSeconds: 60` added, and without `self`, `core`,
`gwApi.token`, `linkedAAs` and `hopPreference`. These move to the entity file, with
`outboundApiKey` at the top level of the entity file instead of `self.outboundApiKey`.

Entity file `./local/entities/fip-test-001.yaml`:

```yaml
entityId: fip-test-001                    # the FIP's entity id in the Central Registry
enable: true                         # only true loads the entity
signingKey:                          # key file instead of the fip-core's key API
  source: file
  kid: fip-test-001-sig
  file: ./local/keys/fip-test-001-sig.pem
  active: true
  applied: "2026-11-01"
decryptionKeys:                      # key files instead of the fip-core's key API
  source: file
  keys:
    - { kid: fip-test-001-enc, file: ./local/keys/fip-test-001-enc.pem, active: true, applied: "2026-11-01" }
outboundApiKey: "${IOPGW_OUTBOUND_API_KEY}"   # fixed api-key towards other AAs (no token service)

gwApi:
  token: "${IOPGW_GWAPI_TOKEN}"

core:
  baseUrl: http://127.0.0.1:8080       # the fip-core running locally
  pathPrefix: /fip-core
  timeoutSeconds: 30

linkedAAs:
  source: config                       # list from this file, not the fip-core's API
  aas: [aa-test-002]

hopPreference:
  interAAs: [aa-test-002]
```

### 8.4 What the FIP provides (production)

| Item | What it is | Who uses it |
|---|---|---|
| `IOPGW_GWAPI_TOKEN` | Internal API token | The fip-core sends it on every call to the internal APIs |
| `IOPGW_CORE_TOKEN` | Token for calls to the fip-core | The fip-iop-gw sends it on every `/fip-core/*` call; the fip-core checks it |
| `IOPGW_KEYS_TOKEN` | Key-fetch token | The fip-iop-gw sends it on key pull; the fip-core checks it |
| `IOPGW_LINKED_TOKEN` | Linked-AAs token | The fip-iop-gw sends it on `GET /fip-core/linkedAAs`; the fip-core checks it |
| TLS certificate and key (public) | For the `/iop` listener | Other AAs calling the fip-iop-gw |
| TLS certificate and key (internal) | For the internal APIs | The fip-core |
| Credentials file | The FIP's entity credentials for the Sahamati token service | The fip-iop-gw, to get the FIP's access token |

- **Single-tenant mode:** each token is an environment variable referenced from the main file. The
  fip-iop-gw does not start if a referenced variable is empty.
- **Multi-tenant mode:** each token is an environment variable referenced from the FIP's entity file.
  An empty referenced variable makes that entity file invalid: the FIP is not loaded and the error is
  logged (the gateway still starts). The tokens and the credentials file are per entity. With more
  than one FIP, use different environment variable names for each FIP, for example
  `IOPGW_GWAPI_TOKEN_FIP_TEST_002`.
- In both modes, `gwApi.token` and `core.token` are optional but recommended. Keep the tokens
  secret, and give each the same value on the fip-core's side.
- `hopPreference` lists the FIP's preferred routes, tried first in that order (section 3.11).
- `gwApi.maxRetries` and `gwApi.maxRouteRetries` cap `Http-Retries` and `Route-Retries`; a lower cap also lowers the default.
- `logging.audit` writes one JSON log record tagged `IOPGW_AUDIT` per request and per response
  (headers, lengths, ids, status and error code; never the body), and
  `logging.statsIntervalSeconds` one record tagged `IOPGW_STATS` per interval with
  `|`-separated counts. Both can be fetched from the gateway's logs by their tag.

### 8.5 Tokens

For the FIP (in multi-tenant mode, for each FIP), the fip-iop-gw gets the FIP's **access token** (the
regular token) from the Sahamati token service with the FIP's credentials file (section 8.4): `POST <tokenService.baseUrl><tokenService.path>`
(default `/entity/token/generate`; with `baseUrl` `https://api.sahamati.org.in/iam/v1`, production, or
`https://api.uat.sahamati.org.in/iam/v1`, UAT), with the form fields `id` and `secret`.

| Token | Used by the fip-iop-gw for |
|---|---|
| Access token | The role api-key `fip_api_key` on every `/iop` call the fip-iop-gw sends; the bearer token for the Central Registry and the AIG |

- FIPs do not get an IopToken: only AAs use it.
- Each token is cached, kept in the persistent cache, and refreshed on its own before it expires. If
  the access token is not available, `/iop` calls fail with `503 ServiceUnavailable`.
- **Received tokens.** The fip-iop-gw checks that the token on a received `/iop` call (`x-inter_aa_api_key`, from the Inter-AA)
  is an IopToken (claim `token_use: iop`) (only when api-keys are checked as JWTs, `apiKey.mode: jwt`, the production setting; static test api-keys are not checked); otherwise the call is refused with `400 InvalidSecurity`.
  The fip-core needs no change for this: the token is not passed to it (section 4.4). On the Direct
  APIs, which the fip-core serves itself, the fip-core must accept only a regular token as `aa_api_key` and
  refuse a token with `token_use: iop`.

### 8.6 Entity files (multi-tenant mode only)

This section applies only with `multiTenant: on`. In single-tenant mode there are no entity files: all
settings are in the main file (sections 8.2 and 8.3). With `multiTenant: off`, `entityConfigPath` and
`entityRescanSeconds` are ignored (a warning is logged).

Each FIP served by the fip-iop-gw has one entity file in the folder named by `entityConfigPath`
(sections 8.2 and 8.3). The fip-iop-gw reads every file ending in `.yaml` or `.yml` there (not
sub-folders), loads only those with `enable: true`, and reads the folder again every
`entityRescanSeconds` (default 60). An invalid file is skipped with an error in the log; a FIP
already loaded keeps its previous settings. Two files with the same `entityId`: only the one whose
name sorts first is used.

| Entity file setting | What it is |
|---|---|
| `entityId`, `enable` | The FIP's entity id in the Central Registry; `true` to load it |
| `signingKey`, `decryptionKeys` | Where the FIP's keys come from (section 5). Decryption key `kid`s must not be used by another FIP on the fip-iop-gw |
| `tokenService.credentialsFile` | The FIP's credentials for the token service (section 8.5) |
| `outboundApiKey` | Testing only: a fixed api-key instead of the token service |
| `aigToken` | Testing only: a fixed AIG token instead of the access token |
| `core` | The fip-core's URLs, path prefix, token and timeout for this FIP |
| `gwApi.token` | The internal API token the fip-core sends for this FIP |
| `linkedAAs`, `hopPreference` | The AAs this FIP is linked to (section 6) and its preferred routes (section 3.11) |

Every other setting, `mode` and `multiTenant` included, is in the main file and applies to every FIP. To add a
second FIP, add a second entity file, for example `fip-test-002.yaml`, with its own id, keys,
tokens and credentials file.
