package gg.fotia.tags.hook;

import gg.fotia.tags.FotiaTags;
import gg.fotia.tags.storage.OrderStore;
import gg.fotia.tags.storage.OrderStore.State;
import gg.fotia.tags.storage.PaymentOrder;
import org.bukkit.Bukkit;
import org.bukkit.scheduler.BukkitTask;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/** 数据库状态转换用于跨服抢占，避免同一订单既交付又退款。 */
final class PaymentRecovery {
    private final FotiaTags plugin;
    private final PaymentManager payments;
    private final OrderStore store;
    private final Executor main;
    private BukkitTask task;
    private boolean scanning;
    private long graceMillis;

    PaymentRecovery(FotiaTags plugin, PaymentManager payments, Executor main) {
        this.plugin = plugin;
        this.payments = payments;
        this.main = main;
        store = plugin.getDatabaseManager().orders();
    }

    void start() {
        stop();
        var config = plugin.getConfigManager().getConfig();
        long interval = Math.max(5, config.getInt("settings.order-recovery-interval", 60));
        graceMillis = Math.max(30, config.getInt("settings.order-recovery-grace", 120)) * 1000L;
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::scan, 20L, interval * 20L);
    }

    void stop() {
        if (task != null) task.cancel();
    }

    private void scan() {
        if (scanning) return;
        scanning = true;
        store.overdue(System.currentTimeMillis() - graceMillis).whenCompleteAsync((list, error) -> {
            scanning = false;
            if (error != null) {
                plugin.getLogger().warning("Failed to load pending tag orders: " + error);
                return;
            }
            for (var pending : list) {
                recover(pending).whenComplete((ok, failure) -> {
                    if (failure != null || !Boolean.TRUE.equals(ok))
                        plugin.getLogger().warning("Pending tag order " + pending.order().id()
                                + (failure == null ? "" : " " + failure));
                });
            }
        }, main);
    }

    private CompletableFuture<Boolean> recover(OrderStore.Pending pending) {
        var order = pending.order();
        var state = pending.state();
        if (order.vault() && (state == State.CHARGING || state == State.REFUNDING)) {
            // Vault 无订单查询接口，进程在调用期间退出时不能猜测结果或重复入账。
            return store.move(order.id(), state, State.REVIEW).thenApply(changed -> {
                if (changed) plugin.getLogger().severe("Verify Vault " + state + " manually: " + order);
                return true;
            });
        }
        if (state == State.CHARGING) {
            return payments.pointsCharged(order).thenCompose(paid -> paid ? compensate(order, state)
                    : store.finish(order.id(), state));
        }
        return compensate(order, state);
    }

    CompletableFuture<Boolean> compensate(PaymentOrder order, State from) {
        // 交付提交结果未知时，待处理行若已随交付一起消失就不会再发起退款。
        var claim = from == State.REFUNDING && !order.vault()
                ? CompletableFuture.completedFuture(true) : store.move(order.id(), from, State.REFUNDING);
        return claim.thenComposeAsync(acquired -> {
            if (!acquired) return CompletableFuture.completedFuture(false);
            return payments.refundNow(order).thenCompose(success -> {
                if (success) return store.finish(order.id(), State.REFUNDING);
                return store.move(order.id(), State.REFUNDING, State.REFUND).thenApply(done -> false);
            });
        }, main);
    }
}
