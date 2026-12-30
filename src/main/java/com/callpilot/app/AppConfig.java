package com.callpilot.app;

import com.callpilot.app.angel.AngelCredentials;
import com.callpilot.app.angel.AngelEndpoints;
import com.callpilot.app.angel.AngelHttp;
import com.callpilot.app.angel.AngelLogin;
import com.callpilot.app.angel.AngelOnePriceFeed;
import com.callpilot.app.angel.JdkStreamConnector;
import com.callpilot.app.angel.LoginBlock;
import com.callpilot.app.angel.LoginManager;
import com.callpilot.app.angel.QuoteClient;
import com.callpilot.core.PriceFeed;
import com.callpilot.core.SimulatedPriceFeed;
import com.callpilot.core.TradingEngine;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration
@EnableScheduling
public class AppConfig {
    private static final Logger LOG = Logger.getLogger(AppConfig.class.getName());
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Bean
    JdbcStore store(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        return new JdbcStore(jdbc, new TransactionTemplate(transactions));
    }

    @Bean(destroyMethod = "stop")
    TelegramBot telegramBot(CallPilotProperties p, JdbcStore store) {
        List<Long> ids = p.telegram().allowedIds();
        return new TelegramBot(p.telegram().apiUrl(), p.telegram().token(), ids == null ? Set.of() : Set.copyOf(ids), store);
    }

    @Bean
    AngelContractBook contractBook(CallPilotProperties p, TelegramBot bot) {
        return new AngelContractBook(p.options().instrumentUrl(), Path.of(p.options().cacheDir()), Clock.system(IST),
                p.holidayDates(), bot);
    }

    /**
     * Simulated prices, or live prices from Angel One with callpilot.feed=angelone. With angelone, a missing ANGEL_
     * value stops the start; there is no fallback to simulated prices.
     */
    @Bean
    PriceFeed priceFeed(CallPilotProperties p, AngelContractBook contracts, TelegramBot bot) {
        if (!p.live()) {
            LOG.info("Prices: SIMULATED (callpilot.feed=simulated).");
            return new SimulatedPriceFeed(p.simulatedStepPercent());
        }
        AngelCredentials credentials = AngelCredentials.from(System::getenv);
        CallPilotProperties.Angel a = p.angel() == null
                ? new CallPilotProperties.Angel(null, null, null, null, null, null) : p.angel();
        AngelHttp.ClientInfo client = new AngelHttp.ClientInfo(
                or(a.clientLocalIp(), AngelHttp.ClientInfo.DEFAULT.localIp()),
                or(a.clientPublicIp(), AngelHttp.ClientInfo.DEFAULT.publicIp()),
                or(a.macAddress(), AngelHttp.ClientInfo.DEFAULT.macAddress()));
        AngelHttp http = new AngelHttp(or(a.apiUrl(), AngelEndpoints.DEFAULT_API), AngelHttp.jdk(), credentials, client);
        Clock clock = Clock.system(IST);
        LoginBlock block = new LoginBlock(Path.of(or(a.blockFile(), p.options().cacheDir() + "/angel-login-blocked.txt")));
        LoginManager logins = new LoginManager(new AngelLogin(http, clock), block, bot, clock, p.holidayDates(),
                credentials.maskedClient());
        LOG.info("Prices: LIVE from Angel One (client " + credentials.maskedClient() + "). Paper trading only.");
        return new AngelOnePriceFeed(new JdkStreamConnector(), URI.create(or(a.streamUrl(), AngelEndpoints.DEFAULT_STREAM)),
                credentials, logins, new QuoteClient(http, IST), contracts, clock);
    }

    @Bean
    com.callpilot.core.IndexHistory indexHistory() {
        return new com.callpilot.core.IndexHistory();
    }

    @Bean
    JdbcPriceTape priceTape(org.springframework.jdbc.core.JdbcTemplate jdbc) {
        return new JdbcPriceTape(jdbc);
    }

    @Bean
    TradingEngine engine(CallPilotProperties p, PriceFeed feed, JdbcStore store, TelegramBot bot,
                         AngelContractBook contracts, JdbcPriceTape tape, com.callpilot.core.IndexHistory indexes) {
        TradingEngine engine = new TradingEngine(p.toSettings(), feed, store, bot, Clock.system(IST), contracts);
        engine.setIndexHistory(indexes);
        engine.setPostPrices(store);
        engine.setMainRuleFrom(com.callpilot.core.ExitRule.SAFE_LOCK, store.safeLockFrom());
        engine.setTape(tape); // before start, so a restart keeps watching today's bought calls for the tape
        engine.start();
        if (feed instanceof AngelOnePriceFeed live) {
            live.onUpdate(new EngineRunner(engine::onPrices));
            live.start();
        }
        bot.start(engine);
        return engine;
    }

    private static String or(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
