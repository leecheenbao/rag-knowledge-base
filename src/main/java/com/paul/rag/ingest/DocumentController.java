package com.paul.rag.ingest;

import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/documents")
public class DocumentController {

    private final DocumentIngestionService ingestionService;

    public DocumentController(DocumentIngestionService ingestionService) {
        this.ingestionService = ingestionService;
    }

    /** 上傳 PDF / Word / TXT 等文件，切塊後寫入知識庫。 */
    @PostMapping
    public ResponseEntity<Map<String, Object>> upload(@RequestParam("file") MultipartFile file) {
        if (file.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "檔案是空的"));
        }
        int chunks = ingestionService.ingest(file.getResource(), file.getOriginalFilename(),
                file.getContentType(), file.getSize());
        return ResponseEntity.ok(Map.of("file", file.getOriginalFilename(), "chunks", chunks));
    }

    /** 列出知識庫中的文件（資料來自 MySQL）。 */
    @GetMapping
    public List<KnowledgeDocument> list() {
        return ingestionService.listDocuments();
    }
}
