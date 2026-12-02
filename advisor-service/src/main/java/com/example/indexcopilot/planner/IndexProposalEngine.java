package com.example.indexcopilot.planner;

import com.example.indexcopilot.guard.QueryShape;
import com.example.indexcopilot.lab.BenchmarkResult;
import com.example.indexcopilot.schema.TableSchema;

public interface IndexProposalEngine {
    ProposalResult propose(QueryShape shape, TableSchema schema, BenchmarkResult before);
}
