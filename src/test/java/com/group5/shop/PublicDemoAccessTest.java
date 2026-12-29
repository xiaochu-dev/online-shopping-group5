package com.group5.shop;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.group5.shop.buyer.domain.Buyer;
import com.group5.shop.buyer.domain.BuyerMapper;
import com.group5.shop.buyer.service.BuyerAuthService;
import com.group5.shop.buyer.service.BuyerPhoneCodeService;
import com.group5.shop.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import java.nio.file.Path;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc(printOnlyOnFailure=false, print=org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint.NONE)
class PublicDemoAccessTest {
    static final String DEMO = BuyerPhoneCodeService.DEMO_PHONE;
    static final String OTHER = "10000050007";
    static final Path DB = Path.of("target","public-demo-"+UUID.randomUUID()+".db").toAbsolutePath();
    @DynamicPropertySource static void setup(DynamicPropertyRegistry props){
        props.add("spring.datasource.url",()->"jdbc:sqlite:"+DB.toString().replace('\\','/'));
    }
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired BuyerPhoneCodeService codes;
    @Autowired BuyerAuthService accounts;
    @Autowired BuyerMapper buyers;

    @Test void generatedCodesOnlyForDemoAndCannotBeReused() {
        assertThatThrownBy(()->codes.issue(OTHER)).isInstanceOf(BusinessException.class);
        String c=codes.issue(DEMO).code();
        assertThatThrownBy(()->codes.verifyAndConsume(OTHER,c)).isInstanceOf(BusinessException.class);
        codes.verifyAndConsume(DEMO,c);
        assertThatThrownBy(()->codes.verifyAndConsume(DEMO,c)).isInstanceOf(BusinessException.class);
    }

    @Test void bothPageAndJsonRejectOtherNumbers() throws Exception {
        mvc.perform(post("/buyer/login/phone/code").param("phone",OTHER).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.code").doesNotExist());
        mvc.perform(post("/buyer/login/phone/code").param("phone",OTHER).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk()).andExpect(model().attributeDoesNotExist("demoCode"))
                .andExpect(model().attributeExists("error"));
        mvc.perform(post("/buyer/login/phone").param("phone",OTHER).param("code",codes.issue(DEMO).code()))
                .andExpect(status().isOk()).andExpect(model().attributeExists("error"))
                .andExpect(header().doesNotExist("Set-Cookie"));
        assertThat(buyers.selectByUsername(OTHER)).isNull();
    }

    @Test void regularLoginStillWorksNoDemoAccountCollision() throws Exception {
        String p=UUID.randomUUID().toString().substring(0,14);
        accounts.register("publicregular",p,OTHER,null);
        assertThatThrownBy(()->accounts.register(DEMO,p,OTHER,null)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(()->accounts.register("someone",p,DEMO,null)).isInstanceOf(BusinessException.class);
        mvc.perform(post("/buyer/login").param("username","publicregular").param("password",p))
                .andExpect(status().is3xxRedirection());
    }

    @Test void defaultDemoNumberOnlyAndWebPageNotice() throws Exception {
        String html=mvc.perform(get("/buyer/login")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(html.contains("共享测试账号") && html.contains(DEMO) && html.contains("readonly")).isTrue();
        byte[] res=mvc.perform(post("/buyer/login/phone/code").param("phone",DEMO).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        String code=json.readTree(res).path("code").asText();
        assertThat(code.matches("[0-9]{6}")).isTrue();
        mvc.perform(post("/buyer/login/phone").param("phone",DEMO).param("code",code))
            .andExpect(status().is3xxRedirection());
        Buyer b=buyers.selectByUsername(DEMO);
        assertThat(b.getPhone()).isEqualTo(DEMO);
        assertThat(accounts.loginByPhone(DEMO,codes.issue(DEMO).code()).buyer().getId()).isEqualTo(b.getId());
    }
}
