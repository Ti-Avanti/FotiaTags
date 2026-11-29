package gg.fotia.tags.gui;

import gg.fotia.tags.FotiaTags;
import gg.fotia.tags.tag.PlayerTagData;
import gg.fotia.tags.util.TextComponentParser;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;

/** 只列出仍持有且满足权限的称号；预览遇到外部图片标签时使用称号的显示名。 */
final class WarehouseTitles {
    record Entry(String id, String name, String preview, long expiry, boolean custom) {}
    private final FotiaTags plugin;

    private final WarehouseTitleNames names;
    WarehouseTitles(FotiaTags plugin) { this.plugin = plugin; names = new WarehouseTitleNames(plugin); }
    void configure(org.bukkit.configuration.ConfigurationSection yaml) { names.configure(yaml); }

    List<String> owned(Player player, PlayerTagData data) {
        if (data == null) return List.of();
        var ids = new ArrayList<String>();
        for (String id : data.getValidTags()) {
            var tag = plugin.getTagManager().getTag(id);
            if (tag != null && (!tag.hasPermission() || player.hasPermission(tag.getPermission()))) ids.add(id);
        }
        if (plugin.getCustomTagManager().isEnabled()) ids.addAll(data.getCustomTags().keySet());
        ids.sort(String::compareTo);
        return ids;
    }

    Entry entry(Player player, PlayerTagData data, String id, boolean requireOwnership, String locale) {
        if (id == null || id.isEmpty() || data == null) return null;
        var manager = plugin.getTagManager();
        if (manager.isCustomTagId(id)) {
            var custom = plugin.getCustomTagManager();
            var tag = manager.getCustomTag(player.getUniqueId(), id);
            if (!custom.isEnabled() || tag == null) return null;
            String prefix = plain(custom.getDisplayPrefix(tag)), suffix = plain(custom.getDisplaySuffix(tag));
            String name = (prefix + suffix).strip();
            if (name.isBlank() || image(name)) name = plain(custom.getDisplayName());
            return new Entry(id, name, sample(player, name, prefix, suffix), -1, true);
        }
        var tag = manager.getTag(id);
        if (tag == null || requireOwnership && !data.hasTag(id) || tag.hasPermission() && !player.hasPermission(tag.getPermission())) return null;
        String name = plain(names.name(locale, tag));
        return new Entry(id, name, sample(player, name, plain(tag.getPrefix()), plain(tag.getSuffix())), data.getTagExpireTime(id), false);
    }

    private static String sample(Player player, String name, String prefix, String suffix) {
        if (image(prefix) || image(suffix) || prefix.isBlank() && suffix.isBlank()) return name + " · " + player.getName();
        return prefix + player.getName() + suffix;
    }
    private static String plain(String source) {
        return PlainTextComponentSerializer.plainText().serialize(TextComponentParser.parse(source)).lines().findFirst().orElse("").strip();
    }
    private static boolean image(String text) { return text.contains("<image:") || text.contains("%image_"); }
}
