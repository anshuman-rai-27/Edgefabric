package com.epam.edgefabric.loadbalancer.rebalance.migration;

import com.epam.edgefabric.loadbalancer.rebalance.model.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

@Service
@Slf4j
public class DefaultMigrationPlanner implements MigrationPlanner {

    @Override
    public List<MigrationTask> createPlan(OwnershipDelta delta) {
        if (delta.isEmpty()) return List.of();

        Map<String, List<RangeOwnershipChange>> grouped = delta.getChanges().stream()
                .collect(Collectors.groupingBy(
                        change -> change.losingNode().getNodeId() + "->" + change.gainingNode().getNodeId()));

        List<MigrationTask> tasks = new ArrayList<>();
        for (List<RangeOwnershipChange> pairChanges : grouped.values()) {
            List<RangeOwnershipChange> sorted = pairChanges.stream()
                    .sorted(Comparator.comparingLong(RangeOwnershipChange::rangeStart)).toList();
            tasks.addAll(mergeAndCreateTasks(sorted));
        }

        tasks.sort(Comparator
                .comparingInt((MigrationTask t) -> t.priority().getOrder())
                .thenComparingLong((MigrationTask t) -> -(t.rangeEnd() - t.rangeStart())));

        log.info("Migration plan created: {} tasks from {} raw changes", tasks.size(), delta.size());
        return Collections.unmodifiableList(tasks);
    }

    private List<MigrationTask> mergeAndCreateTasks(List<RangeOwnershipChange> sorted) {
        List<MigrationTask> tasks = new ArrayList<>();
        long mergedStart = sorted.getFirst().rangeStart();
        long mergedEnd = sorted.getFirst().rangeEnd();
        RangeOwnershipChange representative = sorted.getFirst();

        for (int i = 1; i < sorted.size(); i++) {
            RangeOwnershipChange current = sorted.get(i);
            if (current.rangeStart() == mergedEnd) {
                mergedEnd = current.rangeEnd();
            } else {
                tasks.add(MigrationTask.of(representative.losingNode(), representative.gainingNode(),
                        mergedStart, mergedEnd, MigrationPriority.NORMAL));
                mergedStart = current.rangeStart();
                mergedEnd = current.rangeEnd();
                representative = current;
            }
        }
        tasks.add(MigrationTask.of(representative.losingNode(), representative.gainingNode(),
                mergedStart, mergedEnd, MigrationPriority.NORMAL));
        return tasks;
    }
}

