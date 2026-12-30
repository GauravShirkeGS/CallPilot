# CallPilot — notes for Claude

## Background
- CallPilot reads stock and option calls from a Telegram channel (and the owner's private bot), sizes them by risk and
  manages exits. **PAPER TRADING ONLY.**
- Java 17, Spring Boot 3.5, PostgreSQL, Flyway, JdbcTemplate. `core/` is plain Java (no Spring); `app/` is Spring.
- `reader/reader.py` (Telethon) logs in with the owner's own Telegram account and saves channel posts to
  `channel_post_event`. `ChannelWatcher` turns them into paper trades.
- On the old PC the bot and reader worked with the owner's own test channel. The real channel is not joined yet.
- Prices: simulated by default; live Angel One SmartAPI prices with `CALLPILOT_FEED=angelone` (added 27 Dec 2026,
  package `app/angel`: `AngelOnePriceFeed`, `LoginManager`, `AngelEndpoints` allowlist, `CallPilotCheck`, V4).
  Still paper trading. The owner switches to angelone; do not switch it for them.
- First live-price test: Monday 28 December 2026, 9:15 AM.
- Options (buying CE/PE only) were added on 24 Dec 2026: `OptionPostParser`, `ContractList`/`ContractBook`,
  `AngelContractBook` (Angel One public instrument file, downloaded daily after 08:30 into `data/`), migration V3.

## Final rules (owner's decision, 27 Dec 2026; replace all earlier account, risk, RISKY and exit rules)
- One account, SMALL, capital ₹15,000 (`callpilot.account`). total = 15,000 + net realised result; purse =
  min(15,000, total); the rest is "set aside". FULL is off (`full-enabled: false`; true refuses to start).
- 1 lot per trade, 1 open trade at a time, max 3 trades a day. Max risk ₹2,100 per trade (from the top for ranges
  and "++"), max loss ₹2,100 per day. Total ≤ ₹10,500 after a close: no new trades until RESUME (`app_state.paused`).
- NORMAL and RISKY traded, results kept apart by tag. BTST and commodities never traded. Stock calls and calls
  skipped by a limit are WATCH ONLY (1 lot, `watch_only`), never part of the account's results.
- Exits: T1 (main, sell all at target 1); STEP, PROTECT and LOCK (V8: stop to T1, then halfway steps, strictly
  below sells, last target sells all) compared in the background. After T1 the stop is never
  below the buy price. Only our live prices, never the channel's claims. Old rules FULL/HALF_TRAIL/TRAIL/MANUAL are
  gone (V7 CHECK).
- Entry tolerance: stocks 0.3%, options 1%, "160 ++" up to 2% above. All limits in `application.yml`.
- Dashboard: "My account" apart from "All channel calls" (per rule: net, win rate, average win/loss, biggest fall,
  `RuleReport`), then every channel post with understood / decision / reason (`channel_post_result`).
- Health (V10): `HealthMonitor` in core, `HealthRunner` in app (every 10 s, app alive_at, ready_day). Reader health
  only from `reader_heartbeat` (reader.py, every 30 s while Telegram answers). `scripts/start-callpilot.ps1` supervises
  both; test with `scripts/test-start-callpilot.ps1`; reader tests `reader/test_reader.py`.
- Lot comparison: `LotComparison` (core), dashboard only, from `finishedOptionCalls()`; column (a) of the account
  table must equal the real option result (checked, tested). Never changes a decision.
- Call details (V12 columns on trade_call): set in `accept`/`tryFill`/`applyPrice`; index levels from `IndexWatcher` into
  `IndexHistory`, information only (never a price). NULL = unknown.
- Reader (30 Dec 2026): `ReaderWords` (word lists from `callpilot.reader`, `ReaderProperties`; one-letter slips only
  when exactly one word fits; CE/PE exact), cleaning in `OptionPostParser.tokens`. Never guess a number.
  `core/ChannelReader` reads posts in order without trading (calls, missing parts within 60 s for every call style,
  `ChannelPostParser.Result.Incomplete`/`piece`/`parseJoined`); `ChannelHandler` acts on its output
  (`expire` called by ChannelWatcher), `PostLog.finish`; `TradingEngine.noteSlUpdate` records SL UPDATE, never
  follows it. Same option again (V18 `repeat_of`): `TradingEngine.acceptChannel`/`repeatCheck`, channel only.
  `JdbcStore.post` must read `wasNull()` right after `reply_to_id`.
- Deleted posts (V19): ChannelWatcher reads DELETE events; `ChannelHandler.deleted` → `PostLog.original`/`markDeleted`,
  `TradingEngine.onChannelDelete` (WAITING → cancelled, bought → kept); `trade_call.deleted_at`,
  `channel_post_result.deleted_at`; never remove anything. `core/DeletedCalls` for the dashboard.
  Channel score only from `TradingEngine.CHANNEL_LIVE_FROM` (28 Dec 2026); older history via `ChannelReader.callsByDay`.
- SAFE_LOCK (V20): `ExitRule.SAFE_LOCK` (startStop like OWN_SL_1), `Position.onPrice` (third → buy price, then LOCK
  steps, strict after T1). Main position opens with `call.rule.startStop`. Account switch only via
  `app_state.safe_lock_from` → `TradingEngine.setMainRuleFrom`/`mainRule()`; set to 31 Dec 2026 by V21 (owner approved 30 Dec).
- Candles: `AngelEndpoints.CANDLES` (allowlist now 4 paths), `angel/CandleClient`, `core/CandleReplay` (approximate,
  after the post only, stop first), `app/CallPilotCandles` (owner runs it; never run the real login yourself).
- Replay: `core/Replay`, page `/replay` (ReplayPage); no database changes.
- Channel price check (V16): `core/ClaimCheck`, `PostPrices` (JdbcStore), `TradingEngine.notePost`; tape from the
  post (`taping`). Page `/check` (CheckPage).
- Background tests (V15): `ExitRule.entryTest`, `ExitRule.startStop`; `TradingEngine.entryTests` opens
  ENTRY_ACTIVE/ENTRY_CROSS positions; `TradeCall.crossBelow` saved.
- Real money line: `core/RealMoneyLine` (display only, from `rules_from`).
- Paper rules (V14): `Settings.fitLots`/`floorStops`, maxDailyLoss 0 and maxTradesPerDay 0 = off (yml). Draft lowers
  the top to `TradeCall.maxBuy`; `planQty` is saved. Builder defaults stay the old rules (tests rely on them).
- Channel status (V13): `Claim.Activity` ACTIVE/WAIT/NOT_ACTIVE; `ChannelHandler.status` links (reply, else latest live
  call unless a newer call post); `TradingEngine.onChannelStatus`. NOT_ACTIVE sells the main trade only.
- Daily summary: `DailySummary` (core) + `SummaryRunner`, 15:35 once per trading day, late at next start (V11).
- Price tape (V9 `price_tick`): `PriceTape` in core, `JdbcPriceTape` writes batches on a background thread. Bought
  calls are taped until square-off, repeats skipped. `record()` must never block.
- Dry run: `CallPilotDryRun` (read-only connection, fresh engine per call, no prices, no Telegram).
  Expected: example posts 1-3 buy 1 lot (lot 20), post 4 refused as a commodity.

## Rules
- Paper trading only. Never add code that places, changes or cancels real orders, nor code for orders, GTT, funds,
  holdings or positions at a broker. Angel One: only login, logout, market data and the public instrument file.
  All Angel One paths live in `AngelEndpoints.ALLOWED`; `AngelHttp` refuses others; `OrderGuardTest` checks
  endpoints (not the word "position": the `Position` class is ours). No getProfile (personal data). No Angel One SDK.
- Angel One secrets come only from the environment variables `ANGEL_API_KEY`, `ANGEL_CLIENT_CODE`, `ANGEL_PIN`,
  `ANGEL_TOTP_SECRET`, which the owner sets in STS. Never ask for, read, print or log them, session tokens or TOTP
  codes; mask them in errors (`Secrets.mask`); never log HTTP bodies or headers. Never open `.env`, `*.session`,
  `*.launch` or the STS workspace, never list environment variables, and never run the real login: tests use fake
  credentials and a fake server.
- Never ask for, read, print or commit passwords, tokens, `.env` or `*.session` files. The owner types secrets in.
  (The owner once allowed copying the local DB login, without showing it, into `config/application.yml`. That file
  is git-ignored. This does not extend to other secrets.)
- Never guess an unclear message. Refuse it and say why.
- Use BigDecimal for money. Add new Flyway migrations, never edit old ones.
- Test every trading change and run `mvn test`. Commit after each feature.
- Show the owner the plan first and wait for approval. One step at a time; ask before installing anything.
- Before every commit, check every changed line (not only file names) for tokens and passwords. On 24 Dec 2026 a
  bot token typed into `src/main/resources/application.yml` was pushed to the public repo and had to be revoked.
  Secrets go only in `config/application.yml` (git-ignored) or environment variables.

## Live prices (facts checked 27 Dec 2026 in the official SmartAPI docs)
- Login `loginByPassword` (client code, PIN, TOTP); session until midnight. CallPilot logs in on market days from
  08:45 and logs out at 16:00. Only refused credentials count as failed logins; after 2, logins stop and
  `data/angel-login-blocked.txt` is saved; only a manual reset (delete it, or `CallPilotCheck --reset-login`) clears it.
- WebSocket 2.0 `wss://smartapisocket.angelone.in/smart-stream`, LTP mode, 51-byte little-endian messages, price in
  paise (int64 at byte 43). Exchange types: NSE 1, NFO 2, BSE 3, BFO 4. Max 3 connections, 1000 tokens.
- Quote `.../market/v1/quote/` mode FULL (last trade time, depth), rupees, 50 tokens per request.
- latest() empty after 30 s without updates or when disconnected; a new buy needs a trade within 60 s; exits of quiet
  contracts use the best bid. Not yet verified on the real server: stream `Authorization` format, quote
  `exchTradeTime` format, BFO on the quote (CallPilotCheck shows each).
- Waiting for the owner's approval before adding: the 2027 NSE/BSE holidays (NSE circulars CMTR78111 / FAOP78112,
  BSE notice 20261222-8). The BSE SENSEX/BANKEX rise to 0.0355% from 1 Jan 2027 is in `Charges` (BSE notice
  20261217-22); the owner asked to see its source.

## Where things are on this laptop
- Project (the one STS runs): `C:\Users\ASUS\Downloads\CallPilot\callpilot`, own git repo, remote
  `github.com/GauravShirkeGS/CallPilot`. STS workspace: `C:\Users\ASUS\Desktop\CP`.
  `Desktop\CallPilot` and `C:\Users\ASUS\git\CallPilot` are spare copies.
- `C:\Users\ASUS` is itself a git repo pointing at the SocietySetu remote: never commit CallPilot from there.
- Local DB login: `config/application.yml` (git-ignored, read by Spring Boot automatically). PostgreSQL 16 at
  `C:\Program Files\PostgreSQL\16`, database `callpilot`.
- Maven is not on PATH. Use `C:\Users\ASUS\.m2\wrapper\dists\apache-maven-3.9.16\...\bin\mvn` (`mvn -o test` works).
- Python 3.13; the reader's venv is `reader\.venv`. Open issue: the reader's `.env` needs a `DB_USER=` line.

## Angel One instrument file (checked 24 Dec 2026)
- `https://margincalculator.angelbroking.com/OpenAPI_File/files/OpenAPIScripMaster.json`, about 40 MB, no login.
- Strike stored ×100 (`"8200000.000000"` = 82000); expiry `"29DEC2026"`; `exch_seg` NFO / BFO;
  `instrumenttype` OPTIDX / OPTSTK. Take the expiry from the field, never from the BSE symbol. Lot sizes change by
  expiry (SENSEX 20 in Dec 2026, 25 from Jan 2027), so never hardcode them.
