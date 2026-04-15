package dev.nhann.botmanager.nodes;

import dev.nhann.botmanager.chest.FilterProfile;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.GenericContainerScreenHandler;

@BotNode(type = "take", displayName = "Take Items", icon = "OUT", category = "Inventory")
public class TakeNode extends AbstractChestTransferNode {
    private int maxItems;
    private int movedItems;

    @Override
    public List<NodeSetting> getSettings() {
        return List.of(
            new NodeSetting("chestId", "Container", NodeSetting.Kind.SELECT, "Target chest", chestId, chestSelectOptions()),
            new NodeSetting(
                "filterProfileId",
                "Item Filter",
                NodeSetting.Kind.SELECT,
                "Filter profile",
                filterProfileId,
                filterSelectOptions()
            ),
            new NodeSetting("maxItems", "Maximum Items", NodeSetting.Kind.INTEGER, "0 means take everything", maxItems, List.of())
        );
    }

    @Override
    public Map<String, Object> serialize() {
        Map<String, Object> data = new LinkedHashMap<>(serializeCommon());
        data.put("maxItems", maxItems);
        return data;
    }

    @Override
    public void deserialize(Map<String, Object> data) {
        deserializeCommon(data);
        maxItems = Math.max(0, readInt(data, "maxItems", maxItems));
    }

    @Override
    protected String actionLabel() {
        return "Take";
    }

    @Override
    protected String successDetail() {
        return maxItems > 0 ? "Took " + movedItems + " items" : "Took matching items";
    }

    @Override
    protected void resetTransferState() {
        movedItems = 0;
    }

    @Override
    protected int findNextCandidateSlot(GenericContainerScreenHandler handler, FilterProfile profile) {
        if (maxItems > 0 && movedItems >= maxItems) {
            return -1;
        }

        int chestSlots = handler.getRows() * 9;

        for (int slot = 0; slot < chestSlots; slot++) {
            ItemStack stack = handler.slots.get(slot).getStack();
            if (stack.isEmpty() || !profile.accepts(stack)) {
                continue;
            }
            return slot;
        }

        return -1;
    }

    @Override
    protected int getRequestedTransferCount(
        GenericContainerScreenHandler handler,
        FilterProfile profile,
        int slot,
        ItemStack stack
    ) {
        if (maxItems <= 0) {
            return stack.getCount();
        }
        return Math.min(stack.getCount(), maxItems - movedItems);
    }

    @Override
    public void setSetting(String key, Object value) {
        super.setSetting(key, value);
        if ("maxItems".equals(key)) {
            if (value instanceof Number number) {
                maxItems = Math.max(0, number.intValue());
            } else if (value instanceof String stringValue) {
                try {
                    maxItems = Math.max(0, Integer.parseInt(stringValue));
                } catch (NumberFormatException ignored) {
                }
            }
        }
    }

    @Override
    protected void onTransferProgress(int movedItems) {
        this.movedItems += movedItems;
    }

    @Override
    protected String transferProgressDetail() {
        return maxItems > 0 ? movedItems + "/" + maxItems : Integer.toString(movedItems);
    }
}
