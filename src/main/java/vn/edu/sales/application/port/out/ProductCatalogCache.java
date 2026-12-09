package vn.edu.sales.application.port.out;

import vn.edu.sales.domain.model.Product;

import java.util.Collection;
import java.util.Optional;

/**
 * Cache đọc cho danh mục sản phẩm công khai (danh sách/tìm kiếm và chi tiết).
 */
public interface ProductCatalogCache {

    Optional<Product> getProduct(Long id);

    void putProduct(Product product);

    long listGeneration();

    Optional<ProductPage> getPage(long generation, String query, int page, int size);

    void putPage(long generation, String query, int page, int size, ProductPage value);

    /**
     * Xóa chi tiết các sản phẩm và vô hiệu toàn bộ cache danh sách.
     */
    void evictProducts(Collection<Long> productIds);

    /** Dùng khi cache bị tắt hoặc trong unit test. */
    ProductCatalogCache NONE = new ProductCatalogCache() {
        @Override public Optional<Product> getProduct(Long id) { return Optional.empty(); }
        @Override public void putProduct(Product product) { }
        @Override public long listGeneration() { return 0; }
        @Override public Optional<ProductPage> getPage(long generation, String query, int page, int size) { return Optional.empty(); }
        @Override public void putPage(long generation, String query, int page, int size, ProductPage value) { }
        @Override public void evictProducts(Collection<Long> productIds) { }
    };
}
