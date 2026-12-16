package com.group5.shop.agent.gateway;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.util.List;

@RestController
final class MerchantChat {
    // 限定在问答协议内。不能让 Jackson 将价格、布尔值等误当成用户提问并触发模型调用。
    static final class StrictText extends JsonDeserializer<String> {
        @Override public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_STRING)) {
                return context.reportInputMismatch(String.class, "问答字段必须是字符串");
            }
            return parser.getText();
        }
    }

    record Turn(@JsonDeserialize(using = StrictText.class) @NotNull @Pattern(regexp = "user|assistant") String role,
                @JsonDeserialize(using = StrictText.class) @NotBlank @Size(max = 1000) String content) {}
    record Context(@JsonProperty("product_id") @JsonDeserialize(using = StrictText.class) @Size(max = 100) String productId,
                   @Size(max = 12) List<@NotNull @Valid Turn> history) {}
    record Question(@JsonProperty("session_id") @JsonDeserialize(using = StrictText.class)
                    @NotBlank @Size(max = 128) String sessionId,
                    @JsonDeserialize(using = StrictText.class) @NotBlank @Size(max = 1000) String question,
                    @Valid Context context) {}
    record Answer(String answer, List<String> products) {}

    private final AgentCatalog catalog;
    private final DeepSeekClient model;

    MerchantChat(AgentCatalog catalog, DeepSeekClient model) {
        this.catalog = catalog;
        this.model = model;
    }

    @PostMapping(AgentDiscovery.CHAT)
    Answer chat(@Valid @RequestBody Question input) {
        Context context = input.context();
        String id = context == null ? null : context.productId();
        AgentCatalog.Item item = id == null || id.isBlank() ? null : catalog.read(id);
        List<Turn> history = context == null || context.history() == null ? List.of() : context.history();
        String answer = model.answer(item, history, input.question());
        return new Answer(answer, item == null ? List.of() : List.of(item.id()));
    }
}
