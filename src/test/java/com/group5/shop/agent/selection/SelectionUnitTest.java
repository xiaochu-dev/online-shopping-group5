package com.group5.shop.agent.selection;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;

class SelectionUnitTest {
    @Test void onlyExplicitSpecificationsArePublished() {
        assertThat(SelectionCatalog.attributes("杯子采用不锈钢内胆。")).isEmpty();
        assertThat(SelectionCatalog.attributes("材质：316 不锈钢；容量: 500ml。"))
                .containsEntry("材质", "316 不锈钢").containsEntry("容量","500ml");
    }

    @Test void buyerFieldsAreWhitelistedAndTyped() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        assertThat(CartService.buyer(mapper.readTree("{\"id\":\"abc\",\"phone\":\"13800001111\",\"extra\":123}")))
                .isEqualTo(new CartService.Buyer("abc", null, null, "13800001111"));
        assertThatThrownBy(() -> CartService.buyer(mapper.readTree("{\"id\":123}")))
                .isInstanceOf(SelectionError.class);
        assertThatThrownBy(() -> CartService.buyer(mapper.readTree("{\"phone\":13800001111}")))
                .isInstanceOf(SelectionError.class);
    }
}
