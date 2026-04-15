package dev.nhann.botmanager.nodes;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.recipebook.RecipeResultCollection;
import net.minecraft.client.recipebook.ClientRecipeBook;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.item.FuelRegistry;
import net.minecraft.recipe.AbstractCookingRecipe;
import net.minecraft.recipe.RecipeEntry;
import net.minecraft.recipe.RecipeDisplayEntry;
import net.minecraft.recipe.RecipeType;
import net.minecraft.recipe.input.SingleStackRecipeInput;
import net.minecraft.recipe.book.RecipeBookCategories;
import net.minecraft.recipe.book.RecipeBookCategory;
import net.minecraft.recipe.display.FurnaceRecipeDisplay;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryWrapper;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.util.Identifier;
import net.minecraft.util.context.ContextParameterMap;
import net.minecraft.util.context.ContextType;

public final class SmeltingUtils {
    private static final long CATALOG_CACHE_TTL_TICKS = 20L;
    private static final ContextType EMPTY_CONTEXT_TYPE = new ContextType.Builder().build();
    private static final ContextParameterMap EMPTY_CONTEXT = new ContextParameterMap.Builder().build(EMPTY_CONTEXT_TYPE);
    private static final Set<String> AUTO_FUEL_BLOCKED_IDS = Set.of(
        "minecraft:stick",
        "minecraft:crafting_table",
        "minecraft:furnace",
        "minecraft:blast_furnace",
        "minecraft:smoker",
        "minecraft:chest",
        "minecraft:trapped_chest",
        "minecraft:barrel",
        "minecraft:hopper",
        "minecraft:dispenser",
        "minecraft:dropper"
    );
    private static final Set<String> AUTO_FUEL_FALLBACK_BLOCKED_IDS = Set.of(
        "minecraft:crafting_table",
        "minecraft:furnace",
        "minecraft:blast_furnace",
        "minecraft:smoker",
        "minecraft:chest",
        "minecraft:trapped_chest",
        "minecraft:barrel",
        "minecraft:hopper",
        "minecraft:dispenser",
        "minecraft:dropper"
    );

    private SmeltingUtils() {
    }

    public enum StationType {
        FURNACE("Furnace", Blocks.FURNACE, Items.FURNACE),
        BLAST_FURNACE("Blast Furnace", Blocks.BLAST_FURNACE, Items.BLAST_FURNACE),
        SMOKER("Smoker", Blocks.SMOKER, Items.SMOKER);

        private final String label;
        private final Block block;
        private final Item item;

        StationType(String label, Block block, Item item) {
            this.label = label;
            this.block = block;
            this.item = item;
        }

        public String getLabel() {
            return label;
        }

        public Block getBlock() {
            return block;
        }

        public Item getItem() {
            return item;
        }

        public boolean matchesBlock(Block block) {
            return this.block == block;
        }

        public static StationType fromRecipeType(RecipeType<?> recipeType) {
            if (recipeType == RecipeType.SMELTING) {
                return FURNACE;
            }
            if (recipeType == RecipeType.BLASTING) {
                return BLAST_FURNACE;
            }
            if (recipeType == RecipeType.SMOKING) {
                return SMOKER;
            }
            return null;
        }
    }

    public enum StationMode {
        AUTO("Auto"),
        FURNACE("Furnace"),
        BLAST_FURNACE("Blast Furnace"),
        SMOKER("Smoker");

        private final String label;

        StationMode(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }

        public boolean allows(StationType stationType) {
            return switch (this) {
                case AUTO -> true;
                case FURNACE -> stationType == StationType.FURNACE;
                case BLAST_FURNACE -> stationType == StationType.BLAST_FURNACE;
                case SMOKER -> stationType == StationType.SMOKER;
            };
        }

        public static StationMode fromString(String rawValue) {
            if (rawValue == null || rawValue.isBlank()) {
                return AUTO;
            }
            try {
                return StationMode.valueOf(rawValue.trim().toUpperCase());
            } catch (IllegalArgumentException ignored) {
                return AUTO;
            }
        }
    }

    public enum FuelMode {
        AUTO("Auto"),
        PREFERRED("Preferred List"),
        EXACT("Exact Item");

        private final String label;

        FuelMode(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }

        public static FuelMode fromString(String rawValue) {
            if (rawValue == null || rawValue.isBlank()) {
                return AUTO;
            }
            try {
                return FuelMode.valueOf(rawValue.trim().toUpperCase());
            } catch (IllegalArgumentException ignored) {
                return AUTO;
            }
        }
    }

    public record SmeltingRecipeCandidate(
        String inputId,
        String inputDisplayName,
        ItemStack inputPreviewStack,
        String outputId,
        String outputDisplayName,
        ItemStack outputPreviewStack,
        StationType stationType,
        int cookTime,
        int outputCount,
        float experience,
        String recipeKey
    ) {
    }

    public record ProcessableInput(
        String inputId,
        String displayName,
        ItemStack previewStack,
        String outputDisplayName,
        ItemStack outputPreviewStack,
        Set<StationType> compatibleStations
    ) {
    }

    public record FuelOption(
        String itemId,
        String displayName,
        ItemStack previewStack,
        int burnTime,
        boolean safeForAuto
    ) {
    }

    private record Catalog(
        Map<String, List<SmeltingRecipeCandidate>> recipesByInput,
        List<ProcessableInput> inputs,
        List<FuelOption> fuels
    ) {
        private static Catalog empty() {
            return new Catalog(Map.of(), List.of(), List.of());
        }
    }

    private record CachedCatalog(String sessionKey, long builtAtTick, Catalog catalog) {
    }

    private static CachedCatalog cachedCatalog;

    private static final class ProcessableBuilder {
        private final String inputId;
        private final String displayName;
        private final ItemStack previewStack;
        private String outputDisplayName;
        private ItemStack outputPreviewStack;
        private final EnumSet<StationType> compatibleStations = EnumSet.noneOf(StationType.class);

        private ProcessableBuilder(
            String inputId,
            String displayName,
            ItemStack previewStack,
            String outputDisplayName,
            ItemStack outputPreviewStack
        ) {
            this.inputId = inputId;
            this.displayName = displayName;
            this.previewStack = previewStack;
            this.outputDisplayName = outputDisplayName;
            this.outputPreviewStack = outputPreviewStack;
        }

        private void addStation(StationType stationType, String outputName, ItemStack outputPreview) {
            compatibleStations.add(stationType);
            if ((outputDisplayName == null || outputDisplayName.isBlank()) && outputName != null) {
                outputDisplayName = outputName;
            }
            if ((outputPreviewStack == null || outputPreviewStack.isEmpty()) && outputPreview != null) {
                outputPreviewStack = outputPreview.copy();
            }
        }

        private ProcessableInput build() {
            return new ProcessableInput(
                inputId,
                displayName,
                previewStack.copy(),
                outputDisplayName != null ? outputDisplayName : "",
                outputPreviewStack != null ? outputPreviewStack.copy() : ItemStack.EMPTY,
                Set.copyOf(compatibleStations)
            );
        }
    }

    public static List<SmeltingRecipeCandidate> getRecipesForInput(MinecraftClient client, String inputId, StationMode stationMode) {
        if (inputId == null || inputId.isBlank()) {
            return List.of();
        }
        return buildCatalog(client).recipesByInput()
            .getOrDefault(inputId, List.of())
            .stream()
            .filter(candidate -> stationMode == null || stationMode.allows(candidate.stationType()))
            .sorted(recipeComparator(stationMode))
            .toList();
    }

    public static List<ProcessableInput> getProcessableInputs(MinecraftClient client, StationMode stationMode) {
        return buildCatalog(client).inputs().stream()
            .filter(input -> stationMode == null
                || stationMode == StationMode.AUTO
                || input.compatibleStations().stream().anyMatch(stationMode::allows))
            .toList();
    }

    public static List<FuelOption> getFuelOptions(MinecraftClient client) {
        return buildCatalog(client).fuels();
    }

    public static void invalidateCatalogCache() {
        cachedCatalog = null;
    }

    public static boolean isFuel(MinecraftClient client, ItemStack stack) {
        return getBurnTime(client, stack) > 0;
    }

    public static int getBurnTime(MinecraftClient client, ItemStack stack) {
        if (client == null || client.world == null || stack == null || stack.isEmpty()) {
            return 0;
        }
        FuelRegistry fuelRegistry = client.world.getFuelRegistry();
        return fuelRegistry.getFuelTicks(stack);
    }

    public static boolean isSafeAutoFuel(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        Item item = stack.getItem();
        if (item == Items.AIR || item.getMaxCount() == 1) {
            return false;
        }
        Identifier itemId = Registries.ITEM.getId(item);
        if (itemId == null) {
            return false;
        }
        String fullId = itemId.toString();
        if (AUTO_FUEL_BLOCKED_IDS.contains(fullId)) {
            return false;
        }
        String path = itemId.getPath();
        if (path.endsWith("_log")
            || path.endsWith("_wood")
            || path.endsWith("_stem")
            || path.endsWith("_hyphae")
            || path.endsWith("_planks")
            || path.endsWith("_sapling")
            || path.contains("shulker_box")
            || path.contains("boat")) {
            return false;
        }
        return !path.contains("chest")
            && !path.contains("barrel")
            && !path.contains("crafting_table")
            && !path.contains("furnace")
            && !path.contains("smoker")
            && !path.contains("hopper")
            && !path.contains("dispenser")
            && !path.contains("dropper")
            && !path.contains("pickaxe")
            && !path.contains("axe")
            && !path.contains("shovel")
            && !path.contains("hoe")
            && !path.contains("sword")
            && !path.contains("helmet")
            && !path.contains("chestplate")
            && !path.contains("leggings")
            && !path.contains("boots")
            && !path.contains("shield");
    }

    public static boolean isAutoFallbackFuel(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        Item item = stack.getItem();
        if (item == Items.AIR || item.getMaxCount() == 1) {
            return false;
        }
        Identifier itemId = Registries.ITEM.getId(item);
        if (itemId == null) {
            return false;
        }
        String fullId = itemId.toString();
        if (AUTO_FUEL_FALLBACK_BLOCKED_IDS.contains(fullId)) {
            return false;
        }
        String path = itemId.getPath();
        return !path.contains("chest")
            && !path.contains("barrel")
            && !path.contains("crafting_table")
            && !path.contains("furnace")
            && !path.contains("smoker")
            && !path.contains("hopper")
            && !path.contains("dispenser")
            && !path.contains("dropper")
            && !path.contains("pickaxe")
            && !path.contains("axe")
            && !path.contains("shovel")
            && !path.contains("hoe")
            && !path.contains("sword")
            && !path.contains("helmet")
            && !path.contains("chestplate")
            && !path.contains("leggings")
            && !path.contains("boots")
            && !path.contains("shield")
            && !path.contains("shulker_box")
            && !path.contains("boat");
    }

    public static boolean hasEnoughFuel(
        MinecraftClient client,
        SmeltingRecipeCandidate candidate,
        int inputAmount,
        FuelMode fuelMode,
        List<String> preferredFuelItems,
        String exactFuelItemId
    ) {
        if (candidate == null || inputAmount <= 0) {
            return false;
        }
        return getAvailableBurnTicks(client, fuelMode, preferredFuelItems, exactFuelItemId) >= requiredBurnTicks(candidate, inputAmount);
    }

    public static int requiredBurnTicks(SmeltingRecipeCandidate candidate, int inputAmount) {
        if (candidate == null || inputAmount <= 0) {
            return 0;
        }
        return Math.max(1, candidate.cookTime()) * Math.max(1, inputAmount);
    }

    public static int getAvailableBurnTicks(
        MinecraftClient client,
        FuelMode fuelMode,
        List<String> preferredFuelItems,
        String exactFuelItemId
    ) {
        if (client == null || client.player == null) {
            return 0;
        }

        int total = 0;
        for (int slot = 0; slot < client.player.getInventory().size(); slot++) {
            ItemStack stack = client.player.getInventory().getStack(slot);
            if (stack.isEmpty()) {
                continue;
            }
            int burnTime = getBurnTime(client, stack);
            if (burnTime <= 0) {
                continue;
            }
            if (!isFuelAllowedByMode(stack, fuelMode, preferredFuelItems, exactFuelItemId)) {
                continue;
            }
            total += burnTime * stack.getCount();
        }
        return total;
    }

    public static boolean isFuelAllowedByMode(
        ItemStack stack,
        FuelMode fuelMode,
        List<String> preferredFuelItems,
        String exactFuelItemId
    ) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        String itemId = Registries.ITEM.getId(stack.getItem()).toString();
        return switch (fuelMode != null ? fuelMode : FuelMode.AUTO) {
            case EXACT -> exactFuelItemId != null && exactFuelItemId.equals(itemId);
            case PREFERRED -> isPreferredFuel(itemId, preferredFuelItems) || isSafeAutoFuel(stack) || isAutoFallbackFuel(stack);
            case AUTO -> isSafeAutoFuel(stack) || isAutoFallbackFuel(stack);
        };
    }

    public static boolean isPreferredFuel(String itemId, List<String> preferredFuelItems) {
        if (itemId == null || preferredFuelItems == null || preferredFuelItems.isEmpty()) {
            return false;
        }
        for (String preferred : preferredFuelItems) {
            if (itemId.equals(preferred)) {
                return true;
            }
        }
        return false;
    }

    private static Catalog buildCatalog(MinecraftClient client) {
        if (client == null || client.world == null || client.player == null) {
            return Catalog.empty();
        }

        String sessionKey = buildCatalogSessionKey(client);
        long worldTime = client.world.getTime();
        CachedCatalog cached = cachedCatalog;
        if (cached != null
            && cached.sessionKey().equals(sessionKey)
            && worldTime - cached.builtAtTick() <= CATALOG_CACHE_TTL_TICKS) {
            return cached.catalog();
        }

        Map<String, List<SmeltingRecipeCandidate>> recipesByInput = new LinkedHashMap<>();
        Map<String, ProcessableBuilder> processableByInput = new LinkedHashMap<>();
        Set<String> seenKeys = new HashSet<>();

        IntegratedServer integratedServer = getIntegratedServer(client);
        if (integratedServer != null) {
            var registries = integratedServer.getRegistryManager();
            Iterable<?> recipes = RecipeIntrospectionHelper.getAllRecipesFromManager(integratedServer.getRecipeManager());
            populateRecipeType(recipes, StationType.FURNACE, registries, recipesByInput, processableByInput, seenKeys);
            populateRecipeType(recipes, StationType.BLAST_FURNACE, registries, recipesByInput, processableByInput, seenKeys);
            populateRecipeType(recipes, StationType.SMOKER, registries, recipesByInput, processableByInput, seenKeys);
        } else {
            Object clientRecipeManager = RecipeIntrospectionHelper.getClientRecipeManager(client);
            if (clientRecipeManager != null) {
                Iterable<?> recipes = RecipeIntrospectionHelper.getAllRecipesFromManager(clientRecipeManager);
                RegistryWrapper.WrapperLookup registries = client.world.getRegistryManager();
                populateRecipeType(recipes, StationType.FURNACE, registries, recipesByInput, processableByInput, seenKeys);
                populateRecipeType(recipes, StationType.BLAST_FURNACE, registries, recipesByInput, processableByInput, seenKeys);
                populateRecipeType(recipes, StationType.SMOKER, registries, recipesByInput, processableByInput, seenKeys);
            }
            populateRecipeBookRecipes(client, recipesByInput, processableByInput, seenKeys);
        }

        List<ProcessableInput> inputs = processableByInput.values().stream()
            .map(ProcessableBuilder::build)
            .sorted(Comparator.comparing(ProcessableInput::displayName, String.CASE_INSENSITIVE_ORDER))
            .toList();

        List<FuelOption> fuels = buildFuelOptions(client);

        Map<String, List<SmeltingRecipeCandidate>> immutableRecipes = new LinkedHashMap<>();
        for (Map.Entry<String, List<SmeltingRecipeCandidate>> entry : recipesByInput.entrySet()) {
            immutableRecipes.put(entry.getKey(), entry.getValue().stream()
                .sorted(recipeComparator(StationMode.AUTO))
                .toList());
        }
        Catalog catalog = new Catalog(Map.copyOf(immutableRecipes), inputs, fuels);
        cachedCatalog = new CachedCatalog(sessionKey, worldTime, catalog);
        return catalog;
    }

    @SuppressWarnings("deprecation")
    private static void populateRecipeType(
        Iterable<?> recipes,
        StationType stationType,
        RegistryWrapper.WrapperLookup registries,
        Map<String, List<SmeltingRecipeCandidate>> recipesByInput,
        Map<String, ProcessableBuilder> processableByInput,
        Set<String> seenKeys
    ) {
        if (recipes == null || stationType == null) {
            return;
        }

        for (Object rawEntry : recipes) {
            try {
                if (!(rawEntry instanceof RecipeEntry<?> recipeEntry)) {
                    continue;
                }
                if (!(recipeEntry.value() instanceof AbstractCookingRecipe recipe)) {
                    continue;
                }
                if (StationType.fromRecipeType(recipe.getType()) != stationType) {
                    continue;
                }

                for (RegistryEntry<Item> entry : recipe.ingredient().getMatchingItems().toList()) {
                    Item inputItem = entry.value();
                    if (inputItem == null || inputItem == Items.AIR) {
                        continue;
                    }

                    ItemStack inputPreview = new ItemStack(inputItem);
                    ItemStack result = recipe.craft(new SingleStackRecipeInput(inputPreview.copy()), registries);
                    if (result.isEmpty() || result.getItem() == Items.AIR) {
                        continue;
                    }

                    Identifier inputId = Registries.ITEM.getId(inputItem);
                    Identifier outputId = Registries.ITEM.getId(result.getItem());
                    if (inputId == null || outputId == null) {
                        continue;
                    }

                    String dedupeKey = inputId + "|" + outputId + "|" + stationType.name() + "|" + recipeEntry.id().getValue();
                    if (!seenKeys.add(dedupeKey)) {
                        continue;
                    }

                    SmeltingRecipeCandidate candidate = new SmeltingRecipeCandidate(
                        inputId.toString(),
                        inputPreview.getName().getString(),
                        inputPreview.copy(),
                        outputId.toString(),
                        result.getName().getString(),
                        result.copy(),
                        stationType,
                        Math.max(1, recipe.getCookingTime()),
                        Math.max(1, result.getCount()),
                        recipe.getExperience(),
                        recipeEntry.id().getValue().toString()
                    );
                    recipesByInput.computeIfAbsent(candidate.inputId(), ignored -> new ArrayList<>()).add(candidate);

                    processableByInput
                        .computeIfAbsent(
                            candidate.inputId(),
                            ignored -> new ProcessableBuilder(
                                candidate.inputId(),
                                candidate.inputDisplayName(),
                                candidate.inputPreviewStack(),
                                candidate.outputDisplayName(),
                                candidate.outputPreviewStack()
                            )
                        )
                        .addStation(candidate.stationType(), candidate.outputDisplayName(), candidate.outputPreviewStack());
                }
            } catch (RuntimeException ignored) {
                // Skip malformed or unsupported cooking recipes instead of crashing picker initialization.
            }
        }
    }

    private static void populateRecipeBookRecipes(
        MinecraftClient client,
        Map<String, List<SmeltingRecipeCandidate>> recipesByInput,
        Map<String, ProcessableBuilder> processableByInput,
        Set<String> seenKeys
    ) {
        ClientRecipeBook recipeBook = client.player.getRecipeBook();
        recipeBook.refresh();
        for (RecipeResultCollection collection : recipeBook.getOrderedResults()) {
            for (RecipeDisplayEntry entry : collection.getAllRecipes()) {
                try {
                    if (!(entry.display() instanceof FurnaceRecipeDisplay display)) {
                        continue;
                    }

                    StationType stationType = stationTypeFromCategory(entry.category());
                    if (stationType == null) {
                        continue;
                    }

                    ItemStack inputStack = safeGetFirst(display.ingredient());
                    ItemStack resultStack = safeGetFirst(display.result());
                    if (inputStack.isEmpty() || resultStack.isEmpty()) {
                        continue;
                    }

                    Identifier inputId = Registries.ITEM.getId(inputStack.getItem());
                    Identifier outputId = Registries.ITEM.getId(resultStack.getItem());
                    if (inputId == null || outputId == null) {
                        continue;
                    }

                    String dedupeKey = inputId + "|" + outputId + "|" + stationType.name() + "|" + entry.id().index();
                    if (!seenKeys.add(dedupeKey)) {
                        continue;
                    }

                    SmeltingRecipeCandidate candidate = new SmeltingRecipeCandidate(
                        inputId.toString(),
                        inputStack.getName().getString(),
                        inputStack.copy(),
                        outputId.toString(),
                        resultStack.getName().getString(),
                        resultStack.copy(),
                        stationType,
                        Math.max(1, display.duration()),
                        Math.max(1, resultStack.getCount()),
                        display.experience(),
                        "recipe_book:" + entry.id().index()
                    );
                    recipesByInput.computeIfAbsent(candidate.inputId(), ignored -> new ArrayList<>()).add(candidate);
                    processableByInput
                        .computeIfAbsent(
                            candidate.inputId(),
                            ignored -> new ProcessableBuilder(
                                candidate.inputId(),
                                candidate.inputDisplayName(),
                                candidate.inputPreviewStack(),
                                candidate.outputDisplayName(),
                                candidate.outputPreviewStack()
                            )
                        )
                        .addStation(candidate.stationType(), candidate.outputDisplayName(), candidate.outputPreviewStack());
                } catch (RuntimeException ignored) {
                    // Skip recipe book entries that cannot be resolved on this client/session.
                }
            }
        }
    }

    private static ItemStack safeGetFirst(net.minecraft.recipe.display.SlotDisplay slotDisplay) {
        if (slotDisplay == null) {
            return ItemStack.EMPTY;
        }
        try {
            ItemStack stack = slotDisplay.getFirst(EMPTY_CONTEXT);
            return stack != null ? stack : ItemStack.EMPTY;
        } catch (RuntimeException ignored) {
            return ItemStack.EMPTY;
        }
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

    private static StationType stationTypeFromCategory(RecipeBookCategory category) {
        if (category == RecipeBookCategories.FURNACE_BLOCKS
            || category == RecipeBookCategories.FURNACE_FOOD
            || category == RecipeBookCategories.FURNACE_MISC) {
            return StationType.FURNACE;
        }
        if (category == RecipeBookCategories.BLAST_FURNACE_BLOCKS
            || category == RecipeBookCategories.BLAST_FURNACE_MISC) {
            return StationType.BLAST_FURNACE;
        }
        if (category == RecipeBookCategories.SMOKER_FOOD) {
            return StationType.SMOKER;
        }
        return null;
    }

    private static IntegratedServer getIntegratedServer(MinecraftClient client) {
        try {
            return client.getServer();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static List<FuelOption> buildFuelOptions(MinecraftClient client) {
        if (client == null || client.world == null) {
            return List.of();
        }

        List<FuelOption> options = new ArrayList<>();
        for (Item item : Registries.ITEM) {
            if (item == Items.AIR) {
                continue;
            }
            ItemStack preview = new ItemStack(item);
            int burnTime = getBurnTime(client, preview);
            if (burnTime <= 0) {
                continue;
            }
            Identifier itemId = Registries.ITEM.getId(item);
            if (itemId == null) {
                continue;
            }
            options.add(new FuelOption(
                itemId.toString(),
                preview.getName().getString(),
                preview.copy(),
                burnTime,
                isSafeAutoFuel(preview)
            ));
        }
        options.sort(Comparator.comparing(FuelOption::displayName, String.CASE_INSENSITIVE_ORDER));
        return List.copyOf(options);
    }

    private static Comparator<SmeltingRecipeCandidate> recipeComparator(StationMode stationMode) {
        return Comparator
            .comparingInt((SmeltingRecipeCandidate candidate) -> stationPriority(candidate.stationType(), stationMode))
            .thenComparing(SmeltingRecipeCandidate::outputDisplayName, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(SmeltingRecipeCandidate::recipeKey);
    }

    private static int stationPriority(StationType stationType, StationMode stationMode) {
        if (stationMode == StationMode.FURNACE) {
            return stationType == StationType.FURNACE ? 0 : 1;
        }
        if (stationMode == StationMode.BLAST_FURNACE) {
            return stationType == StationType.BLAST_FURNACE ? 0 : 1;
        }
        if (stationMode == StationMode.SMOKER) {
            return stationType == StationType.SMOKER ? 0 : 1;
        }
        return switch (stationType) {
            case BLAST_FURNACE, SMOKER -> 0;
            case FURNACE -> 1;
        };
    }
}
