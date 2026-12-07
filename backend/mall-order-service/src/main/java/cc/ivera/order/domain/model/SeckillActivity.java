package cc.ivera.order.domain.model;

import lombok.Data;

import java.util.Date;

/**
 * 秒杀活动领域模型（t_seckill_activity）。
 */
@Data
public class SeckillActivity {
    private Long id;
    private String title;
    private Long productId;
    private String productTitle;
    private String skuSpecText;
    private Integer originalPrice;
    private Integer seckillPrice;
    private Integer seckillStock;
    private Integer availableStock;
    private Integer soldCount;
    private Integer perUserLimit;
    private Date startTime;
    private Date endTime;
    private String status;
    private Date createTime;
    private Date updateTime;
}
