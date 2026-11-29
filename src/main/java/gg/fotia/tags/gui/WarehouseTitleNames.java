package gg.fotia.tags.gui;

import gg.fotia.tags.FotiaTags;
import gg.fotia.tags.tag.Tag;
import gg.fotia.translator.bridge.PaperTranslatorBridge;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

/** 内置称号随玩家语言切换，服主改名及玩家自定义文本保留原意。 */
final class WarehouseTitleNames {
    private final Map<String, String> originals = new HashMap<>();
    private final Map<String, String> keys = new HashMap<>();

    WarehouseTitleNames(FotiaTags plugin) {
        try (var file = plugin.getResource("tags.yml")) {
            if (file == null) return;
            var defaults = YamlConfiguration.loadConfiguration(new InputStreamReader(file, StandardCharsets.UTF_8));
            var names = defaults.getConfigurationSection("tags");
            if (names != null) for (String id : names.getKeys(false))
                originals.put(id, names.getString(id + ".display-name", id));
        } catch (IOException error) { throw new IllegalStateException("读取内置称号名称失败", error); }
    }

    void configure(ConfigurationSection yaml) {
        keys.clear();
        var section = yaml.getConfigurationSection("vision.title-language-keys");
        if (section != null) for (String id : section.getKeys(false))
            if (section.isString(id)) keys.put(id, section.getString(id));
    }
    String name(String locale, Tag tag) {
        String key = keys.get(tag.getId());
        if (key == null && tag.getDisplayName().equals(originals.get(tag.getId()))) key = "records.titles." + tag.getId();
        return key == null ? tag.getDisplayName() : PaperTranslatorBridge.text("fotiavision", locale, key, tag.getDisplayName());
    }
    static String locale(Player p) { return PaperTranslatorBridge.locale(p, p.getLocale()); }
}
