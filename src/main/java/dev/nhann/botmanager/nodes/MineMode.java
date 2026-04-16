package dev.nhann.botmanager.nodes;

public enum MineMode {
    AUTO_SEARCH,    // Let Baritone search and mine a chosen block type
    SPECIFIC_BLOCK, // Navigate to one exact block, then mine that block
    DIRECTIONAL     // Mine forward from a fixed start position and rotation
}
