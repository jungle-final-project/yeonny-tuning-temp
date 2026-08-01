package com.buildgraph.prototype.ai.chat.memory;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import org.springframework.stereotype.Component;

@Component
public class AiChatMemoryTokenizer {

    /* 인코딩 객체 */
    private final Encoding encoding = Encodings.newDefaultEncodingRegistry().getEncoding(EncodingType.CL100K_BASE);

    public int countTokens(String content) {
        if (content == null || content.isBlank()) {
            return 0;
        }

        return encoding.countTokens(content);
    }
}
