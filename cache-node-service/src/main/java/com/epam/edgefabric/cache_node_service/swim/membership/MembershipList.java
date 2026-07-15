package com.epam.edgefabric.cache_node_service.swim.membership;

import com.epam.edgefabric.cache_node_service.swim.config.SwimConfig;
import com.epam.edgefabric.cache_node_service.swim.model.Member;
import com.epam.edgefabric.cache_node_service.swim.model.MemberState;
import com.epam.edgefabric.cache_node_service.swim.model.MemberUpdate;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** Thread-safe membership table backed by ConcurrentHashMap. */
@Component
public class MembershipList {

    private static final Logger log = LoggerFactory.getLogger(MembershipList.class);

    private final SwimConfig config;

    private final ConcurrentHashMap<String, Member> members = new ConcurrentHashMap<>();

    private final List<String> probeOrder = new ArrayList<>();
    private int probeIndex = 0;
    private final Object probeLock = new Object();

    public MembershipList(SwimConfig config) {
        this.config = config;
    }

    /** Initialize with self as the first member (placeholder address from bindAddress). */
    @PostConstruct
    public void init() {
        Member self = new Member(
                config.getNodeId(),
                config.getBindAddress(),
                config.getSwimPort(),
                config.getHttpPort(),
                MemberState.ALIVE,
                0
        );
        members.put(config.getNodeId(), self);
        log.info("Membership table initialized with self: {}", self);
    }

    /**
     * Updates the self member's address to the resolved advertise IP.
     * Called by FailureDetector after UdpTransport.start() resolves the
     * advertise address — ensures JoinRequest and gossip carry the correct
     * routable IP, not the raw bind hostname.
     */
    public void updateSelfAddress(String advertiseAddress) {
        if (advertiseAddress == null || advertiseAddress.isBlank()) return;
        members.computeIfPresent(config.getNodeId(), (id, self) -> {
            log.info("Self address updated: {} -> {}", self.getAddress(), advertiseAddress);
            self.setAddress(advertiseAddress);
            return self;
        });
    }

    public ApplyResult applyUpdate(MemberUpdate update) {
        if (update == null || update.getNodeId() == null) {
            return ApplyResult.noChange();
        }

        // ── Special case: update about myself ──
        if (update.getNodeId().equals(config.getNodeId())) {
            return handleSelfUpdate(update);
        }

        // ── Normal case: update about another node ──
        return handleRemoteUpdate(update);
    }

    /** Handles updates about this node: refute SUSPECT or DEAD declarations. */
    private ApplyResult handleSelfUpdate(MemberUpdate update) {
        if (update.getState() == MemberState.SUSPECT || update.getState() == MemberState.DEAD) {
            return refuteSelf(update);
        }
        return ApplyResult.noChange();
    }

    /** Bumps incarnation, resets state to ALIVE, and returns a refutation update to broadcast. */
    private ApplyResult refuteSelf(MemberUpdate update) {
        AtomicReference<MemberUpdate> refutation = new AtomicReference<>();

        members.compute(config.getNodeId(), (id, self) -> {
            if (self == null) return null;

            int newIncarnation = Math.max(self.getIncarnation(), update.getIncarnation()) + 1;

            if (update.getState() == MemberState.SUSPECT) {
                log.warn("I am being suspected! Refuting. Incoming incarnation: {}, My new incarnation: {}",
                        update.getIncarnation(), newIncarnation);
            } else {
                log.warn("I have been declared DEAD by the cluster! Refuting. Incoming incarnation: {}, My new incarnation: {}",
                        update.getIncarnation(), newIncarnation);
            }

            self.setIncarnation(newIncarnation);
            self.setState(MemberState.ALIVE);
            refutation.set(self.toUpdate());
            return self;
        });

        return ApplyResult.selfRefuted(refutation.get());
    }

    /** Handle an update about a remote node, applying SWIM override rules. */
    private ApplyResult handleRemoteUpdate(MemberUpdate update) {
        AtomicReference<ApplyResult> result = new AtomicReference<>(ApplyResult.noChange());

        members.compute(update.getNodeId(), (nodeId, existing) -> {

            // New member
            if (existing == null) {
                if (update.getState().isRemoved()) {
                    result.set(ApplyResult.noChange());
                    return null;
                }
                log.info("New member discovered via gossip: {} ({})", update.getNodeId(), update.getState());
                result.set(ApplyResult.stateChanged(null, update.getState()));
                return update.toMember();
            }

            // Already removed — ignore
            if (existing.getState().isRemoved()) {
                result.set(ApplyResult.noChange());
                return existing;
            }

            // Higher incarnation wins
            if (update.getIncarnation() > existing.getIncarnation()) {
                MemberState oldState = existing.getState();
                existing.setState(update.getState());
                existing.setIncarnation(update.getIncarnation());
                existing.setAddress(update.getAddress());
                existing.setSwimPort(update.getSwimPort());
                existing.setHttpPort(update.getHttpPort());

                log.debug("Member {} updated: {} → {} (incarnation {} → {})",
                        nodeId, oldState, update.getState(),
                        existing.getIncarnation(), update.getIncarnation());

                result.set(ApplyResult.stateChanged(oldState, update.getState()));
                return existing;
            }

            if (update.getIncarnation() == existing.getIncarnation()
                    && update.getState().overrides(existing.getState())) {
                MemberState oldState = existing.getState();
                existing.setState(update.getState());

                log.debug("Member {} state changed: {} -> {} (same incarnation {})",
                        nodeId, oldState, update.getState(), update.getIncarnation());

                result.set(ApplyResult.stateChanged(oldState, update.getState()));
                return existing;
            }

            result.set(ApplyResult.noChange());
            return existing;
        });

        return result.get();
    }

    public MemberUpdate markSuspect(String nodeId) {
        return updateMemberState(nodeId,
                member -> member.getState() == MemberState.ALIVE,
                member -> {
                    log.warn("Marking {} as SUSPECT (probe failed)", nodeId);
                    member.setState(MemberState.SUSPECT);
                });
    }

    public MemberUpdate markDead(String nodeId) {
        return updateMemberState(nodeId,
                member -> member.getState().isActive(),
                member -> {
                    log.error("Declaring {} as DEAD (suspicion timer expired)", nodeId);
                    member.setState(MemberState.DEAD);
                });
    }

    /** Marks self as LEFT during graceful shutdown. Returns update to broadcast. */
    public MemberUpdate markSelfLeft() {
        return updateMemberState(config.getNodeId(),
                member -> true,
                member -> {
                    log.info("Marking self as LEFT (graceful shutdown)");
                    member.setState(MemberState.LEFT);
                });
    }

    /**
     * Conditionally updates a member's state and returns the resulting MemberUpdate,
     * or null if the member is absent or the condition is not met.
     */
    private MemberUpdate updateMemberState(String nodeId,
                                           Predicate<Member> condition,
                                           Consumer<Member> stateChange) {
        AtomicReference<MemberUpdate> result = new AtomicReference<>();
        members.computeIfPresent(nodeId, (id, member) -> {
            if (condition.test(member)) {
                stateChange.accept(member);
                result.set(member.toUpdate());
            }
            return member;
        });
        return result.get();
    }

    public Member getNextProbeTarget() {
        synchronized (probeLock) {
            if (probeIndex >= probeOrder.size()) {
                rebuildProbeOrder();
                probeIndex = 0;
            }

            if (probeOrder.isEmpty()) {
                return null;
            }

            while (probeIndex < probeOrder.size()) {
                String candidateId = probeOrder.get(probeIndex);
                probeIndex++;

                Member candidate = members.get(candidateId);
                if (candidate != null && candidate.getState().isActive()) {
                    return candidate.copy();
                }
            }

            rebuildProbeOrder();
            probeIndex = 0;

            if (probeOrder.isEmpty()) {
                return null;
            }

            String candidateId = probeOrder.get(probeIndex);
            probeIndex++;
            Member candidate = members.get(candidateId);
            if (candidate != null && candidate.getState().isActive()) {
                return candidate.copy();
            }

            return null;
        }
    }

    /** Rebuilds the probe order: all active non-self members, shuffled. */
    private void rebuildProbeOrder() {
        probeOrder.clear();
        for (Map.Entry<String, Member> entry : members.entrySet()) {
            String nodeId = entry.getKey();
            Member member = entry.getValue();
            if (!nodeId.equals(config.getNodeId()) && member.getState().isActive()) {
                probeOrder.add(nodeId);
            }
        }
        Collections.shuffle(probeOrder);
        if (log.isTraceEnabled()) {
            log.trace("Probe order rebuilt: {}", probeOrder);
        }
    }

    public List<Member> getRandomMembers(int count, String excludeId) {
        List<Member> eligible = members.values().stream()
                .filter(m -> !m.getNodeId().equals(config.getNodeId()))
                .filter(m -> !m.getNodeId().equals(excludeId))
                .filter(m -> m.getState().isActive())
                .map(Member::copy)
                .collect(Collectors.toList());

        Collections.shuffle(eligible);
        return eligible.subList(0, Math.min(count, eligible.size()));
    }

    public Member getMember(String nodeId) {
        Member m = members.get(nodeId);
        return m != null ? m.copy() : null;
    }

    public Member getSelf() {
        return getMember(config.getNodeId());
    }

    public List<Member> getAllMembers() {
        return members.values().stream()
                .map(Member::copy)
                .toList();
    }

    public List<Member> getActiveMembers() {
        return members.values().stream()
                .filter(m -> m.getState().isActive())
                .map(Member::copy)
                .toList();
    }

    /** Returns active members as MemberUpdates — used for JOIN response. */
    public List<MemberUpdate> getActiveMemberUpdates() {
        return members.values().stream()
                .filter(m -> m.getState().isActive())
                .map(Member::toUpdate)
                .toList();
    }

    public int getTotalSize() {
        return members.size();
    }

    /** Active member count (ALIVE + SUSPECT); used for suspicion timeout: log₂(activeSize). */
    public int getActiveSize() {
        return (int) members.values().stream()
                .filter(m -> m.getState().isActive())
                .count();
    }

    public boolean isSelf(String nodeId) {
        return config.getNodeId().equals(nodeId);
    }

    // ── Cleanup — remove stale DEAD/LEFT entries ──────────────────

    /** Removes DEAD/LEFT members whose reclaim time has passed. */
    public void removeExpiredDeadNodes(long reclaimTimeMs) {
        long now = System.currentTimeMillis();
        long cutoff = now - reclaimTimeMs;

        members.entrySet().removeIf(entry -> {
            Member m = entry.getValue();
            if (m.getState().isRemoved() && m.getLastStateChange() < cutoff) {
                log.info("Removing expired dead node: {} (dead since {}ms ago)",
                        m.getNodeId(), now - m.getLastStateChange());
                return true;
            }
            return false;
        });
    }

    // ── JOIN flow ─────────────────────────────────────────────────

    /** Adds or updates a member from a JOIN response (trusted seed data). */
    public void addMemberFromJoin(MemberUpdate update) {
        if (update.getNodeId().equals(config.getNodeId())) {
            return;
        }

        members.compute(update.getNodeId(), (id, existing) -> {
            if (existing == null) {
                log.info("Adding member from JOIN: {}", update);
                return update.toMember();
            }
            if (update.getIncarnation() >= existing.getIncarnation()) {
                existing.setState(update.getState());
                existing.setIncarnation(update.getIncarnation());
                existing.setAddress(update.getAddress());
                existing.setSwimPort(update.getSwimPort());
                existing.setHttpPort(update.getHttpPort());
            }
            return existing;
        });
    }

    public static class ApplyResult {

        public enum Action {
            NO_CHANGE,
            STATE_CHANGED,
            SELF_REFUTED,
            SELF_DECLARED_DEAD
        }

        private final Action action;
        private final MemberState previousState;
        private final MemberState currentState;
        private final MemberUpdate broadcastUpdate;

        private ApplyResult(Action action, MemberState prev,
                            MemberState curr, MemberUpdate broadcast) {
            this.action = action;
            this.previousState = prev;
            this.currentState = curr;
            this.broadcastUpdate = broadcast;
        }

        public static ApplyResult noChange() {
            return new ApplyResult(Action.NO_CHANGE, null, null, null);
        }

        public static ApplyResult stateChanged(MemberState prev, MemberState curr) {
            return new ApplyResult(Action.STATE_CHANGED, prev, curr, null);
        }

        public static ApplyResult selfRefuted(MemberUpdate refuteUpdate) {
            return new ApplyResult(Action.SELF_REFUTED,
                    MemberState.SUSPECT, MemberState.ALIVE, refuteUpdate);
        }

        public static ApplyResult selfDeclaredDead() {
            return new ApplyResult(Action.SELF_DECLARED_DEAD,
                    MemberState.ALIVE, MemberState.DEAD, null);
        }

        public Action getAction() { return action; }
        public boolean isChanged() { return action != Action.NO_CHANGE; }
        public MemberState getPreviousState() { return previousState; }
        public MemberState getCurrentState() { return currentState; }
        public MemberUpdate getBroadcastUpdate() { return broadcastUpdate; }

        @Override
        public String toString() {
            return "ApplyResult{action=" + action +
                    ", " + previousState + " → " + currentState + '}';
        }
    }
}
