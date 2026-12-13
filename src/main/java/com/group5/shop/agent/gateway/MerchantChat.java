package com.group5.shop.agent.gateway;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
final class MerchantChat {
    record Turn(@NotNull @Pattern(regexp = "user|assistant") String role,
                @NotBlank @Size(max = 1000) String content) {}
    record Context(@JsonProperty("product_id") @Size(max = 100) String productId,
                   @Size(max = 12) List<@NotNull @Valid Turn> history) {}
    record Question(@JsonProperty("session_id") @NotBlank @Size(max = 128) String sessionId,
                    @NotBlank @Size(max = 1000) String question, @Valid Context context) {}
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
