package com.onedata.portal.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 流式反序列化 {@link SqlExportRequest#getRows()}：在解析 JSON 数组时即刻执行 5000 行上限，
 * 超出时立即中断，避免将超量行全部物化到堆内存。
 */
public class BoundedRowsDeserializer extends JsonDeserializer<List<Map<String, Object>>> {

    public static final int MAX_ROWS = 5000;
    private static final TypeReference<LinkedHashMap<String, Object>> ROW_TYPE =
            new TypeReference<>() {};

    @Override
    public List<Map<String, Object>> deserialize(JsonParser p, DeserializationContext ctxt)
            throws IOException {
        JsonToken token = p.currentToken();
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token != JsonToken.START_ARRAY) {
            throw ctxt.wrongTokenException(p, List.class, JsonToken.START_ARRAY, "rows 必须为 JSON 数组");
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        while (p.nextToken() != JsonToken.END_ARRAY) {
            if (rows.size() >= MAX_ROWS) {
                throw new IllegalArgumentException(
                        "直接导出最多支持 " + MAX_ROWS + " 行，请改用重新查询全量");
            }
            if (p.currentToken() == JsonToken.VALUE_NULL) {
                rows.add(null);
            } else if (p.currentToken() == JsonToken.START_OBJECT) {
                rows.add(p.readValueAs(ROW_TYPE));
            } else {
                throw ctxt.wrongTokenException(
                        p, Map.class, JsonToken.START_OBJECT, "rows 中的每一项必须为 JSON 对象");
            }
        }
        return rows;
    }
}
