package dev.nhann.botmanager.nodes;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class RecipePlannerTest {
    @Test
    void deepestPrerequisiteReturnsNullWhenNoPrerequisites() {
        RecipePlanner.DependencyPlan plan = new RecipePlanner.DependencyPlan("minecraft:stick", 2, "Stick", List.of());
        assertNull(RecipePlanner.deepestPrerequisite(plan));
    }

    @Test
    void deepestPrerequisiteReturnsDeepestFirstBranch() {
        RecipePlanner.DependencyPlan logs = new RecipePlanner.DependencyPlan("minecraft:oak_log", 1, "Oak Log", List.of());
        RecipePlanner.DependencyPlan planks = new RecipePlanner.DependencyPlan("minecraft:oak_planks", 4, "Oak Planks", List.of(logs));
        RecipePlanner.DependencyPlan sticks = new RecipePlanner.DependencyPlan("minecraft:stick", 4, "Stick", List.of(planks));

        RecipePlanner.DependencyPlan deepest = RecipePlanner.deepestPrerequisite(sticks);
        assertEquals("minecraft:oak_log", deepest.itemId());
        assertEquals(1, deepest.craftCount());
    }
}
