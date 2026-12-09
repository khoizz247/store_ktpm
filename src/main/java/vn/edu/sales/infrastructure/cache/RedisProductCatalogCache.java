package vn.edu.sales.infrastructure.cache;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import vn.edu.sales.application.port.out.ProductCatalogCache;
import vn.edu.sales.application.port.out.ProductPage;
import vn.edu.sales.domain.model.Product;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

public class RedisProductCatalogCache implements ProductCatalogCache {
    private static final Logger log = LoggerFactory.getLogger(RedisProductCatalogCache.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final String prefix;
    private final Duration detailTtl;
    private final Duration listTtl;

    public RedisProductCatalogCache(StringRedisTemplate redis, ObjectMapper json, String prefix,
                                    Duration detailTtl, Duration listTtl) {
        this.redis = Objects.requireNonNull(redis);
        this.json = Objects.requireNonNull(json);
        this.prefix = prefix == null || prefix.isBlank() ? "store" : prefix.trim();
        this.detailTtl = requirePositive(detailTtl, "detailTtl");
        this.listTtl = requirePositive(listTtl, "listTtl");
    }

    @Override
    public Optional<Product> getProduct(Long id) {
        return read(productKey(id), Product.class);
    }

    @Override
    public void putProduct(Product product) {
        if (product == null || product.id() == null) return;
        write(productKey(product.id()), product, detailTtl);
    }

    @Override
    public long listGeneration() {
        try {
            String value = redis.opsForValue().get(generationKey());
            return value == null ? 0 : Long.parseLong(value);
        } catch (RuntimeException e) {
            warn("đọc generation", e);
            return -1;
        }
    }

    @Override
    public Optional<ProductPage> getPage(long generation, String query, int page, int size) {
        if (generation < 0) return Optional.empty();
        return read(pageKey(generation, query, page, size), ProductPage.class);
    }

    @Override
    public void putPage(long generation, String query, int page, int size, ProductPage value) {
        if (generation < 0 || value == null) return;
        write(pageKey(generation, query, page, size), value, listTtl);
    }

    @Override
    public void evictProducts(Collection<Long> productIds) {
        List<Long> ids = productIds == null ? List.of() : productIds.stream().filter(Objects::nonNull).distinct().toList();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            // Chỉ xóa sau khi commit, không chạm Redis khi transaction còn giữ khóa dòng.
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    evictNow(ids);
                }
            });
        } else {
            evictNow(ids);
        }
    }

    private void evictNow(List<Long> ids) {
        try {
            if (!ids.isEmpty()) redis.delete(ids.stream().map(this::productKey).toList());
            redis.opsForValue().increment(generationKey());
        } catch (RuntimeException e) {
            warn("xóa cache", e);
        }
    }

    private <T> Optional<T> read(String key, Class<T> type) {
        try {
            String value = redis.opsForValue().get(key);
            return value == null ? Optional.empty() : Optional.of(json.readValue(value, type));
        } catch (Exception e) {
            warn("đọc " + key, e);
            return Optional.empty();
        }
    }

    private void write(String key, Object value, Duration ttl) {
        try {
            redis.opsForValue().set(key, json.writeValueAsString(value), ttl);
        } catch (Exception e) {
            warn("ghi " + key, e);
        }
    }

    String productKey(Long id) {
        return prefix + ":product:" + id;
    }

    String generationKey() {
        return prefix + ":list:generation";
    }

    String pageKey(long generation, String query, int page, int size) {
        String normalized = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        // Base64 URL-safe để từ khóa người dùng không phá cấu trúc khóa (dấu ':' , khoảng trắng, unicode).
        String encoded = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(normalized.getBytes(StandardCharsets.UTF_8));
        return prefix + ":list:" + generation + ":" + page + ":" + size + ":" + encoded;
    }

    private void warn(String action, Exception e) {
        log.warn("Redis product cache: lỗi khi {} – dùng database thay thế ({})", action, e.toString());
    }

    private static Duration requirePositive(Duration ttl, String name) {
        if (ttl == null || ttl.isZero() || ttl.isNegative())
            throw new IllegalArgumentException(name + " phải > 0");
        return ttl;
    }
}
