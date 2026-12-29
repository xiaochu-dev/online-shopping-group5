package com.group5.shop;

import com.group5.shop.buyer.domain.Buyer;
import com.group5.shop.buyer.service.BuyerAuthService;
import com.group5.shop.common.api.PageResult;
import com.group5.shop.common.constant.ProductStatus;
import com.group5.shop.product.domain.Product;
import com.group5.shop.product.domain.ProductMapper;
import com.group5.shop.product.favorite.FavoriteService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 方案二「顶栏直购」的回归测试：真实数据、白名单排序、收藏批量回显、加购回跳与样式隔离。 */
@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StorefrontUiTest {

    private static final Path DB = Path.of("target", "storefront-ui-" + UUID.randomUUID() + ".db").toAbsolutePath();
    private static final String PASSWORD = "store12345";

    @DynamicPropertySource
    static void useIsolatedDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DB.toString().replace('\\', '/'));
    }

    @Autowired MockMvc mvc;
    @Autowired ProductMapper products;
    @Autowired BuyerAuthService buyerAuth;
    @Autowired FavoriteService favorites;
    @Autowired JdbcTemplate jdbc;

    private Long buyerId;
    private Cookie buyerCookie;
    private final List<Product> onSale = new ArrayList<>();
    private Product hidden;
    private Product frozen;

    @BeforeAll
    void seed() throws Exception {
        Buyer buyer = buyerAuth.register("storefront_buyer", PASSWORD, "13900008888", null);
        buyerId = buyer.getId();
        buyerCookie = login();
        long categoryId = jdbc.queryForObject(
                "SELECT id FROM category WHERE parent_id IS NULL AND status = 'enabled' ORDER BY id LIMIT 1", Long.class);
        long base = 1_765_000_000_000L;
        long[] prices = {5000, 1000, 3000, 2000, 4000, 3000, 1500, 4500, 2500, 3500, 6000, 1200};
        for (int i = 0; i < prices.length; i++) {
            onSale.add(product("顶栏商品" + (i + 1), categoryId, prices[i], 10, ProductStatus.ON_SALE, base + i * 1000L));
        }
        hidden = product("下架不应出现", categoryId, 9900, 10, ProductStatus.DELISTED, base + 90_000);
        frozen = product("冻结不应出现", categoryId, 8800, 10, ProductStatus.FROZEN, base + 91_000);
    }

    @BeforeEach
    void cleanUserState() {
        jdbc.update("DELETE FROM favorite");
        jdbc.update("DELETE FROM cart");
    }

    @Test
    void homepageUsesTwoRowStorefrontAndRealData() throws Exception {
        String html = bodyOf(mvc.perform(get("/")).andExpect(status().isOk())
                .andReturn());
        assertThat(html)
                .contains("store-bar--store", "sf-top", "sf-search", "sf-nav", "全部商品", "在售商品",
                        "class=\"sf-card\"", "action=\"/cart/add\"", "/css/storefront.css?v=1.0",
                        "/js/storefront.js?v=1.1", "默认排序", "价格从低到高", "价格从高到低")
                .contains("顶栏商品1", "顶栏商品12")
                .doesNotContain("下架不应出现", "冻结不应出现", "找商品", "sf-card-media-ghost");
    }

    @Test
    void priceSortHappensBeforePaginationWithStableTieOrder() throws Exception {
        List<Long> allAsc = new ArrayList<>();
        int previous = Integer.MIN_VALUE;
        for (int page = 1; page <= 3; page++) {
            PageResult<?> result = pageResult(mvc.perform(get("/")
                    .param("page", String.valueOf(page)).param("size", "5")
                    .param("sort", "price_asc")).andReturn());
            for (Object item : result.getRecords()) {
                Product p = (Product) item;
                int price = p.getPriceCents().intValue();
                assertThat(price).as("价格从低到高必须跨页保持非递减").isGreaterThanOrEqualTo(previous);
                previous = price;
                allAsc.add(p.getId());
            }
        }
        assertThat(allAsc).hasSize(12).doesNotHaveDuplicates();
        // 两个 3000 分商品（索引 2、5）：同价按发布时间倒序，索引 5 应排在索引 2 前
        assertThat(allAsc.indexOf(onSale.get(5).getId())).isLessThan(allAsc.indexOf(onSale.get(2).getId()));

        List<Long> allDesc = new ArrayList<>();
        for (int page = 1; page <= 3; page++) {
            PageResult<?> result = pageResult(mvc.perform(get("/")
                    .param("page", String.valueOf(page)).param("size", "5")
                    .param("sort", "price_desc")).andReturn());
            for (Object item : result.getRecords()) {
                allDesc.add(((Product) item).getId());
            }
        }
        assertThat(allDesc).hasSize(12).doesNotHaveDuplicates();
        assertThat(allDesc.get(0)).isEqualTo(onSale.get(10).getId());
        assertThat(allDesc.get(11)).isEqualTo(onSale.get(1).getId());
    }

    @Test
    void searchAndCategoryKeepSortAndUnknownSortFallsBackToDefault() throws Exception {
        MvcResult result = mvc.perform(get("/")
                .param("keyword", "顶栏商品").param("sort", "price_desc")).andReturn();
        assertThat(result.getModelAndView()).isNotNull();
        assertThat(result.getModelAndView().getModel().get("sort")).isEqualTo("price_desc");
        String html = bodyOf(result);
        assertThat(html).contains("name=\"sort\"", "value=\"price_desc\"", "sort=price_desc");

        MvcResult bad = mvc.perform(get("/").param("sort", "price desc; drop table product")).andReturn();
        assertThat(bad.getModelAndView().getModel().get("sort")).isEqualTo("default");
        assertThat(products.selectCount(null)).isEqualTo(14);
    }

    @Test
    void favoritesAreReadInBatchAndRedirectBackToHomepage() throws Exception {
        Product fav = onSale.get(0);
        Product other = onSale.get(1);
        favorites.addToFavorites(buyerId, List.of(fav.getId()));

        String html = bodyOf(mvc.perform(get("/").cookie(buyerCookie)).andReturn());
        assertThat(html).contains("/products/" + fav.getId() + "/favorite/remove",
                "/products/" + other.getId() + "/favorite\"");
        assertThat(html).doesNotContain("/products/" + other.getId() + "/favorite/remove");

        mvc.perform(post("/products/" + other.getId() + "/favorite").cookie(buyerCookie).param("redirect", "/"))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/"));
        assertThat(favorites.favoriteIds(buyerId)).contains(fav.getId(), other.getId());

        mvc.perform(post("/products/" + other.getId() + "/favorite")).andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/buyer/login?redirect=%2Fproducts%2F" + other.getId()));
        mvc.perform(post("/products/" + other.getId() + "/favorite").param("redirect", "/"))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/buyer/login?redirect=%2F"));
    }

    @Test
    void cartAddRedirectsBackAndCartHighlightsSelectedTotal() throws Exception {
        Product product = onSale.get(0);
        mvc.perform(post("/cart/add").cookie(buyerCookie).param("productId", product.getId().toString())
                        .param("redirect", "/"))
                .andExpect(status().is3xxRedirection())
                .andExpect(result -> assertThat(result.getResponse().getRedirectedUrl()).startsWith("/?msg="));

        String html = bodyOf(mvc.perform(get("/cart").cookie(buyerCookie)).andReturn());
        assertThat(html).contains("data-cart-selected-total", "data-cart-selected-count", "选中金额",
                "sf-cart-pick", "data-subtotal=\"50.00\"", "data-quantity=\"1\"");
    }

    @Test
    void productDetailHighlightsImagesPriceAndActions() throws Exception {
        Product product = onSale.get(0);
        String html = bodyOf(mvc.perform(get("/products/" + product.getId()).cookie(buyerCookie)).andReturn());
        assertThat(html).contains("sf-detail-grid", "sf-detail-price", "立即下单", "加入购物车",
                "action=\"/cart/add\"", "/favorite\"").doesNotContain("找商品");
    }

    @Test
    void storefrontStylesDoNotLeakIntoLoginOrRegisterPages() throws Exception {
        String login = bodyOf(mvc.perform(get("/buyer/login")).andExpect(status().isOk()).andReturn());
        String register = bodyOf(mvc.perform(get("/buyer/register")).andExpect(status().isOk()).andReturn());
        assertThat(login).contains("account-page", "买家登录", "注册买家账号",
                "/css/storefront.css?v=1.0")
                .doesNotContain("store-bar--store", "sf-top", "sf-grid");
        assertThat(register).contains("account-page", "买家注册").doesNotContain("store-bar--store", "sf-top");

        String css = new String(getClass().getResourceAsStream("/static/css/storefront.css").readAllBytes(),
                StandardCharsets.UTF_8);
        assertThat(css).contains("@media (min-width: 1400px)", "@media (max-width: 900px)", "@media (max-width: 520px)",
                "grid-template-columns: repeat(4", "grid-template-columns: repeat(3", "grid-template-columns: repeat(2",
                "object-fit: contain");
    }

    private Cookie login() throws Exception {
        Cookie cookie = mvc.perform(post("/buyer/login")
                        .param("username", "storefront_buyer").param("password", PASSWORD))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse().getCookie("BUYER_SESSION");
        assertThat(cookie).isNotNull();
        return cookie;
    }

    private Product product(String name, long categoryId, long priceCents, int stock, String status, long publishedAt) {
        Product p = new Product();
        p.setSellerId(1L);
        p.setCategoryId(categoryId);
        p.setName(name);
        p.setDescription(name + " 描述");
        p.setImagePath("images/placeholder.png");
        p.setPriceCents(priceCents);
        p.setStock(stock);
        p.setStatus(status);
        p.setPublishedAt(publishedAt);
        p.setUpdatedAt(publishedAt);
        products.insert(p);
        return p;
    }

    private PageResult<?> pageResult(MvcResult result) {
        assertThat(result.getModelAndView()).isNotNull();
        return (PageResult<?>) result.getModelAndView().getModel().get("pageResult");
    }

    private String bodyOf(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }
}
