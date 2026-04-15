package dev.nhann.botmanager.nodes;

import dev.nhann.botmanager.chest.FilterProfile;
import java.util.List;
import java.util.Map;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.GenericContainerScreenHandler;

@BotNode(type = "store", displayName = "Store Items", icon = "IN", category = "Inventory")
public class StoreNode extends AbstractChestTransferNode {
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
            )
        );
    }

    @Override
    public Map<String, Object> serialize() {
        return serializeCommon();
    }

    @Override
    public void deserialize(Map<String, Object> data) {
        deserializeCommon(data);
    }

    @Override
    protected String actionLabel() {
        return "Store";
    }

    @Override
    protected String successDetail() {
        return "Stored matching items";
    }

    @Override
    protected void resetTransferState() {
    }

    @Override
    protected int findNextCandidateSlot(GenericContainerScreenHandler handler, FilterProfile profile) {
        int chestSlots = handler.getRows() * 9;
        for (int slot = chestSlots; slot < handler.slots.size(); slot++) {
            ItemStack stack = handler.slots.get(slot).getStack();
            if (!stack.isEmpty() && profile.accepts(stack)) {
                return slot;
            }
        }
        return -1;
    }

    @Override
    protected void onTransferProgress(int movedItems) {
    }

    @Override
    protected String transferProgressDetail() {
        return "inventory";
    }
}
