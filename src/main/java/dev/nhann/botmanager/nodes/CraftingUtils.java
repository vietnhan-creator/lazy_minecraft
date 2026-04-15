package dev.nhann.botmanager.nodes;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.recipebook.RecipeResultCollection;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.recipebook.ClientRecipeBook;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.recipe.CraftingRecipe;
import net.minecraft.recipe.NetworkRecipeId;
import net.minecraft.recipe.RecipeDisplayEntry;
import net.minecraft.recipe.RecipeEntry;
import net.minecraft.recipe.RecipeFinder;
import net.minecraft.recipe.Recipe;
import net.minecraft.recipe.book.RecipeBookCategories;
import net.minecraft.recipe.book.RecipeBookCategory;
import net.minecraft.recipe.display.RecipeDisplay;
import net.minecraft.recipe.display.ShapedCraftingRecipeDisplay;
import net.minecraft.recipe.display.ShapelessCraftingRecipeDisplay;
import net.minecraft.recipe.display.SlotDisplay;
import net.minecraft.recipe.display.SlotDisplayContexts;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.screen.AbstractCraftingScreenHandler;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;
import net.minecraft.util.context.ContextParameterMap;
import net.minecraft.util.context.ContextType;
import net.minecraft.resource.featuretoggle.FeatureSet;
import net.minecraft.world.World;

public final class CraftingUtils {
    private static final long CATALOG_CACHE_TTL_TICKS = 20L;
    private static final ContextType EMPTY_CONTEXT_TYPE = new ContextType.Builder().build();
    private static final ContextParameterMap EMPTY_CONTEXT = new ContextParameterMap.Builder().build(EMPTY_CONTEXT_TYPE);
    private static final Set<RecipeBookCategory> CRAFTING_CATEGORIES = Set.of(
        RecipeBookCategories.CRAFTING_BUILDING_BLOCKS,
        RecipeBookCategories.CRAFTING_EQUIPMENT,
        RecipeBookCategories.CRAFTING_MISC,
        RecipeBookCategories.CRAFTING_REDSTONE
    );
    private static CachedRecipeBookCatalog cachedCatalog;

    private CraftingUtils() {
    }

    public enum RecipeSource {
        INTEGRATED_MANAGER,
        CLIENT_MANAGER,
        RECIPE_BOOK,
        OFFLINE_VANILLA
    }

    public record CraftingRecipeCandidate(
        NetworkRecipeId recipeId,
        RecipeDisplayEntry entry,
        String outputId,
        String displayName,
        ItemStack previewStack,
        boolean requiresCraftingTable,
        String recipeKey,
        boolean availableInRecipeBook,
        RecipeSource source,
        OfflineVanillaCraftingCatalog.ManualRecipe manualRecipe
    ) {
        public boolean usesManualPlacement() {
            return manualRecipe != null;
        }
    }

    public record CraftableOutput(String outputId, String displayName, ItemStack previewStack) {
    }

    public record IngredientRequirement(List<String> itemIds, String displayName, ItemStack previewStack, int count) {
        public String primaryItemId() {
            return itemIds != null && !itemIds.isEmpty() ? itemIds.getFirst() : null;
        }
    }

    private record RecipeBookCatalog(
        Map<String, List<CraftingRecipeCandidate>> recipesByOutput,
        List<CraftableOutput> outputs,
        Set<Integer> recipeBookIds
    ) {
        private static RecipeBookCatalog empty() {
            return new RecipeBookCatalog(Map.of(), List.of(), Set.of());
        }
    }

    private record CachedRecipeBookCatalog(String sessionKey, long builtAtTick, RecipeBookCatalog catalog) {
    }

    public static List<CraftingRecipeCandidate> getRecipesForItem(MinecraftClient client, String outputId) {
        if (outputId == null || outputId.isBlank()) {
            return List.of();
        }
        return buildCatalog(client).recipesByOutput().getOrDefault(outputId, List.of());
    }

    public static List<CraftingRecipeCandidate> getRecipesForItem(World world, Item item) {
        if (item == null || item == Items.AIR) {
            return List.of();
        }
        return getRecipesForItem(MinecraftClient.getInstance(), Registries.ITEM.getId(item).toString());
    }

    public static List<CraftableOutput> getCraftableOutputs(MinecraftClient client) {
        return buildCatalog(client).outputs();
    }

    public static void invalidateCatalogCache() {
        cachedCatalog = null;
    }

    public static Set<Item> getCraftableItems(World world) {
        Set<Item> craftableItems = new LinkedHashSet<>();
        for (CraftableOutput output : getCraftableOutputs(MinecraftClient.getInstance())) {
            craftableItems.add(output.previewStack().getItem());
        }
        return craftableItems;
    }

    public static List<IngredientRequirement> getResolvedIngredients(MinecraftClient client, CraftingRecipeCandidate candidate) {
        if (candidate == null) {
            return List.of();
        }
        if (candidate.manualRecipe() != null) {
            return resolveManualIngredientRequirements(candidate.manualRecipe());
        }
        return resolveIngredientRequirements(candidate.entry(), createContext(client));
    }

    public static boolean canCraft(ClientPlayerEntity player, CraftingRecipeCandidate candidate) {
        if (player == null || candidate == null) {
            return false;
        }
        if (candidate.manualRecipe() != null) {
            return !resolveManualIngredientSelection(candidate.manualRecipe(), snapshotInventoryCounts(player)).isEmpty();
        }
        return candidate.entry().isCraftable(createRecipeFinder(player));
    }

    public static boolean isRecipeReady(MinecraftClient client, CraftingRecipeCandidate candidate) {
        if (candidate == null) {
            return false;
        }
        if (candidate.source() == RecipeSource.OFFLINE_VANILLA) {
            return true;
        }
        if (candidate.source() == RecipeSource.CLIENT_MANAGER) {
            return true;
        }
        if (candidate.availableInRecipeBook()) {
            return true;
        }
        return hasRecipeInBook(client, candidate.recipeId());
    }

    public static boolean requestIntegratedRecipeUnlock(MinecraftClient client, CraftingRecipeCandidate candidate) {
        if (candidate == null
            || candidate.source() != RecipeSource.INTEGRATED_MANAGER
            || candidate.recipeKey() == null
            || candidate.recipeKey().isBlank()) {
            return false;
        }
        if (client == null || client.player == null) {
            return false;
        }

        IntegratedServer server = getIntegratedServer(client);
        if (server == null) {
            return false;
        }

        Identifier recipeId;
        try {
            recipeId = Identifier.of(candidate.recipeKey());
        } catch (Exception exception) {
            return false;
        }

        RegistryKey<Recipe<?>> recipeKey = RegistryKey.of(RegistryKeys.RECIPE, recipeId);
        Optional<RecipeEntry<?>> recipeEntry = server.getRecipeManager().get(recipeKey);
        if (recipeEntry.isEmpty()) {
            return false;
        }

        var playerUuid = client.player.getUuid();
        server.executeSync(() -> {
            ServerPlayerEntity serverPlayer = server.getPlayerManager().getPlayer(playerUuid);
            if (serverPlayer != null) {
                serverPlayer.unlockRecipes(List.of(recipeEntry.get()));
            }
        });
        invalidateCatalogCache();
        return true;
    }

    public static RecipeFinder createRecipeFinder(ClientPlayerEntity player) {
        RecipeFinder finder = new RecipeFinder();
        if (player == null) {
            return finder;
        }

        player.getInventory().populateRecipeFinder(finder);
        if (player.currentScreenHandler instanceof AbstractCraftingScreenHandler handler) {
            handler.populateRecipeFinder(finder);
        }
        return finder;
    }

    private static RecipeBookCatalog buildCatalog(MinecraftClient client) {
        if (client == null || client.player == null) {
            return RecipeBookCatalog.empty();
        }

        String sessionKey = buildCatalogSessionKey(client);
        long worldTime = client.world != null ? client.world.getTime() : 0L;
        CachedRecipeBookCatalog cached = cachedCatalog;
        if (cached != null
            && cached.sessionKey().equals(sessionKey)
            && worldTime - cached.builtAtTick() <= CATALOG_CACHE_TTL_TICKS) {
            return cached.catalog();
        }

        ClientRecipeBook recipeBook = client.player.getRecipeBook();
        recipeBook.refresh();
        ContextParameterMap context = createContext(client);
        Set<Integer> recipeBookIds = collectRecipeBookIds(client, context);

        Map<String, List<CraftingRecipeCandidate>> recipesByOutput = new LinkedHashMap<>();
        Map<String, CraftableOutput> outputs = new LinkedHashMap<>();
        Set<String> seenRecipeKeys = new HashSet<>();

        if (populateIntegratedServerRecipes(client, context, recipeBookIds, recipesByOutput, outputs, seenRecipeKeys)) {
            populateRecipeBookRecipes(client, context, recipesByOutput, outputs, seenRecipeKeys);
            populateOfflineVanillaRecipes(recipesByOutput, outputs, seenRecipeKeys);
            RecipeBookCatalog catalog = freezeCatalog(recipesByOutput, outputs, recipeBookIds);
            cachedCatalog = new CachedRecipeBookCatalog(sessionKey, worldTime, catalog);
            return catalog;
        }

        populateClientManagerRecipes(client, context, recipeBookIds, recipesByOutput, outputs, seenRecipeKeys);
        populateRecipeBookRecipes(client, context, recipesByOutput, outputs, seenRecipeKeys);
        populateOfflineVanillaRecipes(recipesByOutput, outputs, seenRecipeKeys);
        RecipeBookCatalog catalog = freezeCatalog(recipesByOutput, outputs, recipeBookIds);
        cachedCatalog = new CachedRecipeBookCatalog(sessionKey, worldTime, catalog);
        return catalog;
    }

    private static void populateRecipeBookRecipes(
        MinecraftClient client,
        ContextParameterMap context,
        Map<String, List<CraftingRecipeCandidate>> recipesByOutput,
        Map<String, CraftableOutput> outputs,
        Set<String> seenRecipeKeys
    ) {
        ClientRecipeBook recipeBook = client.player.getRecipeBook();
        for (RecipeResultCollection collection : recipeBook.getOrderedResults()) {
            for (RecipeDisplayEntry entry : collection.getAllRecipes()) {
                addCandidate(
                    toCandidate(entry, context, getEnabledFeatures(client), null, true, RecipeSource.RECIPE_BOOK),
                    recipesByOutput,
                    outputs,
                    seenRecipeKeys
                );
            }
        }
    }

    private static boolean populateIntegratedServerRecipes(
        MinecraftClient client,
        ContextParameterMap context,
        Set<Integer> recipeBookIds,
        Map<String, List<CraftingRecipeCandidate>> recipesByOutput,
        Map<String, CraftableOutput> outputs,
        Set<String> seenRecipeKeys
    ) {
        IntegratedServer server = getIntegratedServer(client);
        if (server == null) {
            return false;
        }

        FeatureSet enabledFeatures = getEnabledFeatures(client);
        for (RecipeEntry<?> recipeEntry : server.getRecipeManager().values()) {
            if (!(recipeEntry.value() instanceof CraftingRecipe)) {
                continue;
            }

            String recipeKey = recipeEntry.id().getValue().toString();
            server.getRecipeManager().forEachRecipeDisplay(
                recipeEntry.id(),
                entry -> addCandidate(
                    toCandidate(
                        entry,
                        context,
                        enabledFeatures,
                        recipeKey,
                        recipeBookIds.contains(entry.id().index()),
                        RecipeSource.INTEGRATED_MANAGER
                    ),
                    recipesByOutput,
                    outputs,
                    seenRecipeKeys
                )
            );
        }
        return true;
    }

    private static boolean populateClientManagerRecipes(
        MinecraftClient client,
        ContextParameterMap context,
        Set<Integer> recipeBookIds,
        Map<String, List<CraftingRecipeCandidate>> recipesByOutput,
        Map<String, CraftableOutput> outputs,
        Set<String> seenRecipeKeys
    ) {
        Object clientRecipeManager = RecipeIntrospectionHelper.getClientRecipeManager(client);
        if (clientRecipeManager == null) {
            return false;
        }

        FeatureSet enabledFeatures = getEnabledFeatures(client);
        boolean populatedAny = false;
        for (Object rawEntry : RecipeIntrospectionHelper.getAllRecipesFromManager(clientRecipeManager)) {
            if (!(rawEntry instanceof RecipeEntry<?> recipeEntry)) {
                continue;
            }
            if (!(recipeEntry.value() instanceof CraftingRecipe)) {
                continue;
            }

            String recipeKey = recipeEntry.id().getValue().toString();
            boolean displayed = RecipeIntrospectionHelper.forEachRecipeDisplay(
                clientRecipeManager,
                recipeEntry.id(),
                entry -> addCandidate(
                    toCandidate(
                        entry,
                        context,
                        enabledFeatures,
                        recipeKey,
                        recipeBookIds.contains(entry.id().index()),
                        RecipeSource.CLIENT_MANAGER
                    ),
                    recipesByOutput,
                    outputs,
                    seenRecipeKeys
                )
            );
            populatedAny |= displayed;
        }
        return populatedAny;
    }

    private static void populateOfflineVanillaRecipes(
        Map<String, List<CraftingRecipeCandidate>> recipesByOutput,
        Map<String, CraftableOutput> outputs,
        Set<String> seenRecipeKeys
    ) {
        for (List<OfflineVanillaCraftingCatalog.ManualRecipe> recipes : OfflineVanillaCraftingCatalog.getCatalog().recipesByOutput().values()) {
            for (OfflineVanillaCraftingCatalog.ManualRecipe recipe : recipes) {
                addCandidate(toCandidate(recipe), recipesByOutput, outputs, seenRecipeKeys);
            }
        }
    }

    private static RecipeBookCatalog freezeCatalog(
        Map<String, List<CraftingRecipeCandidate>> recipesByOutput,
        Map<String, CraftableOutput> outputs,
        Set<Integer> recipeBookIds
    ) {
        Map<String, List<CraftingRecipeCandidate>> immutableRecipes = new LinkedHashMap<>();
        for (Map.Entry<String, List<CraftingRecipeCandidate>> entry : recipesByOutput.entrySet()) {
            immutableRecipes.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return new RecipeBookCatalog(Map.copyOf(immutableRecipes), List.copyOf(outputs.values()), Set.copyOf(recipeBookIds));
    }

    private static void addCandidate(
        CraftingRecipeCandidate candidate,
        Map<String, List<CraftingRecipeCandidate>> recipesByOutput,
        Map<String, CraftableOutput> outputs,
        Set<String> seenRecipeKeys
    ) {
        if (candidate == null) {
            return;
        }
        if (!seenRecipeKeys.add(buildCandidateKey(candidate))) {
            return;
        }

        recipesByOutput.computeIfAbsent(candidate.outputId(), ignored -> new ArrayList<>()).add(candidate);
        outputs.putIfAbsent(
            candidate.outputId(),
            new CraftableOutput(candidate.outputId(), candidate.displayName(), candidate.previewStack().copy())
        );
    }

    private static CraftingRecipeCandidate toCandidate(
        RecipeDisplayEntry entry,
        ContextParameterMap context,
        FeatureSet enabledFeatures,
        String recipeKey,
        boolean availableInRecipeBook,
        RecipeSource source
    ) {
        if (entry == null) {
            return null;
        }
        if (!CRAFTING_CATEGORIES.contains(entry.category())) {
            return null;
        }
        if (entry.craftingRequirements().isEmpty() || entry.craftingRequirements().get().isEmpty()) {
            return null;
        }

        RecipeDisplay display = entry.display();
        if (!(display instanceof ShapedCraftingRecipeDisplay) && !(display instanceof ShapelessCraftingRecipeDisplay)) {
            return null;
        }
        if (enabledFeatures != null && !display.isEnabled(enabledFeatures)) {
            return null;
        }

        ItemStack output = extractOutputStack(entry, context);
        if (output.isEmpty() || output.getItem() == Items.AIR) {
            return null;
        }

        Identifier outputId = Registries.ITEM.getId(output.getItem());
        if (outputId == null) {
            return null;
        }

        return new CraftingRecipeCandidate(
            entry.id(),
            entry,
            outputId.toString(),
            output.getName().getString(),
            output.copy(),
            requiresCraftingTable(display),
            recipeKey,
            availableInRecipeBook,
            source,
            null
        );
    }

    private static CraftingRecipeCandidate toCandidate(OfflineVanillaCraftingCatalog.ManualRecipe recipe) {
        if (recipe == null || recipe.outputId() == null || recipe.outputId().isBlank() || recipe.previewStack().isEmpty()) {
            return null;
        }

        return new CraftingRecipeCandidate(
            null,
            null,
            recipe.outputId(),
            recipe.displayName(),
            recipe.previewStack().copy(),
            recipe.requiresCraftingTable(),
            recipe.recipeKey(),
            false,
            RecipeSource.OFFLINE_VANILLA,
            recipe
        );
    }

    private static ContextParameterMap createContext(MinecraftClient client) {
        if (client != null && client.world != null) {
            return SlotDisplayContexts.createParameters(client.world);
        }
        return EMPTY_CONTEXT;
    }

    private static ItemStack extractOutputStack(RecipeDisplayEntry entry, ContextParameterMap context) {
        if (entry == null) {
            return ItemStack.EMPTY;
        }

        RecipeDisplay display = entry.display();
        if (display instanceof ShapedCraftingRecipeDisplay shaped) {
            ItemStack resultStack = shaped.result().getFirst(context);
            if (!resultStack.isEmpty() && resultStack.getItem() != Items.AIR) {
                return resultStack.copy();
            }
        } else if (display instanceof ShapelessCraftingRecipeDisplay shapeless) {
            ItemStack resultStack = shapeless.result().getFirst(context);
            if (!resultStack.isEmpty() && resultStack.getItem() != Items.AIR) {
                return resultStack.copy();
            }
        }

        for (ItemStack stack : entry.getStacks(context)) {
            if (stack != null && !stack.isEmpty() && stack.getItem() != Items.AIR) {
                return stack.copy();
            }
        }

        return ItemStack.EMPTY;
    }

    private static boolean requiresCraftingTable(RecipeDisplay display) {
        if (display instanceof ShapedCraftingRecipeDisplay shaped) {
            return shaped.width() > 2 || shaped.height() > 2;
        }
        if (display instanceof ShapelessCraftingRecipeDisplay shapeless) {
            return shapeless.ingredients().size() > 4;
        }
        return false;
    }

    private static List<IngredientRequirement> resolveIngredientRequirements(RecipeDisplayEntry entry, ContextParameterMap context) {
        if (entry == null) {
            return List.of();
        }

        RecipeDisplay display = entry.display();
        List<SlotDisplay> ingredientDisplays = new ArrayList<>();
        if (display instanceof ShapedCraftingRecipeDisplay shaped) {
            ingredientDisplays.addAll(shaped.ingredients());
        } else if (display instanceof ShapelessCraftingRecipeDisplay shapeless) {
            ingredientDisplays.addAll(shapeless.ingredients());
        } else {
            return List.of();
        }

        Map<String, IngredientAccumulator> ingredients = new LinkedHashMap<>();
        for (SlotDisplay ingredientDisplay : ingredientDisplays) {
            if (ingredientDisplay == null) {
                continue;
            }

            ItemStack stack = ingredientDisplay.getFirst(context);
            if (stack == null || stack.isEmpty() || stack.getItem() == Items.AIR) {
                continue;
            }

            Identifier itemId = Registries.ITEM.getId(stack.getItem());
            if (itemId == null) {
                continue;
            }

            String normalizedItemId = itemId.toString();
            ingredients.computeIfAbsent(normalizedItemId, ignored ->
                new IngredientAccumulator(List.of(normalizedItemId), stack.getName().getString(), stack.copy())
            ).increment();
        }

        List<IngredientRequirement> resolved = new ArrayList<>();
        for (Map.Entry<String, IngredientAccumulator> entrySet : ingredients.entrySet()) {
            IngredientAccumulator accumulator = entrySet.getValue();
            resolved.add(new IngredientRequirement(
                accumulator.itemIds,
                accumulator.displayName,
                accumulator.previewStack.copy(),
                accumulator.count
            ));
        }
        return List.copyOf(resolved);
    }

    private static List<IngredientRequirement> resolveManualIngredientRequirements(
        OfflineVanillaCraftingCatalog.ManualRecipe recipe
    ) {
        if (recipe == null || recipe.ingredients() == null || recipe.ingredients().isEmpty()) {
            return List.of();
        }

        Map<String, IngredientAccumulator> ingredients = new LinkedHashMap<>();
        for (OfflineVanillaCraftingCatalog.ManualIngredient ingredient : recipe.ingredients()) {
            if (ingredient == null || ingredient.acceptedItemIds().isEmpty() || ingredient.previewStack().isEmpty()) {
                continue;
            }

            String key = String.join("|", ingredient.acceptedItemIds());
            ingredients.computeIfAbsent(
                key,
                ignored -> new IngredientAccumulator(
                    ingredient.acceptedItemIds(),
                    ingredient.displayName(),
                    ingredient.previewStack().copy()
                )
            ).increment();
        }

        List<IngredientRequirement> resolved = new ArrayList<>();
        for (IngredientAccumulator accumulator : ingredients.values()) {
            resolved.add(new IngredientRequirement(
                accumulator.itemIds,
                accumulator.displayName,
                accumulator.previewStack.copy(),
                accumulator.count
            ));
        }
        return List.copyOf(resolved);
    }

    private static final class IngredientAccumulator {
        private final List<String> itemIds;
        private final String displayName;
        private final ItemStack previewStack;
        private int count;

        private IngredientAccumulator(List<String> itemIds, String displayName, ItemStack previewStack) {
            this.itemIds = itemIds == null ? List.of() : List.copyOf(itemIds);
            this.displayName = displayName;
            this.previewStack = previewStack;
            this.count = 0;
        }

        private void increment() {
            count++;
        }
    }

    private static Set<Integer> collectRecipeBookIds(MinecraftClient client, ContextParameterMap context) {
        Set<Integer> recipeIds = new HashSet<>();
        if (client == null || client.player == null) {
            return recipeIds;
        }

        ClientRecipeBook recipeBook = client.player.getRecipeBook();
        for (RecipeResultCollection collection : recipeBook.getOrderedResults()) {
            for (RecipeDisplayEntry entry : collection.getAllRecipes()) {
                CraftingRecipeCandidate candidate = toCandidate(
                    entry,
                    context,
                    getEnabledFeatures(client),
                    null,
                    true,
                    RecipeSource.RECIPE_BOOK
                );
                if (candidate != null) {
                    recipeIds.add(candidate.recipeId().index());
                }
            }
        }
        return recipeIds;
    }

    private static boolean hasRecipeInBook(MinecraftClient client, NetworkRecipeId recipeId) {
        if (client == null || client.player == null || recipeId == null) {
            return false;
        }
        return buildCatalog(client).recipeBookIds().contains(recipeId.index());
    }

    public static List<String> resolveManualIngredientSelection(
        CraftingRecipeCandidate candidate,
        Map<String, Integer> availableItemCounts
    ) {
        if (candidate == null || candidate.manualRecipe() == null) {
            return List.of();
        }
        return resolveManualIngredientSelection(candidate.manualRecipe(), availableItemCounts);
    }

    private static List<String> resolveManualIngredientSelection(
        OfflineVanillaCraftingCatalog.ManualRecipe recipe,
        Map<String, Integer> availableItemCounts
    ) {
        if (recipe == null || recipe.ingredients() == null || recipe.ingredients().isEmpty()) {
            return List.of();
        }
        if (availableItemCounts == null || availableItemCounts.isEmpty()) {
            return List.of();
        }

        Map<String, Integer> remainingItems = new HashMap<>(availableItemCounts);
        List<Integer> ingredientIndexes = new ArrayList<>();
        for (int i = 0; i < recipe.ingredients().size(); i++) {
            OfflineVanillaCraftingCatalog.ManualIngredient ingredient = recipe.ingredients().get(i);
            if (ingredient != null && !ingredient.acceptedItemIds().isEmpty()) {
                ingredientIndexes.add(i);
            }
        }

        ingredientIndexes.sort(Comparator.comparingInt(index -> recipe.ingredients().get(index).acceptedItemIds().size()));
        String[] assignments = new String[recipe.ingredients().size()];
        if (!assignManualIngredients(recipe, ingredientIndexes, 0, assignments, remainingItems)) {
            return List.of();
        }

        List<String> resolved = new ArrayList<>(assignments.length);
        Collections.addAll(resolved, assignments);
        return Collections.unmodifiableList(resolved);
    }

    private static boolean assignManualIngredients(
        OfflineVanillaCraftingCatalog.ManualRecipe recipe,
        List<Integer> ingredientIndexes,
        int depth,
        String[] assignments,
        Map<String, Integer> remainingItems
    ) {
        if (depth >= ingredientIndexes.size()) {
            return true;
        }

        int ingredientIndex = ingredientIndexes.get(depth);
        OfflineVanillaCraftingCatalog.ManualIngredient ingredient = recipe.ingredients().get(ingredientIndex);
        List<String> options = new ArrayList<>(ingredient.acceptedItemIds());
        options.sort((left, right) -> Integer.compare(
            remainingItems.getOrDefault(right, 0),
            remainingItems.getOrDefault(left, 0)
        ));

        for (String option : options) {
            int availableCount = remainingItems.getOrDefault(option, 0);
            if (availableCount <= 0) {
                continue;
            }

            remainingItems.put(option, availableCount - 1);
            assignments[ingredientIndex] = option;
            if (assignManualIngredients(recipe, ingredientIndexes, depth + 1, assignments, remainingItems)) {
                return true;
            }
            assignments[ingredientIndex] = null;
            remainingItems.put(option, availableCount);
        }

        return false;
    }

    private static Map<String, Integer> snapshotInventoryCounts(ClientPlayerEntity player) {
        Map<String, Integer> counts = new HashMap<>();
        if (player == null) {
            return counts;
        }

        for (int i = 0; i < 36 && i < player.getInventory().size(); i++) {
            ItemStack stack = player.getInventory().getStack(i);
            if (stack.isEmpty()) {
                continue;
            }

            Identifier itemId = Registries.ITEM.getId(stack.getItem());
            if (itemId != null) {
                counts.merge(itemId.toString(), stack.getCount(), Integer::sum);
            }
        }
        return counts;
    }

    private static String buildCandidateKey(CraftingRecipeCandidate candidate) {
        if (candidate == null) {
            return "";
        }
        if (candidate.source() == RecipeSource.OFFLINE_VANILLA) {
            return "offline:" + candidate.recipeKey();
        }
        if (candidate.recipeKey() != null && !candidate.recipeKey().isBlank()) {
            return candidate.recipeKey();
        }
        if (candidate.recipeId() != null) {
            return "network:" + candidate.recipeId().index();
        }
        return candidate.source() + ":" + candidate.outputId() + ":" + candidate.displayName();
    }

    private static String buildCatalogSessionKey(MinecraftClient client) {
        if (client == null) {
            return "no-client";
        }
        if (client.getServer() != null && !client.getServer().isRemote()) {
            return "singleplayer:" + client.getServer().getSaveProperties().getLevelName();
        }
        if (client.getCurrentServerEntry() != null && client.getCurrentServerEntry().address != null) {
            return "multiplayer:" + client.getCurrentServerEntry().address;
        }
        if (client.world != null) {
            return "world:" + client.world.getRegistryKey().getValue();
        }
        return "unknown-session";
    }

    private static FeatureSet getEnabledFeatures(MinecraftClient client) {
        return client != null && client.world != null ? client.world.getEnabledFeatures() : null;
    }

    private static IntegratedServer getIntegratedServer(MinecraftClient client) {
        if (client == null) {
            return null;
        }
        IntegratedServer server = client.getServer();
        if (server == null || server.isRemote()) {
            return null;
        }
        return server;
    }
}
