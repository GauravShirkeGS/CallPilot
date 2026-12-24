package com.callpilot.app;

import com.callpilot.core.SimulatedPriceFeed;
import com.callpilot.core.TradingEngine;
import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration
@EnableScheduling
public class AppConfig {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Bean
    JdbcStore store(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        return new JdbcStore(jdbc, new TransactionTemplate(transactions));
    }

    @Bean
    SimulatedPriceFeed priceFeed(CallPilotProperties p) {
        return new SimulatedPriceFeed(p.simulatedStepPercent());
    }

    @Bean(destroyMethod = "stop")
    TelegramBot telegramBot(CallPilotProperties p, JdbcStore store) {
        List<Long> ids = p.telegram().allowedIds();
        return new TelegramBot(p.telegram().apiUrl(), p.telegram().token(), ids == null ? Set.of() : Set.copyOf(ids), store);
    }

    @Bean
    AngelContractBook contractBook(CallPilotProperties p) {
        return new AngelContractBook(p.options().instrumentUrl(), Path.of(p.options().cacheDir()), Clock.system(IST));
    }

    @Bean
    TradingEngine engine(CallPilotProperties p, SimulatedPriceFeed feed, JdbcStore store, TelegramBot bot,
                         AngelContractBook contracts) {
        TradingEngine engine = new TradingEngine(p.toSettings(), feed, store, bot, Clock.system(IST), contracts);
        engine.start();
        bot.start(engine);
        return engine;
    }
}
