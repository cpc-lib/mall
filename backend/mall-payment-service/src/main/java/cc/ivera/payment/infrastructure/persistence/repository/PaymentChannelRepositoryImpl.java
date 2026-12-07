package cc.ivera.payment.infrastructure.persistence.repository;

import cc.ivera.payment.domain.model.PaymentChannel;
import cc.ivera.payment.domain.repository.PaymentChannelRepository;
import cc.ivera.payment.infrastructure.persistence.converter.PaymentChannelPOConverter;
import cc.ivera.payment.infrastructure.persistence.mapper.PaymentChannelMapper;
import cc.ivera.payment.infrastructure.persistence.po.PaymentChannelPO;
import cc.ivera.shared.security.SecretCipher;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 支付渠道仓储实现：敏感商户凭据落库自动执行 AES-256-GCM 加密，读取自动解密（向后兼容历史明文行）。
 */
@Repository
public class PaymentChannelRepositoryImpl implements PaymentChannelRepository {

    private static final String ENABLED = "ENABLED";

    private final PaymentChannelMapper paymentChannelMapper;
    private final SecretCipher secretCipher;

    public PaymentChannelRepositoryImpl(PaymentChannelMapper paymentChannelMapper) {
        this(paymentChannelMapper, "");
    }

    @Autowired
    public PaymentChannelRepositoryImpl(PaymentChannelMapper paymentChannelMapper,
                                        @Value("${mall.crypto.secret-key:${MALL_CRYPTO_SECRET_KEY:mall-dev-crypto-key-2026}}") String masterKey) {
        this.paymentChannelMapper = paymentChannelMapper;
        this.secretCipher = new SecretCipher(masterKey);
    }

    @Override
    public void save(PaymentChannel channel) {
        PaymentChannelPO po = encryptSecrets(PaymentChannelPOConverter.toPO(channel));
        paymentChannelMapper.insert(po);
        channel.setId(po.getId());
        channel.setCreateTime(po.getCreateTime());
        channel.setUpdateTime(po.getUpdateTime());
    }

    @Override
    public void update(PaymentChannel channel) {
        paymentChannelMapper.updateById(encryptSecrets(PaymentChannelPOConverter.toPO(channel)));
    }

    @Override
    public void deleteById(Long id) {
        paymentChannelMapper.deleteById(id);
    }

    @Override
    public PaymentChannel findById(Long id) {
        return decryptSecrets(PaymentChannelPOConverter.toDomain(paymentChannelMapper.selectById(id)));
    }

    @Override
    public PaymentChannel findByChannelCode(String channelCode) {
        return decryptSecrets(PaymentChannelPOConverter.toDomain(paymentChannelMapper.selectOne(
            new LambdaQueryWrapper<PaymentChannelPO>().eq(PaymentChannelPO::getChannelCode, channelCode))));
    }

    @Override
    public List<PaymentChannel> listEnabled() {
        return list(new LambdaQueryWrapper<PaymentChannelPO>()
            .eq(PaymentChannelPO::getChannelStatus, ENABLED)
            .and(w -> w.isNull(PaymentChannelPO::getDeprecated).or().ne(PaymentChannelPO::getDeprecated, "1")));
    }

    @Override
    public List<PaymentChannel> listAll() {
        return list(new LambdaQueryWrapper<PaymentChannelPO>());
    }

    private List<PaymentChannel> list(LambdaQueryWrapper<PaymentChannelPO> wrapper) {
        return paymentChannelMapper.selectList(wrapper
                .orderByAsc(PaymentChannelPO::getSortOrder)
                .orderByDesc(PaymentChannelPO::getUpdateTime))
            .stream()
            .map(PaymentChannelPOConverter::toDomain)
            .map(this::decryptSecrets)
            .collect(Collectors.toList());
    }

    private PaymentChannelPO encryptSecrets(PaymentChannelPO po) {
        if (po == null || !secretCipher.isEnabled()) {
            return po;
        }
        po.setPrivateKey(secretCipher.encrypt(po.getPrivateKey()));
        po.setApiV3Key(secretCipher.encrypt(po.getApiV3Key()));
        po.setPartnerKey(secretCipher.encrypt(po.getPartnerKey()));
        po.setMerchantPrivateKey(secretCipher.encrypt(po.getMerchantPrivateKey()));
        po.setYungouosKey(secretCipher.encrypt(po.getYungouosKey()));
        po.setStripeSecretKey(secretCipher.encrypt(po.getStripeSecretKey()));
        po.setStripeWebhookSecret(secretCipher.encrypt(po.getStripeWebhookSecret()));
        po.setPaypalClientSecret(secretCipher.encrypt(po.getPaypalClientSecret()));
        return po;
    }

    private PaymentChannel decryptSecrets(PaymentChannel ch) {
        if (ch == null || !secretCipher.isEnabled()) {
            return ch;
        }
        ch.setPrivateKey(secretCipher.decrypt(ch.getPrivateKey()));
        ch.setApiV3Key(secretCipher.decrypt(ch.getApiV3Key()));
        ch.setPartnerKey(secretCipher.decrypt(ch.getPartnerKey()));
        ch.setMerchantPrivateKey(secretCipher.decrypt(ch.getMerchantPrivateKey()));
        ch.setYungouosKey(secretCipher.decrypt(ch.getYungouosKey()));
        ch.setStripeSecretKey(secretCipher.decrypt(ch.getStripeSecretKey()));
        ch.setStripeWebhookSecret(secretCipher.decrypt(ch.getStripeWebhookSecret()));
        ch.setPaypalClientSecret(secretCipher.decrypt(ch.getPaypalClientSecret()));
        return ch;
    }
}
