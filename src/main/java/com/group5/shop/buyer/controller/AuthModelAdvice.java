package com.group5.shop.buyer.controller;

import com.group5.shop.buyer.service.BuyerPhoneCodeService;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * 登录/注册弹窗与直达页共用模型属性：商城任意页面都能拿到当前可用的专用测试号码。
 * 号码仍由原有服务端配置与白名单决定，页面不能借此申请其他号码的演示码。
 */
@ControllerAdvice
public class AuthModelAdvice {

    private final BuyerPhoneCodeService phoneCodeService;

    public AuthModelAdvice(BuyerPhoneCodeService phoneCodeService) {
        this.phoneCodeService = phoneCodeService;
    }

    @ModelAttribute("demoPhone")
    public String demoPhone() {
        return phoneCodeService.preferredDemoPhone();
    }
}
