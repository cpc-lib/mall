package cc.ivera.payment.application.impl;

import cc.ivera.payment.application.PaymentChannelService;
import cc.ivera.payment.domain.model.PaymentChannel;
import cc.ivera.payment.domain.repository.PaymentChannelRepository;
import cc.ivera.payment.application.dto.PaymentChannelRequest;
import cc.ivera.shared.domain.exception.BizException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.util.List;

@Service
public class PaymentChannelServiceImpl implements PaymentChannelService {

    private static final String ENABLED = "ENABLED";
    private static final String DISABLED = "DISABLED";
    /** 返回前端的私钥/密钥掩码；前端回传该值表示不修改原值。 */
    private static final String MASKED_VALUE = "******";

    private final PaymentChannelRepository paymentChannelRepository;
    private final ObjectMapper objectMapper;

    public PaymentChannelServiceImpl(PaymentChannelRepository paymentChannelRepository,
                                     ObjectMapper objectMapper) {
        this.paymentChannelRepository = paymentChannelRepository;
        this.objectMapper = objectMapper;
    }

    @Override
    public PaymentChannel getById(Long id) {
        return maskSecrets(paymentChannelRepository.findById(id));
    }

    @Override
    public PaymentChannel getByChannelCode(String channelCode) {
        // 供支付/退款流程内部使用，必须保留原始凭据，不能掩码
        return paymentChannelRepository.findByChannelCode(channelCode);
    }

    @Override
    public List<PaymentChannel> listEnabledChannels() {
        return maskSecrets(paymentChannelRepository.listEnabled());
    }

    @Override
    public List<PaymentChannel> listAllChannels() {
        return maskSecrets(paymentChannelRepository.listAll());
    }

    @Override
    public PaymentChannel createChannel(PaymentChannelRequest request) {
        validateRequest(request, null);

        PaymentChannel channel = new PaymentChannel();
        copyRequestToEntity(request, channel);
        paymentChannelRepository.save(channel);
        return maskSecrets(channel);
    }

    @Override
    public PaymentChannel updateChannel(Long id, PaymentChannelRequest request) {
        if (id == null) {
            throw new BizException("渠道ID不能为空");
        }
        PaymentChannel exist = paymentChannelRepository.findById(id);
        if (exist == null) {
            throw new BizException("支付渠道不存在");
        }
        validateRequest(request, id);
        copyRequestToEntity(request, exist);
        paymentChannelRepository.update(exist);
        return maskSecrets(paymentChannelRepository.findById(id));
    }

    @Override
    public PaymentChannel updateChannelStatus(Long id, String status) {
        if (id == null) {
            throw new BizException("渠道ID不能为空");
        }
        validateStatus(status);
        PaymentChannel channel = paymentChannelRepository.findById(id);
        if (channel == null) {
            throw new BizException("支付渠道不存在");
        }
        if (channel.isDeprecatedChannel() && ENABLED.equals(status)) {
            throw new BizException("已废弃的支付渠道禁止重新启用");
        }
        channel.setChannelStatus(status);
        paymentChannelRepository.update(channel);
        return maskSecrets(paymentChannelRepository.findById(id));
    }

    @Override
    public void deleteChannel(Long id) {
        if (id == null) {
            throw new BizException("渠道ID不能为空");
        }
        PaymentChannel channel = paymentChannelRepository.findById(id);
        if (channel == null) {
            throw new BizException("支付渠道不存在");
        }
        paymentChannelRepository.deleteById(id);
    }

    private void validateRequest(PaymentChannelRequest request, Long currentId) {
        if (request == null) {
            throw new BizException("支付渠道参数不能为空");
        }
        if (!StringUtils.hasText(request.getChannelName())) {
            throw new BizException("渠道名称不能为空");
        }
        if (!StringUtils.hasText(request.getChannelCode())) {
            throw new BizException("渠道编码不能为空");
        }
        String status = defaultStatus(request.getChannelStatus());
        validateStatus(status);
        validateJsonObject(request.getConfigParams(), "渠道配置参数必须是JSON对象");

        PaymentChannel exist = paymentChannelRepository.findByChannelCode(request.getChannelCode().trim());
        if (exist != null && !exist.getId().equals(currentId)) {
            throw new BizException("渠道编码已存在");
        }
    }

    private void copyRequestToEntity(PaymentChannelRequest request, PaymentChannel channel) {
        channel.setChannelName(request.getChannelName().trim());
        channel.setChannelCode(request.getChannelCode().trim());
        String deprecatedFlag = resolveDeprecated(request.getDeprecated(), channel.getDeprecated());
        channel.setDeprecated(deprecatedFlag);
        channel.setChannelStatus("1".equals(deprecatedFlag) ? DISABLED : defaultStatus(request.getChannelStatus()));
        channel.setChannelDesc(trimToNull(request.getChannelDesc()));
        channel.setConfigParams(trimToNull(request.getConfigParams()));
        // 微信商户信息
        channel.setAppid(trimToNull(request.getAppid()));
        channel.setMchId(trimToNull(request.getMchId()));
        channel.setMchSerialNo(trimToNull(request.getMchSerialNo()));
        channel.setPrivateKey(keepIfMasked(request.getPrivateKey(), channel.getPrivateKey()));
        channel.setApiV3Key(keepIfMasked(request.getApiV3Key(), channel.getApiV3Key()));
        channel.setPartnerKey(keepIfMasked(request.getPartnerKey(), channel.getPartnerKey()));
        // 支付宝商户信息
        channel.setAlipayAppId(trimToNull(request.getAlipayAppId()));
        channel.setSellerId(trimToNull(request.getSellerId()));
        channel.setMerchantPrivateKey(keepIfMasked(request.getMerchantPrivateKey(), channel.getMerchantPrivateKey()));
        channel.setAlipayPublicKey(trimToNull(request.getAlipayPublicKey()));
        // YunGouOS 商户信息
        channel.setYungouosMchId(trimToNull(request.getYungouosMchId()));
        channel.setYungouosKey(keepIfMasked(request.getYungouosKey(), channel.getYungouosKey()));
        // Stripe 商户信息
        channel.setStripeSecretKey(keepIfMasked(request.getStripeSecretKey(), channel.getStripeSecretKey()));
        channel.setStripePublishableKey(trimToNull(request.getStripePublishableKey()));
        channel.setStripeWebhookSecret(keepIfMasked(request.getStripeWebhookSecret(), channel.getStripeWebhookSecret()));
        // PayPal 商户信息
        channel.setPaypalClientId(trimToNull(request.getPaypalClientId()));
        channel.setPaypalClientSecret(keepIfMasked(request.getPaypalClientSecret(), channel.getPaypalClientSecret()));
        channel.setPaypalWebhookId(trimToNull(request.getPaypalWebhookId()));
        channel.setSortOrder(request.getSortOrder() == null ? 0 : request.getSortOrder());
    }

    private String resolveDeprecated(String requested, String current) {
        if (!StringUtils.hasText(requested)) {
            return "1".equals(current) ? "1" : "0";
        }
        String trimmed = requested.trim();
        if (!"0".equals(trimmed) && !"1".equals(trimmed)) {
            throw new BizException("废弃标记只能是0或1");
        }
        return trimmed;
    }

    private String defaultStatus(String status) {
        return StringUtils.hasText(status) ? status.trim() : ENABLED;
    }

    private void validateStatus(String status) {
        if (!ENABLED.equals(status) && !DISABLED.equals(status)) {
            throw new BizException("状态只能是ENABLED或DISABLED");
        }
    }

    private void validateJsonObject(String json, String message) {
        if (!StringUtils.hasText(json)) {
            return;
        }
        try {
            if (!objectMapper.readTree(json).isObject()) {
                throw new BizException(message);
            }
        } catch (IOException e) {
            throw new BizException(message, e);
        }
    }

    private String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    /**
     * 前端回传掩码值时保留数据库原值，避免编辑非密钥字段时把密钥覆盖成 "******"。
     */
    private String keepIfMasked(String value, String current) {
        return MASKED_VALUE.equals(value) ? current : trimToNull(value);
    }

    private PaymentChannel maskSecrets(PaymentChannel channel) {
        if (channel == null) {
            return null;
        }
        channel.setPrivateKey(mask(channel.getPrivateKey()));
        channel.setApiV3Key(mask(channel.getApiV3Key()));
        channel.setPartnerKey(mask(channel.getPartnerKey()));
        channel.setMerchantPrivateKey(mask(channel.getMerchantPrivateKey()));
        channel.setYungouosKey(mask(channel.getYungouosKey()));
        channel.setStripeSecretKey(mask(channel.getStripeSecretKey()));
        channel.setStripeWebhookSecret(mask(channel.getStripeWebhookSecret()));
        channel.setPaypalClientSecret(mask(channel.getPaypalClientSecret()));
        return channel;
    }

    private List<PaymentChannel> maskSecrets(List<PaymentChannel> channels) {
        if (channels != null) {
            channels.forEach(this::maskSecrets);
        }
        return channels;
    }

    private String mask(String value) {
        return StringUtils.hasText(value) ? MASKED_VALUE : value;
    }
}
