# CallPilot

Reads stock and option calls from a private Telegram bot or a Telegram channel, sizes them by risk and manages the exit.
Options: buying CE and PE only, on index options (NIFTY on NSE F&O, SENSEX on BSE F&O, ...) and stock options.

**This version is paper trading only, with simulated (random) prices.** It has no code that can place a real
order. Its profit and loss say nothing about whether a call was good until real prices are connected.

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

The dashboard is at http://localhost:8080 and only opens on the same computer.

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
- **Quantity:** whole lots only, as many as the risk per trade, the capital per trade, the total capital and the daily
  loss left allow. If one lot is already too much, the bot says what one lot costs and risks.
- **Half sale:** whole lots (3 lots: 1 sold at the target). With 1 lot nothing is sold at the target; the full lot is
  trailed instead. `HALF` with one lot is refused.
- **Exits:** `EXIT SENSEX`, `HALF SENSEX` and `SL SENSEX 400` act only when exactly one SENSEX trade is open;
  otherwise name it: `EXIT SENSEX 82000 CE`. A channel post "Sensex exit" works the same way.
  `PRICE SENSEX 450` sets the simulated premium.
- **Expiry day:** an option still open at 15:10 on its expiry day is closed, even with market hours off. A contract
  that expires today is not bought after 15:00.
- **Refused:** option selling or writing, futures, CALL/PUT instead of CE/PE, lots or quantity in the post, two
  contracts, a missing stop loss and anything else not fully understood.
- **Prices:** simulated premiums for now, starting at the entry premium. Angel One live prices come next.

## 5. Follow a Telegram channel

`reader/reader.py` records the posts of one channel (see its first lines for the commands). While it and CallPilot
are both running, new posts are traded on paper, for example `BUY TATASTEEL ABOVE 150 SL 146 TGT 158 / 165`.

- The first target is used. ABOVE means it never buys below that price.
- A post is only traded if every word and number is understood. Otherwise the bot tells you why it was skipped.
- `EXIT TATASTEEL` sells everything. "book half" or "book partial" with the stock name sells half, once.
- Other posts about an open trade are forwarded to you with Sell now / Sell half buttons.
- Edited, deleted and older posts never change or start a trade. Option and futures calls are refused.

## See how a message was read (PLAN log)

Every bot message and channel post first writes a `PLAN for ...` entry to the console: how it was read (stock or
option, contract and expiry, entry, stop loss, target), the buy window, the size and cost, the exit plan, and either
"checks: all pass now" or "WILL BE REFUSED: <reason>". Nothing is changed by the plan itself; the action runs right
after it. Send different messages and compare the PLAN with what you meant.

## How it decides

- **Buy:** only within 0.3% of ENTRY for stocks and 1% for options. Otherwise it waits up to 30 minutes, then gives up.
- **Quantity:** risk per trade / (entry - stop loss), limited by the capital per trade, the free total capital and the
  daily loss left. Options in whole lots.
- **Limits (virtual account, in `application.yml`):** total capital ₹10,000, 1 trade at a time, up to ₹10,000 and a
  ₹1,000 loss at the stop per trade, ₹2,000 loss per day, no daily trade count. Each can be overridden with an
  environment variable: `TOTAL_CAPITAL`, `MAX_OPEN_TRADES`, `MAX_CAPITAL_PER_TRADE`, `RISK_PER_TRADE`,
  `MAX_DAILY_LOSS`, `MAX_TRADES_PER_DAY` (0 = no limit), `OPTION_ENTRY_TOLERANCE_PERCENT`.
- **Exit `HALF` (default):** the stop moves to the buy price once profit equals the risk; half is sold at the
  target; the rest follows the highest price at a fixed distance.
- **Other exits:** add `EXIT FULL`, `EXIT TRAIL 4` or `EXIT MANUAL` to a call.
- **Comparison:** every call also runs all four rules in the background. The dashboard shows which did best.

Limits are in `src/main/resources/application.yml`. Telegram messages cannot change them.

## Good to know

- The daily loss limit can still be passed if a price jumps below the stop loss.
- If a call is refused as "too old", check that the computer's clock is correct.
- With `ENFORCE_MARKET_HOURS=true`, trades are only taken 9:15-15:00 on market days and closed at 15:10.
  Add the NSE holidays to `application.yml` first.
- Charges are estimates based on Zerodha's rates (`Charges.java`, checked 24 Dec 2026): equity intraday, and options
  separately for NSE and BSE (BSE SENSEX/BANKEX exchange charges rise on 1 January 2027).
- A trade can lose more than the risk per trade when the price jumps past the stop loss, which happens more often with
  option premiums. Charges come on top.
- The computer must stay on and online while a trade is open.

## Before real prices or real money

1. Write a broker version of `PriceFeed`, so paper trading uses live prices.
2. Paper trade for at least a month.
3. Real orders need new code for partly filled orders, rejected orders, a stop loss placed with the broker, and
   checking open positions after a restart. That is not in this version.
