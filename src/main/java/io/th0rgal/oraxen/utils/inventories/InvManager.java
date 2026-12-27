package io.th0rgal.oraxen.utils.inventories;

import dev.triumphteam.gui.guis.Gui;
import dev.triumphteam.gui.guis.GuiItem;
import dev.triumphteam.gui.guis.PaginatedGui;
import io.th0rgal.oraxen.recipes.CustomRecipe;
import io.th0rgal.oraxen.utils.SchedulerUtil;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class InvManager implements Listener {

    // Replace the cache on reload so an in-flight compute cannot republish a stale view.
    private volatile Map<UUID, PaginatedGui> itemsViews = new ConcurrentHashMap<>();

    private final Map<UUID, ScrollControl> scrollControls = new ConcurrentHashMap<>();

    private static final class ScrollControl {
        final PaginatedGui gui;
        final int slot;
        int selection = -1;

        ScrollControl(PaginatedGui gui, int slot) {
            this.gui = gui;
            this.slot = slot;
        }
    }

    void registerScrollControl(PaginatedGui gui, int slot, ItemStack book) {
        gui.setItem(slot, new GuiItem(book, event -> {
            event.setCancelled(true);
            // Cancelling a click resends the book with no selected entry.
            ScrollControl control = scrollControls.get(event.getWhoClicked().getUniqueId());
            if (control != null) control.selection = -1;
        }));
        gui.setOpenGuiAction(event -> scrollControls.put(event.getPlayer().getUniqueId(), new ScrollControl(gui, slot)));
        gui.setCloseGuiAction(event -> scrollControls.remove(event.getPlayer().getUniqueId()));
    }

    public boolean handleScroll(Player player, int slot, int selection) {
        UUID id = player.getUniqueId();
        ScrollControl control = scrollControls.get(id);
        if (control == null || control.slot != slot) return false;
        if (selection < -1 || selection > 2) return true;

        SchedulerUtil.runForEntity(player, () -> {
            if (scrollControls.get(id) != control
                    || player.getOpenInventory().getTopInventory() != control.gui.getInventory()) return;
            int previous = control.selection;
            control.selection = selection;
            // Moving the pointer off the bundle clears its selection without turning a page.
            if (selection == -1 || selection == previous) return;
            if (selection == (previous + 1) % 3) control.gui.next();
            else control.gui.previous();
        });
        return true;
    }

    public InvManager() {
        regen();
    }

    public void regen() {
        itemsViews = new ConcurrentHashMap<>();
        scrollControls.clear();
        ItemsView.resetWarnings();
    }

    public PaginatedGui getItemsView(Player player) {
        Map<UUID, PaginatedGui> currentViews = itemsViews;
        return currentViews.computeIfAbsent(player.getUniqueId(), uuid -> new ItemsView().create());
    }

    // Each player keeps their own view because a paginated GUI shares its current page between viewers.
    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        scrollControls.remove(event.getPlayer().getUniqueId());
        itemsViews.remove(event.getPlayer().getUniqueId());
    }


    public Gui getRecipesShowcase(final int page, final List<CustomRecipe> filteredRecipes) {
        return new RecipesView().create(page, filteredRecipes);
    }
}
