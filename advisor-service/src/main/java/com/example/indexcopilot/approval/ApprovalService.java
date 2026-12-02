package com.example.indexcopilot.approval;

import com.example.indexcopilot.agent.AgentAnalysis;
import com.example.indexcopilot.agent.AnalysisView;
import com.example.indexcopilot.api.ApproveRequest;
import com.example.indexcopilot.lab.ShadowLab;
import com.example.indexcopilot.store.AnalysisStore;
import org.springframework.stereotype.Service;

import java.util.NoSuchElementException;

/**
 * 审批门：审批只改变状态并返回可执行的 DDL，
 * 这个进程没有任何生产数据库连接，因此不会“审批即执行”。
 */
@Service
public class ApprovalService {

    private final AnalysisStore store;
    private final ShadowLab shadowLab;

    public ApprovalService(AnalysisStore store, ShadowLab shadowLab) {
        this.store = store;
        this.shadowLab = shadowLab;
    }

    public AnalysisView approve(String id, ApproveRequest request) {
        AgentAnalysis analysis = require(id);
        analysis.approve(request.approver(), request.note() == null ? "" : request.note());
        return analysis.view(shadowLab.seededRows());
    }

    public AnalysisView reject(String id, ApproveRequest request) {
        AgentAnalysis analysis = require(id);
        analysis.reject(request.approver(), request.note() == null ? "" : request.note());
        return analysis.view(shadowLab.seededRows());
    }

    private AgentAnalysis require(String id) {
        return store.find(id)
                .orElseThrow(() -> new NoSuchElementException("分析不存在: " + id));
    }
}
