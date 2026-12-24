-- 为 document_chunk 增加原文行号范围（1-based），供前端引用跳转时精确高亮定位，避免仅靠字符串猜位置。
-- 使用可空列以兼容升级前已入库的旧切片记录；新上传或重新索引的文档会自动填充精确行号。
ALTER TABLE document_chunk
    ADD COLUMN IF NOT EXISTS start_line INT,
    ADD COLUMN IF NOT EXISTS end_line INT;
