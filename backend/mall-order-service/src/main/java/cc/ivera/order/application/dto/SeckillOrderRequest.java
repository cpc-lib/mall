package cc.ivera.order.application.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class SeckillOrderRequest {

    @Min(value = 1, message = "抢购数量必须大于 0")
    private Integer quantity = 1;

    @NotBlank(message = "支付方式不能为空")
    private String paymentType;

    private Long paymentAppId;

    private Long addressId;

    private String receiverName;

    private String receiverPhone;

    private String receiverAddress;
}
