package dev.nhann.botmanager.nodes;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;

public final class RecipePlanner {
    private RecipePlanner() {
    }

    public record DependencyPlan(String itemId, int craftCount, String displayName, List<DependencyPlan> prerequisites) {
    }

    public record RecipeExecutionPlan(
        CraftingUtils.CraftingRecipeCandidate candidate,
        DependencyPlan prerequisitePlan
    ) {
        public boolean hasCraftableCandidate() {
            return candidate != null;
        }

        public boolean hasPrerequisitePlan() {
            return prerequisitePlan != null;
        }
    }

    private record ResolveResult(boolean resolved, DependencyPlan plan) {
    }

    public static RecipeExecutionPlan planCraftExecution(
        MinecraftClient client,
        String targetItemId,
        List<CraftingUtils.CraftingRecipeCandidate> candidates,
        int startIndex,
        int requiredOutputCount,
        int dependencyDepth,
        int maxDependencyDepth
    ) {
        CraftingUtils.CraftingRecipeCandidate candidate = findCraftableCandidate(client, targetItemId, candidates, startIndex);
        if (candidate != null) {
            return new RecipeExecutionPlan(candidate, null);
        }

        DependencyPlan prerequisitePlan = findCraftableDependencyPlan(
            client,
            targetItemId,
            requiredOutputCount,
            dependencyDepth,
            maxDependencyDepth
        );
        return new RecipeExecutionPlan(null, prerequisitePlan);
    }

    public static CraftingUtils.CraftingRecipeCandidate findCraftableCandidate(
        MinecraftClient client,
        String targetItemId,
        List<CraftingUtils.CraftingRecipeCandidate> candidates,
        int startIndex
    ) {
        if (client == null || client.player == null || targetItemId == null || targetItemId.isBlank() || candidates == null) {
            return null;
        }

        for (int i = Math.max(0, startIndex); i < candidates.size(); i++) {
            CraftingUtils.CraftingRecipeCandidate candidate = candidates.get(i);
            if (candidate == null || !targetItemId.equals(candidate.outputId())) {
                continue;
            }
            if (CraftingUtils.canCraft(client.player, candidate)) {
                return candidate;
            }
        }
        return null;
    }

    public static DependencyPlan findCraftableDependencyPlan(
        MinecraftClient client,
        String targetItemId,
        int requiredOutputCount,
        int dependencyDepth,
        int maxDependencyDepth
    ) {
        if (targetItemId == null || targetItemId.isBlank() || requiredOutputCount <= 0) {
            return null;
        }

        Map<String, Integer> availableItems = snapshotInventoryCounts(client);
        availableItems.put(targetItemId, 0);

        ResolveResult result = resolveCraftRequirement(
            client,
            targetItemId,
            requiredOutputCount,
            availableItems,
            new HashSet<>(),
            dependencyDepth,
            maxDependencyDepth
        );
        if (!result.resolved() || result.plan() == null) {
            return null;
        }
        return deepestPrerequisite(result.plan());
    }

    private static ResolveResult resolveCraftRequirement(
        MinecraftClient client,
        String targetItemId,
        int requiredCount,
        Map<String, Integer> availableItems,
        Set<String> visiting,
        int depth,
        int maxDependencyDepth
    ) {
        if (targetItemId == null || targetItemId.isBlank() || requiredCount <= 0) {
            return new ResolveResult(false, null);
        }

        int availableCount = availableItems.getOrDefault(targetItemId, 0);
        if (availableCount >= requiredCount) {
            availableItems.put(targetItemId, availableCount - requiredCount);
            return new ResolveResult(true, null);
        }

        if (depth > maxDependencyDepth || !visiting.add(targetItemId)) {
            return new ResolveResult(false, null);
        }

        int missingOutput = requiredCount - availableCount;
        availableItems.put(targetItemId, 0);
        List<CraftingUtils.CraftingRecipeCandidate> candidates = CraftingUtils.getRecipesForItem(client, targetItemId);
        for (CraftingUtils.CraftingRecipeCandidate candidate : candidates) {
            if (candidate == null || !targetItemId.equals(candidate.outputId())) {
                continue;
            }

            int outputCount = Math.max(1, candidate.previewStack().getCount());
            int craftsNeeded = Math.max(1, (missingOutput + outputCount - 1) / outputCount);
            Map<String, Integer> workingItems = new HashMap<>(availableItems);
            List<DependencyPlan> prerequisitePlans = new ArrayList<>();
            boolean resolvable = true;

            for (CraftingUtils.IngredientRequirement requirement : CraftingUtils.getResolvedIngredients(client, candidate)) {
                int neededAmount = requirement.count() * craftsNeeded;
                ResolveResult ingredientResult = resolveCraftRequirementForIngredientOptions(
                    client,
                    requirement,
                    neededAmount,
                    workingItems,
                    new HashSet<>(visiting),
                    depth + 1,
                    maxDependencyDepth
                );
                if (!ingredientResult.resolved()) {
                    resolvable = false;
                    break;
                }
                if (ingredientResult.plan() != null) {
                    prerequisitePlans.add(ingredientResult.plan());
                }
            }

            if (resolvable) {
                int remainingOutput = workingItems.getOrDefault(targetItemId, 0) + craftsNeeded * outputCount - requiredCount;
                workingItems.put(targetItemId, Math.max(0, remainingOutput));
                availableItems.clear();
                availableItems.putAll(workingItems);
                return new ResolveResult(
                    true,
                    new DependencyPlan(targetItemId, requiredCount, candidate.displayName(), List.copyOf(prerequisitePlans))
                );
            }
        }

        return new ResolveResult(false, null);
    }

    private static ResolveResult resolveCraftRequirementForIngredientOptions(
        MinecraftClient client,
        CraftingUtils.IngredientRequirement requirement,
        int requiredCount,
        Map<String, Integer> availableItems,
        Set<String> visiting,
        int depth,
        int maxDependencyDepth
    ) {
        if (requirement == null || requirement.itemIds() == null || requirement.itemIds().isEmpty()) {
            return new ResolveResult(false, null);
        }
        if (requiredCount <= 0) {
            return new ResolveResult(true, null);
        }
        return resolveCraftRequirementAcrossAlternatives(
            client,
            requirement.itemIds(),
            requiredCount,
            availableItems,
            visiting,
            depth,
            maxDependencyDepth
        );
    }

    private static ResolveResult resolveCraftRequirementAcrossAlternatives(
        MinecraftClient client,
        List<String> itemIds,
        int remainingCount,
        Map<String, Integer> availableItems,
        Set<String> visiting,
        int depth,
        int maxDependencyDepth
    ) {
        if (remainingCount <= 0) {
            return new ResolveResult(true, null);
        }

        for (String itemId : itemIds) {
            if (itemId == null || itemId.isBlank()) {
                continue;
            }

            Map<String, Integer> workingItems = new HashMap<>(availableItems);
            ResolveResult currentResult = resolveCraftRequirement(
                client,
                itemId,
                1,
                workingItems,
                new HashSet<>(visiting),
                depth,
                maxDependencyDepth
            );
            if (!currentResult.resolved()) {
                continue;
            }

            ResolveResult remainingResult = resolveCraftRequirementAcrossAlternatives(
                client,
                itemIds,
                remainingCount - 1,
                workingItems,
                new HashSet<>(visiting),
                depth,
                maxDependencyDepth
            );
            if (!remainingResult.resolved()) {
                continue;
            }

            availableItems.clear();
            availableItems.putAll(workingItems);
            return new ResolveResult(
                true,
                currentResult.plan() != null ? currentResult.plan() : remainingResult.plan()
            );
        }

        return new ResolveResult(false, null);
    }

    public static DependencyPlan deepestPrerequisite(DependencyPlan rootPlan) {
        if (rootPlan == null || rootPlan.prerequisites() == null || rootPlan.prerequisites().isEmpty()) {
            return null;
        }

        DependencyPlan current = rootPlan.prerequisites().getFirst();
        while (current.prerequisites() != null && !current.prerequisites().isEmpty()) {
            current = current.prerequisites().getFirst();
        }
        return current;
    }

    public static Map<String, Integer> snapshotInventoryCounts(MinecraftClient client) {
        Map<String, Integer> counts = new HashMap<>();
        if (client == null || client.player == null) {
            return counts;
        }

        for (int i = 0; i < 36 && i < client.player.getInventory().size(); i++) {
            ItemStack stack = client.player.getInventory().getStack(i);
            if (stack.isEmpty()) {
                continue;
            }

            String itemId = Registries.ITEM.getId(stack.getItem()).toString();
            counts.merge(itemId, stack.getCount(), Integer::sum);
        }
        return counts;
    }
}
