package dev.nhann.botmanager.runtime.navigation;

import baritone.api.BaritoneAPI;
import java.util.UUID;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;

public final class BaritoneNavigator implements NavigationController {
    private Session activeSession;

    @Override
    public NavigationHandle start(NavigationRequest request, NavigationListener listener) {
        if (request == null) {
            throw new IllegalArgumentException("Navigation request is required");
        }

        if (activeSession != null) {
            terminate(activeSession, NavigationSessionState.CANCELLED);
        }

        Session session = new Session(request, listener != null ? listener : new NavigationListener() {
        });
        activeSession = session;
        session.bestDistanceSq = sampleDistanceSq(request, MinecraftClient.getInstance());
        session.lastBlockPos = currentBlockPos(MinecraftClient.getInstance());
        issueGoal(request);
        session.state = NavigationSessionState.CALCULATING_PATH;
        session.listener.onCalculatingPath(session);
        return session;
    }

    @Override
    public void cancel(NavigationHandle handle) {
        if (!(handle instanceof Session session)) {
            return;
        }
        if (activeSession != null && activeSession.id.equals(session.id)) {
            terminate(activeSession, NavigationSessionState.CANCELLED);
        } else if (session.isTerminal()) {
            session.state = NavigationSessionState.CANCELLED;
        }
    }

    @Override
    public void cancelOwner(Object owner) {
        if (owner == null || activeSession == null) {
            return;
        }
        if (owner.equals(activeSession.owner())) {
            terminate(activeSession, NavigationSessionState.CANCELLED);
        }
    }

    @Override
    public void cancelAll() {
        if (activeSession != null) {
            terminate(activeSession, NavigationSessionState.CANCELLED);
        } else {
            cancelBaritone();
        }
    }

    @Override
    public void tick(MinecraftClient client) {
        Session session = activeSession;
        if (session == null) {
            return;
        }
        if (client == null || client.player == null || client.world == null) {
            terminate(session, NavigationSessionState.CANCELLED);
            return;
        }

        session.totalTicks++;
        session.stateTicks++;

        if (safeTest(session.request.invalidationChecker(), client)) {
            terminate(session, NavigationSessionState.INVALIDATED);
            return;
        }

        double currentDistanceSq = sampleDistanceSq(session.request, client);
        if (!Double.isNaN(currentDistanceSq)) {
            if (Double.isNaN(session.bestDistanceSq) || currentDistanceSq + minProgressSq(session.request) < session.bestDistanceSq) {
                session.bestDistanceSq = currentDistanceSq;
                session.stagnantTicks = 0;
            } else {
                session.stagnantTicks++;
            }
        } else {
            BlockPos currentBlockPos = currentBlockPos(client);
            if (currentBlockPos != null && !currentBlockPos.equals(session.lastBlockPos)) {
                session.lastBlockPos = currentBlockPos;
                session.stagnantTicks = 0;
            } else {
                session.stagnantTicks++;
            }
        }

        boolean pathing = BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().isPathing();
        if (pathing) {
            session.noPathTicks = 0;
        } else {
            session.noPathTicks++;
        }

        switch (session.state) {
            case CALCULATING_PATH -> tickCalculating(session, client, pathing);
            case EXECUTING -> tickExecuting(session, client, pathing);
            default -> {
            }
        }
    }

    @Override
    public NavigationHandle getActiveHandle() {
        return activeSession;
    }

    private void tickCalculating(Session session, MinecraftClient client, boolean pathing) {
        if (pathing) {
            transition(session, NavigationSessionState.EXECUTING);
            return;
        }

        if (safeTest(session.request.completionChecker(), client) && session.stateTicks >= session.request.settleTicks()) {
            terminate(session, NavigationSessionState.REACHED);
            return;
        }

        if (session.stateTicks >= session.request.calculatingPathTimeoutTicks()) {
            terminate(session, NavigationSessionState.FAILED);
        }
    }

    private void tickExecuting(Session session, MinecraftClient client, boolean pathing) {
        boolean reached = safeTest(session.request.completionChecker(), client);
        if (reached && !pathing) {
            session.doneConfirmationTicks++;
            if (session.doneConfirmationTicks >= session.request.settleTicks()) {
                terminate(session, NavigationSessionState.REACHED);
            }
            return;
        }
        session.doneConfirmationTicks = 0;

        if (session.stagnantTicks >= session.request.stuckTimeoutTicks()) {
            terminate(session, NavigationSessionState.STUCK);
            return;
        }

        if (!pathing && session.noPathTicks >= session.request.noPathFailureTicks()) {
            terminate(session, NavigationSessionState.FAILED);
        }
    }

    private void transition(Session session, NavigationSessionState newState) {
        session.state = newState;
        session.stateTicks = 0;
        if (newState == NavigationSessionState.EXECUTING) {
            session.listener.onExecuting(session);
        }
    }

    private void terminate(Session session, NavigationSessionState terminalState) {
        if (session == null || session.isTerminal()) {
            return;
        }

        cancelBaritone();
        activeSession = activeSession != null && activeSession.id.equals(session.id) ? null : activeSession;
        session.state = terminalState;
        session.stateTicks = 0;
        switch (terminalState) {
            case REACHED -> session.listener.onReached(session);
            case STUCK -> session.listener.onStuck(session);
            case FAILED -> session.listener.onFailed(session);
            case INVALIDATED -> session.listener.onInvalidated(session);
            case CANCELLED -> session.listener.onCancelled(session);
            default -> {
            }
        }
    }

    private void issueGoal(NavigationRequest request) {
        BaritoneAPI.getProvider().getPrimaryBaritone()
            .getCustomGoalProcess()
            .setGoalAndPath(request.goal());
    }

    private void cancelBaritone() {
        var baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
        baritone.getCustomGoalProcess().onLostControl();
        baritone.getPathingBehavior().cancelEverything();
    }

    private static double sampleDistanceSq(NavigationRequest request, MinecraftClient client) {
        if (request == null || request.distanceSqProvider() == null || client == null) {
            return Double.NaN;
        }
        try {
            return request.distanceSqProvider().getDistanceSq(client);
        } catch (RuntimeException ignored) {
            return Double.NaN;
        }
    }

    private static boolean safeTest(NavigationCondition condition, MinecraftClient client) {
        if (condition == null || client == null) {
            return false;
        }
        try {
            return condition.test(client);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static double minProgressSq(NavigationRequest request) {
        double progressBlocks = request != null ? request.minimumProgressBlocks() : 1.0D;
        return progressBlocks * progressBlocks;
    }

    private static BlockPos currentBlockPos(MinecraftClient client) {
        return client != null && client.player != null ? client.player.getBlockPos() : null;
    }

    private static final class Session implements NavigationHandle {
        private final UUID id = UUID.randomUUID();
        private final NavigationRequest request;
        private final NavigationListener listener;
        private NavigationSessionState state = NavigationSessionState.CANCELLED;
        private int totalTicks;
        private int stateTicks;
        private int stagnantTicks;
        private int doneConfirmationTicks;
        private int noPathTicks;
        private double bestDistanceSq = Double.NaN;
        private BlockPos lastBlockPos = BlockPos.ORIGIN;

        private Session(NavigationRequest request, NavigationListener listener) {
            this.request = request;
            this.listener = listener;
        }

        @Override
        public UUID id() {
            return id;
        }

        @Override
        public Object owner() {
            return request.owner();
        }

        @Override
        public NavigationRequest request() {
            return request;
        }

        @Override
        public NavigationSessionState state() {
            return state;
        }

        private boolean isTerminal() {
            return state == NavigationSessionState.REACHED
                || state == NavigationSessionState.STUCK
                || state == NavigationSessionState.FAILED
                || state == NavigationSessionState.INVALIDATED
                || state == NavigationSessionState.CANCELLED;
        }
    }
}
