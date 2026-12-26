package dev.winterdynamic;

import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.persistence.PersistentDataType;

final class Thermometer implements Listener {
    private final NamespacedKey key;
    private final ColdManager climate;

    Thermometer(WinterDynamic plugin, ColdManager climate) {
        this.climate = climate;
        key = new NamespacedKey(plugin,"thermometer");
    }

    ItemStack item() {
        ItemStack result = new ItemStack(Material.CLOCK);
        result.editMeta(meta -> {
            meta.itemName(Component.text("Градусник",NamedTextColor.AQUA)
                    .decoration(TextDecoration.ITALIC,false));
            meta.lore(List.of(Component.text("Возьми в любую руку для замера",NamedTextColor.GRAY),
                    Component.text("ПКМ · показать температуру в чате",NamedTextColor.YELLOW)));
            meta.setEnchantmentGlintOverride(false);
            meta.setItemModel(model(0));
            meta.getPersistentDataContainer().set(key,PersistentDataType.BYTE,(byte)1);
        });
        return result;
    }

    boolean matches(ItemStack stack) {
        return stack != null && stack.getType()==Material.CLOCK
                && stack.getPersistentDataContainer().has(key,PersistentDataType.BYTE);
    }

    private NamespacedKey model(double degrees) {
        int level = (int)Math.clamp(Math.round(degrees / 5.0) + 6, 0L, 12L);
        return new NamespacedKey(key.getNamespace(),"thermometer_" + level);
    }

    void update(Player p, double degrees) {
        var inv = p.getInventory();
        var target = model(degrees);
        for (var slot : List.of(EquipmentSlot.HAND,EquipmentSlot.OFF_HAND)) {
            var stack = inv.getItem(slot);
            if (!matches(stack) || target.equals(stack.getItemMeta().getItemModel())) continue;
            stack.editMeta(meta -> {
                meta.setItemModel(target);
                meta.setEnchantmentGlintOverride(false);
            });
            inv.setItem(slot,stack);
        }
    }

    boolean held(Player p) {
        var inv = p.getInventory();
        return matches(inv.getItemInMainHand()) || matches(inv.getItemInOffHand());
    }

    void register() {
        var recipe = new ShapedRecipe(key,item());
        recipe.shape(" G ","IRI"," I ");
        recipe.setIngredient('G',Material.GLASS);
        recipe.setIngredient('I',Material.IRON_INGOT);
        recipe.setIngredient('R',Material.REDSTONE);
        if (!Bukkit.addRecipe(recipe)) throw new IllegalStateException("Cannot register thermometer");
        for (Player p : Bukkit.getOnlinePlayers()) p.discoverRecipe(key);
    }

    void unregister() { Bukkit.removeRecipe(key); }

    @EventHandler
    public void join(PlayerJoinEvent e) { e.getPlayer().discoverRecipe(key); }

    @EventHandler
    public void use(PlayerInteractEvent e) {
        if (!e.getAction().isRightClick() || !matches(e.getItem())) return;
        Player p = e.getPlayer();
        if (e.getHand()==EquipmentSlot.OFF_HAND && matches(p.getInventory().getItemInMainHand())) return;
        p.sendMessage(Component.text(climate.thermometer(p),NamedTextColor.AQUA));
    }

    void describe(Player p) {
        if (held(p)) p.sendMessage(Component.text(climate.thermometer(p),NamedTextColor.AQUA));
        else p.sendMessage(Component.text("Градусник · Верстак\n    Стекло\nЖелезо · Редстоун · Железо\n    Железо\nВозьми градусник в руку.",NamedTextColor.AQUA));
    }

    void give(Player p) {
        if (p.getInventory().addItem(item()).isEmpty())
            p.sendMessage(Component.text("Градусник добавлен в инвентарь",NamedTextColor.GREEN));
        else p.sendMessage(Component.text("Освободи место в инвентаре",NamedTextColor.RED));
    }
}
