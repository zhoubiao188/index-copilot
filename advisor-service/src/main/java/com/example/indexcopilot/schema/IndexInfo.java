package com.example.indexcopilot.schema;

import java.util.List;

public record IndexInfo(String name, List<String> columns, boolean unique) {
}
