package com.onedata.portal.dto.execution;

public record TaskInstanceLogChunk(String content, int nextSkipLineNum, boolean hasMore) {}
