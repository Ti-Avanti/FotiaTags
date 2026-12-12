package gg.fotia.tags.hook;

import gg.fotia.tags.FotiaTags;
import gg.fotia.tags.storage.PaymentOrder;
import gg.fotia.tags.storage.OrderStore.State;
import java.util.concurrent.Executor;
import net.milkbowl.vault.economy.Economy;
import org.black_ixx.playerpoints.PlayerPoints;
import org.black_ixx.playerpoints.PlayerPointsAPI;
import org.bukkit.Bukkit;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;

public class PaymentManager {

    private final FotiaTags plugin;
    private Economy economy;
    private PlayerPointsAPI playerPointsApi;
    private final PaymentRecovery recovery;
    private final Executor main;

    public PaymentManager(FotiaTags plugin) {
        this.plugin = plugin;
        main = task -> Bukkit.getScheduler().runTask(plugin, task);
        recovery = new PaymentRecovery(plugin, this, main);
        reload();
    }

    public void reload() {
        this.economy = null;
        this.playerPointsApi = null;

        if (Bukkit.getPluginManager().getPlugin("Vault") != null) {
            RegisteredServiceProvider<Economy> registration = Bukkit.getServicesManager().getRegistration(Economy.class);
            if (registration != null) {
                this.economy = registration.getProvider();
            }
        }

        if (Bukkit.getPluginManager().getPlugin("PlayerPoints") instanceof PlayerPoints playerPoints) {
            this.playerPointsApi = playerPoints.getAPI();
        }
        recovery.start();
    }

    public String getProvider() {
        return plugin.getConfigManager().getConfig().getString("custom-tags.purchase.provider", "vault").toLowerCase();
    }

    public boolean isAvailable() {
        return isAvailable(createSnapshot());
    }

    public boolean isAvailable(PaymentSnapshot snapshot) {
        return switch (snapshot.provider()) {
            case "playerpoints" -> playerPointsApi != null;
            case "vault" -> economy != null;
            default -> false;
        };
    }

    public String getPriceText() {
        return getPriceText(createSnapshot());
    }

    public String getPriceText(PaymentSnapshot snapshot) {
        return switch (snapshot.provider()) {
            case "playerpoints" -> (int) Math.floor(snapshot.amount()) + " PlayerPoints";
            case "vault" -> snapshot.amount() + " 金币";
            default -> snapshot.provider();
        };
    }

    public boolean hasEnough(Player player) {
        return hasEnough(player, createSnapshot());
    }

    public boolean hasEnough(Player player, PaymentSnapshot snapshot) {
        return switch (snapshot.provider()) {
            case "playerpoints" -> playerPointsApi != null
                    && playerPointsApi.available(player.getUniqueId(), "FotiaTags") >= (int) Math.floor(snapshot.amount());
            case "vault" -> economy != null
                    && economy.has(player, snapshot.amount());
            default -> false;
        };
    }

    public CompletableFuture<Boolean> charge(Player player, PaymentSnapshot price, UUID id) {
        if (price.amount() == 0) return CompletableFuture.completedFuture(true);
        var order = new PaymentOrder(id, player.getUniqueId(), price.provider(), price.amount(), false);
        var store = plugin.getDatabaseManager().orders();
        return store.prepare(order).thenComposeAsync(ignored -> {
            if (!player.isOnline() || !isAvailable(price)) return CompletableFuture.completedFuture(false);
            if (order.vault()) {
                return CompletableFuture.completedFuture(economy.withdrawPlayer(player, order.amount()).transactionSuccess());
            }
            return Points.charge(playerPointsApi, order.player(), id, (int) order.amount());
        }, main).thenCompose(paid -> paid ? store.move(id, State.CHARGING, State.PAID)
                : store.finish(id, State.CHARGING).thenApply(done -> false))
                .handleAsync((ok, failure) -> {
                    if (failure != null) plugin.getLogger().warning("Payment " + id + " requires reconciliation: " + failure);
                    return failure == null && Boolean.TRUE.equals(ok);
                }, main);
    }

    public void shutdown() {
        recovery.stop();
    }

    public PaymentSnapshot createSnapshot() {
        return switch (getProvider()) {
            case "playerpoints" -> new PaymentSnapshot("playerpoints", getPlayerPointsPrice());
            case "vault" -> new PaymentSnapshot("vault", getVaultPrice());
            default -> new PaymentSnapshot(getProvider(), 0.0);
        };
    }

    public PaymentSnapshot createSnapshot(String provider, double amount) {
        String normalized = provider == null ? "" : provider.toLowerCase();
        return new PaymentSnapshot(normalized, Math.max(0.0, amount));
    }

    public CompletableFuture<Boolean> refund(Player player, String provider, double amount, UUID id, boolean legacy) {
        if (amount <= 0) return CompletableFuture.completedFuture(true);
        var order = new PaymentOrder(id, player.getUniqueId(), provider, amount, legacy);
        return recovery.compensate(order, State.PAID);
    }

    public CompletableFuture<Boolean> refundDeleted(PaymentOrder order) {
        return recovery.compensate(order, State.REFUND);
    }

    CompletableFuture<Boolean> pointsCharged(PaymentOrder order) {
        if (playerPointsApi == null) return CompletableFuture.failedFuture(new IllegalStateException("PlayerPoints unavailable"));
        return Points.charged(playerPointsApi, order);
    }

    CompletableFuture<Boolean> refundNow(PaymentOrder order) {
        if (order.vault()) {
            return CompletableFuture.completedFuture(economy != null
                    && economy.depositPlayer(Bukkit.getOfflinePlayer(order.player()), order.amount()).transactionSuccess());
        }
        if (!"playerpoints".equals(order.provider()) || playerPointsApi == null) return CompletableFuture.completedFuture(false);
        return Points.refund(playerPointsApi, order.player(), order.id(), (int) order.amount(), order.legacy());
    }

    private static final class Points {
        static CompletableFuture<Boolean> charged(PlayerPointsAPI api, PaymentOrder order) {
            return api.getTransaction(order.id().toString()).thenApply(found -> found.isPresent()
                    && order.player().equals(found.get().getPlayerId())
                    && "FotiaTags".equals(found.get().getActor())
                    && !"REFUNDED".equals(found.get().getStatus()));
        }

        static CompletableFuture<Boolean> charge(PlayerPointsAPI api, UUID player, UUID order, int amount) {
            if (amount == 0) return CompletableFuture.completedFuture(true);
            return api.spendAsync(player, order, amount, "Tag", "FotiaTags", true).thenApply(receipt -> true);
        }

        static CompletableFuture<Boolean> refund(PlayerPointsAPI api, UUID player, UUID order, int amount, boolean legacy) {
            if (amount == 0) return CompletableFuture.completedFuture(true);
            // 只有升级前的称号没有消费订单，历史扣款全部来自永久点券。
            return (legacy ? api.commerce().giveLevelReward(player, amount, 0, order)
                    : api.refundSpendAsync(player, order, amount, "FotiaTags")).thenApply(receipt -> true);
        }
    }

    public double getVaultPrice() {
        return Math.max(0.0, plugin.getConfigManager().getConfig().getDouble("custom-tags.purchase.vault-price", 10000.0));
    }

    public int getPlayerPointsPrice() {
        return Math.max(0, plugin.getConfigManager().getConfig().getInt("custom-tags.purchase.playerpoints-price", 500));
    }

    public record PaymentSnapshot(String provider, double amount) {
    }
}
