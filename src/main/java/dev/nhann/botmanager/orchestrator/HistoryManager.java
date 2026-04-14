package dev.nhann.botmanager.orchestrator;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * A simple manager for undo/redo history.
 * Keeps a limited number of snapshots (HistoryStates) of the graph.
 */
public final class HistoryManager {
    private final Deque<HistoryState> undoStack = new ArrayDeque<>();
    private final Deque<HistoryState> redoStack = new ArrayDeque<>();
    private static final int MAX_HISTORY = 50;

    /**
     * Push a new state snapshot. Redo stack is cleared after a push.
     */
    public void push(HistoryState state) {
        if (state == null) return;
        // Don't push identical states
        if (!undoStack.isEmpty() && undoStack.peek().equals(state)) return;
        
        undoStack.push(state);
        redoStack.clear();
        
        if (undoStack.size() > MAX_HISTORY) {
            undoStack.removeLast();
        }
    }

    public boolean canUndo() {
        return undoStack.size() >= 2; // Need current + previous to revert
    }

    public boolean canRedo() {
        return !redoStack.isEmpty();
    }

    /**
     * Returns the previous state and moves the current to redo stack.
     */
    public HistoryState undo() {
        if (!canUndo()) return null;
        
        // Peek the current state, move it to redo
        HistoryState current = undoStack.pop();
        redoStack.push(current);
        
        // Return the new current (previous) state
        return undoStack.peek();
    }

    /**
     * Re-pushes the redone state to undo stack and returns it.
     */
    public HistoryState redo() {
        if (!canRedo()) return null;
        
        HistoryState state = redoStack.pop();
        undoStack.push(state);
        return state;
    }

    public void clear() {
        undoStack.clear();
        redoStack.clear();
    }
}
