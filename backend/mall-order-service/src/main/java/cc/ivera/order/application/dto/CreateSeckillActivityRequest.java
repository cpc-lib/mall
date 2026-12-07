package cc.ivera.order.application.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class CreateSeckillActivityRequest {

    @NotBlank(message = "活动标题不能为空")
    private String title;

    @NotNull(message = "商品 SKU ID 不能为空")
    private Long productId;

    @NotNull(message = "秒杀价不能为空")
    @Min(value = 1, message = "秒杀价必须大于 0 分")
    private Integer seckillPrice;

    @NotNull(message = "秒杀配额不能为空")
    @Min(value = 1, message = "秒杀配额必须大于 0")
    private Integer seckillStock;

    @Min(value = 1, message = "每人限购必须大于 0")
    private Integer perUserLimit = 1;

    @NotBlank(message = "开始时间不能为空")
    private String startTime;

    @NotBlank(message = "结束时间不能为空")
    private String endTime;
}
