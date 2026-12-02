package com.example.indexcopilot.api;

import com.example.indexcopilot.agent.AgentAnalysis;
import com.example.indexcopilot.agent.AgentOrchestrator;
import com.example.indexcopilot.agent.AnalysisView;
import com.example.indexcopilot.approval.ApprovalService;
import com.example.indexcopilot.lab.ShadowLab;
import com.example.indexcopilot.schema.SchemaRegistry;
import com.example.indexcopilot.schema.TableSchema;
import com.example.indexcopilot.store.AnalysisStore;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

@RestController
@RequestMapping("/api")
public class AnalysisController {

    private final AgentOrchestrator orchestrator;
    private final AnalysisStore store;
    private final ApprovalService approvalService;
    private final ShadowLab shadowLab;
    private final SchemaRegistry schemaRegistry;

    public AnalysisController(AgentOrchestrator orchestrator,
                              AnalysisStore store,
                              ApprovalService approvalService,
                              ShadowLab shadowLab,
                              SchemaRegistry schemaRegistry) {
        this.orchestrator = orchestrator;
        this.store = store;
        this.approvalService = approvalService;
        this.shadowLab = shadowLab;
        this.schemaRegistry = schemaRegistry;
    }

    @PostMapping("/analyses")
    public ResponseEntity<Map<String, String>> analyze(@Valid @RequestBody AnalysisRequest request) {
        String id = orchestrator.start(request.sql());
        return ResponseEntity.accepted().body(Map.of("id", id));
    }

    @GetMapping("/analyses")
    public List<AnalysisView> recent() {
        return store.recent(shadowLab.seededRows());
    }

    @GetMapping("/analyses/{id}")
    public AnalysisView get(@PathVariable("id") String id) {
        AgentAnalysis analysis = store.find(id)
                .orElseThrow(() -> new NoSuchElementException("分析不存在: " + id));
        return analysis.view(shadowLab.seededRows());
    }

    @GetMapping(value = "/analyses/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(@PathVariable("id") String id) {
        return store.subscribe(id, shadowLab.seededRows());
    }

    @PostMapping("/analyses/{id}/approve")
    public AnalysisView approve(@PathVariable("id") String id,
                                @Valid @RequestBody ApproveRequest request) {
        return approvalService.approve(id, request);
    }

    @PostMapping("/analyses/{id}/reject")
    public AnalysisView reject(@PathVariable("id") String id,
                               @Valid @RequestBody ApproveRequest request) {
        return approvalService.reject(id, request);
    }

    @GetMapping("/demo")
    public Map<String, Object> demo() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("sql", DemoData.DEMO_SQL);
        data.put("table", "orders");
        data.put("seededRows", shadowLab.seededRows());
        data.put("note", "演示表由影子库启动时生成，数据可复现；换成真实 MySQL 只需替换 lab 数据源。");
        return data;
    }

    @GetMapping("/schema")
    public TableSchema schema() {
        return schemaRegistry.orders();
    }
}
