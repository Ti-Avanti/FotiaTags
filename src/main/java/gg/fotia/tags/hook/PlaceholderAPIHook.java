package gg.fotia.tags.hook;

import gg.fotia.tags.FotiaTags;
import gg.fotia.tags.hook.placeholders.PlaceholderQuery;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class PlaceholderAPIHook extends PlaceholderExpansion {

    private final FotiaTags plugin;

    public PlaceholderAPIHook(FotiaTags plugin) {
        this.plugin = plugin;
    }

    @Override
    public @NotNull String getIdentifier() {
        return "fotiatags";
    }

    @Override
    public @NotNull String getAuthor() {
        return "Fotia";
    }

    @Override
    public @NotNull String getVersion() {
        return plugin.getDescription().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public @Nullable String onRequest(OfflinePlayer player, @NotNull String params) {
        PlaceholderQuery query = PlaceholderQuery.parse(params);
        if (query == null) return null;
        if (query.target() != null) {
            return plugin.getTargetTagService().query(query.field(), player, query.target());
        }
        return player == null ? "" : plugin.getTargetTagService().self(query.field(), player.getUniqueId());
    }
}
