# CallPilot

Reads stock and option calls from a private Telegram bot or a Telegram channel, sizes them by risk and manages the exit.
Options: buying CE and PE only, on index options (NIFTY on NSE F&O, SENSEX on BSE F&O, ...) and stock options.

**Paper trading only.** Prices are simulated (random) by default, or live from Angel One's SmartAPI with
`CALLPILOT_FEED=angelone` (section 6). There is no code that can place, change or cancel a real order. With simulated
prices the profit and loss say nothing about whether a call was good.

## 1. Create the Telegram bot

1. In Telegram, open **@BotFather**, send `/newbot` and copy the token.
2. You and your brother both open the new bot and press **Start**.

Turn on two-step verification in both Telegram accounts. Anyone who gets into them can control the app.

## 2. Create the database

You need Java 17 or newer, Maven and PostgreSQL. In `psql` as an admin (or use an existing local login, see below):

```sql
CREATE USER callpilot WITH PASSWORD 'choose-a-password';
CREATE DATABASE callpilot OWNER callpilot;
```

The tables are created when the app starts.

## 3. Run it

Set these environment variables (in IntelliJ: Run > Edit Configurations > Environment variables).
Never put the token in the code or in Git.

| Variable | Value |
|---|---|
| `TELEGRAM_BOT_TOKEN` | the token from BotFather |
| `TELEGRAM_ALLOWED_IDS` | your ID and your brother's, for example `111111,222222` |
| `DB_PASSWORD` | the database password |
| `DB_USER` | only if the database login is not `callpilot` |

For a local database you can instead put the login in `config/application.yml` in the project folder (Spring Boot
reads it automatically; Git ignores the `config/` folder):

```yaml
spring:
  datasource:
    username: 'your_user'
    password: 'your_password'
```

To find the IDs, start the app with only the token, and both send `/id` to the bot. Then add the IDs and restart.

```
mvn test
mvn spring-boot:run
```

The dashboard is at http://localhost:8080 and only opens on the same computer. It shows:

- **My account:** total, purse, set aside, today's result, trades and risk left; the account's trades; for each exit
  rule (T1, STEP, PROTECT, LOCK) the net result, win rate, average win, average loss and biggest fall; and NORMAL and RISKY
  apart.
- **All channel calls:** the watch-only calls with why they were not traded, and the same exit-rule table over every
  call followed (account and watch only, 1 lot each). Never part of the account's result.
- **Channel posts:** for every post, what was understood, the decision and the reason, or the channel's claimed
  result for an update.

## 4. Send a call

```
BUY TATASTEEL
ENTRY 150
SL 146
TARGET 158
```

Send `HELP` to the bot for every command. To test an exit yourself, set the price by hand:
`PRICE TATASTEEL 155`, then `158`, then `154`.

## 4b. Send an option call

Buying CE or PE only. ENTRY, SL, TARGET and every price are **option premiums**, never the index level.

```
Sensex 82000 ce
Buy 420
Tgt 500
Sl 380
```

One line works too, in any letter case, with BUY first or last, `ABOVE 420`, and several targets (the first is used):
`BUY SENSEX 82000 CE ABOVE 420 SL 380 TGT 500/550`. Write `BANK NIFTY` or `BANKNIFTY`.

- **Contract:** taken from Angel One's public instrument file, downloaded each day after 08:30 into `data/`.
  Lot size, expiry, exchange (NFO or BFO) and token always come from that file. Until today's file is loaded, option
  calls are refused; stocks carry on.
- **Expiry:** without a date, the nearest expiry that has not passed (on an expiry day that is today's contract).
  Give a date right after CE/PE for another one: `SENSEX 82000 CE 7 JAN ...` or `... CE 29-12-2026 ...`.
  If that exact contract does not exist, the call is refused with the reason.
- **Quantity:** 1 lot per trade (`lots-per-trade`). If 1 lot is over a limit, the call is watch only and the reason
  says what 1 lot costs or risks, and the limit.
- **Half sale by hand:** whole lots only, so `HALF` with one lot is refused.
- **Exits by hand:** `EXIT SENSEX`, `HALF SENSEX` and `SL SENSEX 400` act only when exactly one SENSEX trade is
  open; otherwise name it: `EXIT SENSEX 82000 CE`. Channel posts never sell: they are saved as claims.
  `PRICE SENSEX 450` sets the simulated premium.
- **Expiry day:** an option still open at 15:10 on its expiry day is closed, even with market hours off. A contract
  that expires today is not bought after 15:00.
- **Refused:** option selling or writing, futures, lots or quantity in the post, two contracts, a missing stop loss
  and anything else not fully understood.
- **Prices:** simulated premiums for now, starting at the entry premium. Angel One live prices come next.

## 5. Follow a Telegram channel

`reader/reader.py` records the posts of one channel (see its first lines for the commands). While it and CallPilot
are both running, new posts are traded on paper, for example `BUY TATASTEEL ABOVE 150 SL 146 TGT 158 / 165`.

To load older posts once, for the dry run and the dashboard: `python reader.py history 3000` (in `reader\` with the
venv active). They are saved as HISTORY and never traded. Running it again only adds posts not saved yet.

The channel's option layout is read in any letter case, with emojis, dashes and spaces, for example:

```
Sensex 82700 pe            Sensex 82400 pe                    ☄️ CRUDEOIL 7600PE☄️
Buy - 160 ++               Buy - 170 - 180++                  Above🔼 -  320
Tg - 180 / 200 ++          Tg - 220 / 250 ++                  TRG🎯 - 350/365/390+
Sl 100                     Sl 120                             SL🚫- 260
                           Risky trade use low quantity       EX - JAN
```

- **Words are flexible, numbers never (30 Dec 2026).** Emojis, bullets, extra spaces and `- : = . |` between words
  and numbers are ignored, in any letter case: "Sensex - 82600 ce", "SENSEX-82600CE" and "Sensex 82600 ce" read the
  same. A dash between two numbers is a range only right after Buy; anywhere else the call is refused. The words come
  from `callpilot.reader` in application.yml (an empty list keeps the default):
  buy `buy, by, above, abv, entry, @`; target `tg, tgt, trg, trgt, target, traget, tp, 🎯`; stop loss
  `sl, s.l, s/l, stoploss, stop loss, 💀, 🚫`; CE `ce, call`; PE `pe, put`. "By" counts only right before a number in a
  post that names CE or PE; 🎯, 💀 and @ only right before a number. A word of 5 or more letters may have one wrong,
  missing or swapped letter (sensx, tagret), only when exactly one known word fits, so NIFTY, BANKNIFTY, FINNIFTY and
  MIDCPNIFTY are never mixed up. CE, PE, CALL and PUT must be exact. A number is never guessed, corrected or completed:
  a number without a word, a letter in a number, a comma between numbers that is not a thousands comma, SL not below
  the entry or targets not above it and rising, or a contract that does not exist: refused with the reason.
- **Entry:** BUY or ABOVE. `160 ++` (or ABOVE 160): from 160 up to 2% higher (`above-max-percent`).
  `170 - 180`: only from 170 to 180. A plain `Buy 160`: within 1% either side (`option-entry-tolerance-percent`).
- **Targets:** all are saved, separated by `/` or spaces ("Tg 450 470 ++"); the first is used for now. A `+` after a
  target is ignored.
- **Contract:** `SENSEX 82700 PE` or joined `82700PE`. No expiry: the nearest valid expiry, today included.
  `EX 15 JN`: 15 January. `EX - JAN`: January's monthly expiry (the last expiry of that month). A stated expiry
  is never replaced by another.
- **Tags:** "risky", "high risk", "low quantity" mark a call RISKY; "btst", "stbt", "overnight", "carry",
  "positional" mark it BTST. BTST wins when both appear.
- **Refused, with the reason:** commodities (CRUDEOIL and other MCX names) and anything else not fully understood.
- **Same option again on the same day (30 Dec 2026):** not bought yet: the new call replaces the old one (the old one
  is cancelled). Bought and still open: never bought again, the trade keeps its stop; the post is saved as REPEAT, NOT
  TRADED and linked to the open call, so replies to it find that call. Already closed: one second try per option per
  day; it is left out of the channel's score (`trade_call.repeat_of`, V18). Telegram BUY messages are not changed.
- **Updates are never traded and send no alert:** "Active", plain numbers, "First tg done", "Book your proffit",
  "110 to 140", "Sl hit", "SL UPDATE 80". They are saved as the channel's claimed result, linked to their call when
  the post is a reply to it (or, without a reply, when only one call was posted that day); otherwise unlinked.
  CallPilot only uses its own prices.
- Every post is saved in `channel_post_result` with what was understood, the decision and the reason.
- Edited and older (HISTORY) posts never change or start a trade.
- **Deleted posts (30 Dec 2026):** a call the channel deletes before it is bought is cancelled; deleted after, the
  trade and its stop are kept. Nothing is ever removed: the post and the call are marked DELETED BY CHANNEL with the
  time (V19, which also marked the deletes recorded before), and the dashboard section "Calls deleted by the channel"
  shows how many winning and losing calls were deleted, our real result and how many minutes after it.
- **The channel's score** ("Exit rules on all calls", the lot table of all channel calls) uses only calls recorded
  live since 28 Dec 2026. Older posts are shown separately as "Older channel history (may be incomplete)".

## 6. Live prices from Angel One (still paper trading)

With live prices CallPilot follows the real last traded price of each contract from Angel One's SmartAPI, but it
still only pretends to buy and sell. It uses only login, logout, market data and Angel One's public instrument file.
There is no code for orders, GTT, funds, holdings or positions, and a test fails if any appears.

### Once: get the four values

1. **Create a SmartAPI app.** Open https://smartapi.angelone.in, log in with your Angel One account and choose
   **ADD APP** (My apps). App name: for example `CallPilot`. Redirect URL: `https://localhost`.
   **Primary Static IP: register your own public IP address** (open https://smartapi.angelone.in in the same browser
   and search the web for "what is my IP" to see it). Angel One checks this IP for order requests, which CallPilot
   never sends, but the form needs it, so give your own. It can only be changed once a week.
   Copy the **API key** of the new app.
2. **Turn on TOTP** at https://smartapi.angelone.in/enable-totp. Log in with your client code, PIN and the OTP.
   It shows a QR code and a text code: the **text code is your TOTP secret**. You can also scan the QR code with an
   authenticator app on your phone.
3. **Let Windows set the clock**: Settings > Time & language > Date & time > *Set time automatically* on, then
   *Sync now*. TOTP codes fail when the clock is off by about 30 seconds or more.

You now have: API key, client code (your Angel One login ID), PIN and TOTP secret.

### Put them in STS (never in a file in the project)

1. Run > Run Configurations > your CallPilot configuration (under *Spring Boot App* or *Java Application*).
2. Tab **Environment** > **Add...**, four times:
   `ANGEL_API_KEY`, `ANGEL_CLIENT_CODE`, `ANGEL_PIN`, `ANGEL_TOTP_SECRET`. **Apply**.
3. Tab **Common**: keep **Local file** selected. *Shared file* would save the values into the project folder.
   (`*.launch` files are ignored by Git anyway.)

CallPilot reads only these four names. It never prints them: the client code shows as `****34`, everything else
as `***`. With `callpilot.feed=angelone` and a value missing, CallPilot stops at startup and names the missing
variable. It never falls back to random prices.

### Check before the market opens: CallPilotCheck

A read-only check: no database, no Telegram, no trading.

1. Run > Run Configurations > **Java Application** > *New configuration*. Name `CallPilotCheck`, project
   `callpilot`, main class `com.callpilot.app.CallPilotCheck`.
2. Tab **Arguments** > Program arguments: the contract, for example `SENSEX 82000 CE`, `NIFTY 26000 PE 29 DEC` or
   `TATASTEEL`.
3. Tab **Environment**: the same four values as above. **Run** between 08:30 and 09:15, while CallPilot is stopped
   (Angel One may end the app's session when the check logs in).

It prints: login OK or FAILED, the contract, exchange, expiry, lot size, tick size and token, the last price with its
last trade time and best bid, and whether the price stream connects. Then it logs out.

### Switch live prices on and off

- On: in the CallPilot run configuration, tab Environment, add `CALLPILOT_FEED` = `angelone`. Start CallPilot.
  The log says `Prices: LIVE from Angel One (client ****34). Paper trading only.` and the dashboard says
  "with live Angel One prices".
- Off: remove `CALLPILOT_FEED` (the default is `simulated`).

### What changes with live prices

- **Market hours are always on**: trades only on market days from 9:15, no new trades after 15:00, everything
  closed at 15:10, holidays from `application.yml`, whatever `enforce-market-hours` says.
- **Login**: on market days from 08:45; logout at 16:00; a new login every day. Only a login Angel One refuses
  counts as failed; the second try waits for a new TOTP code. Network errors, timeouts and server errors are tried
  again after 5, 15, 30, 60, 120, then every 300 seconds, and do not count.
- **Exact contracts**: NIFTY options from NSE F&O, SENSEX options from BSE F&O, stocks from NSE (EQ series). The
  token, expiry, strike, lot size and tick size come from Angel One's instrument file of the day. A stock or option
  that is not in it is refused. An option's price is always its own premium, never the index.
- **No old prices**: a contract with no update for 30 seconds, or a dropped connection, has no price. A new call waits
  for its first live price. Nothing is bought unless the contract really traded in the last 60 seconds.
- **Quiet contracts**: after 20 seconds without a trade, CallPilot asks Angel One's quote (with last trade time and
  best bid). An old trade still counts as old: no new buy, and a sale of a quiet contract uses the best bid.
- **Warnings on Telegram**: when an open trade has no live price, once, and when prices are back.
- **Connection**: a heartbeat every 25 seconds; after a drop it reconnects after 1, 2, 5, 10, then every 30 seconds
  and subscribes to everything again.
- **Instrument file**: downloaded every day after 08:30 into `data\`. If today's download fails, the copy of the
  previous trading day is used and you get a warning; an older copy is never used, and new calls are refused.
- **UNRELIABLE**: an option that expired without a valid price (for example because the app was off) is closed at its
  last known price only to close the books. It is marked UNRELIABLE and left out of the results, but its loss still
  counts against the daily loss limit.
- **PRICE** (setting a price by hand) is refused.

### If the login is refused twice

CallPilot stops logging in, tells you on Telegram, and saves `data\angel-login-blocked.txt`, so a restart does not try
again (repeated wrong logins can lock the Angel One account). Check the four values and the Windows clock, then
**delete `data\angel-login-blocked.txt`** or run CallPilotCheck with the program argument `--reset-login`, and start
CallPilot again.

### Not checked against the real server yet (CallPilotCheck shows each)

- How the price stream wants the session token in its `Authorization` header. CallPilot sends it as Angel One's own
  Python library does. CallPilotCheck shows "Price stream: connected" when this is right.
- The shape of the quote's last trade time. If Angel One sends another shape, CallPilotCheck shows
  "last trade unknown" and quiet contracts are simply not bought (the safe side).
- Whether the quote accepts BSE F&O (BFO) tokens.

## Health checks and the start script

Every 10 seconds CallPilot checks: live prices connected (live mode; the connection, not the last price time, so a
quiet option is not a failure), Angel One login not blocked, the reader, today's contract list, the price tape and the
database. The reader counts as connected only from its heartbeat: `reader.py` writes one every 30 seconds while Telegram
really answers (table `reader_heartbeat`); after 90 seconds without one it is down. The last post time is shown on its
own and never used for this.

- A problem that lasts 2 minutes in market hours (09:15-15:30 on trading days) is sent on Telegram once, and again
  when it is fixed.
- At 9:10 on each trading day: "CallPilot is ready", or exactly what is not ready. Once a day, also after a restart.
- If live prices are down for 2 minutes, or the app was off for more than 2 minutes, every trade that was open then is
  marked UNRELIABLE. It is still managed as usual; its result is left out of the results.
- The dashboard's Health section and `STATUS` show every check, the last channel post and the last live price.

`scripts\start-callpilot.ps1` starts CallPilot and the reader and restarts either one after a crash: waits of 10 s,
30 s, 60 s, 120 s, 300 s, at most 5 restarts an hour each. If Angel One login is blocked
(`data\angel-login-blocked.txt`), a crashed CallPilot is not restarted. Build the jar first with
`mvn package -DskipTests`; for live prices set the Angel One variables and `CALLPILOT_FEED=angelone` yourself as Windows
user environment variables (the script never reads them). Logs go to `logs\`. Test it with
`scripts\test-start-callpilot.ps1` (stand-in programs only). Reader tests: `cd reader` then
`python -m unittest test_reader`.

## Lot sizes compared (dashboard, display only)

Four columns, each starting at ₹15,000 with its own balance updated after every trade: (a) 1 lot, (b) 2 lots, (c) as
many lots as fit both the purse and the ₹2,100 risk limit, (d) as many lots as the purse can buy. All sell at T1's
prices; charges are worked out for each size. Purse = the lower of ₹15,000 and the balance, minus money in the
column's open trades. Lots are decided at the buy. Each column shows total, biggest single loss, biggest fall, lowest
balance, trades and skipped calls (with the reason). Two tables: "My account's trades" (the main one) and "All channel
calls" (account and watch-only option calls, not possible with the 1-trade and 3-a-day limits). UNRELIABLE trades are
left out and counted. Column (a) of the account table is checked against the account's real result on option trades;
a warning shows if they differ. The daily loss limit is not applied. Under 20 trades: "Too few trades to decide".
The account still trades 1 lot.

## Paper account rules from 30 Dec 2026

No daily loss limit and no daily count; 1 open trade at a time; every trade keeps its stop loss and sells all at
target 1. Risk is at most 3,000 a trade (from the top of the entry to the stop loss, before charges), and the account
buys the most lots that fit both that risk and the purse, at least 1 (`fit-lots: true`). If 1 lot does not fit at the
top of the entry, the highest buy price is lowered (to a 0.05 step) until it does; the call is watch only only when
even the bottom of the entry does not fit. A total of 10,500 is a Telegram warning, not a stop (`floor-stops: false`).
The background comparison positions are 1 lot each. The change date is saved (V14, `app_state.rules_from`) and the
dashboard shows the account's results before and after it; the lot comparison's check of column (a) only covers the
1-lot trades before it.

## Split calls

Some calls come in several posts within seconds: "📊BANKNIFTY 62800 PUT BUY ABOVE ₹130-140+", then "TGT 150/170/200++"
(or "🎯 115/125/140++"), then "SL 110" (or "💀 90"). Since 30 Dec 2026 this works for every call style: any option call
with its name, strike, CE/PE and entry but no target and/or stop loss waits (saved as WAITING FOR PARTS) up to 60
seconds for the missing parts, in any order, from the next posts or replies to it. Nothing is bought until both the
targets and the stop loss are known; then all the posts are read together like one post, with the same checks, and the
freshness check counted from the first post's time. A shorthand range "140-45" means 140 to 145 only if the stop loss is below 140 and target 1 above
145. RISKY or BTST in any part applies to the joined call. Refused: another call or an update (not chatter) before it is
complete, the same part twice, an edited part, unclear words, or the parts not all within 60 seconds of
the header; and after a restart while waiting. The parts are saved as PART, linked to the header (V17), with the
seconds each took. A shorthand range is the only number ever completed, and only in a split call.

Before 30 Dec 2026 the parts were never joined live: posts that were not replies were loaded as replies to message 0
(fixed in `JdbcStore.post`).

"SL UPDATE 80" is saved as an update linked to its call and recorded on it, but never followed (a post never moves a
stop loss). The replay row "T1 + SL UPDATE (what if)" shows what following it would have done.

## SAFE_LOCK exit rule (30 Dec 2026)

Example: buy 420, targets 450 / 470, channel stop 380. Start stop 390 (buy minus the distance to target 1, never
further than the channel's stop); a third of the way to target 1 (430): stop to the buy price; target 1 (450): no sale,
stop to 450; halfway to the next target (460): stop to 460, and so on; last target (470): sell everything (with one
target, sell there). The stop never moves down. Before target 1, at or below the stop sells; after it, only strictly
below; always at the live price. "Not active" and the 15:10 close work as before.

SAFE_LOCK runs in the background on every followed call. The account switches to it only from
`app_state.safe_lock_from` (V20), set to 31 Dec 2026 by V21 after the owner approved the replay. From then T1 runs in the background,
lots are still worked out from the channel's stop, bot messages show our stop, the channel's stop and all targets, with
a message each time the stop moves, and the dashboard shows results before and after the date.

### Candles for missed calls: CallPilotCandles (run it yourself from STS)

Read only: logs in, reads Angel One's 1-minute candles (`historical/v1/getCandleData`, the only path added to the
allowlist), logs out. For the two calls missed on 30 Dec (SENSEX 82400 CE at 09:19:08, SENSEX 82600 CE at 09:33:09) it
shows whether the entry was really there after the post, which targets were reached, and T1, OWN_SL_1, LOCK and
SAFE_LOCK, 1 lot. Only minutes that start after the post are used; inside a minute the price goes open, low, high,
close, so a stop counts before a target in the same minute. Marked "approximate, from candles"; never written to the
account or the database. Run it while CallPilot is stopped, by 31 Dec 2026 (the contracts expire that day). Output:
`data/candles/`.

## Replay (`/replay`)

Every rule (T1, STEP, PROTECT, LOCK, the background tests, and T1 with the NOT ACTIVE exit) is replayed on every
saved day's calls with the saved live prices, 1 lot each, using only prices after each post. The buy for the exit
rules is the first saved price inside the entry within the entry time when the tape covers the post, or else the real
live buy when the tape starts at it. The entry tests need the prices from the post. Whatever a rule needs and was not
saved is UNKNOWN and not counted, never estimated. Results are marked REPLAY and kept apart from the live results.

## Channel price check (`/check`)

The price tape now starts at each call's post (while it waits) instead of at the buy, until square-off; a call
cancelled before it was bought stops. Our live price at every channel post about a call (the call, ACTIVE, targets,
prices, "SL hit", ...) and one minute later is saved in `post_price` (V16; NULL = no price, unknown). The page
`/check?day=YYYY-MM-DD` shows for each call whether the entry price was available after the post, our price at each
post and a minute later, and whether each claim was possible: YES, NO, or UNKNOWN when the saved prices do not cover
the time from the post (never an estimate). Only prices after the post are used.

## Background tests (1 lot, live prices, every followed call)

Besides T1, STEP, PROTECT and LOCK, every followed call (account and watch-only) gets:
- `OWN_SL_1` / `OWN_SL_1_5`: stop = buy price minus 1x / 1.5x the distance to target 1, never further away than the
  channel's stop; sell all at target 1.
- `PROTECT_THIRD`: a third of the way to target 1 moves the stop to the buy price; sell all at target 1.
- `ENTRY_ACTIVE`: bought only after the channel's ACTIVE, within 30 minutes of it, at a price inside the entry.
- `ENTRY_CROSS`: bought when the live price rises from below the entry to the entry or higher, up to the top of the
  entry, within the call's entry time.
Both entry tests use the channel's stop and sell all at target 1. A cancelled call stops entry tests that have not
bought yet. None of them can be the account's rule (`EXIT` accepts only T1, STEP, PROTECT, LOCK). V15 adds the names.

## Real money rules line (display only)

The dashboard replays the same finished option calls from the rules change (account and watch-only, in buy order)
from 15,000 with the rules meant for real money: 1 lot, at most 2,100 risk a trade (from the top of the whole entry),
at most 2,100 loss a day, at most 3 trades a day, 1 open trade, and a stop for good at 10,500. Each trade sells at the
main rule's 1-lot background prices. It shows the total, balance, biggest fall, the date it would have stopped, and
why each skipped call was skipped. No Telegram alerts are sent for it. UNRELIABLE trades are left out.

## Channel status updates: Active, Wait for active, Not active

These are three different updates (V13 corrected old posts saved as "active"). Each is linked to the call it replies
to, or else to the latest waiting or open call; if a newer call post (for example a refused one) came after that call,
it is unclear and nothing is done (the reason is saved with the post). ACTIVE and WAIT are recorded on the call.
NOT ACTIVE cancels a call not bought yet, and sells a bought one at the live price (at the next price if there is
none at that moment). The comparison positions are not sold, so the T1 test shows what the trade would have made
without this exit (shown in the trades table). A call is also cancelled if the live price reaches target 1 before it
was bought.

## Call details

Every call, watch-only too, saves: post time, buy time and minutes from post to buy, days to expiry, index (underlying),
CE/PE, tag, risk to the stop loss and reward to target 1 at the buy price (for its quantity, before charges), the
highest and lowest price after the buy while it is followed, and the index level at the post with its move over the
15 minutes before (V12). Anything not known is saved as empty, never guessed: for example the index values with
simulated prices, or when no index level from 15 minutes earlier was seen. Index levels come from Angel One's index
tokens under their own `INDEX:` names; they are information only and never used as an option price. The dashboard's
trades tables show the times, the sale, the highest and lowest price and the channel's claimed range.

## Daily summary (15:35)

Once per trading day at 15:35, also when there were no trades, Telegram gets the day's summary: each account trade
(buy, sale, reason, result after charges, the channel's claimed range), the day's net result and the account total,
our points against the channel's claimed points, every exit rule's result on the day's finished calls, and the
watch-only and refused posts with their reasons. If the app was off at 15:35, it is sent at the next start, marked
LATE (V11 `app_state.summary_day`).

## Price tape

Every bought call - the account's and the watch-only ones - has its live prices saved in `price_tick` (call, symbol,
price, time) from the buy until square-off (15:10), even after all its positions have closed. Repeated identical prices
are skipped. The prices are queued and written in batches of up to 1,000 every 2 seconds by a background thread, so
trading never waits for the database; if the database is down a batch is dropped with a warning. After a restart,
today's bought calls are watched again. This is for replaying new exit rules fairly later (V9).

## Dry run (read-only)

Shows what CallPilot would decide for every recorded channel post, without trading, saving or sending anything. Each
call is decided on its own, as if no other trade were open, and nothing is bought (there are no prices).

In STS: right-click `CallPilotDryRun` (in `com.callpilot.app`) > Run As > Java Application, from the project folder.
Add a channel id as the argument to show only that channel. The database login comes from `DB_URL`, `DB_USER`,
`DB_PASSWORD`, or else from `config/application.yml`; it is never printed. Contracts come from the newest
`data/instruments-*.json` (the app downloads it), so an old post is matched to the nearest expiry still in that file.

It prints the four example posts and then one table per channel: time, tag, contract, entry, SL, targets, decision
(BUY 1 lot, WATCH ONLY or REFUSED), reason, and the channel's claimed result (its updates linked to the call, plain
price posts counted as "12 price posts, last 195"), or "no result posted". Updates that cannot be linked to one call
are listed under the table.

## See how a message was read (PLAN log)

Every bot message and channel post first writes a `PLAN for ...` entry to the console: how it was read (stock or
option, contract and expiry, entry, stop loss, target), the buy window, the size and cost, the exit plan, and either
"checks: all pass now" or "WILL BE REFUSED: <reason>". Nothing is changed by the plan itself; the action runs right
after it. Send different messages and compare the PLAN with what you meant.

## How it decides

- **Buy:** only within 0.3% of ENTRY for stocks and 1% for options. Otherwise it waits up to 30 minutes, then gives up.
- **One account, SMALL** (`callpilot.account` in `application.yml`):
  - capital ₹15,000. **total** = 15,000 + every realised result after charges. **purse** = the lower of 15,000 and
    the total; anything above 15,000 is shown as **set aside** and never traded.
  - 1 lot per trade (a stock's lot is 1 share), 1 trade at a time, at most 3 trades a day.
  - a trade is taken only if 1 lot risks at most ₹2,100 at its stop loss, fits what is left of the ₹2,100 daily loss
    limit (today's losses plus what open trades could still lose), and its cost fits the purse. Risk is counted from
    the entry, or from the top for a range ("170 - 180" → 180) and for "160 ++" (→ 163.20).
  - when a trade closes and the total is ₹10,500 or less, new trades stop until you send `RESUME`. It survives a
    restart. `RESUME` also clears `STOP ALL`.
  - NORMAL and RISKY calls are traded and kept apart by their tag. BTST and commodity calls are not.
  - `full-enabled: false`: the FULL account is not built, and `true` stops the start with that message.
  - environment overrides: `ACCOUNT_CAPITAL`, `ACCOUNT_FLOOR`, `LOTS_PER_TRADE`, `MAX_OPEN_TRADES`,
    `MAX_TRADES_PER_DAY` (0 = no count), `MAX_RISK_PER_TRADE`, `MAX_DAILY_LOSS`, `OPTION_ENTRY_TOLERANCE_PERCENT`.
- **WATCH ONLY:** a call the account does not take - BTST, a stock call, or one skipped by a limit above (open trade,
  3 a day, risk, purse, floor, STOP ALL) - is still followed with live prices and 1 lot, to record what it would have
  made. It is never the account's money, never counts in its limits or results, sends no buy or sell alerts, and
  closes at square-off (BTST too). Saved with `watch_only = true` and the reason in `watch_reason`.
- **Exit `T1` (the main rule):** sell everything at the first target.
- **Compared in the background on every call** (the account's and the watch-only ones):
  - `STEP`: target 1 moves the stop to the buy price, target 2 moves it to target 1, and so on; the last target
    sells all.
  - `PROTECT`: halfway to target 1 moves the stop to the buy price; target 1 sells all.
  - `LOCK` (28 Dec 2026): target 1 moves the stop to target 1; halfway to the next target, and that target, move it
    up again (targets 70 / 85 / 100: stop 70, 77.50, 85, 92.50); the last target sells all at exactly that price.
    Before target 1 the call's stop loss works at or below; from target 1 on, only a price strictly below the stop
    sells. Every raised stop is saved at once, with the highest price, so a restart keeps it.
- For every rule: after target 1 the stop is never below the buy price; only our live prices are used, never the
  channel's claimed results. A sale at a target is booked at the target price; a fall through a stop at the first
  price at or below it (LOCK after target 1: strictly below). A bot call may name another rule: `EXIT STEP`,
  `EXIT PROTECT` or `EXIT LOCK`.

Limits are in `src/main/resources/application.yml`. Telegram messages cannot change them.

## Good to know

- The daily loss limit can still be passed if a price jumps below the stop loss.
- If a call is refused as "too old", check that the computer's clock is correct.
- With `ENFORCE_MARKET_HOURS=true`, trades are only taken 9:15-15:00 on market days and closed at 15:10.
  Add the NSE holidays to `application.yml` first.
- Charges are estimates based on Angel One's rates (angelone.in/pricing and angelone.in/exchange-transaction-charges,
  checked 27 Dec 2026; `Charges.java`): equity intraday (lower of ₹20 or 0.1% per order, at least ₹5) and options
  (₹20 per order), separately for NSE and BSE. BSE SENSEX/BANKEX exchange charges rise to ₹3,550 per crore on
  1 January 2027 (BSE notice 20261217-22). The free brokerage of the first 30 days is ignored.
- A trade can lose more than the risk per trade when the price jumps past the stop loss, which happens more often with
  option premiums. Charges come on top.
- The computer must stay on and online while a trade is open.

## Before real prices or real money

1. Live prices for paper trading: done (section 6).
2. Paper trade with live prices for at least a month.
3. Real orders need new code for partly filled orders, rejected orders, a stop loss placed with the broker, and
   checking open positions after a restart. That is not in this version.
