package com.paul.rag.ingest;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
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

    /**
     * 上傳 PDF / Word / TXT 等文件，切塊後寫入知識庫。
     * 同名文件已存在時回 409：重複上傳會讓同一份內容的片段出現兩次，要更新請用 PUT。
     */
    @PostMapping
    public ResponseEntity<Map<String, Object>> upload(@RequestParam("file") MultipartFile file) {
        if (file.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "檔案是空的"));
        }
        Optional<KnowledgeDocument> existing = ingestionService.findByFileName(file.getOriginalFilename());
        if (existing.isPresent()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "error", "同名文件已存在，要更新內容請用 PUT /api/documents/" + existing.get().id(),
                    "id", existing.get().id()));
        }
        var result = ingestionService.ingest(file.getResource(), file.getOriginalFilename(),
                file.getContentType(), file.getSize());
        return ResponseEntity.ok(Map.of("id", result.id(), "file", file.getOriginalFilename(), "chunks", result.chunks()));
    }

    /** 以新檔案取代既有文件的內容，舊片段會一併移除。 */
    @PutMapping("/{id}")
    public ResponseEntity<Map<String, Object>> replace(@PathVariable String id, @RequestParam("file") MultipartFile file) {
        if (file.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "檔案是空的"));
        }
        return ingestionService.replace(id, file.getResource(), file.getOriginalFilename(), file.getContentType(), file.getSize())
                .map(r -> ResponseEntity.ok(Map.<String, Object>of("id", r.id(), "file", file.getOriginalFilename(), "chunks", r.chunks())))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "找不到文件 " + id)));
    }

    /** 刪除文件與它在向量庫中的所有片段。 */
    @DeleteMapping("/{id}")
    public ResponseEntity<Map<String, Object>> delete(@PathVariable String id) {
        return ingestionService.delete(id)
                ? ResponseEntity.noContent().build()
                : ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "找不到文件 " + id));
    }

    /** 列出知識庫中的文件（資料來自 MySQL）。 */
    @GetMapping
    public List<KnowledgeDocument> list() {
        return ingestionService.listDocuments();
    }
}
