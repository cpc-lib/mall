package cc.ivera.product.application.impl;

import cc.ivera.product.domain.model.ProductSpu;
import cc.ivera.product.domain.repository.ProductRepository;
import cc.ivera.product.domain.repository.ProductSpuRepository;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * ProductServiceImpl 批量品类查询单测：不启动 Spring、不依赖 DM8。
 */
class ProductServiceImplTest {

    private final ProductRepository productRepo = mock(ProductRepository.class);
    private final ProductSpuRepository spuRepo = mock(ProductSpuRepository.class);
    private final ProductServiceImpl service = new ProductServiceImpl(productRepo, spuRepo);

    @Test
    void findCategoryNamesReturnsBatchMappingAndSkipsMissingOrBlank() {
        ProductSpu phone = spu(10L, "手机");
        ProductSpu computer = spu(20L, "电脑");
        ProductSpu blank = spu(30L, " ");
        when(spuRepo.findByIds(List.of(10L, 20L, 30L, 40L))).thenReturn(List.of(phone, computer, blank));

        Map<Long, String> result = service.findCategoryNames(List.of(10L, 20L, 30L, 40L));

        assertEquals("手机", result.get(10L));
        assertEquals("电脑", result.get(20L));
        assertFalse(result.containsKey(30L));
        assertFalse(result.containsKey(40L));
    }

    @Test
    void findCategoryNamesReturnsEmptyForEmptyInput() {
        assertTrue(service.findCategoryNames(List.of()).isEmpty());
        verifyNoInteractions(spuRepo);
    }

    private static ProductSpu spu(Long id, String categoryName) {
        ProductSpu spu = new ProductSpu();
        spu.setId(id);
        spu.setCategoryName(categoryName);
        return spu;
    }
}
