# CallPilot

Reads stock calls from a private Telegram bot, sizes them by risk and manages the exit.

**This version is paper trading only, with simulated (random) prices.** It has no code that can place a real
order. Its profit and loss say nothing about whether a call was good until real prices are connected.

## 1. Create the Telegram bot

1. In Telegram, open **@BotFather**, send `/newbot` and copy the token.
2. You and your brother both open the new bot and press **Start**.

Turn on two-step verification in both Telegram accounts. Anyone who gets into them can control the app.

## 2. Create the database

You need Java 17 or newer, Maven and PostgreSQL. In `psql` as an admin:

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

## 5. Follow a Telegram channel

`reader/reader.py` records the posts of one channel (see its first lines for the commands). While it and CallPilot
are both running, new posts are traded on paper, for example `BUY TATASTEEL ABOVE 150 SL 146 TGT 158 / 165`.

- The first target is used. ABOVE means it never buys below that price.
- A post is only traded if every word and number is understood. Otherwise the bot tells you why it was skipped.
- `EXIT TATASTEEL` sells everything. "book half" or "book partial" with the stock name sells half, once.
- Other posts about an open trade are forwarded to you with Sell now / Sell half buttons.
- Edited, deleted and older posts never change or start a trade. Option and futures calls are refused.

## How it decides

- **Buy:** only within 0.3% of ENTRY. Otherwise it waits up to 30 minutes, then gives up.
- **Quantity:** risk per trade / (entry - stop loss), limited by the capital per trade and the daily loss left.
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
- Charges are estimates based on Zerodha's intraday rates (`Charges.java`).
- The computer must stay on and online while a trade is open.

## Before real prices or real money

1. Write a broker version of `PriceFeed`, so paper trading uses live prices.
2. Paper trade for at least a month.
3. Real orders need new code for partly filled orders, rejected orders, a stop loss placed with the broker, and
   checking open positions after a restart. That is not in this version.
