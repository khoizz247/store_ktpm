package vn.edu.sales.api;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import vn.edu.sales.application.port.out.ProductCatalogCache;
import vn.edu.sales.application.port.out.ProductPage;
import vn.edu.sales.application.port.out.ProductRepository;
import vn.edu.sales.domain.model.Product;
import vn.edu.sales.domain.model.ProductStatus;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Kiểm tra end-to-end: API đọc qua cache, và mọi ghi qua ProductRepository (admin, kho, đặt hàng)
 * đều vô hiệu cache. Dùng cache trong bộ nhớ thay Redis để test không cần hạ tầng ngoài.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:product-cache-api;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.seed.enabled=false"
})
@AutoConfigureMockMvc
@Import(ProductCacheApiTest.CacheConfig.class)
@TestExecutionListeners(DependencyInjectionTestExecutionListener.class)
class ProductCacheApiTest {

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ProductRepository products;

    private Product keyboard;

    @BeforeEach
    void prepare() {
        for (String table : List.of("inventory_movements", "cart_items", "order_items", "orders", "products", "users")) {
            jdbc.update("DELETE FROM " + table);
        }
        keyboard = products.save(new Product(null, "CACHE-01", "Bàn phím cache", "", new BigDecimal("100000"), 5,
                ProductStatus.ACTIVE, null));
    }

    @Test
    void detailIsServedFromCacheUntilTheProductIsSavedAgain() throws Exception {
        mvc.perform(get("/api/products/{id}", keyboard.id()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.price").value(100000));

        // Sửa thẳng DB (không qua repository) -> API vẫn trả bản trong cache.
        jdbc.update("UPDATE products SET price = 200000 WHERE id = ?", keyboard.id());
        mvc.perform(get("/api/products/{id}", keyboard.id()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.price").value(100000));

        // Ghi qua repository (mọi luồng nghiệp vụ đều đi đường này) -> cache bị xóa.
        Product current = products.findById(keyboard.id()).orElseThrow();
        products.saveAll(List.of(current.withStock(2)));
        mvc.perform(get("/api/products/{id}", keyboard.id()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.price").value(200000))
                .andExpect(jsonPath("$.stockQuantity").value(2));
    }

    @Test
    void listIsServedFromCacheUntilAnyProductChanges() throws Exception {
        mvc.perform(get("/api/products")).andExpect(jsonPath("$.totalElements").value(1));

        jdbc.update("UPDATE products SET status = 'INACTIVE' WHERE id = ?", keyboard.id());
        mvc.perform(get("/api/products")).andExpect(jsonPath("$.totalElements").value(1));

        products.save(new Product(null, "CACHE-02", "Chuột cache", "", new BigDecimal("50000"), 1,
                ProductStatus.ACTIVE, null));
        mvc.perform(get("/api/products"))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].sku").value("CACHE-02"));
    }

    @TestConfiguration
    static class CacheConfig {
        @Bean
        @Primary
        ProductCatalogCache inMemoryProductCatalogCache() {
            return new ProductCatalogCache() {
                private final Map<Long, Product> details = new ConcurrentHashMap<>();
                private final Map<String, ProductPage> pages = new ConcurrentHashMap<>();
                private final AtomicLong generation = new AtomicLong();

                @Override public Optional<Product> getProduct(Long id) { return Optional.ofNullable(details.get(id)); }
                @Override public void putProduct(Product product) { details.put(product.id(), product); }
                @Override public long listGeneration() { return generation.get(); }
                @Override public Optional<ProductPage> getPage(long gen, String q, int page, int size) {
                    return Optional.ofNullable(pages.get(gen + "|" + q + "|" + page + "|" + size));
                }
                @Override public void putPage(long gen, String q, int page, int size, ProductPage value) {
                    pages.put(gen + "|" + q + "|" + page + "|" + size, value);
                }
                @Override public void evictProducts(Collection<Long> ids) {
                    ids.forEach(details::remove);
                    generation.incrementAndGet();
                }
            };
        }
    }
}
