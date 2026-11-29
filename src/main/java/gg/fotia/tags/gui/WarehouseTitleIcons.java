package gg.fotia.tags.gui;

import gg.fotia.tags.FotiaTags;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** 纸质称号使用像素徽章，也可按服主配置展示称号本身的物品模型。 */
final class WarehouseTitleIcons {
    private static final List<String> BADGES = List.of("tag", "shield", "crest", "crown", "laurel", "gem",
            "prism", "star", "ribbon", "pick", "quill", "flame");
    private final FotiaTags plugin;
    private final Map<String, Integer> mapped = new HashMap<>();
    private boolean models;

    WarehouseTitleIcons(FotiaTags plugin) { this.plugin = plugin; }

    void configure(ConfigurationSection yaml, ConfigurationSection bundled) {
        mapped.clear(); models = yaml.getBoolean("vision.use-item-models", bundled.getBoolean("vision.use-item-models", false));
        var section = yaml.getConfigurationSection("vision.badges");
        if (section == null) section = bundled.getConfigurationSection("vision.badges");
        if (section == null) return;
        for (int index = 0; index < BADGES.size(); index++)
            for (String id : section.getStringList(BADGES.get(index))) mapped.put(id, index);
    }

    String badge(WarehouseTitles.Entry row) {
        return String.valueOf((char)(0xe780 + mapped.getOrDefault(row.id(), row.custom() ? BADGES.indexOf("quill") : 0)));
    }

    ItemStack item(Player player, WarehouseTitles.Entry row) {
        Material material; String model; int data;
        if (row.custom()) {
            var tag = plugin.getTagManager().getCustomTag(player.getUniqueId(), row.id());
            var icon = tag == null ? null : plugin.getCustomTagManager().getIcon(tag.getIconId());
            if (icon == null) return null;
            material = icon.material(); model = icon.itemModel(); data = icon.customModelData();
        } else {
            var tag = plugin.getTagManager().getTag(row.id());
            if (tag == null) return null;
            material = tag.getMaterial(); model = tag.getItemModel(); data = tag.getCustomModelData();
        }
        if (material == null || material.isAir() || !material.isItem()) return null;
        boolean modelAvailable = models && (model != null && !model.isBlank() || data > 0);
        if (!modelAvailable && material == Material.PAPER) return null;
        var item = new ItemStack(material);
        if (modelAvailable) {
            var meta = item.getItemMeta();
            if (model != null && !model.isBlank()) GuiItemMetaCompat.setItemModel(meta, model);
            if (data > 0) GuiItemMetaCompat.setCustomModelData(meta, data);
            item.setItemMeta(meta);
        }
        return item;
    }
}
