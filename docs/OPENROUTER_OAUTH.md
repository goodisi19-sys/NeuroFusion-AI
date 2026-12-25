# OpenRouter browser-assisted connection (experimental)
 
Official provider documentation: [OAuth PKCE](https://openrouter.ai/docs/guides/overview/auth/oauth).
The provider explicitly documents localhost callbacks using arbitrary ports, S256 PKCE,
`state` echo, `POST https://openrouter.ai/api/v1/auth/keys` code exchange, 10-minute
code validity, optional key label/expiry, and encrypted mobile key storage. It documents
positive-only optional credit limits, so the app does **not** pretend to impose a zero
provider-side spend cap by supplying an unsupported limit=0 parameter.

## User flow
Manual cloud settings now offer "Подключить OpenRouter через браузер". A separate,
non-exported activity explains the consequences; user taps "Войти через браузер".
App opens official OpenRouter HTTPS auth page in system browser, not a WebView.
User signs in and approves (or denies) the key themselves. App never handles passwords,
automatically approves, buys credits, or enables cloud query disclosure by connecting.
The key is only saved locally after successful S256 code exchange, using existing
Android Keystore vault. If replacing a prior key, warn that replacement does not revoke
that key on the OpenRouter account. The user can delete the local key or revoke remote
keys in their OpenRouter account. OAuth key issuance is independent of request billing;
remaining free-usage and settlement checks are enforced separately per request.
No claim of zero unexpected provider spending outside this guarded app.

## Loopback and exchange
Use documented callback URL `http://localhost:<OS random port>/callback`, while
server binds explicitly to IPv4 `127.0.0.1` only. Provider docs give localhost, not a
guarantee that literal 127.0.0.1 URL is accepted. Android browser IPv6/localhost
resolution or HTTPS-only behavior may prevent callback; manual encrypted key entry
remains available as fallback. No public callback, no exported intent filter, no
remote server. `usesCleartextTraffic=false` remains unchanged; local server response
contains generic text without code, state, verifier or key, with no-cache/no-referrer
and strict CSP. The browser may retain code URL; S256 protects exchange from stolen code.

Cryptographic verifier/state generated separately with SecureRandom, 32 bytes each,
base64url without padding. Verifier stays in memory; no logs or persisted secret
session state. Listener accepts only exact GET callback, exact Host, matching state,
unique code/state query parameters, bounded HTTP request, max 20 attempts, 3-minute
listener deadline. Invalid callbacks do not exchange. First valid callback closes
listener; single code exchange via fixed HTTPS endpoint with JSON body, no auth bearer,
redirects, retries or second network exchange, bounded response/timeouts. Cancellation
closes sockets and cancels in-progress exchange; no automatic reconnect. Browser
backgrounding intentionally keeps short session alive; back/finish/rotation/destruction
cancels it; process death drops state and requires new flow. If user denies approval,
provider may omit state/redirect; cancel or timeout safely. Network is checked before
opening and exchange; no authorization network activity without explicit button click.

## Automatic model choice
`FreeModelSelector.choose(verifiedIds, measuredQuality)` selects from existing client's
verified, zero-price `:free` IDs only; optional trusted measured quality scores in [0,1]
are applied only for IDs actually in this table. Without quality data, stable lexical first
is a provisional unranked default, **not** a claim of best model. Cloud settings enabling
checkbox explicitly allows fetching public free-model catalog, and automatically preselects
one allowed model. User can override the selection. No model ID typing required.
Main adaptive-chat integration must use this selector on a fresh verified catalog obtained
with explicit metadata consent, show the selected ID before the per-query disclosure grant,
and call existing router. No automatic alternate-model fallback. If verified catalog is
empty, fail closed. No usage/network requests on default offline mode.

## Tests and limits
`OpenRouterPkceTest` verifies RFC S256 vector, random independent state/challenge, fixed
auth/endpoint URL, strict callback validation, actual localhost listener rejecting bad state
and accepting one correct code through fake exchange, no secret echo, timeout/cancel/offline,
transport payload/config checks, and free-model selection/unknown/paid exclusion. Tests use
mock keys and local sockets only. No live OpenRouter OAuth or API request has been made;
physical Android browser handoff/localhost and account verification remain to test with
real user authorization, ideally at final combined demo. Provider availability, account
eligibility, quota and local browser compatibility are not guaranteed. Manual key entry
remains fallback and no paid path is introduced.
