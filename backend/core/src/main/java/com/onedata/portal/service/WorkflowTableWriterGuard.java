package com.onedata.portal.service;

import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper.Writer;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class WorkflowTableWriterGuard {

    private final DataWorkflowMapper workflows;
    private final TableTaskRelationMapper tables;

    void lock(Long... workflowIds) {
        Stream.of(workflowIds).filter(Objects::nonNull).distinct().sorted()
                .forEach(workflows::lockForTableWriters);
    }

    List<Writer> currentWriters(Long workflowId) {
        return tables.selectWorkflowWriters(workflowId);
    }

    List<String> checkSave(Long workflowId, Long taskId, List<Long> outputIds) {
        if (workflowId == null || outputIds == null || outputIds.isEmpty()) {
            return List.of();
        }
        var current = currentWriters(workflowId);
        var alreadyWritten = current.stream().filter(writer -> Objects.equals(writer.taskId(), taskId))
                .map(Writer::tableId).collect(Collectors.toSet());
        current.stream().filter(writer -> outputIds.contains(writer.tableId()))
                .filter(writer -> !alreadyWritten.contains(writer.tableId()))
                .findFirst().ifPresent(WorkflowTableWriterGuard::reject);
        return otherWorkflowWarnings(workflowId, taskId, outputIds);
    }

    List<String> otherWorkflowWarnings(Long workflowId, Long taskId, List<Long> outputIds) {
        return tables.selectOtherWorkflowWrittenTables(workflowId, taskId, outputIds).stream()
                .map(table -> table + " 已由其他工作流中的任务产出").toList();
    }

    void checkBindings(Long workflowId, List<Long> taskIds) {
        lock(workflowId);
        if (!taskIds.isEmpty()) {
            checkNewWriters(currentWriters(workflowId), tables.selectProposedWriters(taskIds));
        }
    }

    void checkNewWriters(List<Writer> before, List<Writer> after) {
        var existing = before.stream().collect(Collectors.groupingBy(Writer::tableId,
                Collectors.mapping(Writer::taskId, Collectors.toSet())));
        var proposed = after.stream().collect(Collectors.groupingBy(Writer::tableId));
        proposed.forEach((tableId, writers) -> {
            var previousTaskIds = existing.getOrDefault(tableId, Set.of());
            if (writers.size() > 1) {
                for (Writer writer : writers) {
                    if (!previousTaskIds.contains(writer.taskId())) {
                        reject(writer.equals(writers.get(0)) ? writers.get(1) : writers.get(0));
                    }
                }
            }
        });
    }

    private static void reject(Writer writer) {
        throw new BusinessException(writer.tableName() + " 已由任务 " + writer.taskName() + " 产出");
    }
}
