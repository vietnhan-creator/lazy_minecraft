package dev.nhann.botmanager.runtime.navigation;

import baritone.api.pathing.goals.Goal;

public final class NavigationRequest {
    private final Object owner;
    private final Goal goal;
    private final String description;
    private final NavigationCondition completionChecker;
    private final NavigationCondition invalidationChecker;
    private final NavigationDistanceProvider distanceSqProvider;
    private final int settleTicks;
    private final int calculatingPathTimeoutTicks;
    private final int stuckTimeoutTicks;
    private final double minimumProgressBlocks;
    private final int noPathFailureTicks;

    private NavigationRequest(Builder builder) {
        this.owner = builder.owner;
        this.goal = builder.goal;
        this.description = builder.description;
        this.completionChecker = builder.completionChecker;
        this.invalidationChecker = builder.invalidationChecker;
        this.distanceSqProvider = builder.distanceSqProvider;
        this.settleTicks = builder.settleTicks;
        this.calculatingPathTimeoutTicks = builder.calculatingPathTimeoutTicks;
        this.stuckTimeoutTicks = builder.stuckTimeoutTicks;
        this.minimumProgressBlocks = builder.minimumProgressBlocks;
        this.noPathFailureTicks = builder.noPathFailureTicks;
    }

    public static Builder builder(Object owner, Goal goal, String description) {
        return new Builder(owner, goal, description);
    }

    public Object owner() {
        return owner;
    }

    public Goal goal() {
        return goal;
    }

    public String description() {
        return description;
    }

    public NavigationCondition completionChecker() {
        return completionChecker;
    }

    public NavigationCondition invalidationChecker() {
        return invalidationChecker;
    }

    public NavigationDistanceProvider distanceSqProvider() {
        return distanceSqProvider;
    }

    public int settleTicks() {
        return settleTicks;
    }

    public int calculatingPathTimeoutTicks() {
        return calculatingPathTimeoutTicks;
    }

    public int stuckTimeoutTicks() {
        return stuckTimeoutTicks;
    }

    public double minimumProgressBlocks() {
        return minimumProgressBlocks;
    }

    public int noPathFailureTicks() {
        return noPathFailureTicks;
    }

    public static final class Builder {
        private final Object owner;
        private final Goal goal;
        private final String description;
        private NavigationCondition completionChecker = client -> false;
        private NavigationCondition invalidationChecker = client -> false;
        private NavigationDistanceProvider distanceSqProvider;
        private int settleTicks = 5;
        private int calculatingPathTimeoutTicks = 100;
        private int stuckTimeoutTicks = 80;
        private double minimumProgressBlocks = 1.0D;
        private int noPathFailureTicks = 20;

        private Builder(Object owner, Goal goal, String description) {
            this.owner = owner;
            this.goal = goal;
            this.description = description != null ? description : "navigation";
        }

        public Builder completionChecker(NavigationCondition completionChecker) {
            this.completionChecker = completionChecker != null ? completionChecker : client -> false;
            return this;
        }

        public Builder invalidationChecker(NavigationCondition invalidationChecker) {
            this.invalidationChecker = invalidationChecker != null ? invalidationChecker : client -> false;
            return this;
        }

        public Builder distanceSqProvider(NavigationDistanceProvider distanceSqProvider) {
            this.distanceSqProvider = distanceSqProvider;
            return this;
        }

        public Builder settleTicks(int settleTicks) {
            this.settleTicks = Math.max(1, settleTicks);
            return this;
        }

        public Builder calculatingPathTimeoutTicks(int calculatingPathTimeoutTicks) {
            this.calculatingPathTimeoutTicks = Math.max(20, calculatingPathTimeoutTicks);
            return this;
        }

        public Builder stuckTimeoutTicks(int stuckTimeoutTicks) {
            this.stuckTimeoutTicks = Math.max(20, stuckTimeoutTicks);
            return this;
        }

        public Builder minimumProgressBlocks(double minimumProgressBlocks) {
            this.minimumProgressBlocks = Math.max(0.1D, minimumProgressBlocks);
            return this;
        }

        public Builder noPathFailureTicks(int noPathFailureTicks) {
            this.noPathFailureTicks = Math.max(5, noPathFailureTicks);
            return this;
        }

        public NavigationRequest build() {
            if (owner == null) {
                throw new IllegalStateException("Navigation owner is required");
            }
            if (goal == null) {
                throw new IllegalStateException("Navigation goal is required");
            }
            return new NavigationRequest(this);
        }
    }
}
