package gg.fotia.tags.gradient.gui;

import gg.fotia.vision.api.FotiaVisionPanelItems;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;

final class GradientPanelItems implements FotiaVisionPanelItems {
    static final class Page implements InventoryHolder {
        final Map<Integer,Map<String,String>> effects = new HashMap<>();
        final int page, pages, capacity, count;
        Map<String,String> confirmation = Map.of();
        Inventory inventory;
        Page(int page,int pages,int capacity,int count) { this.page=page; this.pages=pages; this.capacity=capacity; this.count=count; }
        public Inventory getInventory() { return inventory; }
    }
    private final GradientMenuItemFactory items;
    private GradientPanelItems(GradientMenuItemFactory items) { this.items=items; }
    static void attach(Plugin plugin,GradientMenuItemFactory items) {
        plugin.getServer().getServicesManager().register(FotiaVisionPanelItems.class,new GradientPanelItems(items),plugin,ServicePriority.Normal);
    }
    public boolean supports(Inventory inventory) { return inventory.getHolder() instanceof Page; }
    public List<Integer> slots(Inventory inventory) { return IntStream.range(0,inventory.getSize()).boxed().toList(); }
    public Map<String,String> fields(Inventory inventory,int slot) {
        var page = (Page) inventory.getHolder();
        if (slot >= 0) return page.effects.getOrDefault(slot, Map.of());
        var fields = new HashMap<>(page.confirmation);
        fields.put("page", Integer.toString(page.page+1));
        fields.put("pages", Integer.toString(page.pages));
        fields.put("panel_capacity", Integer.toString(page.capacity));
        fields.put("entries", Integer.toString(page.count));
        return Map.copyOf(fields);
    }
    public String role(Inventory inventory,int slot) {
        var page=(Page) inventory.getHolder();
        if (page.effects.containsKey(slot)) return "entry";
        String action=items.getAction(inventory.getItem(slot));
        if (action == null) return "hidden";
        return switch (action) {
            case "select-effect", "toggle-effect" -> "entry";
            case "back","cancel" -> "back";
            case "prev-page" -> page.page>0 ? "prev" : "hidden";
            case "next-page" -> page.page+1<page.pages ? "next" : "hidden";
            case "clear" -> "clear";
            case "shop", "confirm-buy" -> "primary";
            case "close","none","" -> "hidden";
            default -> "entry";
        };
    }
}
