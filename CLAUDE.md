# CallPilot — notes for Claude

## Background
- CallPilot reads stock and option calls from a Telegram channel (and the owner's private bot), sizes them by risk and
  manages exits. **PAPER TRADING ONLY.**
- Java 17, Spring Boot 3.5, PostgreSQL, Flyway, JdbcTemplate. `core/` is plain Java (no Spring); `app/` is Spring.
- `reader/reader.py` (Telethon) logs in with the owner's own Telegram account and saves channel posts to
  `channel_post_event`. `ChannelWatcher` turns them into paper trades.
- On the old PC the bot and reader worked with the owner's own test channel. The real channel is not joined yet.
- Prices are still simulated. Next step: live NSE/BSE prices from Angel One SmartAPI (a new `PriceFeed`).
- First live-price test: Monday 28 December 2026, 9:15 AM.
- Options (buying CE/PE only) were added on 24 Dec 2026: `OptionPostParser`, `ContractList`/`ContractBook`,
  `AngelContractBook` (Angel One public instrument file, downloaded daily after 08:30 into `data/`), migration V3.

## Virtual account (owner's decision, 24 Dec 2026; replaces the earlier ₹10,000 / 100 / 300 / 3 / 3300 plan)
- Total capital ₹10,000; 1 trade open at a time; as many whole lots/shares as fit in ₹10,000 per trade.
- Risk per trade ₹1,000 at the stop loss; daily loss limit ₹2,000; no daily trade count.
- Default exit rule: HALF_TRAIL. Stock entry tolerance 0.3%, option entry tolerance 1%.
- Defaults live in `src/main/resources/application.yml`; environment variables override them.

## Rules
- Never add code that places real orders.
- Never ask for, read, print or commit passwords, tokens, `.env` or `*.session` files. The owner types secrets in.
  (The owner once allowed copying the local DB login, without showing it, into `config/application.yml`. That file
  is git-ignored. This does not extend to other secrets.)
- Never guess an unclear message. Refuse it and say why.
- Use BigDecimal for money. Add new Flyway migrations, never edit old ones.
- Test every trading change and run `mvn test`.
- One step at a time; ask before installing anything.
- Before every commit, check every changed line (not only file names) for tokens and passwords. On 24 Dec 2026 a
  bot token typed into `src/main/resources/application.yml` was pushed to the public repo and had to be revoked.
  Secrets go only in `config/application.yml` (git-ignored) or environment variables.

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
