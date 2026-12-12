package gg.fotia.tags.tag;

import gg.fotia.tags.FotiaTags;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import java.util.*;
import java.util.function.BiConsumer;

/** 主线程合并读取请求。每批完成后才提交下一批，让玩家写入有机会先执行。 */
final class PlayerRefreshQueue {
    private final FotiaTags plugin;
    private final BiConsumer<UUID, PlayerTagData> apply;
    private final Set<UUID> waiting = new LinkedHashSet<>();
    private final Set<UUID> priority = new LinkedHashSet<>();
    private final Set<UUID> loading = new HashSet<>();
    private BukkitTask next;
    private boolean busy;
    private int batchSize = 32;

    PlayerRefreshQueue(FotiaTags plugin, BiConsumer<UUID, PlayerTagData> apply) {
        this.plugin = plugin;
        this.apply = apply;
    }

    void reload() {
        batchSize = Math.max(1, Math.min(128, plugin.getConfigManager().getConfig()
                .getInt("settings.sync-batch-size", 32)));
        waiting.clear();
    }

    void syncOnline() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID id = player.getUniqueId();
            if (!loading.contains(id) && !priority.contains(id)) waiting.add(id);
        }
        schedule();
    }

    void request(UUID id) {
        if (!Bukkit.isPrimaryThread()) {
            if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> request(id));
            return;
        }
        if (Bukkit.getPlayer(id) == null) return;
        waiting.remove(id);
        // 写入完成时的新读请求必须替代正在途中的旧快照。
        loading.remove(id);
        priority.add(id);
        schedule();
    }

    void invalidate(UUID id) {
        loading.remove(id);
    }

    void forget(UUID id) {
        waiting.remove(id);
        priority.remove(id);
        loading.remove(id);
    }

    private void schedule() {
        if (busy || next != null || (priority.isEmpty() && waiting.isEmpty()) || !plugin.isEnabled()) return;
        next = Bukkit.getScheduler().runTask(plugin, this::read);
    }

    private void read() {
        next = null;
        for (var queue : List.of(priority, waiting)) {
            var it = queue.iterator();
            while (it.hasNext() && loading.size() < batchSize) {
                loading.add(it.next());
                it.remove();
            }
        }
        if (loading.isEmpty()) return;
        busy = true;
        plugin.getDatabaseManager().loadPlayers(List.copyOf(loading)).whenComplete((players, failure) -> {
            if (!plugin.isEnabled()) return;
            Bukkit.getScheduler().runTask(plugin, () -> {
                try {
                    if (failure != null) plugin.getLogger().severe("Failed to load player tags: " + failure);
                    else for (var entry : players.entrySet()) {
                        if (loading.contains(entry.getKey()) && Bukkit.getPlayer(entry.getKey()) != null)
                            apply.accept(entry.getKey(), entry.getValue());
                    }
                } finally {
                    loading.clear();
                    busy = false;
                    schedule();
                }
            });
        });
    }

    void close() {
        if (next != null) next.cancel();
        waiting.clear();
        priority.clear();
        loading.clear();
    }
}
