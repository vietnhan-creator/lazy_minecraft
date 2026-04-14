package dev.nhann.botmanager.chest;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;

public class FilterProfile {
    private String id = "";
    private String name = "";
    private boolean whitelist;
    private List<String> itemIds = new ArrayList<>();

    public FilterProfile() {
    }

    public FilterProfile(String id, String name, boolean whitelist, List<String> itemIds) {
        this.id = id;
        this.name = name;
        this.whitelist = whitelist;
        this.itemIds = new ArrayList<>(itemIds);
    }

    public boolean accepts(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }

        String itemId = Registries.ITEM.getId(stack.getItem()).toString();
        boolean listed = itemIds.contains(itemId);
        return whitelist ? listed : !listed;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public boolean isWhitelist() {
        return whitelist;
    }

    public void setWhitelist(boolean whitelist) {
        this.whitelist = whitelist;
    }

    public List<String> getItemIds() {
        return itemIds;
    }

    public void setItemIds(List<String> itemIds) {
        this.itemIds = new ArrayList<>(itemIds);
    }
}

