package gg.fotia.tags.gui;

import gg.fotia.tags.FotiaTags;
import gg.fotia.vision.api.FotiaVisionMenus;
import gg.fotia.vision.api.FotiaVisionPreviewItems;
import org.bukkit.inventory.ItemStack;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

/** 称号仓库会话；槽位按玩家刚看到的一页映射，写入走 FotiaTags 原有的异步提交。 */
public final class TitleWarehouse {
    private static final String SCREEN = "warehouse";
    private static final int SLOTS = 24;
    private static final int FIELDS = 7;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneId.systemDefault());
    private final FotiaTags plugin;
    private final WarehouseTitles titles;
    private final WarehouseTitleIcons icons;
    private boolean registered;
    private final Map<UUID, View> views = new HashMap<>();
    private int pageSize = SLOTS;
    private long refreshTicks = 40;

    private static final class View {
        final String token = UUID.randomUUID().toString();
        int page, revision;
        String filter = "all";
        boolean saving;
        List<String> ids = List.of();
        String[] displayed;
        final ItemStack[] items = new ItemStack[SLOTS];
    }

    TitleWarehouse(FotiaTags plugin) { this.plugin = plugin; titles = new WarehouseTitles(plugin); icons = new WarehouseTitleIcons(plugin); }
    public String equippedName(Player player) {
        var manager = plugin.getTagManager();
        var entry = titles.entry(player, manager.getPlayerData(player.getUniqueId()),
                manager.getCurrentTagId(player.getUniqueId()), false, WarehouseTitleNames.locale(player));
        return entry == null ? null : entry.name();
    }
    void configure(ConfigurationSection yaml, ConfigurationSection bundled) {
        icons.configure(yaml, bundled);
        titles.configure(yaml);
        pageSize = Math.max(1, Math.min(SLOTS, yaml.getInt("vision.page-size", bundled.getInt("vision.page-size", SLOTS))));
        refreshTicks = Math.max(5, yaml.getLong("vision.refresh-ticks", bundled.getLong("vision.refresh-ticks", 40)));
    }

    boolean open(Player p, int page) {
        if (!p.hasPermission("fotiatags.use") || !plugin.getServer().getPluginManager().isPluginEnabled("FotiaVision")) return false;
        var api = plugin.getServer().getServicesManager().load(FotiaVisionMenus.class);
        if (api == null || !api.hasBinding(plugin.getName(), SCREEN)) return false;
        var v = new View(); v.page = Math.max(0, page);
        if (!registered) {
            plugin.getServer().getServicesManager().register(FotiaVisionPreviewItems.class, this::preview,
                    plugin, org.bukkit.plugin.ServicePriority.Normal);
            registered = true;
        }
        views.put(p.getUniqueId(), v);
        if (!publish(p, v)) { views.remove(p.getUniqueId(), v); return false; }
        schedule(p, v);
        return true;
    }

    private boolean current(Player p, View v) {
        return current(p, v, false);
    }
    private boolean current(Player p, View v, boolean includePending) {
        if (!p.isOnline() || views.get(p.getUniqueId()) != v) return false;
        var api = plugin.getServer().getServicesManager().load(FotiaVisionMenus.class);
        if (api == null) return false;
        boolean ownsView = includePending
                ? api.isCurrentOrPending(p, plugin.getName(), SCREEN, v.token)
                : api.isShowing(p, plugin.getName(), SCREEN, v.token);
        if (!ownsView) return false;
        if (p.hasPermission("fotiatags.use")) return true;
        api.closeIfShowing(p, plugin.getName(), SCREEN, v.token);
        return false;
    }

    private void schedule(Player p, View v) {
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            if (!current(p, v, true) || !publish(p, v)) { views.remove(p.getUniqueId(), v); return; }
            schedule(p, v);
        }, refreshTicks);
    }

    private boolean publish(Player p, View v) {
        var manager = plugin.getTagManager();
        var data = manager.getPlayerData(p.getUniqueId());
        var owned = titles.owned(p, data);
        var list = owned.stream().filter(t -> v.filter.equals("all") || manager.isCustomTagId(t) == v.filter.equals("custom")).toList();
        int pages = Math.max(1, (list.size() + pageSize - 1) / pageSize);
        v.page = Math.max(0, Math.min(v.page, pages - 1));
        var ids = list.subList(v.page * pageSize, Math.min(list.size(), (v.page + 1) * pageSize));
        String locale = WarehouseTitleNames.locale(p);
        var rows = ids.stream().map(id -> titles.entry(p, data, id, true, locale)).toList();
        if (!ids.equals(v.ids)) { v.ids = ids; v.revision++; }
        String selected = data == null ? null : data.getCurrentTag();
        var active = titles.entry(p, data, manager.getCurrentTagId(p.getUniqueId()), false, locale);
        String[] a = new String[15 + SLOTS * FIELDS];
        a[0] = v.token; a[1] = Integer.toString(v.revision);
        a[2] = active == null ? "—" : active.name();
        a[3] = active == null ? "none" : active.id().equals(selected) ? "worn" : "default";
        a[4] = Integer.toString(owned.size()); a[5] = (v.page + 1) + " / " + pages;
        a[6] = mark(v.filter.equals("all")); a[7] = mark(v.filter.equals("normal")); a[8] = mark(v.filter.equals("custom"));
        a[9] = data == null ? "loading" : v.filter.equals("custom") && !plugin.getCustomTagManager().isEnabled()
                ? "custom-disabled" : list.isEmpty() ? "empty" : "blank";
        a[10] = active == null ? "" : active.preview();
        for (int i = 0; i < SLOTS; i++) {
            int n = 11 + FIELDS * i;
            var row = i < rows.size() ? rows.get(i) : null;
            a[n] = row == null ? "" : row.name();
            boolean worn = row != null && row.id().equals(selected);
            a[n + 1] = frame(row == null ? 5 : worn ? 3 : 0);
            a[n + 5] = frame(row == null ? 5 : worn ? 4 : 1);
            v.items[i] = row == null ? null : icons.item(p, row);
            a[n + 6] = row != null && v.items[i] == null ? icons.badge(row) : "";
            String term = row == null ? "blank" : row.expiry() > 0 ? "until" : "permanent";
            a[n + 2] = row != null && row.id().equals(selected) ? "worn-" + term : term;
            a[n + 3] = row == null || row.expiry() <= 0 ? "" : DATE.format(Instant.ofEpochMilli(row.expiry()));
            a[n + 4] = row == null ? "" : row.preview();
        }
        int flags = 11 + SLOTS * FIELDS;
        a[flags] = Integer.toString(rows.size());
        a[flags + 1] = selected == null || selected.isEmpty() ? "0" : "1";
        a[flags + 2] = v.page > 0 ? "1" : "0";
        a[flags + 3] = v.page + 1 < pages ? "1" : "0";
        if (Arrays.equals(a, v.displayed)) return true;
        if (!FotiaVisionMenus.tryOpen(plugin, p, SCREEN, a)) return false;
        v.displayed = a; return true;
    }
    private static String frame(int style) { return String.valueOf((char)(0xe700 + style)); }

    private ItemStack preview(Player p, String key) {
        var v = views.get(p.getUniqueId());
        if (v == null || !p.hasPermission("fotiatags.use") || !key.startsWith(v.token + "/")) return null;
        int index = slot(key.substring(v.token.length() + 1));
        return index < 0 || index >= v.ids.size() ? null : v.items[index];
    }
    private static int slot(String input) {
        if (input.isEmpty() || input.length() > 2) return -1;
        try { return Integer.parseInt(input); } catch (NumberFormatException ignored) { return -1; }
    }

    private static String mark(boolean active) { return active ? "▸ " : ""; }

    public void act(Player p, String token, String revision, String action) {
        var v = views.get(p.getUniqueId());
        if (v == null || !v.token.equals(token) || !revision.equals(Integer.toString(v.revision)) || !current(p, v) || v.saving) return;
        switch (action) {
            case "all", "normal", "custom" -> { v.filter = action; v.page = 0; }
            case "next" -> v.page++;
            case "prev" -> v.page--;
            case "clear" -> { select(p, v, null); return; }
            default -> {
                boolean off = action.startsWith("off-");
                if (!off && !action.startsWith("wear-")) return;
                int index = slot(action.substring(off ? 4 : 5));
                if (index < 0 || index >= v.ids.size()) return;
                String id = v.ids.get(index);
                var data = plugin.getTagManager().getPlayerData(p.getUniqueId());
                if (data == null || off && !id.equals(data.getCurrentTag())) return;
                select(p, v, off ? null : id); return;
            }
        }
        publish(p, v);
    }

    private void select(Player p, View v, String id) {
        var manager = plugin.getTagManager();
        var data = manager.getPlayerData(p.getUniqueId());
        if (data == null || id == null && data.getCurrentTag() == null) return;
        if (id != null && titles.entry(p, data, id, true, WarehouseTitleNames.locale(p)) == null) { publish(p, v); return; }
        if (Objects.equals(id, data.getCurrentTag())) return;
        v.saving = true;
        manager.setCurrentTagAsync(p.getUniqueId(), id).whenComplete((ignored, failure) -> {
            if (!plugin.isEnabled()) return;
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                v.saving = false;
                if (!current(p, v)) return;
                if (failure != null) plugin.getMessageManager().send(p, "gradient-operation-failed");
                publish(p, v);
            });
        });
    }
}
