package com.onedata.portal.service.export;

import com.onedata.portal.exception.BusinessException;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/** 限制单个导出文件写入字节上限（默认 256 MiB），超限时立即中断写入。 */
final class BoundedOutputStream extends FilterOutputStream {

    static final String LIMIT_EXCEEDED_MESSAGE = "导出文件超过 256 MiB 上限，请缩小查询范围";

    private final long maxBytes;
    private long writtenBytes = 0L;

    BoundedOutputStream(OutputStream out, long maxBytes) {
        super(out);
        this.maxBytes = maxBytes;
    }

    @Override
    public void write(int b) throws IOException {
        ensureCapacity(1);
        out.write(b);
        writtenBytes++;
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
        if (len <= 0) {
            return;
        }
        ensureCapacity(len);
        out.write(b, off, len);
        writtenBytes += len;
    }

    private void ensureCapacity(long delta) {
        if (writtenBytes + delta > maxBytes) {
            throw new BusinessException(LIMIT_EXCEEDED_MESSAGE);
        }
    }
}
