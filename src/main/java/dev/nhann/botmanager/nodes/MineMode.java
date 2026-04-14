package dev.nhann.botmanager.nodes;

public enum MineMode {
    AUTO_SEARCH,    // Baritone searches for specified block types
    SPECIFIC_BLOCK, // Baritone mines a single exact coordinate
    DIRECTIONAL     // Baritone mines in a specific direction
}
