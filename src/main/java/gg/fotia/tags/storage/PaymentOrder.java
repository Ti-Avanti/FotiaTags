package gg.fotia.tags.storage;

import java.util.UUID;

/** 仅保留未结算的业务订单，金额与支付渠道一经写入不再从配置读取。 */
public record PaymentOrder(UUID id, UUID player, String provider, double amount, boolean legacy) {
    public PaymentOrder {
        if (!Double.isFinite(amount) || amount < 0) throw new IllegalArgumentException("Invalid payment amount");
    }

    public boolean vault() { return "vault".equals(provider); }
}
