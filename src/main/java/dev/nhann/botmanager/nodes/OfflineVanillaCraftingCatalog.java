package dev.nhann.botmanager.nodes;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

final class OfflineVanillaCraftingCatalog {
    private static final String RECIPE_PREFIX = "data/minecraft/recipe/";
    private static final String ITEM_TAG_PREFIX = "data/minecraft/tags/item/";
    private static final String PROBE_RECIPE = RECIPE_PREFIX + "crafting_table.json";
    private static VanillaCatalog cachedCatalog;

    private OfflineVanillaCraftingCatalog() {
    }

    record ManualIngredient(List<String> acceptedItemIds, String displayName, ItemStack previewStack) {
        ManualIngredient {
            acceptedItemIds = acceptedItemIds == null ? List.of() : List.copyOf(acceptedItemIds);
            displayName = displayName == null ? "" : displayName;
            previewStack = previewStack == null ? ItemStack.EMPTY : previewStack.copy();
        }

        boolean matches(String itemId) {
            return itemId != null && acceptedItemIds.contains(itemId);
        }
    }

    record ManualRecipe(
        String recipeKey,
        String outputId,
        String displayName,
        ItemStack previewStack,
        int outputCount,
        boolean requiresCraftingTable,
        boolean shaped,
        int width,
        int height,
        List<ManualIngredient> ingredients
    ) {
        ManualRecipe {
            recipeKey = recipeKey == null ? "" : recipeKey;
            outputId = outputId == null ? "" : outputId;
            displayName = displayName == null ? "" : displayName;
            previewStack = previewStack == null ? ItemStack.EMPTY : previewStack.copy();
            outputCount = Math.max(1, outputCount);
            width = Math.max(0, width);
            height = Math.max(0, height);
            ingredients = ingredients == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(ingredients));
        }
    }

    record VanillaCatalog(Map<String, List<ManualRecipe>> recipesByOutput) {
        private static VanillaCatalog empty() {
            return new VanillaCatalog(Map.of());
        }
    }

    static VanillaCatalog getCatalog() {
        VanillaCatalog cached = cachedCatalog;
        if (cached != null) {
            return cached;
        }

        VanillaCatalog loaded = loadCatalog();
        cachedCatalog = loaded;
        return loaded;
    }

    static void invalidateCache() {
        cachedCatalog = null;
    }

    private static VanillaCatalog loadCatalog() {
        Path dataSource = locateMinecraftDataSource();
        if (dataSource == null) {
            return VanillaCatalog.empty();
        }

        Map<String, JsonObject> rawTags = new LinkedHashMap<>();
        Map<String, JsonObject> rawRecipes = new LinkedHashMap<>();
        try {
            if (Files.isRegularFile(dataSource)) {
                collectJsonFromZip(dataSource, ITEM_TAG_PREFIX, rawTags);
                collectJsonFromZip(dataSource, RECIPE_PREFIX, rawRecipes);
            } else if (Files.isDirectory(dataSource)) {
                collectJsonFromDirectory(dataSource, ITEM_TAG_PREFIX, rawTags);
                collectJsonFromDirectory(dataSource, RECIPE_PREFIX, rawRecipes);
            }
        } catch (IOException ignored) {
            return VanillaCatalog.empty();
        }

        if (rawRecipes.isEmpty()) {
            return VanillaCatalog.empty();
        }

        Map<String, List<String>> resolvedTags = resolveItemTags(rawTags);
        Map<String, List<ManualRecipe>> recipesByOutput = new LinkedHashMap<>();
        for (Map.Entry<String, JsonObject> entry : rawRecipes.entrySet()) {
            ManualRecipe recipe = parseRecipe(entry.getKey(), entry.getValue(), resolvedTags);
            if (recipe == null || recipe.outputId().isBlank()) {
                continue;
            }
            recipesByOutput.computeIfAbsent(recipe.outputId(), ignored -> new ArrayList<>()).add(recipe);
        }

        Map<String, List<ManualRecipe>> frozen = new LinkedHashMap<>();
        for (Map.Entry<String, List<ManualRecipe>> entry : recipesByOutput.entrySet()) {
            frozen.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return new VanillaCatalog(Map.copyOf(frozen));
    }

    private static Path locateMinecraftDataSource() {
        List<Path> candidates = new ArrayList<>();
        addCodeSource(candidates, MinecraftClient.class);
        addClasspathEntries(candidates);

        for (Path candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            try {
                if (containsProbeRecipe(candidate)) {
                    return candidate;
                }
            } catch (IOException ignored) {
            }
        }
        return null;
    }

    private static void addCodeSource(List<Path> candidates, Class<?> type) {
        if (type == null) {
            return;
        }

        try {
            CodeSource source = type.getProtectionDomain() != null ? type.getProtectionDomain().getCodeSource() : null;
            if (source == null || source.getLocation() == null) {
                return;
            }
            candidates.add(Path.of(source.getLocation().toURI()));
        } catch (URISyntaxException | IllegalArgumentException ignored) {
        }
    }

    private static void addClasspathEntries(List<Path> candidates) {
        String classPath = System.getProperty("java.class.path", "");
        if (classPath.isBlank()) {
            return;
        }

        for (String rawEntry : classPath.split(java.io.File.pathSeparator)) {
            if (rawEntry == null || rawEntry.isBlank()) {
                continue;
            }
            try {
                candidates.add(Path.of(rawEntry));
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    private static boolean containsProbeRecipe(Path source) throws IOException {
        if (Files.isRegularFile(source)) {
            try (ZipFile zipFile = new ZipFile(source.toFile())) {
                return zipFile.getEntry(PROBE_RECIPE) != null;
            }
        }
        if (Files.isDirectory(source)) {
            return Files.isRegularFile(source.resolve(PROBE_RECIPE.replace('/', java.io.File.separatorChar)));
        }
        return false;
    }

    private static void collectJsonFromZip(Path zipPath, String prefix, Map<String, JsonObject> sink) throws IOException {
        try (ZipFile zipFile = new ZipFile(zipPath.toFile())) {
            var entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory() || !entry.getName().startsWith(prefix) || !entry.getName().endsWith(".json")) {
                    continue;
                }

                try (InputStream inputStream = zipFile.getInputStream(entry)) {
                    JsonObject json = parseJsonObject(inputStream);
                    if (json != null) {
                        sink.put(entry.getName(), json);
                    }
                }
            }
        }
    }

    private static void collectJsonFromDirectory(Path root, String prefix, Map<String, JsonObject> sink) throws IOException {
        Path basePath = root.resolve(prefix.replace('/', java.io.File.separatorChar));
        if (!Files.isDirectory(basePath)) {
            return;
        }

        try (var stream = Files.walk(basePath)) {
            stream
                .filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().endsWith(".json"))
                .forEach(path -> {
                    try (InputStream inputStream = Files.newInputStream(path)) {
                        JsonObject json = parseJsonObject(inputStream);
                        if (json == null) {
                            return;
                        }
                        String relativePath = root.relativize(path).toString().replace('\\', '/');
                        sink.put(relativePath, json);
                    } catch (IOException ignored) {
                    }
                });
        }
    }

    private static JsonObject parseJsonObject(InputStream inputStream) throws IOException {
        try (Reader reader = new InputStreamReader(inputStream, StandardCharsets.UTF_8)) {
            JsonElement parsed = JsonParser.parseReader(reader);
            return parsed != null && parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        }
    }

    private static Map<String, List<String>> resolveItemTags(Map<String, JsonObject> rawTags) {
        Map<String, List<TagReference>> references = new LinkedHashMap<>();
        for (Map.Entry<String, JsonObject> entry : rawTags.entrySet()) {
            String tagId = toMinecraftId(entry.getKey(), ITEM_TAG_PREFIX);
            if (tagId == null || tagId.isBlank()) {
                continue;
            }
            references.put(tagId, parseTagReferences(entry.getValue()));
        }

        Map<String, List<String>> resolved = new HashMap<>();
        for (String tagId : references.keySet()) {
            resolveTag(tagId, references, resolved, new HashSet<>());
        }
        return resolved;
    }

    private static List<TagReference> parseTagReferences(JsonObject json) {
        if (json == null || !json.has("values") || !json.get("values").isJsonArray()) {
            return List.of();
        }

        List<TagReference> references = new ArrayList<>();
        for (JsonElement value : json.getAsJsonArray("values")) {
            collectIngredientReferences(value, references);
        }
        return List.copyOf(references);
    }

    private static List<String> resolveTag(
        String tagId,
        Map<String, List<TagReference>> references,
        Map<String, List<String>> resolved,
        Set<String> visiting
    ) {
        List<String> cached = resolved.get(tagId);
        if (cached != null) {
            return cached;
        }
        if (!visiting.add(tagId)) {
            return List.of();
        }

        LinkedHashSet<String> itemIds = new LinkedHashSet<>();
        for (TagReference reference : references.getOrDefault(tagId, List.of())) {
            if (reference.tag()) {
                itemIds.addAll(resolveTag(reference.id(), references, resolved, visiting));
            } else if (isKnownItemId(reference.id())) {
                itemIds.add(reference.id());
            }
        }

        visiting.remove(tagId);
        List<String> result = List.copyOf(itemIds);
        resolved.put(tagId, result);
        return result;
    }

    private static ManualRecipe parseRecipe(
        String resourcePath,
        JsonObject json,
        Map<String, List<String>> resolvedTags
    ) {
        if (json == null) {
            return null;
        }

        String type = getString(json, "type");
        if (!Objects.equals(type, "minecraft:crafting_shaped") && !Objects.equals(type, "minecraft:crafting_shapeless")) {
            return null;
        }

        JsonObject resultObject = getObject(json, "result");
        String outputId = resultObject != null ? firstNonBlank(getString(resultObject, "id"), getString(resultObject, "item")) : null;
        if (!isKnownItemId(outputId)) {
            return null;
        }

        int outputCount = Math.max(1, getInt(resultObject, "count", 1));
        ItemStack outputStack = createPreviewStack(outputId, outputCount);
        if (outputStack.isEmpty()) {
            return null;
        }

        String recipeKey = toMinecraftId(resourcePath, RECIPE_PREFIX);
        if (recipeKey == null || recipeKey.isBlank()) {
            return null;
        }

        if (Objects.equals(type, "minecraft:crafting_shaped")) {
            return parseShapedRecipe(recipeKey, outputId, outputStack, json, resolvedTags);
        }
        return parseShapelessRecipe(recipeKey, outputId, outputStack, json, resolvedTags);
    }

    private static ManualRecipe parseShapedRecipe(
        String recipeKey,
        String outputId,
        ItemStack outputStack,
        JsonObject json,
        Map<String, List<String>> resolvedTags
    ) {
        JsonArray patternArray = json.getAsJsonArray("pattern");
        JsonObject keyObject = getObject(json, "key");
        if (patternArray == null || patternArray.isEmpty() || keyObject == null) {
            return null;
        }

        List<String> pattern = new ArrayList<>();
        int width = 0;
        for (JsonElement rowElement : patternArray) {
            if (!rowElement.isJsonPrimitive()) {
                return null;
            }
            String row = rowElement.getAsString();
            pattern.add(row);
            width = Math.max(width, row.length());
        }

        int height = pattern.size();
        if (width <= 0 || height <= 0 || width > 3 || height > 3) {
            return null;
        }

        Map<Character, ManualIngredient> keyMap = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : keyObject.entrySet()) {
            if (entry.getKey() == null || entry.getKey().length() != 1) {
                continue;
            }
            ManualIngredient ingredient = parseIngredient(entry.getValue(), resolvedTags);
            if (ingredient != null) {
                keyMap.put(entry.getKey().charAt(0), ingredient);
            }
        }

        List<ManualIngredient> ingredients = new ArrayList<>();
        for (int y = 0; y < height; y++) {
            String row = pattern.get(y);
            for (int x = 0; x < width; x++) {
                char symbol = x < row.length() ? row.charAt(x) : ' ';
                if (symbol == ' ') {
                    ingredients.add(null);
                    continue;
                }

                ManualIngredient ingredient = keyMap.get(symbol);
                if (ingredient == null) {
                    return null;
                }
                ingredients.add(ingredient);
            }
        }

        return new ManualRecipe(
            recipeKey,
            outputId,
            outputStack.getName().getString(),
            outputStack,
            outputStack.getCount(),
            width > 2 || height > 2,
            true,
            width,
            height,
            ingredients
        );
    }

    private static ManualRecipe parseShapelessRecipe(
        String recipeKey,
        String outputId,
        ItemStack outputStack,
        JsonObject json,
        Map<String, List<String>> resolvedTags
    ) {
        JsonArray ingredientsArray = json.getAsJsonArray("ingredients");
        if (ingredientsArray == null || ingredientsArray.isEmpty() || ingredientsArray.size() > 9) {
            return null;
        }

        List<ManualIngredient> ingredients = new ArrayList<>();
        for (JsonElement element : ingredientsArray) {
            ManualIngredient ingredient = parseIngredient(element, resolvedTags);
            if (ingredient == null) {
                return null;
            }
            ingredients.add(ingredient);
        }

        return new ManualRecipe(
            recipeKey,
            outputId,
            outputStack.getName().getString(),
            outputStack,
            outputStack.getCount(),
            ingredients.size() > 4,
            false,
            Math.min(3, ingredients.size()),
            Math.max(1, (int) Math.ceil(ingredients.size() / 3.0D)),
            ingredients
        );
    }

    private static ManualIngredient parseIngredient(JsonElement element, Map<String, List<String>> resolvedTags) {
        List<String> acceptedItemIds = parseIngredientOptions(element, resolvedTags);
        if (acceptedItemIds.isEmpty()) {
            return null;
        }

        ItemStack previewStack = createPreviewStack(acceptedItemIds.getFirst(), 1);
        if (previewStack.isEmpty()) {
            return null;
        }

        return new ManualIngredient(acceptedItemIds, previewStack.getName().getString(), previewStack);
    }

    private static List<String> parseIngredientOptions(JsonElement element, Map<String, List<String>> resolvedTags) {
        LinkedHashSet<String> accepted = new LinkedHashSet<>();
        collectIngredientOptions(element, resolvedTags, accepted);
        return List.copyOf(accepted);
    }

    private static void collectIngredientOptions(
        JsonElement element,
        Map<String, List<String>> resolvedTags,
        Set<String> acceptedItemIds
    ) {
        if (element == null || element.isJsonNull()) {
            return;
        }

        if (element.isJsonPrimitive()) {
            String rawValue = element.getAsString();
            if (rawValue == null || rawValue.isBlank()) {
                return;
            }

            if (rawValue.startsWith("#")) {
                acceptedItemIds.addAll(resolvedTags.getOrDefault(normalizeId(rawValue.substring(1)), List.of()));
            } else {
                String itemId = normalizeId(rawValue);
                if (isKnownItemId(itemId)) {
                    acceptedItemIds.add(itemId);
                }
            }
            return;
        }

        if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) {
                collectIngredientOptions(child, resolvedTags, acceptedItemIds);
            }
            return;
        }

        if (!element.isJsonObject()) {
            return;
        }

        JsonObject object = element.getAsJsonObject();
        String itemId = firstNonBlank(getString(object, "item"), getString(object, "id"));
        if (itemId != null && !itemId.isBlank()) {
            if (itemId.startsWith("#")) {
                acceptedItemIds.addAll(resolvedTags.getOrDefault(normalizeId(itemId.substring(1)), List.of()));
            } else {
                String normalized = normalizeId(itemId);
                if (isKnownItemId(normalized)) {
                    acceptedItemIds.add(normalized);
                }
            }
        }

        String tagId = getString(object, "tag");
        if (tagId != null && !tagId.isBlank()) {
            acceptedItemIds.addAll(resolvedTags.getOrDefault(normalizeId(tagId), List.of()));
        }

        if (object.has("values")) {
            collectIngredientOptions(object.get("values"), resolvedTags, acceptedItemIds);
        }
    }

    private static void collectIngredientReferences(JsonElement element, List<TagReference> references) {
        if (element == null || element.isJsonNull()) {
            return;
        }

        if (element.isJsonPrimitive()) {
            addReference(element.getAsString(), references);
            return;
        }

        if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) {
                collectIngredientReferences(child, references);
            }
            return;
        }

        if (!element.isJsonObject()) {
            return;
        }

        JsonObject object = element.getAsJsonObject();
        String tagId = getString(object, "tag");
        if (tagId != null && !tagId.isBlank()) {
            addReference("#" + tagId, references);
        }
        addReference(firstNonBlank(getString(object, "id"), getString(object, "item")), references);
        if (object.has("values")) {
            collectIngredientReferences(object.get("values"), references);
        }
    }

    private static void addReference(String rawId, List<TagReference> references) {
        if (rawId == null || rawId.isBlank()) {
            return;
        }

        boolean tag = rawId.startsWith("#");
        String normalized = normalizeId(tag ? rawId.substring(1) : rawId);
        if (normalized == null || normalized.isBlank()) {
            return;
        }
        references.add(new TagReference(tag, normalized));
    }

    private static JsonObject getObject(JsonObject json, String key) {
        if (json == null || key == null || !json.has(key) || !json.get(key).isJsonObject()) {
            return null;
        }
        return json.getAsJsonObject(key);
    }

    private static String getString(JsonObject json, String key) {
        if (json == null || key == null || !json.has(key) || !json.get(key).isJsonPrimitive()) {
            return null;
        }
        return json.get(key).getAsString();
    }

    private static int getInt(JsonObject json, String key, int defaultValue) {
        if (json == null || key == null || !json.has(key) || !json.get(key).isJsonPrimitive()) {
            return defaultValue;
        }
        try {
            return json.get(key).getAsInt();
        } catch (RuntimeException ignored) {
            return defaultValue;
        }
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static String toMinecraftId(String resourcePath, String prefix) {
        if (resourcePath == null || prefix == null || !resourcePath.startsWith(prefix) || !resourcePath.endsWith(".json")) {
            return null;
        }

        String path = resourcePath.substring(prefix.length(), resourcePath.length() - ".json".length());
        if (path.isBlank()) {
            return null;
        }
        return "minecraft:" + path.replace('\\', '/');
    }

    private static String normalizeId(String rawId) {
        if (rawId == null || rawId.isBlank()) {
            return null;
        }

        String trimmed = rawId.trim();
        try {
            Identifier identifier = Identifier.of(trimmed);
            return identifier.toString();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static ItemStack createPreviewStack(String itemId, int count) {
        if (!isKnownItemId(itemId)) {
            return ItemStack.EMPTY;
        }

        try {
            Item item = Registries.ITEM.get(Identifier.of(itemId));
            if (item == null || item == Items.AIR) {
                return ItemStack.EMPTY;
            }
            return new ItemStack(item, Math.max(1, count));
        } catch (Exception ignored) {
            return ItemStack.EMPTY;
        }
    }

    private static boolean isKnownItemId(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return false;
        }
        try {
            return Registries.ITEM.get(Identifier.of(itemId)) != Items.AIR;
        } catch (Exception ignored) {
            return false;
        }
    }

    private record TagReference(boolean tag, String id) {
    }
}
