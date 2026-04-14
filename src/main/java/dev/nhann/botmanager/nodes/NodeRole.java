package dev.nhann.botmanager.nodes;

public enum NodeRole {
    START("Start"),
    END("End"),
    NORMAL("Normal"),
    INTERRUPT("Interrupt");

    private final String label;

    NodeRole(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
