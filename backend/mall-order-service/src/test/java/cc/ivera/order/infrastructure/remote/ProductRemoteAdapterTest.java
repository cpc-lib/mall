package cc.ivera.order.infrastructure.remote;

import cc.ivera.order.infrastructure.remote.client.ProductServiceClient;
import cc.ivera.shared.web.R;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * ProductRemoteAdapter 品类批量查询单测：不启动 Spring、不依赖 DM8。
 */
class ProductRemoteAdapterTest {

    private final ProductServiceClient client = mock(ProductServiceClient.class);
    private final ProductRemoteAdapter adapter = new ProductRemoteAdapter(client);

    @Test
    void findCategoryNamesReturnsEmptyForEmptyInput() {
        assertTrue(adapter.findCategoryNames(List.of()).isEmpty());
        verifyNoInteractions(client);
    }

    @Test
    void findCategoryNamesUnwrapsBatchResponse() {
        Map<Long, String> categories = Map.of(10L, "手机");
        when(client.findCategoryNames(List.of(10L))).thenReturn(R.ok(categories));

        assertEquals(categories, adapter.findCategoryNames(List.of(10L)));
    }
}
