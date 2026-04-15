package dev.nhann.botmanager.nodes;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.client.MinecraftClient;
import net.minecraft.recipe.RecipeDisplayEntry;
import net.minecraft.recipe.RecipeEntry;

final class RecipeIntrospectionHelper {
    private RecipeIntrospectionHelper() {
    }

    static Object getClientRecipeManager(MinecraftClient client) {
        if (client == null) {
            return null;
        }

        List<Object> sources = new ArrayList<>();
        sources.add(client);
        if (client.world != null) {
            sources.add(client.world);
        }
        if (client.getNetworkHandler() != null) {
            sources.add(client.getNetworkHandler());
        }
        if (client.player != null) {
            sources.add(client.player);
        }

        for (Object source : sources) {
            Object manager = findRecipeManagerOn(source);
            if (manager != null) {
                return manager;
            }
        }
        return null;
    }

    static boolean forEachRecipeDisplay(
        Object recipeManager,
        Object recipeId,
        Consumer<RecipeDisplayEntry> consumer
    ) {
        if (recipeManager == null || recipeId == null || consumer == null) {
            return false;
        }

        for (Class<?> type = recipeManager.getClass(); type != null; type = type.getSuperclass()) {
            for (var method : type.getDeclaredMethods()) {
                if (!method.getName().equals("forEachRecipeDisplay") || method.getParameterCount() != 2) {
                    continue;
                }
                try {
                    method.setAccessible(true);
                    method.invoke(recipeManager, recipeId, consumer);
                    return true;
                } catch (Exception ignored) {
                }
            }
        }

        return false;
    }

    static Iterable<?> getAllRecipesFromManager(Object recipeManager) {
        if (recipeManager == null) {
            return List.of();
        }

        Object result = tryNamedNoArgMethod(recipeManager, "values");
        Iterable<?> iterableResult = extractRecipeEntries(result);
        if (looksLikeRecipeEntries(iterableResult)) {
            return iterableResult;
        }

        result = tryNamedNoArgMethod(recipeManager, "getValues");
        iterableResult = extractRecipeEntries(result);
        if (looksLikeRecipeEntries(iterableResult)) {
            return iterableResult;
        }

        try {
            for (Class<?> type = recipeManager.getClass(); type != null; type = type.getSuperclass()) {
                for (var field : type.getDeclaredFields()) {
                    String fieldName = field.getName().toLowerCase();
                    if (!fieldName.contains("recipe") && !fieldName.contains("value")) {
                        continue;
                    }
                    field.setAccessible(true);
                    result = field.get(recipeManager);
                    iterableResult = extractRecipeEntries(result);
                    if (looksLikeRecipeEntries(iterableResult)) {
                        return iterableResult;
                    }
                }
            }
        } catch (Exception ignored) {
        }

        try {
            for (Class<?> type = recipeManager.getClass(); type != null; type = type.getSuperclass()) {
                for (var field : type.getDeclaredFields()) {
                    field.setAccessible(true);
                    result = field.get(recipeManager);
                    iterableResult = extractRecipeEntries(result);
                    if (looksLikeRecipeEntries(iterableResult)) {
                        return iterableResult;
                    }
                }
            }
        } catch (Exception ignored) {
        }

        return List.of();
    }

    private static Object findRecipeManagerOn(Object source) {
        if (source == null) {
            return null;
        }
        if (looksLikeRecipeManager(source)) {
            return source;
        }

        Object candidate = tryNamedNoArgMethod(source, "getRecipeManager");
        if (looksLikeRecipeManager(candidate)) {
            return candidate;
        }

        candidate = tryNamedNoArgMethod(source, "recipeManager");
        if (looksLikeRecipeManager(candidate)) {
            return candidate;
        }

        try {
            for (Class<?> type = source.getClass(); type != null; type = type.getSuperclass()) {
                for (var field : type.getDeclaredFields()) {
                    String fieldName = field.getName().toLowerCase();
                    if (!fieldName.contains("recipe") || !fieldName.contains("manager")) {
                        continue;
                    }
                    field.setAccessible(true);
                    candidate = field.get(source);
                    if (looksLikeRecipeManager(candidate)) {
                        return candidate;
                    }
                }
            }
        } catch (Exception ignored) {
        }

        return null;
    }

    private static boolean looksLikeRecipeManager(Object candidate) {
        if (candidate == null) {
            return false;
        }
        Iterable<?> recipes = getAllRecipesFromManager(candidate);
        return looksLikeRecipeEntries(recipes);
    }

    private static Object tryNamedNoArgMethod(Object source, String methodName) {
        if (source == null || methodName == null || methodName.isBlank()) {
            return null;
        }

        for (Class<?> type = source.getClass(); type != null; type = type.getSuperclass()) {
            try {
                var method = type.getDeclaredMethod(methodName);
                if (method.getParameterCount() == 0) {
                    method.setAccessible(true);
                    return method.invoke(source);
                }
            } catch (NoSuchMethodException ignored) {
            } catch (Exception ignored) {
                return null;
            }
        }

        return null;
    }

    private static Iterable<?> extractRecipeEntries(Object result) {
        if (result instanceof Iterable<?> iterable && looksLikeRecipeEntries(iterable)) {
            return iterable;
        }
        if (result instanceof Map<?, ?> map && looksLikeRecipeEntryValues(map)) {
            return map.values();
        }
        return List.of();
    }

    private static boolean looksLikeRecipeEntries(Iterable<?> iterable) {
        for (Object entry : iterable) {
            return entry instanceof RecipeEntry<?>;
        }
        return false;
    }

    private static boolean looksLikeRecipeEntryValues(Map<?, ?> map) {
        for (Object value : map.values()) {
            return value instanceof RecipeEntry<?>;
        }
        return false;
    }
}
