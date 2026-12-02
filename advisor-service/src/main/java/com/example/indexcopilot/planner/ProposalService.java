package com.example.indexcopilot.planner;

import com.example.indexcopilot.LlmProperties;
import com.example.indexcopilot.guard.QueryShape;
import com.example.indexcopilot.lab.BenchmarkResult;
import com.example.indexcopilot.schema.TableSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class ProposalService {

    private static final Logger log = LoggerFactory.getLogger(ProposalService.class);

    private final MockIndexProposalEngine mock;
    private final OpenAiIndexProposalEngine openAi;
    private final LlmProperties properties;

    public ProposalService(MockIndexProposalEngine mock,
                           OpenAiIndexProposalEngine openAi,
                           LlmProperties properties) {
        this.mock = mock;
        this.openAi = openAi;
        this.properties = properties;
    }

    public ProposalResult propose(QueryShape shape, TableSchema schema, BenchmarkResult before) {
        if (!properties.usable()) {
            return mock.propose(shape, schema, before);
        }
        try {
            return openAi.propose(shape, schema, before);
        } catch (RuntimeException e) {
            log.warn("LLM nomination failed, falling back to deterministic rules", e);
            ProposalResult fallback = mock.propose(shape, schema, before);
            return new ProposalResult(fallback.candidates(), "mock-fallback",
                    fallback.narrative(), "LLM 调用失败，已回退规则引擎: " + e.getMessage());
        }
    }
}
