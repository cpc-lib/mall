package cc.ivera.product.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 库存四桶与幂等锚的 DM8 集成测试：验证 Mapper 中条件 UPDATE 与唯一键在真实数据库上的行为。
 */
class ProductStockMapperIT extends Dm8ItSupport {

    private final List<Long> createdProductIds = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (Long productId : createdProductIds) {
            jdbc.update("DELETE FROM t_inventory_transaction WHERE product_id = ?", productId);
            jdbc.update("DELETE FROM t_product WHERE id = ?", productId);
        }
        createdProductIds.clear();
    }

    @Test
    void reserveStock_movesAvailableToLocked() {
        long productId = insertProduct(10);

        int affected = productMapper.reserveStock(productId, 3);

        assertThat(affected).isEqualTo(1);
        assertThat(bucketsOf(productId)).isEqualTo(new Buckets(7, 3, 0, 0));
    }

    @Test
    void reserveStock_keepsBucketsWhenAvailableIsInsufficient() {
        long productId = insertProduct(2);

        int affected = productMapper.reserveStock(productId, 3);

        assertThat(affected).isZero();
        assertThat(bucketsOf(productId)).isEqualTo(new Buckets(2, 0, 0, 0));
    }

    @Test
    void reserveStock_rollsBackWithTransaction() {
        long productId = insertProduct(5);

        assertThatThrownBy(() -> transactionTemplate.execute(status -> {
            assertThat(productMapper.reserveStock(productId, 2)).isEqualTo(1);
            throw new IllegalStateException("rollback");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(bucketsOf(productId)).isEqualTo(new Buckets(5, 0, 0, 0));
    }

    @Test
    void inventoryTransaction_rejectsDuplicateBizNo() {
        long productId = insertProduct(1);
        String bizNo = "ORDER_RESERVE:IT-" + productId;

        insertTransaction(bizNo, productId);

        assertThatThrownBy(() -> insertTransaction(bizNo, productId))
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    private long insertProduct(int availableStock) {
        long spuId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
        jdbc.update("""
                INSERT INTO t_product
                    (spu_id, title, spec_key, is_default, price, available_stock,
                     locked_stock, sold_stock, lost_stock, product_status)
                VALUES (?, ?, 'DEFAULT', '1', 100, ?, 0, 0, 0, 'ENABLED')
                """, spuId, "IT-商品-" + spuId, availableStock);
        Long productId = jdbc.queryForObject("SELECT id FROM t_product WHERE spu_id = ?", Long.class, spuId);
        assertThat(productId).isNotNull();
        createdProductIds.add(productId);
        return productId;
    }

    private void insertTransaction(String bizNo, long productId) {
        jdbc.update("""
                INSERT INTO t_inventory_transaction
                    (biz_no, biz_type, product_id, available_delta, locked_delta, sold_delta, lost_delta, operation_status)
                VALUES (?, 'ORDER_RESERVE', ?, -1, 1, 0, 0, 'SUCCESS')
                """, bizNo, productId);
    }

    private Buckets bucketsOf(long productId) {
        return jdbc.queryForObject("""
                SELECT available_stock, locked_stock, sold_stock, lost_stock
                FROM t_product WHERE id = ?
                """, (rs, rowNum) -> new Buckets(
                rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4)), productId);
    }

    private record Buckets(int available, int locked, int sold, int lost) {
    }
}
