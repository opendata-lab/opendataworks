package com.onedata.portal.service.export;

import com.onedata.portal.dto.SqlQueryColumnMeta;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;

/** 导出行写入器（流式写入临时存储，完成后写出到 HTTP 响应并释放临时资源） */
public interface ExportRowWriter extends AutoCloseable {

    void writeHeader(List<SqlQueryColumnMeta> columns) throws IOException;

    void writeRow(List<Object> values) throws IOException;

    /** XLSX 超长单元格被截断的数量（非 XLSX 格式恒为 0） */
    default int getCellTruncatedCount() {
        return 0;
    }

    /** 已知的输出字节长度，未知时返回 -1 */
    default long finishAndGetLength() throws IOException {
        return -1L;
    }

    void writeTo(OutputStream out) throws IOException;

    @Override
    void close() throws IOException;
}
