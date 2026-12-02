package com.example.indexcopilot.store;

import com.example.indexcopilot.agent.AgentAnalysis;
import com.example.indexcopilot.agent.AnalysisView;
import com.example.indexcopilot.agent.ToolResult;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;

@Component
public class AnalysisStore {

    private static final int MAX_ANALYSES = 50;
    private static final int RECENT_LIMIT = 20;

    private final Map<String, AgentAnalysis> analyses = new ConcurrentHashMap<>();
    private final Deque<String> order = new ConcurrentLinkedDeque<>();
    private final Map<String, CopyOnWriteArrayList<SseEmitter>> emitters = new ConcurrentHashMap<>();

    public AgentAnalysis create(String sql) {
        AgentAnalysis analysis = AgentAnalysis.create(sql);
        analyses.put(analysis.id(), analysis);
        order.addFirst(analysis.id());
        while (order.size() > MAX_ANALYSES) {
            String removed = order.removeLast();
            analyses.remove(removed);
            emitters.remove(removed);
        }
        return analysis;
    }

    public Optional<AgentAnalysis> find(String id) {
        return Optional.ofNullable(analyses.get(id));
    }

    public List<AnalysisView> recent(int seededRows) {
        List<AnalysisView> result = new ArrayList<>();
        for (String id : order) {
            AgentAnalysis analysis = analyses.get(id);
            if (analysis != null) {
                result.add(analysis.view(seededRows));
            }
            if (result.size() >= RECENT_LIMIT) {
                break;
            }
        }
        return result;
    }

    public SseEmitter subscribe(String id, int seededRows) {
        AgentAnalysis analysis = analyses.get(id);
        if (analysis == null) {
            throw new IllegalArgumentException("分析不存在: " + id);
        }

        SseEmitter emitter = new SseEmitter(0L);
        for (ToolResult step : analysis.steps()) {
            if (!send(emitter, "step", step)) {
                emitter.complete();
                return emitter;
            }
        }
        if (analysis.finished()) {
            send(emitter, "done", analysis.view(seededRows));
            emitter.complete();
            return emitter;
        }

        CopyOnWriteArrayList<SseEmitter> list =
                emitters.computeIfAbsent(id, k -> new CopyOnWriteArrayList<>());
        list.add(emitter);
        Runnable cleanup = () -> list.remove(emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(e -> cleanup.run());
        return emitter;
    }

    public void publishStep(String id, ToolResult step) {
        CopyOnWriteArrayList<SseEmitter> list = emitters.get(id);
        if (list == null) {
            return;
        }
        list.removeIf(emitter -> !send(emitter, "step", step));
    }

    public void publishDone(String id, AnalysisView view) {
        CopyOnWriteArrayList<SseEmitter> list = emitters.remove(id);
        if (list == null) {
            return;
        }
        for (SseEmitter emitter : list) {
            send(emitter, "done", view);
            emitter.complete();
        }
    }

    private boolean send(SseEmitter emitter, String eventName, Object data) {
        try {
            emitter.send(SseEmitter.event()
                    .name(eventName)
                    .data(data, MediaType.APPLICATION_JSON));
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
