package com.callpilot.app;

import com.callpilot.core.ReaderWords;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The "callpilot.reader" section of application.yml: the words a channel call may use. An empty or missing list keeps
 * the defaults in {@link ReaderWords#DEFAULT}. Example: callpilot.reader.target: [tg, tgt, target, tp, "🎯"].
 */
@ConfigurationProperties("callpilot.reader")
public record ReaderProperties(List<String> buy, List<String> target, List<String> stopLoss, List<String> ce,
                               List<String> pe) {
    public ReaderWords words() {
        return new ReaderWords(buy, target, stopLoss, ce, pe);
    }
}
