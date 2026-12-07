package cc.ivera.order.application.dto;

import lombok.Data;

import jakarta.validation.constraints.NotBlank;

@Data
public class CheckoutRequest {
    @NotBlank
    private String paymentType;
    private Long paymentAppId;
    /**
     * 可选：使用的用户优惠券 ID（t_user_coupon.id）
     */
    private Long userCouponId;
    /**
     * 收货地址簿地址 ID，传了则从地址簿取（覆盖 receiverName/Phone/Address），不传走手工输入或模拟值
     */
    private Long addressId;
    /**
     * 收货人姓名（物流模拟，缺省用模拟值）
     */
    private String receiverName;
    /**
     * 收货人电话（物流模拟，缺省用模拟值）
     */
    private String receiverPhone;
    /**
     * 收货地址（物流模拟，缺省用模拟值）
     */
    private String receiverAddress;
}
